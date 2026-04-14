package com.nononsenseapps.feeder.sync.freshrss

import android.util.Log
import com.nononsenseapps.feeder.archmodel.FeedItemStore
import com.nononsenseapps.feeder.archmodel.FreshRssStore
import com.nononsenseapps.feeder.archmodel.Repository
import com.nononsenseapps.feeder.blob.blobFile
import com.nononsenseapps.feeder.blob.blobFullFile
import com.nononsenseapps.feeder.blob.blobOutputStream
import com.nononsenseapps.feeder.db.room.Feed
import com.nononsenseapps.feeder.db.room.FeedItem
import com.nononsenseapps.feeder.db.room.FreshRssItemState
import com.nononsenseapps.feeder.db.room.FreshRssItemStateDelta
import com.nononsenseapps.feeder.db.room.FreshRssPendingAction
import com.nononsenseapps.feeder.db.room.FreshRssPendingActionType
import com.nononsenseapps.feeder.db.room.RemoteFeed
import com.nononsenseapps.feeder.model.ParsedArticle
import com.nononsenseapps.feeder.model.ParsedAuthor
import com.nononsenseapps.feeder.model.ParsedFeed
import com.nononsenseapps.feeder.util.FilePathProvider
import com.nononsenseapps.feeder.util.right
import org.kodein.di.DI
import org.kodein.di.DIAware
import org.kodein.di.instance
import java.io.IOException
import java.net.URL
import java.time.Instant
import java.time.ZoneOffset

