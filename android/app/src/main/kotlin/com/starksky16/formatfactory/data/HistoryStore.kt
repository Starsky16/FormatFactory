package com.starksky16.formatfactory.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import com.starksky16.formatfactory.domain.ConvertSettings
import com.starksky16.formatfactory.domain.ConvertTask
import com.starksky16.formatfactory.domain.HistoryEntry
import com.starksky16.formatfactory.domain.MediaKind
import com.starksky16.formatfactory.domain.SettingKey
import com.starksky16.formatfactory.domain.TaskStatus
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

/// 一条转码历史（Room 实体，对应旧 sqflite 的 `history` 表）。
///
/// 字段顺序 / 列名 / 类型严格对齐 lib/services/history_store.dart 的建表 SQL，
/// 以便沿用旧数据库文件：
/// ```
/// id TEXT PRIMARY KEY, kind INTEGER NOT NULL, input_name TEXT NOT NULL,
/// input_path TEXT, preset_id TEXT, preset_name TEXT, settings_json TEXT,
/// output_path TEXT, status INTEGER NOT NULL, progress REAL,
/// created_at INTEGER, finished_at INTEGER, input_bytes INTEGER
/// ```
///
/// 兼容性提醒：旧 sqflite 库没有 Room 的 `room_master_table`/identity_hash，
/// 且 `id TEXT PRIMARY KEY` 在 SQLite 里可为 NULL，而 Room 对非空 Kotlin `String`
/// 主键生成的 schema 是 `TEXT NOT NULL`。直接由 Room 打开旧库会在 schema 校验
/// （validateMigration / checkIdentity）处失败；[AppDatabase.create] 会先调用
/// [repairLegacyHistorySchema] 把旧 `history` 表重建为 Room 兼容定义（保留数据），
/// 因此正常情况下旧历史记录可以继续读取。
@Entity(tableName = "history")
data class HistoryRecord(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "kind")
    val kind: Int,
    @ColumnInfo(name = "input_name")
    val inputName: String,
    @ColumnInfo(name = "input_path")
    val inputPath: String?,
    @ColumnInfo(name = "preset_id")
    val presetId: String?,
    @ColumnInfo(name = "preset_name")
    val presetName: String?,
    @ColumnInfo(name = "settings_json")
    val settingsJson: String?,
    @ColumnInfo(name = "output_path")
    val outputPath: String?,
    @ColumnInfo(name = "status")
    val status: Int,
    @ColumnInfo(name = "progress")
    val progress: Double?,
    @ColumnInfo(name = "created_at")
    val createdAt: Long?,
    @ColumnInfo(name = "finished_at")
    val finishedAt: Long?,
    @ColumnInfo(name = "input_bytes")
    val inputBytes: Int?,
)

@Dao
interface HistoryDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(record: HistoryRecord)

    /// 全部历史（按结束时间倒序）。
    @Query("SELECT * FROM history ORDER BY finished_at DESC")
    suspend fun all(): List<HistoryRecord>

    @Query("DELETE FROM history WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM history")
    suspend fun deleteAll()
}

@Database(entities = [HistoryRecord::class], version = 2, exportSchema = false)
abstract class AppDatabase : RoomDatabase() {
    abstract fun historyDao(): HistoryDao

