// SPDX-License-Identifier: GPL-2.0-or-later

package org.dolphinemu.dolphinemu.ui.xmb

import android.os.Bundle
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import org.dolphinemu.dolphinemu.features.input.ui.ProfileDialog
import org.dolphinemu.dolphinemu.features.settings.model.Settings
import org.dolphinemu.dolphinemu.features.settings.model.view.SettingsItem
import org.dolphinemu.dolphinemu.features.settings.ui.LoginDialog
import org.dolphinemu.dolphinemu.features.settings.ui.MenuTag
import org.dolphinemu.dolphinemu.features.settings.ui.SettingsAdapter
import org.dolphinemu.dolphinemu.features.settings.ui.SettingsFragmentPresenter
import org.dolphinemu.dolphinemu.features.settings.ui.SettingsFragmentView
import org.dolphinemu.dolphinemu.features.settings.ui.SettingsLaunchers
import org.dolphinemu.dolphinemu.ui.main.MainActivity
import org.dolphinemu.dolphinemu.utils.GpuDriverInstallResult

/**
 * Connects Dolphin's SettingsFragmentPresenter to the XMB dialogs. The presenter builds the same
 * settings list as the old settings screen, so the XMB gets every option without a second copy.
 */
class XmbSettingsView(
    private val activity: MainActivity,
    private val currentSettings: Settings,
    override val activityResultLaunchers: SettingsLaunchers,
    private val onShowList: (ArrayList<SettingsItem>) -> Unit,
    private val onOpenSubMenu: (MenuTag, Bundle?) -> Unit,
    private val onShowLogin: () -> Unit,
    private val onShowProfiles: () -> Unit
) : SettingsFragmentView {

    var dialogShown = false

    override val fragmentActivity: FragmentActivity
        get() = activity

    override val adapter: SettingsAdapter?
        get() = null

    override val settings: Settings
        get() = currentSettings

    override var isMappingAllDevices: Boolean = false

    override fun onSettingsFileLoaded(settings: Settings) {
        // The XMB creates the Settings object before the presenter runs.
    }

    override fun showSettingsList(settingsList: ArrayList<SettingsItem>) {
        onShowList(settingsList)
    }

    override fun loadSubMenu(menuKey: MenuTag) {
        onOpenSubMenu(menuKey, null)
    }

    override fun loadSearchResult(menuKey: MenuTag, settingPosition: Int, extras: Bundle?) {
        onOpenSubMenu(menuKey, extras)
    }

    override fun showDialogFragment(fragment: DialogFragment) {
        dialogShown = true
        when (fragment) {
            is LoginDialog -> onShowLogin()
            is ProfileDialog -> onShowProfiles()
            else -> fragment.show(activity.supportFragmentManager, "xmb_dialog")
        }
    }

    override fun showToastMessage(message: String) {
        XmbToast.show(activity, message, Xmb.ICON_SYSTEM)
    }

    override fun onSettingChanged(setting: SettingsItem?) {
        currentSettings.saveSettings()
    }

    override fun onControllerSettingsChanged() {
        currentSettings.saveSettings()
    }

    override fun onMenuTagAction(menuTag: MenuTag, value: Int) {
        // The XMB screen opens submenus directly.
    }

    override fun hasMenuTagActionForValue(menuTag: MenuTag, value: Int): Boolean = when {
        menuTag.isSerialPort1Menu && value != 0 && value != 255 -> true
        menuTag.isGCPadMenu && value != 0 -> true
        menuTag.isWiimoteMenu && value == 1 -> true
        menuTag.isWiimoteExtensionMenu && value != 0 -> true
        else -> false
    }

    override fun getMenuTagActionExtras(menuTag: MenuTag, value: Int): Bundle? = when {
        menuTag.isSerialPort1Menu && value != 0 && value != 255 -> Bundle().apply {
            putInt(SettingsFragmentPresenter.ARG_SERIALPORT1_TYPE, value)
        }
        menuTag.isGCPadMenu && value != 0 -> Bundle().apply {
            putInt(SettingsFragmentPresenter.ARG_CONTROLLER_TYPE, value)
        }
        menuTag.isWiimoteMenu && value == 1 -> null
        menuTag.isWiimoteExtensionMenu && value != 0 -> Bundle().apply {
            putInt(SettingsFragmentPresenter.ARG_CONTROLLER_TYPE, value)
        }
        else -> null
    }

    override fun setOldControllerSettingsWarningVisibility(visible: Boolean) {
        // The XMB has no warning banner.
    }

    override fun onDriverInstallDone(result: GpuDriverInstallResult) {
        XmbToast.show(activity, "Driver: $result", Xmb.ICON_UPDATES)
    }

    override fun onDriverUninstallDone() {
        XmbToast.show(activity, "Driver do sistema restaurado", Xmb.ICON_UPDATES)
    }

    override fun showGpuDriverDialog() {
        // The XMB has its own GPU driver screen.
    }

    override fun getFragmentLifecycle(): Lifecycle = activity.lifecycle
}
