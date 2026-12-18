// SPDX-License-Identifier: GPL-2.0-or-later

package org.dolphinemu.dolphinemu.ui.xmb

import android.content.Intent
import android.graphics.Color
import android.widget.LinearLayout
import android.widget.TextView
import org.dolphinemu.dolphinemu.NativeLibrary
import org.dolphinemu.dolphinemu.R
import org.dolphinemu.dolphinemu.model.GameFile
import org.dolphinemu.dolphinemu.ui.main.MainActivity
import java.io.File

/** Native XMB disc image converter. */
object XmbConvert {

    private class State(
        val activity: MainActivity,
        val game: GameFile,
        val onRequestSave: (Intent, (String) -> Unit) -> Unit
    ) {
        var formatIndex = 0
        var blockIndex = 0
        var compressionIndex = 0
        var levelIndex = 0
        var removeJunk = false
    }

    fun show(
        activity: MainActivity,
        game: GameFile,
        onRequestSave: (Intent, (String) -> Unit) -> Unit
    ) {
        val state = State(activity, game, onRequestSave)
        resetDefaults(state)
        render(state)
    }

    private fun render(state: State) {
        val labels = listOf(
            "Formato: ${formatLabel(state)}",
            "Tamanho do bloco: ${blockLabel(state)}",
            "Compressão: ${compressionLabel(state)}",
            "Nível: ${levelLabel(state)}",
            "Remover dados inúteis: ${if (state.removeJunk) "ON" else "OFF"}",
            "Converter"
        )
        XmbDialog.showItems(
            activity = state.activity,
            title = "Converter arquivo",
            iconAsset = Xmb.ICON_DISC_INGAME,
            items = labels.toTypedArray(),
            selectedIndex = 0,
            cancelLabel = "Fechar"
        ) { idx ->
            when (idx) {
                0 -> chooseFormat(state)
                1 -> chooseBlock(state)
                2 -> chooseCompression(state)
                3 -> chooseLevel(state)
                4 -> {
                    state.removeJunk = !state.removeJunk
                    render(state)
                }
                5 -> startConversion(state)
            }
        }
    }

    private fun chooseFormat(state: State) {
        val entries = formatEntries(state.activity)
        XmbDialog.showItems(
            activity = state.activity,
            title = "Formato",
            iconAsset = Xmb.ICON_DISC_INGAME,
            items = entries,
            selectedIndex = state.formatIndex,
            cancelLabel = "Cancelar"
        ) { idx ->
            state.formatIndex = idx
            resetDefaults(state)
            render(state)
        }
    }

    private fun chooseBlock(state: State) {
        val arrays = blockArrays(formatValue(state))
        if (arrays == null) {
            XmbToast.show(state.activity, "Este formato não usa tamanho de bloco", Xmb.ICON_DISC_INGAME)
            return
        }
        val entries = state.activity.resources.getStringArray(arrays.first)
        XmbDialog.showItems(
            activity = state.activity,
            title = "Tamanho do bloco",
            iconAsset = Xmb.ICON_DISC_INGAME,
            items = entries,
            selectedIndex = state.blockIndex,
            cancelLabel = "Cancelar"
        ) { idx ->
            state.blockIndex = idx
            render(state)
        }
    }

    private fun chooseCompression(state: State) {
        val arrays = compressionArrays(formatValue(state))
        if (arrays == null) {
            XmbToast.show(state.activity, "Este formato não usa compressão", Xmb.ICON_DISC_INGAME)
            return
        }
        val entries = state.activity.resources.getStringArray(arrays.first)
        XmbDialog.showItems(
            activity = state.activity,
            title = "Compressão",
            iconAsset = Xmb.ICON_DISC_INGAME,
            items = entries,
            selectedIndex = state.compressionIndex,
            cancelLabel = "Cancelar"
        ) { idx ->
            state.compressionIndex = idx
            state.levelIndex = defaultLevelIndex(compressionValue(state))
            render(state)
        }
    }

    private fun chooseLevel(state: State) {
        val arrays = levelArrays(compressionValue(state))
        if (arrays == null) {
            XmbToast.show(state.activity, "Esta compressão não usa nível", Xmb.ICON_DISC_INGAME)
            return
        }
        val entries = state.activity.resources.getStringArray(arrays.first)
        XmbDialog.showItems(
            activity = state.activity,
            title = "Nível de compressão",
            iconAsset = Xmb.ICON_DISC_INGAME,
            items = entries,
            selectedIndex = state.levelIndex,
            cancelLabel = "Cancelar"
        ) { idx ->
            state.levelIndex = idx
            render(state)
        }
    }

