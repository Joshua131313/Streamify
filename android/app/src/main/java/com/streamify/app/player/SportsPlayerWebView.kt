package com.streamify.app.player

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Message
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.*
import androidx.compose.runtime.*
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import androidx.webkit.WebMessageCompat
import androidx.webkit.JavaScriptReplyProxy
import com.streamify.app.data.httpsUrl
import com.streamify.app.data.orientationCompatibilityScript
import com.streamify.app.data.playerLoadError
import com.streamify.app.data.sportsPdfCompatibilityScript
import com.streamify.app.data.sportsEmbedBaseURL
import org.json.JSONObject
import java.util.UUID
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

internal data class SportsWebEvents(
    val loading: (Boolean) -> Unit,
    val error: (String?) -> Unit,
    val rendererGone: () -> Unit,
    val fullscreen: (View, WebChromeClient.CustomViewCallback) -> Unit,
    val exitFullscreen: () -> Unit,
    val playing: (Boolean) -> Unit,
    val command: (((Boolean) -> Unit)?) -> Unit
)

private data class SportsFramePlayback(val playing:Boolean,val area:Double,val observed:Long,val command:(Boolean)->Unit)

/** The native bridge belongs to its WebView, while documents have shorter lives. */
private class SportsPlaybackBridge {
    var generation = 0
        private set
    var receive: ((WebMessageCompat, Uri, JavaScriptReplyProxy) -> Unit)? = null
    fun invalidate() { generation++; receive = null }
}

