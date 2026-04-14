package com.nononsenseapps.feeder.db.room

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import java.net.URL
import java.time.Instant

@Dao
interface FreshRssPendingActionDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(action: FreshRssPendingAction): Long

    @Query(
        """
            SELECT *
            FROM fresh_rss_pending_action
            WHERE sync_remote IS :syncRemote
            ORDER BY created_at ASC, id ASC
        """,
    )
    suspend fun getPendingActions(syncRemote: Long): List<FreshRssPendingAction>

    @Query(
        """
            SELECT feed_url
            FROM fresh_rss_pending_action
            WHERE sync_remote IS :syncRemote
              AND action_type IS :actionType
        """,
    )
    suspend fun getPendingFeedUrls(
        syncRemote: Long,
        actionType: FreshRssPendingActionType,
    ): List<URL>

    @Query(
        """
            SELECT *
            FROM fresh_rss_pending_action
            WHERE sync_remote IS :syncRemote
              AND feed_url IS :feedUrl
              AND action_type IS :actionType
            LIMIT 1
        """,
    )
    suspend fun getAction(
        syncRemote: Long,
        feedUrl: URL,
        actionType: FreshRssPendingActionType,
    ): FreshRssPendingAction?

    @Query(
        """
            DELETE FROM fresh_rss_pending_action
            WHERE sync_remote IS :syncRemote
              AND feed_url IS :feedUrl
              AND action_type IS :actionType
        """,
    )
    suspend fun deleteAction(
        syncRemote: Long,
        feedUrl: URL,
        actionType: FreshRssPendingActionType,
    ): Int

    @Query(
        """
            DELETE FROM fresh_rss_pending_action
            WHERE sync_remote IS :syncRemote
        """,
    )
    suspend fun deleteAll(syncRemote: Long): Int

    @Query(
        """
            UPDATE fresh_rss_pending_action
            SET attempt_count = attempt_count + 1,
                last_attempt_at = :attemptedAt,
                last_error = :lastError
            WHERE id IS :id
        """,
    )
    suspend fun recordAttempt(
        id: Long,
        attemptedAt: Instant,
        lastError: String,
    ): Int
}
