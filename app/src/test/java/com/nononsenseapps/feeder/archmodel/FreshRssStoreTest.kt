package com.nononsenseapps.feeder.archmodel

import com.nononsenseapps.feeder.db.room.Feed
import com.nononsenseapps.feeder.db.room.FreshRssItemState
import com.nononsenseapps.feeder.db.room.FreshRssItemStateDao
import com.nononsenseapps.feeder.db.room.FreshRssItemStateDelta
import com.nononsenseapps.feeder.db.room.FreshRssPendingAction
import com.nononsenseapps.feeder.db.room.FreshRssPendingActionDao
import com.nononsenseapps.feeder.db.room.FreshRssPendingActionType
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.kodein.di.DI
import org.kodein.di.DIAware
import org.kodein.di.bind
import org.kodein.di.instance
import org.kodein.di.singleton
import java.net.URL
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class FreshRssStoreTest : DIAware {
    private val pendingActionDao = FakeFreshRssPendingActionDao()
    private val itemStateDao = FakeFreshRssItemStateDao()

    override val di by DI.lazy {
        bind<FreshRssPendingActionDao>() with singleton { pendingActionDao }
        bind<FreshRssItemStateDao>() with singleton { itemStateDao }
    }

    private val store: FreshRssStore by instance()

    @Test
    fun queueSubscribeReplacesPendingUnsubscribeAndDedupesLatestPayload() =
        runBlocking {
            val feed = Feed(title = "Original", url = URL("https://example.com/feed.xml"), tag = "Tech")

            store.queueUnsubscribe(syncRemote = 7L, feed = feed)
            store.queueSubscribe(syncRemote = 7L, feed = feed.copy(title = "Updated"))
            store.queueSubscribe(syncRemote = 7L, feed = feed.copy(title = "Latest", tag = "News"))

            val actions = store.getPendingActions(7L)
            assertEquals(1, actions.size)
            assertEquals(FreshRssPendingActionType.SUBSCRIBE, actions.single().actionType)
            assertEquals("Latest", actions.single().feedTitle)
            assertEquals("News", actions.single().feedTag)
        }

    @Test
    fun queueUnsubscribeClearsPendingSubscribeForSameFeed() =
        runBlocking {
            val feed = Feed(title = "Feed", url = URL("https://example.com/feed.xml"), tag = "Tech")

            store.queueSubscribe(syncRemote = 9L, feed = feed)
            store.queueUnsubscribe(syncRemote = 9L, feed = feed)

            val actions = store.getPendingActions(9L)
            assertEquals(1, actions.size)
            assertEquals(FreshRssPendingActionType.UNSUBSCRIBE, actions.single().actionType)
            assertNull(
                pendingActionDao.actions
                    .singleOrNull { it.syncRemote == 9L && it.actionType == FreshRssPendingActionType.SUBSCRIBE },
            )
        }

    @Test
    fun queueEditCoalescesIntoPendingSubscribePayload() =
        runBlocking {
            val original = Feed(title = "Original", customTitle = "Original", url = URL("https://example.com/feed.xml"), tag = "Tech")
            val edited = original.copy(title = "Renamed", customTitle = "Renamed", tag = "News")

            store.queueSubscribe(syncRemote = 4L, feed = original)
            store.queueEdit(syncRemote = 4L, feed = edited)

            val actions = store.getPendingActions(4L)
            assertEquals(1, actions.size)
            assertEquals(FreshRssPendingActionType.SUBSCRIBE, actions.single().actionType)
            assertEquals("Renamed", actions.single().feedTitle)
            assertEquals("News", actions.single().feedTag)
        }

    @Test
    fun queueUnsubscribeClearsPendingEditForSameFeed() =
        runBlocking {
            val feed = Feed(title = "Feed", customTitle = "Feed", url = URL("https://example.com/feed.xml"), tag = "Tech")

            store.queueEdit(syncRemote = 8L, feed = feed.copy(tag = "News"))
            store.queueUnsubscribe(syncRemote = 8L, feed = feed)

            val actions = store.getPendingActions(8L)
            assertEquals(1, actions.size)
            assertEquals(FreshRssPendingActionType.UNSUBSCRIBE, actions.single().actionType)
            assertNull(
                pendingActionDao.actions
                    .singleOrNull { it.syncRemote == 8L && it.actionType == FreshRssPendingActionType.EDIT },
            )
        }

    @Test
    fun recordPendingActionFailureTracksAttemptsAndError() =
        runBlocking {
            val feed = Feed(title = "Feed", url = URL("https://example.com/feed.xml"), tag = "Tech")

            store.queueSubscribe(syncRemote = 3L, feed = feed)
            val queuedAction = store.getPendingActions(3L).single()

            store.recordPendingActionFailure(queuedAction, "network down")

            val recorded = store.getPendingActions(3L).single()
            assertEquals(1, recorded.attemptCount)
            assertEquals("network down", recorded.lastError)
            assertNotNull(recorded.lastAttemptAt)
        }

    @Test
    fun upsertItemStatesSkipsEmptyBatchAndUpsertsByFeedItem() =
        runBlocking {
            store.upsertItemStates(emptyList())
            assertEquals(0, itemStateDao.insertCalls)

            store.upsertItemStates(
                listOf(
                    FreshRssItemState(syncRemote = 1L, feedItem = 11L, readSynced = false, bookmarkedSynced = false),
                    FreshRssItemState(syncRemote = 1L, feedItem = 11L, readSynced = true, bookmarkedSynced = true),
                ),
            )

            assertEquals(1, itemStateDao.insertCalls)
            assertEquals(1, itemStateDao.states.size)
            assertEquals(true, itemStateDao.states.single().readSynced)
            assertEquals(true, itemStateDao.states.single().bookmarkedSynced)
        }

    @Test
    fun clearRemovesPendingActionsAndItemStatesForSyncRemote() =
        runBlocking {
            val feed = Feed(title = "Feed", url = URL("https://example.com/feed.xml"), tag = "Tech")

            store.queueSubscribe(syncRemote = 5L, feed = feed)
            store.upsertItemStates(
                listOf(
                    FreshRssItemState(syncRemote = 5L, feedItem = 11L, readSynced = true, bookmarkedSynced = false),
                    FreshRssItemState(syncRemote = 7L, feedItem = 21L, readSynced = false, bookmarkedSynced = true),
                ),
            )

            store.clear(syncRemote = 5L)

            assertEquals(emptyList(), store.getPendingActions(5L))
            assertEquals(0, itemStateDao.states.count { it.syncRemote == 5L })
            assertEquals(1, itemStateDao.states.count { it.syncRemote == 7L })
        }
}

