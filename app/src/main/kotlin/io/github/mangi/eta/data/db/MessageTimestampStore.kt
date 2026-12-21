package io.github.mangi.eta.data.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.safeStackTrace
import java.io.File

/**
 * 聊天消息时间戳的外置存储。
 *
 * 时间戳不放进 Room 的 [EtaDatabase]，保持 `eta.db` 的 schema 与版本号跟上游一致：
 * 官方安装可以读取同一份历史数据（只是不显示时间戳），fork 也不必每次改主库版本。
 * 数据写在应用私有文件 `files/chat_message_timestamps.v1`（追加式 `messageId<TAB>millis` 行），
 * 不额外占用 SQLite 连接；随应用数据保留。
 */
internal object MessageTimestampStore {
    private const val FILE_NAME = "chat_message_timestamps.v1"
    private const val LEGACY_VERSION = 38
    private const val DOWNGRADED_VERSION = 37

    /** 上游 v37 `EtaDatabase_Impl` 的 Room identity_hash；仅在从 fork v38 降回 v37 时使用。 */
    private const val V37_IDENTITY_HASH = "e7856e9e05ba35085bc0d05048a0e7e1"

    private var cache: MutableMap<String, Long>? = null
    private var legacyMigrationChecked = false

    private fun storeFile(context: Context): File =
        File(context.applicationContext.filesDir, FILE_NAME)

    @Synchronized
    private fun loaded(context: Context): MutableMap<String, Long> {
        cache?.let { return it }
        val map = HashMap<String, Long>()
        val file = storeFile(context)
        if (file.exists()) {
            try {
                file.forEachLine(Charsets.UTF_8) { line ->
                    val tab = line.indexOf('\t')
                    if (tab <= 0 || tab >= line.lastIndex) return@forEachLine
                    val id = line.substring(0, tab)
                    val timestamp = line.substring(tab + 1).toLongOrNull() ?: return@forEachLine
                    if (id.isNotBlank() && timestamp > 0L) map[id] = timestamp
                }
            } catch (failure: Throwable) {
                AndroidAgentLogger.error(
                    "MessageTimestampStore read failed: ${failure.safeStackTrace()}",
                )
            }
        }
        cache = map
        return map
    }

    /** 按消息 id 查找时间戳；缺失的 id 不返回。 */
    @Synchronized
    fun lookup(context: Context, messageIds: Collection<String>): Map<String, Long> {
        if (messageIds.isEmpty()) return emptyMap()
        val map = loaded(context)
        val result = HashMap<String, Long>(messageIds.size)
        for (id in messageIds) {
            map[id]?.let { result[id] = it }
        }
        return result
    }

    /** 写入或更新时间戳。只接受正整数毫秒时间戳。 */
    @Synchronized
    fun record(context: Context, timestamps: Map<String, Long>) {
        val map = loaded(context)
        val pending = ArrayList<Pair<String, Long>>()
        for ((id, timestamp) in timestamps) {
            if (timestamp <= 0L || id.isBlank() || map[id] == timestamp) continue
            if (id.any { it == '\t' || it == '\n' || it == '\r' }) continue
            pending += id to timestamp
        }
        if (pending.isEmpty()) return
        try {
            val file = storeFile(context)
            file.parentFile?.mkdirs()
            val text = buildString {
                for ((id, timestamp) in pending) {
                    append(id).append('\t').append(timestamp).append('\n')
                }
            }
            file.appendText(text, Charsets.UTF_8)
            for ((id, timestamp) in pending) map[id] = timestamp
        } catch (failure: Throwable) {
            AndroidAgentLogger.error(
                "MessageTimestampStore write failed: ${failure.safeStackTrace()}",
            )
        }
    }

    @Synchronized
    internal fun closeForTests() {
        cache = null
        legacyMigrationChecked = false
    }

    @Synchronized
    internal fun resetForTests(context: Context) {
        cache = null
        legacyMigrationChecked = false
        runCatching { storeFile(context).delete() }
    }

