package com.github.tvbox.osc.mobile.ext.catzip

import android.content.Context
import android.net.Uri
import java.io.File

/** 记住 zip 路径（Uri）与上次导入结果，支撑一键重新导入。 */
object CatZipStore {
    private const val PREFS = "catzip.store"
    @Volatile private var appContext: Context? = null

    fun init(context: Context) { appContext = context.applicationContext }

    private fun prefs() = appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun savedZipUri(): Uri? = prefs()?.getString("zipUri", null)?.let { Uri.parse(it) }
    fun savedZipName(): String? = prefs()?.getString("zipName", null)
    fun lastSummary(): String? = prefs()?.getString("lastSummary", null)

    fun save(uri: Uri, name: String, summary: String) {
        prefs()?.edit()
            ?.putString("zipUri", uri.toString())
            ?.putString("zipName", name)
            ?.putString("lastSummary", summary)
            ?.apply()
    }

    /** 解压目标：应用外部文件目录下的 cat-source，接口配置里选此目录一次即可。 */
    fun targetDir(context: Context): File {
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        return File(base, "cat-source")
    }
}
