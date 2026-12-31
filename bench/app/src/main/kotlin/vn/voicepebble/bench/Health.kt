package vn.voicepebble.bench

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import android.os.Process
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/** Memory each second, heat and battery each ten seconds. Of this process and the phone, nothing personal. */
internal class Health(private val context: Context) {
    private val power = context.getSystemService(PowerManager::class.java)
    private var clock: ScheduledExecutorService? = null
    private var peak = 0L
    private var began = 0L
    private var cpu = 0L
    private var ticks = 0
    private var heat = JSONArray()

    fun start() {
        clock?.shutdownNow()
        peak = 0; ticks = 0; heat = JSONArray(); began = System.nanoTime(); cpu = Process.getElapsedCpuTime()
        clock = Executors.newSingleThreadScheduledExecutor().also { it.scheduleWithFixedDelay(::sample, 0, 1, TimeUnit.SECONDS) }
    }

    @Synchronized private fun sample() {
        peak = maxOf(peak, Debug.getPss())
        if (ticks++ % 10 == 0) heat.put(phone(context, power).put("atUs", (System.nanoTime() - began) / 1000))
    }

    fun stop(): JSONObject {
        clock?.shutdown()
        clock?.awaitTermination(2, TimeUnit.SECONDS)
        clock = null
        return synchronized(this) {
            JSONObject().put("peakPssKb", peak).put("vmHwmKb", status("VmHWM") ?: JSONObject.NULL)
                .put("cpuMs", Process.getElapsedCpuTime() - cpu).put("phone", heat)
        }
    }

    private fun status(name: String) = File("/proc/self/status").useLines { lines ->
        lines.firstOrNull { it.startsWith("$name:") }?.filter(Char::isDigit)?.toLongOrNull()
    }

    companion object {
        fun phone(context: Context, power: PowerManager = context.getSystemService(PowerManager::class.java)): JSONObject {
            val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val headroom = if (Build.VERSION.SDK_INT >= 30) power.getThermalHeadroom(0) else Float.NaN
            return JSONObject().put("thermalStatus", power.currentThermalStatus)
                .put("headroom", if (headroom.isNaN()) JSONObject.NULL else headroom.toDouble())
                .put("batteryTenthC", battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1)
                .put("batteryPercent", battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1)
                .put("plugged", battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1)?.takeIf { it >= 0 }?.let { it != 0 } ?: JSONObject.NULL)
                .put("powerSave", power.isPowerSaveMode)
        }
    }
}