class FreshRssSync(
    override val di: DI,
) : DIAware {
    private val repository: Repository by instance()
    private val feedItemStore: FeedItemStore by instance()
    private val freshRssClient: FreshRssClient by instance()
    private val freshRssStore: FreshRssStore by instance()
    private val filePathProvider: FilePathProvider by instance()

    suspend fun sync(): Boolean {
        val syncRemote = repository.getSyncRemote()
        if (!syncRemote.isFreshRssConfigured()) {
            return false
        }

        val syncStartedAt = Instant.now()

        return try {
            val session =
                when (val result = freshRssClient.authenticate(syncRemote)) {
                    is com.nononsenseapps.feeder.util.Either.Left -> {
                        Log.e(LOG_TAG, "Failed to authenticate FreshRSS: ${result.value.message}", result.value.throwable)
                        return false
                    }

                    is com.nononsenseapps.feeder.util.Either.Right -> result.value
                }

            val initialSubscriptions =
                when (val result = freshRssClient.listSubscriptions(session)) {
                    is com.nononsenseapps.feeder.util.Either.Left -> {
                        Log.e(LOG_TAG, "Failed to fetch FreshRSS subscriptions: ${result.value.message}", result.value.throwable)
                        return false
                    }

                    is com.nononsenseapps.feeder.util.Either.Right -> result.value
                }

            when (
                val result =
                    replayPendingActions(
                        syncRemoteId = syncRemote.id,
                        session = session,
                        currentSubscriptions = initialSubscriptions,
                    )
            ) {
                is com.nononsenseapps.feeder.util.Either.Left -> {
                    Log.e(LOG_TAG, "Failed to replay FreshRSS actions: ${result.value.message}", result.value.throwable)
                    return false
                }

                is com.nononsenseapps.feeder.util.Either.Right -> Unit
            }

            when (val result = pushLocalItemStateDeltas(syncRemote.id, session)) {
                is com.nononsenseapps.feeder.util.Either.Left -> {
                    Log.e(LOG_TAG, "Failed to push FreshRSS item deltas: ${result.value.message}", result.value.throwable)
                    return false
                }

                is com.nononsenseapps.feeder.util.Either.Right -> Unit
            }

            val subscriptions =
                when (val result = freshRssClient.listSubscriptions(session)) {
                    is com.nononsenseapps.feeder.util.Either.Left -> {
                        Log.e(LOG_TAG, "Failed to fetch FreshRSS subscriptions: ${result.value.message}", result.value.throwable)
                        return false
                    }

                    is com.nononsenseapps.feeder.util.Either.Right -> result.value
                }

            val feedsByUrl = reconcileSubscriptions(syncRemote.id, subscriptions)

            val unreadItemIds =
                when (val result = freshRssClient.getUnreadItemIds(session)) {
                    is com.nononsenseapps.feeder.util.Either.Left -> {
                        Log.e(LOG_TAG, "Failed to fetch FreshRSS unread item ids: ${result.value.message}", result.value.throwable)
                        return false
                    }

                    is com.nononsenseapps.feeder.util.Either.Right -> result.value
                }

            val starredItemIds =
                when (val result = freshRssClient.getStarredItemIds(session)) {
                    is com.nononsenseapps.feeder.util.Either.Left -> {
                        Log.e(LOG_TAG, "Failed to fetch FreshRSS starred item ids: ${result.value.message}", result.value.throwable)
                        return false
                    }

                    is com.nononsenseapps.feeder.util.Either.Right -> result.value
                }

            val trackedItemGuids =
                freshRssStore
                    .getTrackedItemStates(syncRemote.id)
                    .mapTo(mutableSetOf()) { it.guid }
            val fetchedItemIdsByFeed = mutableMapOf<Long, MutableSet<Long>>()

            val changedItemRefs =
                when (
                    val result =
                        freshRssClient.getChangedItemRefs(
                            session = session,
                            since = syncRemote.freshRssLastItemTimestamp,
                        )
                ) {
                    is com.nononsenseapps.feeder.util.Either.Left -> {
                        Log.e(LOG_TAG, "Failed to fetch FreshRSS item refs: ${result.value.message}", result.value.throwable)
                        return false
                    }

                    is com.nononsenseapps.feeder.util.Either.Right -> result.value
                }

            val itemIdsToFetch =
                (
                    changedItemRefs.map { it.id } +
                        ((unreadItemIds + starredItemIds) - trackedItemGuids)
                ).filter { it.isNotBlank() }
                    .distinct()

            if (itemIdsToFetch.isNotEmpty()) {
                itemIdsToFetch
                    .chunked(100)
                    .forEach { chunk ->
                        when (val result = freshRssClient.getItemContents(session = session, itemIds = chunk)) {
                            is com.nononsenseapps.feeder.util.Either.Left -> {
                                Log.e(LOG_TAG, "Failed to fetch FreshRSS item contents: ${result.value.message}", result.value.throwable)
                                return false
                            }

                            is com.nononsenseapps.feeder.util.Either.Right -> {
                                val applyResult =
                                    applyEntries(
                                        syncRemoteId = syncRemote.id,
                                        feedsByUrl = feedsByUrl,
                                        entries = result.value,
                                        downloadTime = syncStartedAt,
                                    )
                                applyResult.itemIdsByFeed.forEach { (feedId, itemIds) ->
                                    fetchedItemIdsByFeed
                                        .getOrPut(feedId) { linkedSetOf() }
                                        .addAll(itemIds)
                                }
                            }
                        }
                    }

                val maxTimestamp =
                    changedItemRefs
                        .mapNotNull { itemRef ->
                            itemRef.timestampUsec
                                ?.toLongOrNull()
                                ?.div(1000)
                                ?.let(Instant::ofEpochMilli)
                        }.maxOrNull()
                        ?: syncStartedAt

                repository.updateSyncRemote(
                    syncRemote.copy(
                        freshRssLastItemTimestamp = maxTimestamp,
                    ),
                )
            }

            applyRemoteItemStateSnapshot(
                syncRemoteId = syncRemote.id,
                unreadItemIds = unreadItemIds,
                starredItemIds = starredItemIds,
            )

            applyPostSyncFeedMaintenance(
                maxFeedItemCount = repository.maximumCountPerFeed.value,
                fetchedItemIdsByFeed = fetchedItemIdsByFeed,
                blockTime = syncStartedAt,
            )

            repository
                .getFeedsOrderedByUrl()
                .forEach { feed ->
                    repository.setCurrentlySyncingOn(
                        feedId = feed.id,
                        syncing = false,
                        lastSync = syncStartedAt,
                    )
                }

            true
        } catch (e: Throwable) {
            Log.e(LOG_TAG, "Unexpected FreshRSS sync failure", e)
            false
        }
    }

    private suspend fun replayPendingActions(
        syncRemoteId: Long,
        session: FreshRssSession,
        currentSubscriptions: List<FreshRssSubscriptionDto>,
    ): com.nononsenseapps.feeder.util.Either<FreshRssFailure, Unit> {
        val pendingActions = freshRssStore.getPendingActions(syncRemoteId)
        val subscriptionsByUrl =
            currentSubscriptions
                .mapNotNull { subscription ->
                    subscription.feedUrl?.let { it to subscription }
                }.toMap()
                .toMutableMap()

        pendingActions.forEach { action ->
            val replayCommand =
                planFreshRssPendingReplay(
                    action = action,
                    existingSubscription = subscriptionsByUrl[action.feedUrl],
                )
            val result =
                when (replayCommand) {
                    FreshRssPendingReplayCommand.NoOp -> Unit.right()

                    FreshRssPendingReplayCommand.Subscribe ->
                        freshRssClient.subscribe(
                            session = session,
                            feedUrl = action.feedUrl,
                            title = action.feedTitle,
                            tag = action.feedTag,
                        )

                    FreshRssPendingReplayCommand.Unsubscribe ->
                        freshRssClient.unsubscribe(
                            session = session,
                            feedUrl = action.feedUrl,
                        )

                    is FreshRssPendingReplayCommand.Edit ->
                        freshRssClient.editSubscription(
                            session = session,
                            feedUrl = action.feedUrl,
                            title = action.feedTitle,
                            tag = action.feedTag,
                            currentTags = replayCommand.currentTags,
                        )
                }

            when (result) {
                is com.nononsenseapps.feeder.util.Either.Left -> {
                    freshRssStore.recordPendingActionFailure(action, result.value.message)
                    return result
                }

                is com.nononsenseapps.feeder.util.Either.Right -> {
                    freshRssStore.deletePendingAction(action)
                    when (replayCommand) {
                        FreshRssPendingReplayCommand.Subscribe,
                        is FreshRssPendingReplayCommand.Edit,
                        ->
                            subscriptionsByUrl[action.feedUrl] =
                                buildSubscriptionSnapshot(
                                    feedUrl = action.feedUrl,
                                    title = action.feedTitle,
                                    tag = action.feedTag,
                                    previous = subscriptionsByUrl[action.feedUrl],
                                )

                        FreshRssPendingReplayCommand.Unsubscribe -> subscriptionsByUrl.remove(action.feedUrl)
                        FreshRssPendingReplayCommand.NoOp -> Unit
                    }
                }
            }
        }

        return Unit.right()
    }

    private suspend fun pushLocalItemStateDeltas(
        syncRemoteId: Long,
        session: FreshRssSession,
    ): com.nononsenseapps.feeder.util.Either<FreshRssFailure, Unit> {
        val deltas =
            freshRssStore
                .getPendingItemStateDeltas(syncRemoteId = syncRemoteId)
                .filter { it.guid.isNotBlank() }

        val grouped =
            deltas.groupBy { delta ->
                buildTagEdit(delta)
            }

        grouped.forEach { (edit, groupedDeltas) ->
            if (edit.addTags.isEmpty() && edit.removeTags.isEmpty()) {
                freshRssStore.upsertItemStates(
                    groupedDeltas.map { delta ->
                        delta.toFreshRssItemState(syncRemoteId)
                    },
                )
                return@forEach
            }

            when (
                val result =
                    freshRssClient.editTags(
                        session = session,
                        itemIds = groupedDeltas.map { it.guid },
                        addTags = edit.addTags,
                        removeTags = edit.removeTags,
                    )
            ) {
                is com.nononsenseapps.feeder.util.Either.Left -> return result
                is com.nononsenseapps.feeder.util.Either.Right ->
                    freshRssStore.upsertItemStates(
                        groupedDeltas.map { delta ->
                            delta.toFreshRssItemState(syncRemoteId)
                        },
                    )
            }
        }

        return Unit.right()
    }

    private suspend fun reconcileSubscriptions(
        syncRemoteId: Long,
        subscriptions: List<FreshRssSubscriptionDto>,
    ): MutableMap<URL, Feed> {
        val pendingSubscribeUrls =
            freshRssStore.getPendingFeedUrls(
                syncRemote = syncRemoteId,
                actionType = FreshRssPendingActionType.SUBSCRIBE,
            ).toSet()
        val pendingUnsubscribeUrls =
            freshRssStore.getPendingFeedUrls(
                syncRemote = syncRemoteId,
                actionType = FreshRssPendingActionType.UNSUBSCRIBE,
            ).toSet()

        val remoteFeeds =
            subscriptions
                .mapNotNull { subscription ->
                    subscription.feedUrl?.let { feedUrl ->
                        feedUrl to subscription
                    }
                }.filterNot { (feedUrl, _) ->
                    feedUrl in pendingUnsubscribeUrls
                }

        val remoteUrls = remoteFeeds.map { it.first }.toSet()
        val previouslySeenUrls = repository.getRemotelySeenFeeds().toSet()
        val feedsByUrl = mutableMapOf<URL, Feed>()

        remoteFeeds.forEach { (feedUrl, subscription) ->
            val existingFeed = repository.getFeed(feedUrl)
            val feed =
                if (existingFeed != null) {
                    existingFeed.copy(
                        title = subscription.title.ifBlank { existingFeed.title },
                        tag = subscription.primaryTag,
                        imageUrl = subscription.icon ?: existingFeed.imageUrl,
                    )
                } else {
                    Feed(
                        title = subscription.title,
                        url = feedUrl,
                        tag = subscription.primaryTag,
                        imageUrl = subscription.icon,
                        whenModified = Instant.now(),
                    )
                }

            val id = repository.upsertFeed(feed)
            feed.id = id
            feedsByUrl[feedUrl] = feed
        }

        val deletedRemotely =
            previouslySeenUrls
                .filterNot { it in remoteUrls }
                .filterNot { it in pendingSubscribeUrls }
                .filterNot { it in pendingUnsubscribeUrls }

        deletedRemotely.forEach { url ->
            repository.deleteFeed(url)
            feedsByUrl.remove(url)
        }

        repository.replaceRemoteFeedsWith(
            remoteUrls.map { url ->
                RemoteFeed(
                    syncRemote = syncRemoteId,
                    url = url,
                )
            },
        )

        return feedsByUrl
    }

    private suspend fun applyEntries(
        syncRemoteId: Long,
        feedsByUrl: MutableMap<URL, Feed>,
        entries: List<FreshRssEntryDto>,
        downloadTime: Instant,
    ): FreshRssEntryApplyResult {
        val states = mutableListOf<FreshRssItemState>()
        val itemsWithBody = mutableListOf<Pair<FeedItem, String>>()
        val itemIdsByFeed = mutableMapOf<Long, MutableSet<Long>>()

        entries.forEach { entry ->
            val feedUrl = entry.feedUrl ?: return@forEach
            val feed =
                feedsByUrl.getOrPut(feedUrl) {
                    val existingFeed = repository.getFeed(feedUrl)
                    if (existingFeed != null) {
                        existingFeed
                    } else {
                        Feed(
                            title = entry.feedTitle,
                            url = feedUrl,
                            whenModified = downloadTime,
                        ).also { missingFeed ->
                            missingFeed.id = repository.upsertFeed(missingFeed)
                        }
                    }
                }

            val feedItem =
                repository.loadFeedItem(
                    guid = entry.id,
                    feedId = feed.id,
                ) ?: FeedItem(firstSyncedTime = downloadTime)

            val parsedArticle =
                ParsedArticle(
                    id = entry.id,
                    url = entry.articleLink,
                    title = entry.title,
                    content_html = entry.articleBody,
                    summary = entry.summary?.content,
                    date_published = entry.published?.let(::epochSecondToIsoString),
                    date_modified = entry.updated?.let(::epochSecondToIsoString),
                    author = entry.author?.let(::ParsedAuthor),
                )
            val parsedFeed =
                ParsedFeed(
                    title = feed.title,
                    home_page_url = entry.feedHomePageUrl,
                    feed_url = feed.url.toString(),
                    items = null,
                )

            feedItem.updateFromParsedEntry(
                entry = parsedArticle,
                entryGuid = entry.id,
                feed = parsedFeed,
            )
            feedItem.feedId = feed.id
            feedItem.readTime = if (entry.isRead) feedItem.readTime ?: downloadTime else null
            feedItem.notified = entry.isRead
            feedItem.bookmarked = entry.isStarred

            itemsWithBody += feedItem to entry.articleBody
        }

        repository.upsertFeedItems(itemsWithBody) { feedItem, body ->
            filePathProvider.articleDir.mkdirs()
            blobOutputStream(feedItem.id, filePathProvider.articleDir)
                .bufferedWriter()
                .use { writer ->
                    writer.write(body)
                }
            feedItem.feedId?.let { feedId ->
                itemIdsByFeed
                    .getOrPut(feedId) { linkedSetOf() }
                    .add(feedItem.id)
            }
            states +=
                FreshRssItemState(
                    syncRemote = syncRemoteId,
                    feedItem = feedItem.id,
                    readSynced = feedItem.readTime != null,
                    bookmarkedSynced = feedItem.bookmarked,
                )
        }

        freshRssStore.upsertItemStates(states)

        return FreshRssEntryApplyResult(
            itemIdsByFeed =
                itemIdsByFeed.mapValues { (_, itemIds) ->
                    itemIds.toSet()
                },
        )
    }

    private suspend fun applyRemoteItemStateSnapshot(
        syncRemoteId: Long,
        unreadItemIds: Set<String>,
        starredItemIds: Set<String>,
    ) {
        val updates =
            reconcileFreshRssRemoteStates(
                syncRemoteId = syncRemoteId,
                trackedStates = freshRssStore.getTrackedItemStates(syncRemoteId),
                unreadItemIds = unreadItemIds,
                starredItemIds = starredItemIds,
            )

        if (updates.markReadIds.isNotEmpty()) {
            feedItemStore.markAsRead(updates.markReadIds)
        }

        if (updates.markUnreadIds.isNotEmpty()) {
            feedItemStore.markAsUnread(updates.markUnreadIds)
        }

        updates.bookmarkUpdates
            .groupBy { it.bookmarked }
            .forEach { (bookmarked, bookmarkUpdates) ->
                feedItemStore.setBookmarked(
                    itemIds = bookmarkUpdates.map { it.itemId },
                    bookmarked = bookmarked,
                )
            }

        freshRssStore.upsertItemStates(updates.stateSnapshots)
    }

    private fun buildTagEdit(delta: FreshRssItemStateDelta): FreshRssTagEdit {
        val addTags = mutableListOf<String>()
        val removeTags = mutableListOf<String>()

        if (delta.read != delta.readSynced) {
            if (delta.read) {
                addTags += FRESHRSS_READ_TAG
            } else {
                removeTags += FRESHRSS_READ_TAG
            }
        }

        if (delta.bookmarked != delta.bookmarkedSynced) {
            if (delta.bookmarked) {
                addTags += FRESHRSS_STARRED_TAG
            } else {
                removeTags += FRESHRSS_STARRED_TAG
            }
        }

        return FreshRssTagEdit(
            addTags = addTags.sorted(),
            removeTags = removeTags.sorted(),
        )
    }

    private fun FreshRssItemStateDelta.toFreshRssItemState(syncRemoteId: Long): FreshRssItemState =
        FreshRssItemState(
            syncRemote = syncRemoteId,
            feedItem = id,
            readSynced = read,
            bookmarkedSynced = bookmarked,
        )

    private fun buildSubscriptionSnapshot(
        feedUrl: URL,
        title: String,
        tag: String,
        previous: FreshRssSubscriptionDto?,
    ): FreshRssSubscriptionDto =
        previous?.copy(
            title = title.ifBlank { previous.title },
            categories =
                tag
                    .takeIf { it.isNotBlank() }
                    ?.let { listOf(FreshRssCategoryDto(id = "$FRESHRSS_LABEL_PREFIX$it", label = it)) }
                    ?: emptyList(),
        ) ?: FreshRssSubscriptionDto(
            id = "feed/$feedUrl",
            title = title,
            url = feedUrl.toString(),
            categories =
                tag
                    .takeIf { it.isNotBlank() }
                    ?.let { listOf(FreshRssCategoryDto(id = "$FRESHRSS_LABEL_PREFIX$it", label = it)) }
                    ?: emptyList(),
        )

    private fun epochSecondToIsoString(value: Long): String = Instant.ofEpochSecond(value).atZone(ZoneOffset.UTC).toString()

    private suspend fun applyPostSyncFeedMaintenance(
        maxFeedItemCount: Int,
        fetchedItemIdsByFeed: Map<Long, Set<Long>>,
        blockTime: Instant,
    ) {
        if (fetchedItemIdsByFeed.isEmpty()) {
            repository.deleteStaleRemoteReadMarks()
            return
        }

        val currentArticleId = repository.currentArticleId.value

        fetchedItemIdsByFeed.forEach { (feedId, fetchedItemIds) ->
            val cleanupCandidates =
                repository.getItemsToBeCleanedFromFeed(
                    feedId = feedId,
                    keepCount = maxFeedItemCount.coerceAtLeast(0),
                )
            val protectedIds =
                fetchedItemIds +
                    currentArticleId
                        .takeIf { it > 0L }
                        ?.let(::setOf)
                        .orEmpty()

            deleteFeedItemsWithLocalContent(
                filterFreshRssCleanupCandidates(
                    cleanupCandidates = cleanupCandidates,
                    protectedIds = protectedIds,
                ),
            )
            repository.setBlockStatusForNewInFeed(
                feedId = feedId,
                blockTime = blockTime,
            )
        }

        repository.deleteStaleRemoteReadMarks()
    }

    private suspend fun deleteFeedItemsWithLocalContent(ids: List<Long>) {
        if (ids.isEmpty()) {
            return
        }

        ids.forEach { id ->
            blobFile(itemId = id, filesDir = filePathProvider.articleDir).let { file ->
                try {
                    if (file.isFile) {
                        file.delete()
                    }
                } catch (e: IOException) {
                    Log.e(LOG_TAG, "Failed to delete $file", e)
                }
            }
            blobFullFile(itemId = id, filesDir = filePathProvider.fullArticleDir).let { file ->
                try {
                    if (file.isFile) {
                        file.delete()
                    }
                } catch (e: IOException) {
                    Log.e(LOG_TAG, "Failed to delete $file", e)
                }
            }
        }

        repository.deleteFeedItems(ids)
    }

    companion object {
        private const val LOG_TAG = "FEEDER_FreshRssSync"
    }
}

