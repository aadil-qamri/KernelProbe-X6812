// app/src/main/kotlin/com/x6812/kprobe/flows/connectivity/ConnectivitySensorsFlowRunner.kt
package com.x6812.kprobe.flows.connectivity

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.LocationManager
import android.net.wifi.WifiManager
import com.x6812.kprobe.flows.FlowSignatureDto
import com.x6812.kprobe.flows.GuidedProbeOutcome
import com.x6812.kprobe.flows.HybridFlowExecutor
import kotlinx.coroutines.delay
import java.io.File
import kotlin.math.sqrt

class ConnectivitySensorsFlowRunner(
    private val context: Context,
    private val executor: HybridFlowExecutor
) {
    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager

    suspend fun runAllConnectivitySensorFlows(onProgress: (String) -> Unit): List<FlowSignatureDto> {
        val results = mutableListOf<FlowSignatureDto>()

        onProgress("Sensors: Auditing Probed Sensor Hub Inventory...")
        results += runSensorInventoryFlow()

        onProgress("Sensors: Sampling Accelerometer Delivery Rate (Hz) & Variance...")
        results += runLiveInertialSensorFlow("sensors_accelerometer_hz", Sensor.TYPE_ACCELEROMETER)

        onProgress("Sensors: Sampling Gyroscope Delivery Rate (Hz)...")
        results += runLiveInertialSensorFlow("sensors_gyroscope_hz", Sensor.TYPE_GYROSCOPE)

        onProgress("Sensors: Checking ALS (Light) & Proximity Drivers...")
        results += runAlsProximityFlow()

        onProgress("Connectivity: Checking wlan0 Kernel Netdev & Wi-Fi HAL...")
        results += runWifiFlow()

        onProgress("Connectivity: Checking Bluetooth Adapter & BLE HAL...")
        results += runBluetoothFlow()

        onProgress("Connectivity: Checking GNSS / GPS Hardware Driver...")
        results += runGnssFlow()

        return results
    }

    // 1. Sensor Hub Inventory Count
    private suspend fun runSensorInventoryFlow(): FlowSignatureDto =
        executor.executeFlow("sensors_inventory_count", "ConnectivitySensors", "sensorservice") {
            val allSensors = sensorManager.getSensorList(Sensor.TYPE_ALL)
            GuidedProbeOutcome(
                passed = allSensors.isNotEmpty(),
                primaryMetric = allSensors.size.toDouble(),
                unit = "sensors",
                lowerIsBetter = false
            )
        }

    // 2 & 3. Live Inertial Sensor Rate (Hz) + Non-Zero Signal Check
    private suspend fun runLiveInertialSensorFlow(
        flowId: String,
        sensorType: Int
    ): FlowSignatureDto =
        executor.executeFlow(flowId, "ConnectivitySensors", "sensorservice") {
            val sensor = sensorManager.getDefaultSensor(sensorType)
                ?: return@executeFlow GuidedProbeOutcome(false, 0.0, "Hz", false)

            val magnitudes = ArrayList<Double>(200)
            val startMs = System.currentTimeMillis()

            val listener = object : SensorEventListener {
                override fun onSensorChanged(event: SensorEvent) {
                    val x = event.values[0].toDouble()
                    val y = event.values[1].toDouble()
                    val z = event.values[2].toDouble()
                    magnitudes.add(sqrt(x * x + y * y + z * z))
                }
                override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
            }

            sensorManager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_GAME)
            delay(1200)
            sensorManager.unregisterListener(listener)

            val elapsedSec = ((System.currentTimeMillis() - startMs) / 1000.0).coerceAtLeast(0.1)
            val rateHz = magnitudes.size / elapsedSec
            val nonZero = magnitudes.any { it > 0.0001 }

            GuidedProbeOutcome(
                passed = magnitudes.size >= 20 && nonZero,
                primaryMetric = rateHz,
                unit = "Hz",
                lowerIsBetter = false
            )
        }

    // 4. ALS & Proximity Presence + Event Delivery
    private suspend fun runAlsProximityFlow(): FlowSignatureDto =
        executor.executeFlow("sensors_als_proximity", "ConnectivitySensors", "sensorservice") {
            val als = sensorManager.getDefaultSensor(Sensor.TYPE_LIGHT)
            val prox = sensorManager.getDefaultSensor(Sensor.TYPE_PROXIMITY)
            var eventsReceived = 0

            val listener = object : SensorEventListener {
                override fun onSensorChanged(event: SensorEvent) {
                    eventsReceived++
                }
                override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
            }

            als?.let { sensorManager.registerListener(listener, it, SensorManager.SENSOR_DELAY_NORMAL) }
            prox?.let { sensorManager.registerListener(listener, it, SensorManager.SENSOR_DELAY_NORMAL) }
            delay(600)
            sensorManager.unregisterListener(listener)

            val countProbed = (if (als != null) 1 else 0) + (if (prox != null) 1 else 0)
            GuidedProbeOutcome(
                passed = countProbed == 2 && eventsReceived > 0,
                primaryMetric = countProbed.toDouble(),
                unit = "drivers",
                lowerIsBetter = false
            )
        }

    // 5. Wi-Fi wlan0 Netdev & Scan/State Readiness
    @SuppressLint("MissingPermission")
    private suspend fun runWifiFlow(): FlowSignatureDto =
        executor.executeFlow("connectivity_wifi", "ConnectivitySensors", "wificond") {
            val t0 = System.currentTimeMillis()
            val wlan0SysfsExists = File("/sys/class/net/wlan0").exists()
            val enabled = wifiManager.isWifiEnabled
            @Suppress("DEPRECATION")
            val scanTriggered = runCatching { wifiManager.startScan() }.getOrDefault(false)
            val latencyMs = (System.currentTimeMillis() - t0).toDouble().coerceAtLeast(1.0)

            GuidedProbeOutcome(
                passed = wlan0SysfsExists && (enabled || scanTriggered),
                primaryMetric = latencyMs,
                unit = "ms",
                lowerIsBetter = true
            )
        }

    // 6. Bluetooth Adapter & BLE Readiness
    @SuppressLint("MissingPermission")
    private suspend fun runBluetoothFlow(): FlowSignatureDto =
        executor.executeFlow("connectivity_bluetooth", "ConnectivitySensors", "bluetooth") {
            val adapter = btManager.adapter
            val passed = adapter != null && (adapter.isEnabled || adapter.state == android.bluetooth.BluetoothAdapter.STATE_OFF)
            val metric = if (adapter?.isEnabled == true) 1.0 else 0.5

            GuidedProbeOutcome(
                passed = passed,
                primaryMetric = metric,
                unit = "state",
                lowerIsBetter = false
            )
        }

    // 7. GNSS Hardware Model & GPS Provider Check
    private suspend fun runGnssFlow(): FlowSignatureDto =
        executor.executeFlow("connectivity_gnss", "ConnectivitySensors", "gnss") {
            val hasGpsProvider = locationManager.allProviders.contains(LocationManager.GPS_PROVIDER)
            val hwModel = runCatching { locationManager.gnssHardwareModelName }.getOrNull()
            val passed = hasGpsProvider

            GuidedProbeOutcome(
                passed = passed,
                primaryMetric = if (!hwModel.isNullOrBlank()) 2.0 else if (hasGpsProvider) 1.0 else 0.0,
                unit = "gnss_lvl",
                lowerIsBetter = false
            )
        }
}