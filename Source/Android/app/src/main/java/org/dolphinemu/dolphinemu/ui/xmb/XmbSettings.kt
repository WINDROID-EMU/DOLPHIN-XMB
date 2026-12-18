// SPDX-License-Identifier: GPL-2.0-or-later

package org.dolphinemu.dolphinemu.ui.xmb

import android.app.Activity
import android.content.Context
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import org.dolphinemu.dolphinemu.features.settings.model.AchievementModel
import org.dolphinemu.dolphinemu.features.settings.model.BooleanSetting
import org.dolphinemu.dolphinemu.features.settings.model.IntSetting
import org.dolphinemu.dolphinemu.features.settings.model.NativeConfig
import org.dolphinemu.dolphinemu.features.settings.model.StringSetting
import org.dolphinemu.dolphinemu.utils.DirectoryInitialization

/**
 * Native XMB-styled settings menus backed directly by Dolphin's NativeConfig.
 */
object XmbSettings {

    private sealed class Entry(val label: String) {
        abstract fun valueText(context: Context): String
        abstract fun activate(activity: Activity, onChanged: () -> Unit)

        class Bool(
            label: String,
            private val setting: BooleanSetting
        ) : Entry(label) {
            override fun valueText(context: Context): String =
                if (setting.boolean) "ON" else "OFF"

            override fun activate(activity: Activity, onChanged: () -> Unit) {
                setting.setBoolean(NativeConfig.LAYER_BASE, !setting.boolean)
                NativeConfig.save(NativeConfig.LAYER_BASE)
                XmbSound.select(activity)
                onChanged()
            }
        }

        class ChoiceInt(
            label: String,
            private val setting: IntSetting,
            private val options: List<Pair<String, Int>>
        ) : Entry(label) {
            override fun valueText(context: Context): String {
                val cur = setting.int
                return options.firstOrNull { it.second == cur }?.first ?: cur.toString()
            }

            override fun activate(activity: Activity, onChanged: () -> Unit) {
                val cur = setting.int
                val selectedIdx = options.indexOfFirst { it.second == cur }.coerceAtLeast(0)
                val labels = options.map { it.first }.toTypedArray()
                XmbDialog.showItems(
                    activity = activity,
                    title = label,
                    iconAsset = Xmb.ICON_UI,
                    items = labels,
                    selectedIndex = selectedIdx
                ) { idx ->
                    setting.setInt(NativeConfig.LAYER_BASE, options[idx].second)
                    NativeConfig.save(NativeConfig.LAYER_BASE)
                    XmbSound.select(activity)
                    onChanged()
                }
            }
        }

        class ChoiceStr(
            label: String,
            private val setting: StringSetting,
            private val options: List<Pair<String, String>>
        ) : Entry(label) {
            override fun valueText(context: Context): String {
                val cur = setting.string
                return options.firstOrNull { it.second.equals(cur, ignoreCase = true) }?.first
                    ?: cur.ifBlank { "Auto" }
            }

            override fun activate(activity: Activity, onChanged: () -> Unit) {
                val cur = setting.string
                val selectedIdx = options.indexOfFirst { it.second.equals(cur, ignoreCase = true) }.coerceAtLeast(0)
                val labels = options.map { it.first }.toTypedArray()
                XmbDialog.showItems(
                    activity = activity,
                    title = label,
                    iconAsset = Xmb.ICON_UI,
                    items = labels,
                    selectedIndex = selectedIdx
                ) { idx ->
                    setting.setString(NativeConfig.LAYER_BASE, options[idx].second)
                    NativeConfig.save(NativeConfig.LAYER_BASE)
                    XmbSound.select(activity)
                    onChanged()
                }
            }
        }

        class PrefBool(
            label: String,
            private val prefsName: String,
            private val key: String,
            private val invert: Boolean = false
        ) : Entry(label) {
            override fun valueText(context: Context): String {
                val raw = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE).getBoolean(key, false)
                val active = if (invert) !raw else raw
                return if (active) "ON" else "OFF"
            }

