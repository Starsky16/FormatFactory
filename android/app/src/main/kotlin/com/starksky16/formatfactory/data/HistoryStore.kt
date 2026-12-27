package com.starksky16.formatfactory.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction
import com.starksky16.formatfactory.domain.ConvertSettings
import com.starksky16.formatfactory.domain.ConvertTask
import com.starksky16.formatfactory.domain.HistoryEntry
import com.starksky16.formatfactory.domain.MediaKind
import com.starksky16.formatfactory.domain.SettingKey
import com.starksky16.formatfactory.domain.TaskStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject

/// 历史库表结构与旧 Flutter/sqflite 版完全一致（`history.db` / 表 `history`），
/// 便于直接沿用已安装用户的历史记录：
/// ```
/// id TEXT NOT NULL PRIMARY KEY, kind INTEGER NOT NULL, input_name TEXT NOT NULL,
/// input_path TEXT, preset_id TEXT, preset_name TEXT, settings_json TEXT,
/// output_path TEXT, status INTEGER NOT NULL, progress REAL,
/// created_at INTEGER, finished_at INTEGER, input_bytes INTEGER
/// ```
/// 说明：旧 sqflite 建表是 `id TEXT PRIMARY KEY`（notnull=0），与这里要求的 NOT NULL
/// 略有不同；[HistorySqliteOpenHelper.onOpen] 会在发现旧表时原地修复列约束，并保留数据。
class HistorySqliteOpenHelper(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE history(
              id TEXT NOT NULL PRIMARY KEY,
              kind INTEGER NOT NULL,
              input_name TEXT NOT NULL,
              input_path TEXT,
              preset_id TEXT,
              preset_name TEXT,
              settings_json TEXT,
              output_path TEXT,
              status INTEGER NOT NULL,
              progress REAL,
              created_at INTEGER,
              finished_at INTEGER,
              input_bytes INTEGER
            )
            """.trimIndent(),
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // v2 只新增了 input_bytes 列（旧版升级路径）；新库由 onCreate 直接建全。
        val columns = mutableSetOf<String>()
        db.rawQuery("PRAGMA table_info(history)", null).use { c ->
            val nameIdx = c.getColumnIndexOrThrow("name")
            while (c.moveToNext()) columns.add(c.getString(nameIdx))
        }
        if (!columns.contains("input_bytes")) {
            db.execSQL("ALTER TABLE history ADD COLUMN input_bytes INTEGER")
        }
    }

    override fun onOpen(db: SQLiteDatabase) {
        super.onOpen(db)
        repairLegacySchema(db)
    }

    /// 旧 Flutter 版建的 `history` 表 `id TEXT PRIMARY KEY` 可为 NULL，而本版本
    /// 按非空主键读写；检测 notnull=0 时原地重建（保留全部数据）。
    private fun repairLegacySchema(db: SQLiteDatabase) {
        try {
            var idNotNull = 1
            var hasTable = false
            db.rawQuery("PRAGMA table_info(history)", null).use { c ->
                val nameIdx = c.getColumnIndexOrThrow("name")
                val notNullIdx = c.getColumnIndexOrThrow("notnull")
                while (c.moveToNext()) {
                    if (c.getString(nameIdx) == "id") {
                        hasTable = true
                        idNotNull = c.getInt(notNullIdx)
                    }
                }
            }
            if (!hasTable || idNotNull != 0) return
            db.transaction {
                db.execSQL(
                    """
                    CREATE TABLE history_new(
                      id TEXT NOT NULL PRIMARY KEY,
                      kind INTEGER NOT NULL,
                      input_name TEXT NOT NULL,
                      input_path TEXT,
                      preset_id TEXT,
                      preset_name TEXT,
                      settings_json TEXT,
                      output_path TEXT,
                      status INTEGER NOT NULL,
                      progress REAL,
                      created_at INTEGER,
                      finished_at INTEGER,
                      input_bytes INTEGER
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    INSERT INTO history_new(
                      id, kind, input_name, input_path, preset_id, preset_name,
                      settings_json, output_path, status, progress,
                      created_at, finished_at, input_bytes
                    )
                    SELECT
                      COALESCE(id, ''), COALESCE(kind, 0), COALESCE(input_name, ''),
                      input_path, preset_id, preset_name, settings_json, output_path,
                      COALESCE(status, 3), progress, created_at, finished_at, input_bytes
                    FROM history
                    """.trimIndent(),
                )
                db.execSQL("DROP TABLE history")
                db.execSQL("ALTER TABLE history_new RENAME TO history")
            }
        } catch (_: Exception) {
            // 修复失败不阻塞启动；读写侧均会容错
        }
    }

    companion object {
        /// 与旧 sqflite 数据库同名（`databases/history.db`）。
        const val DB_NAME = "history.db"
        const val DB_VERSION = 2
    }
}

/// 转码历史持久化 + 内存列表（原 Dart 的 HistoryStore + HistoryNotifier）。
/// 每个任务结束时写入/更新一行；以任务 id 为主键，重试后覆盖同一条。
class HistoryRepository(private val helper: HistorySqliteOpenHelper) {

    /// 当前历史列表（按结束时间倒序），Compose 侧 collectAsState 消费。
    val entries = MutableStateFlow<List<HistoryEntry>>(emptyList())

    /// 重新从数据库加载（保存/删除后调用）。
    suspend fun refresh() {
        val list = withContext(Dispatchers.IO) { loadEntries() }
        if (list != null) entries.value = list
    }

    /// 在 IO 线程读全表；读失败返回 null（保留现有内存列表）。
    private fun loadEntries(): List<HistoryEntry>? {
        try {
            val list = mutableListOf<HistoryEntry>()
            helper.readableDatabase.rawQuery(
                "SELECT id, kind, input_name, input_path, preset_id, preset_name, " +
                    "settings_json, output_path, status, progress, created_at, finished_at, input_bytes " +
                    "FROM history ORDER BY finished_at DESC",
                null,
            ).use { c ->
                while (c.moveToNext()) {
                    list.add(
                        HistoryEntry(
                            taskId = c.getString(0) ?: "",
                            kind = MediaKind.entries.getOrElse(c.getInt(1)) { MediaKind.VIDEO },
                            inputName = c.getString(2) ?: "",
                            inputPath = if (c.isNull(3)) "" else c.getString(3),
                            presetId = if (c.isNull(4)) "" else c.getString(4),
                            presetName = if (c.isNull(5)) "" else c.getString(5),
                            settings = parseSettings(if (c.isNull(6)) "{}" else c.getString(6)),
                            outputPath = if (c.isNull(7)) "" else c.getString(7),
                            status = TaskStatus.entries.getOrElse(c.getInt(8)) { TaskStatus.FAILED },
                            createdAt = if (c.isNull(10)) 0L else c.getLong(10),
                            finishedAt = if (c.isNull(11)) 0L else c.getLong(11),
                            inputBytes = if (c.isNull(12)) null else c.getInt(12),
                        )
                    )
                }
            }
            return list
        } catch (_: Exception) {
            // 异常时保留现有内存列表，不让历史页/启动崩溃
            return null
        }
    }

    /// 保存一条任务记录（任务结束时调用）。
    suspend fun save(task: ConvertTask) {
        withContext(Dispatchers.IO) {
            try {
                val settings = JSONObject()
                for ((key, value) in task.settings.values) {
                    settings.put(key.jsonKey, value)
                }
                val values = ContentValues().apply {
                    put("id", task.id)
                    put("kind", task.kind.ordinal)
                    put("input_name", task.inputName)
                    put("input_path", task.inputPath)
                    put("preset_id", task.presetId)
                    put("preset_name", task.presetName)
                    put("settings_json", settings.toString())
                    put("output_path", task.outputPath)
                    put("status", task.status.ordinal)
                    put("progress", task.progress)
                    put("created_at", task.createdAt)
                    put("finished_at", System.currentTimeMillis())
                    if (task.inputBytes != null) put("input_bytes", task.inputBytes) else putNull("input_bytes")
                }
                helper.writableDatabase.insertWithOnConflict(
                    "history", null, values, SQLiteDatabase.CONFLICT_REPLACE,
                )
            } catch (_: Exception) {
                // 历史写失败不阻塞主流程
            }
        }
        refresh()
    }

    /// 删除一条历史并刷新列表。
    suspend fun remove(id: String) {
        withContext(Dispatchers.IO) {
            try {
                helper.writableDatabase.delete("history", "id = ?", arrayOf(id))
            } catch (_: Exception) {
            }
        }
        refresh()
    }

    /// 清空全部历史并刷新列表。
    suspend fun clearAll() {
        withContext(Dispatchers.IO) {
            try {
                helper.writableDatabase.delete("history", null, null)
            } catch (_: Exception) {
            }
        }
        refresh()
    }

    private fun parseSettings(jsonText: String): ConvertSettings {
        val values = mutableMapOf<SettingKey, String>()
        try {
            val json = JSONObject(jsonText)
            for (key in SettingKey.entries) {
                val v = json.opt(key.jsonKey)
                if (v is String) values[key] = v
            }
        } catch (_: Exception) {
            // 损坏的 settings_json 按空设置处理
        }
        return ConvertSettings(values)
    }
}
