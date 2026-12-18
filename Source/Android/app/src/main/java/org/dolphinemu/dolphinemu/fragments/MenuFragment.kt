// SPDX-License-Identifier: GPL-2.0-or-later

package org.dolphinemu.dolphinemu.fragments

import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.text.TextUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import org.dolphinemu.dolphinemu.NativeLibrary
import org.dolphinemu.dolphinemu.activities.EmulationActivity
import org.dolphinemu.dolphinemu.features.settings.model.AchievementModel
import org.dolphinemu.dolphinemu.features.settings.model.BooleanSetting
import org.dolphinemu.dolphinemu.ui.xmb.Xmb
import org.dolphinemu.dolphinemu.ui.xmb.XmbItem
import org.dolphinemu.dolphinemu.ui.xmb.XmbItemList
import org.dolphinemu.dolphinemu.ui.xmb.XmbSound
import org.dolphinemu.dolphinemu.ui.xmb.XmbWaveBackground
import org.dolphinemu.dolphinemu.utils.InsetsHelper

/**
 * In-game side menu rendered with the native XMB look: the animated XMB background, XMB icons,
 * the PSP selection line and XMB navigation sounds.
 */
class MenuFragment : Fragment() {
    private var cutInset = 0
    private var content: LinearLayout? = null
    private var titleView: TextView? = null
    private var itemList: XmbItemList? = null
    private var items: List<XmbItem> = emptyList()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val context = requireContext()
        val root = FrameLayout(context).apply {
            isClickable = true
            setOnClickListener { }
        }
        root.addView(
            XmbWaveBackground(context),
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(
                Xmb.dp(context, 12f),
                Xmb.dp(context, 12f),
                Xmb.dp(context, 12f),
                Xmb.dp(context, 8f)
            )
        }
        header.addView(TextView(context).apply {
            text = "MENU"
            textSize = 9f
            typeface = Xmb.regular(context)
            letterSpacing = 0.22f
            setTextColor(0x99FFFFFF.toInt())
            Xmb.shadow(this)
        })
        val title = TextView(context).apply {
            textSize = 13f
            typeface = Xmb.bold(context)
            setTextColor(Color.WHITE)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, Xmb.dp(context, 2f), 0, 0)
            Xmb.shadow(this)
        }
        titleView = title
        header.addView(title)
        body.addView(
            header,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        body.addView(
            View(context).apply { setBackgroundColor(0x33FFFFFF) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
        )

        val list = XmbItemList(context, compact = true).apply {
            onItemActivated = { index ->
                this@MenuFragment.items.getOrNull(index)?.action?.invoke()
            }
        }
        itemList = list
        body.addView(
            list,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        )

        root.addView(
            body,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        content = body
        return root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val title = requireArguments().getString(KEY_TITLE, null)
        if (title != null) {
            titleView?.text = title
        }
        applyInsets(view)
        renderItems()
    }

    private fun applyInsets(root: View) {
        val body = content ?: return
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, windowInsets ->
            val cutInsets = windowInsets.getInsets(WindowInsetsCompat.Type.displayCutout())
            cutInset = cutInsets.left
            val left: Int
            val right: Int
            if (ViewCompat.getLayoutDirection(v) == ViewCompat.LAYOUT_DIRECTION_LTR) {
                left = cutInsets.left
                right = 0
            } else {
                left = 0
                right = cutInsets.right
            }
            v.post { NativeLibrary.SetObscuredPixelsLeft(v.width) }

            // Don't use padding if the navigation bar isn't in the way
            val bottom = if (InsetsHelper.getBottomPaddingRequired(requireActivity()) > 0) {
                cutInsets.bottom + InsetsHelper.getNavigationBarHeight(requireContext())
            } else {
                cutInsets.bottom + Xmb.dp(requireContext(), 16f)
            }
            body.setPadding(left, cutInsets.top, right, bottom)
            windowInsets
        }
    }

    override fun onResume() {
        super.onResume()
        renderItems()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        NativeLibrary.SetObscuredPixelsLeft(cutInset)
        itemList = null
        titleView = null
        content = null
        items = emptyList()
    }

    private fun renderItems() {
        val list = itemList ?: return
        val activity = requireActivity() as EmulationActivity
        val wii = requireArguments().getBoolean(KEY_WII, true)
        val paused = EmulationActivity.hasUserPausedEmulation
        val savestatesEnabled = BooleanSetting.MAIN_ENABLE_SAVESTATES.boolean
        val hardcore = AchievementModel.isHardcoreModeActive()
        val hasTouchscreen = requireActivity().packageManager
            .hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)

        val items = mutableListOf<XmbItem>()
        fun add(title: String, subtitle: String, icon: String, action: () -> Unit) {
            items.add(XmbItem(title = title, subtitle = subtitle, badge = "•", iconAsset = icon) {
                XmbSound.select(requireContext())
                action()
            })
        }

        if (paused) {
            add(
                "Continuar emulação",
                "Retomar o jogo",
                Xmb.ICON_FASTFORWARD_INGAME
            ) {
                activity.handleMenuAction(EmulationActivity.MENU_ACTION_UNPAUSE_EMULATION)
                renderItems()
            }
        } else {
            add(
                "Pausar emulação",
                "Pausar o jogo",
                Xmb.ICON_FASTFORWARD_INGAME
            ) {
                activity.handleMenuAction(EmulationActivity.MENU_ACTION_PAUSE_EMULATION)
                renderItems()
            }
        }
        add(
            "Captura de tela",
            "Salvar uma imagem da tela",
            Xmb.ICON_UI
        ) {
            activity.handleMenuAction(EmulationActivity.MENU_ACTION_TAKE_SCREENSHOT)
        }
        if (savestatesEnabled) {
            add(
                "Salvar rápido",
                "Salvar no slot rápido",
                Xmb.ICON_SAVESTATE_INGAME
            ) {
                activity.handleMenuAction(EmulationActivity.MENU_ACTION_QUICK_SAVE)
            }
            add(
                "Carregar rápido",
                if (hardcore) "Bloqueado pelo Modo Hardcore" else "Carregar o último estado rápido",
                Xmb.ICON_SAVESTATE_INGAME
            ) {
                activity.handleMenuAction(EmulationActivity.MENU_ACTION_QUICK_LOAD)
            }
            add(
                "Salvar estado",
                "Escolher um slot para salvar",
                Xmb.ICON_SAVESTATE_INGAME
            ) {
                activity.handleMenuAction(EmulationActivity.MENU_ACTION_SAVE_ROOT)
            }
            add(
                "Carregar estado",
                if (hardcore) "Bloqueado pelo Modo Hardcore" else "Escolher um slot para carregar",
                Xmb.ICON_SAVESTATE_INGAME
            ) {
                activity.handleMenuAction(EmulationActivity.MENU_ACTION_LOAD_ROOT)
            }
        }
        add(
            "Configurações",
            "Opções do Dolphin",
            Xmb.ICON_SYSTEM
        ) {
            activity.handleMenuAction(EmulationActivity.MENU_ACTION_SETTINGS)
        }
        if (hasTouchscreen) {
            add(
                "Controles na tela",
                "Ajustar botões e opacidade",
                Xmb.ICON_CONTROLLER_INGAME
            ) {
                titleView?.let { activity.showOverlayControlsMenu(it) }
            }
        }
        if (wii) {
            add(
                "Atualizar Wiimotes",
                "Procurar controles Wii",
                Xmb.ICON_CONTROLLERS
            ) {
                activity.handleMenuAction(EmulationActivity.MENU_ACTION_REFRESH_WIIMOTES)
            }
            add(
                "Trocar disco",
                "Selecionar outro disco do jogo",
                Xmb.ICON_DISC_INGAME
            ) {
                activity.handleMenuAction(EmulationActivity.MENU_ACTION_CHANGE_DISC)
            }
            if (BooleanSetting.MAIN_EMULATE_SKYLANDER_PORTAL.boolean) {
                add(
                    "Portal Skylanders",
                    "Emular o portal",
                    Xmb.ICON_CONSOLE
                ) {
                    activity.handleMenuAction(EmulationActivity.MENU_ACTION_SKYLANDERS)
                }
            }
            if (BooleanSetting.MAIN_EMULATE_INFINITY_BASE.boolean) {
                add(
                    "Infinity Base",
                    "Emular a base",
                    Xmb.ICON_CONSOLE
                ) {
                    activity.handleMenuAction(EmulationActivity.MENU_ACTION_INFINITY_BASE)
                }
            }
        }
        add(
            "Reiniciar",
            "Reiniciar o jogo",
            Xmb.ICON_RESET_INGAME
        ) {
            activity.handleMenuAction(EmulationActivity.MENU_ACTION_RESET)
        }
        add(
            "Sair do jogo",
            "Voltar para a biblioteca",
            Xmb.ICON_EXIT_INGAME
        ) {
            activity.handleMenuAction(EmulationActivity.MENU_ACTION_EXIT)
        }

        this.items = items
        list.setItems(items, 0)
    }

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
