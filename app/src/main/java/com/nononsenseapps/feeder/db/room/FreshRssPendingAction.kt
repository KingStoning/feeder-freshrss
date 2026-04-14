package com.nononsenseapps.feeder.db.room

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Ignore
import androidx.room.Index
import androidx.room.PrimaryKey
import com.nononsenseapps.feeder.db.COL_ACTION_TYPE
import com.nononsenseapps.feeder.db.COL_ATTEMPT_COUNT
import com.nononsenseapps.feeder.db.COL_CREATED_AT
import com.nononsenseapps.feeder.db.COL_FEED_TITLE_SYNC
import com.nononsenseapps.feeder.db.COL_FEED_TAG_SYNC
import com.nononsenseapps.feeder.db.COL_FEED_URL
import com.nononsenseapps.feeder.db.COL_ID
import com.nononsenseapps.feeder.db.COL_LAST_ATTEMPT_AT
import com.nononsenseapps.feeder.db.COL_LAST_ERROR
import com.nononsenseapps.feeder.db.FRESHRSS_PENDING_ACTION_TABLE_NAME
import java.net.URL
import java.time.Instant

@Entity(
    tableName = FRESHRSS_PENDING_ACTION_TABLE_NAME,
    indices = [
        Index(value = ["sync_remote", COL_ACTION_TYPE, COL_FEED_URL], unique = true),
        Index(value = ["sync_remote"]),
        Index(value = [COL_FEED_URL]),
    ],
    foreignKeys = [
        ForeignKey(
            entity = SyncRemote::class,
            parentColumns = [COL_ID],
            childColumns = ["sync_remote"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class FreshRssPendingAction
    @Ignore
    constructor(
        @PrimaryKey(autoGenerate = true)
        @ColumnInfo(name = COL_ID)
        var id: Long = ID_UNSET,
        @ColumnInfo(name = "sync_remote") var syncRemote: Long = ID_UNSET,
        @ColumnInfo(name = COL_ACTION_TYPE) var actionType: FreshRssPendingActionType = FreshRssPendingActionType.SUBSCRIBE,
        @ColumnInfo(name = COL_FEED_URL) var feedUrl: URL = URL("http://"),
        @ColumnInfo(name = COL_FEED_TITLE_SYNC) var feedTitle: String = "",
        @ColumnInfo(name = COL_FEED_TAG_SYNC) var feedTag: String = "",
        @ColumnInfo(name = COL_CREATED_AT) var createdAt: Instant = Instant.EPOCH,
        @ColumnInfo(name = COL_ATTEMPT_COUNT) var attemptCount: Int = 0,
        @ColumnInfo(name = COL_LAST_ATTEMPT_AT) var lastAttemptAt: Instant? = null,
        @ColumnInfo(name = COL_LAST_ERROR) var lastError: String = "",
    ) {
        constructor() : this(id = ID_UNSET)
    }

enum class FreshRssPendingActionType {
    SUBSCRIBE,
    UNSUBSCRIBE,
    EDIT,
}
