// SPDX-License-Identifier: GPL-2.0-or-later

package org.dolphinemu.dolphinemu.ui.xmb

import android.widget.EditText
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import org.dolphinemu.dolphinemu.features.cheats.model.ARCheat
import org.dolphinemu.dolphinemu.features.cheats.model.Cheat
import org.dolphinemu.dolphinemu.features.cheats.model.GeckoCheat
import org.dolphinemu.dolphinemu.features.cheats.model.PatchCheat

/** Native XMB cheat list for one game. */
object XmbCheats {

    private class State(
        val activity: AppCompatActivity,
        val gameId: String,
        val gameTdbId: String,
        val revision: Int,
        val patchCheats: MutableList<PatchCheat>,
        val arCheats: MutableList<ARCheat>,
        val geckoCheats: MutableList<GeckoCheat>
    ) {
        fun save() {
            PatchCheat.saveCodes(gameId, revision, patchCheats.toTypedArray())
            ARCheat.saveCodes(gameId, revision, arCheats.toTypedArray())
            GeckoCheat.saveCodes(gameId, revision, geckoCheats.toTypedArray())
        }
    }

    fun show(activity: AppCompatActivity, gameId: String, gameTdbId: String, revision: Int) {
        val state = State(
            activity = activity,
            gameId = gameId,
            gameTdbId = gameTdbId,
            revision = revision,
            patchCheats = PatchCheat.loadCodes(gameId, revision).toMutableList(),
            arCheats = ARCheat.loadCodes(gameId, revision).toMutableList(),
            geckoCheats = GeckoCheat.loadCodes(gameId, revision).toMutableList()
        )
        render(state)
    }

    private fun render(state: State) {
        val all = mutableListOf<Cheat>()
        all.addAll(state.patchCheats)
        all.addAll(state.arCheats)
        all.addAll(state.geckoCheats)

        val labels = mutableListOf<String>()
        labels.add("+ Adicionar cheat")
        labels.add("↓ Baixar códigos Gecko")
        for (cheat in all) {
            val type = when (cheat) {
                is PatchCheat -> "Patch"
                is ARCheat -> "AR"
                is GeckoCheat -> "Gecko"
                else -> ""
            }
            labels.add("${if (cheat.getEnabled()) "[x]" else "[ ]"} ${cheat.getName()} ($type)")
        }

        XmbDialog.showItems(
            activity = state.activity,
            title = "Cheats",
            iconAsset = Xmb.ICON_CHEATS_INGAME,
            items = labels.toTypedArray(),
            selectedIndex = 0,
            cancelLabel = "Fechar"
        ) { idx ->
            when {
                idx == 0 -> addCheat(state)
                idx == 1 -> downloadGecko(state)
                else -> {
                    val cheat = all.getOrNull(idx - 2) ?: return@showItems
                    cheatActions(state, cheat)
                }
            }
        }
    }

    private fun cheatActions(state: State, cheat: Cheat) {
        val options = mutableListOf(if (cheat.getEnabled()) "Desativar" else "Ativar")
        if (cheat !is PatchCheat) {
            options.add("Editar")
        }
        options.add("Excluir")

        XmbDialog.showItems(
            activity = state.activity,
            title = cheat.getName(),
            iconAsset = Xmb.ICON_CHEATS_INGAME,
            items = options.toTypedArray(),
            selectedIndex = 0,
            cancelLabel = "Voltar"
        ) { idx ->
            when (options[idx]) {
                "Ativar", "Desativar" -> {
                    cheat.setEnabled(!cheat.getEnabled())
                    state.save()
                    render(state)
                }
                "Editar" -> editCheat(state, cheat) {
                    state.save()
                    render(state)
                }
                "Excluir" -> {
                    removeCheat(state, cheat)
                    state.save()
                    render(state)
                }
            }
        }
    }

    private fun removeCheat(state: State, cheat: Cheat) {
        when (cheat) {
            is PatchCheat -> state.patchCheats.remove(cheat)
            is ARCheat -> state.arCheats.remove(cheat)
            is GeckoCheat -> state.geckoCheats.remove(cheat)
        }
    }

