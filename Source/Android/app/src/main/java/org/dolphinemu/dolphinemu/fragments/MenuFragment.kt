// SPDX-License-Identifier: GPL-2.0-or-later

package org.dolphinemu.dolphinemu.fragments

import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.text.TextUtils
import android.text.format.DateUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import org.dolphinemu.dolphinemu.NativeLibrary
import org.dolphinemu.dolphinemu.R
import org.dolphinemu.dolphinemu.activities.EmulationActivity
import org.dolphinemu.dolphinemu.features.input.model.view.InputMappingControlSetting
import org.dolphinemu.dolphinemu.features.input.ui.MotionAlertDialog
import org.dolphinemu.dolphinemu.features.settings.model.AchievementModel
import org.dolphinemu.dolphinemu.features.settings.model.BooleanSetting
import org.dolphinemu.dolphinemu.features.settings.model.IntSetting
import org.dolphinemu.dolphinemu.features.settings.model.Settings
import org.dolphinemu.dolphinemu.features.settings.model.StringSetting
import org.dolphinemu.dolphinemu.features.settings.model.view.DateTimeChoiceSetting
import org.dolphinemu.dolphinemu.features.settings.model.view.DirectoryPicker
import org.dolphinemu.dolphinemu.features.settings.model.view.FilePicker
import org.dolphinemu.dolphinemu.features.settings.model.view.FloatSliderSetting
import org.dolphinemu.dolphinemu.features.settings.model.view.HeaderSetting
import org.dolphinemu.dolphinemu.features.settings.model.view.HyperLinkHeaderSetting
import org.dolphinemu.dolphinemu.features.settings.model.view.InputStringSetting
import org.dolphinemu.dolphinemu.features.settings.model.view.IntSliderSetting
import org.dolphinemu.dolphinemu.features.settings.model.view.RunRunnable
import org.dolphinemu.dolphinemu.features.settings.model.view.SettingsItem
import org.dolphinemu.dolphinemu.features.settings.model.view.SingleChoiceSetting
import org.dolphinemu.dolphinemu.features.settings.model.view.SingleChoiceSettingDynamicDescriptions
import org.dolphinemu.dolphinemu.features.settings.model.view.StringSingleChoiceSetting
import org.dolphinemu.dolphinemu.features.settings.model.view.SubmenuSetting
import org.dolphinemu.dolphinemu.features.settings.model.view.SwitchSetting
import org.dolphinemu.dolphinemu.features.settings.ui.MenuTag
import org.dolphinemu.dolphinemu.features.settings.ui.SettingsFragmentPresenter
import org.dolphinemu.dolphinemu.overlay.InputOverlay
import org.dolphinemu.dolphinemu.overlay.InputOverlayPointer
import org.dolphinemu.dolphinemu.services.GameFileCacheManager
import org.dolphinemu.dolphinemu.ui.xmb.Xmb
import org.dolphinemu.dolphinemu.ui.xmb.XmbCheats
import org.dolphinemu.dolphinemu.ui.xmb.XmbDialog
import org.dolphinemu.dolphinemu.ui.xmb.XmbGlyphs
import org.dolphinemu.dolphinemu.ui.xmb.XmbItem
import org.dolphinemu.dolphinemu.ui.xmb.XmbItemList
import org.dolphinemu.dolphinemu.ui.xmb.XmbSettings
import org.dolphinemu.dolphinemu.ui.xmb.XmbSettingsView
import org.dolphinemu.dolphinemu.ui.xmb.XmbSound
import org.dolphinemu.dolphinemu.ui.xmb.XmbToast
import org.dolphinemu.dolphinemu.ui.xmb.XmbWaveBackground
import org.dolphinemu.dolphinemu.utils.InsetsHelper
import java.io.File
import java.util.Locale
import kotlin.math.min

/**
 * ARMSX2-style native XMB in-game side menu:
 * - Dimmed clickable backdrop over the paused game (tap outside to close)
 * - Rounded XMB content panel + vertical category rail (or horizontal rail on portrait)
 * - Peek mode ("Ver tela") to inspect the game behind the panel
 * - Full native functions, save/load slots, cheats, RetroAchievements, overlay controls,
 *   and every Dolphin setting rendered inline.
 */
class MenuFragment : Fragment() {

    private enum class RailTab(val label: String, val iconAsset: String) {
        SESSION("Sessão", Xmb.ICON_FASTFORWARD_INGAME),
        STATES("Estados", Xmb.ICON_SAVESTATE_INGAME),
        GRAPHICS("Gráficos", Xmb.ICON_GRAPHICS_INGAME),
        CONTROLS("Controles", Xmb.ICON_CONTROLLER_INGAME),
        SYSTEM("Sistema", Xmb.ICON_CONSOLE),
        ACHIEVEMENTS("Conquistas", Xmb.ICON_ACHIEVEMENTS_INGAME),
        SETTINGS("Ajustes", Xmb.ICON_SYSTEM)
    }

    private sealed class Page(val title: String) {
        data class TabRoot(val tab: RailTab) : Page(tab.label.uppercase(Locale.getDefault()))
        data class SaveSlots(val save: Boolean) : Page(if (save) "SALVAR ESTADO" else "CARREGAR ESTADO")
        data object OverlayToggleButtons : Page("BOTÕES NA TELA")
        data object OverlayChooseController : Page("ESCOLHER CONTROLE")
        data class SettingsMenu(
            val label: String,
            val menuTag: MenuTag,
            val extras: Bundle? = null,
            val gameId: String? = null,
            val revision: Int = 0
        ) : Page(label.uppercase(Locale.getDefault()))
    }

    private var cutInset = 0
    private var rootFrame: FrameLayout? = null
    private var backdropView: View? = null
    private var panelShell: LinearLayout? = null
    private var peekPill: TextView? = null
    private var categoryView: TextView? = null
    private var titleView: TextView? = null
    private var itemList: XmbItemList? = null
    private val railTabViews = mutableMapOf<RailTab, FrameLayout>()

    private var currentTab: RailTab = RailTab.SESSION
    private var peeking = false
    private var items: List<XmbItem> = emptyList()

    private val stack = mutableListOf<Page>(Page.TabRoot(RailTab.SESSION))
    private val selectionStack = mutableListOf<Int>()

    private var activeSettings: Settings? = null
    private var activeSettingsView: XmbSettingsView? = null
    private var pendingPicker: FilePicker? = null
    private var suppressNextSettingsRender = false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val context = requireContext()
        val dm = resources.displayMetrics
        val landscape = dm.widthPixels > dm.heightPixels

        val root = FrameLayout(context)
        rootFrame = root

