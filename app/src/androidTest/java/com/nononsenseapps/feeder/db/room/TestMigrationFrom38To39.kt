package com.nononsenseapps.feeder.db.room

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.nononsenseapps.feeder.FeederApplication
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.kodein.di.DI
import org.kodein.di.DIAware
import org.kodein.di.android.closestDI
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(AndroidJUnit4::class)
@LargeTest
class TestMigrationFrom38To39 : DIAware {
    private val dbName = "testDb"
    private val feederApplication: FeederApplication = ApplicationProvider.getApplicationContext()
    override val di: DI by closestDI(feederApplication)

    @Rule
    @JvmField
    val testHelper: MigrationTestHelper =
        MigrationTestHelper(
            InstrumentationRegistry.getInstrumentation(),
            AppDatabase::class.java,
            emptyList(),
            FrameworkSQLiteOpenHelperFactory(),
        )

    @Test
    fun migrate() {
        val oldDb = testHelper.createDatabase(dbName, FROM_VERSION)
        oldDb.execSQL(
            """
            INSERT INTO feeds(
                id, title, custom_title, url, tag, notify, image_url, last_sync, response_hash,
                fulltext_by_default, open_articles_with, alternate_id, currently_syncing,
                when_modified, site_fetched, skip_duplicates, retry_after, summarize_on_open
            )
            VALUES(
                1, 'Feed', '', 'https://example.com/feed.xml', '', 0, NULL, 0, 0,
                0, '', 0, 0, 0, 0, 0, 0, 0
            )
            """.trimIndent(),
        )
        oldDb.execSQL(
            """
            INSERT INTO feed_items(
                id, guid, title, plain_title, plain_snippet, image_url, image_from_body,
                enclosure_link, enclosure_type, author, pub_date, link, unread, notified,
                feed_id, first_synced_time, primary_sort_time, pinned, bookmarked,
                fulltext_downloaded, read_time, word_count, word_count_full, block_time
            )
            VALUES(
                1, 'guid-1', 'Title', 'Title', 'Snippet', NULL, 0,
                NULL, NULL, NULL, NULL, NULL, 1, 0,
                1, 0, 0, 0, 0,
                0, NULL, 0, 0, NULL
            )
            """.trimIndent(),
        )
        oldDb.execSQL(
            """
            INSERT INTO sync_remote(
                id, url, sync_chain_id, latest_message_timestamp, device_id, device_name,
                secret_key, last_feeds_remote_hash
            )
            VALUES(
                1, 'https://feeder-sync.nononsenseapps.com', 'chain-id', 123, 9, 'Pixel',
                'secret', 42
            )
            """.trimIndent(),
        )
        oldDb.close()

        val db =
            testHelper.runMigrationsAndValidate(
                dbName,
                TO_VERSION,
                true,
                MigrationFrom38To39(di),
            )

        db
            .query(
                """
                SELECT backend, freshrss_username, freshrss_api_password, freshrss_last_item_timestamp
                FROM sync_remote
                WHERE id = 1
                """.trimIndent(),
            ).use {
                assertTrue(it.moveToFirst())
                assertEquals("FEEDER", it.getString(0))
                assertEquals("", it.getString(1))
                assertEquals("", it.getString(2))
                assertEquals(0L, it.getLong(3))
            }

        db.execSQL(
            """
            INSERT INTO fresh_rss_pending_action(
                sync_remote, action_type, feed_url, feed_title_sync, feed_tag_sync,
                created_at, attempt_count, last_error
            )
            VALUES(1, 'SUBSCRIBE', 'https://example.com/feed.xml', 'Feed', 'Tech', 1, 0, '')
            """.trimIndent(),
        )
        db.execSQL(
            """
            INSERT INTO fresh_rss_item_state(
                sync_remote, feed_item, read_synced, bookmarked_synced
            )
            VALUES(1, 1, 1, 0)
            """.trimIndent(),
        )

        db.query("SELECT COUNT(*) FROM fresh_rss_pending_action").use {
            assertTrue(it.moveToFirst())
            assertEquals(1, it.getInt(0))
        }

        db.query("SELECT COUNT(*) FROM fresh_rss_item_state").use {
            assertTrue(it.moveToFirst())
            assertEquals(1, it.getInt(0))
        }
    }

    companion object {
        private const val FROM_VERSION = 38
        private const val TO_VERSION = 39
    }
}
