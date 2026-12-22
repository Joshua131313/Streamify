package com.streamify.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

class SportsHomeOrderTest {
    @Test fun gamesFirstWithoutChangingOrderInsideEitherGroup() {
        assertEquals(listOf(League.NBA, League.MLB, League.NHL, League.WNBA, League.NCAAM, League.NCAAW, League.NFL, League.CFL, League.NCAAF, League.TENNIS), sportsHomeLeagueOrder(setOf(League.NBA, League.MLB)))
    }
    @Test fun allEmptyOrAllPopulatedPreservesOriginalMembershipAndOrder() {
        assertEquals(sportsLeagueDisplayOrder, sportsHomeLeagueOrder(emptySet()))
        assertEquals(sportsLeagueDisplayOrder, sportsHomeLeagueOrder(League.entries.toSet()))
    }
}