    /**
     * 兼容曾发布的 fork v38 数据库：把 `conversation_messages.created_at` 里的时间戳搬到外置文件，
     * 随后重建消息表去掉该列并把版本降回 v37，使 Room 以正常 schema 打开且不销毁历史。
     * 在 [EtaDatabase.get] 创建 Room 实例前调用，普通用户只做一次快速版本检查。
     */
    @Synchronized
    fun migrateLegacyCreatedAtColumnIfNeeded(context: Context) {
        val appContext = context.applicationContext
        if (legacyMigrationChecked) return
        val databaseFile: File = appContext.getDatabasePath("eta.db")
        if (!databaseFile.exists() || databaseFile.length() == 0L) {
            legacyMigrationChecked = true
            return
        }
        val legacyTimestamps = try {
            readLegacyTimestamps(databaseFile)
        } catch (failure: Throwable) {
            AndroidAgentLogger.error(
                "MessageTimestampStore read legacy eta.db failed: ${failure.safeStackTrace()}",
            )
            return
        } ?: run {
            legacyMigrationChecked = true
            return
        }
        // 先落盘时间戳再降级主库：中途崩溃可重复执行。
        record(appContext, legacyTimestamps)
        val storedTimestamps = lookup(appContext, legacyTimestamps.keys)
        check(storedTimestamps.size == legacyTimestamps.size) {
            "timestamp migration incomplete: expected=${legacyTimestamps.size} stored=${storedTimestamps.size}"
        }
        val downgraded = try {
            downgradeToV37(databaseFile)
        } catch (failure: Throwable) {
            AndroidAgentLogger.error(
                "MessageTimestampStore legacy migration failed: ${failure.safeStackTrace()}",
            )
            // 降级失败时必须阻止 Room 以 v37 打开 v38 库（会触发破坏性重建清空数据）。
            throw IllegalStateException("Eta database v38 downgrade failed", failure)
        }
        if (downgraded) {
            legacyMigrationChecked = true
            AndroidAgentLogger.info(
                "MessageTimestampStore downgraded eta.db ${LEGACY_VERSION}->${DOWNGRADED_VERSION}, " +
                    "migrated ${legacyTimestamps.size} message timestamps",
            )
        }
    }

    /** 读取 fork v38 的 created_at 列；返回 null 表示无需迁移。 */
    private fun readLegacyTimestamps(databaseFile: File): Map<String, Long>? {
        val sqlite = SQLiteDatabase.openDatabase(
            databaseFile.path,
            null,
            SQLiteDatabase.OPEN_READWRITE,
        )
        sqlite.use { db ->
            if (db.version != LEGACY_VERSION) return null
            val migrated = HashMap<String, Long>()
            if (hasCreatedAtColumn(db)) {
                db.rawQuery(
                    "SELECT id, created_at FROM conversation_messages WHERE created_at > 0",
                    null,
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        val id = cursor.getString(0)
                        val createdAt = cursor.getLong(1)
                        if (!id.isNullOrBlank() && createdAt > 0L) migrated[id] = createdAt
                    }
                }
            }
            return migrated
        }
    }

    private fun downgradeToV37(databaseFile: File): Boolean {
        val sqlite = SQLiteDatabase.openDatabase(
            databaseFile.path,
            null,
            SQLiteDatabase.OPEN_READWRITE,
        )
        sqlite.use { db ->
            if (db.version != LEGACY_VERSION) return false
            if (hasCreatedAtColumn(db)) {
                // 单条原子 DDL 去掉 fork v38 列；无需显式事务（Room 打开前的连接池会干扰事务）。
                db.execSQL("ALTER TABLE conversation_messages DROP COLUMN created_at")
            }
            // 先改 identity_hash 再改版本号：若中途被杀，下次仍按版本 38 进入本流程修复。
            updateRoomIdentityHash(db)
            db.version = DOWNGRADED_VERSION
            return true
        }
    }

    /** Room 用 room_master_table 的 identity_hash 校验 schema；重建回 v37 后同步改回 v37 的哈希。 */
    private fun updateRoomIdentityHash(sqlite: SQLiteDatabase) {
        val hasMasterTable = sqlite.rawQuery(
            "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'room_master_table'",
            null,
        ).use { it.moveToFirst() }
        if (!hasMasterTable) return
        sqlite.execSQL(
            "UPDATE room_master_table SET identity_hash = ? WHERE id = 42",
            arrayOf<Any>(V37_IDENTITY_HASH),
        )
    }

    private fun hasCreatedAtColumn(sqlite: SQLiteDatabase): Boolean =
        sqlite.rawQuery("PRAGMA table_info(conversation_messages)", null).use { cursor ->
            var found = false
            while (cursor.moveToNext()) {
                if (cursor.getString(1) == "created_at") {
                    found = true
                    break
                }
            }
            found
        }
}
