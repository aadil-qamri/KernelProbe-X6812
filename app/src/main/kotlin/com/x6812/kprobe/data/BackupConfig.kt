package com.x6812.kprobe.data

import kotlinx.serialization.Serializable

@Serializable
enum class BackupProviderType {
    FIREBASE,
    LOCAL_STORAGE
}

@Serializable
data class TesterReportSummary(
    val id: String,
    val kernel: String,
    val tier: String,
    val timestamp: Long
)

@Serializable
data class CloudBackupConfig(
    val activeProvider: BackupProviderType = BackupProviderType.FIREBASE,
    val deviceCodename: String = "X6812",
    val firebaseDatabaseUrl: String = "https://project-rc100-default-rtdb.firebaseio.com/",
    val firebaseAuthToken: String = "",
    val firebaseStockNode: String = "kprobe/X6812/stock_baseline",
    val firebaseTesterNode: String = "kprobe/X6812/tester_flows"
)
