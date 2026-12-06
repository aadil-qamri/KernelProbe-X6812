package com.x6812.kprobe.flavor

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.x6812.kprobe.data.BackupProviderType
import com.x6812.kprobe.data.BackupRepository
import com.x6812.kprobe.data.CloudBackupConfig
import com.x6812.kprobe.data.TesterReportSummary
import com.x6812.kprobe.ui.TierBadge
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FlavorBackupScreen(
    config: CloudBackupConfig,
    statusMessage: String,
    onConfigChange: (CloudBackupConfig) -> Unit,
    onUploadStockBaseline: () -> Unit,
    onPullStockBaseline: () -> Unit,
    onExportTesterConfigJson: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val repo = remember { BackupRepository() }
    var testerReports by remember { mutableStateOf<List<TesterReportSummary>>(emptyList()) }
    var loadingReports by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Header Banner
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Default.Cloud, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Text("Admin Backup & Firebase Cloud Hub", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                }
                Text(
                    "Manage where your golden X6812 Stock Baseline is stored and inspect incoming Tester custom kernel reports.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // 1. Storage Engine Switcher (Firebase vs Local .zst)
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Select Active Backup Engine", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    FilterChip(
                        selected = config.activeProvider == BackupProviderType.FIREBASE,
                        onClick = { onConfigChange(config.copy(activeProvider = BackupProviderType.FIREBASE)) },
                        leadingIcon = { Icon(Icons.Default.Cloud, null) },
                        label = { Text("Firebase Cloud (project-rc100)") }
                    )
                    FilterChip(
                        selected = config.activeProvider == BackupProviderType.LOCAL_STORAGE,
                        onClick = { onConfigChange(config.copy(activeProvider = BackupProviderType.LOCAL_STORAGE)) },
                        leadingIcon = { Icon(Icons.Default.Folder, null) },
                        label = { Text("Local (.zst)") }
                    )
                }
            }
        }

        // 2. Provider Details Card
        when (config.activeProvider) {
            BackupProviderType.FIREBASE -> {
                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Firebase Realtime Database Configuration", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        OutlinedTextField(
                            value = config.firebaseDatabaseUrl,
                            onValueChange = { onConfigChange(config.copy(firebaseDatabaseUrl = it)) },
                            label = { Text("Pre-Baked Firebase URL") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedTextField(
                                value = config.firebaseStockNode,
                                onValueChange = { onConfigChange(config.copy(firebaseStockNode = it)) },
                                label = { Text("Stock Flow Path") },
                                modifier = Modifier.weight(1f),
                                singleLine = true
                            )
                            OutlinedTextField(
                                value = config.firebaseTesterNode,
                                onValueChange = { onConfigChange(config.copy(firebaseTesterNode = it)) },
                                label = { Text("Tester Flows Path") },
                                modifier = Modifier.weight(1f),
                                singleLine = true
                            )
                        }
                        OutlinedTextField(
                            value = config.firebaseAuthToken,
                            onValueChange = { onConfigChange(config.copy(firebaseAuthToken = it)) },
                            label = { Text("Database Secret / Auth Token (Leave blank for test mode)") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true
                        )
                    }
                }
            }

            BackupProviderType.LOCAL_STORAGE -> {
                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Local Zstandard Archive (.kprobe.zst)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            "/sdcard/Download/KernelProbe/stock_${config.deviceCodename}.kprobe.zst",
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }

        // 3. Primary Stock Baseline Cloud Actions
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            Button(
                onClick = onUploadStockBaseline,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(vertical = 14.dp)
            ) {
                Icon(Icons.Default.CloudUpload, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Publish Stock Flow")
            }
            OutlinedButton(
                onClick = onPullStockBaseline,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(vertical = 14.dp)
            ) {
                Icon(Icons.Default.CloudDownload, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Pull Stock Flow")
            }
        }

        if (statusMessage.isNotBlank()) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = statusMessage,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(14.dp)
                )
            }
        }

        // 4. Live Tester Submissions Inbox (Reads /kprobe/X6812/tester_flows from project-rc100)
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text("Tester Custom Kernel Submissions", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text("Live feed from /${config.firebaseTesterNode}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    FilledTonalIconButton(
                        onClick = {
                            scope.launch {
                                loadingReports = true
                                repo.fetchTesterReportsList(config).onSuccess { testerReports = it }
                                loadingReports = false
                            }
                        }
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh Tester Inbox")
                    }
                }

                if (loadingReports) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                } else if (testerReports.isEmpty()) {
                    Text(
                        "Tap refresh to load submitted tester flows from Firebase.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    testerReports.forEach { item ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f), MaterialTheme.shapes.small)
                                .padding(10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(item.id, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
                                Text("Kernel: ${item.kernel}", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelSmall)
                                Text(
                                    SimpleDateFormat("MMM dd, HH:mm:ss", Locale.US).format(Date(item.timestamp)),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            TierBadge(tier = item.tier, score = when (item.tier) {
                                "StockLike" -> 95f
                                "MostlyFunctional" -> 82f
                                "PartialSupport" -> 60f
                                else -> 30f
                            })
                        }
                    }
                }
            }
        }
    }
}
