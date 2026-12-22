package com.streamify.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CatalogCredentialTest {
    @Test fun explicitClearDiffersFromMissingOrMalformedDocument() {
        assertEquals("", decodeCatalogCredential(mapOf("schemaVersion" to 1L, "tmdbKey" to "")))
        assertNull(decodeCatalogCredential(null))
        assertNull(decodeCatalogCredential(mapOf("schemaVersion" to 1L)))
        assertNull(decodeCatalogCredential(mapOf("schemaVersion" to 2L, "tmdbKey" to "fixture")))
        assertNull(decodeCatalogCredential(mapOf("schemaVersion" to 1L, "tmdbKey" to 42)))
        assertNull(decodeCatalogCredential(mapOf("schemaVersion" to 1L, "tmdbKey" to " fixture ")))
    }

    @Test fun inputIsTrimmedAndBoundedBeforeSync() {
        assertEquals("fixture", catalogCredentialValue(" fixture "))
        assertEquals("", catalogCredentialValue(" "))
        assertEquals(512, catalogCredentialValue("a".repeat(512))?.length)
        assertNull(catalogCredentialValue("a".repeat(513)))
    }

    @Test fun tmdbUsesBearerForBothNativeAndExplicitlyPrefixedAccessTokens() {
        assertEquals("test-v3-key" to false, tmdbRequestCredential(" test-v3-key "))
        assertEquals("eyJ.test.token" to true, tmdbRequestCredential("eyJ.test.token"))
        assertEquals("eyJ.test.token" to true, tmdbRequestCredential(" bEaReR  eyJ.test.token "))
    }
}
