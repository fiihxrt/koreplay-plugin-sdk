package com.github.tvbox.osc.mobile.ext.ssh

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.IDN
import java.util.Locale

internal data class HostProfile(
    val id: String,
    val name: String,
    val host: String,
    val port: Int,
    val user: String,
    val group: String = "",
    val macAddress: String = "",
    val lastConnectedAtMillis: Long = 0L,
    val favorite: Boolean = false,
)

private val hexWord = Regex("[0-9a-fA-F]{1,4}")
private val zoneId = Regex("[a-zA-Z0-9_.-]+")

private fun ipv4Octets(text: String): List<Int>? {
    val parts = text.split('.')
    if (parts.size != 4) return null
    return parts.map { part ->
        if (part.length !in 1..3 || !part.all { it in '0'..'9' }) return null
        if (part.length > 1 && part.startsWith('0')) return null
        part.toInt().takeIf { it <= 255 } ?: return null
    }
}

private fun ipv6Key(literal: String): String? {
    var address = literal.substringBefore('%')
    val zone = literal.substring(address.length)
    if (zone.isNotEmpty() && !zoneId.matches(zone.drop(1))) return null

    // An IPv4 tail occupies the final two 16-bit words.
    if ('.' in address) {
        val tail = address.lastIndexOf(':') + 1
        val octets = ipv4Octets(address.substring(tail)) ?: return null
        val high = (octets[0] * 256 + octets[1]).toString(16)
        val low = (octets[2] * 256 + octets[3]).toString(16)
        address = address.substring(0, tail) + "$high:$low"
    }
    fun words(part: String) = if (part.isEmpty()) emptyList() else part.split(':')
    val halves = address.split("::", limit = 2)
    val left = words(halves.first())
    val right = words(halves.getOrElse(1) { "" })
    val missing = 8 - left.size - right.size
    if ((halves.size == 1 && missing != 0) || (halves.size == 2 && missing < 1)) return null
    if (!left.all(hexWord::matches) || !right.all(hexWord::matches)) return null
    return (left + List(missing) { "0" } + right).joinToString(":") { it.toInt(16).toString(16) } + zone
}

private fun dnsOrIpv4(host: String): String? {
    val ascii = try {
        IDN.toASCII(host, IDN.USE_STD3_ASCII_RULES).lowercase(Locale.ROOT)
    } catch (_: IllegalArgumentException) {
        return null
    }
    val name = ascii.removeSuffix(".")
    if (name.length !in 1..253) return null
    if (name.all { it in '0'..'9' || it == '.' } && ipv4Octets(name) == null) return null
    return ascii
}

private fun unbracket(text: String): String =
    if (text.startsWith('[') && text.endsWith(']')) text.substring(1, text.length - 1) else text

internal fun sshHost(host: String): String {
    val text = host.trim()
    return if (':' in text) unbracket(text) else dnsOrIpv4(text) ?: text
}

internal fun hostKey(host: String): String? {
    if (host.any(Char::isISOControl)) return null
    val text = host.trim()
    return if (':' in text) ipv6Key(unbracket(text)) else dnsOrIpv4(text)?.removeSuffix(".")
}

internal fun profileError(name: String, host: String, port: String, user: String): String? {
    val number = port.trim()
    return when {
        name.isBlank() -> "请输入主机名称"
        name.any(Char::isISOControl) -> "主机名称不能包含控制字符"
        host.isBlank() -> "请输入主机地址"
        hostKey(host) == null -> "请输入有效的域名、IPv4 或 IPv6 地址"
        port.any(Char::isISOControl) || !number.all { it in '0'..'9' } || number.toIntOrNull() !in 1..65535 ->
            "端口必须是 1 到 65535 之间的整数"
        user.isBlank() -> "请输入用户名"
        user.any(Char::isISOControl) || user.trim().any(Char::isWhitespace) -> "用户名不能包含空白或控制字符"
        else -> null
    }
}

internal interface HostPreferences {
    fun snapshot(): Map<String, *>
    fun commit(changes: Map<String, String?>): Boolean
}

private class AndroidHostPreferences(context: Context) : HostPreferences {
    private val prefs = context.getSharedPreferences("ssh.hosts", Context.MODE_PRIVATE)
    override fun snapshot(): Map<String, *> = prefs.all

    override fun commit(changes: Map<String, String?>): Boolean {
        val editor = prefs.edit()
        for ((key, value) in changes) {
            if (value == null) editor.remove(key) else editor.putString(key, value)
        }
        return editor.commit()
    }
}

internal class HostStore(private val prefs: HostPreferences) {
    constructor(context: Context) : this(AndroidHostPreferences(context))