private data class FreshRssTagEdit(
    val addTags: List<String>,
    val removeTags: List<String>,
)

private data class FreshRssEntryApplyResult(
    val itemIdsByFeed: Map<Long, Set<Long>>,
)

internal sealed interface FreshRssPendingReplayCommand {
    data object NoOp : FreshRssPendingReplayCommand

    data object Subscribe : FreshRssPendingReplayCommand

    data object Unsubscribe : FreshRssPendingReplayCommand

    data class Edit(
        val currentTags: List<String>,
    ) : FreshRssPendingReplayCommand
}

internal fun planFreshRssPendingReplay(
    action: FreshRssPendingAction,
    existingSubscription: FreshRssSubscriptionDto?,
): FreshRssPendingReplayCommand {
    val needsMetadataUpdate = existingSubscription?.needsMetadataUpdate(action) == true

    return when (action.actionType) {
        FreshRssPendingActionType.SUBSCRIBE ->
            when {
                existingSubscription == null -> FreshRssPendingReplayCommand.Subscribe
                needsMetadataUpdate -> FreshRssPendingReplayCommand.Edit(existingSubscription.userTags)
                else -> FreshRssPendingReplayCommand.NoOp
            }

        FreshRssPendingActionType.UNSUBSCRIBE ->
            if (existingSubscription == null) {
                FreshRssPendingReplayCommand.NoOp
            } else {
                FreshRssPendingReplayCommand.Unsubscribe
            }

        FreshRssPendingActionType.EDIT ->
            when {
                existingSubscription == null -> FreshRssPendingReplayCommand.Subscribe
                needsMetadataUpdate -> FreshRssPendingReplayCommand.Edit(existingSubscription.userTags)
                else -> FreshRssPendingReplayCommand.NoOp
            }
    }
}

