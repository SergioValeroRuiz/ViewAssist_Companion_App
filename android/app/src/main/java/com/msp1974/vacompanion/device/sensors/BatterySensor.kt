package com.msp1974.vacompanion.device.sensors

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.SystemClock
import com.msp1974.vacompanion.device.info.DeviceHardware
import kotlinx.coroutines.launch
import timber.log.Timber
import kotlin.math.abs

class BatterySensor(private val context: Context) : Sensor {

    companion object {
        internal val basicSensor = Sensor.BasicSensor(
            "battery",
            type = -1, // Not a standard Android sensor type
            name = "Battery Sensor",
        )

        // Android tells of the battery every few seconds. Smaller changes of temperature wait for this long,
        // so Home Assistant always has a recent one.
        internal const val TEMPERATURE_STEP = 0.5f
        internal const val TEMPERATURE_EVERY_MS = 10 * 60 * 1000L

        /** Android gives tenths of a degree; null if this device does not measure it. */
        internal fun celsius(tenths: Int): Float? = if (tenths == Int.MIN_VALUE || tenths == 0) null else tenths / 10f

        /** Whether a temperature is worth telling, after the one told [ago] milliseconds before. */
        internal fun worthTelling(now: Float?, last: Float?, ago: Long): Boolean =
            now != null && (last == null || abs(now - last) >= TEMPERATURE_STEP || ago >= TEMPERATURE_EVERY_MS)
    }

    val hasBattery = DeviceHardware(context).hardwareInfo.hasBattery

    override var onUpdate: ((String, Any) -> Unit)? = null
    private var lastLevel = -1f
    private var lastCharging = false
    private var lastTemperature: Float? = null
    private var temperatureToldAt = 0L

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_BATTERY_CHANGED) {
                processBatteryIntent(intent)
            }
        }
    }

    init {
        if (hasBattery) {
            val intentFilter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            val stickyIntent = context.registerReceiver(batteryReceiver, intentFilter)
            // Process the initial sticky intent if available
            stickyIntent?.let { processBatteryIntent(it) }
        }
    }

    override fun stop() {
        if (hasBattery) {
            try {
                context.unregisterReceiver(batteryReceiver)
            } catch (e: Exception) {
                Timber.e(e, "Error unregistering battery receiver")
            }
        }
    }

    private fun processBatteryIntent(intent: Intent) {
        val level = intent.let { i ->
            val l = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val s = i.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            if (s > 0) l * 100 / s.toFloat() else 0f
        }

        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val temperature = celsius(intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE))
        val chargePlug = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1)

        val currentBatteryState = BatteryState(
            hasBattery = hasBattery,
            onBattery = chargePlug == 0,
            isCharging = isCharging,
            usbCharge = chargePlug == BatteryManager.BATTERY_PLUGGED_USB,
            acCharge = chargePlug == BatteryManager.BATTERY_PLUGGED_AC,
            level = level,
            temperature = temperature
        )

        val elapsed = SystemClock.elapsedRealtime()
        if (level != lastLevel || isCharging != lastCharging || worthTelling(temperature, lastTemperature, elapsed - temperatureToldAt)) {
            lastTemperature = temperature
            temperatureToldAt = elapsed
            lastLevel = level
            lastCharging = isCharging
            Sensor.sensorWorkerScope.launch {
                onSensorUpdated(basicSensor.id, currentBatteryState)
            }
        }
    }

    override fun hasSensor(context: Context): Boolean {
        return hasBattery
    }

    override fun requiredPermissions(): Array<String> {
        return emptyArray()
    }

    override suspend fun getAvailableSensors(context: Context): List<Sensor.BasicSensor> {
        return if (hasBattery) listOf(basicSensor) else emptyList()
    }

    override suspend fun requestSensorUpdate(context: Context) {
        // No-op: Monitoring is handled by BroadcastReceiver
    }
}
