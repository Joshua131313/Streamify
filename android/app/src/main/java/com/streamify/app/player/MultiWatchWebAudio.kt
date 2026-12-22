package com.streamify.app.player

import android.net.Uri
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.streamify.app.data.multiWatchAudioScript
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.util.UUID

/** A narrow, origin-checked acknowledgement channel; no native actions are exposed to pages. */
internal class MultiWatchWebAudio(private val web: WebView, url: String, onReady: () -> Unit) : MultiWatchAudioTarget {
    private val origin = Uri.parse(url)
    private val pending = mutableMapOf<String, CompletableDeferred<Boolean>>()
    private var destroyed = false
    private val supported = WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) &&
        WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
    private val script = if (supported) WebViewCompat.addDocumentStartJavaScript(web, multiWatchAudioScript(false), setOf("*")) else null

    init {
        if (supported) {
            // Child frames may have a different provider origin. Their only allowed
            // message is readiness, which re-enters the serial mute barrier.
            WebViewCompat.addWebMessageListener(web, "streamifyAudioBridge", setOf("*")) { _, message, source, mainFrame, _ ->
                if (!destroyed) {
                    runCatching { message.data?.takeIf { it.length <= 2048 }?.let(::JSONObject) }.getOrNull()?.let { result ->
                        if (result.optBoolean("ready", false)) onReady()
                        val sourcePort = source.port.takeIf { it >= 0 } ?: 443
                        val expectedPort = origin.port.takeIf { it >= 0 } ?: 443
                        if (!mainFrame || source.scheme != origin.scheme || source.host != origin.host || sourcePort != expectedPort) return@let
                        pending.remove(result.optString("requestID"))?.complete(result.optBoolean("ok", false))
                    }
                }
            }
        }
    }

    override suspend fun setAudible(audible: Boolean) {
        if (destroyed) return // Native destruction has already stopped this player.
        check(supported) { "Update Android System WebView to switch audio safely." }
        val id = UUID.randomUUID().toString()
        val completion = CompletableDeferred<Boolean>()
        pending[id] = completion
        try {
            web.evaluateJavascript("""
                (() => {
                  const reply = ok => window.streamifyAudioBridge.postMessage(JSON.stringify({requestID:'$id',ok}));
                  if (typeof window.__streamifySetAudible !== 'function') { reply(false); return; }
                  Promise.resolve(window.__streamifySetAudible($audible)).then(() => reply(true), () => reply(false));
                })();
            """.trimIndent(), null)
            check(withTimeout(4_000) { completion.await() }) { "Provider did not confirm audio state" }
        } finally { pending.remove(id) }
    }

    fun prepareToDestroy() {
        script?.remove()
        if (supported) WebViewCompat.removeWebMessageListener(web, "streamifyAudioBridge")
    }

    /** Call after WebView.destroy(), before removing this target from the coordinator. */
    fun destroyed() {
        destroyed = true
        pending.values.forEach { it.complete(true) }
        pending.clear()
    }
}
