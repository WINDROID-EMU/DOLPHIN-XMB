// SPDX-License-Identifier: GPL-2.0-or-later

package org.dolphinemu.dolphinemu.ui.xmb

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import org.dolphinemu.dolphinemu.R
import org.dolphinemu.dolphinemu.ui.main.MainActivity
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * Native Android system notifications for XMB Store game downloads (progress, speed, extraction,
 * completion and errors).
 */
object StoreDownloadNotification {

    private const val CHANNEL_ID = "xmb_store_downloads"
    private const val CHANNEL_NAME = "Downloads da Loja XMB"
    private const val BASE_NOTIFICATION_ID = 42000
    private const val THROTTLE_MS = 500L

    private val activeIds = ConcurrentHashMap<String, Int>()
    private val iconCache = ConcurrentHashMap<String, Bitmap>()
    @Volatile
    private var lastSyncMs = 0L

    private fun smallIconFor(task: TorrentStoreManager.DownloadTask): Int =
        if (task.platform.equals("wii", ignoreCase = true)) R.drawable.ic_wii else R.drawable.ic_gamecube

    private fun largeIconFor(context: Context, task: TorrentStoreManager.DownloadTask): Bitmap? {
        iconCache[task.key]?.let { return it }
        val candidates = mutableListOf<File>()
        if (!task.coverPath.isNullOrBlank()) {
            candidates.add(File(task.coverPath))
        }
        val coverDir = File(context.cacheDir, "xmb_covers")
        candidates.add(File(coverDir, "store_${task.platform.lowercase(Locale.US)}_${task.title.hashCode()}.png"))

        for (file in candidates) {
            if (file.isFile && file.length() > 0L) {
                try {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(file.absolutePath, bounds)
                    var sample = 1
                    while (bounds.outWidth / sample > 256 || bounds.outHeight / sample > 256) {
                        sample *= 2
                    }
                    val bmp = BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply {
                        inSampleSize = sample
                    })
                    if (bmp != null) {
                        iconCache[task.key] = bmp
                        return bmp
                    }
                } catch (_: Throwable) {
                }
            }
        }

        val fallbackAsset = if (task.platform.equals("wii", ignoreCase = true)) {
            "xmb/placeholders/wii.png"
        } else {
            "xmb/placeholders/gamecube.png"
        }
        return try {
            context.assets.open(fallbackAsset).use { BitmapFactory.decodeStream(it) }
        } catch (_: Throwable) {
            null
        }
    }

    private fun notificationId(key: String): Int =
        BASE_NOTIFICATION_ID + (abs(key.hashCode()) % 10000)

    private fun canPost(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        }
        return true
    }

    private fun manager(context: Context): NotificationManager? {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                CHANNEL_NAME,
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Progresso e conclusão dos downloads de jogos na Loja XMB"
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }
        return nm
    }

    private fun contentIntent(context: Context): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun syncAll(context: Context?, tasks: Collection<TorrentStoreManager.DownloadTask>, force: Boolean = false) {
        val ctx = context ?: return
        if (!canPost(ctx)) return
        val now = System.currentTimeMillis()
        if (!force && now - lastSyncMs < THROTTLE_MS) return
        lastSyncMs = now

        val nm = manager(ctx) ?: return
        val currentKeys = HashSet<String>(tasks.size)

        for (task in tasks) {
            currentKeys.add(task.key)
            if (task.state == TorrentStoreManager.DownloadState.COMPLETED) {
                continue
            }
            val id = notificationId(task.key)
            activeIds[task.key] = id
            val builder = NotificationCompat.Builder(ctx, CHANNEL_ID)
                .setSmallIcon(smallIconFor(task))
                .setLargeIcon(largeIconFor(ctx, task))
                .setContentTitle(task.title)
                .setContentIntent(contentIntent(ctx))
                .setOnlyAlertOnce(true)
                .setSilent(true)

            when {
                task.isExtracting -> {
                    builder.setContentText("Extraindo arquivos do jogo...")
                        .setProgress(0, 0, true)
                        .setOngoing(true)
                }
                task.state == TorrentStoreManager.DownloadState.QUEUED -> {
                    builder.setContentText("Na fila para baixar...")
                        .setProgress(0, 0, true)
                        .setOngoing(true)
                }
                task.state == TorrentStoreManager.DownloadState.FETCHING_METADATA -> {
                    builder.setContentText("Obtendo metadados do torrent...")
                        .setProgress(0, 0, true)
                        .setOngoing(true)
                }
                task.state == TorrentStoreManager.DownloadState.PAUSED -> {
                    val pct = (task.progress * 100f).toInt().coerceIn(0, 100)
                    builder.setContentText("Pausado • $pct%")
                        .setProgress(100, pct, false)
                        .setOngoing(false)
                }
                task.state == TorrentStoreManager.DownloadState.ERROR -> {
                    builder.setContentTitle("Erro: ${task.title}")
                        .setContentText(task.errorMessage ?: "Falha no download")
                        .setProgress(0, 0, false)
                        .setOngoing(false)
                        .setAutoCancel(true)
                }
                else -> {
                    val pct = (task.progress * 100f).toInt().coerceIn(0, 100)
                    val doneStr = formatBytes(task.downloadedBytes)
                    val totalStr = if (task.totalBytes > 0L) formatBytes(task.totalBytes) else "?"
                    val rateStr = if (task.downloadRateBytesPerSec > 0L) {
                        " • ${formatBytes(task.downloadRateBytesPerSec)}/s"
                    } else {
                        ""
                    }
                    builder.setContentText("$pct% • $doneStr / $totalStr$rateStr")
                        .setProgress(100, pct, task.totalBytes <= 0L)
                        .setOngoing(true)
                }
            }
            nm.notify(id, builder.build())
        }

        // Cancel notifications for tasks that were removed
        val it = activeIds.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next()
            if (!currentKeys.contains(entry.key)) {
                nm.cancel(entry.value)
                it.remove()
            }
        }
    }

    fun notifyCompleted(context: Context?, task: TorrentStoreManager.DownloadTask) {
        val ctx = context ?: return
        if (!canPost(ctx)) return
        val nm = manager(ctx) ?: return
        val id = notificationId(task.key)
        activeIds.remove(task.key)

        val notification = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(smallIconFor(task))
            .setLargeIcon(largeIconFor(ctx, task))
            .setContentTitle(task.title)
            .setContentText("Download concluído e pronto para jogar")
            .setContentIntent(contentIntent(ctx))
            .setProgress(0, 0, false)
            .setOngoing(false)
            .setAutoCancel(true)
            .build()
        nm.notify(id, notification)
    }

    fun cancel(context: Context?, key: String) {
        val ctx = context ?: return
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val id = activeIds.remove(key) ?: notificationId(key)
        nm.cancel(id)
    }

    private fun formatBytes(bytes: Long): String {
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1024.0) {
            String.format(Locale.getDefault(), "%.2f GB", mb / 1024.0)
        } else if (mb >= 1.0) {
            String.format(Locale.getDefault(), "%.1f MB", mb)
        } else {
            String.format(Locale.getDefault(), "%.0f KB", bytes / 1024.0)
        }
    }
}
