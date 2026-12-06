package com.x6812.kprobe

import android.Manifest
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CompareArrows
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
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
            var progressText by remember { mutableStateOf("Ready on kernel: ${readUnameRelease()}") }
            var isRunning by remember { mutableStateOf(false) }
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
                if (!BuildConfig.IS_ADMIN && stockSnapshotJson == null) {
                    backupRepo.fetchStockBaselineJson(cloudConfig).onSuccess {
                        stockSnapshotJson = it
                        runCatching { cachedStockFile.writeText(it) }
                        cloudStatus = "Loaded Official X6812 Stock Baseline from Cloud."
                    }
                }
            }

            suspend fun captureFullSuite(isStockMode: Boolean): String {
                val allFlows = linkedMapOf<String, FlowSignatureDto>()
                cameraRunner.runAllCameraFlows { progressText = it }.forEach { allFlows[it.flow_id] = it }
                audioRunner.runAllAudioFlows { progressText = it }.forEach { allFlows[it.flow_id] = it }
                displayRunner.runAllDisplayTouchFlows(touchSample) { progressText = it }.forEach { allFlows[it.flow_id] = it }
                connRunner.runAllConnectivitySensorFlows { progressText = it }.forEach { allFlows[it.flow_id] = it }
                powerRunner.runAllPowerThermalFlows { progressText = it }.forEach { allFlows[it.flow_id] = it }

                progressText = "Scanning /sys & /proc hardware tree..."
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
                progressText = "Flow capture complete (${allFlows.size} flows recorded)."
                return json.encodeToString(snapshot)
            }

            KernelProbeTheme(mode = themeMode) {
                Scaffold(
                    topBar = {
                        @OptIn(ExperimentalMaterial3Api::class)
                        TopAppBar(
                            title = {
                                Text(if (BuildConfig.IS_ADMIN) "KProbe Admin • X6812" else "KProbe Tester • X6812")
                            },
                            actions = {
                                TextButton(onClick = {
                                    themeMode = when (themeMode) {
                                        AppThemeMode.DARK -> AppThemeMode.AMOLED_BLACK
                                        AppThemeMode.AMOLED_BLACK -> AppThemeMode.LIGHT
                                        else -> AppThemeMode.DARK
                                    }
                                }) {
                                    Text(themeMode.name)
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
                                label = { Text("Test Flows") }
                            )
                            NavigationBarItem(
                                selected = currentTab == 1,
                                onClick = { currentTab = 1 },
                                icon = { Icon(Icons.Default.CompareArrows, null) },
                                label = { Text("Side-by-Side") }
                            )
                            NavigationBarItem(
                                selected = currentTab == 2,
                                onClick = { currentTab = 2 },
                                icon = { Icon(Icons.Default.Cloud, null) },
                                label = { Text(if (BuildConfig.IS_ADMIN) "Backup" else "Cloud") }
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
                                    .padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                Card(modifier = Modifier.fillMaxWidth()) {
                                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text("Active Kernel: ${readUnameRelease()}", style = MaterialTheme.typography.titleMedium)
                                        Text(progressText, color = MaterialTheme.colorScheme.primary)
                                        Text(
                                            "Stock Baseline Loaded: ${if (stockSnapshotJson != null) "YES (Ready to Compare)" else "NO (Record or Pull Stock First)"}",
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                    }
                                }

                                TouchSamplerCard(onSampleCaptured = { touchSample = it })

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
                                                    progressText = "Stock Baseline recorded & saved to device cache!"
                                                }.onFailure { e ->
                                                    progressText = "Stock capture error: ${e.javaClass.simpleName}: ${e.message}"
                                                }
                                                isRunning = false
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text("1. Record Stock Kernel Baseline (C → A → D&T → C&S → P&T)")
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
                                                    progressText = "Custom flow recorded! Load or record Stock Baseline first to compare."
                                                }
                                            }.onFailure { e ->
                                                progressText = "Custom test error: ${e.javaClass.simpleName}: ${e.message}"
                                            }
                                            isRunning = false
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("Run Custom Ported Kernel Test & Compare")
                                }

                                Card(modifier = Modifier.fillMaxWidth()) {
                                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text(
                                            "Passive Flow Watcher (${passiveState.completedCount}/${passiveState.totalCount} observed)",
                                            style = MaterialTheme.typography.titleMedium
                                        )
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            OutlinedButton(onClick = { passiveWatcher.startWatching(lifecycleScope) }) {
                                                Text("Start Passive Watch")
                                            }
                                            OutlinedButton(onClick = { passiveWatcher.stopWatching() }) {
                                                Text("Stop")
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
                                            cloudStatus = "Record Stock Baseline first before uploading."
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
                                                cloudStatus = "Stock Baseline pulled & saved!"
                                            }
                                            .onFailure { cloudStatus = "Pull failed: ${it.message}" }
                                    }
                                },
                                onExportTesterConfigJson = {
                                    lifecycleScope.launch {
                                        if (BuildConfig.IS_ADMIN) {
                                            val cfgJson = json.encodeToString(cloudConfig)
                                            cloudStatus = "Tester Cloud Config JSON ready:\n$cfgJson"
                                        } else {
                                            val c = customSnapshotJson
                                            val r = diffReport
                                            if (c == null || r == null) {
                                                cloudStatus = "Run Custom Kernel Test first before uploading."
                                            } else {
                                                backupRepo.uploadTesterFlow(
                                                    config = cloudConfig,
                                                    testerId = "X6812User",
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
