package app.pinit.mobile.report

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.sqrt

private const val SHAKE_THRESHOLD_G = 2.2f
private const val PEAK_WINDOW_MS = 700L
private const val MIN_PEAK_GAP_MS = 120L
private const val COOLDOWN_MS = 2000L

class ShakeDetector(
    context: Context,
    private val onShake: () -> Unit,
) : SensorEventListener {
    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val accelerometer = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    private var listening = false
    private var lastPeakAt = 0L
    private var firstPeakAt = 0L
    private var peakCount = 0
    private var lastTriggeredAt = 0L

    fun start() {
        if (listening || accelerometer == null) return
        listening = sensorManager?.registerListener(
            this,
            accelerometer,
            SensorManager.SENSOR_DELAY_UI,
        ) == true
    }

    fun stop() {
        if (!listening) return
        sensorManager?.unregisterListener(this)
        listening = false
        peakCount = 0
        firstPeakAt = 0L
        lastPeakAt = 0L
    }

    override fun onSensorChanged(event: SensorEvent?) {
        val values = event?.values ?: return
        if (values.size < 3) return
        val gForce = sqrt(
            (values[0] / SensorManager.GRAVITY_EARTH) * (values[0] / SensorManager.GRAVITY_EARTH) +
                (values[1] / SensorManager.GRAVITY_EARTH) * (values[1] / SensorManager.GRAVITY_EARTH) +
                (values[2] / SensorManager.GRAVITY_EARTH) * (values[2] / SensorManager.GRAVITY_EARTH),
        )
        if (gForce < SHAKE_THRESHOLD_G) return

        val now = System.currentTimeMillis()
        if (now - lastTriggeredAt < COOLDOWN_MS) return
        if (now - lastPeakAt < MIN_PEAK_GAP_MS) return

        if (peakCount == 0 || now - firstPeakAt > PEAK_WINDOW_MS) {
            firstPeakAt = now
            peakCount = 1
        } else {
            peakCount += 1
        }
        lastPeakAt = now

        if (peakCount >= 2) {
            peakCount = 0
            firstPeakAt = 0L
            lastTriggeredAt = now
            onShake()
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
