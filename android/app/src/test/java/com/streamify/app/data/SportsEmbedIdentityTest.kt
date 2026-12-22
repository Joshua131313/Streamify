package com.streamify.app.data

import org.junit.Assert.*
import org.junit.Test

class SportsEmbedIdentityTest {
    @Test fun exactYoutubeEmbedsUseInstalledAppIdentityAsWrapperOriginWithoutChangingSource() {
        val source = "https://www.youtube.com/embed/zVVdBffub48"
        assertEquals("https://com.streamify.app", sportsEmbedBaseURL(source, "com.Streamify.App"))
        assertTrue(playerDocument(source).contains("src=\"$source\""))
        assertEquals("https://com.streamify.app.debug", sportsEmbedBaseURL(source, "com.streamify.app.debug"))
    }

    @Test fun otherProvidersAndNoncanonicalYoutubePagesKeepTheirExistingWrapperOrigin() {
        for (source in listOf("https://matchora.pro/embed/channel/836356", "https://thedaddy.pk/stream/stream-44.php",
            "https://www.youtube.com/watch?v=zVVdBffub48", "https://www.youtube.com/embed/zVVdBffub48?autoplay=1",
            "https://www.youtube.com.evil.example/embed/zVVdBffub48")) {
            assertEquals(source, sportsEmbedBaseURL(source, "com.streamify.app"))
        }
    }
}
