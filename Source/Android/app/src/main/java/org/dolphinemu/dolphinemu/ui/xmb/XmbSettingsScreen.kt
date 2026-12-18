// SPDX-License-Identifier: GPL-2.0-or-later

package org.dolphinemu.dolphinemu.ui.xmb

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.FragmentActivity
import org.dolphinemu.dolphinemu.R
import org.dolphinemu.dolphinemu.features.input.model.view.InputMappingControlSetting
import org.dolphinemu.dolphinemu.features.input.ui.MotionAlertDialog
import org.dolphinemu.dolphinemu.features.settings.model.Settings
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
import org.dolphinemu.dolphinemu.utils.FileBrowserHelper
import org.dolphinemu.dolphinemu.utils.PermissionsHandler
import java.io.File
import java.util.Locale

/**
 * Native XMB settings browser. It reuses Dolphin's SettingsFragmentPresenter so the XMB shows the
 * same options as the old settings screen, but renders them as XMB dialogs.
 */
object XmbSettingsScreen {

    private class State(
        val activity: FragmentActivity,
        val settings: Settings,
        val gameId: String?,
        val launchers: XmbSettingsLaunchers
    ) {
        val stack = mutableListOf<Pair<MenuTag, Bundle?>>()
        var view: XmbSettingsView? = null
        var currentList: ArrayList<SettingsItem> = arrayListOf()
        var pendingPicker: FilePicker? = null
        var suppressNextList = false
        var closed = false
    }

    private var state: State? = null

    fun open(
        activity: FragmentActivity,
        menuTag: MenuTag,
        gameId: String?,
        revision: Int,
        isWii: Boolean,
        launchers: XmbSettingsLaunchers
    ) {
        close()
        val settings = Settings()
        if (gameId.isNullOrEmpty()) {
            settings.loadSettings(isWii)
        } else {
            settings.loadSettings(gameId, revision, isWii)
        }
        val st = State(activity, settings, gameId, launchers)
        state = st
        st.stack.add(menuTag to null)
        render(st)
    }

    fun onPathPicked(path: String) {
        val st = state ?: return
        val picker = st.pendingPicker ?: return
        picker.setSelectedValue(st.settings, path)
        st.settings.saveSettings()
        st.pendingPicker = null
        reload(st)
    }

    fun close() {
        state?.let {
            it.closed = true
            it.settings.close()
        }
        state = null
    }

    private fun render(st: State) {
        if (st.closed) return
        val (menuTag, extras) = st.stack.last()
        val view = XmbSettingsView(
            activity = st.activity,
            currentSettings = st.settings,
            activityResultLaunchers = st.launchers,
            onShowList = { list ->
                st.currentList = list
                showList(st)
            },
            onOpenSubMenu = { child, childExtras ->
                st.stack.add(child to childExtras)
                render(st)
            },
            onShowLogin = { XmbSettings.showAchievementLogin(st.activity) },
            onShowProfiles = { showProfiles(st) }
        )
        st.view = view
        val presenter = SettingsFragmentPresenter(view, st.activity)
        presenter.onCreate(menuTag, st.gameId, extras ?: Bundle())
        presenter.settings = st.settings
    }

    private fun showList(st: State) {
        if (st.closed) return
        if (st.suppressNextList) {
            st.suppressNextList = false
            return
        }
        val items = st.currentList.filterNot {
            it is HeaderSetting || it is HyperLinkHeaderSetting ||
                (it is SubmenuSetting && it.menuKey == MenuTag.GPU_DRIVERS)
        }
        if (items.isEmpty()) {
            XmbToast.show(st.activity, "Nenhuma configuração disponível", Xmb.ICON_SYSTEM)
            goBack(st)
            return
        }
        val labels = items.map { formatItem(st, it) }.toTypedArray()
        XmbDialog.showItems(
            activity = st.activity,
            title = titleFor(st.stack.last().first),
            iconAsset = iconFor(st.stack.last().first),
            items = labels,
            selectedIndex = 0,
            cancelLabel = if (st.stack.size > 1) "Voltar" else "Fechar",
            onCancel = { goBack(st) }
        ) { index ->
            activate(st, items[index])
        }
    }

    private fun goBack(st: State) {
        if (st.stack.size > 1) {
            st.stack.removeAt(st.stack.lastIndex)
            render(st)
        } else {
            close()
        }
    }

    private fun reload(st: State) {
        if (st.closed) return
        render(st)
    }

    private fun formatItem(st: State, item: SettingsItem): String {
        val value = valueText(st, item)
        return if (value.isBlank()) item.name.toString() else "${item.name}: $value"
    }

