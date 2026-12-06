package com.x6812.kprobe

import android.Manifest
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.x6812.kprobe.core.RootDaemonClient
import com.x6812.kprobe.core.RustBridge
import com.x6812.kprobe.data.BackupRepository
import com.x6812.kprobe.data.CloudBackupConfig
import com.x6812.kprobe.flavor.FlavorBackupScreen
import com.x6812.kprobe.flows.*
import com.x6812.kprobe.flows.audio.AudioFlowRunner
import com.x6812.kprobe.flows.camera.CameraFlowRunner
import com.x6812.kprobe.flows.connectivity.ConnectivitySensorsFlowRunner
import com.x6812.kprobe.flows.display.DisplayTouchFlowRunner
import com.x6812.kprobe.flows.display.TouchSamplerCard
import com.x6812.kprobe.flows.display.TouchTelemetrySample
import com.x6812.kprobe.flows.power.PowerThermalFlowRunner
import com.x6812.kprobe.ui.*
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class KernelSnapshotDto(
    val device_codename: String = "X6812",
    val is_stock_baseline: Boolean,
    val kernel_release: String,
    val proc_version: String,
    val timestamp_epoch_ms: Long,
    val sysfs_nodes: Map<String, String>,
    val flows: Map<String, FlowSignatureDto>
)

class MainActivity : ComponentActivity() {

    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = false
        encodeDefaults = true
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        requestPermissions(
            arrayOf(
                Manifest.permission.CAMERA,
                Manifest.permission.RECORD_AUDIO,
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.WRITE_EXTERNAL_STORAGE,
                Manifest.permission.READ_EXTERNAL_STORAGE
            ),
            1001
        )

        val cachedStockFile = File(filesDir, "cached_stock_baseline.json")
        val rootDaemon = RootDaemonClient(this)
        val hybridExecutor = HybridFlowExecutor(rootDaemon)
        val cameraRunner = CameraFlowRunner(this, hybridExecutor)
        val audioRunner = AudioFlowRunner(this, hybridExecutor)
        val displayRunner = DisplayTouchFlowRunner(this, hybridExecutor)
        val connRunner = ConnectivitySensorsFlowRunner(this, hybridExecutor)
        val powerRunner = PowerThermalFlowRunner(this, hybridExecutor)
        val passiveWatcher = PassiveFlowWatcher()
        val backupRepo = BackupRepository()

