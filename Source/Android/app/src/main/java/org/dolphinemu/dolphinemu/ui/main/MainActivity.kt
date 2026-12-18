// SPDX-License-Identifier: GPL-2.0-or-later

package org.dolphinemu.dolphinemu.ui.main

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.provider.DocumentsContract
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.lifecycleScope
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout.OnRefreshListener
import org.dolphinemu.dolphinemu.BuildConfig
import org.dolphinemu.dolphinemu.R
import org.dolphinemu.dolphinemu.activities.EmulationActivity
import org.dolphinemu.dolphinemu.features.settings.model.AchievementModel
import org.dolphinemu.dolphinemu.features.settings.model.BooleanSetting
import org.dolphinemu.dolphinemu.features.settings.model.IntSetting
import org.dolphinemu.dolphinemu.features.settings.model.NativeConfig
import org.dolphinemu.dolphinemu.features.settings.model.StringSetting
import org.dolphinemu.dolphinemu.features.settings.ui.MenuTag
import org.dolphinemu.dolphinemu.features.settings.ui.SettingsActivity
import org.dolphinemu.dolphinemu.fragments.GridOptionDialogFragment
import org.dolphinemu.dolphinemu.model.GameFile
import org.dolphinemu.dolphinemu.model.GameFileCache
import org.dolphinemu.dolphinemu.services.GameFileCacheManager
import org.dolphinemu.dolphinemu.ui.platform.Platform
import android.text.InputType
import android.widget.EditText
import org.dolphinemu.dolphinemu.ui.xmb.PrefsHelper
import org.dolphinemu.dolphinemu.ui.xmb.StoreCatalog
import org.dolphinemu.dolphinemu.ui.xmb.TorrentStoreManager
import org.dolphinemu.dolphinemu.ui.xmb.Xmb
import org.dolphinemu.dolphinemu.ui.xmb.XmbCategoryBar
import org.dolphinemu.dolphinemu.ui.xmb.XmbClockPanel
import org.dolphinemu.dolphinemu.ui.xmb.XmbCoverLoader
import org.dolphinemu.dolphinemu.ui.xmb.XmbDialog
import org.dolphinemu.dolphinemu.ui.xmb.XmbGamepadNavigator
import org.dolphinemu.dolphinemu.ui.xmb.XmbIconView
import org.dolphinemu.dolphinemu.ui.xmb.XmbItem
import org.dolphinemu.dolphinemu.ui.xmb.XmbItemList
import org.dolphinemu.dolphinemu.ui.xmb.XmbCheats
import org.dolphinemu.dolphinemu.ui.xmb.XmbConvert
import org.dolphinemu.dolphinemu.ui.xmb.XmbGpuDrivers
import org.dolphinemu.dolphinemu.ui.xmb.XmbSettings
import org.dolphinemu.dolphinemu.ui.xmb.XmbSettingsLaunchers
import org.dolphinemu.dolphinemu.ui.xmb.XmbSettingsScreen
import org.dolphinemu.dolphinemu.ui.xmb.XmbSound
import org.dolphinemu.dolphinemu.ui.xmb.XmbToast
import org.dolphinemu.dolphinemu.ui.xmb.XmbWaveBackground
import org.dolphinemu.dolphinemu.utils.AfterDirectoryInitializationRunner
import org.dolphinemu.dolphinemu.utils.DirectoryInitialization
import org.dolphinemu.dolphinemu.utils.PermissionsHandler
import org.dolphinemu.dolphinemu.utils.StartupHandler
import org.dolphinemu.dolphinemu.utils.ThemeHelper
import org.dolphinemu.dolphinemu.utils.WiiUtils
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

class MainActivity : AppCompatActivity(), MainView, OnRefreshListener, ThemeProvider {
    companion object {
        private const val CAT_GAMES = 0
        private const val CAT_STORE = 1
        private const val CAT_ACHIEVEMENTS = 2
        private const val CAT_SETTINGS = 3
        private const val CATEGORY_COUNT = 4
    }

    override var themeId = 0

    private val presenter = MainPresenter(this, this)

    private lateinit var rootLayout: FrameLayout
    private lateinit var waveBackground: XmbWaveBackground
    private lateinit var categoryBar: XmbCategoryBar
    private lateinit var itemList: XmbItemList
    private lateinit var clockPanel: XmbClockPanel
    private lateinit var gamepadNav: XmbGamepadNavigator

    private val categoryLabels = listOf("Jogos", "Loja", "Conquistas", "Ajustes")
    private val categoryIcons = listOf(
        "xmb/menu/gamecube.png",
        Xmb.ICON_NETWORK,
        Xmb.ICON_ACHIEVEMENTS,
        Xmb.ICON_UI
    )

    private var currentCategory = CAT_GAMES
    private val categorySelection = IntArray(CATEGORY_COUNT)
    private val currentItems = mutableListOf<XmbItem>()
    private val displayedGames = mutableListOf<GameFile?>()
    private var versionString = ""
    private var isRefreshing = false
    private var directoriesInitialized = false

    private var pendingConvertCallback: ((String) -> Unit)? = null
    private var pendingDriverCallback: ((Uri) -> Unit)? = null
    private var storeCoverRefreshScheduled = false

    private val settingsLaunchers = XmbSettingsLaunchers(this) { path ->
        XmbSettingsScreen.onPathPicked(path)
    }