    private fun valueText(st: State, item: SettingsItem): String = when (item) {
        is SwitchSetting -> if (item.isChecked) "ON" else "OFF"
        is SingleChoiceSetting -> {
            val entries = st.activity.resources.getStringArray(item.choicesId)
            val values = st.activity.resources.getIntArray(item.valuesId)
            val idx = values.indexOf(item.selectedValue)
            entries.getOrNull(idx) ?: item.selectedValue.toString()
        }
        is SingleChoiceSettingDynamicDescriptions -> {
            val entries = st.activity.resources.getStringArray(item.choicesId)
            val values = st.activity.resources.getIntArray(item.valuesId)
            val idx = values.indexOf(item.selectedValue)
            entries.getOrNull(idx) ?: item.selectedValue.toString()
        }
        is StringSingleChoiceSetting -> item.selectedChoice
        is IntSliderSetting -> "${item.selectedValue}${item.units}"
        is FloatSliderSetting -> formatFloat(item.selectedValue, item.showDecimal) + item.units
        is InputStringSetting -> item.selectedValue
        is DateTimeChoiceSetting -> item.getSelectedValue()
        is FilePicker -> item.getSelectedValue().ifBlank { "Não definido" }
        is InputMappingControlSetting -> item.value.ifBlank { "Não mapeado" }
        else -> ""
    }

    private fun formatFloat(value: Float, showDecimal: Boolean): String =
        if (showDecimal) String.format(Locale.getDefault(), "%.2f", value)
        else value.toInt().toString()

    private fun recreatesActivity(st: State, item: SettingsItem): Boolean {
        val name = item.name.toString()
        return name == st.activity.getString(R.string.change_theme) ||
            name == st.activity.getString(R.string.change_theme_mode) ||
            name == st.activity.getString(R.string.use_black_backgrounds)
    }

    private fun activate(st: State, item: SettingsItem) {
        when (item) {
            is SwitchSetting -> {
                st.suppressNextList = true
                item.setChecked(st.settings, !item.isChecked)
                st.suppressNextList = false
                st.settings.saveSettings()
                XmbSound.select(st.activity)
                if (!recreatesActivity(st, item)) reload(st)
            }
            is SingleChoiceSetting -> showSingleChoice(st, item)
            is SingleChoiceSettingDynamicDescriptions -> showDynamicChoice(st, item)
            is StringSingleChoiceSetting -> showStringSingleChoice(st, item)
            is IntSliderSetting -> showIntSlider(st, item)
            is FloatSliderSetting -> showFloatSlider(st, item)
            is InputStringSetting -> showInputString(st, item.name.toString(), item.selectedValue) { value ->
                item.setSelectedValue(st.settings, value)
                st.settings.saveSettings()
                reload(st)
            }
            is DateTimeChoiceSetting -> showInputString(st, item.name.toString(), item.getSelectedValue()) { value ->
                item.setSelectedValue(st.settings, value)
                st.settings.saveSettings()
                reload(st)
            }
            is SubmenuSetting -> {
                st.stack.add(item.menuKey to null)
                render(st)
            }
            is RunRunnable -> runRunnable(st, item)
            is FilePicker -> pickFile(st, item)
            is InputMappingControlSetting -> mapControl(st, item)
            else -> XmbToast.show(st.activity, "Opção não disponível na XMB", Xmb.ICON_ADVANCED)
        }
    }

    private fun showSingleChoice(st: State, item: SingleChoiceSetting) {
        val entries = st.activity.resources.getStringArray(item.choicesId)
        val values = st.activity.resources.getIntArray(item.valuesId)
        val selected = values.indexOf(item.selectedValue).coerceAtLeast(0)
        XmbDialog.showItems(
            activity = st.activity,
            title = item.name.toString(),
            iconAsset = Xmb.ICON_UI,
            items = entries,
            selectedIndex = selected,
            cancelLabel = "Cancelar"
        ) { idx ->
            val value = values.getOrNull(idx) ?: return@showItems
            st.suppressNextList = true
            item.setSelectedValue(st.settings, value)
            st.suppressNextList = false
            st.settings.saveSettings()
            XmbSound.select(st.activity)
            if (recreatesActivity(st, item)) return@showItems
            val menuTag = item.menuTag
            if (menuTag != null && st.view?.hasMenuTagActionForValue(menuTag, value) == true) {
                st.stack.add(menuTag to st.view?.getMenuTagActionExtras(menuTag, value))
                render(st)
            } else {
                reload(st)
            }
        }
    }

