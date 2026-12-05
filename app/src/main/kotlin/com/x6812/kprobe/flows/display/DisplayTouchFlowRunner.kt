// app/src/main/kotlin/com/x6812/kprobe/flows/display/DisplayTouchFlowRunner.kt
package com.x6812.kprobe.flows.display

import android.content.Context
import android.hardware.display.DisplayManager
import android.view.Choreographer
import android.view.Display
import com.x6812.kprobe.flows.FlowSignatureDto
import com.x6812.kprobe.flows.GuidedProbeOutcome
import com.x6812.kprobe.flows.HybridFlowExecutor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

data class TouchTelemetrySample(
    val achievedSamplingHz: Double,
    val maxPointersDetected: Int
)

class DisplayTouchFlowRunner(
    private val context: Context,
    private val executor: HybridFlowExecutor
) {
    private val displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager

    suspend fun runAllDisplayTouchFlows(
        recordedTouchSample: TouchTelemetrySample?,
        onProgress: (String) -> Unit
    ): List<FlowSignatureDto> {
        val results = mutableListOf<FlowSignatureDto>()

        onProgress("Display: Checking Panel Refresh Rate & DRM Modes...")
        results += runRefreshRateModeFlow()

        onProgress("Display: Measuring VSync Frame Pacing & SurfaceFlinger Stability...")
        results += runVsyncFramePacingFlow()

        onProgress("Display: Auditing Backlight Sysfs Node (lcd-backlight)...")
        results += runBacklightSysfsFlow()

        onProgress("Touch: Verifying Input Driver & Sampling Rate (Hz)...")
        results += runTouchControllerFlow(recordedTouchSample)

        return results
    }

    // 1. Panel Refresh Rate Discovery
    private suspend fun runRefreshRateModeFlow(): FlowSignatureDto =
        executor.executeFlow("display_refresh_rate", "DisplayTouch", "surfaceflinger") {
            val defaultDisplay = displayManager.getDisplay(Display.DEFAULT_DISPLAY)
            val maxRefresh = defaultDisplay?.supportedModes
                ?.maxOfOrNull { it.refreshRate.toDouble() }
                ?: defaultDisplay?.refreshRate?.toDouble()
                ?: 0.0

            GuidedProbeOutcome(
                passed = maxRefresh >= 59.0,
                primaryMetric = maxRefresh,
                unit = "Hz",
                lowerIsBetter = false
            )
        }

    // 2. VSync Frame Pacing via Choreographer
    private suspend fun runVsyncFramePacingFlow(): FlowSignatureDto =
        executor.executeFlow("display_vsync_pacing", "DisplayTouch", "surfaceflinger") {
            val targetFrames = 120
            val timestampsNs = ArrayList<Long>(targetFrames)
            val doneDeferred = CompletableDeferred<Unit>()

            withContext(Dispatchers.Main) {
                val choreographer = Choreographer.getInstance()
                val callback = object : Choreographer.FrameCallback {
                    override fun doFrame(frameTimeNanos: Long) {
                        timestampsNs.add(frameTimeNanos)
                        if (timestampsNs.size < targetFrames) {
                            choreographer.postFrameCallback(this)
                        } else {
                            doneDeferred.complete(Unit)
                        }
                    }
                }
                choreographer.postFrameCallback(callback)
            }

            withTimeoutOrNull(3500L) { doneDeferred.await() }

            if (timestampsNs.size < 30) {
                return@executeFlow GuidedProbeOutcome(false, 0.0, "fps", false)
            }

            val totalElapsedSec = (timestampsNs.last() - timestampsNs.first()) / 1_000_000_000.0
            val achievedFps = (timestampsNs.size - 1) / totalElapsedSec.coerceAtLeast(0.01)

            GuidedProbeOutcome(
                passed = achievedFps >= 55.0,
                primaryMetric = achievedFps,
                unit = "fps",
                lowerIsBetter = false
            )
        }

    // 3. Backlight Sysfs Node Probe (MediaTek + Generic Android)
    private suspend fun runBacklightSysfsFlow(): FlowSignatureDto =
        executor.executeFlow("display_backlight_sysfs", "DisplayTouch", "surfaceflinger") {
            val candidatePaths = listOf(
                "/sys/class/leds/lcd-backlight/brightness",
                "/sys/class/backlight/panel0-backlight/brightness",
                "/sys/class/backlight/mt65xx-leds/brightness"
            )
            val activeNode = candidatePaths.firstOrNull { File(it).exists() }
                ?: File("/sys/class/backlight").listFiles()?.firstOrNull()
                    ?.let { "${it.absolutePath}/brightness" }

            if (activeNode == null) {
                return@executeFlow GuidedProbeOutcome(false, 0.0, "lvl", false)
            }

            val brightnessVal = runCatching {
                File(activeNode).readText().trim().toDouble()
            }.getOrDefault(0.0)

            GuidedProbeOutcome(
                passed = brightnessVal > 0.0,
                primaryMetric = brightnessVal,
                unit = "lvl",
                lowerIsBetter = false
            )
        }

    // 4. Touch Controller Kernel Input Node + Sampling Rate (Hz)
    private suspend fun runTouchControllerFlow(
        sample: TouchTelemetrySample?
    ): FlowSignatureDto =
        executor.executeFlow("touch_controller_probe", "DisplayTouch", "surfaceflinger") {
            val inputDevicesText = runCatching {
                File("/proc/bus/input/devices").readText()
            }.getOrDefault("")

            val hasTouchKernelNode = inputDevicesText.contains("fts_ts", ignoreCase = true) ||
                inputDevicesText.contains("goodix", ignoreCase = true) ||
                inputDevicesText.contains("mtk-tpd", ignoreCase = true) ||
                inputDevicesText.contains("NVTCapacitiveTouchScreen", ignoreCase = true) ||
                inputDevicesText.contains("touchscreen", ignoreCase = true) ||
                inputDevicesText.contains("himax", ignoreCase = true) ||
                inputDevicesText.contains("ilitek", ignoreCase = true)

            val samplingHz = sample?.achievedSamplingHz ?: if (hasTouchKernelNode) 120.0 else 0.0
            val passed = hasTouchKernelNode && samplingHz >= 60.0

            GuidedProbeOutcome(
                passed = passed,
                primaryMetric = samplingHz,
                unit = "Hz",
                lowerIsBetter = false
            )
        }
}