package com.streamify.app.player

import org.junit.Assert.*
import org.junit.Test

class SportsPopupProtectionTest {
    @Test fun observedAdvertisingHostsAreBlockedWithoutBlockingPlayersOrCDNs() {
        listOf(
            "https://pl29569919.profitableratecpmnetwork.com/ad.js",
            "https://reviled.thirstacock.com/ad", "https://laborer.cogwayskerb.com/ad",
            "https://acscdn.com/script/aclib.js", "https://al5sm.com/tag.min.js",
            "https://clearonclick.com/jump/next.php", "https://SUB.ACSCDN.COM/ad"
        ).forEach { assertTrue(it, SportsPopupProtection.blocksResource(it)) }
        listOf(
            "https://thedaddy.pk/stream/stream-30.php", "https://dembed.st/premiumtv/daddy.php?id=30",
            "https://matchora.to/embed/channel/836356", "https://cdn.jwplayer.com/libraries/player.js",
            "https://cdn.jsdelivr.net/npm/pako@2/dist/pako.min.js", "https://cdnjs.cloudflare.com/ajax/libs/hls.js/1.5.17/hls.min.js",
            "https://challenges.cloudflare.com/turnstile/v0/api.js", "https://www.gstatic.com/cv/js/sender/v1/cast_sender.js",
            "https://notacscdn.com/video.m3u8", "https://acscdn.com.player.example/video",
            "https://player.example/watch?host=clearonclick.com", "not a URL"
        ).forEach { assertFalse(it, SportsPopupProtection.blocksResource(it)) }
    }

    @Test fun navigationKeepsProviderAndNestedVideoFramesButRejectsForeignTopLevelAndKnownAds() {
        val source = "https://matchora.to/embed/channel/836356"
        listOf("about:blank", source, "https://www.matchora.to/embed/match/2601717", "https://video.matchora.to/player")
            .forEach { assertFalse(it, SportsPopupProtection.blocksNavigation(it, true, source)) }
        listOf("https://foreign.example/registration", "https://matchora.to.foreign.example/player", "https://notmatchora.to/player")
            .forEach { assertTrue(it, SportsPopupProtection.blocksNavigation(it, true, source)) }
        assertFalse(SportsPopupProtection.blocksNavigation("https://cdn.example/video", false, source))
        for (mainFrame in listOf(true, false)) {
            listOf("https://clearonclick.com/jump/next.php", "https://al5sm.com/tag.min.js", "http://matchora.to/player",
                "intent://player", "javascript:alert(1)", "https://user:password@matchora.to/player")
                .forEach { assertTrue(it, SportsPopupProtection.blocksNavigation(it, mainFrame, source)) }
        }
    }

    @Test fun publishedMatchoraEmbedHostsRemainPlayableUnderPopupProtection() {
        for (host in listOf("matchora.to", "matchora.pro", "es.matchora.pro")) {
            val source = "https://$host/embed/channel/836356"
            assertFalse(SportsPopupProtection.blocksResource(source))
            assertFalse(SportsPopupProtection.blocksNavigation(source, true, source))
            assertFalse(SportsPopupProtection.blocksNavigation("https://$host/embed/match/2601717", true, source))
            assertFalse(SportsPopupProtection.blocksNavigation("https://video.example/player", false, source))
            assertTrue(SportsPopupProtection.blocksNavigation("https://$host.foreign.example/player", true, source))
        }
    }
}