        setContent {
            var themeMode by remember { mutableStateOf(AppThemeMode.DARK) }
            var currentTab by remember { mutableIntStateOf(0) }
            var progressText by remember { mutableStateOf("Ready to probe hardware subsystems") }
            var activeStep by remember { mutableIntStateOf(0) }
            var isRunning by remember { mutableStateOf(false) }
            var rootActive by remember { mutableStateOf(false) }
            var touchSample by remember { mutableStateOf<TouchTelemetrySample?>(null) }

            var stockSnapshotJson by remember {
                mutableStateOf(
                    if (cachedStockFile.exists()) runCatching { cachedStockFile.readText() }.getOrNull() else null
                )
            }
            var customSnapshotJson by remember { mutableStateOf<String?>(null) }
            var diffReport by remember { mutableStateOf<KernelDiffReportDto?>(null) }

            var cloudConfig by remember { mutableStateOf(CloudBackupConfig()) }
            var cloudStatus by remember { mutableStateOf("") }
            val passiveState by passiveWatcher.state.collectAsState()

            LaunchedEffect(Unit) {
                rootActive = rootDaemon.ensureDaemonRunning()
                if (stockSnapshotJson == null) {
                    backupRepo.fetchStockBaselineJson(cloudConfig).onSuccess {
                        stockSnapshotJson = it
                        runCatching { cachedStockFile.writeText(it) }
                        cloudStatus = "Synced Official X6812 Stock Baseline from project-rc100 Firebase."
                    }
                }
            }

            suspend fun captureFullSuite(isStockMode: Boolean): String {
                val allFlows = linkedMapOf<String, FlowSignatureDto>()
                activeStep = 1
                cameraRunner.runAllCameraFlows { progressText = it }.forEach { allFlows[it.flow_id] = it }
                activeStep = 2
                audioRunner.runAllAudioFlows { progressText = it }.forEach { allFlows[it.flow_id] = it }
                activeStep = 3
                displayRunner.runAllDisplayTouchFlows(touchSample) { progressText = it }.forEach { allFlows[it.flow_id] = it }
                activeStep = 4
                connRunner.runAllConnectivitySensorFlows { progressText = it }.forEach { allFlows[it.flow_id] = it }
                activeStep = 5
                powerRunner.runAllPowerThermalFlows { progressText = it }.forEach { allFlows[it.flow_id] = it }

                progressText = "Scanning /sys & /proc hardware tree via Rust Root Daemon..."
                val sysfsMap = runCatching {
                    json.decodeFromString<Map<String, String>>(rootDaemon.scanSysfsJson())
                }.getOrDefault(emptyMap())

                val snapshot = KernelSnapshotDto(
                    device_codename = "X6812",
                    is_stock_baseline = isStockMode,
                    kernel_release = readUnameRelease(),
                    proc_version = runCatching { File("/proc/version").readText().trim() }.getOrDefault(""),
                    timestamp_epoch_ms = System.currentTimeMillis(),
                    sysfs_nodes = sysfsMap,
                    flows = allFlows
                )
                activeStep = 6
                progressText = "Suite complete (${allFlows.size} hardware flows captured)."
                return json.encodeToString(snapshot)
            }

            KernelProbeTheme(mode = themeMode) {
                Scaffold(
                    topBar = {
                        @OptIn(ExperimentalMaterial3Api::class)
                        TopAppBar(
                            title = {
                                Column {
                                    Text(
                                        if (BuildConfig.IS_ADMIN) "KernelProbe Admin" else "KernelProbe Tester",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        "selene -> X6812 • Hybrid Rust Engine",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            },
                            actions = {
                                FilledTonalButton(
                                    onClick = {
                                        themeMode = when (themeMode) {
                                            AppThemeMode.DARK -> AppThemeMode.AMOLED_BLACK
                                            AppThemeMode.AMOLED_BLACK -> AppThemeMode.LIGHT
                                            else -> AppThemeMode.DARK
                                        }
                                    },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                ) {
                                    Text(themeMode.name, maxLines = 1)
                                }
                            }
                        )
                    },
                    bottomBar = {
                        NavigationBar {
                            NavigationBarItem(
                                selected = currentTab == 0,
                                onClick = { currentTab = 0 },
                                icon = { Icon(Icons.Default.PlayArrow, null) },
                                label = { Text("Command Center", maxLines = 1) }
                            )
                            NavigationBarItem(
                                selected = currentTab == 1,
                                onClick = { currentTab = 1 },
                                icon = { Icon(Icons.Default.CompareArrows, null) },
                                label = { Text("Side-by-Side", maxLines = 1) }
                            )
                            NavigationBarItem(
                                selected = currentTab == 2,
                                onClick = { currentTab = 2 },
                                icon = { Icon(Icons.Default.Cloud, null) },
                                label = { Text(if (BuildConfig.IS_ADMIN) "Firebase" else "Cloud", maxLines = 1) }
                            )
                        }
                    }
                ) { innerPadding ->
                    Box(Modifier.padding(innerPadding)) {
                        when (currentTab) {
                            0 -> Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .verticalScroll(rememberScrollState())
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                // 1. Hero Kernel Telemetry Banner
                                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Row(
                                                modifier = Modifier.weight(1f).padding(end = 8.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                Icon(Icons.Default.Memory, null, tint = MaterialTheme.colorScheme.primary)
                                                Column {
                                                    Text("Active Kernel Release", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                    Text(
                                                        readUnameRelease(),
                                                        fontFamily = FontFamily.Monospace,
                                                        fontWeight = FontWeight.Bold,
                                                        style = MaterialTheme.typography.bodyMedium,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                            }
                                            Surface(
                                                color = if (rootActive) Color(0xFF1B5E20) else Color(0xFFE65100),
                                                shape = MaterialTheme.shapes.small
                                            ) {
                                                Text(
                                                    text = if (rootActive) "ROOT OK" else "API MODE",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.Bold,
                                                    color = Color.White,
                                                    maxLines = 1,
                                                    softWrap = false,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                                                )
                                            }
                                        }

                                        HorizontalDivider()

                                        // 5-Subsystem Equal-Width Stepper (All 5 fit cleanly on 1080x2460!)
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            SubsystemStepPill("1.Cam", Icons.Default.CameraAlt, activeStep == 1, activeStep > 1, Modifier.weight(1f))
                                            SubsystemStepPill("2.Aud", Icons.Default.GraphicEq, activeStep == 2, activeStep > 2, Modifier.weight(1f))
                                            SubsystemStepPill("3.D&T", Icons.Default.TouchApp, activeStep == 3, activeStep > 3, Modifier.weight(1f))
                                            SubsystemStepPill("4.C&S", Icons.Default.Sensors, activeStep == 4, activeStep > 4, Modifier.weight(1f))
                                            SubsystemStepPill("5.P&T", Icons.Default.Bolt, activeStep == 5, activeStep > 5, Modifier.weight(1f))
                                        }

                                        if (isRunning) {
                                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                        }

                                        Text(
                                            text = progressText,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.primary,
                                            fontFamily = FontFamily.Monospace
                                        )

                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f), MaterialTheme.shapes.small)
                                                .padding(10.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text("Reference Stock Baseline", style = MaterialTheme.typography.labelMedium)
                                            Text(
                                                text = if (stockSnapshotJson != null) "LOADED & READY" else "NOT LOADED",
                                                fontWeight = FontWeight.Bold,
                                                color = if (stockSnapshotJson != null) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error,
                                                style = MaterialTheme.typography.labelMedium,
                                                maxLines = 1
                                            )
                                        }
                                    }
                                }

                                // 2. Digitizer Calibration Pad
                                TouchSamplerCard(onSampleCaptured = { touchSample = it })

                                // 3. Execution Controls Card
                                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Text("Guided + Kernel Telemetry Suite", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)

                                        if (BuildConfig.IS_ADMIN) {
                                            Button(
                                                enabled = !isRunning,
                                                onClick = {
                                                    lifecycleScope.launch {
                                                        isRunning = true
                                                        runCatching {
                                                            val captured = captureFullSuite(isStockMode = true)
                                                            stockSnapshotJson = captured
                                                            cachedStockFile.writeText(captured)
                                                            backupRepo.saveStockBaseline(cloudConfig, captured)
                                                                .onSuccess { cloudStatus = it }
                                                            progressText = "Stock Baseline saved locally & published to Firebase!"
                                                        }.onFailure { e ->
                                                            progressText = "Stock capture error: ${e.javaClass.simpleName}: ${e.message}"
                                                        }
                                                        isRunning = false
                                                    }
                                                },
                                                modifier = Modifier.fillMaxWidth(),
                                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp)
                                            ) {
                                                Icon(Icons.Default.Security, null, modifier = Modifier.size(18.dp))
                                                Spacer(Modifier.width(8.dp))
                                                Text("1. Capture & Publish Stock Baseline", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            }
                                        }

                                        FilledTonalButton(
                                            enabled = !isRunning,
                                            onClick = {
                                                lifecycleScope.launch {
                                                    isRunning = true
                                                    runCatching {
                                                        val customJson = captureFullSuite(isStockMode = false)
                                                        customSnapshotJson = customJson
                                                        val stockJson = stockSnapshotJson
                                                        if (stockJson != null) {
                                                            val diffJson = RustBridge.diffSnapshotsJson(stockJson, customJson)
                                                            diffReport = json.decodeFromString<KernelDiffReportDto>(diffJson)
                                                            currentTab = 1
                                                        } else {
                                                            progressText = "Custom flow recorded! Pull Stock Baseline from Firebase first to compare."
                                                        }
                                                    }.onFailure { e ->
                                                        progressText = "Custom test error: ${e.javaClass.simpleName}: ${e.message}"
                                                    }
                                                    isRunning = false
                                                }
                                            },
                                            modifier = Modifier.fillMaxWidth(),
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp)
                                        ) {
                                            Icon(Icons.Default.PlayArrow, null, modifier = Modifier.size(18.dp))
                                            Spacer(Modifier.width(8.dp))
                                            Text("Run Custom Ported Kernel & Compare", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                }

                                // 4. Passive Flow Watcher Checklist Card (2-Column Grid for 1080x2460)
                                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                                Text("Passive Real-World Flow Watcher", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                                Text("Monitors logcat/HALs while you use Camera, Calls & Speaker", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                            Text(
                                                "${passiveState.completedCount}/${passiveState.totalCount}",
                                                style = MaterialTheme.typography.titleMedium,
                                                fontFamily = FontFamily.Monospace,
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.secondary
                                            )
                                        }

                                        // Clean 2-Column Grid so labels never clip
                                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                                                PassiveCheckChip("Camera Preview", passiveState.cameraPreviewSeen, Modifier.weight(1f))
                                                PassiveCheckChip("Autofocus Lock", passiveState.cameraAfSeen, Modifier.weight(1f))
                                            }
                                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                                                PassiveCheckChip("Still Photo", passiveState.cameraPhotoSeen, Modifier.weight(1f))
                                                PassiveCheckChip("Video Recording", passiveState.cameraVideoSeen, Modifier.weight(1f))
                                            }
                                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                                                PassiveCheckChip("Speaker Output", passiveState.audioSpeakerSeen, Modifier.weight(1f))
                                                PassiveCheckChip("Earpiece Call", passiveState.audioEarpieceSeen, Modifier.weight(1f))
                                            }
                                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                                                PassiveCheckChip("Touch & Display", passiveState.displayTouchSeen, Modifier.weight(1f))
                                                PassiveCheckChip("Wi-Fi & PMIC", passiveState.wifiSeen || passiveState.batteryThermalSeen, Modifier.weight(1f))
                                            }
                                        }

                                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                                            OutlinedButton(
                                                onClick = { passiveWatcher.startWatching(lifecycleScope) },
                                                modifier = Modifier.weight(1f)
                                            ) {
                                                Text("Start Watch", maxLines = 1)
                                            }
                                            OutlinedButton(
                                                onClick = { passiveWatcher.stopWatching() },
                                                modifier = Modifier.weight(1f)
                                            ) {
                                                Text("Stop Watch", maxLines = 1)
                                            }
                                        }
                                    }
                                }
                            }

                            1 -> SideBySideDiffScreen(report = diffReport)

                            2 -> FlavorBackupScreen(
                                config = cloudConfig,
                                statusMessage = cloudStatus,
                                onConfigChange = { cloudConfig = it },
                                onUploadStockBaseline = {
                                    lifecycleScope.launch {
                                        val s = stockSnapshotJson
                                        if (s == null) {
                                            cloudStatus = "Record Stock Baseline on Command Center tab first."
                                        } else {
                                            backupRepo.saveStockBaseline(cloudConfig, s)
                                                .onSuccess { cloudStatus = it }
                                                .onFailure { cloudStatus = "Error: ${it.message}" }
                                        }
                                    }
                                },
                                onPullStockBaseline = {
                                    lifecycleScope.launch {
                                        backupRepo.fetchStockBaselineJson(cloudConfig)
                                            .onSuccess {
                                                stockSnapshotJson = it
                                                runCatching { cachedStockFile.writeText(it) }
                                                cloudStatus = "Stock Baseline pulled from Firebase & cached on device!"
                                            }
                                            .onFailure { cloudStatus = "Pull failed: ${it.message}" }
                                    }
                                },
                                onExportTesterConfigJson = {
                                    lifecycleScope.launch {
                                        if (BuildConfig.IS_ADMIN) {
                                            val cfgJson = json.encodeToString(cloudConfig)
                                            cloudStatus = "Firebase URL pre-baked into Tester APK:\n$cfgJson"
                                        } else {
                                            val c = customSnapshotJson
                                            val r = diffReport
                                            if (c == null || r == null) {
                                                cloudStatus = "Run Custom Kernel Suite on Command Center tab first."
                                            } else {
                                                backupRepo.uploadTesterFlow(
                                                    config = cloudConfig,
                                                    testerId = "X6812Tester",
                                                    kernelVersion = r.custom_kernel,
                                                    overallTier = r.overall_tier,
                                                    snapshotAndDiffJson = c
                                                ).onSuccess { cloudStatus = it }
                                                    .onFailure { cloudStatus = "Upload failed: ${it.message}" }
                                            }
                                        }
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    private fun readUnameRelease(): String =
        System.getProperty("os.version") ?: "unknown-kernel"
}

@Composable
private fun SubsystemStepPill(label: String, icon: ImageVector, isActive: Boolean, isDone: Boolean, modifier: Modifier = Modifier) {
    val bg = when {
        isActive -> MaterialTheme.colorScheme.primary
        isDone -> Color(0xFF1B5E20)
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val fg = when {
        isActive -> MaterialTheme.colorScheme.onPrimary
        isDone -> Color.White
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(color = bg, shape = MaterialTheme.shapes.small, modifier = modifier) {
        Column(
            modifier = Modifier.padding(vertical = 6.dp, horizontal = 2.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Icon(icon, null, tint = fg, modifier = Modifier.size(16.dp))
            Text(label, color = fg, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, maxLines = 1)
        }
    }
}

@Composable
private fun PassiveCheckChip(label: String, seen: Boolean, modifier: Modifier = Modifier) {
    Surface(
        color = if (seen) Color(0xFF1B5E20).copy(alpha = 0.35f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        shape = MaterialTheme.shapes.small,
        modifier = modifier
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = if (seen) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                contentDescription = null,
                tint = if (seen) Color(0xFF69F0AE) else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(15.dp)
            )
            Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
