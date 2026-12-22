package com.streamify.app.data

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SportsRosterTest {
    @Test fun groupedAndFlatRostersPreservePhotosAndMissingFields() {
        val roster = parseTeamRoster(JSONObject("""{"athletes":[{"items":[
          {"id":"7","displayName":"Jordan Hayes","jersey":"22","position":{"abbreviation":"C"},"displayHeight":"6' 8\"","headshot":{"href":"https://example.com/player.png"}},
          {"id":"8","displayName":"Sam Rivera","headshot":{"href":"http://example.com/insecure.png"}}
        ]},{"id":"9","displayName":"Alex Woods"},{"displayName":""}]}"""))
        assertEquals(listOf("Jordan Hayes", "Sam Rivera", "Alex Woods"), roster.map { it.name })
        assertEquals("https://example.com/player.png", roster[0].photo)
        assertEquals("22", roster[0].number)
        assertEquals("C", roster[0].position)
        assertEquals("7", roster[0].id)
        assertEquals("", roster[1].photo)
        assertEquals("", roster[1].number)
        assertEquals("", roster[2].position)
        assertTrue(parseTeamRoster(null).isEmpty())
    }
}
