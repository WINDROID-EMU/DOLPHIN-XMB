// SPDX-License-Identifier: GPL-2.0-or-later

package org.dolphinemu.dolphinemu.ui.xmb

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import org.dolphinemu.dolphinemu.features.settings.model.BooleanSetting
import org.dolphinemu.dolphinemu.model.GameFile
import org.dolphinemu.dolphinemu.utils.CoverHelper
import java.io.File
import java.io.FileOutputStream
import java.lang.ref.WeakReference
import java.net.HttpURLConnection
import java.net.URL
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Resolves and caches game covers for the XMB frontend using Dolphin's custom cover files,
 * GameTDB box art (when enabled), and embedded game banners as fallback.
 */
object XmbCoverLoader {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newFixedThreadPool(2)
    private val inFlight = Collections.synchronizedSet(mutableSetOf<String>())
    private val resolvedPaths = ConcurrentHashMap<String, String>()
    private val failedUntil = ConcurrentHashMap<String, Long>()
    @Volatile private var cachedDir: File? = null
    private val memCache = LruCache<String, Bitmap>(120)
    private const val FAIL_RETRY_MS = 60L * 60L * 1000L

    fun loadInto(view: ImageView, coverPath: String, fallbackAsset: String = "xmb/placeholders/game.png") {
        view.tag = coverPath
        memCache.get(coverPath)?.let { bmp ->
            view.setImageBitmap(bmp)
            return
        }

        val placeholder = loadAssetBitmap(view.context, fallbackAsset)
        if (placeholder != null) {
            view.setImageBitmap(placeholder)
        }

        val ref = WeakReference(view)
        executor.execute {
            val file = File(coverPath)
            if (!file.isFile || file.length() == 0L) return@execute
            val bmp = try {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.absolutePath, bounds)
                var sample = 1
                while (bounds.outWidth / sample > 512 || bounds.outHeight / sample > 512) {
                    sample *= 2
                }
                BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply {
                    inSampleSize = sample
                })
            } catch (_: Throwable) {
                null
            } ?: return@execute
            memCache.put(coverPath, bmp)
            mainHandler.post {
                val target = ref.get() ?: return@post
                if (target.tag == coverPath) {
                    target.setImageBitmap(bmp)
                }
            }
        }
    }

    private fun loadAssetBitmap(context: Context, assetPath: String): Bitmap? {
        val cacheKey = "asset:$assetPath"
        memCache.get(cacheKey)?.let { return it }
        return try {
            context.assets.open(assetPath).use { stream ->
                BitmapFactory.decodeStream(stream)?.also { memCache.put(cacheKey, it) }
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun cacheDir(context: Context): File {
        cachedDir?.let { return it }
        val dir = File(context.applicationContext.cacheDir, "xmb_covers")
        if (!dir.exists()) {
            dir.mkdirs()
        }
        cachedDir = dir
        return dir
    }

    private fun coverCacheFile(context: Context, game: GameFile, region: String): File {
        val safeId = game.getGameTdbId().ifBlank { game.getGameId() }.replace(Regex("[^A-Za-z0-9_-]"), "_")
        return File(cacheDir(context), "${safeId}_${region}.png")
    }

    private fun bannerCacheFile(context: Context, game: GameFile): File {
        val safeId = game.getGameId().ifBlank { game.getPath().hashCode().toString() }
            .replace(Regex("[^A-Za-z0-9_-]"), "_")
        return File(cacheDir(context), "banner_${safeId}.png")
    }

    /**
     * Returns the best already-cached local cover path for [game], or null if not yet cached.
     * If no cover is cached yet, schedules an asynchronous fetch/extraction and invokes [onLoaded].
     */
    fun resolveCoverPath(
        context: Context,
        game: GameFile,
        onLoaded: () -> Unit
    ): String? {
        // 1. Custom cover next to the game file (non-content:// paths)
        val path = game.getPath()
        if (!path.startsWith("content://") && path.contains('.')) {
            val custom = File(game.customCoverPath)
            if (custom.exists() && custom.length() > 0L) {
                return custom.absolutePath
            }
        }

        val region = CoverHelper.getRegion(game)
        val cachedCover = coverCacheFile(context, game, region)
        if (cachedCover.exists() && cachedCover.length() > 0L) {
            return cachedCover.absolutePath
        }

        val cachedBanner = bannerCacheFile(context, game)
        val fallbackBannerPath = if (cachedBanner.exists() && cachedBanner.length() > 0L) {
            cachedBanner.absolutePath
        } else {
            null
        }

        val gameTdbId = game.getGameTdbId()
        val key = "${game.getGameId()}_${region}"
        if (inFlight.add(key)) {
            val useGameTdb = try {
                BooleanSetting.MAIN_USE_GAME_COVERS.boolean
            } catch (_: Throwable) {
                true
            }
            executor.execute {
                try {
                    var updated = false
                    if (useGameTdb && gameTdbId.isNotBlank()) {
                        updated = downloadCover(
                            CoverHelper.buildGameTDBUrl(game, region),
                            cachedCover
                        )
                        if (!updated && region != "EN") {
                            updated = downloadCover(
                                CoverHelper.buildGameTDBUrl(game, "EN"),
                                cachedCover
                            )
                        }
                    }
                    if (!updated && fallbackBannerPath == null) {
                        updated = extractBanner(game, cachedBanner)
                    }
                    if (updated) {
                        mainHandler.post { onLoaded() }
                    }
                } finally {
                    inFlight.remove(key)
                }
            }
        }

        return fallbackBannerPath
    }

    /**
     * Returns the cached store cover for [item], or null while it downloads. The cover is fetched
     * from the Libretro box art repository for the given platform ("gc" or "wii").
     */
    fun resolveStoreCoverPath(
        context: Context,
        item: StoreCatalog.StoreItem,
        platform: String,
        onLoaded: () -> Unit
    ): String? {
        val key = "store_${platform}_${item.title.hashCode()}"
        resolvedPaths[key]?.let { return it }
        val now = System.currentTimeMillis()
        val failExpiry = failedUntil[key]
        if (failExpiry != null && now < failExpiry) {
            return null
        }
        if (inFlight.add(key)) {
            val appCtx = context.applicationContext
            val url = StoreCatalog.buildLibretroBoxartUrl(item.title, platform)
            executor.execute {
                try {
                    val dir = cacheDir(appCtx)
                    val file = File(dir, "$key.png")
                    if (file.exists() && file.length() > 0L) {
                        if (isValidImage(file)) {
                            resolvedPaths[key] = file.absolutePath
                            mainHandler.post { onLoaded() }
                            return@execute
                        }
                        file.delete()
                    }
                    val failFile = File(dir, "$key.fail")
                    if (failFile.exists() && System.currentTimeMillis() - failFile.lastModified() < FAIL_RETRY_MS) {
                        failedUntil[key] = failFile.lastModified() + FAIL_RETRY_MS
                        return@execute
                    }
                    if (downloadCover(url, file)) {
                        failFile.delete()
                        failedUntil.remove(key)
                        resolvedPaths[key] = file.absolutePath
                        mainHandler.post { onLoaded() }
                    } else {
                        failFile.writeText("failed")
                        failedUntil[key] = System.currentTimeMillis() + FAIL_RETRY_MS
                    }
                } finally {
                    inFlight.remove(key)
                }
            }
        }
        return null
    }

    fun clearCache(context: Context): Int {
        resolvedPaths.clear()
        failedUntil.clear()
        val dir = cacheDir(context)
        val files = dir.listFiles() ?: return 0
        var deleted = 0
        for (file in files) {
            if (file.delete()) deleted++
        }
        return deleted
    }

    private fun downloadCover(urlString: String, outFile: File): Boolean {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                connectTimeout = 6000
                readTimeout = 8000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "Dolphin-XMB/1.0")
            }
            if (conn.responseCode != HttpURLConnection.HTTP_OK) return false
            val tmp = File(outFile.parentFile, "${outFile.name}.tmp")
            conn.inputStream.use { input ->
                FileOutputStream(tmp).use { output ->
                    input.copyTo(output)
                }
            }
            if (tmp.length() > 100L && isValidImage(tmp)) {
                tmp.renameTo(outFile)
            } else {
                tmp.delete()
                false
            }
        } catch (_: Throwable) {
            false
        } finally {
            conn?.disconnect()
        }
    }

    private fun isValidImage(file: File): Boolean {
        if (!file.isFile || file.length() == 0L) return false
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            bounds.outWidth > 0 && bounds.outHeight > 0
        } catch (_: Throwable) {
            false
        }
    }

    private fun extractBanner(game: GameFile, outFile: File): Boolean {
        return try {
            val w = game.getBannerWidth()
            val h = game.getBannerHeight()
            if (w <= 0 || h <= 0) return false
            val pixels = game.getBanner()
            if (pixels.isEmpty() || pixels.size < w * h) return false
            val bmp = Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
            val tmp = File(outFile.parentFile, "${outFile.name}.tmp")
            FileOutputStream(tmp).use { out ->
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            bmp.recycle()
            if (tmp.length() > 0L) {
                tmp.renameTo(outFile)
            } else {
                tmp.delete()
                false
            }
        } catch (_: Throwable) {
            false
        }
    }
}
