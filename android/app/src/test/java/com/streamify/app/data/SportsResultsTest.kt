package com.streamify.app.data

import org.junit.Assert.*
import org.junit.Test

class SportsResultsTest {
    private val home = Team("home", "Home team", "H", "", "105", "")
    private val away = Team("away", "Away team", "A", "", "100", "")
    private val game = Game("final", League.NBA, "", "post", "Final", home, away, "", "", "")

    @Test fun onlyTheHigherFinalScoreGetsAWinner() {
        assertEquals(home, game.finalWinner())
        assertEquals(away, game.copy(home = home.copy(score = "99")).finalWinner())
    }

    @Test fun tiesLiveUpcomingAndMissingScoresNeverDeclareAWinner() {
        assertNull(game.copy(home = home.copy(score = "100")).finalWinner())
        assertNull(game.copy(state = "in").finalWinner())
        assertNull(game.copy(state = "pre").finalWinner())
        assertNull(game.copy(home = home.copy(score = "")).finalWinner())
        assertNull(game.copy(away = away.copy(score = "—")).finalWinner())
        assertNull(game.copy(home = home.copy(score = "-1")).finalWinner())
    }
}
