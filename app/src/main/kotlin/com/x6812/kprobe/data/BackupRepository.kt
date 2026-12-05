// app/src/main/kotlin/com/x6812/kprobe/data/BackupRepository.kt
package com.x6812.kprobe.data

import android.os.Environment
import com.x6812.kprobe.core.RustBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.net.URI
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import android.util.Base64
import org.json.JSONObject

class BackupRepository(private val http: OkHttpClient = OkHttpClient()) {

    private val localDir: File
        get() = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "KernelProbe"
        ).apply { mkdirs() }

    // --- 1. STOCK BASELINE UPLOAD (Admin Only) ---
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
                    BackupProviderType.S3_COMPATIBLE -> {
                        s3PutObject(config, config.s3StockKeyPath, compressed)
                        "Uploaded Stock Baseline to S3://${config.s3Bucket}/${config.s3StockKeyPath}"
                    }
                    BackupProviderType.FIREBASE -> {
                        firebasePutBlob(config, config.firebaseStockNode, compressed, isStock = true)
                        "Uploaded Stock Baseline to Firebase /${config.firebaseStockNode}"
                    }
                }
            }
        }

    // --- 2. FETCH STOCK BASELINE (Admin & Tester) ---
    suspend fun fetchStockBaselineJson(config: CloudBackupConfig): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val compressedBytes = when (config.activeProvider) {
                    BackupProviderType.LOCAL_STORAGE -> {
                        val file = File(localDir, "stock_${config.deviceCodename}.kprobe.zst")
                        require(file.exists()) { "Local stock baseline not found at ${file.absolutePath}" }
                        file.readBytes()
                    }
                    BackupProviderType.S3_COMPATIBLE -> {
                        s3GetObject(config, config.s3StockKeyPath)
                    }
                    BackupProviderType.FIREBASE -> {
                        firebaseGetBlob(config, config.firebaseStockNode)
                    }
                }
                String(RustBridge.decompressZstd(compressedBytes), Charsets.UTF_8)
            }
        }

    // --- 3. UPLOAD TESTER FLOW REPORT (Tester & Admin) ---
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
                BackupProviderType.S3_COMPATIBLE -> {
                    val key = "${config.s3TesterPrefix.trimEnd('/')}/${ts}_${testerId}_${safeKernel}.kprobe.zst"
                    s3PutObject(config, key, compressed)
                    "Uploaded Tester Flow to S3://${config.s3Bucket}/$key"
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
                    "Uploaded Tester Flow to Firebase /$node"
                }
            }
        }
    }

    // =========================================================================
    // S3-Compatible AWS Signature V4 Implementation
    // =========================================================================
    private fun s3PutObject(cfg: CloudBackupConfig, objectKey: String, payload: ByteArray) {
        val url = "${cfg.s3EndpointUrl.trimEnd('/')}/${cfg.s3Bucket}/${objectKey.trimStart('/')}"
        val req = buildS3SignedRequest(cfg, "PUT", url, payload)
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("S3 PUT failed (${resp.code}): ${resp.body?.string()}")
        }
    }

    private fun s3GetObject(cfg: CloudBackupConfig, objectKey: String): ByteArray {
        val url = "${cfg.s3EndpointUrl.trimEnd('/')}/${cfg.s3Bucket}/${objectKey.trimStart('/')}"
        val req = buildS3SignedRequest(cfg, "GET", url, null)
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("S3 GET failed (${resp.code}): ${resp.body?.string()}")
            return resp.body?.bytes() ?: error("Empty S3 object payload")
        }
    }

    private fun buildS3SignedRequest(
        cfg: CloudBackupConfig,
        method: String,
        fullUrl: String,
        bodyBytes: ByteArray?
    ): Request {
        val uri = URI(fullUrl)
        val host = uri.host + if (uri.port != -1) ":${uri.port}" else ""
        val now = Date()
        val amzDate = SimpleDateFormat("yyyyMMdd'T'HHmmss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(now)
        val dateStamp = amzDate.substring(0, 8)

        val payloadHash = sha256Hex(bodyBytes ?: ByteArray(0))
        val canonicalUri = uri.rawPath.ifEmpty { "/" }
        val canonicalQuery = uri.rawQuery ?: ""
        val canonicalHeaders = "host:$host\nx-amz-content-sha256:$payloadHash\nx-amz-date:$amzDate\n"
        val signedHeaders = "host;x-amz-content-sha256;x-amz-date"
        val canonicalRequest = "$method\n$canonicalUri\n$canonicalQuery\n$canonicalHeaders\n$signedHeaders\n$payloadHash"

        val credentialScope = "$dateStamp/${cfg.s3Region}/s3/aws4_request"
        val stringToSign = "AWS4-HMAC-SHA256\n$amzDate\n$credentialScope\n${sha256Hex(canonicalRequest.toByteArray())}"

        val kDate = hmacSha256("AWS4${cfg.s3SecretKey}".toByteArray(), dateStamp)
        val kRegion = hmacSha256(kDate, cfg.s3Region)
        val kService = hmacSha256(kRegion, "s3")
        val kSigning = hmacSha256(kService, "aws4_request")
        val signature = hmacSha256(kSigning, stringToSign).joinToString("") { "%02x".format(it) }

        val authHeader = "AWS4-HMAC-SHA256 Credential=${cfg.s3AccessKey}/$credentialScope, SignedHeaders=$signedHeaders, Signature=$signature"

        val builder = Request.Builder()
            .url(fullUrl)
            .addHeader("Host", host)
            .addHeader("x-amz-date", amzDate)
            .addHeader("x-amz-content-sha256", payloadHash)
            .addHeader("Authorization", authHeader)

        if (method == "PUT" && bodyBytes != null) {
            builder.put(bodyBytes.toRequestBody("application/zstd".toMediaType()))
        } else {
            builder.get()
        }
        return builder.build()
    }

    // =========================================================================
    // Firebase REST Client Implementation
    // =========================================================================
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
            val json = JSONObject(bodyStr)
            val b64 = json.getString("payload_zst_b64")
            return Base64.decode(b64, Base64.NO_WRAP)
        }
    }

    private fun sha256Hex(data: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }

    private fun hmacSha256(key: ByteArray, data: String): ByteArray =
        Mac.getInstance("HmacSHA256").apply {
            init(SecretKeySpec(key, "HmacSHA256"))
        }.doFinal(data.toByteArray(Charsets.UTF_8))
}