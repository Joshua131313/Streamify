package com.streamify.app.data

import org.junit.Assert.*
import org.junit.Test

class ProfileContractsTest {
    private val id = "960C0578-459A-42BB-9A67-9E59BBC706D1"
    @Test fun readsExistingIosNativeV1PayloadWithoutChangingIdentifiersOrPreferences() {
        val raw = """{"profiles":[{"profile":{"id":"$id","name":"Joshua","avatar":"ocean"},"appearance":"Light","serverID":"vidy","favoriteGenres":[18,878],"followedTeams":["nba:13","wnba:3"]}]}"""
        val document = ProfileCloudDocument.decode(mapOf("schemaVersion" to 1L, "revision" to 4L, "payload" to raw))
        val entry = document.payload.profiles.single()
        assertEquals(id.lowercase(), entry.profile.id)
        assertEquals(ProfileAvatar.OCEAN, entry.profile.avatar)
        assertEquals(listOf("nba:13", "wnba:3"), entry.followedTeams)
        assertEquals(listOf(18, 878), entry.favoriteGenres)
        assertEquals("Light", entry.appearance)
        assertEquals(document.payload, ProfileCloudPayload.decode(document.payload.encode()))
        assertEquals(4L, document.revision)
    }
    @Test fun refusesInvalidOrDuplicateProfilesRatherThanSilentlyReplacingAccountData() {
        val first = ProfileCloudEntry(AppProfile(id, "Me").validated())
        assertTrue(runCatching { ProfileCloudPayload(emptyList()).validated() }.isFailure)
        assertTrue(runCatching { ProfileCloudPayload(listOf(first, first)).validated() }.isFailure)
        assertTrue(runCatching { ProfileCloudPayload(List(6) { ProfileCloudEntry(AppProfile(name = "Profile $it")) }).validated() }.isFailure)
        assertTrue(runCatching { first.copy(appearance = "Auto").validated() }.isFailure)
        assertTrue(runCatching { first.copy(favoriteGenres = listOf(-1)).validated() }.isFailure)
        assertTrue(runCatching { AppProfile(id, "\n ").validated() }.isFailure)
        assertTrue(runCatching { AppProfile(id, "Name\u0000").validated() }.isFailure)
        assertTrue(runCatching { AppProfile("not-a-uuid", "Me").validated() }.isFailure)
        assertTrue(runCatching { AppProfile("1-1-1-1-1", "Me").validated() }.isFailure)
    }
    @Test fun refusesUnknownSchemaOrUnversionedDocuments() {
        val payload = ProfileCloudPayload(listOf(ProfileCloudEntry(AppProfile(id, "Me")))).encode()
        assertTrue(runCatching { ProfileCloudDocument.decode(mapOf("schemaVersion" to 2L, "revision" to 1L, "payload" to payload)) }.isFailure)
        assertTrue(runCatching { ProfileCloudDocument.decode(mapOf("schemaVersion" to 1L, "revision" to 0L, "payload" to payload)) }.isFailure)
        assertTrue(runCatching { ProfileCloudDocument.decode(mapOf("schemaVersion" to 1L, "revision" to 1.5, "payload" to payload)) }.isFailure)
    }
}
