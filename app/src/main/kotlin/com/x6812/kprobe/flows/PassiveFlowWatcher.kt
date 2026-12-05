// app/src/main/kotlin/com/x6812/kprobe/flows/PassiveFlowWatcher.kt
package com.x6812.kprobe.flows

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.BufferedReader
import java.io.InputStreamReader

data class PassiveChecklistState(
    val cameraPreviewSeen: Boolean = false,
    val cameraAfSeen: Boolean = false,
    val cameraPhotoSeen: Boolean = false,
    val cameraVideoSeen: Boolean = false,
    val audioSpeakerSeen: Boolean = false,
    val audioEarpieceSeen: Boolean = false,
    val displayTouchSeen: Boolean = false,
    val wifiSeen: Boolean = false,
    val batteryThermalSeen: Boolean = false
) {
    val completedCount: Int
        get() = listOf(
            cameraPreviewSeen, cameraAfSeen, cameraPhotoSeen, cameraVideoSeen,
            audioSpeakerSeen, audioEarpieceSeen, displayTouchSeen, wifiSeen, batteryThermalSeen
        ).count { it }

    val totalCount: Int get() = 9
    val allSeen: Boolean get() = completedCount == totalCount
}

class PassiveFlowWatcher {
    private val _state = MutableStateFlow(PassiveChecklistState())
    val state: StateFlow<PassiveChecklistState> = _state

    private var watcherJob: Job? = null

    fun startWatching(scope: CoroutineScope) {
        if (watcherJob?.isActive == true) return
        watcherJob = scope.launch(Dispatchers.IO) {
            val proc = Runtime.getRuntime().exec(arrayOf("su", "-c", "logcat -v brief"))
            val reader = BufferedReader(InputStreamReader(proc.inputStream))
            while (isActive) {
                val line = reader.readLine() ?: break
                inspectLogLine(line)
            }
        }
    }

    fun stopWatching() {
        watcherJob?.cancel()
        watcherJob = null
    }

    private fun inspectLogLine(line: String) {
        var cur = _state.value
        when {
            line.contains("Camera2Client", true) || line.contains("configureStreams", true) ->
                cur = cur.copy(cameraPreviewSeen = true)
            line.contains("afState", true) || line.contains("AF_STATE_FOCUSED", true) || line.contains("3A_AF", true) ->
                cur = cur.copy(cameraAfSeen = true)
            line.contains("Jpeg", true) || line.contains("TEMPLATE_STILL_CAPTURE", true) ->
                cur = cur.copy(cameraPhotoSeen = true)
            line.contains("StagefrightRecorder", true) || line.contains("MPEG4Writer", true) ->
                cur = cur.copy(cameraVideoSeen = true)
            line.contains("DEVICE_OUT_SPEAKER", true) || line.contains("speaker_amp", true) ->
                cur = cur.copy(audioSpeakerSeen = true)
            line.contains("DEVICE_OUT_EARPIECE", true) || line.contains("receiver", true) ->
                cur = cur.copy(audioEarpieceSeen = true)
            line.contains("InputDispatcher", true) || line.contains("DisplayModeDirector", true) ->
                cur = cur.copy(displayTouchSeen = true)
            line.contains("WifiNl80211", true) || line.contains("wpa_supplicant", true) ->
                cur = cur.copy(wifiSeen = true)
            line.contains("BatteryStats", true) || line.contains("thermal", true) ->
                cur = cur.copy(batteryThermalSeen = true)
        }
        if (cur != _state.value) {
            _state.value = cur
        }
    }
}