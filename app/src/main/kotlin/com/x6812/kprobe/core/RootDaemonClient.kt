// app/src/main/kotlin/com/x6812/kprobe/core/RootDaemonClient.kt
package com.x6812.kprobe.core

import android.content.Context
import android.net.LocalSocket
import android.net.LocalSocketAddress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter

class RootDaemonClient(private val context: Context) {
    private val socketPath = "/data/local/tmp/kprobe_root.sock"

    suspend fun ensureDaemonRunning(): Boolean = withContext(Dispatchers.IO) {
        if (sendCommand("""{"cmd":"Ping"}""") != null) return@withContext true

        val daemonBin = File(context.applicationInfo.nativeLibraryDir, "libkprobe_daemon.so")
        if (!daemonBin.exists()) return@withContext false

        // Launch native Rust root daemon in background via su
        Runtime.getRuntime().exec(arrayOf("su", "-c", "${daemonBin.absolutePath} &"))
        repeat(15) {
            delay(150)
            if (sendCommand("""{"cmd":"Ping"}""") != null) return@withContext true
        }
        false
    }

    suspend fun startTestWindow(flowId: String): Boolean = withContext(Dispatchers.IO) {
        sendCommand("""{"cmd":"StartWindow","tag":"$flowId"}""") != null
    }

    suspend fun stopTestWindowJson(): String = withContext(Dispatchers.IO) {
        sendCommand("""{"cmd":"StopWindow"}""") ?: """{"dmesg_errors":[],"kernel_oops_detected":false}"""
    }

    suspend fun scanSysfsJson(): String = withContext(Dispatchers.IO) {
        sendCommand("""{"cmd":"ScanSysfs"}""") ?: "{}"
    }

    private fun sendCommand(jsonLine: String): String? {
        return try {
            LocalSocket().use { socket ->
                socket.connect(
                    LocalSocketAddress(socketPath, LocalSocketAddress.Namespace.FILESYSTEM)
                )
                val writer = OutputStreamWriter(socket.outputStream)
                val reader = BufferedReader(InputStreamReader(socket.inputStream))
                writer.write("$jsonLine\n")
                writer.flush()
                reader.readLine()
            }
        } catch (e: Exception) {
            null
        }
    }
}