    private fun showDynamicChoice(st: State, item: SingleChoiceSettingDynamicDescriptions) {
        val entries = st.activity.resources.getStringArray(item.choicesId)
        val values = st.activity.resources.getIntArray(item.valuesId)
        val selected = values.indexOf(item.selectedValue).coerceAtLeast(0)
        XmbDialog.showItems(
            activity = st.activity,
            title = item.name.toString(),
            iconAsset = Xmb.ICON_UI,
            items = entries,
            selectedIndex = selected,
            cancelLabel = "Cancelar"
        ) { idx ->
            val value = values.getOrNull(idx) ?: return@showItems
            st.suppressNextList = true
            item.setSelectedValue(st.settings, value)
            st.suppressNextList = false
            st.settings.saveSettings()
            XmbSound.select(st.activity)
            reload(st)
        }
    }

    private fun showStringSingleChoice(st: State, item: StringSingleChoiceSetting) {
        val choices = item.choices
        val values = item.values
        val selected = item.selectedValueIndex.coerceAtLeast(0)
        XmbDialog.showItems(
            activity = st.activity,
            title = item.name.toString(),
            iconAsset = Xmb.ICON_UI,
            items = choices,
            selectedIndex = selected,
            cancelLabel = "Cancelar"
        ) { idx ->
            val value = values.getOrNull(idx) ?: return@showItems
            st.suppressNextList = true
            item.setSelectedValue(st.settings, value)
            st.suppressNextList = false
            st.settings.saveSettings()
            XmbSound.select(st.activity)
            if (recreatesActivity(st, item)) return@showItems
            val menuTag = item.menuTag
            if (menuTag != null && st.view?.hasMenuTagActionForValue(menuTag, idx) == true) {
                st.stack.add(menuTag to st.view?.getMenuTagActionExtras(menuTag, idx))
                render(st)
            } else {
                reload(st)
            }
        }
    }

