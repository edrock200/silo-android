package org.siloserver.silo.common.iptv

import java.util.concurrent.CopyOnWriteArraySet
import org.siloserver.silo.common.diagnostics.SiloLog
import org.siloserver.silo.model.diagnostics.DiagnosticsLogCategory

/**
 * IPTV log lines, through the app's [SiloLog] with the `[iptv]` prefix.
 *
 * Never log a stream, playlist, guide or API address: Xtream puts the login
 * in the path and the query. Log decisions, counts and status codes; describe
 * a failure with [IptvRedactor.describe], never with the raw exception.
 */
object IptvLog {
    private const val TAG = "iptv"

    fun d(message: String) = SiloLog.d(DiagnosticsLogCategory.OTHER, TAG, "[iptv] ${IptvRedactor.redact(message)}")
    fun i(message: String) = SiloLog.i(DiagnosticsLogCategory.OTHER, TAG, "[iptv] ${IptvRedactor.redact(message)}")
    fun w(message: String) = SiloLog.w(DiagnosticsLogCategory.OTHER, TAG, "[iptv] ${IptvRedactor.redact(message)}")
}

/**
 * Removes logins and addresses from text that may reach a log or the UI.
 * Every source registers its secrets (password, username, server, playlist and
 * guide addresses) when it is loaded; any `scheme://…` address left is
 * replaced as a whole.
 */
object IptvRedactor {
    private val secrets = CopyOnWriteArraySet<String>()
    private val URL = Regex("""[A-Za-z][A-Za-z0-9+.-]*://\S+""")

    fun register(value: String?) {
        val v = value?.trim() ?: return
        // Short values (a 1–2 letter username) would blank out ordinary words.
        if (v.length >= 3) secrets += v
    }

    fun registerAll(config: IptvSourceConfig) {
        register(config.xtreamPassword)
        register(config.xtreamUsername)
        register(config.xtreamServer)
        register(config.m3uUrl)
        config.epgUrls.forEach(::register)
    }

    fun redact(text: String): String {
        var out = URL.replace(text, "<address>")
        for (s in secrets) {
            if (out.contains(s)) out = out.replace(s, "<redacted>")
        }
        return out
    }

    /** A loggable description of [error]: its class and a redacted message. */
    fun describe(error: Throwable): String {
        val message = error.message?.let(::redact)?.take(160)
        return if (message.isNullOrBlank()) error.javaClass.simpleName else "${error.javaClass.simpleName}: $message"
    }
}
