// app/src/main/kotlin/com/x6812/kprobe/ui/SideBySideDiffScreen.kt
package com.x6812.kprobe.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.serialization.Serializable

@Serializable
data class FlowComparisonDto(
    val flow_id: String,
    val subsystem: String,
    val score: Float,
    val tier: String,
    val stock_metric: Double,
    val custom_metric: Double,
    val metric_unit: String,
    val new_dmesg_errors: List<String> = emptyList(),
    val notes: List<String> = emptyList()
)

@Serializable
data class SubsystemReportDto(
    val subsystem: String,
    val score: Float,
    val tier: String,
    val flows: List<FlowComparisonDto>
)

@Serializable
data class KernelDiffReportDto(
    val stock_kernel: String,
    val custom_kernel: String,
    val overall_score: Float,
    val overall_tier: String,
    val subsystems: List<SubsystemReportDto>,
    val missing_sysfs_nodes: List<String> = emptyList()
)

@Composable
fun SideBySideDiffScreen(report: KernelDiffReportDto?) {
    val context = LocalContext.current

    if (report == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Run Custom Kernel Flow to compare against Stock Baseline.")
        }
        return
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Overall Kernel Ranking Banner
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Overall Kernel Verdict", style = MaterialTheme.typography.titleLarge)
                        TierBadge(tier = report.overall_tier, score = report.overall_score)
                    }
                    Text("Stock Kernel: ${report.stock_kernel}", style = MaterialTheme.typography.bodySmall)
                    Text("Ported Kernel: ${report.custom_kernel}", style = MaterialTheme.typography.bodySmall)

                    FilledTonalButton(
                        onClick = {
                            val md = buildAiDiagnosticMarkdown(report)
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            clipboard.setPrimaryClip(ClipData.newPlainText("KProbe AI Prompt", md))
                            Toast.makeText(context, "Copied AI Kernel Fix Report to Clipboard!", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Copy Broken Driver Diff for Agentic AI")
                    }
                }
            }
        }

        // 2. Subsystem Reports in Strict Order: C -> A -> D&T -> C&S -> P&T
        items(report.subsystems) { sub ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = formatSubsystemTitle(sub.subsystem),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        TierBadge(tier = sub.tier, score = sub.score)
                    }

                    HorizontalDivider()

                    sub.flows.forEach { flow ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                    MaterialTheme.shapes.small
                                )
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(flow.flow_id, fontWeight = FontWeight.SemiBold)
                                TierBadge(tier = flow.tier, score = flow.score)
                            }

                            // Side-by-Side Metric Row
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    "Stock: ${"%.1f".format(flow.stock_metric)} ${flow.metric_unit}",
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Text(
                                    "Custom: ${"%.1f".format(flow.custom_metric)} ${flow.metric_unit}",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Bold
                                )
                            }

                            flow.notes.forEach { note ->
                                Text(
                                    "• $note",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }

                            if (flow.new_dmesg_errors.isNotEmpty()) {
                                Text(
                                    text = flow.new_dmesg_errors.take(3).joinToString("\n"),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = Color(0xFFFF8A80)
                                )
                            }
                        }
                    }
                }
            }
        }

        // 3. Missing Sysfs Nodes vs Stock
        if (report.missing_sysfs_nodes.isNotEmpty()) {
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            "Missing Kernel Sysfs Nodes (${report.missing_sysfs_nodes.size})",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.error
                        )
                        report.missing_sysfs_nodes.take(20).forEach { node ->
                            Text(node, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun TierBadge(tier: String, score: Float) {
    val (label, bgColor) = when (tier) {
        "StockLike" -> "Stock Like" to Color(0xFF1B5E20)
        "MostlyFunctional" -> "Mostly Functional" to Color(0xFF006064)
        "PartialSupport" -> "Partial Support" to Color(0xFFE65100)
        else -> "Broken Functionality" to Color(0xFFB71C1C)
    }

    Surface(color = bgColor, shape = MaterialTheme.shapes.small) {
        Text(
            text = "$label (${score.toInt()}%)",
            color = Color.White,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

private fun formatSubsystemTitle(raw: String): String = when (raw) {
    "Camera" -> "1. Camera (C)"
    "Audio" -> "2. Audio (A)"
    "DisplayTouch" -> "3. Display & Touch (D&T)"
    "ConnectivitySensors" -> "4. Connectivity & Sensors (C&S)"
    "PowerThermal" -> "5. Power & Thermal (P&T)"
    else -> raw
}

private fun buildAiDiagnosticMarkdown(r: KernelDiffReportDto): String = buildString {
    appendLine("# Kernel Port Verification Report: selene -> X6812")
    appendLine("- **Stock Kernel:** `${r.stock_kernel}`")
    appendLine("- **Ported Kernel:** `${r.custom_kernel}`")
    appendLine("- **Overall Ranking:** **${r.overall_tier}** (${"%.1f".format(r.overall_score)}%)")
    appendLine()
    r.subsystems.forEach { sub ->
        appendLine("## ${formatSubsystemTitle(sub.subsystem)} — ${sub.tier} (${"%.1f".format(sub.score)}%)")
        sub.flows.filter { it.score < 90f }.forEach { f ->
            appendLine("- **`${f.flow_id}`** [${f.tier}, ${f.score.toInt()}%]: Stock=${f.stock_metric} ${f.metric_unit} vs Custom=${f.custom_metric} ${f.metric_unit}")
            f.notes.forEach { n -> appendLine("  - Issue: $n") }
            f.new_dmesg_errors.forEach { d -> appendLine("  - dmesg: `$d`") }
        }
        appendLine()
    }
    if (r.missing_sysfs_nodes.isNotEmpty()) {
        appendLine("## Missing Sysfs Nodes on Ported Kernel")
        r.missing_sysfs_nodes.forEach { appendLine("- `$it`") }
    }
}