private fun FreshRssSubscriptionDto.needsMetadataUpdate(action: FreshRssPendingAction): Boolean =
    (action.feedTitle.isNotBlank() && action.feedTitle != title) ||
        userTags.toSet() != setOfNotNull(action.feedTag.takeIf { it.isNotBlank() })

internal fun filterFreshRssCleanupCandidates(
    cleanupCandidates: List<Long>,
    protectedIds: Set<Long>,
): List<Long> = cleanupCandidates.filterNot { it in protectedIds }

internal fun reconcileFreshRssRemoteStates(
    syncRemoteId: Long,
    trackedStates: List<FreshRssItemStateDelta>,
    unreadItemIds: Set<String>,
    starredItemIds: Set<String>,
): FreshRssRemoteStateUpdates {
    val markReadIds = mutableListOf<Long>()
    val markUnreadIds = mutableListOf<Long>()
    val bookmarkUpdates = mutableListOf<FreshRssBookmarkUpdate>()
    val stateSnapshots = mutableListOf<FreshRssItemState>()

    trackedStates.forEach { trackedState ->
        val remoteRead = trackedState.guid !in unreadItemIds
        val remoteBookmarked = trackedState.guid in starredItemIds

        if (trackedState.read != remoteRead) {
            if (remoteRead) {
                markReadIds += trackedState.id
            } else {
                markUnreadIds += trackedState.id
            }
        }

        if (trackedState.bookmarked != remoteBookmarked) {
            bookmarkUpdates +=
                FreshRssBookmarkUpdate(
                    itemId = trackedState.id,
                    bookmarked = remoteBookmarked,
                )
        }

        if (
            trackedState.read != remoteRead ||
            trackedState.bookmarked != remoteBookmarked ||
            trackedState.readSynced != remoteRead ||
            trackedState.bookmarkedSynced != remoteBookmarked
        ) {
            stateSnapshots +=
                FreshRssItemState(
                    syncRemote = syncRemoteId,
                    feedItem = trackedState.id,
                    readSynced = remoteRead,
                    bookmarkedSynced = remoteBookmarked,
                )
        }
    }

    return FreshRssRemoteStateUpdates(
        markReadIds = markReadIds,
        markUnreadIds = markUnreadIds,
        bookmarkUpdates = bookmarkUpdates,
        stateSnapshots = stateSnapshots,
    )
}

internal data class FreshRssRemoteStateUpdates(
    val markReadIds: List<Long>,
    val markUnreadIds: List<Long>,
    val bookmarkUpdates: List<FreshRssBookmarkUpdate>,
    val stateSnapshots: List<FreshRssItemState>,
)

internal data class FreshRssBookmarkUpdate(
    val itemId: Long,
    val bookmarked: Boolean,
)
