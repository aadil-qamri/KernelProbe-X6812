// app/src/main/kotlin/com/x6812/kprobe/flows/power/PowerThermalFlowRunner.kt
package com.x6812.kprobe.flows.power

import android.content.Context
import android.os.BatteryManager
import com.x6812.kprobe.flows.FlowSignatureDto
import com.x6812.kprobe.flows.GuidedProbeOutcome
import com.x6812.kprobe.flows.HybridFlowExecutor
import java.io.File

class PowerThermalFlowRunner(
    private val context: Context,
    private val executor: HybridFlowExecutor
) {
    private val batteryManager = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager

    suspend fun runAllPowerThermalFlows(onProgress: (String) -> Unit): List<FlowSignatureDto> {
        val results = mutableListOf<FlowSignatureDto>()

        onProgress("Power: Auditing PMIC Fuel Gauge & Battery Sysfs...")
        results += runBatteryFuelGaugeFlow()

        onProgress("Power: Checking CPU Cluster DVFS & Max Frequency Scaling...")
        results += runCpuFreqScalingFlow()

        onProgress("Thermal: Auditing Thermal Zones for Stuck / Invalid Sensors...")
        results += runThermalZoneSanityFlow()

        onProgress("Power: Checking Kernel Suspend & Wakelock Health...")
        results += runSuspendStatsFlow()

        return results
    }

    // 1. PMIC Fuel Gauge & Charger Sysfs Audit
    private suspend fun runBatteryFuelGaugeFlow(): FlowSignatureDto =
        executor.executeFlow("power_battery_fuel_gauge", "PowerThermal", "healthd") {
            val batDir = File("/sys/class/power_supply/battery")
            val voltageUv = runCatching {
                File(batDir, "voltage_now").readText().trim().toDouble()
            }.getOrDefault(0.0)

            val capacityPct = batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            val currentUa = batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)

            val voltageMv = if (voltageUv > 100_000) voltageUv / 1000.0 else voltageUv
            val passed = batDir.exists() && capacityPct in 1..100 && voltageMv in 3000.0..4600.0 && currentUa != 0

            GuidedProbeOutcome(
                passed = passed,
                primaryMetric = voltageMv,
                unit = "mV",
                lowerIsBetter = false
            )
        }

    // 2. CPU Cluster DVFS Scaling Check (policy0, policy4, policy6)
    private suspend fun runCpuFreqScalingFlow(): FlowSignatureDto =
        executor.executeFlow("power_cpufreq_scaling", "PowerThermal", "vendor.power") {
            val cpufreqDir = File("/sys/devices/system/cpu/cpufreq")
            val policies = cpufreqDir.listFiles { f -> f.name.startsWith("policy") } ?: emptyArray()

            var highestMaxKhz = 0.0
            var allPoliciesHealthy = policies.isNotEmpty()

            for (pol in policies) {
                val maxFreqKhz = runCatching {
                    File(pol, "cpuinfo_max_freq").readText().trim().toDouble()
                }.getOrDefault(0.0)
                val curFreqKhz = runCatching {
                    File(pol, "scaling_cur_freq").readText().trim().toDouble()
                }.getOrDefault(0.0)

                if (maxFreqKhz <= 0.0 || curFreqKhz <= 0.0) {
                    allPoliciesHealthy = false
                }
                if (maxFreqKhz > highestMaxKhz) {
                    highestMaxKhz = maxFreqKhz
                }
            }

            GuidedProbeOutcome(
                passed = allPoliciesHealthy && highestMaxKhz >= 1_500_000.0,
                primaryMetric = highestMaxKhz / 1000.0,
                unit = "MHz",
                lowerIsBetter = false
            )
        }

    // 3. Thermal Zone Sanity Check (Catches -273C or frozen 0C sensors on X6812)
    private suspend fun runThermalZoneSanityFlow(): FlowSignatureDto =
        executor.executeFlow("thermal_zones_sanity", "PowerThermal", "thermal") {
            val thermalDir = File("/sys/class/thermal")
            val zones = thermalDir.listFiles { f -> f.name.startsWith("thermal_zone") } ?: emptyArray()

            var validZones = 0
            for (z in zones) {
                val rawTemp = runCatching {
                    File(z, "temp").readText().trim().toDouble()
                }.getOrNull() ?: continue

                // Kernel thermal zones usually report millidegrees C (e.g., 36500 = 36.5C)
                val tempC = if (rawTemp > 1000.0 || rawTemp < -1000.0) rawTemp / 1000.0 else rawTemp
                if (tempC in 10.0..95.0) {
                    validZones++
                }
            }

            GuidedProbeOutcome(
                passed = validZones > 0,
                primaryMetric = validZones.toDouble(),
                unit = "valid_zones",
                lowerIsBetter = false
            )
        }

    // 4. Deep Sleep & Suspend Subsystem Check
    private suspend fun runSuspendStatsFlow(): FlowSignatureDto =
        executor.executeFlow("power_suspend_health", "PowerThermal", "system_server") {
            val failFile = File("/sys/power/suspend_stats/fail")
            val failedSuspends = runCatching {
                failFile.readText().trim().toDouble()
            }.getOrDefault(0.0)

            GuidedProbeOutcome(
                passed = failedSuspends == 0.0,
                primaryMetric = failedSuspends,
                unit = "fails",
                lowerIsBetter = true
            )
        }
}