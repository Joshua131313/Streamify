package com.streamify.app.data

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONArray
import org.json.JSONObject

class TennisLiveFeedTest {
    private fun fixture(name: String) = javaClass.classLoader!!.getResource("tennis/$name")!!.readText()
    private fun games() = TennisLiveFeed.parse(fixture("tennislive-schedule.html"))
    private fun live() = games().single { it.away.name == "Mees Rottgering" && it.tennis?.isDoubles == false }

    @Test fun capturedSiouxFallsIsLiveWithConfirmedServerAndScore() {
        val game = live()
        assertEquals("in", game.state)
        assertEquals(TennisTour.CHALLENGER, game.tennis!!.tour)
        assertEquals(game.away.id, game.tennis!!.serverId)
        assertEquals(listOf("4"), game.tennis!!.awaySets)
        assertEquals("40", game.tennis!!.awayPoints)
        assertEquals("40", game.tennis!!.homePoints)
        assertTrue(game.tennis!!.historyURL!!.contains("sioux-falls"))
    }
    @Test fun challenger125AndWta125AreIncludedWithoutDoublesLeakingIntoSingles() {
        assertTrue(games().any { it.tennis!!.tournamentName.contains("Brest") && it.tennis!!.tour == TennisTour.CHALLENGER })
        assertTrue(games().any { it.tennis!!.tournamentName.contains("Queretaro") && it.tennis!!.tour == TennisTour.WTA })
        assertTrue(games().any { it.tennis!!.isDoubles })
    }
    @Test fun scheduledChallengerIdentityBecomesLiveWithoutDuplicateOrLostSourceIdentity() {
        val old = parseChallengerSchedule(fixture("tennislive-challenger-scheduled.html")).single()
        assertEquals("pre", old.state)
        val result = TennisLiveFeed.merge(listOf(old), listOf(live())).single()
        assertEquals(old.id, result.id)
        assertTrue(result.live)
        assertEquals(old.away.id, result.tennis!!.serverId)
    }
    @Test fun reversedPlayerOrderKeepsPointsAndServingOnTheRightPlayer() {
        val old = live().let { it.copy(home = it.away.copy(id = "original-b"), away = it.home.copy(id = "original-a")) }
        val result = TennisLiveFeed.merge(listOf(old), listOf(live())).single()
        assertEquals("original-b", result.tennis!!.serverId)
        assertEquals(live().tennis!!.awaySets, result.tennis!!.homeSets)
    }
    @Test fun sameSurnameAloneNeverMatchesAndWrongTournamentNeverMerges() {
        assertFalse(TennisLiveFeed.samePlayer("Rottgering M.", "Mark Bigun"))
        assertFalse(TennisLiveFeed.sameMatch(live(), live().copy(tennis = live().tennis!!.copy(tournamentName = "Other event", historyURL = null))))
    }
    @Test fun capturedPointHistoryHasEightGamesAndOnlyTheActualBreak() {
        val history = TennisLiveFeed.history(fixture("tennislive-points.html"), live())
        assertEquals(1, history.size)
        assertEquals(8, history.single().games.size)
        assertEquals(listOf(5), history.single().games.filter { it.isBreak }.map { it.number })
        assertEquals("0–15", history.single().games.first().points.first())
        assertEquals("Kaylan Bigun", history.single().games.first().winner)
    }
    @Test fun historyCannotBeShownForAnotherPlayerOrMatchDate() {
        assertThrows(Exception::class.java) { TennisLiveFeed.history(fixture("tennislive-points.html"), live().copy(away = live().away.copy(name = "Other Player"))) }
        assertThrows(Exception::class.java) { TennisLiveFeed.history(fixture("tennislive-points.html"), live().copy(date = "2026-10-20T00:00:00Z")) }
    }
    @Test fun officialNameAndCityHeaderMergeThroughPublishedTournamentRoute() {
        val source = live().copy(tennis = live().tennis!!.copy(tournamentName = "Vienna", tour = TennisTour.ATP,
            historyURL = "https://www.tennislive.net/atp/match/mees-rottgering-VS-kaylan-bigun/erste-bank-open-vienna-2026/"))
        val original = source.copy(id = "espn-atp-1", tennis = source.tennis!!.copy(tournamentName = "Erste Bank Open", historyURL = null))
        assertEquals(listOf(original.id), TennisLiveFeed.merge(listOf(original), listOf(source)).map { it.id })
    }
    @Test fun pointWinnerHandlesDeuceAndDoesNotInventSkippedPoints() {
        assertEquals(0, TennisLiveFeed.pointWinner("0–0", "15–0"))
        assertEquals(1, TennisLiveFeed.pointWinner("A–40", "40–40"))
        assertNull(TennisLiveFeed.pointWinner("0–0", "30–0"))
    }
    @Test fun optionalMiddleNameMergesReversedTokyoFeedsAndRetainsSourceIdentity() {
        val leylah = Team("wta-3641", "Leylah Fernandez", "L. Fernandez", "https://example.com/ca.png", "", "", portrait = "https://example.com/leylah.jpg")
        val elise = Team("wta-2221", "Elise Mertens", "E. Mertens", "https://example.com/be.png", "", "Seed 5")
        val original = Game("espn-wta-185678", League.TENNIS, "2026-10-29T03:05:00Z", "in", "1st Set", leylah, elise, "", "", "",
            tennis = TennisMatchInfo(TennisTour.WTA, "1056-2026", "Toray Pan Pacific Open Tennis", espnTour = "wta", competitionId = "185678"))
        val freshLeylah = leylah.copy(id = "tl-wta-1", name = "Leylah Annie Fernandez", logo = "", score = "0")
        val freshElise = elise.copy(id = "tl-wta-2", logo = "", score = "0")
        val snapshot = original.copy(id = "tennislive-wta-1-1-2", date = "2026-10-29T03:10:00Z", away = freshLeylah, home = freshElise,
            tennis = TennisMatchInfo(TennisTour.WTA, "tl-wta-1", "Toray Pan Pacific Open - Tokyo", awaySets = listOf("3"), homeSets = listOf("2"),
                awayPoints = "30", homePoints = "40", serverId = freshElise.id,
                historyURL = "https://www.tennislive.net/wta/match/leylah-annie-fernandez-VS-elise-mertens/toray-pan-pacific-open-tokyo-2026/"))
        val result = TennisLiveFeed.merge(listOf(original), listOf(snapshot)).single()
        assertEquals(original.id, result.id)
        assertEquals("185678", result.tennis!!.competitionId)
        assertEquals("wta", result.tennis!!.espnTour)
        assertEquals(listOf("2"), result.tennis!!.awaySets)
        assertEquals(listOf("3"), result.tennis!!.homeSets)
        assertEquals("40", result.tennis!!.awayPoints)
        assertEquals("30", result.tennis!!.homePoints)
        assertEquals(elise.id, result.tennis!!.serverId)
        assertEquals(leylah.portrait, result.home.portrait)
        assertEquals(elise.logo, result.away.logo)
    }
    @Test fun middleNamesDoNotCombineDifferentPeopleOrDoublesPartners() {
        assertTrue(TennisLiveFeed.samePlayer("Leylah Annie Fernandez", "Leylah Fernandez"))
        assertTrue(TennisLiveFeed.samePlayer("Leylah Fernandez", "Leylah Annie Fernandez"))
        assertFalse(TennisLiveFeed.samePlayer("Leylah Annie Fernandez", "Leanne Fernandez"))
        assertFalse(TennisLiveFeed.samePlayer("Leylah Annie Fernandez", "Leylah Marie Fernandez"))
        assertFalse(TennisLiveFeed.samePlayer("L. Fernandez", "Leylah Annie Fernandez"))
        assertFalse(TennisLiveFeed.samePlayer("Joe Salisbury / Neal Skupski", "Joe / Skupski"))
    }
    @Test fun rejectsUnpublishedOrExternalHistoryAddressesAndInvalidRuntime() {
        assertNull(TennisLiveFeed.historyURL("https://evil.example/atp/match/a-VS-b/test-2026/"))
        assertThrows(Exception::class.java) { TennisLiveFeed.parse("<html>Unavailable</html>") }
    }

