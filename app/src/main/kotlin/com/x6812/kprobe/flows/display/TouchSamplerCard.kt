package com.x6812.kprobe.flows.display

import android.view.MotionEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun TouchSamplerCard(
    onSampleCaptured: (TouchTelemetrySample) -> Unit
) {
    var liveHz by remember { mutableDoubleStateOf(0.0) }
    var maxPointers by remember { mutableIntStateOf(0) }
    val eventTimestampsMs = remember { ArrayList<Long>(256) }
    val calibrated = liveHz >= 60.0

    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.TouchApp, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Column {
                        Text("Digitizer & Multi-Touch Calibration", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text("Swipe with 2+ fingers inside the pad before running suite", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Surface(
                    color = if (calibrated) Color(0xFF1B5E20) else MaterialTheme.colorScheme.surfaceVariant,
                    shape = MaterialTheme.shapes.small
                ) {
                    Text(
                        text = if (calibrated) "LOCKED" else "UNPRIMED",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(130.dp)
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f), MaterialTheme.shapes.medium)
                    .border(
                        width = 1.5.dp,
                        color = if (calibrated) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary.copy(alpha = 0.5f),
                        shape = MaterialTheme.shapes.medium
                    )
                    .pointerInteropFilter { event ->
                        when (event.actionMasked) {
                            MotionEvent.ACTION_DOWN -> {
                                eventTimestampsMs.clear()
                                eventTimestampsMs.add(event.eventTime)
                                maxPointers = event.pointerCount.coerceAtLeast(maxPointers)
                            }
                            MotionEvent.ACTION_MOVE -> {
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
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "${"%.1f".format(liveHz)} Hz",
                        style = MaterialTheme.typography.headlineMedium,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "Multi-Touch Pointers Detected: $maxPointers",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
