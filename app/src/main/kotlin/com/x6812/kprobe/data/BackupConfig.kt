// app/src/main/kotlin/com/x6812/kprobe/data/BackupConfig.kt
package com.x6812.kprobe.data

import kotlinx.serialization.Serializable

@Serializable
enum class BackupProviderType {
    LOCAL_STORAGE,
    FIREBASE,
    S3_COMPATIBLE
}

@Serializable
data class CloudBackupConfig(
    val activeProvider: BackupProviderType = BackupProviderType.S3_COMPATIBLE,
    val deviceCodename: String = "X6812",

    // S3-Compatible (AWS S3 / Cloudflare R2 / MinIO / Backblaze B2)
    val s3EndpointUrl: String = "https://s3.us-east-1.amazonaws.com",
    val s3Region: String = "us-east-1",
    val s3Bucket: String = "x6812-kprobe",
    val s3AccessKey: String = "",
    val s3SecretKey: String = "",
    val s3StockKeyPath: String = "baselines/X6812/stock_baseline.kprobe.zst",
    val s3TesterPrefix: String = "tester_reports/X6812/",

    // Firebase (Realtime DB / Cloud Storage REST)
    val firebaseDatabaseUrl: String = "https://your-project-default-rtdb.firebaseio.com",
    val firebaseStorageBucket: String = "your-project.appspot.com",
    val firebaseAuthToken: String = "", // Optional database secret / ID token
    val firebaseStockNode: String = "kprobe/X6812/stock_baseline",
    val firebaseTesterNode: String = "kprobe/X6812/tester_flows"
)