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
    // The host disposes the tab while showing playback. A live WebView preserves JS-only
    // episode lists and scroll position that WebView.saveState() cannot reconstruct.
    private val awaitingReturn = mutableMapOf<LifecycleOwner, SiteLibraryState>()
    private val onHostDestroyed = LifecycleEventObserver { owner, event ->
        if (event == Lifecycle.Event.ON_DESTROY) awaitingReturn.remove(owner)?.close()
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
                val previous = owner?.let { awaitingReturn.remove(it) }
                if (owner != null && previous != null) owner.lifecycle.removeObserver(onHostDestroyed)
                previous ?: SiteLibraryState(c, nav, surfaceColor)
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
                state.controller?.awaitingHostReturn = false
                dispatcher?.addCallback(callback)
                onDispose {
                    callback.remove()
                    state.parentBack = null
                    if (owner != null && owner.lifecycle.currentState != Lifecycle.State.DESTROYED &&
                        state.controller?.awaitingHostReturn == true) {
                        awaitingReturn.put(owner, state)?.takeUnless { it === state }?.close()
                        owner.lifecycle.addObserver(onHostDestroyed)
                    } else state.close()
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
