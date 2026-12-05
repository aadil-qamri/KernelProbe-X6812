// app/src/admin/kotlin/com/x6812/kprobe/flavor/BackupTabScreen.kt
package com.x6812.kprobe.flavor

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.x6812.kprobe.data.BackupProviderType
import com.x6812.kprobe.data.CloudBackupConfig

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
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text("Admin Backup & Cloud Storage", style = MaterialTheme.typography.headlineSmall)
        Text(
            "Choose which backup engine stores your golden X6812 Stock Baseline and receives Tester custom kernel flows.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        // 1. Backup Option Selector
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Active Backup Provider", style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BackupProviderType.entries.forEach { provider ->
                        FilterChip(
                            selected = config.activeProvider == provider,
                            onClick = { onConfigChange(config.copy(activeProvider = provider)) },
                            label = {
                                Text(
                                    when (provider) {
                                        BackupProviderType.LOCAL_STORAGE -> "Local (.zst)"
                                        BackupProviderType.FIREBASE -> "Firebase"
                                        BackupProviderType.S3_COMPATIBLE -> "S3 / R2 / MinIO"
                                    }
                                )
                            }
                        )
                    }
                }
            }
        }

        // 2. Dynamic Cloud Configuration Form
        when (config.activeProvider) {
            BackupProviderType.S3_COMPATIBLE -> {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("S3-Compatible Storage Config", style = MaterialTheme.typography.titleMedium)
                        OutlinedTextField(
                            value = config.s3EndpointUrl,
                            onValueChange = { onConfigChange(config.copy(s3EndpointUrl = it)) },
                            label = { Text("S3 Endpoint URL (AWS / R2 / MinIO)") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = config.s3Bucket,
                                onValueChange = { onConfigChange(config.copy(s3Bucket = it)) },
                                label = { Text("Bucket Name") },
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = config.s3Region,
                                onValueChange = { onConfigChange(config.copy(s3Region = it)) },
                                label = { Text("Region") },
                                modifier = Modifier.weight(1f)
                            )
                        }
                        OutlinedTextField(
                            value = config.s3AccessKey,
                            onValueChange = { onConfigChange(config.copy(s3AccessKey = it)) },
                            label = { Text("Access Key ID") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = config.s3SecretKey,
                            onValueChange = { onConfigChange(config.copy(s3SecretKey = it)) },
                            label = { Text("Secret Access Key") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = config.s3StockKeyPath,
                            onValueChange = { onConfigChange(config.copy(s3StockKeyPath = it)) },
                            label = { Text("Stock Baseline Key Path (Where Stock Flow is Stored)") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = config.s3TesterPrefix,
                            onValueChange = { onConfigChange(config.copy(s3TesterPrefix = it)) },
                            label = { Text("Tester Flows Prefix (Where Tester Flows are Stored)") },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }

            BackupProviderType.FIREBASE -> {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Firebase Realtime DB / Storage Config", style = MaterialTheme.typography.titleMedium)
                        OutlinedTextField(
                            value = config.firebaseDatabaseUrl,
                            onValueChange = { onConfigChange(config.copy(firebaseDatabaseUrl = it)) },
                            label = { Text("Firebase Database URL") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = config.firebaseAuthToken,
                            onValueChange = { onConfigChange(config.copy(firebaseAuthToken = it)) },
                            label = { Text("Auth Token / Secret (Optional)") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = config.firebaseStockNode,
                            onValueChange = { onConfigChange(config.copy(firebaseStockNode = it)) },
                            label = { Text("Stock Baseline Node Path") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = config.firebaseTesterNode,
                            onValueChange = { onConfigChange(config.copy(firebaseTesterNode = it)) },
                            label = { Text("Tester Flows Node Path") },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }

            BackupProviderType.LOCAL_STORAGE -> {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Local Storage (.kprobe.zst)", style = MaterialTheme.typography.titleMedium)
                        Text("Path: /sdcard/Download/KernelProbe/stock_${config.deviceCodename}.kprobe.zst")
                    }
                }
            }
        }

        // 3. Admin Actions
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            Button(onClick = onUploadStockBaseline, modifier = Modifier.weight(1f)) {
                Text("Upload Stock Flow")
            }
            OutlinedButton(onClick = onPullStockBaseline, modifier = Modifier.weight(1f)) {
                Text("Verify / Pull Stock")
            }
        }

        FilledTonalButton(onClick = onExportTesterConfigJson, modifier = Modifier.fillMaxWidth()) {
            Text("Export Baked Cloud Config for Tester Build")
        }

        if (statusMessage.isNotBlank()) {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(statusMessage, modifier = Modifier.padding(12.dp))
            }
        }
    }
}