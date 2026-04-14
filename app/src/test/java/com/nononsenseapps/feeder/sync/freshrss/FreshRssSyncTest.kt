package com.nononsenseapps.feeder.sync.freshrss

import com.nononsenseapps.feeder.db.room.FreshRssItemState
import com.nononsenseapps.feeder.db.room.FreshRssItemStateDelta
import com.nononsenseapps.feeder.db.room.FreshRssPendingAction
import com.nononsenseapps.feeder.db.room.FreshRssPendingActionType
import org.junit.Test
import java.net.URL
import java.time.Instant
import kotlin.test.assertEquals

class FreshRssSyncTest {
    @Test
    fun filterFreshRssCleanupCandidatesKeepsFetchedAndSelectedItems() {
        assertEquals(
            listOf(1L, 4L),
            filterFreshRssCleanupCandidates(
                cleanupCandidates = listOf(1L, 2L, 3L, 4L),
                protectedIds = setOf(2L, 3L),
            ),
        )
    }

    @Test
    fun reconcileFreshRssRemoteStatesAppliesRemoteReadAndBookmarkSnapshot() {
        val updates =
            reconcileFreshRssRemoteStates(
                syncRemoteId = 7L,
                trackedStates =
                    listOf(
                        trackedState(
                            id = 1L,
                            guid = "became-read",
                            read = false,
                            bookmarked = false,
                            readSynced = false,
                            bookmarkedSynced = false,
                        ),
                        trackedState(
                            id = 2L,
                            guid = "became-unread",
                            read = true,
                            bookmarked = false,
                            readSynced = true,
                            bookmarkedSynced = false,
                        ),
                        trackedState(
                            id = 3L,
                            guid = "became-starred",
                            read = false,
                            bookmarked = false,
                            readSynced = false,
                            bookmarkedSynced = false,
                        ),
                        trackedState(
                            id = 4L,
                            guid = "became-unstarred",
                            read = false,
                            bookmarked = true,
                            readSynced = false,
                            bookmarkedSynced = true,
                        ),
                    ),
                unreadItemIds = setOf("became-unread"),
                starredItemIds = setOf("became-starred"),
            )

        assertEquals(listOf(1L), updates.markReadIds)
        assertEquals(listOf(2L), updates.markUnreadIds)
        assertEquals(
            listOf(
                FreshRssBookmarkUpdate(itemId = 3L, bookmarked = true),
                FreshRssBookmarkUpdate(itemId = 4L, bookmarked = false),
            ),
            updates.bookmarkUpdates,
        )
        assertEquals(
            listOf(
                FreshRssItemState(syncRemote = 7L, feedItem = 1L, readSynced = true, bookmarkedSynced = false),
                FreshRssItemState(syncRemote = 7L, feedItem = 2L, readSynced = false, bookmarkedSynced = false),
                FreshRssItemState(syncRemote = 7L, feedItem = 3L, readSynced = true, bookmarkedSynced = true),
                FreshRssItemState(syncRemote = 7L, feedItem = 4L, readSynced = true, bookmarkedSynced = false),
            ),
            updates.stateSnapshots,
        )
    }

    @Test
    fun reconcileFreshRssRemoteStatesRefreshesSnapshotWhenLocalAlreadyMatchesRemote() {
        val updates =
            reconcileFreshRssRemoteStates(
                syncRemoteId = 3L,
                trackedStates =
                    listOf(
                        trackedState(
                            id = 99L,
                            guid = "already-correct",
                            read = true,
                            bookmarked = true,
                            readSynced = false,
                            bookmarkedSynced = false,
                        ),
                    ),
                unreadItemIds = emptySet(),
                starredItemIds = setOf("already-correct"),
            )

        assertEquals(emptyList(), updates.markReadIds)
        assertEquals(emptyList(), updates.markUnreadIds)
        assertEquals(emptyList(), updates.bookmarkUpdates)
        assertEquals(
            listOf(
                FreshRssItemState(syncRemote = 3L, feedItem = 99L, readSynced = true, bookmarkedSynced = true),
            ),
            updates.stateSnapshots,
        )
    }

