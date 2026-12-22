package com.streamify.app.player

import com.streamify.app.data.httpsUrl
import java.net.URI
import java.util.Locale

/** Only advertising hosts observed in DaddyLive and Matchora's published player HTML.
 * Video frames, CDNs, fullscreen controls and provider compatibility gates stay intact. */
internal object SportsPopupProtection {
    private val advertisingHosts = setOf(
        "profitableratecpmnetwork.com", "thirstacock.com", "cogwayskerb.com",
        "acscdn.com", "al5sm.com", "clearonclick.com"
    )

    fun blocksResource(address: String): Boolean {
        val host = host(address) ?: return false
        return advertisingHosts.any { host == it || host.endsWith(".$it") }
    }

    fun blocksNavigation(address: String, mainFrame: Boolean, provider: String): Boolean {
        if (address == "about:blank") return false
        if (blocksResource(address) || !httpsUrl(address)) return true
        if (!mainFrame) return false
        val destination = host(address)?.removePrefix("www.") ?: return true
        val source = host(provider)?.removePrefix("www.") ?: return true
        return destination != source && !destination.endsWith(".$source")
    }

    private fun host(address: String): String? = runCatching {
        URI(address).host?.lowercase(Locale.ROOT)
    }.getOrNull()

    // Android still rejects new windows natively. Guarding window.open before
    // provider scripts run also keeps a popunder from consuming a play tap.
    // Same-context navigation is evaluated by the native navigation policy.
    const val script = """(() => {
      if (window.__streamifyPopupProtection) return;
      window.__streamifyPopupProtection = true;
      const open = window.open;
      const guardedOpen = function(url, target, features) {
        const name = typeof target === 'string' ? target.toLowerCase() : '';
        if (name === '_self' || name === '_parent' || name === '_top')
          return open.call(this, url, target, features);
        return null;
      };
      try { Object.defineProperty(window, 'open', {value: guardedOpen, writable: false, configurable: false}); }
      catch (_) { window.open = guardedOpen; }
      if (location.hostname === 'fxtrend.st') {
        const fitPublishedPlayer = () => {
          const frame = document.querySelector('iframe#streamIframe');
          if (!frame || document.getElementById('streamify-publisher-fit')) return;
          const style = document.createElement('style');
          style.id = 'streamify-publisher-fit';
          style.textContent = 'html,body{margin:0!important;width:100%!important;height:100%!important;overflow:hidden!important;background:#000!important}body *{visibility:hidden!important}#streamIframe{visibility:visible!important;position:fixed!important;inset:0!important;width:100vw!important;height:100vh!important;max-width:none!important;max-height:none!important;border:0!important;z-index:2147483000!important}';
          (document.head || document.documentElement).appendChild(style);
          for (let parent = frame.parentElement; parent && parent !== document.body; parent = parent.parentElement) {
            for (const [key, value] of Object.entries({position:'static',transform:'none',filter:'none',contain:'none',overflow:'visible'}))
              parent.style.setProperty(key, value, 'important');
          }
        };
        if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', fitPublishedPlayer, {once:true});
        else fitPublishedPlayer();
      }
    })();"""
}
