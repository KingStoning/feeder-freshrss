package com.nononsenseapps.feeder.ui.compose.sync

import com.nononsenseapps.feeder.db.room.SyncRemote
import com.nononsenseapps.feeder.db.room.SyncRemoteBackend
import org.junit.Test
import kotlin.test.assertEquals

class SyncScreenViewModelTest {
    @Test
    fun resolveFeederSyncScreenKeepsSetupWhenActiveBackendIsFreshRss() {
        val syncRemote =
            SyncRemote(
                backend = SyncRemoteBackend.FRESHRSS,
                syncChainId = "a".repeat(64),
            )

        assertEquals(
            SyncScreenToShow.SETUP,
            resolveFeederSyncScreen(
                syncRemote = syncRemote,
                requestedScreen = SyncScreenToShow.SETUP,
            ),
        )
        assertEquals(
            SyncScreenToShow.SETUP,
            resolveFeederSyncScreen(
                syncRemote = syncRemote,
                requestedScreen = SyncScreenToShow.DEVICELIST,
            ),
        )
    }

    @Test
    fun resolveFeederSyncScreenPromotesConfiguredFeederToDeviceList() {
        val syncRemote =
            SyncRemote(
                backend = SyncRemoteBackend.FEEDER,
                syncChainId = "a".repeat(64),
            )

        assertEquals(
            SyncScreenToShow.DEVICELIST,
            resolveFeederSyncScreen(
                syncRemote = syncRemote,
                requestedScreen = SyncScreenToShow.SETUP,
            ),
        )
        assertEquals(
            SyncScreenToShow.ADD_DEVICE,
            resolveFeederSyncScreen(
                syncRemote = syncRemote,
                requestedScreen = SyncScreenToShow.ADD_DEVICE,
            ),
        )
    }
}
