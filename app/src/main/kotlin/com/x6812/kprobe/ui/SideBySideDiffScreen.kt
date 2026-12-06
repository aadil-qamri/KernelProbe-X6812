package com.x6812.kprobe.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CompareArrows
import androidx.compose.material.icons.filled.ContentCopy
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
    var filterMode by remember { mutableIntStateOf(0) } // 0 = All, 1 = Regressions (<90%), 2 = Broken (<50%)

    if (report == null) {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Default.CompareArrows, null, modifier = Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
                    Text("No Comparison Report Yet", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(
                        "Ensure a Stock Baseline is loaded (via Test Flows or Firebase Cloud), then run the Custom Ported Kernel suite to view the side-by-side ranking.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        return
    }

    val allFlows = report.subsystems.flatMap { it.flows }
    val stockLikeCount = allFlows.count { it.score >= 90f }
    val brokenCount = allFlows.count { it.score < 50f }
    val totalDmesgErrors = allFlows.sumOf { it.new_dmesg_errors.size }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Hero Readiness Score Dashboard Card
        item {
            ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text("X6812 Kernel Port Verdict", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                            Text("selene -> X6812 Parity Benchmark", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        }
                        TierBadge(tier = report.overall_tier, score = report.overall_score)
                    }

                    LinearProgressIndicator(
                        progress = { (report.overall_score / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(8.dp),
                        color = tierColor(report.overall_tier)
                    )

                    // Kernel Release Comparison Pill Box
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f), MaterialTheme.shapes.small)
                            .padding(10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("STOCK KERNEL", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(report.stock_kernel, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                        }
                        Column(Modifier.weight(1f)) {
                            Text("CUSTOM PORTED", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                            Text(report.custom_kernel, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                        }
                    }

                    // 4 Summary Metric Pills
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        SummaryStatBox("Stock-Like", "$stockLikeCount/${allFlows.size}", Color(0xFF2E7D32), Modifier.weight(1f))
                        SummaryStatBox("Broken", "$brokenCount", if (brokenCount > 0) Color(0xFFC62828) else Color(0xFF2E7D32), Modifier.weight(1f))
                        SummaryStatBox("dmesg Err", "$totalDmesgErrors", if (totalDmesgErrors > 0) Color(0xFFEF6C00) else Color(0xFF2E7D32), Modifier.weight(1f))
                        SummaryStatBox("Sysfs Diff", "${report.missing_sysfs_nodes.size}", if (report.missing_sysfs_nodes.isNotEmpty()) Color(0xFFEF6C00) else Color(0xFF2E7D32), Modifier.weight(1f))
                    }

                    FilledTonalButton(
                        onClick = {
                            val md = buildAiDiagnosticMarkdown(report)
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            clipboard.setPrimaryClip(ClipData.newPlainText("KProbe AI Prompt", md))
                            Toast.makeText(context, "Copied AI Kernel Fix Report to Clipboard!", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.ContentCopy, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Copy Broken Driver Diff for Agentic AI")
                    }
                }
            }
        }

        // 2. Quick Filter Chips
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = filterMode == 0,
                    onClick = { filterMode = 0 },
                    label = { Text("All (${allFlows.size})") }
                )
                FilterChip(
                    selected = filterMode == 1,
                    onClick = { filterMode = 1 },
                    label = { Text("Regressions (${allFlows.count { it.score < 90f }})") }
                )
                FilterChip(
                    selected = filterMode == 2,
                    onClick = { filterMode = 2 },
                    label = { Text("Broken <50% ($brokenCount)") }
                )
            }
        }

        // 3. Subsystems in Strict Order: C -> A -> D&T -> C&S -> P&T
        items(report.subsystems) { sub ->
            val filteredFlows = sub.flows.filter {
                when (filterMode) {
                    1 -> it.score < 90f
                    2 -> it.score < 50f
                    else -> true
                }
            }
            if (filteredFlows.isNotEmpty()) {
                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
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

                        LinearProgressIndicator(
                            progress = { (sub.score / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().height(5.dp),
                            color = tierColor(sub.tier)
                        )

                        filteredFlows.forEach { flow ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f), MaterialTheme.shapes.medium)
                                    .border(1.dp, tierColor(flow.tier).copy(alpha = 0.4f), MaterialTheme.shapes.medium)
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(flow.flow_id, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium)
                                    TierBadge(tier = flow.tier, score = flow.score)
                                }

                                // Side-by-Side Metric Comparison Boxes
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                    Surface(
                                        color = MaterialTheme.colorScheme.surface,
                                        shape = MaterialTheme.shapes.small,
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Column(Modifier.padding(8.dp)) {
                                            Text("STOCK BASELINE", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            Text("${"%.1f".format(flow.stock_metric)} ${flow.metric_unit}", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold)
                                        }
                                    }
                                    Surface(
                                        color = MaterialTheme.colorScheme.surface,
                                        shape = MaterialTheme.shapes.small,
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Column(Modifier.padding(8.dp)) {
                                            Text("CUSTOM KERNEL", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                            Text("${"%.1f".format(flow.custom_metric)} ${flow.metric_unit}", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }

                                flow.notes.forEach { note ->
                                    Text(
                                        "• $note",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.tertiary
                                    )
                                }

                                if (flow.new_dmesg_errors.isNotEmpty()) {
                                    Surface(
                                        color = Color(0xFF1A0909),
                                        shape = MaterialTheme.shapes.small,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            text = flow.new_dmesg_errors.take(4).joinToString("\n"),
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = FontFamily.Monospace,
                                            color = Color(0xFFFF8A80),
                                            modifier = Modifier.padding(8.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 4. Missing Sysfs Nodes Inspector
        if (report.missing_sysfs_nodes.isNotEmpty()) {
            item {
                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "Missing Kernel Sysfs Nodes vs Stock (${report.missing_sysfs_nodes.size})",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.error
                        )
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                report.missing_sysfs_nodes.take(25).forEach { node ->
                                    Text(node, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SummaryStatBox(label: String, value: String, accent: Color, modifier: Modifier = Modifier) {
    Surface(
        color = accent.copy(alpha = 0.18f),
        shape = MaterialTheme.shapes.small,
        modifier = modifier
    ) {
        Column(Modifier.padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(value, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.titleSmall)
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

private fun tierColor(tier: String): Color = when (tier) {
    "StockLike" -> Color(0xFF4CAF50)
    "MostlyFunctional" -> Color(0xFF00BCD4)
    "PartialSupport" -> Color(0xFFFF9800)
    else -> Color(0xFFF44336)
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
