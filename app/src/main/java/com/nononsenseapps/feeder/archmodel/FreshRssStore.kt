package com.nononsenseapps.feeder.archmodel

import com.nononsenseapps.feeder.db.room.Feed
import com.nononsenseapps.feeder.db.room.FreshRssItemState
import com.nononsenseapps.feeder.db.room.FreshRssItemStateDao
import com.nononsenseapps.feeder.db.room.FreshRssItemStateDelta
import com.nononsenseapps.feeder.db.room.FreshRssPendingAction
import com.nononsenseapps.feeder.db.room.FreshRssPendingActionDao
import com.nononsenseapps.feeder.db.room.FreshRssPendingActionType
import org.kodein.di.DI
import org.kodein.di.DIAware
import org.kodein.di.instance
import java.net.URL
import java.time.Instant

class FreshRssStore(
    override val di: DI,
) : DIAware {
    private val pendingActionDao: FreshRssPendingActionDao by instance()
    private val itemStateDao: FreshRssItemStateDao by instance()

    suspend fun queueSubscribe(
        syncRemote: Long,
        feed: Feed,
    ) {
        pendingActionDao.deleteAction(
            syncRemote = syncRemote,
            feedUrl = feed.url,
            actionType = FreshRssPendingActionType.UNSUBSCRIBE,
        )
        pendingActionDao.deleteAction(
            syncRemote = syncRemote,
            feedUrl = feed.url,
            actionType = FreshRssPendingActionType.EDIT,
        )
        pendingActionDao.insert(
            buildPendingAction(
                syncRemote = syncRemote,
                actionType = FreshRssPendingActionType.SUBSCRIBE,
                feed = feed,
            ),
        )
    }

    suspend fun queueUnsubscribe(
        syncRemote: Long,
        feed: Feed,
    ) {
        pendingActionDao.deleteAction(
            syncRemote = syncRemote,
            feedUrl = feed.url,
            actionType = FreshRssPendingActionType.SUBSCRIBE,
        )
        pendingActionDao.deleteAction(
            syncRemote = syncRemote,
            feedUrl = feed.url,
            actionType = FreshRssPendingActionType.EDIT,
        )
        pendingActionDao.insert(
            buildPendingAction(
                syncRemote = syncRemote,
                actionType = FreshRssPendingActionType.UNSUBSCRIBE,
                feed = feed,
            ),
        )
    }

    suspend fun queueEdit(
        syncRemote: Long,
        feed: Feed,
    ) {
        val pendingSubscribe =
            pendingActionDao.getAction(
                syncRemote = syncRemote,
                feedUrl = feed.url,
                actionType = FreshRssPendingActionType.SUBSCRIBE,
            )

        if (pendingSubscribe != null) {
            pendingActionDao.insert(
                pendingSubscribe.copy(
                    feedTitle = feed.displayTitle,
                    feedTag = feed.tag,
                    attemptCount = 0,
                    lastAttemptAt = null,
                    lastError = "",
                ),
            )
            return
        }

        pendingActionDao.insert(
            buildPendingAction(
                syncRemote = syncRemote,
                actionType = FreshRssPendingActionType.EDIT,
                feed = feed,
            ),
        )
    }

    suspend fun getPendingActions(syncRemote: Long): List<FreshRssPendingAction> = pendingActionDao.getPendingActions(syncRemote)

    suspend fun getPendingFeedUrls(
        syncRemote: Long,
        actionType: FreshRssPendingActionType,
    ): List<URL> = pendingActionDao.getPendingFeedUrls(syncRemote = syncRemote, actionType = actionType)

    suspend fun deletePendingAction(action: FreshRssPendingAction) {
        pendingActionDao.deleteAction(
            syncRemote = action.syncRemote,
            feedUrl = action.feedUrl,
            actionType = action.actionType,
        )
    }

    suspend fun recordPendingActionFailure(
        action: FreshRssPendingAction,
        message: String,
    ) {
        pendingActionDao.recordAttempt(
            id = action.id,
            attemptedAt = Instant.now(),
            lastError = message,
        )
    }

    suspend fun upsertItemStates(states: List<FreshRssItemState>) {
        if (states.isNotEmpty()) {
            itemStateDao.insert(states)
        }
    }

    suspend fun getPendingItemStateDeltas(
        syncRemote: Long,
        limit: Int = 200,
    ): List<FreshRssItemStateDelta> = itemStateDao.getPendingStateDeltas(syncRemote = syncRemote, limit = limit)

    suspend fun getTrackedItemStates(syncRemote: Long): List<FreshRssItemStateDelta> = itemStateDao.getTrackedItemStates(syncRemote)

    suspend fun clear(syncRemote: Long) {
        pendingActionDao.deleteAll(syncRemote)
        itemStateDao.deleteAll(syncRemote)
    }

    private fun buildPendingAction(
        syncRemote: Long,
        actionType: FreshRssPendingActionType,
        feed: Feed,
    ): FreshRssPendingAction =
        FreshRssPendingAction(
            syncRemote = syncRemote,
            actionType = actionType,
            feedUrl = feed.url,
            feedTitle = feed.displayTitle,
            feedTag = feed.tag,
            createdAt = Instant.now(),
        )
}