/** One WebView per sports presentation; changing a source navigates that view. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun rememberSportsWebView(context: Context, url: String, reload: Int, recreation: Int, events: SportsWebEvents, direct: Boolean = false): WebView {
    val currentEvents by rememberUpdatedState(events)
    val currentURL by rememberUpdatedState(url)
    val scripts = remember(recreation) { mutableListOf<ScriptHandler>() }
    val bridge = remember(recreation) { SportsPlaybackBridge() }
    val web = remember(recreation) {
        WebView(context).apply {
            layoutParams = ViewGroup.LayoutParams(-1, -1)
            setBackgroundColor(android.graphics.Color.BLACK)
            settings.javaScriptEnabled = true; settings.domStorageEnabled = true
            settings.allowFileAccess = false; settings.allowContentAccess = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            settings.useWideViewPort = true; settings.loadWithOverviewMode = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.setSupportMultipleWindows(true); settings.javaScriptCanOpenWindowsAutomatically = false
            settings.userAgentString = settings.userAgentString.replace("; wv", "").replace("Version/4.0 ", "")
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    return SportsPopupProtection.blocksNavigation(request.url.toString(), request.isForMainFrame, currentURL)
                }
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    if (!SportsPopupProtection.blocksResource(request.url.toString())) return null
                    return WebResourceResponse("text/plain", "UTF-8", 204, "No Content",
                        mapOf("Cache-Control" to "no-store"), ByteArray(0).inputStream())
                }
                override fun onPageStarted(view: WebView, address: String?, favicon: Bitmap?) { currentEvents.loading(true) }
                override fun onPageFinished(view: WebView, address: String?) { currentEvents.loading(false) }
                override fun onReceivedError(view: WebView, request: WebResourceRequest, issue: WebResourceError) {
                    if (request.isForMainFrame || request.url.toString() == currentURL) {
                        currentEvents.loading(false); currentEvents.error(playerLoadError(issue.errorCode))
                    }
                }
                override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                    if (request.isForMainFrame || request.url.toString() == currentURL) {
                        currentEvents.loading(false); currentEvents.error("Source returned HTTP ${response.statusCode}. Try another source.")
                    }
                }
                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    currentEvents.exitFullscreen(); currentEvents.command(null); currentEvents.playing(false)
                    currentEvents.rendererGone(); currentEvents.loading(false)
                    currentEvents.error("The video renderer stopped. Reload or choose another source.")
                    (view.parent as? ViewGroup)?.removeView(view)
                    return true
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onCreateWindow(view: WebView?, dialog: Boolean, gesture: Boolean, result: Message?) = false
                override fun onShowCustomView(view: View, callback: CustomViewCallback) { currentEvents.fullscreen(view, callback) }
                override fun onHideCustomView() { currentEvents.exitFullscreen() }
            }
            if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
                // Removing and recreating this interface while old iframe
                // callbacks are alive can invalidate Chromium reply proxies.
                WebViewCompat.addWebMessageListener(this, "StreamifyPlaybackState", setOf("*")) { _, message, sourceOrigin, _, reply ->
                    bridge.receive?.invoke(message, sourceOrigin, reply)
                }
            }
        }
    }
    LaunchedEffect(web, url, reload, direct) {
        currentEvents.command(null); currentEvents.playing(false)
        currentEvents.loading(true); currentEvents.error(null)
        bridge.invalidate()
        val documentGeneration = bridge.generation
        web.stopLoading()
        scripts.forEach { it.remove() }; scripts.clear()
        if (!httpsUrl(url)) { currentEvents.loading(false); currentEvents.error("Invalid player address."); return@LaunchedEffect }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            scripts += WebViewCompat.addDocumentStartJavaScript(web, SportsPopupProtection.script, setOf("*"))
            val autoplay=context.assets.open("sports-autoplay.js").bufferedReader().use {it.readText()}
            scripts += WebViewCompat.addDocumentStartJavaScript(web,autoplay,setOf("*"))
            scripts += WebViewCompat.addDocumentStartJavaScript(web, sportsPdfCompatibilityScript, setOf("https://embed.st"))
            val host = Uri.parse(url).host?.removePrefix("www.")
            if (host != null) scripts += WebViewCompat.addDocumentStartJavaScript(web, orientationCompatibilityScript, setOf("https://$host", "https://www.$host"))
            if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
                val token = UUID.randomUUID().toString()
                val observedFrames=mutableMapOf<String,SportsFramePlayback>()
                var lastPlaying:Boolean?=null
                // Providers commonly put their real video in a cross-origin
                // iframe. This bridge exposes only session-scoped media state.
                bridge.receive = { message, sourceOrigin, reply ->
                    val sample = runCatching { JSONObject(message.data.orEmpty()) }.getOrNull()
                    val frame=sample?.optString("frame").orEmpty()
                    val area=sample?.optDouble("area",0.0)?:0.0
                    val state=sample?.optString("state")
                    if (bridge.generation == documentGeneration && currentURL == url && sourceOrigin.scheme == "https" && sample?.optString("token") == token &&
                        frame.matches(Regex("[a-zA-Z0-9-]{1,64}")) && area.isFinite() && state in setOf("playing","paused")) {
                        val now=SystemClock.elapsedRealtime()
                        observedFrames.entries.removeAll {now-it.value.observed>3000}
                        if(area>3200)observedFrames[frame]=SportsFramePlayback(state=="playing",area.coerceAtMost(10_000_000.0),now) {play->
                            if (bridge.generation == documentGeneration && currentURL == url) runCatching {reply.postMessage(if(play)"play" else "pause")}
                            Unit
                        }
                        else observedFrames.remove(frame)
                        val primary=observedFrames.values.maxByOrNull {it.area+if(it.playing)100_000_000 else 0}
                        currentEvents.command(primary?.command)
                        val playing=observedFrames.values.any {it.playing}
                        if(lastPlaying!=playing){lastPlaying=playing;currentEvents.playing(playing)}
                    }
                }
                scripts += WebViewCompat.addDocumentStartJavaScript(web, """
                    (() => {
                      const frame=Math.random().toString(36).slice(2);
                      window.StreamifyPlaybackState.onmessage = event => {
                        if (event.data !== 'play' && event.data !== 'pause') return;
                        const videos = Array.from(document.querySelectorAll('video')).filter(v=>v.isConnected&&v.getBoundingClientRect().width*v.getBoundingClientRect().height>3200);
                        const video = videos.find(v => !v.paused && !v.ended) || videos.find(v => v.readyState >= 2);
                        if (!video) return;
                        if (event.data === 'pause') video.pause();
                        else { const result = video.play(); if (result) result.catch(() => {}); }
                      };
                      setInterval(() => {
                        const videos = Array.from(document.querySelectorAll('video')).filter(v=>v.isConnected&&v.readyState>=2)
                          .map(v=>({video:v,area:v.getBoundingClientRect().width*v.getBoundingClientRect().height})).filter(v=>v.area>3200);
                        const primary=videos.sort((a,b)=>(b.area+(!b.video.paused&&!b.video.ended?1e8:0))-(a.area+(!a.video.paused&&!a.video.ended?1e8:0)))[0];
                        const state=primary&&!primary.video.paused&&!primary.video.ended?'playing':'paused';
                        window.StreamifyPlaybackState.postMessage(JSON.stringify({token:'$token',frame,state,area:primary?.area||0}));
                      }, 500);
                    })();
                """.trimIndent(), setOf("*"))
            }
        }
        // Both renderers use the same retained WebView and provider address.
        if (web.width == 0 || web.height == 0) suspendCancellableCoroutine<Unit> { continuation ->
            val listener = object : View.OnLayoutChangeListener {
                override fun onLayoutChange(view: View, left: Int, top: Int, right: Int, bottom: Int,
                    oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int) {
                    if (right > left && bottom > top) {
                        web.removeOnLayoutChangeListener(this)
                        if (continuation.isActive) continuation.resume(Unit)
                    }
                }
            }
            web.addOnLayoutChangeListener(listener)
            continuation.invokeOnCancellation { web.post { web.removeOnLayoutChangeListener(listener) } }
        }
        val wrapperBaseURL = sportsEmbedBaseURL(url, context.packageName)
        if (direct) {
            if (wrapperBaseURL != url) web.loadUrl(url, mapOf("Referer" to wrapperBaseURL))
            else web.loadUrl(url)
        }
        else {
            val escaped = android.text.TextUtils.htmlEncode(url)
            web.loadDataWithBaseURL(wrapperBaseURL, """
                <!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
                <style>html,body{margin:0;width:100%;height:100%;background:#000;overflow:hidden}iframe{position:fixed;inset:0;width:100%;height:100%;border:0}</style>
                </head><body><iframe src="$escaped" allow="autoplay; encrypted-media; fullscreen; picture-in-picture" allowfullscreen></iframe></body></html>
            """.trimIndent(), "text/html", "UTF-8", null)
        }
    }
    DisposableEffect(web) {
        onDispose {
            bridge.invalidate()
            scripts.forEach { runCatching { it.remove() } }; scripts.clear()
            // PlayerActivity owns lifecycle/PiP cleanup, WebView destruction,
            // and consequently final native bridge teardown.
        }
    }
    return web
}