    @Test fun wtaFinalsDifferentHostCitiesMergeBothFeedsAndKeepPublishedZeroPoints() {
        val away = Team("wta-8017", "Diana Shnaider", "D. Shnaider", "", "", "")
        val home = Team("wta-9820", "Mirra Andreeva", "M. Andreeva", "", "", "")
        val espn = Game("espn-wta-187384", League.TENNIS, "2026-11-13T20:10:00Z", "in", "1st", home, away, "Indian Wells, USA", "", "",
            tennis = TennisMatchInfo(TennisTour.WTA, "wta-382-2026", "FAGE WTA Finals Indian Wells", "Group Stage",
                homeSets = listOf("5"), awaySets = listOf("2"), espnTour = "wta", competitionId = "187384", matchoraEventId = "es187384"))
        val live = TennisLiveFeed.parse(wtaFinalsRuntime(match("live", 11, 1794600900, JSONArray(listOf("0", 0))))).single()
        val merged = TennisLiveFeed.merge(listOf(espn), listOf(live)).single()
        assertEquals(espn.id, merged.id)
        assertEquals(espn.tennis!!.matchoraEventId, merged.tennis!!.matchoraEventId)
        assertEquals("0", merged.tennis!!.awayPoints)
        assertEquals("0", merged.tennis!!.homePoints)
        assertEquals(home.id, merged.tennis!!.serverId)
        assertFalse(TennisLiveFeed.sameMatch(espn, live.copy(date = "2026-11-13T20:45:00Z")))
        assertFalse(TennisLiveFeed.sameMatch(espn, live.copy(tennis = live.tennis!!.copy(round = "Final"))))
        assertFalse(TennisLiveFeed.sameMatch(espn.copy(tennis = espn.tennis!!.copy(tournamentId = "wta-382-2025")), live))
    }