    @Test
    fun planFreshRssPendingReplaySkipsSubscribeWhenRemoteAlreadyMatches() {
        assertEquals(
            FreshRssPendingReplayCommand.NoOp,
            planFreshRssPendingReplay(
                action =
                    pendingAction(
                        actionType = FreshRssPendingActionType.SUBSCRIBE,
                        title = "Remote title",
                        tag = "Tech",
                    ),
                existingSubscription = subscription(title = "Remote title", tag = "Tech"),
            ),
        )
    }

    @Test
    fun planFreshRssPendingReplayTurnsDuplicateSubscribeIntoEditWhenMetadataDiffers() {
        assertEquals(
            FreshRssPendingReplayCommand.Edit(currentTags = listOf("Tech")),
            planFreshRssPendingReplay(
                action =
                    pendingAction(
                        actionType = FreshRssPendingActionType.SUBSCRIBE,
                        title = "Renamed",
                        tag = "News",
                    ),
                existingSubscription = subscription(title = "Remote title", tag = "Tech"),
            ),
        )
    }

    @Test
    fun planFreshRssPendingReplayTreatsExtraRemoteLabelsAsMetadataDiff() {
        assertEquals(
            FreshRssPendingReplayCommand.Edit(currentTags = listOf("Tech", "News")),
            planFreshRssPendingReplay(
                action =
                    pendingAction(
                        actionType = FreshRssPendingActionType.EDIT,
                        title = "Remote title",
                        tag = "Tech",
                    ),
                existingSubscription = subscription(title = "Remote title", tags = listOf("Tech", "News")),
            ),
        )
    }

    @Test
    fun planFreshRssPendingReplayPromotesOrphanEditToSubscribe() {
        assertEquals(
            FreshRssPendingReplayCommand.Subscribe,
            planFreshRssPendingReplay(
                action =
                    pendingAction(
                        actionType = FreshRssPendingActionType.EDIT,
                        title = "Renamed",
                        tag = "News",
                    ),
                existingSubscription = null,
            ),
        )
    }

    @Test
    fun planFreshRssPendingReplayTreatsMissingRemoteUnsubscribeAsNoOp() {
        assertEquals(
            FreshRssPendingReplayCommand.NoOp,
            planFreshRssPendingReplay(
                action = pendingAction(actionType = FreshRssPendingActionType.UNSUBSCRIBE),
                existingSubscription = null,
            ),
        )
    }
}

private fun trackedState(
    id: Long,
    guid: String,
    read: Boolean,
    bookmarked: Boolean,
    readSynced: Boolean,
    bookmarkedSynced: Boolean,
): FreshRssItemStateDelta =
    object : FreshRssItemStateDelta {
        override val id: Long = id
        override val guid: String = guid
        override val read: Boolean = read
        override val bookmarked: Boolean = bookmarked
        override val readSynced: Boolean = readSynced
        override val bookmarkedSynced: Boolean = bookmarkedSynced
    }

private fun pendingAction(
    actionType: FreshRssPendingActionType,
    title: String = "",
    tag: String = "",
): FreshRssPendingAction =
    FreshRssPendingAction(
        id = 1L,
        syncRemote = 7L,
        actionType = actionType,
        feedUrl = URL("https://example.com/feed.xml"),
        feedTitle = title,
        feedTag = tag,
        createdAt = Instant.EPOCH,
    )

private fun subscription(
    title: String = "",
    tag: String = "",
    tags: List<String> = tag.takeIf { it.isNotBlank() }?.let(::listOf) ?: emptyList(),
): FreshRssSubscriptionDto =
    FreshRssSubscriptionDto(
        id = "feed/https://example.com/feed.xml",
        title = title,
        url = "https://example.com/feed.xml",
        categories =
            tags.map { subscriptionTag ->
                FreshRssCategoryDto(id = "$FRESHRSS_LABEL_PREFIX$subscriptionTag", label = subscriptionTag)
            },
    )
