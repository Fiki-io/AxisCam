package com.example.engine.sensor

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import com.example.engine.nativebridge.NativeEngineBridge

class ImuSensorController(
    context: Context,
    private val nativeBridge: NativeEngineBridge,
    private val onGyroTimestamp: (Long) -> Unit,
) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val gyroSensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE_UNCALIBRATED)
    private val gravitySensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    private var sensorThread: HandlerThread? = null
    private var sensorHandler: Handler? = null
    @Volatile private var isRunning = false

    val hasGyroscope: Boolean get() = gyroSensor != null

    fun start() {
        if (isRunning) return
        val thread = HandlerThread("AxisImuThread", android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY)
        thread.start()
        val handler = Handler(thread.looper)
        sensorThread = thread
        sensorHandler = handler
        isRunning = true

        gyroSensor?.let { sensor ->
            try {
                sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_FASTEST, handler)
            } catch (e: SecurityException) {
                android.util.Log.w(TAG, "High sampling rate denied; falling back to 200Hz: ${e.message}")
                sensorManager.registerListener(this, sensor, FALLBACK_GYRO_PERIOD_US, handler)
            }
        }
        gravitySensor?.let { sensor ->
            sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME, handler)
        }
    }

    fun stop() {
        if (!isRunning) return
        isRunning = false
        sensorManager.unregisterListener(this)
        sensorThread?.quitSafely()
        sensorThread = null
        sensorHandler = null
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (!isRunning) return
        when (event.sensor.type) {
            Sensor.TYPE_GYROSCOPE,
            Sensor.TYPE_GYROSCOPE_UNCALIBRATED -> {
                onGyroTimestamp(event.timestamp)
                nativeBridge.pushGyro(
                    timestampNs = event.timestamp,
                    wx = event.values[0],
                    wy = event.values[1],
                    wz = event.values[2],
                )
            }
            Sensor.TYPE_GRAVITY,
            Sensor.TYPE_ACCELEROMETER -> {
                nativeBridge.pushGravity(
                    timestampNs = event.timestamp,
                    gx = event.values[0],
                    gy = event.values[1],
                    gz = event.values[2],
                )
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        // Accuracy changes do not require restarting the sensor stream
    }

    private companion object {
        const val TAG = "AxisImuSensor"
        const val FALLBACK_GYRO_PERIOD_US = 5_000
    }
}
