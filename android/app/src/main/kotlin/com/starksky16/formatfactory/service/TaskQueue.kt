package com.starksky16.formatfactory.service

import com.antonkarpenko.ffmpegkit.FFmpegKit
import com.antonkarpenko.ffmpegkit.FFmpegSession
import com.antonkarpenko.ffmpegkit.FFmpegSessionCompleteCallback
import com.antonkarpenko.ffmpegkit.LogCallback
import com.antonkarpenko.ffmpegkit.ReturnCode
import com.antonkarpenko.ffmpegkit.StatisticsCallback
import com.starksky16.formatfactory.data.AppPrefs
import com.starksky16.formatfactory.data.HistoryRepository
import com.starksky16.formatfactory.data.StorageRepository
import com.starksky16.formatfactory.data.UnlockRepository
import com.starksky16.formatfactory.domain.ConvertTask
import com.starksky16.formatfactory.domain.FfmpegEngine
import com.starksky16.formatfactory.domain.SettingKey
import com.starksky16.formatfactory.domain.TaskStatus
import com.starksky16.formatfactory.domain.mergeUnlockResult
import com.starksky16.formatfactory.domain.resetForRetry
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/// 全局任务队列（原 Riverpod TaskQueue 的 Kotlin/StateFlow 版本）。
///
/// 职责：
///   1. 维护全部任务列表（StateFlow，Compose 侧 collectAsState 消费）
///   2. 按设置里的并行任务数同时执行多个任务（默认串行 1）
///   3. 把 FFmpeg 的进度统计换算成 0~1 的 progress 写回任务
///   4. 支持取消任务 / 清空队列 / 失败重试
class TaskQueue(
    private val appPrefs: AppPrefs,
    private val storage: StorageRepository,
    private val unlockRepository: UnlockRepository,
    private val history: HistoryRepository,
    private val notifier: ForegroundNotifier,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val _tasks = MutableStateFlow<List<ConvertTask>>(emptyList())
    val tasks: StateFlow<List<ConvertTask>> = _tasks.asStateFlow()

    private enum class ExecResult { SUCCESS, FAILED, CANCELED }

    /// 正在运行的任务数（不应超过并行上限）。由 [lock] 保护。
    private var active = 0
    private val lock = Any()

    /// 各运行中 FFmpeg 任务对应的会话（用于逐个取消）。
    private val sessions = mutableMapOf<String, FFmpegSession>()

    /// 已请求取消、但原生实现不支持中途取消的脱壳任务 id（完成时按取消处理）。
    private val cancelRequested = mutableSetOf<String>()

    /// 已经收尾过的任务 id（幂等保护；重试/删除时清除）。
    private val finishedIds = mutableSetOf<String>()

    /// 当前允许并行的任务数（来自设置）。
    private val maxConcurrent: Int
        get() = appPrefs.settings.value.concurrentTasks.coerceIn(1, 8)

    /// 通知进度节流：记录上次通知的整百分比。
    /// 按任务 id 存，避免并行任务之间互相覆盖阈值。
    private val lastNotifiedPct = mutableMapOf<String, Int>()

    /// [finishOnFail] 为 false（硬编试跑）失败时暂存的原因，回退软编时参考。
    /// 按任务 id 存，避免并行任务之间串错误信息。
    private val lastFailMessage = mutableMapOf<String, String>()

    /// 通知开关是否开启。
    private fun notifyEnabled(): Boolean = appPrefs.settings.value.notificationsEnabled

    /// 按 id 修改列表中某个任务（找不到就忽略）。
    private fun patch(id: String, change: (ConvertTask) -> ConvertTask) {
        _tasks.update { list ->
            val i = list.indexOfFirst { it.id == id }
            if (i < 0) {
                list
            } else {
                list.toMutableList().also { it[i] = change(it[i]) }
            }
        }
    }

    // ---------- 队列控制 ----------

    /// 把一批任务加入队列，并尝试启动下一个。
    fun enqueue(tasks: List<ConvertTask>) {
        if (tasks.isEmpty()) return
        _tasks.update { it + tasks }
        pump()
    }

    /// 调度：只要还有空闲“并行槽位”，就依次启动排队中的任务。
    private fun pump() {
        synchronized(lock) {
            while (active < maxConcurrent) {
                val queued = _tasks.value.firstOrNull { it.status == TaskStatus.QUEUED } ?: break
                // 必须在锁内先把状态改成 RUNNING 再异步启动：否则 scope.launch 尚未执行到
                // runTask 时，下一轮循环（或并发 pump）仍会把这个排队任务再启动一遍，
                // 导致同一任务被重复执行、同一输出文件被两个 FFmpeg 会话同时写。
                patch(queued.id) { it.copy(status = TaskStatus.RUNNING, progress = 0.0) }
                active++
                scope.launch { runTask(queued) }
            }
        }
    }

    private suspend fun runTask(task: ConvertTask) {
        // 后台通知：开启时启动前台服务并显示初始进度
        synchronized(lock) {
            lastNotifiedPct.remove(task.id)
            lastFailMessage.remove(task.id)
        }
        if (notifyEnabled()) {
            notifier.start()
            notifyTask(task, 0.0)
        }

        // 脱壳任务：走原生实现，不进 FFmpeg
        if (task.unlockFormat != null) {
            runUnlock(task)
            return
        }

        try {
            if (task.presetId == FfmpegEngine.COMPRESS_PRESET_ID) {
                runCompress(task)
            } else {
                val ok = execute(task, FfmpegEngine.buildCommand(task))
                if (ok == ExecResult.SUCCESS) saveToTarget(task)
            }
        } catch (e: Exception) {
            finish(task, message = "启动 FFmpeg 失败：$e")
        }
    }

    /// 压缩任务执行：默认 MediaCodec 硬编单遍（快 5~10×，体积精度略降）；
    /// 编码器不可用或硬编失败时自动回退软编两遍（精确命中目标体积）。
    ///
    /// 实际用的编码器写进任务参数摘要（videoEncoder），用户在任务列表可直接看到“硬件/软件”。
    private suspend fun runCompress(task: ConvertTask) {
        if (FfmpegEngine.hwEncoderAvailable()) {
            markEncoder(task, "h264_mediacodec（硬件）")
            val r = execute(
                task,
                FfmpegEngine.buildHardwareCompressCommand(task),
                finishOnFail = false, // 失败先不收尾，留给回退逻辑
            )
            if (r == ExecResult.SUCCESS) {
                saveToTarget(task)
                return
            }
            if (r == ExecResult.CANCELED) {
                finish(task, canceled = true)
                return
            }
            // 硬编失败 → 置回 running，用软编两遍重跑（失败原因记进 error 供排查）
            val failReason = synchronized(lock) { lastFailMessage[task.id] } ?: "未知原因"
            patch(task.id) {
                it.copy(
                    status = TaskStatus.RUNNING,
                    progress = 0.0,
                    error = "硬编失败，已自动回退软编：$failReason",
                )
            }
            markEncoder(task, "libx264（软件，硬编失败回退）")
            if (notifyEnabled()) notifyTask(task, 0.0)
        } else {
            markEncoder(task, "libx264（软件，设备未探测到硬编）")
        }
        val pass1 = execute(task, FfmpegEngine.buildCompressCommand(task, pass = 1))
        if (pass1 != ExecResult.SUCCESS) return // 失败/取消已在 execute 收尾
        val ok = execute(task, FfmpegEngine.buildCommand(task))
        if (ok == ExecResult.SUCCESS) saveToTarget(task)
    }

    /// 执行一条 FFmpeg 命令并等它结束。
    ///
    /// 默认 [finishOnFail] 为真：失败/取消当场 finish 收尾（推进队列），返回值只用于让调用方停止后续步骤。
    /// [finishOnFail] 为假（硬编试跑）：失败/取消不收尾、不推进队列，失败原因暂存 [lastFailMessage]。
    private suspend fun execute(
        task: ConvertTask,
        command: String,
        finishOnFail: Boolean = true,
    ): ExecResult {
        val done = CompletableDeferred<ExecResult>()
        var result = ExecResult.FAILED
        try {
            val complete = FFmpegSessionCompleteCallback { s ->
                try {
                    val rc = s.returnCode
                    when {
                        ReturnCode.isSuccess(rc) -> result = ExecResult.SUCCESS
                        ReturnCode.isCancel(rc) -> {
                            result = ExecResult.CANCELED
                            if (finishOnFail) finish(task, canceled = true)
                        }

                        else -> {
                            val stack = s.failStackTrace
                            val logs = tail(s)
                            var message = stack ?: logs ?: "FFmpeg 执行失败（返回码 $rc）"
                            // 全量日志落盘，失败卡片可查看完整输出
                            val logPath = dumpLogs(task, s)
                            if (logPath != null) message = "$message\n完整日志：$logPath"
                            if (finishOnFail) {
                                finish(task, message = message)
                            } else {
                                synchronized(lock) { lastFailMessage[task.id] = message }
                            }
                        }
                    }
                } finally {
                    if (!done.isCompleted) done.complete(result)
                }
            }
            val log = LogCallback { _ -> }
            val stats = StatisticsCallback { stat ->
                val durationMs = (task.inputDurationSeconds ?: 0.0) * 1000.0
                if (durationMs > 0) {
                    val p = (stat.time / durationMs).coerceIn(0.0, 1.0)
                    patch(task.id) { it.copy(progress = p) }
                    // 进度通知做节流：每 +2% 才刷新一次
                    if (notifyEnabled()) {
                        val pct = (p * 100).roundToInt()
                        val shouldNotify = synchronized(lock) {
                            val last = lastNotifiedPct[task.id] ?: -1
                            if (pct >= last + 2) {
                                lastNotifiedPct[task.id] = pct
                                true
                            } else {
                                false
                            }
                        }
                        if (shouldNotify) {
                            scope.launch { notifyTask(task, p) }
                        }
                    }
                }
            }
            val session = FFmpegKit.executeAsync(command, complete, log, stats)
            // 极快的任务可能在 executeAsync 返回前就已回调完成（complete 里 finish 会尝试
            // 清 sessions）；这里补登记后若已完成则立即清掉，避免残留已结束的会话。
            synchronized(lock) {
                if (!done.isCompleted) sessions[task.id] = session
            }
        } catch (e: Exception) {
            finish(task, message = "启动 FFmpeg 失败：$e")
            return ExecResult.FAILED
        }
        val r = done.await()
        synchronized(lock) { sessions.remove(task.id) }
        return r
    }

    /// 把实际使用的视频编码器写进任务参数摘要（summary 会显示）。
    private fun markEncoder(task: ConvertTask, label: String) {
        patch(task.id) { x ->
            x.copy(
                settings = x.settings.copy(
                    values = x.settings.values + (SettingKey.VIDEO_ENCODER to label)
                )
            )
        }
    }

    /// 把 FFmpeg 全量日志写到输出文件旁的 .log（失败排查用）。
    private fun dumpLogs(task: ConvertTask, s: FFmpegSession): String? {
        return try {
            val logs = s.getAllLogsAsString() ?: return null
            if (logs.trim().isEmpty()) return null
            val path = "${task.outputPath}.log"
            File(path).writeText(logs)
            path
        } catch (_: Exception) {
            null
        }
    }

    /// 执行“脱壳”任务：调用原生解锁实现得到原始音频，再走统一的“输出到目标”流程。
    private suspend fun runUnlock(task: ConvertTask) {
        try {
            val r = withContext(Dispatchers.IO) {
                unlockRepository.unlockMusic(
                    format = task.unlockFormat!!,
                    src = task.inputPath,
                    destDir = task.unlockDestDir ?: task.outputPath,
                )
            }

            // 把输出路径更新为解密后的真实文件。必须打“字段补丁”（以 state 里的
            // 实时对象为基底、保留其 running 状态），不能拿入口旧快照整体覆盖。
            patch(task.id) { t -> mergeUnlockResult(t, r.path) }
            // 若在脱壳过程中用户请求取消（原生不支持中途停），按“已取消”收尾。
            val shouldCancel = synchronized(lock) { cancelRequested.remove(task.id) }
            if (shouldCancel) {
                val canceled = _tasks.value.firstOrNull { it.id == task.id }
                if (canceled != null) finish(canceled, canceled = true)
                return
            }
            val done = _tasks.value.firstOrNull { it.id == task.id }
            if (done == null) {
                // 任务在解密期间被移除（运行中任务正常到不了这里），释放槽位即可
                synchronized(lock) { active = if (active > 0) active - 1 else 0 }
                return
            }
            if (notifyEnabled()) {
                scope.launch { notifyTask(done, 1.0) }
            }
            saveToTarget(done)
        } catch (e: Exception) {
            finish(task, message = "脱壳失败：${e.message ?: e.toString()}")
        }
    }

    /// 转换成功后把产物搬到用户可见位置：
    ///  - safTreeUri 非空：复制进用户自选的 SAF 目录
    ///  - mediaStoreDir 非空：导入系统“下载”目录（默认输出的无权限兜底）
    private suspend fun saveToTarget(task: ConvertTask) {
        val tree = task.safTreeUri
        val downloads = task.mediaStoreDir
        if (tree == null && downloads == null) {
            finish(task, succeeded = true)
            return
        }
        val fileName = fileNameOf(task.outputPath)
        val uri = withContext(Dispatchers.IO) {
            if (tree != null) {
                storage.copyToTree(treeUri = tree, fileName = fileName, srcPath = task.outputPath)
            } else {
                storage.copyToDownloads(relativeDir = downloads!!, fileName = fileName, srcPath = task.outputPath)
            }
        }
        if (uri == null) {
            finish(
                task,
                message = if (tree != null) {
                    "已转换完成，但写入所选目录失败（目录可能已失效或被删）。\n可重试，或在设置里把输出位置改回\"默认目录\"。"
                } else {
                    "已转换完成，但保存到系统\"下载\"目录失败（可能是空间不足或系统限制）。\n可重试，或在设置里把输出位置改成\"应用专属目录\"。"
                },
            )
            return
        }
        finish(task, succeeded = true)
    }

    /// 取路径最后一段作为文件名。
    private fun fileNameOf(path: String): String {
        val slash = path.lastIndexOf('/')
        val backslash = path.lastIndexOf('\\')
        return path.substring((if (slash > backslash) slash else backslash) + 1)
    }

    /// 更新一条通知内容。
    private suspend fun notifyTask(task: ConvertTask, p: Double) {
        val activeCount = _tasks.value.count { !it.status.isFinished }
        val title = if (activeCount > 1) "正在转换，剩余 $activeCount 个任务" else "正在转换…"
        val rawName = task.inputName
        val name = if (rawName.length > 30) "${rawName.substring(0, 30)}…" else rawName
        notifier.update(title = title, text = "$name ${(p * 100).roundToInt()}%")
    }

    /// 结束当前任务并调度下一个。
    private fun finish(
        task: ConvertTask,
        succeeded: Boolean = false,
        canceled: Boolean = false,
        message: String? = null,
    ) {
        synchronized(lock) {
            // 幂等保护：完成回调与调用方路径理论上可能对同一任务各收尾一次，
            // 重复收尾会把 active 多减一次并提前拉起下一个任务，这里直接忽略第二次。
            if (!finishedIds.add(task.id)) return
        }
        synchronized(lock) {
            active = if (active > 0) active - 1 else 0
            sessions.remove(task.id)
            cancelRequested.remove(task.id)
            lastNotifiedPct.remove(task.id)
            lastFailMessage.remove(task.id)
        }

        val status = when {
            canceled -> TaskStatus.CANCELED
            succeeded -> TaskStatus.SUCCEEDED
            else -> TaskStatus.FAILED
        }

        patch(task.id) { t ->
            t.copy(
                status = status,
                progress = if (succeeded) 1.0 else t.progress,
                error = message,
            )
        }

        // 任务已结束 → 写入转码历史
        scope.launch {
            val row = _tasks.value.firstOrNull { it.id == task.id }
            if (row != null) {
                try {
                    history.save(row)
                    history.refresh()
                } catch (_: Exception) {
                    // 历史写失败不阻塞主流程
                }
            }
        }

        // 失败/取消时清掉可能留下的半截输出文件；成功时清掉早前失败留下的日志文件
        if (!succeeded) {
            deleteOutput(task.outputPath)
        } else {
            deleteOutput("${task.outputPath}.log")
        }
        // 压缩任务无论成败都清掉两遍编码的 passlog 统计文件
        if (task.presetId == FfmpegEngine.COMPRESS_PRESET_ID) {
            deleteOutput(FfmpegEngine.passlogPath(task))
        }
        pump()
        // 队列已空：停止前台服务/通知
        if (notifyEnabled() && _tasks.value.none { !it.status.isFinished }) {
            scope.launch { notifier.stop() }
        }
    }

    private fun deleteOutput(path: String) {
        try {
            val f = File(path)
            if (f.exists()) f.delete()
        } catch (_: Exception) {
        }
    }

    private fun tail(s: FFmpegSession): String? {
        return try {
            val logs = s.getAllLogsAsString(2000) ?: return null
            val lines = logs.trim().split('\n')
            if (lines.size > 8) lines.subList(lines.size - 8, lines.size).joinToString("\n") else logs
        } catch (_: Exception) {
            null
        }
    }

    // ---------- 供界面调用的操作 ----------

    /// 取消一个任务：正在转码的立刻中断，排队的直接标记取消；
    /// 运行中的脱壳任务（原生不支持中途停）在完成后按已取消收尾。
    suspend fun cancel(id: String) {
        val task = _tasks.value.firstOrNull { it.id == id } ?: return
        when (task.status) {
            TaskStatus.QUEUED -> patch(id) { it.copy(status = TaskStatus.CANCELED) }
            TaskStatus.RUNNING -> {
                val session = synchronized(lock) { sessions[id] }
                if (session != null) {
                    FFmpegKit.cancel(session.sessionId) // 完成后会走到 finish(canceled = true)
                } else {
                    synchronized(lock) { cancelRequested.add(id) } // 脱壳任务：完成后转“已取消”
                }
            }
            else -> {}
        }
    }

    /// 取消所有排队任务（正在转码的也一并中断）。
    suspend fun cancelAll() {
        _tasks.value.filter { it.status == TaskStatus.QUEUED }.forEach { t ->
            patch(t.id) { x -> x.copy(status = TaskStatus.CANCELED) }
        }
        val snapshot = synchronized(lock) { sessions.values.toList() }
        for (s in snapshot) {
            try {
                FFmpegKit.cancel(s.sessionId)
            } catch (_: Exception) {
            }
        }
        _tasks.value.filter {
            it.status == TaskStatus.RUNNING && it.unlockFormat != null && !synchronized(lock) { sessions.containsKey(it.id) }
        }.forEach { t ->
            synchronized(lock) { cancelRequested.add(t.id) }
        }
    }

    /// 失败/取消的任务重试（重新排队，清空错误）；脱壳任务还原输出目录语义。
    fun retry(id: String) {
        synchronized(lock) { finishedIds.remove(id) }
        patch(id) { resetForRetry(it) }
        pump()
    }

    /// 从列表删除一个任务（仅供已完成/失败等“不会再跑”的任务使用）。
    fun remove(id: String) {
        synchronized(lock) { finishedIds.remove(id) }
        _tasks.update { list -> list.filter { it.id != id } }
    }

    /// 清空所有“已经结束”的任务。
    fun clearFinished() {
        synchronized(lock) {
            _tasks.value.filter { it.status.isFinished }.forEach { finishedIds.remove(it.id) }
        }
        _tasks.update { list -> list.filter { !it.status.isFinished } }
    }

    companion object {
        private val counter = AtomicInteger(0)

        /// 生成一个大概率不重复的任务 id。
        fun newId(): String = "t${System.currentTimeMillis()}${counter.getAndIncrement().toString().padStart(3, '0')}"
    }
}