    private fun startConversion(state: State) {
        val original = File(state.game.getPath())
        val extension = when (formatValue(state)) {
            0 -> "iso"
            3 -> "gcz"
            7 -> "wia"
            8 -> "rvz"
            else -> "iso"
        }
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/octet-stream"
            putExtra(Intent.EXTRA_TITLE, "${original.nameWithoutExtension}.$extension")
        }
        state.onRequestSave(intent) { uri -> convert(state, uri) }
    }

    private fun convert(state: State, outPath: String) {
        val container = LinearLayout(state.activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(
                Xmb.dp(state.activity, 4f),
                Xmb.dp(state.activity, 4f),
                Xmb.dp(state.activity, 4f),
                Xmb.dp(state.activity, 4f)
            )
        }
        val status = TextView(state.activity).apply {
            text = "Preparando..."
            textSize = 13.5f
            typeface = Xmb.regular(state.activity)
            setTextColor(Color.WHITE)
            Xmb.shadow(this)
        }
        val progress = XmbProgressBar(state.activity).apply {
            this.progress = 0f
        }
        container.addView(status)
        container.addView(
            progress,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                Xmb.dp(state.activity, 12f)
            ).apply { topMargin = Xmb.dp(state.activity, 8f) }
        )

        var canceled = false
        val dialog = XmbDialog.show(
            activity = state.activity,
            title = "Convertendo",
            iconAsset = Xmb.ICON_DISC_INGAME,
            customContent = container,
            cancelable = false,
            secondaryLabel = "Cancelar",
            onSecondary = { canceled = true }
        )

        Thread {
            val success = NativeLibrary.ConvertDiscImage(
                state.game.getPath(),
                outPath,
                state.game.getPlatform(),
                formatValue(state),
                blockValue(state),
                compressionValue(state),
                levelValue(state),
                state.removeJunk
            ) { text: String?, completion: Float ->
                state.activity.runOnUiThread {
                    status.text = text ?: "Convertendo..."
                    progress.progress = completion
                }
                !canceled
            }
            state.activity.runOnUiThread {
                dialog.dismiss()
                XmbToast.show(
                    state.activity,
                    if (success) "Conversão concluída" else "Falha na conversão",
                    Xmb.ICON_DISC_INGAME
                )
            }
        }.start()
    }

    private fun resetDefaults(state: State) {
        when (formatValue(state)) {
            3 -> {
                state.blockIndex = 0
                state.compressionIndex = 0
                state.levelIndex = 0
            }
            7 -> {
                state.blockIndex = 0
                state.compressionIndex = 0
                state.levelIndex = 0
            }
            8 -> {
                state.blockIndex = 2
                state.compressionIndex = 4
                state.levelIndex = 4
            }
            else -> {
                state.blockIndex = 0
                state.compressionIndex = 0
                state.levelIndex = 0
            }
        }
    }

    private fun formatEntries(activity: MainActivity): Array<String> =
        activity.resources.getStringArray(R.array.convertFormatEntries)

    private fun formatLabel(state: State): String =
        formatEntries(state.activity).getOrNull(state.formatIndex) ?: "ISO"

    private fun formatValue(state: State): Int {
        val values = state.activity.resources.getIntArray(R.array.convertFormatValues)
        return values.getOrNull(state.formatIndex) ?: 0
    }

    private fun blockArrays(format: Int): Pair<Int, Int>? = when (format) {
        3 -> R.array.convertBlockSizeGczEntries to R.array.convertBlockSizeGczValues
        7 -> R.array.convertBlockSizeWiaEntries to R.array.convertBlockSizeWiaValues
        8 -> R.array.convertBlockSizeRvzEntries to R.array.convertBlockSizeRvzValues
        else -> null
    }

    private fun compressionArrays(format: Int): Pair<Int, Int>? = when (format) {
        3 -> R.array.convertCompressionGczEntries to R.array.convertCompressionGczValues
        7 -> R.array.convertCompressionWiaEntries to R.array.convertCompressionWiaValues
        8 -> R.array.convertCompressionRvzEntries to R.array.convertCompressionRvzValues
        else -> null
    }

    private fun levelArrays(compression: Int): Pair<Int, Int>? = when (compression) {
        2, 3, 4 -> R.array.convertCompressionLevelEntries to R.array.convertCompressionLevelValues
        5 -> R.array.convertCompressionLevelZstdEntries to R.array.convertCompressionLevelZstdValues
        else -> null
    }

    private fun blockLabel(state: State): String {
        val arrays = blockArrays(formatValue(state)) ?: return "N/A"
        val entries = state.activity.resources.getStringArray(arrays.first)
        return entries.getOrNull(state.blockIndex) ?: "N/A"
    }

    private fun blockValue(state: State): Int {
        val arrays = blockArrays(formatValue(state)) ?: return 0
        val values = state.activity.resources.getIntArray(arrays.second)
        return values.getOrNull(state.blockIndex) ?: 0
    }

    private fun compressionLabel(state: State): String {
        val arrays = compressionArrays(formatValue(state)) ?: return "N/A"
        val entries = state.activity.resources.getStringArray(arrays.first)
        return entries.getOrNull(state.compressionIndex) ?: "N/A"
    }

    private fun compressionValue(state: State): Int {
        val arrays = compressionArrays(formatValue(state)) ?: return 0
        val values = state.activity.resources.getIntArray(arrays.second)
        return values.getOrNull(state.compressionIndex) ?: 0
    }

    private fun levelLabel(state: State): String {
        val arrays = levelArrays(compressionValue(state)) ?: return "N/A"
        val entries = state.activity.resources.getStringArray(arrays.first)
        return entries.getOrNull(state.levelIndex) ?: "N/A"
    }

    private fun levelValue(state: State): Int {
        val arrays = levelArrays(compressionValue(state)) ?: return 0
        val values = state.activity.resources.getIntArray(arrays.second)
        return values.getOrNull(state.levelIndex) ?: 0
    }

    private fun defaultLevelIndex(compression: Int): Int =
        if (levelArrays(compression) != null) 4 else 0
}