        // 1. Dimmed clickable backdrop (tap outside to close, just like ARMSX2)
        val backdrop = View(context).apply {
            setBackgroundColor(0x9E000000.toInt())
            isClickable = true
            setOnClickListener {
                XmbSound.back(context)
                (activity as? EmulationActivity)?.closeInGameMenu()
            }
        }
        backdropView = backdrop
        root.addView(
            backdrop,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        // 2. Side shell (content card + icon rail), matching ARMSX2's ~64% landscape / ~94% portrait width
        val shellWidth = if (landscape) {
            min((dm.widthPixels * 0.64f).toInt(), Xmb.dp(context, 860f))
        } else {
            (dm.widthPixels * 0.94f).toInt()
        }

        val shell = LinearLayout(context).apply {
            orientation = if (landscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            isClickable = true
            setOnClickListener { }
        }
        panelShell = shell

        // Main rounded XMB card
        val cardRadius = Xmb.dp(context, 22f).toFloat()
        val cardFrame = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                cornerRadius = cardRadius
                setColor(0xE80A182E.toInt())
                setStroke(Xmb.dp(context, 1f), 0x55FFFFFF)
            }
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, v.width, v.height, cardRadius)
                }
            }
            clipToOutline = true
        }
        cardFrame.addView(
            XmbWaveBackground(context),
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        val cardBody = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        // Card header: Game title + subtitle/back + Peek & Resume pills
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                Xmb.dp(context, 16f),
                Xmb.dp(context, 12f),
                Xmb.dp(context, 12f),
                Xmb.dp(context, 10f)
            )
        }
        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setOnClickListener {
                if (stack.size > 1) popPage()
            }
        }
        val cat = TextView(context).apply {
            text = "SESSÃO"
            textSize = 9.5f
            typeface = Xmb.regular(context)
            letterSpacing = 0.18f
            setTextColor(0xBBFFFFFF.toInt())
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            Xmb.shadow(this)
        }
        categoryView = cat
        titleCol.addView(cat)

        val title = TextView(context).apply {
            textSize = 14.5f
            typeface = Xmb.bold(context)
            setTextColor(Color.WHITE)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, Xmb.dp(context, 2f), 0, 0)
            Xmb.shadow(this)
        }
        titleView = title
        titleCol.addView(title)
        header.addView(
            titleCol,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )

        header.addView(makeHeaderPill("Ver tela", 0x33FFFFFF) { setPeeking(true) })
        header.addView(
            makeHeaderPill("Retomar", 0x4478D2FF) {
                XmbSound.select(context)
                (activity as? EmulationActivity)?.closeInGameMenu()
            }.apply {
                (layoutParams as? LinearLayout.LayoutParams)?.leftMargin = Xmb.dp(context, 6f)
            }
        )

        cardBody.addView(
            header,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        cardBody.addView(
            View(context).apply { setBackgroundColor(0x33FFFFFF) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
        )

        val list = XmbItemList(context, compact = true).apply {
            onItemActivated = { index ->
                this@MenuFragment.items.getOrNull(index)?.action?.invoke()
            }
        }
        itemList = list
        cardBody.addView(
            list,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        )
        cardFrame.addView(
            cardBody,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        // Vertical (landscape) or horizontal (portrait) Rail matching ARMSX2 MenuRail
        val railCard = buildRailView(landscape, cardRadius)

        if (landscape) {
            shell.addView(
                cardFrame,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            )
            shell.addView(
                railCard,
                LinearLayout.LayoutParams(Xmb.dp(context, 68f), ViewGroup.LayoutParams.MATCH_PARENT).apply {
                    leftMargin = Xmb.dp(context, 8f)
                }
            )
        } else {
            shell.addView(
                railCard,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Xmb.dp(context, 60f)).apply {
                    bottomMargin = Xmb.dp(context, 8f)
                }
            )
            shell.addView(
                cardFrame,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            )
        }

        val shellLp = FrameLayout.LayoutParams(shellWidth, ViewGroup.LayoutParams.MATCH_PARENT).apply {
            gravity = Gravity.START
            val m = Xmb.dp(context, 10f)
            setMargins(m, m, m, m)
        }
        root.addView(shell, shellLp)

        // 3. Floating "Mostrar menu" pill when peeking (just like ARMSX2)
        val pill = TextView(context).apply {
            text = "☰  Mostrar menu"
            textSize = 12f
            typeface = Xmb.bold(context)
            setTextColor(Color.WHITE)
            setPadding(Xmb.dp(context, 14f), Xmb.dp(context, 9f), Xmb.dp(context, 14f), Xmb.dp(context, 9f))
            background = GradientDrawable().apply {
                cornerRadius = Xmb.dp(context, 16f).toFloat()
                setColor(0xE00A182E.toInt())
                setStroke(Xmb.dp(context, 1f), 0x8878D2FF.toInt())
            }
            visibility = View.GONE
            setOnClickListener { setPeeking(false) }
        }
        peekPill = pill
        root.addView(
            pill,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                val m = Xmb.dp(context, 14f)
                setMargins(m, m, m, m)
            }
        )

        return root
    }

    private fun makeHeaderPill(text: String, bgColor: Int, onClick: () -> Unit): TextView {
        val context = requireContext()
        val tv = TextView(context).apply {
            this.text = text
            textSize = 11f
            typeface = Xmb.bold(context)
            setTextColor(Color.WHITE)
            setPadding(Xmb.dp(context, 10f), Xmb.dp(context, 5f), Xmb.dp(context, 10f), Xmb.dp(context, 5f))
            background = GradientDrawable().apply {
                cornerRadius = Xmb.dp(context, 14f).toFloat()
                setColor(bgColor)
                setStroke(Xmb.dp(context, 1f), 0x55FFFFFF)
            }
            setOnClickListener { onClick() }
        }
        tv.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        return tv
    }

    private fun buildRailView(landscape: Boolean, cornerRadius: Float): View {
        val context = requireContext()
        val railContainer = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                this.cornerRadius = cornerRadius
                setColor(0xDC081324.toInt())
                setStroke(Xmb.dp(context, 1f), 0x44FFFFFF)
            }
        }
        val strip = LinearLayout(context).apply {
            orientation = if (landscape) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            val pad = Xmb.dp(context, 6f)
            setPadding(pad, pad, pad, pad)
        }

        railTabViews.clear()
        val btnSize = Xmb.dp(context, if (landscape) 50f else 46f)
        val iconSize = Xmb.dp(context, if (landscape) 28f else 24f)
        for (tab in RailTab.entries) {
            val btn = FrameLayout(context).apply {
                contentDescription = tab.label
                setOnClickListener { selectRailTab(tab) }
            }
            val iv = ImageView(context).apply {
                XmbGlyphs.bitmap(context, tab.iconAsset)?.let { setImageBitmap(it) }
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            btn.addView(
                iv,
                FrameLayout.LayoutParams(iconSize, iconSize).apply { gravity = Gravity.CENTER }
            )
            val lp = LinearLayout.LayoutParams(btnSize, btnSize).apply {
                val gap = Xmb.dp(context, 4f)
                if (landscape) setMargins(0, gap, 0, gap) else setMargins(gap, 0, gap, 0)
            }
            strip.addView(btn, lp)
            railTabViews[tab] = btn
        }

        val scroller = if (landscape) {
            ScrollView(context).apply {
                isVerticalScrollBarEnabled = false
                isFillViewport = true
                addView(strip, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
        } else {
            android.widget.HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                isFillViewport = true
                addView(strip, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
            }
        }
        railContainer.addView(
            scroller,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        updateRailHighlight()
        return railContainer
    }

    private fun updateRailHighlight() {
        val context = requireContext()
        val r = Xmb.dp(context, 15f).toFloat()
        for ((tab, btn) in railTabViews) {
            val active = tab == currentTab
            btn.background = GradientDrawable().apply {
                cornerRadius = r
                setColor(if (active) 0x5578D2FF else 0x22FFFFFF)
                setStroke(
                    Xmb.dp(context, if (active) 1.5f else 1f),
                    if (active) 0xFF78D2FF.toInt() else 0x33FFFFFF
                )
            }
            btn.alpha = if (active) 1f else 0.72f
        }
    }

    private fun selectRailTab(tab: RailTab) {
        if (peeking) setPeeking(false)
        if (currentTab == tab && stack.size == 1) return
        currentTab = tab
        activeSettings?.close()
        activeSettings = null
        activeSettingsView = null
        stack.clear()
        selectionStack.clear()
        stack.add(Page.TabRoot(tab))
        updateRailHighlight()
        XmbSound.scroll(requireContext())
        renderCurrentPage(selection = 0)
    }

    private fun setPeeking(peek: Boolean) {
        peeking = peek
        backdropView?.visibility = if (peek) View.GONE else View.VISIBLE
        panelShell?.visibility = if (peek) View.GONE else View.VISIBLE
        peekPill?.visibility = if (peek) View.VISIBLE else View.GONE
        XmbSound.select(requireContext())
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val title = requireArguments().getString(KEY_TITLE, null)
        if (title != null) {
            titleView?.text = title
        }
        applyInsets(view)
        renderCurrentPage(selection = 0)
    }

    private fun applyInsets(root: View) {
        val shell = panelShell ?: return
        val dm = resources.displayMetrics
        val landscape = dm.widthPixels > dm.heightPixels
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, windowInsets ->
            val cutInsets = windowInsets.getInsets(WindowInsetsCompat.Type.displayCutout())
            cutInset = cutInsets.left
            val lp = shell.layoutParams as FrameLayout.LayoutParams
            val m = Xmb.dp(requireContext(), 10f)
            val bottom = if (InsetsHelper.getBottomPaddingRequired(requireActivity()) > 0) {
                cutInsets.bottom + InsetsHelper.getNavigationBarHeight(requireContext())
            } else {
                cutInsets.bottom + m
            }
            lp.setMargins(cutInsets.left + m, cutInsets.top + m, m, bottom)
            shell.layoutParams = lp
            val shellW = if (landscape) {
                min((dm.widthPixels * 0.64f).toInt(), Xmb.dp(requireContext(), 860f))
            } else {
                cutInsets.left
            }
            NativeLibrary.SetObscuredPixelsLeft(shellW)
            windowInsets
        }
    }

    override fun onResume() {
        super.onResume()
        renderCurrentPage(selection = itemList?.selectedIndex ?: 0)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        NativeLibrary.SetObscuredPixelsLeft(cutInset)
        activeSettings?.close()
        activeSettings = null
        activeSettingsView = null
        railTabViews.clear()
        itemList = null
        categoryView = null
        titleView = null
        panelShell = null
        backdropView = null
        peekPill = null
        rootFrame = null
        items = emptyList()
    }

    fun onBackPressed(): Boolean {
        if (peeking) {
            setPeeking(false)
            return true
        }
        if (stack.size > 1) {
            popPage()
            return true
        }
        return false
    }

    fun onSettingsPathPicked(path: String) {
        val picker = pendingPicker ?: return
        val settings = activeSettings ?: return
        picker.setSelectedValue(settings, path)
        settings.saveSettings()
        pendingPicker = null
        renderCurrentPage(selection = itemList?.selectedIndex ?: 0)
    }

    private fun pushPage(page: Page) {
        selectionStack.add(itemList?.selectedIndex ?: 0)
        stack.add(page)
        XmbSound.select(requireContext())
        renderCurrentPage(selection = 0)
    }

    private fun popPage() {
        if (stack.size <= 1) return
        val popped = stack.removeAt(stack.lastIndex)
        if (popped is Page.SettingsMenu && stack.lastOrNull() !is Page.SettingsMenu) {
            activeSettings?.close()
            activeSettings = null
            activeSettingsView = null
        }
        val prevSel = if (selectionStack.isEmpty()) 0 else selectionStack.removeAt(selectionStack.lastIndex)
        XmbSound.back(requireContext())
        renderCurrentPage(selection = prevSel)
    }

    private fun renderCurrentPage(selection: Int) {
        val page = stack.lastOrNull() ?: Page.TabRoot(currentTab)
        categoryView?.text = if (stack.size > 1) "‹ VOLTAR • ${page.title}" else page.title
        when (page) {
            is Page.TabRoot -> when (page.tab) {
                RailTab.SESSION -> renderSessionTab(selection)
                RailTab.STATES -> renderStatesTab(selection)
                RailTab.GRAPHICS -> renderGraphicsTab(selection)
                RailTab.CONTROLS -> renderControlsTab(selection)
                RailTab.SYSTEM -> renderSystemTab(selection)
                RailTab.ACHIEVEMENTS -> renderAchievementsTab(selection)
                RailTab.SETTINGS -> renderSettingsTab(selection)
            }
            is Page.SaveSlots -> renderSaveSlots(page.save, selection)
            Page.OverlayToggleButtons -> renderOverlayToggleButtons(selection)
            Page.OverlayChooseController -> renderOverlayChooseController(selection)
            is Page.SettingsMenu -> renderSettingsMenu(page, selection)
        }
    }

    private fun buildBackRow(out: MutableList<XmbItem>) {
        out.add(
            XmbItem(
                title = "‹ Voltar",
                subtitle = "Retornar ao nível anterior",
                badge = "‹",
                iconAsset = null
            ) {
                popPage()
            }
        )
    }

    private fun resolveGameMeta(): Triple<String?, String, Int> {
        val activity = requireActivity() as EmulationActivity
        val firstPath = activity.getGamePaths()?.firstOrNull()
        val gameFile = firstPath?.let { p ->
            GameFileCacheManager.getGameFiles().value?.firstOrNull { it.getPath() == p }
        }
        val gameId = gameFile?.getGameId()
            ?: if (NativeLibrary.IsGameMetadataValid()) NativeLibrary.GetCurrentGameID() else null
        val tdbId = gameFile?.getGameTdbId() ?: (gameId ?: "")
        val revision = gameFile?.getRevision() ?: 0
        return Triple(gameId, tdbId, revision)
    }

    private fun renderSessionTab(selection: Int) {
        val list = itemList ?: return
        val activity = requireActivity() as EmulationActivity
        val wii = requireArguments().getBoolean(KEY_WII, true)
        val paused = EmulationActivity.hasUserPausedEmulation
        val savestatesEnabled = BooleanSetting.MAIN_ENABLE_SAVESTATES.boolean
        val hardcore = AchievementModel.isHardcoreModeActive()
        val out = mutableListOf<XmbItem>()

        fun add(title: String, subtitle: String, icon: String, action: () -> Unit) {
            out.add(XmbItem(title = title, subtitle = subtitle, badge = "•", iconAsset = icon) {
                XmbSound.select(requireContext())
                action()
            })
        }

        if (paused) {
            add("Continuar emulação", "Retomar o jogo agora", Xmb.ICON_FASTFORWARD_INGAME) {
                activity.handleMenuAction(EmulationActivity.MENU_ACTION_UNPAUSE_EMULATION)
                activity.closeInGameMenu()
            }
        } else {
            add("Pausar emulação", "Pausar a execução do jogo", Xmb.ICON_FASTFORWARD_INGAME) {
                activity.handleMenuAction(EmulationActivity.MENU_ACTION_PAUSE_EMULATION)
                renderSessionTab(list.selectedIndex)
            }
        }

        if (savestatesEnabled) {
            add("Salvar rápido", "Salvar no slot rápido (Q)", Xmb.ICON_SAVESTATE_INGAME) {
                activity.handleMenuAction(EmulationActivity.MENU_ACTION_QUICK_SAVE)
                XmbToast.show(activity, "Estado rápido salvo", Xmb.ICON_SAVESTATE_INGAME)
            }
            add(
                "Carregar rápido",
                if (hardcore) "Bloqueado pelo Modo Hardcore" else "Carregar o último estado rápido",
                Xmb.ICON_SAVESTATE_INGAME
            ) {
                if (hardcore) {
                    XmbToast.show(activity, "Bloqueado pelo Modo Hardcore", Xmb.ICON_ACHIEVEMENTS_INGAME)
                } else {
                    activity.handleMenuAction(EmulationActivity.MENU_ACTION_QUICK_LOAD)
                    activity.closeInGameMenu()
                }
            }
        }

        add("Captura de tela", "Salvar uma imagem da tela", Xmb.ICON_UI) {
            activity.handleMenuAction(EmulationActivity.MENU_ACTION_TAKE_SCREENSHOT)
            XmbToast.show(activity, "Captura de tela salva", Xmb.ICON_UI)
        }

        if (wii) {
            add("Atualizar Wiimotes", "Procurar controles Wii", Xmb.ICON_CONTROLLERS) {
                activity.handleMenuAction(EmulationActivity.MENU_ACTION_REFRESH_WIIMOTES)
                XmbToast.show(activity, "Wiimotes atualizados", Xmb.ICON_CONTROLLERS)
            }
            add("Trocar disco", "Selecionar outro disco do jogo", Xmb.ICON_DISC_INGAME) {
                activity.handleMenuAction(EmulationActivity.MENU_ACTION_CHANGE_DISC)
            }
            if (BooleanSetting.MAIN_EMULATE_SKYLANDER_PORTAL.boolean) {
                add("Portal Skylanders", "Emular o portal", Xmb.ICON_CONSOLE) {
                    activity.handleMenuAction(EmulationActivity.MENU_ACTION_SKYLANDERS)
                }
            }
            if (BooleanSetting.MAIN_EMULATE_INFINITY_BASE.boolean) {
                add("Infinity Base", "Emular a base", Xmb.ICON_CONSOLE) {
                    activity.handleMenuAction(EmulationActivity.MENU_ACTION_INFINITY_BASE)
                }
            }
        }

        add("Reiniciar jogo", "Reiniciar a emulação atual", Xmb.ICON_RESET_INGAME) {
            XmbDialog.show(
                activity = activity,
                title = "Reiniciar jogo",
                iconAsset = Xmb.ICON_RESET_INGAME,
                message = "Deseja reiniciar a emulação atual?",
                primaryLabel = "Reiniciar",
                onPrimary = { activity.handleMenuAction(EmulationActivity.MENU_ACTION_RESET) },
                secondaryLabel = "Cancelar"
            )
        }

        add("Sair do jogo", "Encerrar e voltar para a biblioteca", Xmb.ICON_EXIT_INGAME) {
            XmbDialog.show(
                activity = activity,
                title = "Sair do jogo",
                iconAsset = Xmb.ICON_EXIT_INGAME,
                message = "Deseja encerrar a emulação e voltar para a biblioteca?",
                primaryLabel = "Sair",
                onPrimary = { activity.handleMenuAction(EmulationActivity.MENU_ACTION_EXIT) },
                secondaryLabel = "Cancelar"
            )
        }

        this.items = out
        list.setItems(out, selection)
    }

    private fun renderStatesTab(selection: Int) {
        val list = itemList ?: return
        val savestatesEnabled = BooleanSetting.MAIN_ENABLE_SAVESTATES.boolean
        val hardcore = AchievementModel.isHardcoreModeActive()
        val out = mutableListOf<XmbItem>()

        if (!savestatesEnabled) {
            out.add(
                XmbItem(
                    title = "Save States desativados",
                    subtitle = "Ative em Sistema / Geral para usar slots",
                    badge = "OFF",
                    badgeColor = Xmb.TEXT_DIM,
                    iconAsset = Xmb.ICON_SAVESTATE_INGAME
                ) {
                    selectRailTab(RailTab.SYSTEM)
                }
            )
            this.items = out
            list.setItems(out, 0)
            return
        }

        out.add(
            XmbItem(
                title = "Salvar estado (Slots)",
                subtitle = "Escolher slot 1–6 ou Slot Rápido",
                badge = "›",
                iconAsset = Xmb.ICON_SAVESTATE_INGAME
            ) {
                pushPage(Page.SaveSlots(save = true))
            }
        )
        out.add(
            XmbItem(
                title = "Carregar estado (Slots)",
                subtitle = if (hardcore) "Bloqueado pelo Modo Hardcore" else "Escolher slot 1–6 ou Slot Rápido",
                badge = "›",
                iconAsset = Xmb.ICON_SAVESTATE_INGAME
            ) {
                if (hardcore) {
                    XmbToast.show(requireActivity(), "Bloqueado pelo Modo Hardcore", Xmb.ICON_ACHIEVEMENTS_INGAME)
                } else {
                    pushPage(Page.SaveSlots(save = false))
                }
            }
        )

        val slots = listOf(9 to "Slot Rápido") + (0..5).map { it to "Slot ${it + 1}" }
        for ((slot, label) in slots) {
            val creationTime = NativeLibrary.GetUnixTimeOfStateSlot(slot)
            val occupied = creationTime != 0L
            val sub = if (occupied) {
                DateUtils.getRelativeTimeSpanString(creationTime).toString()
            } else {
                "Slot vazio"
            }
            out.add(
                XmbItem(
                    title = "Salvar $label",
                    subtitle = sub,
                    badge = if (slot == 9) "Q" else "${slot + 1}",
                    iconAsset = Xmb.ICON_SAVESTATE_INGAME
                ) {
                    handleSlotAction(save = true, slot = slot, label = label, occupied = occupied, sub = sub)
                }
            )
        }

        this.items = out
        list.setItems(out, selection)
    }

    private fun renderSaveSlots(save: Boolean, selection: Int) {
        val list = itemList ?: return
        val out = mutableListOf<XmbItem>()
        buildBackRow(out)

        val slots = listOf(9 to "Slot Rápido") + (0..5).map { it to "Slot ${it + 1}" }
        for ((slot, label) in slots) {
            val creationTime = NativeLibrary.GetUnixTimeOfStateSlot(slot)
            val occupied = creationTime != 0L
            val sub = if (occupied) {
                DateUtils.getRelativeTimeSpanString(creationTime).toString()
            } else {
                "Slot vazio"
            }
            out.add(
                XmbItem(
                    title = label,
                    subtitle = sub,
                    badge = if (slot == 9) "Q" else "${slot + 1}",
                    iconAsset = Xmb.ICON_SAVESTATE_INGAME
                ) {
                    handleSlotAction(save = save, slot = slot, label = label, occupied = occupied, sub = sub)
                }
            )
        }

        this.items = out
        list.setItems(out, selection)
    }

    private fun handleSlotAction(save: Boolean, slot: Int, label: String, occupied: Boolean, sub: String) {
        val list = itemList ?: return
        val activity = requireActivity() as EmulationActivity
        XmbSound.select(requireContext())
        if (save) {
            val performSave = {
                NativeLibrary.SaveState(slot)
                XmbToast.show(activity, "$label salvo", Xmb.ICON_SAVESTATE_INGAME)
                list.postDelayed({
                    if (isAdded) renderCurrentPage(list.selectedIndex)
                }, 250L)
                Unit
            }
            if (occupied) {
                XmbDialog.show(
                    activity = activity,
                    title = "Sobrescrever $label?",
                    iconAsset = Xmb.ICON_SAVESTATE_INGAME,
                    message = "Salvo em: $sub",
                    primaryLabel = "Sobrescrever",
                    onPrimary = { performSave() },
                    secondaryLabel = "Cancelar"
                )
            } else {
                performSave()
            }
        } else {
            if (!occupied) {
                XmbToast.show(activity, "$label está vazio", Xmb.ICON_SAVESTATE_INGAME)
            } else {
                NativeLibrary.LoadState(slot)
                activity.closeInGameMenu()
            }
        }
    }

    private fun renderGraphicsTab(selection: Int) {
        val list = itemList ?: return
        val (gameId, _, revision) = resolveGameMeta()
        val out = mutableListOf<XmbItem>()
        fun addTag(title: String, subtitle: String, tag: MenuTag) {
            out.add(XmbItem(title = title, subtitle = subtitle, badge = "›", iconAsset = Xmb.ICON_GRAPHICS_INGAME) {
                pushPage(Page.SettingsMenu(title, tag, null, gameId, revision))
            })
        }
        addTag("Configurações de Vídeo", "Backend, proporção, V-Sync e FPS", MenuTag.GRAPHICS)
        addTag("Aprimoramentos", "Resolução interna, AA, anisotrópico e filtros", MenuTag.ENHANCEMENTS)
        addTag("Hacks de Vídeo", "Otimizações de EFB, XFB e cache de textura", MenuTag.HACKS)
        addTag("Estatísticas", "Exibir FPS, VPS e contadores", MenuTag.STATISTICS)
        addTag("Avançado (Vídeo)", "Wireframe, texturas customizadas e dumps", MenuTag.ADVANCED_GRAPHICS)
        this.items = out
        list.setItems(out, selection)
    }

    private fun renderControlsTab(selection: Int) {
        val list = itemList ?: return
        val activity = requireActivity() as EmulationActivity
        val settings = activity.getEmulationSettings()
        val wii = requireArguments().getBoolean(KEY_WII, true)
        val hasTouchscreen = activity.packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
        val (gameId, _, revision) = resolveGameMeta()
        val out = mutableListOf<XmbItem>()

        if (hasTouchscreen) {
            val showOverlay = BooleanSetting.MAIN_SHOW_INPUT_OVERLAY.boolean
            out.add(
                XmbItem(
                    title = "Mostrar controles na tela",
                    subtitle = if (showOverlay) "Overlay visível" else "Overlay oculto",
                    badge = if (showOverlay) "ON" else "OFF",
                    badgeColor = if (showOverlay) Xmb.ACCENT else Xmb.TEXT_DIM
                ) {
                    BooleanSetting.MAIN_SHOW_INPUT_OVERLAY.setBoolean(settings, !showOverlay)
                    settings.saveSettings()
                    activity.getEmulationFragment()?.refreshInputOverlay()
                    XmbSound.select(requireContext())
                    renderControlsTab(list.selectedIndex)
                }
            )

            out.add(
                XmbItem(
                    title = "Alternar botões na tela",
                    subtitle = "Ativar ou ocultar botões individuais",
                    badge = "›",
                    iconAsset = Xmb.ICON_CONTROLLER_INGAME
                ) {
                    pushPage(Page.OverlayToggleButtons)
                }
            )

            out.add(
                XmbItem(
                    title = "Editar posição dos controles",
                    subtitle = "Arrastar botões na tela",
                    badge = "•",
                    iconAsset = Xmb.ICON_CONTROLLER_INGAME
                ) {
                    XmbSound.select(requireContext())
                    activity.closeInGameMenu()
                    activity.handleMenuAction(EmulationActivity.MENU_ACTION_EDIT_CONTROLS_PLACEMENT)
                }
            )

            val scalePct = IntSetting.MAIN_CONTROL_SCALE.int + 50
            out.add(
                XmbItem(
                    title = "Escala dos controles",
                    subtitle = "$scalePct%",
                    badge = "$scalePct",
                    iconAsset = Xmb.ICON_UI
                ) {
                    XmbSound.select(requireContext())
                    showOverlaySeekDialog(
                        title = "Escala dos controles",
                        min = 0,
                        max = 150,
                        current = IntSetting.MAIN_CONTROL_SCALE.int,
                        format = { "${it + 50}%" },
                        onApply = { v ->
                            IntSetting.MAIN_CONTROL_SCALE.setInt(settings, v)
                            settings.saveSettings()
                            activity.refreshInputOverlayRateLimited()
                            renderControlsTab(list.selectedIndex)
                        }
                    )
                }
            )

            val opacityPct = IntSetting.MAIN_CONTROL_OPACITY.int
            out.add(
                XmbItem(
                    title = "Opacidade dos controles",
                    subtitle = "$opacityPct%",
                    badge = "$opacityPct",
                    iconAsset = Xmb.ICON_UI
                ) {
                    XmbSound.select(requireContext())
                    showOverlaySeekDialog(
                        title = "Opacidade dos controles",
                        min = 0,
                        max = 100,
                        current = opacityPct,
                        format = { "$it%" },
                        onApply = { v ->
                            IntSetting.MAIN_CONTROL_OPACITY.setInt(settings, v)
                            settings.saveSettings()
                            activity.refreshInputOverlayRateLimited()
                            renderControlsTab(list.selectedIndex)
                        }
                    )
                }
            )

            out.add(
                XmbItem(
                    title = "Escolher controle do overlay",
                    subtitle = "Selecionar tipo/porta na tela",
                    badge = "›",
                    iconAsset = Xmb.ICON_CONTROLLERS
                ) {
                    pushPage(Page.OverlayChooseController)
                }
            )

            out.add(
                XmbItem(
                    title = "Botões com trava (Latching)",
                    subtitle = "Manter botões pressionados",
                    badge = "•",
                    iconAsset = Xmb.ICON_CONTROLLER_INGAME
                ) {
                    XmbSound.select(requireContext())
                    activity.handleMenuAction(EmulationActivity.MENU_ACTION_LATCHING_CONTROLS)
                }
            )

            val relCenter = BooleanSetting.MAIN_JOYSTICK_REL_CENTER.boolean
            out.add(
                XmbItem(
                    title = "Joystick relativo ao centro",
                    subtitle = if (relCenter) "Centraliza onde tocar" else "Centro fixo",
                    badge = if (relCenter) "ON" else "OFF",
                    badgeColor = if (relCenter) Xmb.ACCENT else Xmb.TEXT_DIM
                ) {
                    BooleanSetting.MAIN_JOYSTICK_REL_CENTER.setBoolean(settings, !relCenter)
                    settings.saveSettings()
                    XmbSound.select(requireContext())
                    renderControlsTab(list.selectedIndex)
                }
            )

            if (wii) {
                val irEntries = resources.getStringArray(R.array.irModeEntries)
                val irCur = IntSetting.MAIN_IR_MODE.int
                out.add(
                    XmbItem(
                        title = "Modo IR (Ponteiro)",
                        subtitle = irEntries.getOrNull(irCur) ?: "Modo $irCur",
                        badge = "•",
                        iconAsset = Xmb.ICON_CONTROLLERS
                    ) {
                        XmbSound.select(requireContext())
                        XmbDialog.showItems(
                            activity = activity,
                            title = "Modo IR",
                            iconAsset = Xmb.ICON_CONTROLLERS,
                            items = irEntries,
                            selectedIndex = irCur.coerceIn(0, irEntries.lastIndex.coerceAtLeast(0)),
                            cancelLabel = "Cancelar"
                        ) { idx ->
                            IntSetting.MAIN_IR_MODE.setInt(settings, idx)
                            settings.saveSettings()
                            activity.getEmulationFragment()?.refreshOverlayPointer()
                            renderControlsTab(list.selectedIndex)
                        }
                    }
                )

                val buttonArrayId = if (InputOverlay.configuredControllerType == InputOverlay.OVERLAY_WIIMOTE_CLASSIC) {
                    R.array.doubleTapWithClassic
                } else {
                    R.array.doubleTap
                }
                val dtEntries = resources.getStringArray(buttonArrayId)
                val dtVal = IntSetting.MAIN_DOUBLE_TAP_BUTTON.int
                val dtIdx = InputOverlayPointer.DOUBLE_TAP_OPTIONS.indexOf(dtVal).coerceAtLeast(0)
                out.add(
                    XmbItem(
                        title = "Botão de toque duplo",
                        subtitle = dtEntries.getOrNull(dtIdx) ?: "",
                        badge = "•",
                        iconAsset = Xmb.ICON_CONTROLLER_INGAME
                    ) {
                        XmbSound.select(requireContext())
                        XmbDialog.showItems(
                            activity = activity,
                            title = "Toque duplo",
                            iconAsset = Xmb.ICON_CONTROLLER_INGAME,
                            items = dtEntries,
                            selectedIndex = dtIdx.coerceIn(0, dtEntries.lastIndex.coerceAtLeast(0)),
                            cancelLabel = "Cancelar"
                        ) { idx ->
                            val opt = InputOverlayPointer.DOUBLE_TAP_OPTIONS.getOrNull(idx) ?: return@showItems
                            IntSetting.MAIN_DOUBLE_TAP_BUTTON.setInt(settings, opt)
                            settings.saveSettings()
                            activity.getEmulationFragment()?.initInputPointer()
                            renderControlsTab(list.selectedIndex)
                        }
                    }
                )

                val irRecenter = BooleanSetting.MAIN_IR_ALWAYS_RECENTER.boolean
                out.add(
                    XmbItem(
                        title = "Sempre centralizar IR",
                        subtitle = if (irRecenter) "Ativado" else "Desativado",
                        badge = if (irRecenter) "ON" else "OFF",
                        badgeColor = if (irRecenter) Xmb.ACCENT else Xmb.TEXT_DIM
                    ) {
                        BooleanSetting.MAIN_IR_ALWAYS_RECENTER.setBoolean(settings, !irRecenter)
                        settings.saveSettings()
                        activity.getEmulationFragment()?.refreshOverlayPointer()
                        XmbSound.select(requireContext())
                        renderControlsTab(list.selectedIndex)
                    }
                )
            }

            out.add(
                XmbItem(
                    title = "Resetar overlay",
                    subtitle = "Restaurar posições e escala padrão",
                    badge = "!",
                    iconAsset = Xmb.ICON_RESET_INGAME
                ) {
                    XmbSound.select(requireContext())
                    XmbDialog.show(
                        activity = activity,
                        title = "Resetar overlay",
                        iconAsset = Xmb.ICON_RESET_INGAME,
                        message = "Restaurar posição, escala e opacidade padrão dos controles na tela?",
                        primaryLabel = "Resetar",
                        onPrimary = {
                            activity.handleMenuAction(EmulationActivity.MENU_ACTION_RESET_OVERLAY)
                            renderControlsTab(list.selectedIndex)
                        },
                        secondaryLabel = "Cancelar"
                    )
                }
            )
        }

        out.add(
            XmbItem("Controles GameCube", "Mapeamento físico e portas GC", "›", iconAsset = Xmb.ICON_CONTROLLERS) {
                pushPage(Page.SettingsMenu("Controles GameCube", MenuTag.GCPAD_TYPE, null, gameId, revision))
            }
        )
        out.add(
            XmbItem("Controles Wii", "Wiimotes, extensões e sensores", "›", iconAsset = Xmb.ICON_CONTROLLERS) {
                pushPage(Page.SettingsMenu("Controles Wii", MenuTag.WIIMOTE, null, gameId, revision))
            }
        )
        out.add(
            XmbItem("Atalhos (Hotkeys)", "Teclas rápidas de controle", "›", iconAsset = Xmb.ICON_CONTROLLERS) {
                pushPage(Page.SettingsMenu("Atalhos", MenuTag.HOTKEYS, null, gameId, revision))
            }
        )

        this.items = out
        list.setItems(out, selection)
    }

    private fun renderSystemTab(selection: Int) {
        val list = itemList ?: return
        val (gameId, _, revision) = resolveGameMeta()
        val out = mutableListOf<XmbItem>()
        fun addTag(title: String, subtitle: String, icon: String, tag: MenuTag) {
            out.add(XmbItem(title = title, subtitle = subtitle, badge = "›", iconAsset = icon) {
                pushPage(Page.SettingsMenu(title, tag, null, gameId, revision))
            })
        }
        addTag("Geral", "CPU, velocidade de emulação e Save States", Xmb.ICON_SYSTEM, MenuTag.CONFIG_GENERAL)
        addTag("Áudio", "DSP, volume, alongamento e latência", Xmb.ICON_SOUND, MenuTag.CONFIG_AUDIO)
        addTag("GameCube", "Idioma, IPL e Memory Cards", Xmb.ICON_CONSOLE, MenuTag.CONFIG_GAME_CUBE)
        addTag("Wii", "Sistema, barra de sensor e proporção", Xmb.ICON_CONSOLE, MenuTag.CONFIG_WII)
        addTag("Interface", "Tema, OSD e exibição", Xmb.ICON_UI, MenuTag.CONFIG_INTERFACE)
        addTag("Avançado", "Clock override, MMU e JIT", Xmb.ICON_ADVANCED, MenuTag.CONFIG_ADVANCED)
        this.items = out
        list.setItems(out, selection)
    }

    private fun renderAchievementsTab(selection: Int) {
        val list = itemList ?: return
        val activity = requireActivity() as EmulationActivity
        val user = StringSetting.ACHIEVEMENTS_USERNAME.string
        val loggedIn = user.isNotBlank()
        val hardcore = AchievementModel.isHardcoreModeActive()
        val (gameId, gameTdbId, revision) = resolveGameMeta()
        val out = mutableListOf<XmbItem>()

        out.add(
            XmbItem(
                title = if (loggedIn) "Conta: $user" else "Não conectado",
                subtitle = if (loggedIn) "Toque para gerenciar login" else "Entrar no RetroAchievements",
                badge = if (loggedIn) "ON" else "OFF",
                badgeColor = if (loggedIn) Xmb.ACCENT else Xmb.TEXT_DIM,
                iconAsset = Xmb.ICON_ACHIEVEMENTS_INGAME
            ) {
                XmbSound.select(requireContext())
                XmbSettings.showAchievementLogin(activity)
            }
        )

        out.add(
            XmbItem(
                title = "Modo Hardcore",
                subtitle = if (hardcore) "Ativo (savestates/cheats bloqueados)" else "Desativado",
                badge = if (hardcore) "ON" else "OFF",
                badgeColor = if (hardcore) Xmb.ACCENT else Xmb.TEXT_DIM,
                iconAsset = Xmb.ICON_ACHIEVEMENTS_INGAME
            ) {
                pushPage(Page.SettingsMenu("Conquistas", MenuTag.CONFIG_ACHIEVEMENTS))
            }
        )

        out.add(
            XmbItem(
                title = "Configurações de Conquistas",
                subtitle = "Rich Presence, notificações e mais",
                badge = "›",
                iconAsset = Xmb.ICON_SYSTEM
            ) {
                pushPage(Page.SettingsMenu("Conquistas", MenuTag.CONFIG_ACHIEVEMENTS))
            }
        )

        if (!gameId.isNullOrBlank()) {
            out.add(
                XmbItem(
                    title = "Cheats do jogo",
                    subtitle = "Patches, Action Replay e Gecko ($gameId)",
                    badge = "•",
                    iconAsset = Xmb.ICON_CHEATS_INGAME
                ) {
                    XmbSound.select(requireContext())
                    XmbCheats.show(activity, gameId, gameTdbId, revision)
                }
            )
        }

        this.items = out
        list.setItems(out, selection)
    }

    private fun renderSettingsTab(selection: Int) {
        val list = itemList ?: return
        val (gameId, _, revision) = resolveGameMeta()
        val out = mutableListOf<XmbItem>()
        if (!gameId.isNullOrBlank()) {
            out.add(
                XmbItem(
                    title = "Configurações deste jogo",
                    subtitle = "Opções específicas para $gameId",
                    badge = "›",
                    iconAsset = Xmb.ICON_GAMES
                ) {
                    pushPage(Page.SettingsMenu("Jogo ($gameId)", MenuTag.SETTINGS, null, gameId, revision))
                }
            )
        }
        out.add(
            XmbItem(
                title = "Todas as configurações",
                subtitle = "Menu completo do Dolphin (Global)",
                badge = "›",
                iconAsset = Xmb.ICON_SYSTEM
            ) {
                pushPage(Page.SettingsMenu("Todas as configurações", MenuTag.SETTINGS, null, null, 0))
            }
        )
        out.add(
            XmbItem(
                title = "Caminhos e diretórios",
                subtitle = "Pastas de jogos e BIOS",
                badge = "›",
                iconAsset = Xmb.ICON_FOLDER
            ) {
                pushPage(Page.SettingsMenu("Caminhos", MenuTag.CONFIG_PATHS, null, null, 0))
            }
        )
        out.add(
            XmbItem(
                title = "Logs e depuração",
                subtitle = "Registro de eventos do emulador",
                badge = "›",
                iconAsset = Xmb.ICON_ADVANCED
            ) {
                pushPage(Page.SettingsMenu("Logs", MenuTag.CONFIG_LOG, null, null, 0))
            }
        )
        this.items = out
        list.setItems(out, selection)
    }

    private fun showOverlaySeekDialog(
        title: String,
        min: Int,
        max: Int,
        current: Int,
        format: (Int) -> String,
        onApply: (Int) -> Unit
    ) {
        val activity = requireActivity()
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val pad = Xmb.dp(activity, 4f)
            setPadding(pad, pad, pad, pad)
        }
        val valueLabel = TextView(activity).apply {
            text = format(current)
            textSize = 15f
            typeface = Xmb.bold(activity)
            setTextColor(Color.WHITE)
            Xmb.shadow(this)
        }
        val seek = SeekBar(activity).apply {
            this.max = (max - min).coerceAtLeast(1)
            this.progress = (current - min).coerceIn(0, this.max)
        }
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                valueLabel.text = format(min + progress)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        container.addView(valueLabel)
        container.addView(seek)
        XmbDialog.show(
            activity = activity,
            title = title,
            iconAsset = Xmb.ICON_UI,
            customContent = container,
            primaryLabel = "OK",
            onPrimary = { onApply(min + seek.progress) },
            secondaryLabel = "Cancelar"
        )
    }

    private fun renderOverlayToggleButtons(selection: Int) {
        val list = itemList ?: return
        val activity = requireActivity() as EmulationActivity
        val settings = activity.getEmulationSettings()
        val out = mutableListOf<XmbItem>()
        buildBackRow(out)

        val currentController = InputOverlay.configuredControllerType
        val (arrayId, settingBase) = when (currentController) {
            InputOverlay.OVERLAY_GAMECUBE -> R.array.gcpadButtons to "MAIN_BUTTON_TOGGLE_GC_"
            InputOverlay.OVERLAY_WIIMOTE_CLASSIC -> R.array.classicButtons to "MAIN_BUTTON_TOGGLE_CLASSIC_"
            InputOverlay.OVERLAY_WIIMOTE_NUNCHUK -> R.array.nunchukButtons to "MAIN_BUTTON_TOGGLE_WII_"
            else -> R.array.wiimoteButtons to "MAIN_BUTTON_TOGGLE_WII_"
        }
        val labels = resources.getStringArray(arrayId)
        for (i in labels.indices) {
            val boolSetting = BooleanSetting.valueOf(settingBase + i)
            val enabled = boolSetting.boolean
            out.add(
                XmbItem(
                    title = labels[i],
                    subtitle = if (enabled) "Visível" else "Oculto",
                    badge = if (enabled) "ON" else "OFF",
                    badgeColor = if (enabled) Xmb.ACCENT else Xmb.TEXT_DIM
                ) {
                    boolSetting.setBoolean(settings, !enabled)
                    settings.saveSettings()
                    activity.getEmulationFragment()?.refreshInputOverlay()
                    XmbSound.select(requireContext())
                    renderOverlayToggleButtons(list.selectedIndex)
                }
            )
        }

        this.items = out
        list.setItems(out, selection)
    }

    private fun renderOverlayChooseController(selection: Int) {
        val list = itemList ?: return
        val activity = requireActivity() as EmulationActivity
        val settings = activity.getEmulationSettings()
        val out = mutableListOf<XmbItem>()
        buildBackRow(out)

        val candidates = mutableListOf<Pair<String, Int>>()
        candidates.add(getString(R.string.none) to -1)
        val gcPorts = listOf(
            IntSetting.MAIN_SI_DEVICE_0 to (R.string.controller_0 to 0),
            IntSetting.MAIN_SI_DEVICE_1 to (R.string.controller_1 to 1),
            IntSetting.MAIN_SI_DEVICE_2 to (R.string.controller_2 to 2),
            IntSetting.MAIN_SI_DEVICE_3 to (R.string.controller_3 to 3)
        )
        for ((setting, info) in gcPorts) {
            if (setting.int != 0) candidates.add(getString(info.first) to info.second)
        }
        if (NativeLibrary.IsEmulatingWii()) {
            val wiiPorts = listOf(
                IntSetting.WIIMOTE_1_SOURCE to (R.string.wiimote_0 to 4),
                IntSetting.WIIMOTE_2_SOURCE to (R.string.wiimote_1 to 5),
                IntSetting.WIIMOTE_3_SOURCE to (R.string.wiimote_2 to 6),
                IntSetting.WIIMOTE_4_SOURCE to (R.string.wiimote_3 to 7)
            )
            for ((setting, info) in wiiPorts) {
                if (setting.int != 0) candidates.add(getString(info.first) to info.second)
            }
        }

        val controllerSetting = if (NativeLibrary.IsEmulatingWii()) {
            IntSetting.MAIN_OVERLAY_WII_CONTROLLER
        } else {
            IntSetting.MAIN_OVERLAY_GC_CONTROLLER
        }
        val currentValue = controllerSetting.int

        for ((label, value) in candidates) {
            val active = value == currentValue
            out.add(
                XmbItem(
                    title = label,
                    subtitle = if (active) "Selecionado" else "Toque para usar",
                    badge = if (active) "ON" else "•",
                    badgeColor = if (active) Xmb.ACCENT else Xmb.TEXT_DIM
                ) {
                    controllerSetting.setInt(settings, value)
                    settings.saveSettings()
                    activity.getEmulationFragment()?.refreshInputOverlay()
                    XmbSound.select(requireContext())
                    renderOverlayChooseController(list.selectedIndex)
                }
            )
        }

        this.items = out
        list.setItems(out, selection)
    }

    private fun renderSettingsMenu(page: Page.SettingsMenu, selection: Int) {
        val activity = requireActivity() as EmulationActivity
        val wii = requireArguments().getBoolean(KEY_WII, true)

        val settings = activeSettings ?: Settings().also { s ->
            if (page.gameId.isNullOrEmpty()) {
                s.loadSettings(wii)
            } else {
                s.loadSettings(page.gameId, page.revision, wii)
            }
            activeSettings = s
        }

        val view = XmbSettingsView(
            activity = activity,
            currentSettings = settings,
            activityResultLaunchers = activity.xmbSettingsLaunchers,
            onShowList = { rawList ->
                if (suppressNextSettingsRender) {
                    suppressNextSettingsRender = false
                    return@XmbSettingsView
                }
                showSettingsItemsInMenu(page, settings, rawList, selection)
            },
            onOpenSubMenu = { childTag, childExtras ->
                pushPage(Page.SettingsMenu(childTag.toString(), childTag, childExtras, page.gameId, page.revision))
            },
            onShowLogin = { XmbSettings.showAchievementLogin(activity) },
            onShowProfiles = { showProfilesDialog(settings) }
        )
        activeSettingsView = view
        val presenter = SettingsFragmentPresenter(view, activity)
        presenter.onCreate(page.menuTag, page.gameId, page.extras ?: Bundle())
        presenter.settings = settings
    }

    private fun showSettingsItemsInMenu(
        page: Page.SettingsMenu,
        settings: Settings,
        rawList: ArrayList<SettingsItem>,
        selection: Int
    ) {
        val list = itemList ?: return
        val activity = requireActivity() as EmulationActivity
        val filtered = rawList.filterNot {
            it is HeaderSetting || it is HyperLinkHeaderSetting ||
                (it is SubmenuSetting && it.menuKey == MenuTag.GPU_DRIVERS)
        }
        val out = mutableListOf<XmbItem>()
        buildBackRow(out)

        for (item in filtered) {
            val title = item.name.toString()
            when (item) {
                is SwitchSetting -> {
                    val on = item.isChecked
                    out.add(
                        XmbItem(
                            title = title,
                            subtitle = item.description.toString().ifBlank { if (on) "Ativado" else "Desativado" },
                            badge = if (on) "ON" else "OFF",
                            badgeColor = if (on) Xmb.ACCENT else Xmb.TEXT_DIM
                        ) {
                            suppressNextSettingsRender = true
                            item.setChecked(settings, !on)
                            suppressNextSettingsRender = false
                            settings.saveSettings()
                            XmbSound.select(requireContext())
                            renderSettingsMenu(page, list.selectedIndex)
                        }
                    )
                }
                is SubmenuSetting -> {
                    out.add(
                        XmbItem(
                            title = title,
                            subtitle = item.description.toString().ifBlank { "Abrir submenu" },
                            badge = "›",
                            iconAsset = Xmb.ICON_SYSTEM
                        ) {
                            pushPage(Page.SettingsMenu(title, item.menuKey, null, page.gameId, page.revision))
                        }
                    )
                }
                else -> {
                    val valueText = formatSettingsValue(activity, item)
                    val sub = if (valueText.isNotBlank()) valueText else item.description.toString()
                    out.add(
                        XmbItem(
                            title = title,
                            subtitle = sub,
                            badge = "•",
                            iconAsset = Xmb.ICON_UI
                        ) {
                            XmbSound.select(requireContext())
                            activateSettingsItem(activity, page, settings, item)
                        }
                    )
                }
            }
        }

        this.items = out
        list.setItems(out, selection)
    }

    private fun formatSettingsValue(activity: EmulationActivity, item: SettingsItem): String = when (item) {
        is SingleChoiceSetting -> {
            val entries = activity.resources.getStringArray(item.choicesId)
            val values = activity.resources.getIntArray(item.valuesId)
            val idx = values.indexOf(item.selectedValue)
            entries.getOrNull(idx) ?: ""
        }
        is SingleChoiceSettingDynamicDescriptions -> {
            val entries = activity.resources.getStringArray(item.choicesId)
            val values = activity.resources.getIntArray(item.valuesId)
            val idx = values.indexOf(item.selectedValue)
            entries.getOrNull(idx) ?: ""
        }
        is StringSingleChoiceSetting -> item.selectedValue
        is IntSliderSetting -> "${item.selectedValue}${item.units}"
        is FloatSliderSetting -> formatFloat(item.selectedValue, item.showDecimal) + item.units
        is InputStringSetting -> item.selectedValue
        is DirectoryPicker -> item.getSelectedValue()
        is FilePicker -> item.getSelectedValue()
        is InputMappingControlSetting -> item.value
        else -> ""
    }

    private fun activateSettingsItem(
        activity: EmulationActivity,
        page: Page.SettingsMenu,
        settings: Settings,
        item: SettingsItem
    ) {
        val list = itemList ?: return
        when (item) {
            is SingleChoiceSetting -> {
                val entries = activity.resources.getStringArray(item.choicesId)
                val values = activity.resources.getIntArray(item.valuesId)
                val selected = values.indexOf(item.selectedValue).coerceAtLeast(0)
                XmbDialog.showItems(activity, item.name.toString(), Xmb.ICON_UI, entries, selected, "Cancelar") { idx ->
                    val value = values.getOrNull(idx) ?: return@showItems
                    suppressNextSettingsRender = true
                    item.setSelectedValue(settings, value)
                    suppressNextSettingsRender = false
                    settings.saveSettings()
                    XmbSound.select(activity)
                    val menuTag = item.menuTag
                    if (menuTag != null && activeSettingsView?.hasMenuTagActionForValue(menuTag, value) == true) {
                        val extras = activeSettingsView?.getMenuTagActionExtras(menuTag, value)
                        pushPage(Page.SettingsMenu(item.name.toString(), menuTag, extras, page.gameId, page.revision))
                    } else {
                        renderSettingsMenu(page, list.selectedIndex)
                    }
                }
            }
            is SingleChoiceSettingDynamicDescriptions -> {
                val entries = activity.resources.getStringArray(item.choicesId)
                val values = activity.resources.getIntArray(item.valuesId)
                val selected = values.indexOf(item.selectedValue).coerceAtLeast(0)
                XmbDialog.showItems(activity, item.name.toString(), Xmb.ICON_UI, entries, selected, "Cancelar") { idx ->
                    val value = values.getOrNull(idx) ?: return@showItems
                    suppressNextSettingsRender = true
                    item.setSelectedValue(settings, value)
                    suppressNextSettingsRender = false
                    settings.saveSettings()
                    XmbSound.select(activity)
                    renderSettingsMenu(page, list.selectedIndex)
                }
            }
            is StringSingleChoiceSetting -> {
                val choices = item.choices
                val values = item.values
                val selected = item.selectedValueIndex.coerceAtLeast(0)
                XmbDialog.showItems(activity, item.name.toString(), Xmb.ICON_UI, choices, selected, "Cancelar") { idx ->
                    val value = values.getOrNull(idx) ?: return@showItems
                    suppressNextSettingsRender = true
                    item.setSelectedValue(settings, value)
                    suppressNextSettingsRender = false
                    settings.saveSettings()
                    XmbSound.select(activity)
                    renderSettingsMenu(page, list.selectedIndex)
                }
            }
            is IntSliderSetting -> {
                val steps = ((item.max - item.min) / item.stepSize).coerceAtLeast(1)
                val current = ((item.selectedValue - item.min) / item.stepSize).coerceIn(0, steps)
                showOverlaySeekDialog(
                    title = item.name.toString(),
                    min = 0,
                    max = steps,
                    current = current,
                    format = { "${item.min + it * item.stepSize}${item.units}" },
                    onApply = { p ->
                        item.setSelectedValue(settings, item.min + p * item.stepSize)
                        settings.saveSettings()
                        renderSettingsMenu(page, list.selectedIndex)
                    }
                )
            }
            is FloatSliderSetting -> {
                val steps = ((item.max - item.min) / item.stepSize).toInt().coerceAtLeast(1)
                val current = ((item.selectedValue - item.min) / item.stepSize).toInt().coerceIn(0, steps)
                showOverlaySeekDialog(
                    title = item.name.toString(),
                    min = 0,
                    max = steps,
                    current = current,
                    format = { formatFloat(item.min + it * item.stepSize, item.showDecimal) + item.units },
                    onApply = { p ->
                        item.setSelectedValue(settings, item.min + p * item.stepSize)
                        settings.saveSettings()
                        renderSettingsMenu(page, list.selectedIndex)
                    }
                )
            }
            is InputStringSetting -> {
                val input = EditText(activity).apply {
                    setText(item.selectedValue)
                    hint = item.name.toString()
                    inputType = InputType.TYPE_CLASS_TEXT
                }
                XmbDialog.styleInput(activity, input)
                XmbDialog.show(
                    activity = activity,
                    title = item.name.toString(),
                    iconAsset = Xmb.ICON_UI,
                    customContent = input,
                    primaryLabel = "OK",
                    onPrimary = {
                        item.setSelectedValue(settings, input.text?.toString().orEmpty())
                        settings.saveSettings()
                        renderSettingsMenu(page, list.selectedIndex)
                    },
                    secondaryLabel = "Cancelar"
                )
            }
            is DateTimeChoiceSetting -> {
                val input = EditText(activity).apply {
                    setText(item.getSelectedValue())
                    hint = item.name.toString()
                    inputType = InputType.TYPE_CLASS_TEXT
                }
                XmbDialog.styleInput(activity, input)
                XmbDialog.show(
                    activity = activity,
                    title = item.name.toString(),
                    iconAsset = Xmb.ICON_UI,
                    customContent = input,
                    primaryLabel = "OK",
                    onPrimary = {
                        item.setSelectedValue(settings, input.text?.toString().orEmpty())
                        settings.saveSettings()
                        renderSettingsMenu(page, list.selectedIndex)
                    },
                    secondaryLabel = "Cancelar"
                )
            }
            is RunRunnable -> {
                suppressNextSettingsRender = true
                item.runnable.run()
                suppressNextSettingsRender = false
                settings.saveSettings()
                if (item.toastTextAfterRun != 0) {
                    XmbToast.show(activity, activity.getString(item.toastTextAfterRun), Xmb.ICON_SYSTEM)
                }
                renderSettingsMenu(page, list.selectedIndex)
            }
            is DirectoryPicker -> {
                pendingPicker = item
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                activity.xmbSettingsLaunchers.requestDirectory.launch(intent)
            }
            is FilePicker -> {
                pendingPicker = item
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                }
                activity.xmbSettingsLaunchers.requestGameFile.launch(intent)
            }
            is InputMappingControlSetting -> {
                val dialog = MotionAlertDialog(activity, item, activeSettingsView?.isMappingAllDevices ?: false)
                dialog.setOnDismissListener {
                    settings.saveSettings()
                    renderSettingsMenu(page, list.selectedIndex)
                }
                dialog.show()
            }
        }
    }

    private fun showProfilesDialog(settings: Settings) {
        val activity = requireActivity()
        val page = stack.lastOrNull() as? Page.SettingsMenu ?: return
        val dir = File(
            org.dolphinemu.dolphinemu.utils.DirectoryInitialization.getUserDirectory(),
            "Config/Profiles"
        )
        val profiles = dir.walkTopDown()
            .filter { it.isFile && it.extension.equals("ini", ignoreCase = true) }
            .map { it.nameWithoutExtension }
            .distinct()
            .sorted()
            .toList()
        if (profiles.isEmpty()) {
            XmbToast.show(activity, "Nenhum perfil salvo", Xmb.ICON_CONTROLLERS)
            return
        }
        XmbDialog.showItems(
            activity = activity,
            title = "Perfis de controle",
            iconAsset = Xmb.ICON_CONTROLLERS,
            items = profiles.toTypedArray(),
            selectedIndex = 0,
            cancelLabel = "Fechar"
        ) { idx ->
            XmbToast.show(activity, "Perfil: ${profiles[idx]}", Xmb.ICON_CONTROLLERS)
            settings.saveSettings()
            renderSettingsMenu(page, itemList?.selectedIndex ?: 0)
        }
    }

    private fun formatFloat(value: Float, showDecimal: Boolean): String =
        if (showDecimal) String.format(Locale.US, "%.2f", value) else value.toInt().toString()

    companion object {
        private const val KEY_TITLE = "title"
        private const val KEY_WII = "wii"

        fun newInstance(): MenuFragment {
            val fragment = MenuFragment()
            val arguments = Bundle()
            if (NativeLibrary.IsGameMetadataValid()) {
                arguments.putString(KEY_TITLE, NativeLibrary.GetCurrentTitleDescription())
                arguments.putBoolean(KEY_WII, NativeLibrary.IsEmulatingWii())
            }
            fragment.arguments = arguments
            return fragment
        }
    }
}
