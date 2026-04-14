package com.nononsenseapps.feeder.db.room

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface FreshRssItemStateDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(states: List<FreshRssItemState>): List<Long>

    @Query(
        """
            SELECT
                fi.id AS id,
                fi.guid AS guid,
                fi.read_time is not null AS read,
                fi.bookmarked AS bookmarked,
                st.read_synced AS readSynced,
                st.bookmarked_synced AS bookmarkedSynced
            FROM feed_items fi
            JOIN fresh_rss_item_state st ON st.feed_item = fi.id
            WHERE st.sync_remote IS :syncRemote
            ORDER BY fi.id ASC
        """,
    )
    suspend fun getTrackedItemStates(syncRemote: Long): List<FreshRssItemStateDelta>

    @Query(
        """
            SELECT
                fi.id AS id,
                fi.guid AS guid,
                fi.read_time is not null AS read,
                fi.bookmarked AS bookmarked,
                st.read_synced AS readSynced,
                st.bookmarked_synced AS bookmarkedSynced
            FROM feed_items fi
            JOIN fresh_rss_item_state st ON st.feed_item = fi.id
            WHERE st.sync_remote IS :syncRemote
              AND (
                st.read_synced <> (fi.read_time is not null)
                OR st.bookmarked_synced <> fi.bookmarked
              )
            ORDER BY fi.id ASC
            LIMIT :limit
        """,
    )
    suspend fun getPendingStateDeltas(
        syncRemote: Long,
        limit: Int,
    ): List<FreshRssItemStateDelta>

    @Query(
        """
            DELETE FROM fresh_rss_item_state
            WHERE sync_remote IS :syncRemote
        """,
    )
    suspend fun deleteAll(syncRemote: Long): Int
}