    private fun addCheat(state: State) {
        XmbDialog.showItems(
            activity = state.activity,
            title = "Adicionar cheat",
            iconAsset = Xmb.ICON_CHEATS_INGAME,
            items = arrayOf("Action Replay (AR)", "Gecko"),
            selectedIndex = 0,
            cancelLabel = "Cancelar"
        ) { idx ->
            val cheat: Cheat = if (idx == 0) ARCheat() else GeckoCheat()
            editCheat(state, cheat) {
                when (cheat) {
                    is ARCheat -> state.arCheats.add(cheat)
                    is GeckoCheat -> state.geckoCheats.add(cheat)
                }
                state.save()
                render(state)
            }
        }
    }

    private fun editCheat(state: State, cheat: Cheat, onSaved: () -> Unit) {
        val container = LinearLayout(state.activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(
                Xmb.dp(state.activity, 4f),
                Xmb.dp(state.activity, 4f),
                Xmb.dp(state.activity, 4f),
                Xmb.dp(state.activity, 4f)
            )
        }

        val nameInput = EditText(state.activity).apply {
            setText(cheat.getName())
            hint = "Nome"
        }
        XmbDialog.styleInput(state.activity, nameInput)
        container.addView(nameInput)

        var creatorInput: EditText? = null
        if (cheat.supportsCreator()) {
            creatorInput = EditText(state.activity).apply {
                setText(cheat.getCreator())
                hint = "Criador"
            }
            XmbDialog.styleInput(state.activity, creatorInput)
            container.addView(creatorInput)
        }

        var notesInput: EditText? = null
        if (cheat.supportsNotes()) {
            notesInput = EditText(state.activity).apply {
                setText(cheat.getNotes())
                hint = "Notas"
            }
            XmbDialog.styleInput(state.activity, notesInput)
            container.addView(notesInput)
        }

        val codeInput = EditText(state.activity).apply {
            setText(cheat.getCode())
            hint = "Código"
            minLines = 3
        }
        XmbDialog.styleInput(state.activity, codeInput)
        container.addView(codeInput)

        XmbDialog.show(
            activity = state.activity,
            title = if (cheat.getName().isBlank()) "Novo cheat" else "Editar cheat",
            iconAsset = Xmb.ICON_CHEATS_INGAME,
            customContent = container,
            primaryLabel = "Salvar",
            onPrimary = {
                val result = cheat.setCheat(
                    nameInput.text?.toString().orEmpty(),
                    creatorInput?.text?.toString().orEmpty(),
                    notesInput?.text?.toString().orEmpty(),
                    codeInput.text?.toString().orEmpty()
                )
                if (result == Cheat.TRY_SET_SUCCESS) {
                    onSaved()
                } else {
                    XmbToast.show(
                        state.activity,
                        "Código inválido (linha $result)",
                        Xmb.ICON_CHEATS_INGAME
                    )
                }
            },
            secondaryLabel = "Cancelar"
        )
    }

    private fun downloadGecko(state: State) {
        XmbToast.show(state.activity, "Baixando códigos Gecko...", Xmb.ICON_NETWORK)
        Thread {
            val codes = try {
                GeckoCheat.downloadCodes(state.gameTdbId)
            } catch (_: Throwable) {
                null
            }
            state.activity.runOnUiThread {
                when {
                    codes == null -> XmbToast.show(
                        state.activity,
                        "Falha ao baixar os códigos",
                        Xmb.ICON_CHEATS_INGAME
                    )
                    codes.isEmpty() -> XmbToast.show(
                        state.activity,
                        "Nenhum código encontrado",
                        Xmb.ICON_CHEATS_INGAME
                    )
                    else -> {
                        var added = 0
                        for (code in codes) {
                            if (!state.geckoCheats.contains(code)) {
                                state.geckoCheats.add(code)
                                added++
                            }
                        }
                        state.save()
                        XmbToast.show(
                            state.activity,
                            "$added código(s) adicionado(s)",
                            Xmb.ICON_CHEATS_INGAME
                        )
                        render(state)
                    }
                }
            }
        }.start()
    }
}
