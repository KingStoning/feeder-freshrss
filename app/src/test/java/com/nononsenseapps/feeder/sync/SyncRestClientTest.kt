package com.nononsenseapps.feeder.sync

import com.nononsenseapps.feeder.archmodel.Repository
import com.nononsenseapps.feeder.db.room.SyncRemote
import com.nononsenseapps.feeder.db.room.SyncRemoteBackend
import io.mockk.MockKAnnotations
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.impl.annotations.MockK
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Before
import org.junit.Test
import org.kodein.di.DI
import org.kodein.di.DIAware
import org.kodein.di.bind
import org.kodein.di.instance
import org.kodein.di.singleton

class SyncRestClientTest : DIAware {
    @MockK
    private lateinit var repository: Repository

    @MockK
    private lateinit var okHttpClient: OkHttpClient

    override val di by DI.lazy {
        bind<Repository>() with singleton { repository }
        bind<OkHttpClient>() with instance(okHttpClient)
    }

    @Before
    fun setup() {
        MockKAnnotations.init(this, relaxUnitFun = true, relaxed = true)
    }

    @Test
    fun leaveDoesNotResetSyncRemoteWhenFreshRssIsActiveBackend() =
        runBlocking {
            coEvery { repository.getSyncRemote() } returns
                SyncRemote(
                    backend = SyncRemoteBackend.FRESHRSS,
                    syncChainId = "a".repeat(64),
                )

            val client = SyncRestClient(di)

            client.leave()

            coVerify(exactly = 0) {
                repository.replaceWithDefaultSyncRemote()
            }
        }
}
