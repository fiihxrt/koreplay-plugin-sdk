package com.github.tvbox.osc.mobile.ext.catzip

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun CatZipScreen(bottomPadding: Dp, onBack: () -> Unit) {
    val context = LocalContext.current
    CatZipStore.init(context)
    val scope = rememberCoroutineScope()
    var logs by remember { mutableStateOf(listOf<String>()) }
    var busy by remember { mutableStateOf(false) }
    var savedName by remember { mutableStateOf(CatZipStore.savedZipName()) }
    val targetDir = remember { CatZipStore.targetDir(context) }

    fun log(line: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        logs = logs + "[$time] $line"
        android.util.Log.i("CatZip", line)
    }

    fun doImport(uri: Uri) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                val name = displayName(context, uri) ?: uri.lastPathSegment ?: "cat.zip"
                log("开始导入：$name")
                val result = withContext(Dispatchers.IO) {
                    CatZipImporter.importZip(
                        open = { context.contentResolver.openInputStream(uri) ?: error("无法打开所选文件") },
                        targetDir = targetDir,
                        log = { log(it) },
                    )
                }
                val summary = "已导入 $name（${result.files.size} 个文件${if (result.md5Checked) "，md5 已校验" else ""}）"
                CatZipStore.save(uri, name, summary)
                savedName = name
                log(summary)
                log("猫源目录：${targetDir.absolutePath}")
                log("首次使用请在接口配置里把本地接口目录选为上面这个目录；之后一键重新导入即可更新。")
            } catch (e: Exception) {
                log("导入失败：${e.message}")
            } finally {
                busy = false
            }
        }
    }

    val registry = LocalActivityResultRegistryOwner.current?.activityResultRegistry
    val picker = remember(registry) { mutableStateOf<ActivityResultLauncher<Intent>?>(null) }
    DisposableEffect(registry) {
        val registration = registry?.register("catzip-pick", ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                val uri = result.data?.data
                if (uri == null) {
                    log("文件选择器未返回文档")
                } else {
                    // 持久化读权限，记住路径后一键重新导入
                    try {
                        context.contentResolver.takePersistableUriPermission(
                            uri, Intent.FLAG_GRANT_READ_URI_PERMISSION,
                        )
                    } catch (e: Exception) {
                        log("持久化文件权限失败（重新导入时可能需重选）：${e.message}")
                    }
                    doImport(uri)
                }
            }
        }
        picker.value = registration
        onDispose {
            registration?.unregister()
            picker.value = null
        }
    }

    Column(
        Modifier.fillMaxSize().padding(16.dp).padding(bottom = bottomPadding)
            .verticalScroll(rememberScrollState()),
    ) {
        Text("猫源 ZIP 导入", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(8.dp))
        Text(
            "选择本地猫源压缩包（内含 index.js 与 index.config.js），校验后解压为本地猫源目录。",
            style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(Modifier.height(16.dp))
        Button(
            onClick = {
                try {
                    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("application/zip")
                        .putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                    picker.value?.launch(intent) ?: log("系统文件选择器不可用")
                } catch (e: Exception) {
                    log("无法打开系统文件选择器：${e.message}")
                }
            },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (busy) "导入中…" else "选择猫源 ZIP 导入") }
        Spacer(Modifier.height(12.dp))
        OutlinedButton(
            onClick = {
                val uri = CatZipStore.savedZipUri()
                if (uri == null) {
                    log("还没有记住的 ZIP 路径，请先选择导入一次")
                } else {
                    log("一键重新导入：${savedName ?: uri}")
                    doImport(uri)
                }
            },
            enabled = !busy && savedName != null,
            modifier = Modifier.fillMaxWidth(),
        ) { Text("一键重新导入新版${savedName?.let { "（$it）" } ?: ""}") }
        Spacer(Modifier.height(16.dp))
        Text("猫源目录：${targetDir.absolutePath}", style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(16.dp))
        logs.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}

private fun displayName(context: Context, uri: Uri): String? {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) return c.getString(0)
    }
    return null
}