    fun load(): List<HostProfile> {
        val values = prefs.snapshot()
        return values.keys.mapNotNull { key ->
            if (!key.startsWith("profile/") || !key.endsWith("/host")) return@mapNotNull null
            val prefix = key.removeSuffix("/host")
            val id = prefix.removePrefix("profile/")
            val name = values["$prefix/name"] as? String ?: return@mapNotNull null
            val host = values[key] as? String ?: return@mapNotNull null
            val port = values["$prefix/port"] as? String ?: return@mapNotNull null
            val user = values["$prefix/user"] as? String ?: return@mapNotNull null
            if (id.isBlank() || profileError(name, host, port, user) != null) return@mapNotNull null
            HostProfile(
                id = id,
                name = name,
                host = host,
                port = port.trim().toInt(),
                user = user,
                group = values["$prefix/group"] as? String ?: "",
                macAddress = (values["$prefix/mac"] as? String ?: "").takeIf { macAddressError(it) == null } ?: "",
                lastConnectedAtMillis = (values["$prefix/lastConnected"] as? String)?.toLongOrNull() ?: 0L,
                favorite = values["$prefix/favorite"] == "true",
            )
        }.sortedWith(compareBy(HostProfile::name, HostProfile::id))
    }

    fun save(profile: HostProfile) {
        require(profile.id.isNotBlank() && !profile.id.any(Char::isISOControl)) { "主机资料标识无效" }
        require(!profile.group.any(Char::isISOControl)) { "分组不能包含控制字符" }
        profileError(profile.name, profile.host, profile.port.toString(), profile.user)?.let {
            throw IllegalArgumentException(it)
        }
        macAddressError(profile.macAddress)?.let { throw IllegalArgumentException(it) }
        val prefix = "profile/${profile.id}"
        val fields = mapOf(
            "$prefix/name" to profile.name.trim(),
            "$prefix/host" to profile.host.trim(),
            "$prefix/port" to profile.port.toString(),
            "$prefix/user" to profile.user.trim(),
            "$prefix/group" to profile.group.trim(),
            "$prefix/mac" to profile.macAddress.trim(),
            "$prefix/lastConnected" to profile.lastConnectedAtMillis.toString(),
            "$prefix/favorite" to profile.favorite.toString(),
        )
        check(prefs.commit(fields)) { "保存主机资料失败" }
    }

    fun remove(id: String) {
        val fields = listOf("name", "host", "port", "user", "group", "mac", "lastConnected", "favorite")
        check(prefs.commit(fields.associate { "profile/$id/$it" to null })) { "删除主机资料失败" }
    }

    private fun fingerprintKey(host: String, port: Int): String? {
        if (port !in 1..65535) return null
        return hostKey(host)?.let { "fingerprint/$port/$it" }
    }

    fun fingerprint(host: String, port: Int): String? = synchronized(trustLock) {
        val key = fingerprintKey(host, port) ?: return null
        prefs.snapshot()[key] as? String
    }

    fun trustFirst(host: String, port: Int, fingerprint: String): Boolean = synchronized(trustLock) {
        val key = fingerprintKey(host, port) ?: return false
        if (fingerprint.isBlank() || fingerprint.any(Char::isISOControl)) return false
        val known = prefs.snapshot()[key]
        if (known != null) return known == fingerprint
        if (prefs.commit(mapOf(key to fingerprint))) return true
        // A failed SharedPreferences commit may already have published its in-memory value.
        prefs.commit(mapOf(key to null))
        false
    }

    private companion object {
        val trustLock = Any()
    }
}

/** Exports host profiles (never passwords) as a JSON array, for the user's own backup or transfer. */
internal fun exportHostsJson(hosts: List<HostProfile>): String {
    val array = JSONArray()
    for (profile in hosts) {
        array.put(JSONObject().apply {
            put("name", profile.name)
            put("host", profile.host)
            put("port", profile.port)
            put("user", profile.user)
            put("group", profile.group)
            put("macAddress", profile.macAddress)
            put("favorite", profile.favorite)
        })
    }
    return array.toString(2)
}

/** Parses a JSON array produced by [exportHostsJson]. Each entry gets a fresh ID so importing never
 * collides with an existing host; invalid entries are skipped rather than failing the whole import. */
internal fun parseHostsJson(text: String): List<HostProfile> {
    val array = JSONArray(text.trim())
    val result = mutableListOf<HostProfile>()
    for (index in 0 until array.length()) {
        val entry = array.optJSONObject(index) ?: continue
        val name = entry.optString("name").trim()
        val host = entry.optString("host").trim()
        val port = entry.optString("port", entry.optInt("port", -1).toString())
        val user = entry.optString("user").trim()
        val group = entry.optString("group", "")
        val mac = entry.optString("macAddress", "")
        if (profileError(name, host, port, user) != null || macAddressError(mac) != null) continue
        result += HostProfile(
            id = java.util.UUID.randomUUID().toString(), name = name, host = host, port = port.trim().toInt(),
            user = user, group = group, macAddress = mac, favorite = entry.optBoolean("favorite", false),
        )
    }
    return result
}