    @Test fun sponsorNameCanDifferWhenPublishedVenueRoundAndTimeAgree() {
        val snapshot = live().let { current ->
            current.copy(id = "tennislive-atp-21363-1-2", tennis = current.tennis!!.copy(
                tour = TennisTour.ATP, round = "Semifinal", tournamentName = "BNP Paribas Nordic Open - Stockholm",
                historyURL = "https://www.tennislive.net/atp/match/mees-rottgering-VS-kaylan-bigun/bnp-paribas-nordic-open-stockholm-2026/"))
        }
        val espn = snapshot.copy(id = "espn-atp-12", venue = "Stockholm, Sweden", tennis = snapshot.tennis!!.copy(
            tournamentId = "atp-148-2026", tournamentName = "Bybit Stockholm Open", historyURL = null))
        assertEquals(espn.id, TennisLiveFeed.merge(listOf(espn), listOf(snapshot)).single().id)
        assertFalse(TennisLiveFeed.sameMatch(espn.copy(venue = "Oslo, Norway"), snapshot))
        assertFalse(TennisLiveFeed.sameMatch(espn.copy(tennis = espn.tennis!!.copy(round = "")), snapshot))
    }

    @Test fun repeatedDrawRowsDeduplicateButSamePlayerRematchKeepsSeparateIdentity() {
        val start = 1794600900L
        val pre = TennisLiveFeed.parse(wtaFinalsRuntime(match("scheduled", 11, start, JSONArray(listOf("0", "0"))))).single()
        val live = TennisLiveFeed.parse(wtaFinalsRuntime(match("live", 11, start + 300, JSONArray(listOf("40", "Ad"))))).single()
        val rematch = TennisLiveFeed.parse(wtaFinalsRuntime(match("scheduled", 12, start + 7200, JSONArray()))).single()
        val games = TennisLiveFeed.merge(emptyList(), listOf(pre, live, rematch))
        assertEquals(listOf(pre.id, "${pre.id}-8-12"), games.map { it.id })
        assertTrue(games[0].live)
        assertEquals("40", games[0].tennis!!.awayPoints)
        assertEquals("A", games[0].tennis!!.homePoints)
        assertEquals("", games[1].tennis!!.awayPoints)
    }

    @Test fun noStalePointOrStateOverwritesAndAmbiguousMatchesRemainSeparate() {
        val feed = live()
        val espn = feed.copy(id = "espn-atp-1", state = "post", status = "Final")
        assertEquals("post", TennisLiveFeed.merge(listOf(espn), listOf(feed)).single().state)
        val pre = feed.copy(state = "pre")
        assertTrue(TennisLiveFeed.merge(listOf(espn.copy(state = "in")), listOf(pre)).single().live)
        assertEquals(3, TennisLiveFeed.merge(listOf(espn, espn.copy(id = "espn-atp-2")), listOf(feed)).size)
        assertFalse(TennisLiveFeed.sameMatch(espn, feed.copy(tennis = feed.tennis!!.copy(discipline = "Doubles"))))
        assertTrue(TennisLiveFeed.samePlayer("Taylor Townsend / Katerina Siniakova", "Katerina Siniakova/Taylor Townsend"))
    }

    @Test fun pointValuesRequireAnExplicitValidProviderValue() {
        assertEquals("0", tennisPoint(0))
        assertEquals("7", tennisPoint(7))
        assertEquals("A", tennisPoint("ADV"))
        listOf(null, JSONObject.NULL, "", "—", "NaN", -1, 1.5, true).forEach { assertEquals("", tennisPoint(it)) }
    }

    private fun wtaFinalsRuntime(match: JSONObject): String {
        val group = JSONObject().put("tour", "wta").put("tournamentId", "16758").put("name", "WTA Finals - Riyadh")
            .put("url", "/wta-women/wta-finals-riyadh-2026/").put("stageCode", "round_robin").put("matches", JSONArray().put(match))
        return "<script>window.TENNISLIVE_RUNTIME = ${JSONObject().put("homepageTournaments", JSONArray().put(group))};</script>"
    }

    private fun match(state: String, draw: Int, start: Long, points: JSONArray) = JSONObject()
        .put("state", state).put("favoriteKey", "m1:wta:16758:8:$draw:65911:77934")
        .put("url", "/wta/match/mirra-andreeva-VS-diana-shnaider/wta-finals-riyadh-2026/")
        .put("startTimestamp", start).put("server", 0).put("points", points).put("setLabel", "1. set")
        .put("players", JSONArray()
            .put(JSONObject().put("id", 77934).put("name", "Mirra Andreeva").put("sets", JSONArray(listOf(5))))
            .put(JSONObject().put("id", 65911).put("name", "Diana Shnaider").put("sets", JSONArray(listOf(2)))))
}
