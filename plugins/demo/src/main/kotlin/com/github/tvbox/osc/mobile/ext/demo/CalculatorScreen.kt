package com.github.tvbox.osc.mobile.ext.demo

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.github.tvbox.osc.mobile.extension.LocalExtensionNavigator

/** Both entry points edit the same draft. Dialog visibility belongs to the individual screen. */
internal object CalculatorSession {
    var expression by mutableStateOf("2 + 3 × (4 + 2)")
    var lastAnswer by mutableStateOf<String?>(null)
}

@Composable
internal fun CalculatorScreen(bottomPadding: Dp, onBack: (() -> Unit)? = null) {
    val expression = CalculatorSession.expression
    var result by rememberSaveable { mutableStateOf<String?>(null) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var showNavigation by rememberSaveable { mutableStateOf(false) }
    val navigator = LocalExtensionNavigator.current
    Column(
        Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = bottomPadding + 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (onBack != null) TextButton(onClick = onBack) { Text("返回") }
        Text("计算器 Demo", style = MaterialTheme.typography.headlineSmall)
        Text("同一插件演示导航 Tab、设置入口和独立页面。", style = MaterialTheme.typography.bodyMedium)
        OutlinedTextField(value = expression, onValueChange = { CalculatorSession.expression = it; error = null },
            label = { Text("表达式") }, singleLine = true, isError = error != null,
            supportingText = { Text(error ?: "支持 + − × ÷、小数和括号") }, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                runCatching { CalculatorEngine.evaluate(expression) }
                    .onSuccess { result = it; CalculatorSession.lastAnswer = it; error = null }
                    .onFailure { error = it.message ?: "无法计算" }
            }) { Text("计算") }
            TextButton(onClick = { CalculatorSession.expression = ""; error = null }) { Text("清空") }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("接入方式", style = MaterialTheme.typography.titleMedium)
                Text(if (onBack == null) "当前是导航 Tab；bottomPadding 由宿主提供。" else "当前是独立页面；返回回调由宿主提供。")
                TextButton(onClick = { navigator.openPage(PluginEntry.CALCULATOR_PAGE) }) { Text("打开独立计算器页") }
                TextButton(onClick = { showNavigation = !showNavigation }) { Text("宿主导航接口演示") }
                Text(DemoState.lastPlayback?.let { "最近播放：${it.title}，${it.position / 1000} 秒" } ?: "暂无播放进度回调（仅保存在插件内存中）")
            }
        }
        if (showNavigation) NavigationExamples()
        Text("公开宿主接口：com.github.tvbox.osc.mobile.extension。示例不请求额外权限。",
            style = MaterialTheme.typography.bodySmall)
    }
    result?.let { value ->
        AlertDialog(onDismissRequest = { result = null }, title = { Text("计算结果") },
            text = { Text(value) }, confirmButton = { TextButton(onClick = { result = null }) { Text("关闭") } })
    }
}

/** Calls happen only after an explicit user click; IDs must belong to an actual configured source. */
@Composable
private fun NavigationExamples() {
    val navigator = LocalExtensionNavigator.current
    var keyword by rememberSaveable { mutableStateOf("") }
    var tmdbId by rememberSaveable { mutableStateOf("") }
    var sourceKey by rememberSaveable { mutableStateOf("") }
    var vodId by rememberSaveable { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(keyword, { keyword = it }, label = { Text("搜索关键词 / 影片名") }, modifier = Modifier.fillMaxWidth())
        Button(onClick = { navigator.openSearch(keyword.trim()) }, enabled = keyword.isNotBlank()) { Text("打开宿主搜索") }
        OutlinedTextField(tmdbId, { tmdbId = it }, label = { Text("TMDB 电影 ID") }, modifier = Modifier.fillMaxWidth())
        Button(onClick = { tmdbId.toIntOrNull()?.let { navigator.openTmdbDetail(it, isMovie = true) } },
            enabled = (tmdbId.toIntOrNull() ?: 0) > 0) { Text("打开 TMDB 电影详情") }
        OutlinedTextField(sourceKey, { sourceKey = it }, label = { Text("已配置站源的 sourceKey") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(vodId, { vodId = it }, label = { Text("该站源的 vodId") }, modifier = Modifier.fillMaxWidth())
        Button(onClick = { navigator.openVod(sourceKey.trim(), vodId.trim(), keyword.trim(), pic = "") },
            enabled = sourceKey.isNotBlank() && vodId.isNotBlank() && keyword.isNotBlank()) { Text("打开站源影片详情") }
        TextButton(onClick = { navigator.back() }) { Text("关闭当前扩展页（Tab 中不生效）") }
    }
}
