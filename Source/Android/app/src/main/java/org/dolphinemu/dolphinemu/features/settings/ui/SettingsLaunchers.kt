// SPDX-License-Identifier: GPL-2.0-or-later

package org.dolphinemu.dolphinemu.features.settings.ui

import android.content.Intent
import androidx.activity.result.ActivityResultLauncher

/** File and directory pickers used by the settings screens. */
interface SettingsLaunchers {
    val requestDirectory: ActivityResultLauncher<Intent>
    val requestGameFile: ActivityResultLauncher<Intent>
    val requestGbaRomFile: ActivityResultLauncher<Intent>
    val requestBinFile: ActivityResultLauncher<Intent>
    val requestRawFile: ActivityResultLauncher<Intent>
}
