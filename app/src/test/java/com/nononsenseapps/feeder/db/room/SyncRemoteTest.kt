package com.nononsenseapps.feeder.db.room

import org.junit.Test
import java.net.URL
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SyncRemoteTest {
    @Test
    fun needsFreshRssStateResetIsFalseForUnchangedFreshRssConfig() {
        val apiUrl = URL("https://example.com/api/greader.php")
        val syncRemote =
            SyncRemote(
                id = 1L,
                url = apiUrl,
                backend = SyncRemoteBackend.FRESHRSS,
                deviceName = "device",
                secretKey = "secret",
                freshRssUsername = "alice",
                freshRssApiPassword = "token",
                freshRssLastItemTimestamp = Instant.ofEpochSecond(5),
            )

        assertFalse(
            syncRemote.needsFreshRssStateReset(
                apiUrl = apiUrl,
                username = "alice",
                apiPassword = "token",
            ),
        )
    }

    @Test
    fun needsFreshRssStateResetIsTrueWhenCredentialsChange() {
        val apiUrl = URL("https://example.com/api/greader.php")
        val syncRemote =
            SyncRemote(
                id = 1L,
                url = apiUrl,
                backend = SyncRemoteBackend.FRESHRSS,
                deviceName = "device",
                secretKey = "secret",
                freshRssUsername = "alice",
                freshRssApiPassword = "token",
            )

        assertTrue(
            syncRemote.needsFreshRssStateReset(
                apiUrl = apiUrl,
                username = "alice",
                apiPassword = "new-token",
            ),
        )
    }

    @Test
    fun feederBaseUrlFallsBackToDefaultServerForFreshRssEndpoint() {
        val syncRemote =
            SyncRemote(
                id = 1L,
                url = URL("https://example.com/api/greader.php"),
                backend = SyncRemoteBackend.FEEDER,
                deviceName = "device",
                secretKey = "secret",
            )

        assertEquals(URL(DEFAULT_SERVER_ADDRESS), syncRemote.feederBaseUrl())
    }

    @Test
    fun feederBaseUrlFallsBackToDefaultServerForDeprecatedHost() {
        val syncRemote =
            SyncRemote(
                id = 1L,
                url = URL("https://feederapp.nononsenseapps.com"),
                backend = SyncRemoteBackend.FEEDER,
                deviceName = "device",
                secretKey = "secret",
            )

        assertEquals(URL(DEFAULT_SERVER_ADDRESS), syncRemote.feederBaseUrl())
    }
}
