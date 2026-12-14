package com.rokbot.automation.core.guard

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import java.util.concurrent.Executors

data class ThermalSnapshot(
    val batteryTempC: Float,
    val thermalStatus: Int,
    val isOverheated: Boolean,
    val canResume: Boolean
)

class ThermalGuard(private val context: Context) {

    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    private val listenerExecutor = Executors.newSingleThreadExecutor()

    @Volatile
    private var latestThermalStatus: Int = powerManager.currentThermalStatus

    private val thermalListener = PowerManager.OnThermalStatusChangedListener { status ->
        latestThermalStatus = status
    }

    fun startMonitoring() {
        latestThermalStatus = powerManager.currentThermalStatus
        powerManager.addThermalStatusListener(listenerExecutor, thermalListener)
    }

    fun stopMonitoring() {
        runCatching { powerManager.removeThermalStatusListener(thermalListener) }
    }

    fun readBatteryTemperatureC(): Float {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val tenths = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
        return tenths / 10f
    }

    fun evaluate(maxTempC: Float, resumeTempC: Float): ThermalSnapshot {
        val temp = readBatteryTemperatureC()
        val status = powerManager.currentThermalStatus.also { latestThermalStatus = it }
        val overheated = temp >= maxTempC || status >= PowerManager.THERMAL_STATUS_SEVERE
        val canResume = temp <= resumeTempC && status <= PowerManager.THERMAL_STATUS_MODERATE
        return ThermalSnapshot(
            batteryTempC = temp,
            thermalStatus = status,
            isOverheated = overheated,
            canResume = canResume
        )
    }

    fun release() {
        stopMonitoring()
        listenerExecutor.shutdownNow()
    }
}
