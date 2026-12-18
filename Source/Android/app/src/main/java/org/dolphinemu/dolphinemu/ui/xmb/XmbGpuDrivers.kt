// SPDX-License-Identifier: GPL-2.0-or-later

package org.dolphinemu.dolphinemu.ui.xmb

import android.net.Uri
import org.dolphinemu.dolphinemu.features.settings.model.NativeConfig
import org.dolphinemu.dolphinemu.features.settings.model.StringSetting
import org.dolphinemu.dolphinemu.ui.main.MainActivity
import org.dolphinemu.dolphinemu.utils.GpuDriverHelper
import org.dolphinemu.dolphinemu.utils.GpuDriverInstallResult

/** Native XMB GPU driver screen. */
object XmbGpuDrivers {

    fun show(activity: MainActivity, onPickFile: ((Uri) -> Unit) -> Unit) {
        if (!GpuDriverHelper.supportsCustomDriverLoading()) {
            XmbDialog.show(
                activity = activity,
                title = "Drivers de GPU",
                iconAsset = Xmb.ICON_UPDATES,
                message = "Este aparelho não suporta drivers customizados.",
                primaryLabel = "OK"
            )
            return
        }

        val installed = GpuDriverHelper.getInstalledDriverMetadata()
        val system = GpuDriverHelper.getSystemDriverMetadata(activity)
        val current = installed ?: system
        val labels = listOf(
            "Driver atual: ${current?.name ?: "Desconhecido"}",
            "Instalar driver do arquivo (.zip)",
            "Usar driver do sistema"
        )

        XmbDialog.showItems(
            activity = activity,
            title = "Drivers de GPU",
            iconAsset = Xmb.ICON_UPDATES,
            items = labels.toTypedArray(),
            selectedIndex = 0,
            cancelLabel = "Fechar"
        ) { idx ->
            when (idx) {
                1 -> onPickFile { uri -> install(activity, uri) }
                2 -> {
                    GpuDriverHelper.uninstallDriver()
                    StringSetting.GFX_DRIVER_LIB_NAME.setString(NativeConfig.LAYER_BASE, "")
                    NativeConfig.save(NativeConfig.LAYER_BASE)
                    XmbToast.show(activity, "Driver do sistema restaurado", Xmb.ICON_UPDATES)
                    show(activity, onPickFile)
                }
            }
        }
    }

    private fun install(activity: MainActivity, uri: Uri) {
        XmbToast.show(activity, "Instalando driver...", Xmb.ICON_UPDATES)
        Thread {
            val result = try {
                activity.contentResolver.openInputStream(uri)?.use { stream ->
                    GpuDriverHelper.installDriver(stream)
                } ?: GpuDriverInstallResult.FileNotFound
            } catch (_: Throwable) {
                GpuDriverInstallResult.InvalidArchive
            }
            activity.runOnUiThread {
                if (result == GpuDriverInstallResult.Success) {
                    val metadata = GpuDriverHelper.getInstalledDriverMetadata()
                    if (metadata != null) {
                        StringSetting.GFX_DRIVER_LIB_NAME.setString(
                            NativeConfig.LAYER_BASE, metadata.libraryName
                        )
                        NativeConfig.save(NativeConfig.LAYER_BASE)
                    }
                }
                XmbToast.show(activity, resultText(result), Xmb.ICON_UPDATES)
            }
        }.start()
    }

    private fun resultText(result: GpuDriverInstallResult): String = when (result) {
        GpuDriverInstallResult.Success -> "Driver instalado"
        GpuDriverInstallResult.InvalidArchive -> "Arquivo inválido"
        GpuDriverInstallResult.MissingMetadata -> "Falta o arquivo meta.json"
        GpuDriverInstallResult.InvalidMetadata -> "meta.json inválido"
        GpuDriverInstallResult.UnsupportedAndroidVersion -> "Versão do Android não suportada"
        GpuDriverInstallResult.AlreadyInstalled -> "Driver já instalado"
        GpuDriverInstallResult.FileNotFound -> "Arquivo não encontrado"
    }
}
