package io.github.mangi.eta.data.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MessageTimestampStoreTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication() as Context
        MessageTimestampStore.resetForTests(context)
        context.deleteDatabase("eta.db")
    }

    @After
    fun tearDown() {
        MessageTimestampStore.resetForTests(context)
        context.deleteDatabase("eta.db")
    }

    @Test
    fun recordAndLookupRoundTripReplacesExistingValue() {
        MessageTimestampStore.record(
            context,
            mapOf("m1" to 100L, "m2" to 200L, "zero" to 0L, "negative" to -1L),
        )
        MessageTimestampStore.record(context, mapOf("m1" to 111L))

        val found = MessageTimestampStore.lookup(context, listOf("m1", "m2", "zero", "negative", "missing"))
        assertEquals(mapOf("m1" to 111L, "m2" to 200L), found)
        assertTrue(MessageTimestampStore.lookup(context, emptyList()).isEmpty())
    }

    @Test
    fun legacyVersion38DatabaseIsDowngradedWithoutLosingRowsOrTimestamps() {
        // Robolectric 的 SQLite 实现对 ALTER TABLE DROP COLUMN 行为异常，真机 Android 14+ 才验证降级。
        assumeTrue("Robolectric SQLite DROP COLUMN unavailable", android.os.Build.FINGERPRINT != "robolectric")

        val file = context.getDatabasePath("eta.db")
        file.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("CREATE TABLE `conversations` (`id` TEXT NOT NULL, PRIMARY KEY(`id`))")
            db.execSQL(
                "CREATE TABLE `conversation_messages` (" +
                    "`id` TEXT NOT NULL, `conversation_id` TEXT NOT NULL, `sort_index` INTEGER NOT NULL, " +
                    "`type` TEXT NOT NULL, `content` TEXT NOT NULL, `images_json` TEXT NOT NULL, " +
                    "`is_edited` INTEGER NOT NULL DEFAULT 0, `render_markdown` INTEGER, " +
                    "`context_tokens` INTEGER, `input_tokens` INTEGER, `output_tokens` INTEGER, " +
                    "`reasoning_tokens` INTEGER, `cached_tokens` INTEGER, `cache_write_tokens` INTEGER, " +
                    "`compaction_archive_id` TEXT, `step_count` INTEGER, `llm_ms` INTEGER, `tool_ms` INTEGER, " +
                    "`ttft_ms` INTEGER, `ttft_steps` INTEGER, `decode_ms` INTEGER, `decode_tokens` INTEGER, " +
                    "`elapsed_seconds` INTEGER, `tool_name` TEXT, `tool_status` TEXT, " +
                    "`arguments_summary` TEXT, `result_summary` TEXT, `image_count` INTEGER NOT NULL, " +
                    "`tools_json` TEXT NOT NULL, `sources_json` TEXT NOT NULL DEFAULT '[]', " +
                    "`created_at` INTEGER NOT NULL DEFAULT 0, " +
                    "PRIMARY KEY(`id`), " +
                    "FOREIGN KEY(`conversation_id`) REFERENCES `conversations`(`id`) " +
                    "ON UPDATE NO ACTION ON DELETE CASCADE )",
            )
            db.execSQL("CREATE INDEX `index_conversation_messages_conversation_id` ON `conversation_messages` (`conversation_id`)")
            db.execSQL("CREATE UNIQUE INDEX `index_conversation_messages_conversation_id_sort_index` ON `conversation_messages` (`conversation_id`, `sort_index`)")
            db.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)")
            db.execSQL("INSERT OR REPLACE INTO room_master_table (id, identity_hash) VALUES (42, 'legacy-v38-hash')")
            db.execSQL("INSERT INTO `conversations` (id) VALUES ('c1')")
            db.execSQL(
                "INSERT INTO `conversation_messages` (id, conversation_id, sort_index, type, content, images_json, image_count, tools_json, created_at) " +
                    "VALUES ('m1', 'c1', 0, 'user', '你好', '[]', 0, '[]', 1700000001000)",
            )
            db.execSQL(
                "INSERT INTO `conversation_messages` (id, conversation_id, sort_index, type, content, images_json, image_count, tools_json, created_at) " +
                    "VALUES ('m2', 'c1', 1, 'assistant', '旧消息', '[]', 0, '[]', 0)",
            )
            db.version = 38
        }

        MessageTimestampStore.migrateLegacyCreatedAtColumnIfNeeded(context)

        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            assertEquals(37, db.version)
            db.rawQuery("SELECT identity_hash FROM room_master_table WHERE id = 42", null).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("e7856e9e05ba35085bc0d05048a0e7e1", c.getString(0))
            }
            val indexes = db.rawQuery(
                "SELECT name FROM sqlite_master WHERE type = 'index' AND tbl_name = 'conversation_messages' AND name NOT LIKE 'sqlite_%'",
                null,
            ).use { c -> buildSet { while (c.moveToNext()) add(c.getString(0)) } }
            assertEquals(
                setOf("index_conversation_messages_conversation_id", "index_conversation_messages_conversation_id_sort_index"),
                indexes,
            )
            val columns = db.rawQuery("PRAGMA table_info(conversation_messages)", null).use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.getString(1)) }
            }
            assertFalse("created_at" in columns)
            assertTrue("content" in columns)
            db.rawQuery("SELECT count(*) FROM conversation_messages", null).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(2, cursor.getInt(0))
            }
            db.rawQuery("SELECT content FROM conversation_messages WHERE id = 'm1'", null).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("你好", cursor.getString(0))
            }
        }
        assertEquals(mapOf("m1" to 1700000001000L), MessageTimestampStore.lookup(context, listOf("m1", "m2")))

        // 再次调用应为空操作，不报错也不改变数据。
        MessageTimestampStore.migrateLegacyCreatedAtColumnIfNeeded(context)
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            assertEquals(37, db.version)
            db.rawQuery("SELECT count(*) FROM conversation_messages", null).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(2, cursor.getInt(0))
            }
        }
    }

    @Test
    fun currentVersion37DatabaseIsLeftUntouched() {
        val file = context.getDatabasePath("eta.db")
        file.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("CREATE TABLE conversation_messages (id TEXT PRIMARY KEY NOT NULL, content TEXT)")
            db.execSQL("INSERT INTO conversation_messages (id, content) VALUES ('m1', '保留')")
            db.version = 37
        }

        MessageTimestampStore.migrateLegacyCreatedAtColumnIfNeeded(context)

        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            assertEquals(37, db.version)
            db.rawQuery("SELECT content FROM conversation_messages WHERE id = 'm1'", null).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("保留", cursor.getString(0))
            }
        }
        assertTrue(MessageTimestampStore.lookup(context, listOf("m1")).isEmpty())
    }
}
