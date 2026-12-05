// app/src/main/kotlin/com/x6812/kprobe/flows/display/TouchSamplerCard.kt
package com.x6812.kprobe.flows.display

import android.view.MotionEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun TouchSamplerCard(
    onSampleCaptured: (TouchTelemetrySample) -> Unit
) {
    var liveHz by remember { mutableDoubleStateOf(0.0) }
    var maxPointers by remember { mutableIntStateOf(0) }
    val eventTimestampsMs = remember { ArrayList<Long>(256) }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Touchscreen Digitizer Probe", style = MaterialTheme.typography.titleMedium)
            Text(
                "Swipe with 2+ fingers inside the box below to measure digitizer report rate (Hz) & multi-touch.",
                style = MaterialTheme.typography.bodySmall
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(140.dp)
                    .background(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.shapes.medium)
                    .border(1.dp, MaterialTheme.colorScheme.primary, MaterialTheme.shapes.medium)
                    .pointerInteropFilter { event ->
                        when (event.actionMasked) {
                            MotionEvent.ACTION_DOWN -> {
                                eventTimestampsMs.clear()
                                eventTimestampsMs.add(event.eventTime)
                                maxPointers = event.pointerCount.coerceAtLeast(maxPointers)
                            }
                            MotionEvent.ACTION_MOVE -> {
                                // Include batched historical points for true kernel input Hz
                                for (h in 0 until event.historySize) {
                                    eventTimestampsMs.add(event.getHistoricalEventTime(h))
                                }
                                eventTimestampsMs.add(event.eventTime)
                                maxPointers = event.pointerCount.coerceAtLeast(maxPointers)
                                if (eventTimestampsMs.size >= 10) {
                                    val dtSec = (eventTimestampsMs.last() - eventTimestampsMs.first()) / 1000.0
                                    if (dtSec > 0.05) {
                                        liveHz = (eventTimestampsMs.size - 1) / dtSec
                                        onSampleCaptured(TouchTelemetrySample(liveHz, maxPointers))
                                    }
                                }
                            }
                        }
                        true
                    },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "Sampling Rate: ${"%.1f".format(liveHz)} Hz  |  Max Pointers: $maxPointers",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}