package com.nononsenseapps.feeder.sync.freshrss

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FreshRssUrlTest {
    @Test
    fun rootAddressGetsNormalizedToGreaderEndpoint() {
        val result = normalizeFreshRssApiUrl("https://example.com")

        assertEquals(
            "https://example.com/api/greader.php",
            result.getOrNull().toString(),
        )
    }

    @Test
    fun subdirectoryInstallKeepsBasePath() {
        val result = normalizeFreshRssApiUrl("example.com/freshrss/")

        assertEquals(
            "http://example.com/freshrss/api/greader.php",
            result.getOrNull().toString(),
        )
    }

    @Test
    fun existingGreaderPathGetsTrimmedToEndpoint() {
        val result =
            normalizeFreshRssApiUrl(
                "https://example.com/freshrss/api/greader.php/reader/api/0/token",
            )

        assertEquals(
            "https://example.com/freshrss/api/greader.php",
            result.getOrNull().toString(),
        )
    }

    @Test
    fun blankAddressReturnsValidationError() {
        val result = normalizeFreshRssApiUrl("   ")

        assertTrue(result.leftOrNull() is FreshRssFailure.InvalidServerAddress)
    }
}