    private fun showIntSlider(st: State, item: IntSliderSetting) {
        val steps = ((item.max - item.min) / item.stepSize).coerceAtLeast(1)
        val current = ((item.selectedValue - item.min) / item.stepSize).coerceIn(0, steps)
        val container = LinearLayout(st.activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(
                Xmb.dp(st.activity, 4f),
                Xmb.dp(st.activity, 4f),
                Xmb.dp(st.activity, 4f),
                Xmb.dp(st.activity, 4f)
            )
        }
        val valueLabel = TextView(st.activity).apply {
            text = "${item.selectedValue}${item.units}"
            textSize = 15f
            typeface = Xmb.bold(st.activity)
            setTextColor(Color.WHITE)
            Xmb.shadow(this)
        }
        val seek = SeekBar(st.activity).apply {
            max = steps
            progress = current
        }
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                valueLabel.text = "${item.min + progress * item.stepSize}${item.units}"
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}

            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        container.addView(valueLabel)
        container.addView(seek)
        XmbDialog.show(
            activity = st.activity,
            title = item.name.toString(),
            iconAsset = Xmb.ICON_UI,
            customContent = container,
            primaryLabel = "OK",
            onPrimary = {
                item.setSelectedValue(st.settings, item.min + seek.progress * item.stepSize)
                st.settings.saveSettings()
                reload(st)
            },
            secondaryLabel = "Cancelar"
        )
    }

    private fun showFloatSlider(st: State, item: FloatSliderSetting) {
        val steps = ((item.max - item.min) / item.stepSize).toInt().coerceAtLeast(1)
        val current = ((item.selectedValue - item.min) / item.stepSize).toInt().coerceIn(0, steps)
        val container = LinearLayout(st.activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(
                Xmb.dp(st.activity, 4f),
                Xmb.dp(st.activity, 4f),
                Xmb.dp(st.activity, 4f),
                Xmb.dp(st.activity, 4f)
            )
        }
        val valueLabel = TextView(st.activity).apply {
            text = formatFloat(item.selectedValue, item.showDecimal) + item.units
            textSize = 15f
            typeface = Xmb.bold(st.activity)
            setTextColor(Color.WHITE)
            Xmb.shadow(this)
        }
        val seek = SeekBar(st.activity).apply {
            max = steps
            progress = current
        }
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                valueLabel.text = formatFloat(item.min + progress * item.stepSize, item.showDecimal) + item.units
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}

            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        container.addView(valueLabel)
        container.addView(seek)
        XmbDialog.show(
            activity = st.activity,
            title = item.name.toString(),
            iconAsset = Xmb.ICON_UI,
            customContent = container,
            primaryLabel = "OK",
            onPrimary = {
                item.setSelectedValue(st.settings, item.min + seek.progress * item.stepSize)
                st.settings.saveSettings()
                reload(st)
            },
            secondaryLabel = "Cancelar"
        )
    }

    private fun showInputString(st: State, title: String, initial: String, onValue: (String) -> Unit) {
        val input = EditText(st.activity).apply {
            setText(initial)
            hint = title
            inputType = InputType.TYPE_CLASS_TEXT
        }
        XmbDialog.styleInput(st.activity, input)
        XmbDialog.show(
            activity = st.activity,
            title = title,
            iconAsset = Xmb.ICON_UI,
            customContent = input,
            primaryLabel = "OK",
            onPrimary = { onValue(input.text?.toString().orEmpty()) },
            secondaryLabel = "Cancelar"
        )
    }

    private fun runRunnable(st: State, item: RunRunnable) {
        val run = {
            st.suppressNextList = true
            item.runnable.run()
            st.suppressNextList = false
            st.settings.saveSettings()
            if (item.toastTextAfterRun != 0) {
                XmbToast.show(st.activity, st.activity.getString(item.toastTextAfterRun), Xmb.ICON_SYSTEM)
            }
            val view = st.view
            if (view?.dialogShown == true) {
                view.dialogShown = false
            } else {
                reload(st)
            }
        }
        if (item.alertText != 0) {
            XmbDialog.show(
                activity = st.activity,
                title = item.name.toString(),
                iconAsset = Xmb.ICON_SYSTEM,
                message = st.activity.getString(item.alertText),
                primaryLabel = "Sim",
                onPrimary = { run() },
                secondaryLabel = "Não"
            )
        } else {
            run()
        }
    }

    private fun pickFile(st: State, item: FilePicker) {
        if (item is DirectoryPicker && !PermissionsHandler.isExternalStorageLegacy()) {
            XmbDialog.show(
                activity = st.activity,
                title = item.name.toString(),
                iconAsset = Xmb.ICON_FOLDER,
                message = st.activity.getString(R.string.path_not_changeable_scoped_storage),
                primaryLabel = "OK"
            )
            return
        }
        st.pendingPicker = item
        val intent = if (item is DirectoryPicker) {
            FileBrowserHelper.createDirectoryPickerIntent(st.activity, FileBrowserHelper.GAME_EXTENSIONS)
        } else {
            Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            }
        }
        item.launcher.launch(intent)
    }

    private fun mapControl(st: State, item: InputMappingControlSetting) {
        val dialog = MotionAlertDialog(st.activity, item, st.view?.isMappingAllDevices ?: false)
        dialog.setTitle("Mapear ${item.name}")
        dialog.setMessage("Pressione um botão ou mova um analógico. Use Limpar para remover o mapeamento.")
        dialog.setButton(AlertDialog.BUTTON_NEGATIVE, "Cancelar") { d, _ -> d.dismiss() }
        dialog.setButton(AlertDialog.BUTTON_NEUTRAL, "Limpar") { d, _ ->
            item.clearValue()
            st.settings.saveSettings()
            d.dismiss()
        }
        dialog.setOnDismissListener {
            st.settings.saveSettings()
            reload(st)
        }
        dialog.show()
    }

    private fun showProfiles(st: State) {
        val menuTag = st.stack.last().first
        val controller = try {
            menuTag.correspondingEmulatedController
        } catch (_: Throwable) {
            return
        }
        val dir = controller.getUserProfileDirectoryPath()
        val profiles = File(dir).listFiles { file -> !file.isDirectory && file.name.endsWith(".ini") }
            ?.map { it.name.removeSuffix(".ini") }
            ?.sorted()
            .orEmpty()
        val options = mutableListOf("Salvar perfil atual")
        options.addAll(profiles.map { "Carregar: $it" })
        options.addAll(profiles.map { "Excluir: $it" })
        XmbDialog.showItems(
            activity = st.activity,
            title = "Perfis de controle",
            iconAsset = Xmb.ICON_CONTROLLERS,
            items = options.toTypedArray(),
            selectedIndex = 0,
            cancelLabel = "Voltar"
        ) { idx ->
            when {
                idx == 0 -> {
                    val input = EditText(st.activity).apply { hint = "Nome do perfil" }
                    XmbDialog.styleInput(st.activity, input)
                    XmbDialog.show(
                        activity = st.activity,
                        title = "Salvar perfil",
                        iconAsset = Xmb.ICON_CONTROLLERS,
                        customContent = input,
                        primaryLabel = "Salvar",
                        onPrimary = {
                            val name = input.text?.toString()?.trim().orEmpty()
                            if (name.isNotEmpty()) {
                                controller.saveProfile("$dir$name.ini")
                                XmbToast.show(st.activity, "Perfil salvo", Xmb.ICON_CONTROLLERS)
                                reload(st)
                            }
                        },
                        secondaryLabel = "Cancelar"
                    )
                }
                idx <= profiles.size -> {
                    val name = profiles[idx - 1]
                    XmbDialog.show(
                        activity = st.activity,
                        title = "Carregar perfil",
                        iconAsset = Xmb.ICON_CONTROLLERS,
                        message = "Carregar o perfil \"$name\"?",
                        primaryLabel = "Carregar",
                        onPrimary = {
                            controller.loadProfile("$dir$name.ini")
                            st.settings.saveSettings()
                            XmbToast.show(st.activity, "Perfil carregado", Xmb.ICON_CONTROLLERS)
                            reload(st)
                        },
                        secondaryLabel = "Cancelar"
                    )
                }
                else -> {
                    val name = profiles[idx - profiles.size - 1]
                    XmbDialog.show(
                        activity = st.activity,
                        title = "Excluir perfil",
                        iconAsset = Xmb.ICON_CONTROLLERS,
                        message = "Excluir o perfil \"$name\"?",
                        primaryLabel = "Excluir",
                        onPrimary = {
                            File("$dir$name.ini").delete()
                            XmbToast.show(st.activity, "Perfil excluído", Xmb.ICON_CONTROLLERS)
                            reload(st)
                        },
                        secondaryLabel = "Cancelar"
                    )
                }
            }
        }
    }

    private fun titleFor(menuTag: MenuTag): String = when (menuTag) {
        MenuTag.SETTINGS -> "Configurações"
        MenuTag.CONFIG -> "Configurações do Dolphin"
        MenuTag.GRAPHICS -> "Gráficos"
        MenuTag.ENHANCEMENTS -> "Aprimoramentos"
        MenuTag.HACKS -> "Hacks gráficos"
        MenuTag.CONFIG_GENERAL -> "Geral"
        MenuTag.CONFIG_INTERFACE -> "Interface"
        MenuTag.CONFIG_AUDIO -> "Áudio"
        MenuTag.CONFIG_PATHS -> "Pastas"
        MenuTag.CONFIG_GAME_CUBE -> "GameCube"
        MenuTag.CONFIG_WII -> "Wii"
        MenuTag.CONFIG_ACHIEVEMENTS -> "Conquistas"
        MenuTag.CONFIG_ADVANCED -> "Avançado"
        MenuTag.CONFIG_LOG -> "Log"
        MenuTag.DEBUG -> "Debug"
        MenuTag.GCPAD_TYPE -> "Controles GameCube"
        MenuTag.WIIMOTE -> "Controles Wii"
        MenuTag.HOTKEYS -> "Atalhos"
        MenuTag.STATISTICS -> "Estatísticas"
        MenuTag.ADVANCED_GRAPHICS -> "Gráficos avançados"
        MenuTag.COLOR_CORRECTION -> "Correção de cor"
        MenuTag.STEREOSCOPY -> "Estereoscopia"
        else -> menuTag.tag.replaceFirstChar { it.uppercase() }
    }

    private fun iconFor(menuTag: MenuTag): String = when (menuTag) {
        MenuTag.GRAPHICS, MenuTag.ENHANCEMENTS, MenuTag.HACKS, MenuTag.STATISTICS,
        MenuTag.ADVANCED_GRAPHICS, MenuTag.COLOR_CORRECTION, MenuTag.STEREOSCOPY ->
            Xmb.ICON_GRAPHICS_INGAME
        MenuTag.CONFIG_AUDIO -> Xmb.ICON_SOUND
        MenuTag.CONFIG_PATHS -> Xmb.ICON_FOLDER
        MenuTag.CONFIG_GAME_CUBE -> "xmb/menu/gamecube.png"
        MenuTag.CONFIG_WII -> Xmb.ICON_CONSOLE
        MenuTag.CONFIG_ACHIEVEMENTS -> Xmb.ICON_ACHIEVEMENTS
        MenuTag.GCPAD_TYPE, MenuTag.WIIMOTE, MenuTag.HOTKEYS -> Xmb.ICON_CONTROLLERS
        MenuTag.CONFIG_INTERFACE -> Xmb.ICON_UI
        MenuTag.CONFIG_ADVANCED, MenuTag.DEBUG, MenuTag.CONFIG_LOG -> Xmb.ICON_ADVANCED
        else -> Xmb.ICON_SYSTEM
    }
}
