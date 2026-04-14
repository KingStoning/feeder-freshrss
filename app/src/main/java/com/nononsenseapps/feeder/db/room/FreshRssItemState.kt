package com.nononsenseapps.feeder.db.room

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Ignore
import androidx.room.Index
import androidx.room.PrimaryKey
import com.nononsenseapps.feeder.db.COL_BOOKMARKED_SYNCED
import com.nononsenseapps.feeder.db.COL_ID
import com.nononsenseapps.feeder.db.COL_READ_SYNCED
import com.nononsenseapps.feeder.db.FRESHRSS_ITEM_STATE_TABLE_NAME

@Entity(
    tableName = FRESHRSS_ITEM_STATE_TABLE_NAME,
    indices = [
        Index(value = ["sync_remote", "feed_item"], unique = true),
        Index(value = ["feed_item"]),
        Index(value = ["sync_remote"]),
    ],
    foreignKeys = [
        ForeignKey(
            entity = SyncRemote::class,
            parentColumns = [COL_ID],
            childColumns = ["sync_remote"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = FeedItem::class,
            parentColumns = [COL_ID],
            childColumns = ["feed_item"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class FreshRssItemState
    @Ignore
    constructor(
        @PrimaryKey(autoGenerate = true)
        @ColumnInfo(name = COL_ID)
        var id: Long = ID_UNSET,
        @ColumnInfo(name = "sync_remote") var syncRemote: Long = ID_UNSET,
        @ColumnInfo(name = "feed_item") var feedItem: Long = ID_UNSET,
        @ColumnInfo(name = COL_READ_SYNCED) var readSynced: Boolean = false,
        @ColumnInfo(name = COL_BOOKMARKED_SYNCED) var bookmarkedSynced: Boolean = false,
    ) {
        constructor() : this(id = ID_UNSET)
    }

interface FreshRssItemStateDelta {
    val id: Long
    val guid: String
    val read: Boolean
    val bookmarked: Boolean
    val readSynced: Boolean
    val bookmarkedSynced: Boolean
}
