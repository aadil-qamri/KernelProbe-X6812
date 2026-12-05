// app/src/tester/kotlin/com/x6812/kprobe/flavor/BackupTabScreen.kt
package com.x6812.kprobe.flavor

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.x6812.kprobe.data.CloudBackupConfig

@Composable
fun FlavorBackupScreen(
    config: CloudBackupConfig,
    statusMessage: String,
    onConfigChange: (CloudBackupConfig) -> Unit, // Unused in Tester flavor
    onUploadStockBaseline: () -> Unit,           // Disabled in Tester flavor
    onPullStockBaseline: () -> Unit,
    onExportTesterConfigJson: () -> Unit         // Used as "Upload My Custom Kernel Flow" in Tester
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text("Cloud Sync (Tester Mode)", style = MaterialTheme.typography.headlineSmall)
        Text(
            "This build is locked to the X6812 Maintainer's Cloud (${config.activeProvider.name}). " +
                "Stock kernel baselines are downloaded automatically and your custom kernel test results upload directly to the maintainer.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Step 1: Reference Stock Baseline", style = MaterialTheme.typography.titleMedium)
                Button(onClick = onPullStockBaseline, modifier = Modifier.fillMaxWidth()) {
                    Text("Sync Official Stock Baseline from Cloud")
                }

                HorizontalDivider()

                Text("Step 2: Submit Your Custom Kernel Flow", style = MaterialTheme.typography.titleMedium)
                FilledTonalButton(onClick = onExportTesterConfigJson, modifier = Modifier.fillMaxWidth()) {
                    Text("Upload My Custom Kernel Test Flow to Cloud")
                }
            }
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