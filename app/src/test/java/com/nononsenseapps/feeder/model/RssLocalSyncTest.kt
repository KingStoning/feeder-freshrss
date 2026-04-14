package com.nononsenseapps.feeder.model

import android.app.Application
import com.nononsenseapps.feeder.archmodel.Repository
import com.nononsenseapps.feeder.background.runOnceFullTextSync
import com.nononsenseapps.feeder.db.room.Feed
import com.nononsenseapps.feeder.db.room.SyncRemote
import com.nononsenseapps.feeder.db.room.SyncRemoteBackend
import com.nononsenseapps.feeder.sync.SyncRestClient
import com.nononsenseapps.feeder.sync.freshrss.FreshRssSync
import com.nononsenseapps.feeder.util.FilePathProvider
import io.mockk.MockKAnnotations
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.impl.annotations.MockK
import io.mockk.just
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.kodein.di.DI
import org.kodein.di.DIAware
import org.kodein.di.bind
import org.kodein.di.instance
import org.kodein.di.singleton
import java.net.URL
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RssLocalSyncTest : DIAware {
    @MockK
    private lateinit var repository: Repository

    @MockK
    private lateinit var syncClient: SyncRestClient

    @MockK
    private lateinit var freshRssSync: FreshRssSync

    @MockK
    private lateinit var feedParser: FeedParser

    @MockK
    private lateinit var filePathProvider: FilePathProvider

    @MockK
    private lateinit var application: Application

    override val di by DI.lazy {
        bind<Repository>() with instance(repository)
        bind<SyncRestClient>() with instance(syncClient)
        bind<FreshRssSync>() with instance(freshRssSync)
        bind<FeedParser>() with instance(feedParser)
        bind<FilePathProvider>() with instance(filePathProvider)
        bind<Application>() with instance(application)
        bind<OkHttpClient>() with singleton { OkHttpClient() }
    }

    private val rssLocalSync: RssLocalSync by instance()

    @Before
    fun setup() {
        MockKAnnotations.init(this, relaxUnitFun = true, relaxed = true)
        mockkStatic("com.nononsenseapps.feeder.background.FullTextSyncJobKt")
        every { runOnceFullTextSync(any<DI>(), any()) } just Runs
    }

    @After
    fun tearDown() {
        unmockkStatic("com.nononsenseapps.feeder.background.FullTextSyncJobKt")
    }

    @Test
    fun freshRssSyncSchedulesFullTextFollowUpWhenNeeded() =
        runBlocking {
            coEvery { repository.getSyncRemote() } returns SyncRemote(backend = SyncRemoteBackend.FRESHRSS)
            coEvery { freshRssSync.sync() } returns true
            coEvery { repository.getFeedsOrderedByUrl() } returns
                listOf(
                    Feed(
                        url = URL("https://example.com/feed.xml"),
                        fullTextByDefault = true,
                    ),
                )

            assertTrue(
                rssLocalSync.syncFeeds(
                    feedId = 1L,
                    maxFeedItemCount = 100,
                ),
            )

            coVerify {
                freshRssSync.sync()
                repository.getFeedsOrderedByUrl()
            }
            verify {
                runOnceFullTextSync(any<DI>(), false)
            }
        }

    @Test
    fun freshRssSyncSkipsFullTextFollowUpWhenSyncFails() =
        runBlocking {
            coEvery { repository.getSyncRemote() } returns SyncRemote(backend = SyncRemoteBackend.FRESHRSS)
            coEvery { freshRssSync.sync() } returns false

            assertFalse(
                rssLocalSync.syncFeeds(
                    feedId = 1L,
                    maxFeedItemCount = 100,
                ),
            )

            coVerify(exactly = 0) {
                repository.getFeedsOrderedByUrl()
            }
            verify(exactly = 0) {
                runOnceFullTextSync(any<DI>(), any())
            }
        }
}
