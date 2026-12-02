package com.vintagecam.app.camera

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Watches the phone's temperature and Battery Saver and says how hard the viewfinder may
 * work. A camera app runs the sensor, the ISP and the GPU together for minutes at a time,
 * so it backs off before the system has to throttle (and the picture starts to stutter).
 */
class PowerGuard(private val context: Context) {

    enum class Level { NORMAL, WARM, HOT }

    /** [reason] says why the viewfinder is working less, for a short hint; null when NORMAL. */
    data class Status(val level: Level, val reason: String?)

    private val pm: PowerManager = context.getSystemService(PowerManager::class.java)
    private val _status = MutableStateFlow(read())
    val status: StateFlow<Status> = _status

    private val thermalListener = PowerManager.OnThermalStatusChangedListener { refresh() }
    private val saverReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) = refresh()
    }
    private var started = false

    fun start() {
        if (started) return
        started = true
        try {
            pm.addThermalStatusListener(ContextCompat.getMainExecutor(context), thermalListener)
        } catch (e: Exception) {
            Log.w(TAG, "no thermal status", e)
        }
        ContextCompat.registerReceiver(
            context,
            saverReceiver,
            IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        refresh()
    }

    fun stop() {
        if (!started) return
        started = false
        runCatching { pm.removeThermalStatusListener(thermalListener) }
        runCatching { context.unregisterReceiver(saverReceiver) }
    }

    private fun refresh() {
        _status.value = read()
    }

    private fun read(): Status {
        val thermal = runCatching { pm.currentThermalStatus }.getOrDefault(PowerManager.THERMAL_STATUS_NONE)
        return when {
            thermal >= PowerManager.THERMAL_STATUS_SEVERE -> Status(Level.HOT, "Máy đang rất nóng")
            thermal >= PowerManager.THERMAL_STATUS_LIGHT -> Status(Level.WARM, "Máy đang ấm")
            pm.isPowerSaveMode -> Status(Level.WARM, "Đang tiết kiệm pin")
            else -> Status(Level.NORMAL, null)
        }
    }

    private companion object {
        const val TAG = "PowerGuard"
    }
}
