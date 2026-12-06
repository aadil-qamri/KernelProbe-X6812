package com.x6812.kprobe.data

import android.os.Environment
import android.util.Base64
import com.x6812.kprobe.core.RustBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File

class BackupRepository(private val http: OkHttpClient = OkHttpClient()) {

    private val localDir: File
        get() = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "KernelProbe"
        ).apply { mkdirs() }

    suspend fun saveStockBaseline(config: CloudBackupConfig, snapshotJson: String): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val compressed = RustBridge.compressZstd(snapshotJson.toByteArray(Charsets.UTF_8))
                when (config.activeProvider) {
                    BackupProviderType.LOCAL_STORAGE -> {
                        val file = File(localDir, "stock_${config.deviceCodename}.kprobe.zst")
                        file.writeBytes(compressed)
                        "Saved locally: ${file.absolutePath}"
                    }
                    BackupProviderType.FIREBASE -> {
                        firebasePutBlob(config, config.firebaseStockNode, compressed, isStock = true)
                        "Published Golden Stock Baseline to Firebase (${config.firebaseStockNode})"
                    }
                }
            }
        }

    suspend fun fetchStockBaselineJson(config: CloudBackupConfig): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val compressedBytes = when (config.activeProvider) {
                    BackupProviderType.LOCAL_STORAGE -> {
                        val file = File(localDir, "stock_${config.deviceCodename}.kprobe.zst")
                        require(file.exists()) { "Local file not found: ${file.absolutePath}" }
                        file.readBytes()
                    }
                    BackupProviderType.FIREBASE -> {
                        firebaseGetBlob(config, config.firebaseStockNode)
                    }
                }
                String(RustBridge.decompressZstd(compressedBytes), Charsets.UTF_8)
            }
        }

    suspend fun uploadTesterFlow(
        config: CloudBackupConfig,
        testerId: String,
        kernelVersion: String,
        overallTier: String,
        snapshotAndDiffJson: String
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val compressed = RustBridge.compressZstd(snapshotAndDiffJson.toByteArray(Charsets.UTF_8))
            val ts = System.currentTimeMillis()
            val safeKernel = kernelVersion.replace(Regex("[^A-Za-z0-9._-]"), "_")

            when (config.activeProvider) {
                BackupProviderType.LOCAL_STORAGE -> {
                    val file = File(localDir, "test_${ts}_${safeKernel}.kprobe.zst")
                    file.writeBytes(compressed)
                    "Saved test flow locally: ${file.absolutePath}"
                }
                BackupProviderType.FIREBASE -> {
                    val node = "${config.firebaseTesterNode.trimEnd('/')}/${ts}_${testerId}"
                    firebasePutBlob(
                        config = config,
                        nodePath = node,
                        compressed = compressed,
                        isStock = false,
                        metaTier = overallTier,
                        metaKernel = kernelVersion
                    )
                    "Uploaded Custom Kernel Report to Firebase (/$node)"
                }
            }
        }
    }

    suspend fun fetchTesterReportsList(config: CloudBackupConfig): Result<List<TesterReportSummary>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val authQuery = if (config.firebaseAuthToken.isNotBlank()) "?auth=${config.firebaseAuthToken}" else ""
                val url = "${config.firebaseDatabaseUrl.trimEnd('/')}/${config.firebaseTesterNode.trimStart('/')}.json$authQuery"
                val req = Request.Builder().url(url).get().build()
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("Firebase GET failed (${resp.code})")
                    val bodyStr = resp.body?.string() ?: "null"
                    if (bodyStr == "null" || bodyStr.isBlank()) return@runCatching emptyList()
                    val root = JSONObject(bodyStr)
                    val list = mutableListOf<TesterReportSummary>()
                    val keys = root.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val obj = root.optJSONObject(k) ?: continue
                        list += TesterReportSummary(
                            id = k,
                            kernel = obj.optString("kernel", "unknown"),
                            tier = obj.optString("tier", "Unknown"),
                            timestamp = obj.optLong("timestamp", 0L)
                        )
                    }
                    list.sortedByDescending { it.timestamp }
                }
            }
        }

    private fun firebasePutBlob(
        config: CloudBackupConfig,
        nodePath: String,
        compressed: ByteArray,
        isStock: Boolean,
        metaTier: String = "STOCK_BASELINE",
        metaKernel: String = ""
    ) {
        val authQuery = if (config.firebaseAuthToken.isNotBlank()) "?auth=${config.firebaseAuthToken}" else ""
        val url = "${config.firebaseDatabaseUrl.trimEnd('/')}/${nodePath.trimStart('/')}.json$authQuery"
        val jsonPayload = JSONObject().apply {
            put("timestamp", System.currentTimeMillis())
            put("is_stock", isStock)
            put("tier", metaTier)
            put("kernel", metaKernel)
            put("payload_zst_b64", Base64.encodeToString(compressed, Base64.NO_WRAP))
        }.toString()

        val req = Request.Builder()
            .url(url)
            .put(jsonPayload.toRequestBody("application/json".toMediaType()))
            .build()

        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Firebase PUT failed (${resp.code}): ${resp.body?.string()}")
        }
    }

    private fun firebaseGetBlob(config: CloudBackupConfig, nodePath: String): ByteArray {
        val authQuery = if (config.firebaseAuthToken.isNotBlank()) "?auth=${config.firebaseAuthToken}" else ""
        val url = "${config.firebaseDatabaseUrl.trimEnd('/')}/${nodePath.trimStart('/')}.json$authQuery"
        val req = Request.Builder().url(url).get().build()

        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Firebase GET failed (${resp.code})")
            val bodyStr = resp.body?.string() ?: error("Empty Firebase response")
            if (bodyStr == "null") error("No Stock Baseline uploaded to Firebase node /$nodePath yet")
            val json = JSONObject(bodyStr)
            val b64 = json.getString("payload_zst_b64")
            return Base64.decode(b64, Base64.NO_WRAP)
        }
    }
}