private class FakeFreshRssPendingActionDao : FreshRssPendingActionDao {
    val actions = mutableListOf<FreshRssPendingAction>()
    private var nextId = 1L

    override suspend fun insert(action: FreshRssPendingAction): Long {
        deleteAction(
            syncRemote = action.syncRemote,
            feedUrl = action.feedUrl,
            actionType = action.actionType,
        )

        val stored = action.copy(id = nextId++)
        actions += stored
        return stored.id
    }

    override suspend fun getPendingActions(syncRemote: Long): List<FreshRssPendingAction> =
        actions
            .filter { it.syncRemote == syncRemote }
            .sortedWith(compareBy<FreshRssPendingAction> { it.createdAt }.thenBy { it.id })

    override suspend fun getPendingFeedUrls(
        syncRemote: Long,
        actionType: FreshRssPendingActionType,
    ): List<URL> =
        actions
            .filter { it.syncRemote == syncRemote && it.actionType == actionType }
            .map { it.feedUrl }

    override suspend fun getAction(
        syncRemote: Long,
        feedUrl: URL,
        actionType: FreshRssPendingActionType,
    ): FreshRssPendingAction? =
        actions.firstOrNull {
            it.syncRemote == syncRemote &&
                it.feedUrl == feedUrl &&
                it.actionType == actionType
        }

    override suspend fun deleteAction(
        syncRemote: Long,
        feedUrl: URL,
        actionType: FreshRssPendingActionType,
    ): Int {
        val removed =
            actions.removeAll {
                it.syncRemote == syncRemote &&
                    it.feedUrl == feedUrl &&
                    it.actionType == actionType
            }
        return if (removed) 1 else 0
    }

    override suspend fun recordAttempt(
        id: Long,
        attemptedAt: Instant,
        lastError: String,
    ): Int {
        val index = actions.indexOfFirst { it.id == id }
        if (index < 0) {
            return 0
        }

        val existing = actions[index]
        actions[index] =
            existing.copy(
                attemptCount = existing.attemptCount + 1,
                lastAttemptAt = attemptedAt,
                lastError = lastError,
            )
        return 1
    }

    override suspend fun deleteAll(syncRemote: Long): Int {
        val removed = actions.removeAll { it.syncRemote == syncRemote }
        return if (removed) 1 else 0
    }
}

private class FakeFreshRssItemStateDao : FreshRssItemStateDao {
    val states = mutableListOf<FreshRssItemState>()
    var insertCalls = 0
        private set
    private var nextId = 1L

    override suspend fun insert(states: List<FreshRssItemState>): List<Long> {
        insertCalls++
        return states.map { state ->
            val existingIndex =
                this.states.indexOfFirst {
                    it.syncRemote == state.syncRemote &&
                        it.feedItem == state.feedItem
                }

            val stored =
                state.copy(
                    id =
                        if (existingIndex >= 0) {
                            this.states[existingIndex].id
                        } else {
                            nextId++
                        },
                )

            if (existingIndex >= 0) {
                this.states[existingIndex] = stored
            } else {
                this.states += stored
            }

            stored.id
        }
    }

    override suspend fun getPendingStateDeltas(
        syncRemote: Long,
        limit: Int,
    ): List<FreshRssItemStateDelta> = emptyList()

    override suspend fun getTrackedItemStates(syncRemote: Long): List<FreshRssItemStateDelta> =
        states
            .filter { it.syncRemote == syncRemote }
            .map { state ->
                object : FreshRssItemStateDelta {
                    override val id: Long = state.feedItem
                    override val guid: String = "guid-${state.feedItem}"
                    override val read: Boolean = state.readSynced
                    override val bookmarked: Boolean = state.bookmarkedSynced
                    override val readSynced: Boolean = state.readSynced
                    override val bookmarkedSynced: Boolean = state.bookmarkedSynced
                }
            }

    override suspend fun deleteAll(syncRemote: Long): Int {
        val removed = states.removeAll { it.syncRemote == syncRemote }
        return if (removed) 1 else 0
    }
}
