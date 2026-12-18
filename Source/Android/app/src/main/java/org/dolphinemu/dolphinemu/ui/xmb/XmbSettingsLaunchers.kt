// SPDX-License-Identifier: GPL-2.0-or-later

package org.dolphinemu.dolphinemu.ui.xmb

import android.app.Activity
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import org.dolphinemu.dolphinemu.features.settings.ui.SettingsLaunchers
import org.dolphinemu.dolphinemu.utils.FileBrowserHelper

/**
 * Settings pickers for the native XMB settings screens. The activity result API needs the
 * launchers to be registered before the activity is resumed, so this class is created in
 * MainActivity's constructor.
 */
class XmbSettingsLaunchers(
    private val activity: ComponentActivity,
    private val onPathPicked: (String) -> Unit
) : SettingsLaunchers {

    override val requestDirectory = activity.registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result: ActivityResult ->
        val intent = result.data
        if (result.resultCode == Activity.RESULT_OK && intent != null) {
            FileBrowserHelper.getSelectedPath(intent)?.let(onPathPicked)
        }
    }

    override val requestGameFile = activity.registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result: ActivityResult ->
        onFileResult(result, FileBrowserHelper.GAME_EXTENSIONS, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    override val requestGbaRomFile = activity.registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result: ActivityResult ->
        onFileResult(result, FileBrowserHelper.GBA_ROM_EXTENSIONS, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    override val requestBinFile = activity.registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result: ActivityResult ->
        onFileResult(result, FileBrowserHelper.BIN_EXTENSION, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    override val requestRawFile = activity.registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result: ActivityResult ->
        onFileResult(
            result,
            FileBrowserHelper.RAW_EXTENSION,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        )
    }

    private fun onFileResult(result: ActivityResult, validExtensions: Set<String>, flags: Int) {
        val intent = result.data
        val uri = intent?.data
        if (result.resultCode == Activity.RESULT_OK && uri != null) {
            val canonicalizedUri = activity.contentResolver.canonicalize(uri) ?: uri
            val takeFlags = flags and intent.flags
            FileBrowserHelper.runAfterExtensionCheck(activity, canonicalizedUri, validExtensions) {
                activity.contentResolver.takePersistableUriPermission(canonicalizedUri, takeFlags)
                onPathPicked(canonicalizedUri.toString())
            }
        }
    }
}
