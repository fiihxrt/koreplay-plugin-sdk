package com.github.tvbox.osc.mobile.ext.webpages

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import com.github.tvbox.osc.mobile.extension.ExtensionRegistry
import com.github.tvbox.osc.mobile.extension.LocalExtensionNavigator
import com.github.tvbox.osc.mobile.extension.MobileExtension
import com.github.tvbox.osc.mobile.extension.NavTab

class PluginEntry : MobileExtension {
    override fun register(registry: ExtensionRegistry) {
        registry.navTab(NavTab("webpages.tab", "网页", Icons.Rounded.Language, Icons.Rounded.Language, 65) { inset ->
            val c = LocalContext.current
            val nav = LocalExtensionNavigator.current
            val activity = remember(c) { c.findActivity() }
            val dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
            val surfaceColor = MaterialTheme.colorScheme.surface.toArgb()
            val state = remember(c, nav, surfaceColor) { SiteLibraryState(c, nav, surfaceColor) }
            DisposableEffect(state, dispatcher) {
                val callback = object : OnBackPressedCallback(true) {
                    override fun handleOnBackPressed() = state.back()
                }
                state.parentBack = {
                    callback.isEnabled = false
                    try { activity?.onBackPressed() } finally { callback.isEnabled = true }
                }
                dispatcher?.addCallback(callback)
                onDispose { callback.remove(); state.close() }
            }
            // Some older host shells pass 48dp of list padding while drawing a taller floating bar.
            // The windowed reader must leave the entire portrait bar available for touch.
            val bottom = if (c.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT)
                maxOf(inset, 68.dp) else inset
            key(state) {
                SiteLibraryScreen(state, Modifier.fillMaxSize().statusBarsPadding().padding(bottom = bottom))
            }
        })
    }
}

private fun Context.findActivity(): Activity? {
    var context = this
    while (context is ContextWrapper) {
        if (context is Activity) return context
        context = context.baseContext
    }
    return null
}
