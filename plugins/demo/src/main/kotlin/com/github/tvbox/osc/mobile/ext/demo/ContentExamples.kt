package com.github.tvbox.osc.mobile.ext.demo

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.github.tvbox.osc.mobile.extension.DetailTab
import com.github.tvbox.osc.mobile.extension.ExtensionRegistry
import com.github.tvbox.osc.mobile.extension.PlaySourcePreference
import com.github.tvbox.osc.mobile.extension.PlaybackListener
import com.github.tvbox.osc.mobile.extension.PlaybackProgress
import com.github.tvbox.osc.mobile.extension.TmdbAction

/** No Activity/Context and no unbounded history; process exit discards these examples. */
internal object DemoState {
    var lastPlayback by mutableStateOf<PlaybackProgress?>(null)
    // null means no preference. Populate only after a real source is selected by the user.
    var preferredSource: PlaySourcePreference? = null
}

internal fun registerContentExamples(registry: ExtensionRegistry) {
    registry.detailTab(DetailTab(id = "demo.detail.context", title = "Demo", order = 60) { context ->
        ExampleColumn {
            Text("影片上下文：${context.title}")
            Text("站源 ${context.sourceKey.orEmpty()} · ID ${context.vodId} · 年份 ${context.year}")
            Text("TMDB ${context.tmdbId.orEmpty()} · 类型提示 ${context.isMovieHint}")
            Text("页面状态键 ${context.showKey} · 深色 ${context.dark}")
            Button(onClick = { context.showOverlay { dismiss -> ExampleOverlay(context.title, dismiss) } }) {
                Text("打开宿主整页覆盖层")
            }
        }
    })
    registry.tmdbAction(TmdbAction(id = "demo.tmdb.context", label = "Demo", icon = Icons.Outlined.Home, order = 60) { context ->
        ExampleColumn {
            Text("TMDB ${context.tmdbId} · ${context.title} · ${context.year}")
            Text("电影 ${context.isMovie} · 站源 ${context.sourceKey.orEmpty()} · 影片 ${context.vodId.orEmpty()}")
            Button(onClick = { context.showOverlay { dismiss -> ExampleOverlay(context.title, dismiss) } }) { Text("打开覆盖层") }
            TextButton(onClick = context.dismiss) { Text("关闭面板") }
        }
    })
    registry.playbackListener(PlaybackListener { progress -> DemoState.lastPlayback = progress })
    registry.playSource { DemoState.preferredSource }
}

@Composable
private fun ExampleColumn(content: @Composable () -> Unit) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) { content() }
}

@Composable
private fun ExampleOverlay(title: String, dismiss: () -> Unit) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        ExampleColumn {
            Text(title, style = MaterialTheme.typography.titleLarge)
            Text("这是 showOverlay 托管的覆盖层，不是新注册的页面。")
            Button(onClick = dismiss) { Text("关闭覆盖层") }
        }
    }
}