    private val convertSaveLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uri = result.data?.data
        if (result.resultCode == Activity.RESULT_OK && uri != null) {
            pendingConvertCallback?.invoke(uri.toString())
        }
        pendingConvertCallback = null
    }

    private val driverInstallLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) pendingDriverCallback?.invoke(uri)
        pendingDriverCallback = null
    }

    private data class TaggedStoreItem(val item: StoreCatalog.StoreItem, val tag: String)

    private val storeItemsGc = mutableListOf<StoreCatalog.StoreItem>()
    private val storeItemsWii = mutableListOf<StoreCatalog.StoreItem>()
    private val storeItemsAll = mutableListOf<TaggedStoreItem>()
    private var storeCachedTorrentBytes: ByteArray? = null
    private var storeLoading = false
    private var storeError: String? = null
    private var storeFilterQuery = ""

    private val storeListener = object : TorrentStoreManager.Listener {
        override fun onDownloadsUpdated() {
            runOnUiThread { if (currentCategory == CAT_STORE) rebuildItems() }
        }

        override fun onDownloadCompleted(task: TorrentStoreManager.DownloadTask) {
            runOnUiThread {
                XmbToast.show(this@MainActivity, "Extraído em Dolphin/: ${task.title}", Xmb.ICON_GAMES, longDuration = true)
                ensureDolphinFolderRegistered()
                GameFileCacheManager.startRescan()
                rebuildItems()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen().setKeepOnScreenCondition { !DirectoryInitialization.areDolphinDirectoriesReady() }

        ThemeHelper.setTheme(this)
        enableEdgeToEdge()

        super.onCreate(savedInstanceState)

        buildXmbUi()
        setContentView(rootLayout)
        hideSystemUi()

        TorrentStoreManager.init(this)
        TorrentStoreManager.addListener(storeListener)
        loadCachedOrFetchStore()
        ensureNotificationPermissionForStore()

        presenter.onCreate()

        if (savedInstanceState == null) {
            StartupHandler.HandleInit(this)
            AfterDirectoryInitializationRunner().runWithLifecycle(this) {
                ThemeHelper.setCorrectTheme(this)
            }
        }
        if (!DirectoryInitialization.isWaitingForWriteAccess(this)) {
            AfterDirectoryInitializationRunner()
                .runWithLifecycle(this) { startDolphinFrontend() }
        }
    }

    override fun onResume() {
        ThemeHelper.setCorrectTheme(this)
        super.onResume()
        hideSystemUi()

        if (DirectoryInitialization.shouldStart(this)) {
            DirectoryInitialization.start(this)
            AfterDirectoryInitializationRunner()
                .runWithLifecycle(this) { startDolphinFrontend() }
        }

        presenter.onResume()
        updateStatusText()
        rebuildItems()
    }

    override fun onStop() {
        super.onStop()
        if (isChangingConfigurations) {
            MainPresenter.skipRescanningLibrary()
        } else if (DirectoryInitialization.areDolphinDirectoriesReady()) {
            NativeConfig.save(NativeConfig.LAYER_BASE)
        }
    }

    override fun onDestroy() {
        XmbSettingsScreen.close()
        TorrentStoreManager.removeListener(storeListener)
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            hideSystemUi()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (::gamepadNav.isInitialized && gamepadNav.onKeyDown(event.keyCode, event)) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (::gamepadNav.isInitialized && gamepadNav.onGenericMotionEvent(event)) {
            return true
        }
        return super.dispatchGenericMotionEvent(event)
    }

    private fun buildXmbUi() {
        rootLayout = FrameLayout(this).apply {
            setBackgroundColor(Xmb.BG_TOP)
            keepScreenOn = true
        }

        waveBackground = XmbWaveBackground(this)
        rootLayout.addView(waveBackground, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        // Horizontal category axis (aligned at clock height)
        categoryBar = XmbCategoryBar(this).apply {
            setCategories(categoryLabels, categoryIcons)
            onCategorySelected = { index -> selectCategory(index) }
        }
        val catParams = FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP).apply {
            topMargin = Xmb.dp(this@MainActivity, 14f)
        }
        rootLayout.addView(categoryBar, catParams)

        // Top-right PS3 clock & date panel (above category bar in z-order)
        clockPanel = XmbClockPanel(this).apply {
            setPadding(0, Xmb.dp(context, 12f), Xmb.dp(context, 22f), 0)
        }
        rootLayout.addView(
            clockPanel,
            FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.END)
        )

        // Vertical item list
        itemList = XmbItemList(this).apply {
            onSelectionChanged = { pos ->
                if (currentCategory in 0 until CATEGORY_COUNT) {
                    categorySelection[currentCategory] = pos
                }
            }
            onItemActivated = { pos ->
                currentItems.getOrNull(pos)?.action?.invoke()
            }
            onItemLongClick = { pos ->
                displayedGames.getOrNull(pos)?.let { game ->
                    showGameOptionsDialog(game)
                }
            }
        }
        val listParams = FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT).apply {
            topMargin = Xmb.dp(this@MainActivity, 134f)
            bottomMargin = Xmb.dp(this@MainActivity, 44f)
        }
        rootLayout.addView(itemList, listParams)

        // Bottom XMB button legend
        val legend = buildLegend()
        rootLayout.addView(
            legend,
            FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM)
        )

        gamepadNav = XmbGamepadNavigator(
            context = this,
            categoryBar = categoryBar,
            itemList = itemList,
            onCancel = { showExitConfirmDialog() }
        )

        updateStatusText()
        rebuildItems()
    }

    private fun buildLegend(): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            setPadding(
                Xmb.dp(context, 20f),
                Xmb.dp(context, 6f),
                Xmb.dp(context, 24f),
                Xmb.dp(context, 12f)
            )
        }
        bar.addView(legendChip(Xmb.BUTTON_A, "Confirmar"))
        bar.addView(legendText("X", "Opções"))
        bar.addView(legendText("L1 / R1", "Categoria"))
        bar.addView(legendChip(Xmb.BUTTON_B, "Sair"))
        return bar
    }

    private fun legendChip(iconAsset: String, label: String): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Xmb.dp(context, 14f), 0, 0, 0)
            val icon = XmbIconView(context, iconAsset)
            val size = Xmb.dp(context, 18f)
            addView(icon, LinearLayout.LayoutParams(size, size))
            val tv = TextView(context).apply {
                text = label
                textSize = 11.5f
                typeface = Xmb.regular(context)
                setTextColor(Xmb.TEXT_CC)
                Xmb.shadow(this)
                setPadding(Xmb.dp(context, 6f), 0, 0, 0)
            }
            addView(tv)
        }
    }

    private fun legendText(keyLabel: String, label: String): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Xmb.dp(context, 14f), 0, 0, 0)
            val chip = TextView(context).apply {
                text = keyLabel
                textSize = 10f
                typeface = Xmb.bold(context)
                setTextColor(Color.WHITE)
                background = Xmb.squareBackground(context, active = false, fillAlpha = 0x26)
                setPadding(
                    Xmb.dp(context, 6f),
                    Xmb.dp(context, 1f),
                    Xmb.dp(context, 6f),
                    Xmb.dp(context, 1f)
                )
            }
            addView(chip)
            val tv = TextView(context).apply {
                text = label
                textSize = 11.5f
                typeface = Xmb.regular(context)
                setTextColor(Xmb.TEXT_CC)
                Xmb.shadow(this)
                setPadding(Xmb.dp(context, 6f), 0, 0, 0)
            }
            addView(tv)
        }
    }

    private fun selectCategory(index: Int) {
        if (index !in 0 until CATEGORY_COUNT) return
        currentCategory = index
        if (index == CAT_STORE && storeItemsAll.isEmpty() && !storeLoading) {
            loadCachedOrFetchStore()
        }
        rebuildItems()
    }

    private fun rebuildItems() {
        if (!::itemList.isInitialized) return
        displayedGames.clear()
        val items = buildCategoryItems(currentCategory)
        currentItems.clear()
        currentItems.addAll(items)
        val sel = categorySelection[currentCategory].coerceIn(0, (items.size - 1).coerceAtLeast(0))
        categorySelection[currentCategory] = sel
        itemList.setItems(items, sel)
    }

    private fun buildCategoryItems(category: Int): MutableList<XmbItem> {
        val list = mutableListOf<XmbItem>()
        when (category) {
            CAT_GAMES -> addAllGames(list)
            CAT_STORE -> addStoreItems(list)
            CAT_ACHIEVEMENTS -> addAchievementItems(list)
            CAT_SETTINGS -> addSettingItems(list)
        }
        return list
    }

    private fun addAllGames(list: MutableList<XmbItem>) {
        val games = if (DirectoryInitialization.areDolphinDirectoriesReady()) {
            GameFileCacheManager.getGameFiles().value?.toList().orEmpty()
        } else {
            emptyList()
        }
        val titleDb = GameFileCacheManager.getTitleDatabase()

        val sorted = games.sortedBy { it.getTitle(titleDb).lowercase(Locale.getDefault()) }
        for (game in sorted) {
            displayedGames.add(game)
            val platform = Platform.fromInt(game.getPlatform())
            val platformBadge = when (platform) {
                Platform.GAMECUBE, Platform.TRIFORCE -> "GC"
                Platform.WII -> "WII"
                Platform.WIIWARE, Platform.ELF_DOL -> "WW"
            }
            val title = game.getTitle(titleDb).ifBlank { game.getGameId() }
            val company = game.getCompany().takeIf { it.isNotBlank() }
            val id = game.getGameId()
            val discInfo = if (game.getDiscNumber() > 0) " • Disco ${game.getDiscNumber() + 1}" else ""
            val subtitle = listOfNotNull(platformBadge, company, id, game.getFileFormatName().takeIf { it.isNotBlank() })
                .joinToString(" • ") + discInfo
            val coverPath = XmbCoverLoader.resolveCoverPath(this, game) {
                if (currentCategory == CAT_GAMES) {
                    rebuildItems()
                }
            }
            list.add(
                XmbItem(
                    title = title,
                    subtitle = subtitle,
                    badge = platformBadge,
                    coverPath = coverPath,
                    iconAsset = Xmb.ICON_GAME
                ) {
                    launchGame(game)
                }
            )
        }
    }

    private fun addStoreItems(list: MutableList<XmbItem>) {
        fun addStoreRow(
            title: String,
            subtitle: String,
            badge: String = "•",
            icon: String? = Xmb.ICON_NETWORK,
            coverPath: String? = null,
            subtitleIconAsset: String? = null,
            progress: Float? = null,
            action: () -> Unit
        ) {
            displayedGames.add(null)
            list.add(
                XmbItem(
                    title = title,
                    subtitle = subtitle,
                    badge = badge,
                    iconAsset = icon,
                    coverPath = coverPath,
                    subtitleIconAsset = subtitleIconAsset,
                    progress = progress,
                    action = action
                )
            )
        }

        val allTasks = TorrentStoreManager.getAllTasks()
        val pendingCount = allTasks.count { it.state != TorrentStoreManager.DownloadState.COMPLETED }
        val completedCount = allTasks.count { it.state == TorrentStoreManager.DownloadState.COMPLETED }

        if (pendingCount > 0) {
            addStoreRow(
                title = "Gerenciador de downloads",
                subtitle = "$pendingCount pendente(s) • $completedCount concluído(s) • Extrai ZIP automaticamente",
                badge = "$pendingCount",
                icon = Xmb.ICON_UPDATES
            ) {
                showDownloadManagerDialog()
            }
        }

        addStoreRow(
            title = if (storeFilterQuery.isBlank()) "Buscar na Loja" else "Filtro: \"$storeFilterQuery\" (tocar para mudar)",
            subtitle = "Todos os jogos (${storeItemsAll.size}) • GameCube e Wii",
            badge = "?",
            icon = Xmb.ICON_SCRAPER
        ) {
            showStoreFilterDialog()
        }

        if (storeError != null) {
            addStoreRow(
                title = "Erro ao carregar catálogo",
                subtitle = storeError ?: "",
                badge = "!",
                icon = Xmb.ICON_ABOUT
            ) {
                loadCachedOrFetchStore()
            }
        }

        val query = storeFilterQuery.trim().lowercase(Locale.getDefault())
        val filtered = if (query.isEmpty()) {
            storeItemsAll
        } else {
            storeItemsAll.filter {
                it.item.title.lowercase(Locale.getDefault()).contains(query) ||
                    it.tag.lowercase(Locale.getDefault()).contains(query)
            }
        }

        val displayLimit = 60
        for (entry in filtered.take(displayLimit)) {
            val item = entry.item
            val sizeLabel = if (item.sizeBytes > 0L) {
                String.format(Locale.getDefault(), "%.1f MB", item.sizeBytes / (1024.0 * 1024.0))
            } else {
                "RVZ"
            }
            val sub = listOfNotNull(entry.tag, item.region.takeIf { it.isNotBlank() }, sizeLabel).joinToString(" • ")
            val coverPath = XmbCoverLoader.resolveStoreCoverPath(
                context = this,
                item = item,
                platform = entry.tag.lowercase(Locale.US)
            ) {
                scheduleStoreCoverRefresh()
            }
            addStoreRow(
                title = item.title,
                subtitle = sub,
                badge = entry.tag,
                icon = if (entry.tag == "WII") "xmb/placeholders/wii.png" else "xmb/placeholders/gamecube.png",
                coverPath = coverPath,
                subtitleIconAsset = if (item.hasAchievements) Xmb.ICON_ACHIEVEMENTS else null
            ) {
                val dlDirPath = PrefsHelper.getStoreDownloadDir(this).absolutePath
                XmbDialog.show(
                    activity = this,
                    title = item.title,
                    iconAsset = if (entry.tag == "WII") "xmb/placeholders/wii.png" else "xmb/placeholders/gamecube.png",
                    message = "Baixar ${item.fileName} ($sizeLabel)?\n\nO ZIP será extraído automaticamente em:\n$dlDirPath",
                    primaryLabel = "Baixar",
                    onPrimary = {
                        ensureStorageAccessForStore {
                            ensureNotificationPermissionForStore()
                            TorrentStoreManager.startDownload(
                                context = this,
                                title = item.title,
                                fileName = item.fileName,
                                filePathInTorrent = item.filePathInTorrent,
                                fileIndex = item.fileIndex,
                                totalBytes = item.sizeBytes,
                                sourceUrl = item.sourceUrl,
                                isHttpDirect = item.isHttpDirect,
                                romDetailUrl = item.romDetailUrl,
                                cachedTorrentBytes = storeCachedTorrentBytes,
                                platform = entry.tag.lowercase(Locale.US),
                                coverPath = coverPath
                            )
                            XmbToast.show(this, "Download adicionado: ${item.title}", Xmb.ICON_NETWORK)
                            rebuildItems()
                        }
                    },
                    secondaryLabel = "Cancelar"
                )
            }
        }
        if (filtered.size > displayLimit) {
            addStoreRow(
                title = "+ ${filtered.size - displayLimit} jogos ocultos",
                subtitle = "Use \"Buscar na Loja\" para filtrar",
                badge = "...",
                icon = Xmb.ICON_SCRAPER
            ) {
                showStoreFilterDialog()
            }
        }
    }

    private fun scheduleStoreCoverRefresh() {
        if (storeCoverRefreshScheduled) return
        storeCoverRefreshScheduled = true
        itemList.postDelayed({
            storeCoverRefreshScheduled = false
            if (currentCategory == CAT_STORE) rebuildItems()
        }, 500L)
    }

    private fun rebuildMergedStoreCatalog() {
        storeItemsAll.clear()
        for (item in storeItemsGc) {
            storeItemsAll.add(TaggedStoreItem(item, "GC"))
        }
        for (item in storeItemsWii) {
            storeItemsAll.add(TaggedStoreItem(item, "WII"))
        }
        storeItemsAll.sortBy { it.item.title.lowercase(Locale.getDefault()) }
    }

    private fun showDownloadManagerDialog() {
        val tasks = TorrentStoreManager.getAllTasks()
        if (tasks.isEmpty()) {
            val dir = PrefsHelper.getStoreDownloadDir(this).absolutePath
            XmbDialog.show(
                activity = this,
                title = "Gerenciador de downloads",
                iconAsset = Xmb.ICON_UPDATES,
                message = "Nenhum download na fila.\n\nOs jogos baixados em ZIP serão extraídos automaticamente para:\n$dir",
                primaryLabel = "Voltar"
            )
            return
        }
        val labels = tasks.map { task ->
            val pct = (task.progress * 100f).toInt().coerceIn(0, 100)
            val status = when {
                task.isExtracting -> "Extraindo ZIP"
                task.state == TorrentStoreManager.DownloadState.DOWNLOADING -> "Baixando $pct%"
                task.state == TorrentStoreManager.DownloadState.PAUSED -> "Pausado $pct%"
                task.state == TorrentStoreManager.DownloadState.COMPLETED -> "Concluído"
                task.state == TorrentStoreManager.DownloadState.QUEUED -> "Na fila"
                task.state == TorrentStoreManager.DownloadState.FETCHING_METADATA -> "Metadados..."
                else -> "Erro"
            }
            "${task.title} — $status"
        }.toTypedArray()

        XmbDialog.showItems(
            activity = this,
            title = "Gerenciador de downloads",
            iconAsset = Xmb.ICON_UPDATES,
            items = labels,
            selectedIndex = 0,
            cancelLabel = "Voltar"
        ) { idx ->
            tasks.getOrNull(idx)?.let { showTaskActionsDialog(it) }
        }
    }

    private fun showTaskActionsDialog(task: TorrentStoreManager.DownloadTask) {
        val options = mutableListOf<String>()
        when (task.state) {
            TorrentStoreManager.DownloadState.DOWNLOADING,
            TorrentStoreManager.DownloadState.QUEUED,
            TorrentStoreManager.DownloadState.FETCHING_METADATA -> {
                if (!task.isExtracting) {
                    options.add("Pausar")
                    options.add("Cancelar e apagar parcial")
                }
            }
            TorrentStoreManager.DownloadState.PAUSED,
            TorrentStoreManager.DownloadState.ERROR -> {
                options.add("Retomar")
                options.add("Cancelar e apagar parcial")
            }
            TorrentStoreManager.DownloadState.COMPLETED -> {
                options.add("Remover da lista")
            }
        }
        if (options.isEmpty()) return
        XmbDialog.showItems(
            activity = this,
            title = task.title,
            iconAsset = Xmb.ICON_UPDATES,
            items = options.toTypedArray(),
            selectedIndex = 0,
            cancelLabel = "Voltar",
            onCancel = { showDownloadManagerDialog() }
        ) { choice ->
            when (options[choice]) {
                "Pausar" -> TorrentStoreManager.pauseDownload(task.key)
                "Retomar" -> TorrentStoreManager.resumeDownload(this, task.key)
                "Cancelar e apagar parcial" -> TorrentStoreManager.cancelDownload(task.key, deletePartialFile = true)
                "Remover da lista" -> TorrentStoreManager.cancelDownload(task.key, deletePartialFile = false)
            }
            rebuildItems()
            showDownloadManagerDialog()
        }
    }

    private val requestNotificationPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> }

    private fun ensureNotificationPermissionForStore() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestNotificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun ensureStorageAccessForStore(onAllowed: () -> Unit) {
        if (PrefsHelper.hasStoragePermission(this)) {
            PrefsHelper.getStoreDownloadDir(this)
            onAllowed()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            XmbDialog.show(
                activity = this,
                title = "Permissão de armazenamento",
                iconAsset = Xmb.ICON_FOLDER,
                message = "Para extrair os jogos diretamente na pasta Dolphin/ na raiz do aparelho, conceda acesso a todos os arquivos.",
                primaryLabel = "Abrir ajustes",
                onPrimary = {
                    try {
                        val intent = Intent(
                            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                            Uri.parse("package:$packageName")
                        )
                        startActivity(intent)
                    } catch (_: Throwable) {
                        startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                    }
                },
                secondaryLabel = "Continuar mesmo assim",
                onSecondary = {
                    PrefsHelper.getStoreDownloadDir(this)
                    onAllowed()
                }
            )
            return
        }
        onAllowed()
    }

    private fun ensureDolphinFolderRegistered() {
        try {
            if (!DirectoryInitialization.areDolphinDirectoriesReady()) return
            val dir = PrefsHelper.getStoreDownloadDir(this)
            if (dir.exists()) {
                GameFileCache.addGameFolder(dir.absolutePath)
            }
        } catch (_: Throwable) {}
    }

    private fun loadCachedOrFetchStore() {
        Thread {
            val gc = StoreCatalog.loadCachedForPlatform(this, "gc")
            val wii = StoreCatalog.loadCachedForPlatform(this, "wii")
            runOnUiThread {
                if (gc != null && gc.items.isNotEmpty()) {
                    storeItemsGc.clear()
                    storeItemsGc.addAll(gc.items)
                }
                if (wii != null && wii.items.isNotEmpty()) {
                    storeItemsWii.clear()
                    storeItemsWii.addAll(wii.items)
                }
                rebuildMergedStoreCatalog()
                storeError = null
                if (currentCategory == CAT_STORE) rebuildItems()
            }
        }.start()
    }

    private fun showStoreFilterDialog() {
        val input = EditText(this).apply {
            setText(storeFilterQuery)
            hint = "Ex: Mario, Zelda, Metroid..."
            inputType = InputType.TYPE_CLASS_TEXT
            setTextColor(Color.WHITE)
            setHintTextColor(0x88FFFFFF.toInt())
        }
        XmbDialog.styleInput(this, input)
        XmbDialog.show(
            activity = this,
            title = "Buscar na Loja",
            iconAsset = Xmb.ICON_SCRAPER,
            customContent = input,
            primaryLabel = "Filtrar",
            onPrimary = {
                storeFilterQuery = input.text?.toString()?.trim() ?: ""
                if (currentCategory == CAT_STORE) rebuildItems()
            },
            neutralLabel = "Limpar",
            onNeutral = {
                storeFilterQuery = ""
                if (currentCategory == CAT_STORE) rebuildItems()
            },
            secondaryLabel = "Cancelar"
        )
    }

    private fun addAchievementItems(list: MutableList<XmbItem>) {
        val ready = DirectoryInitialization.areDolphinDirectoriesReady()
        val loggedIn = ready && StringSetting.ACHIEVEMENTS_API_TOKEN.string.isNotEmpty()
        val username = if (ready) StringSetting.ACHIEVEMENTS_USERNAME.string else ""

        displayedGames.add(null)
        if (loggedIn) {
            list.add(
                XmbItem(
                    title = "Sair da conta ($username)",
                    subtitle = "Conectado ao RetroAchievements • Toque para desconectar",
                    badge = "ON",
                    iconAsset = Xmb.ICON_ACHIEVEMENTS
                ) {
                    XmbDialog.show(
                        activity = this,
                        title = "RetroAchievements",
                        iconAsset = Xmb.ICON_ACHIEVEMENTS,
                        message = "Deseja sair da conta \"$username\"?",
                        primaryLabel = "Sair",
                        onPrimary = {
                            AchievementModel.logout()
                            NativeConfig.save(NativeConfig.LAYER_BASE)
                            XmbSound.select(this)
                            XmbToast.show(this, "Desconectado do RetroAchievements", Xmb.ICON_ACHIEVEMENTS)
                            rebuildItems()
                        },
                        secondaryLabel = "Cancelar"
                    )
                }
            )
        } else {
            list.add(
                XmbItem(
                    title = "Login RetroAchievements",
                    subtitle = if (username.isNotBlank()) "Usuário salvo: $username • Toque para entrar" else "Entrar com usuário e senha",
                    badge = "›",
                    iconAsset = Xmb.ICON_ACHIEVEMENTS
                ) {
                    if (!DirectoryInitialization.areDolphinDirectoriesReady()) {
                        XmbToast.show(this, "Aguarde a inicialização do Dolphin...", Xmb.ICON_ACHIEVEMENTS)
                    } else {
                        showAchievementLoginDialog()
                    }
                }
            )
        }

        displayedGames.add(null)
        list.add(
            XmbItem(
                title = "Configurações de conquistas",
                subtitle = "Hardcore, Encore, indicadores, som e mais",
                badge = "•",
                iconAsset = Xmb.ICON_SYSTEM
            ) {
                XmbSettings.showAchievements(this)
            }
        )
    }

    private fun showAchievementLoginDialog() {
        val container = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val usernameInput = EditText(this).apply {
            hint = "Usuário do RetroAchievements"
            inputType = InputType.TYPE_CLASS_TEXT
            setText(StringSetting.ACHIEVEMENTS_USERNAME.string)
        }
        XmbDialog.styleInput(this, usernameInput)
        val passwordInput = EditText(this).apply {
            hint = "Senha"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        XmbDialog.styleInput(this, passwordInput)
        container.addView(usernameInput, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        container.addView(passwordInput, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = Xmb.dp(this@MainActivity, 8f)
        })

        XmbDialog.show(
            activity = this,
            title = "Login RetroAchievements",
            iconAsset = Xmb.ICON_ACHIEVEMENTS,
            customContent = container,
            primaryLabel = "Entrar",
            dismissOnPrimary = false,
            onPrimary = { dialog ->
                val username = usernameInput.text?.toString()?.trim().orEmpty()
                val password = passwordInput.text?.toString().orEmpty()
                if (username.isEmpty() || password.isEmpty()) {
                    XmbToast.show(this, "Preencha usuário e senha", Xmb.ICON_ACHIEVEMENTS)
                } else {
                    StringSetting.ACHIEVEMENTS_USERNAME.setString(
                        NativeConfig.LAYER_BASE_OR_CURRENT, username
                    )
                    lifecycleScope.launch {
                        if (AchievementModel.asyncLogin(password)) {
                            NativeConfig.save(NativeConfig.LAYER_BASE)
                            dialog.dismiss()
                            XmbSound.select(this@MainActivity)
                            XmbToast.show(
                                this@MainActivity,
                                "Login realizado com sucesso",
                                Xmb.ICON_ACHIEVEMENTS
                            )
                            rebuildItems()
                        } else {
                            XmbToast.show(
                                this@MainActivity,
                                "Falha no login",
                                Xmb.ICON_ACHIEVEMENTS
                            )
                        }
                    }
                }
            },
            secondaryLabel = "Cancelar"
        )
    }

    private fun addToolItemsToSettings(list: MutableList<XmbItem>) {
        fun addTool(title: String, subtitle: String, icon: String, action: () -> Unit) {
            displayedGames.add(null)
            list.add(XmbItem(title = title, subtitle = subtitle, badge = "•", iconAsset = icon, action = action))
        }

        addTool("Adicionar pasta de jogos", "Selecionar diretório com ISOs/RVZs", Xmb.ICON_FOLDER) {
            AfterDirectoryInitializationRunner().runWithLifecycle(this) {
                presenter.launchFileListActivity()
            }
        }
        addTool("Abrir arquivo", "Iniciar um jogo diretamente", Xmb.ICON_GAME) {
            presenter.handleOptionSelection(R.id.menu_open_file, this)
        }
        addTool("Atualizar biblioteca", "Reescanear todas as pastas configuradas", Xmb.ICON_SCRAPER) {
            onRefresh()
            XmbToast.show(this, "Atualizando biblioteca...", Xmb.ICON_SCRAPER)
        }
        addTool("Netplay", "Jogar online com outros jogadores", Xmb.ICON_NETWORK) {
            presenter.handleOptionSelection(R.id.menu_netplay, this)
        }
        val wiiMenuSub = if (DirectoryInitialization.areDolphinDirectoriesReady() && WiiUtils.isSystemMenuInstalled()) {
            val label = if (WiiUtils.isSystemMenuvWii()) "vWii" else "Wii"
            "$label System Menu ${WiiUtils.getSystemMenuVersion()} instalado"
        } else {
            "Abrir o System Menu do Wii"
        }
        addTool("System Menu do Wii", wiiMenuSub, Xmb.ICON_CONSOLE) {
            presenter.handleOptionSelection(R.id.menu_load_wii_system_menu, this)
        }
        addTool("Atualização online do Wii", "Baixar atualização do sistema Wii", Xmb.ICON_UPDATE_CHECK) {
            presenter.handleOptionSelection(R.id.menu_online_system_update, this)
        }
        addTool("Instalar WAD", "Instalar canal ou arquivo WAD no Wii", Xmb.ICON_DISC_INGAME) {
            presenter.handleOptionSelection(R.id.menu_install_wad, this)
        }
        addTool("Importar save do Wii", "Restaurar data.bin na NAND", Xmb.ICON_SAVESTATE_INGAME) {
            presenter.handleOptionSelection(R.id.menu_import_wii_save, this)
        }
        addTool("Importar backup da NAND", "Restaurar nand.bin do Wii", Xmb.ICON_SYSTEM) {
            presenter.handleOptionSelection(R.id.menu_import_nand_backup, this)
        }
        addTool("Limpar cache de capas XMB", "Apagar capas e banners em cache", Xmb.ICON_UPDATES) {
            val removed = XmbCoverLoader.clearCache(this)
            XmbToast.show(this, "$removed capa(s) removida(s) do cache", Xmb.ICON_UPDATES)
            rebuildItems()
        }
        addTool("Sobre o Dolphin", versionString.ifBlank { "Informações do emulador" }, Xmb.ICON_ABOUT) {
            XmbDialog.show(
                activity = this,
                title = "Dolphin XMB",
                iconAsset = Xmb.ICON_ABOUT,
                message = buildString {
                    append("Versão: ${versionString.ifBlank { BuildConfig.VERSION_NAME }}")
                    append("\nBranch: ${BuildConfig.BRANCH}")
                    append("\nCommit: ${BuildConfig.GIT_HASH.take(10)}")
                    append("\n\nFrontend PS3 XMB integrada ao core Dolphin (GameCube / Wii).")
                },
                primaryLabel = "Fechar"
            )
        }
        addTool("Sair", "Fechar o Dolphin XMB", Xmb.ICON_QUIT) {
            showExitConfirmDialog()
        }
    }

    private fun addSettingItems(list: MutableList<XmbItem>) {
        fun addNativeSetting(title: String, subtitle: String, icon: String, action: () -> Unit) {
            displayedGames.add(null)
            list.add(XmbItem(title = title, subtitle = subtitle, badge = "›", iconAsset = icon, action = action))
        }

        addNativeSetting("Geral", "Dual core, cheats, fastmem e disco", Xmb.ICON_SYSTEM) {
            XmbSettings.showGeneral(this)
        }
        addNativeSetting("Gráficos", "Backend (Vulkan/OpenGL), proporção, shaders e FPS", Xmb.ICON_GRAPHICS_INGAME) {
            XmbSettings.showGraphics(this)
        }
        addNativeSetting("Aprimoramentos", "Resolução interna, MSAA, anisotropia e widescreen", Xmb.ICON_FASTFORWARD_INGAME) {
            XmbSettings.showEnhancements(this)
        }
        addNativeSetting("Hacks gráficos", "Desempenho e correções de EFB/XFB", Xmb.ICON_ADVANCED) {
            XmbSettings.showHacks(this)
        }
        addNativeSetting("Áudio", "DSP HLE, volume e preenchimento de lacunas", Xmb.ICON_SOUND) {
            XmbSettings.showAudio(this)
        }
        addNativeSetting("GameCube", "Idioma, BIOS/IPL e Memory Card", "xmb/menu/gamecube.png") {
            XmbSettings.showGameCube(this)
        }
        addNativeSetting("Wii", "Cartão SD, Wiimote e idioma", Xmb.ICON_CONSOLE) {
            XmbSettings.showWii(this)
        }
        addNativeSetting("Drivers de GPU", "Selecionar driver Turnip / Vulkan custom", Xmb.ICON_UPDATES) {
            XmbGpuDrivers.show(this) { onPicked ->
                pendingDriverCallback = onPicked
                driverInstallLauncher.launch(arrayOf("*/*"))
            }
        }
        addNativeSetting("Controles GameCube", "Mapear GCPad 1", Xmb.ICON_CONTROLLERS) {
            XmbSettingsScreen.open(this, MenuTag.GCPAD_TYPE, null, 0, true, settingsLaunchers)
        }
        addNativeSetting("Controles Wii", "Mapear Wiimote 1", Xmb.ICON_CONTROLLER_INGAME) {
            XmbSettingsScreen.open(this, MenuTag.WIIMOTE, null, 0, true, settingsLaunchers)
        }
        addNativeSetting("Pastas", "Diretórios de jogos e arquivos", Xmb.ICON_FOLDER) {
            XmbSettingsScreen.open(this, MenuTag.CONFIG_PATHS, null, 0, true, settingsLaunchers)
        }
        addNativeSetting("Configurações avançadas (Dolphin)", "Menu completo do emulador", Xmb.ICON_ADVANCED) {
            XmbSettingsScreen.open(this, MenuTag.SETTINGS, null, 0, true, settingsLaunchers)
        }
        addToolItemsToSettings(list)
    }

    private fun launchGame(game: GameFile) {
        XmbSound.launch(this)
        val paths = GameFileCacheManager.findSecondDiscAndGetPaths(game)
        EmulationActivity.launch(this, paths, false)
    }

    private fun showGameOptionsDialog(game: GameFile) {
        val titleDb = GameFileCacheManager.getTitleDatabase()
        val title = game.getTitle(titleDb).ifBlank { game.getGameId() }
        val platform = Platform.fromInt(game.getPlatform())
        val isWii = platform == Platform.WII || platform == Platform.WIIWARE || platform == Platform.ELF_DOL

        val options = mutableListOf(
            "Jogar",
            "Configurações do jogo",
            "Cheats",
            "Detalhes"
        )
        if (game.shouldAllowConversion()) {
            options.add("Converter arquivo")
        }
        options.add("Apagar jogo")

        XmbDialog.showItems(
            activity = this,
            title = title,
            iconAsset = Xmb.ICON_GAMES,
            items = options.toTypedArray(),
            selectedIndex = 0
        ) { chosen ->
            when (options[chosen]) {
                "Jogar" -> launchGame(game)
                "Configurações do jogo" -> XmbSettingsScreen.open(
                    this,
                    MenuTag.SETTINGS,
                    game.getGameId(),
                    game.getRevision(),
                    isWii,
                    settingsLaunchers
                )
                "Cheats" -> XmbCheats.show(
                    this,
                    game.getGameId(),
                    game.getGameTdbId(),
                    game.getRevision()
                )
                "Detalhes" -> showGameDetailsDialog(game, title)
                "Converter arquivo" -> XmbConvert.show(this, game) { intent, callback ->
                    pendingConvertCallback = callback
                    convertSaveLauncher.launch(intent)
                }
                "Apagar jogo" -> confirmDeleteGame(game, title)
            }
        }
    }

    private fun confirmDeleteGame(game: GameFile, title: String) {
        val path = game.getPath()
        XmbDialog.show(
            activity = this,
            title = "Apagar jogo",
            iconAsset = Xmb.ICON_GAMES,
            message = "Apagar \"$title\"?\n\nArquivo: $path\n\nO arquivo será removido do armazenamento. Não pode ser desfeito.",
            primaryLabel = "Apagar",
            onPrimary = { deleteGame(game, title) },
            secondaryLabel = "Cancelar"
        )
    }

    private fun deleteGame(game: GameFile, title: String) {
        val path = game.getPath()
        val deleted = try {
            if (path.startsWith("content://")) {
                val uri = Uri.parse(path)
                try {
                    DocumentsContract.deleteDocument(contentResolver, uri)
                    true
                } catch (_: Throwable) {
                    contentResolver.delete(uri, null, null) > 0
                }
            } else {
                val filePath = if (path.startsWith("file://")) {
                    Uri.parse(path).path ?: path
                } else {
                    path
                }
                File(filePath).delete()
            }
        } catch (_: Throwable) {
            false
        }
        if (deleted) {
            XmbToast.show(this, "Jogo apagado: $title", Xmb.ICON_GAMES)
            GameFileCacheManager.startRescan()
            rebuildItems()
        } else {
            XmbToast.show(this, "Não foi possível apagar o jogo", Xmb.ICON_ABOUT)
        }
    }

    private fun showGameDetailsDialog(game: GameFile, title: String) {
        val sizeMb = String.format(Locale.getDefault(), "%.1f MB", game.getFileSize() / (1024.0 * 1024.0))
        val msg = buildString {
            append("ID: ${game.getGameId()}")
            if (game.getGameTdbId().isNotBlank()) append("\nGameTDB: ${game.getGameTdbId()}")
            if (game.getCompany().isNotBlank()) append("\nEmpresa: ${game.getCompany()}")
            if (game.getFileFormatName().isNotBlank()) append("\nFormato: ${game.getFileFormatName()}")
            append("\nTamanho: $sizeMb")
            append("\nRevisão: ${game.getRevision()}")
            if (game.getDescription().isNotBlank()) {
                append("\n\n${game.getDescription()}")
            }
        }
        XmbDialog.show(
            activity = this,
            title = title,
            iconAsset = Xmb.ICON_ABOUT,
            message = msg,
            primaryLabel = "Fechar"
        )
    }

    private fun showExitConfirmDialog() {
        XmbDialog.show(
            activity = this,
            title = "Sair do Dolphin",
            iconAsset = Xmb.ICON_QUIT,
            message = "Deseja encerrar o emulador?",
            primaryLabel = "Sair",
            onPrimary = { finish() },
            secondaryLabel = "Cancelar"
        )
    }

    private fun updateStatusText() {
        // Top status label removed for clean XMB layout
    }

    // Don't call this before DirectoryInitialization completes.
    private fun startDolphinFrontend() {
        if (directoriesInitialized) {
            showGames()
            return
        }
        directoriesInitialized = true

        currentCategory = CAT_GAMES
        categoryBar.select(CAT_GAMES, notify = false)

        ensureDolphinFolderRegistered()
        showGames()
        GameFileCacheManager.startLoad()
    }

    private fun hideSystemUi() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let { controller ->
                controller.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                controller.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_FULLSCREEN
                )
        }
    }

    /**
     * MainView
     */
    override fun setVersionString(version: String) {
        versionString = version
        updateStatusText()
    }

    override fun launchSettingsActivity(menuTag: MenuTag?) {
        SettingsActivity.launch(this, menuTag)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == PermissionsHandler.REQUEST_CODE_WRITE_PERMISSION) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_DENIED) {
                PermissionsHandler.setWritePermissionDenied()
            }

            DirectoryInitialization.start(this)
            AfterDirectoryInitializationRunner()
                .runWithLifecycle(this) { startDolphinFrontend() }
        }
    }

    override fun onRefresh() {
        setRefreshing(true)
        GameFileCacheManager.startRescan()
    }

    override fun setRefreshing(refreshing: Boolean) {
        isRefreshing = refreshing
        updateStatusText()
    }

    override fun showGames() {
        if (currentCategory == CAT_GAMES) {
            rebuildItems()
        }
    }

    override fun reloadGrid() {
        rebuildItems()
    }

    override fun showGridOptions() {
        GridOptionDialogFragment().show(supportFragmentManager, "gridOptions")
    }

    override fun setTheme(themeId: Int) {
        super.setTheme(themeId)
        this.themeId = themeId
    }
}
