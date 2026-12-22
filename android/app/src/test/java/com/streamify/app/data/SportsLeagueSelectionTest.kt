package com.streamify.app.data

import org.junit.Assert.*
import org.junit.Test

class SportsLeagueSelectionTest {
    @Test fun emptyAndAllValuesRepresentTheUnfilteredScope() {
        val all = League.entries.toSet()
        assertTrue(leaguePickerDraft(all).isEmpty())
        assertEquals(all, effectiveLeagueSelection(emptySet()))
        assertEquals(all, effectiveLeagueSelection(all))
    }

    @Test fun legacyMultipleLeagueStateIsNormalizedToOneDeterministicScope() {
        val legacy = setOf(League.NBA, League.NCAAF)
        assertEquals(setOf(League.NBA), leaguePickerDraft(legacy))
        assertEquals(setOf(League.NBA), effectiveLeagueSelection(legacy))
        assertEquals(setOf(League.NCAAF), effectiveLeagueSelection(setOf(League.NCAAF)))
    }

    @Test fun calendarLegendReplacesSelectedLeagueAndTappingAgainRestoresAll() {
        val all = League.entries.toSet()
        val nfl = toggleLeagueSelection(all, League.NFL)
        assertEquals(setOf(League.NFL), nfl)
        val nba = toggleLeagueSelection(nfl, League.NBA)
        assertEquals(setOf(League.NBA), nba)
        assertEquals(all, toggleLeagueSelection(nba, League.NBA))
        assertEquals(setOf(League.NCAAF), toggleLeagueSelection(emptySet(), League.NCAAF))
    }
}
