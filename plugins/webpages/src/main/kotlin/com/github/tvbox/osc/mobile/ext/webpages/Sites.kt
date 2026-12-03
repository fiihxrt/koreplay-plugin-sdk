package com.github.tvbox.osc.mobile.ext.webpages

import android.content.Context
import okhttp3.HttpUrl
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal data class Site(val title: String, val url: HttpUrl) {
    fun owns(other: HttpUrl?): Boolean =
        other != null && url.scheme() == other.scheme() && url.host() == other.host() && url.port() == other.port()
}

internal object Sites {
    private fun prefs(c: Context) = c.getSharedPreferences("webpages.library", Context.MODE_PRIVATE)

    fun parse(input: String): HttpUrl? {
        var value = input.trim()
        if (!value.contains("://")) value = "https://$value"
        val parsed = HttpUrl.parse(value) ?: return null
        if (parsed.username().isNotEmpty() || parsed.password().isNotEmpty() || value.contains(Regex("(?s).*\\s.*")))
            return null
        return parsed
    }

    fun load(c: Context): MutableList<Site> {
        val sites = mutableListOf<Site>()
        try {
            val stored = JSONArray(prefs(c).getString("sites", "[]"))
            for (i in 0 until stored.length()) {
                val item = stored.optJSONObject(i) ?: continue
                val url = HttpUrl.parse(item.optString("url")) ?: continue
                sites.add(Site(item.optString("title", url.host()), url))
            }
        } catch (ignored: JSONException) {
        }
        return sites
    }

    fun save(c: Context, sites: List<Site>) {
        val items = JSONArray()
        try {
            for (s in sites) items.put(JSONObject().put("title", s.title).put("url", s.url.toString()))
        } catch (e: JSONException) {
            throw IllegalStateException(e)
        }
        prefs(c).edit().putString("sites", items.toString()).apply()
    }

    fun select(c: Context, site: Site) {
        prefs(c).edit().putString("selected", site.url.toString()).apply()
    }

    fun selected(c: Context): Site? {
        val selected = prefs(c).getString("selected", "")
        return load(c).find { it.url.toString() == selected }
    }
}
