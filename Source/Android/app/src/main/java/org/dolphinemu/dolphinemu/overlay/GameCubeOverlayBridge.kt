// SPDX-License-Identifier: GPL-2.0-or-later

package org.dolphinemu.dolphinemu.overlay

import android.webkit.JavascriptInterface

/** Receives the GameCube SVG overlay state from the WebView. */
class GameCubeOverlayBridge(private val onUpdate: (String) -> Unit) {
    @JavascriptInterface
    fun update(json: String) {
        onUpdate(json)
    }
}
