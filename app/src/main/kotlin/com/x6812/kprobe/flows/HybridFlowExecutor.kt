package com.x6812.kprobe.flows

import com.x6812.kprobe.core.RootDaemonClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.BufferedReader
import java.io.InputStreamReader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Serializable
data class DmesgEventDto(
    val timestamp_us: Long,
    val level: Int,
    val subsystem_tag: String,
    val message: String
)

@Serializable
data class DaemonWindowResultDto(
    val dmesg_errors: List<DmesgEventDto> = emptyList(),
    val kernel_oops_detected: Boolean = false
)

@Serializable
data class FlowSignatureDto(
    val flow_id: String,
    val subsystem: String,
    val api_passed: Boolean,
    val primary_metric: Double,
    val metric_unit: String,
    val lower_is_better: Boolean,
    val hal_error_count: Int,
    val hal_crashed: Boolean,
    val dmesg_errors: List<DmesgEventDto>,
    val kernel_oops_detected: Boolean
)

data class GuidedProbeOutcome(
    val passed: Boolean,
    val primaryMetric: Double,
    val unit: String,
    val lowerIsBetter: Boolean
)

class HybridFlowExecutor(private val rootDaemon: RootDaemonClient) {

    private val json = Json { ignoreUnknownKeys = true }

    suspend fun executeFlow(
        flowId: String,
        subsystem: String,
        halProcessName: String,
        guidedBlock: suspend () -> GuidedProbeOutcome
    ): FlowSignatureDto = withContext(Dispatchers.IO) {
        rootDaemon.ensureDaemonRunning()

        // 1. Snapshot HAL PID before test & record exact window start timestamp for logcat -T
        val pidBefore = getProcessPid(halProcessName)
        val windowStartTs = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(Date())

        // 2. Open Rust Root Daemon /dev/kmsg capture window
        rootDaemon.startTestWindow(flowId)

        // 3. Execute the Guided Hardware API Test
        val outcome = runCatching { guidedBlock() }.getOrElse {
            GuidedProbeOutcome(
                passed = false,
                primaryMetric = 0.0,
                unit = "err",
                lowerIsBetter = false
            )
        }

        // 4. Close /dev/kmsg capture window & parse kernel errors
        val windowJson = rootDaemon.stopTestWindowJson()
        val kmsgResult = runCatching {
            json.decodeFromString<DaemonWindowResultDto>(windowJson)
        }.getOrDefault(DaemonWindowResultDto())

        // 5. Only mark HAL crashed if a running PID actually died/changed OR logcat crash buffer fired during this window
        val pidAfter = getProcessPid(halProcessName)
        val pidRespawned = pidBefore != null && pidBefore != pidAfter
        val crashBufferHit = hasFatalCrashSince(windowStartTs, halProcessName)
        val halCrashed = pidRespawned || crashBufferHit

        val halErrorCount = countHalLogcatErrorsSince(windowStartTs, halProcessName)

        FlowSignatureDto(
            flow_id = flowId,
            subsystem = subsystem,
            api_passed = outcome.passed,
            primary_metric = if (outcome.primaryMetric.isFinite()) outcome.primaryMetric else 0.0,
            metric_unit = outcome.unit,
            lower_is_better = outcome.lowerIsBetter,
            hal_error_count = halErrorCount,
            hal_crashed = halCrashed,
            dmesg_errors = kmsgResult.dmesg_errors,
            kernel_oops_detected = kmsgResult.kernel_oops_detected
        )
    }

    private fun getProcessPid(processName: String): String? {
        return runRootShell("pidof $processName").firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun hasFatalCrashSince(sinceTs: String, halTagHint: String): Boolean {
        val crashLines = runRootShell("logcat -d -b crash -t \"$sinceTs\"")
        return crashLines.any { line ->
            (line.contains("Fatal signal", ignoreCase = true) || line.contains("Process ", ignoreCase = true)) &&
                line.contains(halTagHint, ignoreCase = true)
        }
    }

    private fun countHalLogcatErrorsSince(sinceTs: String, halTagHint: String): Int {
        val lines = runRootShell("logcat -d -b main,system -t \"$sinceTs\" *:E")
        return lines.count { line ->
            line.contains(halTagHint, ignoreCase = true)
        }
    }

    private fun runRootShell(cmd: String): List<String> {
        return try {
            val proc = Runtime.getRuntime().exec(arrayOf("su", "-c", cmd))
            val lines = BufferedReader(InputStreamReader(proc.inputStream)).readLines()
            proc.waitFor()
            lines
        } catch (e: Exception) {
            emptyList()
        }
    }
}
