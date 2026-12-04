package com.github.tvbox.osc.mobile.ext.ssh

import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.mutableStateMapOf
import java.util.concurrent.Executors

internal data class HostPulseState(
    val loading: Boolean = false,
    val online: Boolean? = null,
    val metrics: ServerMetrics? = null,
    val error: String? = null,
    val checkedAtMillis: Long = 0L,
)

/**
 * Lightweight, best-effort background status probe for the host library screen — the "server
 * list shows live stats at a glance" idea, scoped down to stay safe and cheap:
 * - Never connects to a host whose fingerprint isn't already trusted (no silent
 *   trust-on-first-use from a background probe the user didn't explicitly start).
 * - Never opens a second connection to a host that already has an active tab; it reads that
 *   tab's own live metrics instead.
 * - Caps concurrency (2 probes at a time) and re-probes a given host no more often than
 *   [minAgeMillis], so viewing the library with many saved hosts can't flood the network.
 */
internal class HostPulseController(private val passwords: HostPasswords, private val store: HostStore) {
    private val main = Handler(Looper.getMainLooper())
    private val pool = Executors.newFixedThreadPool(2)
    private val inFlight = mutableSetOf<String>()
    val states = mutableStateMapOf<String, HostPulseState>()
    @Volatile private var closed = false

    private fun fresh(id: String, minAgeMillis: Long): Boolean {
        val state = states[id] ?: return false
        return !state.loading && System.currentTimeMillis() - state.checkedAtMillis < minAgeMillis
    }

    fun refresh(hosts: List<HostProfile>, liveTabs: List<SshTab>, minAgeMillis: Long = 15_000) {
        if (closed) return
        for (profile in hosts) {
            val tab = liveTabs.firstOrNull { it.profile.id == profile.id }
            if (tab != null) {
                // tab.metrics stays null until the Overview screen has sampled at least once
                // (e.g. the user connected and stayed on Files). Keep whatever metrics this
                // controller already had cached rather than blanking a known-good reading.
                val cachedMetrics = states[profile.id]?.metrics
                states[profile.id] = HostPulseState(online = tab.online, metrics = tab.metrics ?: cachedMetrics,
                    error = tab.metricsError, checkedAtMillis = System.currentTimeMillis())
                continue
            }
            if (profile.id in inFlight || fresh(profile.id, minAgeMillis)) continue
            val fingerprint = store.fingerprint(profile.host, profile.port) ?: continue
            val password = try { passwords.get(profile) } catch (_: Exception) { null } ?: continue
            inFlight += profile.id
            states[profile.id] = (states[profile.id] ?: HostPulseState()).copy(loading = true)
            pool.execute {
                val result = runCatching {
                    val client = SftpConnection()
                    try {
                        client.connect(profile, fingerprint, password)
                        readServerMetrics(client.activeSession())
                    } finally {
                        client.close()
                    }
                }
                main.post {
                    inFlight -= profile.id
                    if (!closed) states[profile.id] = result.fold(
                        { metrics -> HostPulseState(online = true, metrics = metrics, checkedAtMillis = System.currentTimeMillis()) },
                        { error -> HostPulseState(online = false, error = error.message, checkedAtMillis = System.currentTimeMillis()) },
                    )
                }
            }
        }
    }

    fun forget(id: String) {
        states.remove(id)
    }

    fun close() {
        closed = true
        pool.shutdownNow()
    }
}
