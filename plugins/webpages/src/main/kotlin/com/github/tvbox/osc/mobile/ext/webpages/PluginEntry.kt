package com.github.tvbox.osc.mobile.ext.webpages

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.github.tvbox.osc.mobile.extension.ExtensionRegistry
import com.github.tvbox.osc.mobile.extension.LocalExtensionNavigator
import com.github.tvbox.osc.mobile.extension.MobileExtension
import com.github.tvbox.osc.mobile.extension.NavTab

class PluginEntry : MobileExtension {
    // Tabs leave composition during ordinary navigation. Keep one live browser per host
    // Activity so DOM state and history survive, and release it when that Activity ends.
    private val sessions = mutableMapOf<LifecycleOwner, SiteLibraryState>()
    private val onHostDestroyed = LifecycleEventObserver { owner, event ->
        if (event == Lifecycle.Event.ON_DESTROY) sessions.remove(owner)?.close()
    }

    override fun register(registry: ExtensionRegistry) {
        registry.navTab(NavTab("webpages.tab", "网页", Icons.Rounded.Language, Icons.Rounded.Language, 65) { inset ->
            val c = LocalContext.current
            val nav = LocalExtensionNavigator.current
            val activity = remember(c) { c.findActivity() }
            val dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
            val surfaceColor = MaterialTheme.colorScheme.surface.toArgb()
            val owner = activity as? LifecycleOwner
            val state = remember(c, owner) {
                if (owner == null) SiteLibraryState(c, nav, surfaceColor)
                else sessions.getOrPut(owner) {
                    owner.lifecycle.addObserver(onHostDestroyed)
                    SiteLibraryState(c, nav, surfaceColor)
                }
            }
            val browser = state.controller
            SideEffect {
                state.navigator = nav
                browser?.setNavigationInset(inset.value)
            }
            DisposableEffect(state, dispatcher) {
                val callback = object : OnBackPressedCallback(true) {
                    override fun handleOnBackPressed() = state.back()
                }
                state.parentBack = {
                    callback.isEnabled = false
                    try { activity?.onBackPressed() } finally { callback.isEnabled = true }
                }
                dispatcher?.addCallback(callback)
                onDispose {
                    callback.remove()
                    state.parentBack = null
                    if (owner == null) state.close()
                }
            }
            key(state) {
                SiteLibraryScreen(state, Modifier.fillMaxSize().statusBarsPadding())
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
