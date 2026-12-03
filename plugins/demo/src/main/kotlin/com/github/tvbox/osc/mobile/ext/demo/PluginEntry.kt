package com.github.tvbox.osc.mobile.ext.demo

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Home
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.github.tvbox.osc.mobile.extension.ExtensionPage
import com.github.tvbox.osc.mobile.extension.ExtensionRegistry
import com.github.tvbox.osc.mobile.extension.MobileExtension
import com.github.tvbox.osc.mobile.extension.NavTab
import com.github.tvbox.osc.mobile.extension.SettingsEntry

/** The class name, package and public no-argument constructor are the entry contract. */
class PluginEntry : MobileExtension {
    override fun register(registry: ExtensionRegistry) {
        // Register once. No Activity, network, disk scan or long-running work here.
        registry.page(ExtensionPage(id = CALCULATOR_PAGE, wallpaper = false) { onBack ->
            CalculatorScreen(bottomPadding = 0.dp, onBack = onBack)
        })
        registry.settingsEntry(SettingsEntry(
            id = "demo.settings.calculator",
            group = "其他",
            title = "计算器 Demo",
            icon = Icons.Outlined.Home,
            iconColor = Color(0xFF2563EB),
            order = 20,
            value = { CalculatorSession.lastAnswer?.let { "上次结果：$it" } ?: "独立插件示例" },
            onClick = { navigator -> navigator.openPage(CALCULATOR_PAGE) },
        ))
        registry.navTab(NavTab(
            id = "demo.tab.calculator",
            label = "计算器",
            icon = Icons.Outlined.Home,
            activeIcon = Icons.Outlined.Home,
            order = 60,
            visible = { true },
            openAtStartup = { false },
        ) { bottomPadding -> CalculatorScreen(bottomPadding) })

        // Other supported extension points: read-only context, progress and optional preference.
        // Delete this call if the plugin only needs a tab and a settings page.
        registerContentExamples(registry)
    }

    companion object { const val CALCULATOR_PAGE = "demo.page.calculator" }
}
