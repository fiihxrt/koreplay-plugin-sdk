package com.github.tvbox.osc.mobile.ext.catzip

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FolderZip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.github.tvbox.osc.mobile.extension.ExtensionPage
import com.github.tvbox.osc.mobile.extension.ExtensionRegistry
import com.github.tvbox.osc.mobile.extension.MobileExtension
import com.github.tvbox.osc.mobile.extension.SettingsEntry

class PluginEntry : MobileExtension {
    override fun register(registry: ExtensionRegistry) {
        registry.page(ExtensionPage(id = PAGE, wallpaper = false) { onBack ->
            CatZipScreen(bottomPadding = 0.dp, onBack = onBack)
        })
        registry.settingsEntry(SettingsEntry(
            id = "catzip.settings.import",
            group = "其他",
            title = "猫源 ZIP 导入",
            icon = Icons.Outlined.FolderZip,
            iconColor = Color(0xFF0F766E),
            order = 30,
            value = { CatZipStore.lastSummary() ?: "导入本地猫源压缩包" },
            onClick = { navigator -> navigator.openPage(PAGE) },
        ))
    }

    companion object { const val PAGE = "catzip.page.import" }
}