    companion object {
        /// 与旧 sqflite 数据库同名（`databases/history.db`）。
        const val DB_NAME = "history.db"

        /// 创建数据库实例：先修复旧 sqflite 库的 schema，再交给 Room 打开。
        fun create(context: Context): AppDatabase {
            val app = context.applicationContext
            repairLegacyHistorySchema(app)
            return Room.databaseBuilder(
                context.applicationContext,
                AppDatabase::class.java,
                DB_NAME,
            ).fallbackToDestructiveMigration(false).build()
        }

        /// 旧 Flutter 版建的 `history` 表是 `id TEXT PRIMARY KEY`（notnull=0），
        /// 与 Room 对非空主键要求的 `id TEXT NOT NULL PRIMARY KEY` 不同；
        /// 且旧库没有 room_master_table。这里在 Room 打开前检测并原地重建表，
        /// 保留全部历史数据；任何异常都吞掉（不阻塞启动，Repository 侧也会容错）。
        private fun repairLegacyHistorySchema(context: Context) {
            try {
                val file = context.getDatabasePath(DB_NAME)
                if (!file.exists()) return
                val db = SQLiteDatabase.openDatabase(
                    file.path,
                    null,
                    SQLiteDatabase.OPEN_READWRITE,
                )
                db.use { d ->
                    val tableExists = d.rawQuery(
                        "SELECT name FROM sqlite_master WHERE type='table' AND name='history'",
                        null,
                    ).use { c -> c.moveToFirst() }
                    if (!tableExists) return

                    val columns = mutableMapOf<String, Int>()
                    d.rawQuery("PRAGMA table_info(history)", null).use { c ->
                        val nameIdx = c.getColumnIndexOrThrow("name")
                        val notNullIdx = c.getColumnIndexOrThrow("notnull")
                        while (c.moveToNext()) {
                            columns[c.getString(nameIdx)] = c.getInt(notNullIdx)
                        }
                    }
                    val expected = listOf(
                        "id", "kind", "input_name", "input_path", "preset_id", "preset_name",
                        "settings_json", "output_path", "status", "progress",
                        "created_at", "finished_at", "input_bytes",
                    )
                    if (expected.any { !columns.containsKey(it) }) return
                    val needsRebuild = columns["id"] == 0
                    if (needsRebuild) {
                        d.beginTransaction()
                        try {
                            d.execSQL(
                                """
                                CREATE TABLE history_new (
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
                            d.execSQL(
                                """
                                INSERT INTO history_new (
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
                            d.execSQL("DROP TABLE history")
                            d.execSQL("ALTER TABLE history_new RENAME TO history")
                            d.setTransactionSuccessful()
                        } finally {
                            d.endTransaction()
                        }
                    }
                    // 旧 sqflite 库 user_version=2；若异常值则对齐到 Room 的版本号
                    if (d.version != 2) d.version = 2
                }
            } catch (_: Exception) {
                // 修复失败不阻塞启动；HistoryRepository 的读写均做了容错
            }
        }
    }
}

/// 转码历史持久化 + 内存列表（原 Dart 的 HistoryStore + HistoryNotifier）。
/// 每个任务结束时写入/更新一行；以任务 id 为主键，重试后覆盖同一条。
class HistoryRepository(private val dao: HistoryDao) {

    /// 当前历史列表（按结束时间倒序），Compose 侧 collectAsState 消费。
    val entries = MutableStateFlow<List<HistoryEntry>>(emptyList())

    /// 重新从数据库加载（保存/删除后调用）。
    suspend fun refresh() {
        try {
            entries.value = dao.all().map { toEntry(it) }
        } catch (_: Exception) {
            // 旧库 schema 异常等情况下保留现有内存列表，不让历史页/启动崩溃
        }
    }

    /// 保存一条任务记录（任务结束时调用）。
    suspend fun save(task: ConvertTask) {
        val settings = JSONObject()
        for ((key, value) in task.settings.values) {
            settings.put(key.jsonKey, value)
        }
        val record = HistoryRecord(
            id = task.id,
            kind = task.kind.ordinal,
            inputName = task.inputName,
            inputPath = task.inputPath,
            presetId = task.presetId,
            presetName = task.presetName,
            settingsJson = settings.toString(),
            outputPath = task.outputPath,
            status = task.status.ordinal,
            progress = task.progress,
            createdAt = task.createdAt,
            finishedAt = System.currentTimeMillis(),
            inputBytes = task.inputBytes,
        )
        try {
            dao.upsert(record)
            refresh()
        } catch (_: Exception) {
            // 历史写失败不阻塞主流程
        }
    }

    /// 删除一条历史并刷新列表。
    suspend fun remove(id: String) {
        try {
            dao.deleteById(id)
            refresh()
        } catch (_: Exception) {
        }
    }

    /// 清空全部历史并刷新列表。
    suspend fun clearAll() {
        try {
            dao.deleteAll()
            refresh()
        } catch (_: Exception) {
        }
    }

    /// HistoryRecord -> HistoryEntry，空字段兜底与 Dart HistoryEntry.fromRow 一致。
    private fun toEntry(record: HistoryRecord): HistoryEntry {
        val values = mutableMapOf<SettingKey, String>()
        try {
            val json = JSONObject(record.settingsJson ?: "{}")
            for (key in SettingKey.entries) {
                val v = json.opt(key.jsonKey)
                if (v is String) values[key] = v
            }
        } catch (_: Exception) {
            // 损坏的 settings_json 按空设置处理（不影响历史条目展示）
        }
        // kind / status 越界时兜底：类别用 VIDEO，状态用 FAILED（历史表只记录已结束任务）
        val kind = MediaKind.entries.getOrElse(record.kind) { MediaKind.VIDEO }
        val status = TaskStatus.entries.getOrElse(record.status) { TaskStatus.FAILED }
        return HistoryEntry(
            taskId = record.id,
            kind = kind,
            inputName = record.inputName,
            inputPath = record.inputPath ?: "",
            presetId = record.presetId ?: "",
            presetName = record.presetName ?: "",
            settings = ConvertSettings(values),
            outputPath = record.outputPath ?: "",
            status = status,
            createdAt = record.createdAt ?: 0L,
            finishedAt = record.finishedAt ?: 0L,
            inputBytes = record.inputBytes,
        )
    }
}
