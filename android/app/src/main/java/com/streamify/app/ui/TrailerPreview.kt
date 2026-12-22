package com.streamify.app.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun TrailerPreview(url: String?, poster: String?, active: Boolean, height: Dp = 240.dp,
    onPreviewFinished: (() -> Unit)? = null, showAudioControl: Boolean = false, fallbackUrl: String? = null,
    autoplayDelayMillis: Long = 0L) {
    val context=LocalContext.current
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    var foreground by remember { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    DisposableEffect(lifecycle) {
        val observer=LifecycleEventObserver { _,_ -> foreground=lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) }
        lifecycle.addObserver(observer); onDispose { lifecycle.removeObserver(observer) }
    }
    val id=remember(url) { url?.let { Uri.parse(it).getQueryParameter("v") }?.takeIf { Regex("[A-Za-z0-9_-]{6,30}").matches(it) } }
    var playing by remember(id) { mutableStateOf(false) }
    var muted by remember(id) { mutableStateOf(true) }
    var ended by remember(id) { mutableStateOf(false) }
    var failed by remember(id) { mutableStateOf(false) }
    val hoverPreview = onPreviewFinished != null
    val finishPreview by rememberUpdatedState(onPreviewFinished)
    val canPreview = active && foreground
    var autoplayReady by remember(id, autoplayDelayMillis) { mutableStateOf(autoplayDelayMillis == 0L) }
    val shouldPlay = canPreview && autoplayReady
    val wantsPlayback = shouldPlay && !failed && (!showAudioControl || !ended)
    val latestActive by rememberUpdatedState(wantsPlayback)
    LaunchedEffect(id, canPreview, autoplayDelayMillis) {
        if (id != null && canPreview && !autoplayReady) {
            delay(autoplayDelayMillis)
            autoplayReady = true
        }
    }
    val web=remember(id, showAudioControl) { if(id==null) null else WebView(context).apply {
        layoutParams = android.view.ViewGroup.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
        setBackgroundColor(android.graphics.Color.BLACK)
        webChromeClient = android.webkit.WebChromeClient()
        settings.javaScriptEnabled=true;settings.domStorageEnabled=true;settings.mediaPlaybackRequiresUserGesture=false
        settings.allowFileAccess=false;settings.allowContentAccess=false
        webViewClient=object:WebViewClient() {
            override fun shouldOverrideUrlLoading(view:WebView,request:android.webkit.WebResourceRequest)=request.isForMainFrame
            override fun onPageFinished(view:WebView,url:String?) { view.evaluateJavascript("window.wanted=${latestActive}; window.control&&control();",null) }
        }
        val frameInteraction = if (showAudioControl) "pointer-events:none" else ""
        val document = """<!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1"><style>html,body,#p{margin:0;width:100vw;height:100vh;background:#000;overflow:hidden}iframe{position:absolute;inset:0;width:100vw!important;height:100vh!important;border:0;$frameInteraction}</style></head><body><div id="p"></div><script>
        var p,wanted=false,previewState=-2;function control(){if(!p||!p.playVideo)return;if(wanted)p.playVideo();else p.pauseVideo();}
        function onYouTubeIframeAPIReady(){p=new YT.Player('p',{videoId:'$id',playerVars:{playsinline:1,controls:${if (showAudioControl) 0 else 1},rel:0,origin:'https://com.streamify.app'},events:{onReady:function(){p.mute();control();},onStateChange:function(e){previewState=e.data;},onError:function(){previewState=-9;},onAutoplayBlocked:function(){previewState=-9;}}});}
        </script><script src="https://www.youtube.com/iframe_api" onerror="previewState=-9"></script></body></html>"""
        var loaded = false
        // Start only after the native video surface has a real size.
        addOnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
            if (!loaded && right > left && bottom > top) {
                loaded = true
                loadDataWithBaseURL("https://com.streamify.app/", document, "text/html", "UTF-8", null)
            }
        }
    } }
    DisposableEffect(web) { onDispose { web?.stopLoading();web?.loadUrl("about:blank");web?.destroy() } }
    LaunchedEffect(web, wantsPlayback) {
        if (wantsPlayback) web?.onResume()
        web?.evaluateJavascript("window.wanted=$wantsPlayback;window.control&&control();",null)
        if (!wantsPlayback) web?.onPause()
    }
    LaunchedEffect(web) { if(web!=null) while(true) {
        web.evaluateJavascript("window.previewState") { raw -> when(raw) { "1" -> {playing=true;ended=false}; "0" -> {playing=false;ended=true}; "-9" -> {failed=true;playing=false} } }
        delay(500)
    } }
    LaunchedEffect(web, hoverPreview, playing, ended, failed) {
        if (!hoverPreview) return@LaunchedEffect
        if (web == null || ended || failed) finishPreview?.invoke()
        else if (!playing) {
            delay(10_000)
            finishPreview?.invoke()
        }
    }
    LaunchedEffect(web, shouldPlay, playing, ended, failed, showAudioControl) {
        if (web != null && shouldPlay && showAudioControl && !playing && !ended && !failed) {
            delay(20_000)
            failed = true
        }
    }
    Box(Modifier.fillMaxWidth().height(height)) {
        // Never alpha-layer the WebView: hardware video surfaces can stay black
        // after being composited at zero alpha. Cover it with the poster instead.
        if (web != null && !(hoverPreview && (failed || ended))) AndroidView(factory={web},modifier=Modifier.fillMaxSize())
        val showPoster = web == null || failed || if (hoverPreview) ended else !playing
        if (showPoster) RemoteImage(poster,null,Modifier.fillMaxSize())
        if (ended && !hoverPreview && !showAudioControl) SecondaryButton(onClick={ ended=false;web?.evaluateJavascript("p.seekTo(0,true);p.playVideo();",null) },modifier=Modifier.align(Alignment.Center)) { Icon(Icons.Rounded.Replay,null);Text("Replay") }
        if (showAudioControl && shouldPlay && (if (failed) fallbackUrl != null else playing)) {
            val graphic = when {
                failed -> Icons.Rounded.PlayCircleOutline
                muted -> Icons.Rounded.VolumeOff
                else -> Icons.Rounded.VolumeUp
            }
            val label = when {
                failed -> "Watch the official trailer"
                muted -> "Unmute trailer"
                else -> "Mute trailer"
            }
            IconButton(onClick = hapticClick {
                if (failed && fallbackUrl != null) {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(fallbackUrl))) }
                } else {
                    muted = !muted
                    val operation = if (muted) "mute" else "unMute"
                    web?.evaluateJavascript("if (window.p) p.$operation();", null)
                }
            }, modifier = Modifier.align(Alignment.TopEnd).padding(10.dp).size(48.dp)) {
                Surface(shape = CircleShape, color = Color.Black.copy(alpha = .60f)) {
                    Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                        Icon(graphic, label, Modifier.size(20.dp), tint = Color.White)
                    }
                }
            }
        }
    }
}