            override fun activate(activity: Activity, onChanged: () -> Unit) {
                val prefs = activity.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
                val next = !prefs.getBoolean(key, false)
                prefs.edit().putBoolean(key, next).apply()
                XmbSound.select(activity)
                onChanged()
            }
        }
    }

    private fun showEntriesDialog(
        activity: Activity,
        title: String,
        iconAsset: String,
        entries: List<Entry>,
        selectedIndex: Int = 0
    ) {
        if (!DirectoryInitialization.areDolphinDirectoriesReady()) {
            XmbToast.show(activity, "Aguarde a inicialização do Dolphin...", iconAsset)
            return
        }
        XmbDialog.showLiveItems(
            activity = activity,
            title = title,
            iconAsset = iconAsset,
            itemsProvider = { entries.map { "${it.label}: ${it.valueText(activity)}" }.toTypedArray() },
            selectedIndex = selectedIndex.coerceIn(0, (entries.size - 1).coerceAtLeast(0)),
            cancelLabel = "Voltar"
        ) { idx, refresh ->
            entries[idx].activate(activity) {
                refresh()
            }
        }
    }

    fun showGeneral(activity: Activity) {
        showEntriesDialog(
            activity,
            "Geral",
            Xmb.ICON_SYSTEM,
            listOf(
                Entry.Bool("Dual Core (CPU Thread)", BooleanSetting.MAIN_CPU_THREAD),
                Entry.Bool("Habilitar Cheats", BooleanSetting.MAIN_ENABLE_CHEATS),
                Entry.Bool("Fastmem", BooleanSetting.MAIN_FASTMEM),
                Entry.Bool("Sync On Skip Idle", BooleanSetting.MAIN_SYNC_ON_SKIP_IDLE),
                Entry.Bool("Sync GPU", BooleanSetting.MAIN_SYNC_GPU),
                Entry.Bool("Velocidade rápida de disco", BooleanSetting.MAIN_FAST_DISC_SPEED),
                Entry.Bool("MMU (mais preciso, mais lento)", BooleanSetting.MAIN_MMU)
            )
        )
    }

    fun showGraphics(activity: Activity) {
        showEntriesDialog(
            activity,
            "Gráficos",
            Xmb.ICON_GRAPHICS_INGAME,
            listOf(
                Entry.ChoiceStr(
                    "Backend de vídeo",
                    StringSetting.MAIN_GFX_BACKEND,
                    listOf("Vulkan" to "Vulkan", "OpenGL" to "OGL", "Software" to "Software")
                ),
                Entry.ChoiceInt(
                    "Proporção",
                    IntSetting.GFX_ASPECT_RATIO,
                    listOf("Automático" to 0, "Forçar 16:9" to 1, "Forçar 4:3" to 2, "Esticar" to 3)
                ),
                Entry.ChoiceInt(
                    "Compilação de shaders",
                    IntSetting.GFX_SHADER_COMPILATION_MODE,
                    listOf(
                        "Síncrono" to 0,
                        "Híbrido (Ubershaders)" to 1,
                        "Exclusivo (Ubershaders)" to 2,
                        "Pular desenho" to 3
                    )
                ),
                Entry.Bool("Compilar shaders antes de iniciar", BooleanSetting.GFX_WAIT_FOR_SHADERS_BEFORE_STARTING),
                Entry.Bool("Mostrar FPS", BooleanSetting.GFX_SHOW_FPS),
                Entry.Bool("Mostrar velocidade (%)", BooleanSetting.GFX_SHOW_SPEED),
                Entry.Bool("VSync", BooleanSetting.GFX_VSYNC)
            )
        )
    }

    fun showEnhancements(activity: Activity) {
        showEntriesDialog(
            activity,
            "Aprimoramentos",
            Xmb.ICON_FASTFORWARD_INGAME,
            listOf(
                Entry.ChoiceInt(
                    "Resolução interna",
                    IntSetting.GFX_EFB_SCALE,
                    listOf(
                        "1x Nativa (640x528)" to 1,
                        "2x (720p)" to 2,
                        "3x (1080p)" to 3,
                        "4x (1440p)" to 4
                    )
                ),
                Entry.ChoiceInt(
                    "Anti-Aliasing (MSAA)",
                    IntSetting.GFX_MSAA,
                    listOf("Desligado (1x)" to 1, "2x MSAA" to 2, "4x MSAA" to 4)
                ),
                Entry.ChoiceInt(
                    "Filtragem anisotrópica",
                    IntSetting.GFX_ENHANCE_MAX_ANISOTROPY,
                    listOf("1x" to 0, "2x" to 1, "4x" to 2, "8x" to 3, "16x" to 4)
                ),
                Entry.Bool("Cópia EFB escalonada", BooleanSetting.GFX_HACK_COPY_EFB_SCALED),
                Entry.Bool("Iluminação por pixel", BooleanSetting.GFX_ENABLE_PIXEL_LIGHTING),
                Entry.Bool("Hack Widescreen", BooleanSetting.GFX_WIDESCREEN_HACK),
                Entry.Bool("Texturas HD customizadas", BooleanSetting.GFX_HIRES_TEXTURES),
                Entry.Bool("Forçar 24-bit (True Color)", BooleanSetting.GFX_ENHANCE_FORCE_TRUE_COLOR)
            )
        )
    }

    fun showHacks(activity: Activity) {
        showEntriesDialog(
            activity,
            "Hacks gráficos",
            Xmb.ICON_ADVANCED,
            listOf(
                Entry.Bool("Acesso EFB pela CPU", BooleanSetting.GFX_HACK_EFB_ACCESS_ENABLE),
                Entry.Bool("Emular mudanças de formato EFB", BooleanSetting.GFX_HACK_EFB_EMULATE_FORMAT_CHANGES),
                Entry.Bool("Armazenar cópias EFB só na textura", BooleanSetting.GFX_HACK_SKIP_EFB_COPY_TO_RAM),
                Entry.Bool("Adiar cópias EFB para RAM", BooleanSetting.GFX_HACK_DEFER_EFB_COPIES),
                Entry.Bool("XFB imediato", BooleanSetting.GFX_HACK_IMMEDIATE_XFB),
                Entry.Bool("Pular quadros duplicados", BooleanSetting.GFX_HACK_SKIP_DUPLICATE_XFBS),
                Entry.Bool("Amostragem rápida de textura", BooleanSetting.GFX_HACK_FAST_TEXTURE_SAMPLING),
                Entry.Bool("Cálculo rápido de profundidade", BooleanSetting.GFX_FAST_DEPTH_CALC)
            )
        )
    }

    fun showAudio(activity: Activity) {
        showEntriesDialog(
            activity,
            "Áudio",
            Xmb.ICON_SOUND,
            listOf(
                Entry.Bool("DSP HLE (recomendado)", BooleanSetting.MAIN_DSP_HLE),
                Entry.Bool("Preencher lacunas de áudio", BooleanSetting.MAIN_AUDIO_FILL_GAPS),
                Entry.Bool("Preservar pitch", BooleanSetting.MAIN_AUDIO_PRESERVE_PITCH),
                Entry.ChoiceInt(
                    "Volume",
                    IntSetting.MAIN_AUDIO_VOLUME,
                    listOf("0%" to 0, "25%" to 25, "50%" to 50, "75%" to 75, "100%" to 100)
                )
            )
        )
    }

    fun showInterface(activity: Activity) {
        showEntriesDialog(
            activity,
            "Interface",
            Xmb.ICON_UI,
            listOf(
                Entry.PrefBool("Som de navegação XMB", "xmb_prefs", "audio_muted", invert = true),
                Entry.Bool("Baixar capas (GameTDB)", BooleanSetting.MAIN_USE_GAME_COVERS),
                Entry.Bool("Mensagens na tela (OSD)", BooleanSetting.MAIN_OSD_MESSAGES),
                Entry.Bool("Rastrear tempo jogado", BooleanSetting.MAIN_TIME_TRACKING),
                Entry.Bool("Expandir para área de notch", BooleanSetting.MAIN_EXPAND_TO_CUTOUT_AREA),
                Entry.Bool("Pausar em caso de panic", BooleanSetting.MAIN_PAUSE_ON_PANIC)
            )
        )
    }

    fun showGameCube(activity: Activity) {
        showEntriesDialog(
            activity,
            "GameCube",
            "xmb/menu/gamecube.png",
            listOf(
                Entry.ChoiceInt(
                    "Idioma do sistema",
                    IntSetting.MAIN_GC_LANGUAGE,
                    listOf(
                        "Inglês" to 0,
                        "Alemão" to 1,
                        "Francês" to 2,
                        "Espanhol" to 3,
                        "Italiano" to 4,
                        "Holandês" to 5
                    )
                ),
                Entry.Bool("Pular BIOS / IPL", BooleanSetting.MAIN_SKIP_IPL),
                Entry.ChoiceInt(
                    "Memory Card (Slot A)",
                    IntSetting.MAIN_SLOT_A,
                    listOf("Memory Card" to 8, "Pasta GCI" to 10, "Nenhum" to 255)
                )
            )
        )
    }

    fun showWii(activity: Activity) {
        showEntriesDialog(
            activity,
            "Wii",
            Xmb.ICON_CONSOLE,
            listOf(
                Entry.Bool("Cartão SD virtual", BooleanSetting.MAIN_WII_SD_CARD),
                Entry.Bool("Scan contínuo de Wiimote", BooleanSetting.MAIN_WIIMOTE_CONTINUOUS_SCANNING),
                Entry.Bool("Alto-falante do Wiimote", BooleanSetting.MAIN_WIIMOTE_ENABLE_SPEAKER),
                Entry.ChoiceInt(
                    "Idioma do Wii",
                    IntSetting.SYSCONF_LANGUAGE,
                    listOf(
                        "Japonês" to 0,
                        "Inglês" to 1,
                        "Alemão" to 2,
                        "Francês" to 3,
                        "Espanhol" to 4,
                        "Italiano" to 5,
                        "Holandês" to 6
                    )
                )
            )
        )
    }

    fun showAchievementLogin(activity: Activity) {
        val container = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val usernameInput = EditText(activity).apply {
            hint = "Usuário do RetroAchievements"
            inputType = InputType.TYPE_CLASS_TEXT
            setText(StringSetting.ACHIEVEMENTS_USERNAME.string)
        }
        XmbDialog.styleInput(activity, usernameInput)
        val passwordInput = EditText(activity).apply {
            hint = "Senha"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        XmbDialog.styleInput(activity, passwordInput)
        container.addView(usernameInput)
        container.addView(passwordInput)

        XmbDialog.show(
            activity = activity,
            title = "Login RetroAchievements",
            iconAsset = Xmb.ICON_ACHIEVEMENTS,
            customContent = container,
            primaryLabel = "Entrar",
            dismissOnPrimary = false,
            onPrimary = { dialog ->
                val username = usernameInput.text?.toString()?.trim().orEmpty()
                val password = passwordInput.text?.toString().orEmpty()
                if (username.isEmpty() || password.isEmpty()) {
                    XmbToast.show(activity, "Preencha usuário e senha", Xmb.ICON_ACHIEVEMENTS)
                } else {
                    StringSetting.ACHIEVEMENTS_USERNAME.setString(
                        NativeConfig.LAYER_BASE_OR_CURRENT, username
                    )
                    (activity as? AppCompatActivity)?.lifecycleScope?.launch {
                        if (AchievementModel.asyncLogin(password)) {
                            dialog.dismiss()
                            XmbSound.select(activity)
                            XmbToast.show(
                                activity,
                                "Login realizado com sucesso",
                                Xmb.ICON_ACHIEVEMENTS
                            )
                        } else {
                            XmbToast.show(activity, "Falha no login", Xmb.ICON_ACHIEVEMENTS)
                        }
                    }
                }
            },
            secondaryLabel = "Cancelar"
        )
    }

    fun showAchievements(activity: Activity) {
        showEntriesDialog(
            activity,
            "Conquistas (RetroAchievements)",
            Xmb.ICON_ACHIEVEMENTS,
            listOf(
                Entry.Bool("Ativar RetroAchievements", BooleanSetting.ACHIEVEMENTS_ENABLED),
                Entry.Bool("Modo Hardcore", BooleanSetting.ACHIEVEMENTS_HARDCORE_ENABLED),
                Entry.Bool("Conquistas não oficiais", BooleanSetting.ACHIEVEMENTS_UNOFFICIAL_ENABLED),
                Entry.Bool("Modo Encore", BooleanSetting.ACHIEVEMENTS_ENCORE_ENABLED),
                Entry.Bool("Som de conquistas", BooleanSetting.ACHIEVEMENTS_SOUND_ENABLED)
            )
        )
    }
}
