package com.guangxia.filmtools.camera

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Reads the standard TYPE_LIGHT sensor without trusting it to answer.
 *
 * Some vendor fusion layers (ColorOS on the OPPO PME110) never deliver a usable lux value and
 * have been observed to block inside registerListener(). Registration therefore runs on a
 * daemon thread, the caller waits for a bounded time, and a stuck HAL leaks one daemon thread
 * instead of blocking the UI or the metering path.
 */
class AmbientLightReader(private val context: Context) {
    fun readLux(timeoutMillis: Long = 1500L): Double? {
        val manager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return null
        val sensor = manager.getDefaultSensor(Sensor.TYPE_LIGHT) ?: return null
        val result = AtomicReference<Double?>()
        val latch = CountDownLatch(1)
        val mainHandler = Handler(Looper.getMainLooper())
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val lux = event.values.firstOrNull()?.toDouble()
                if (lux != null && lux.isFinite() && lux > 0.0) {
                    result.compareAndSet(null, lux)
                    latch.countDown()
                }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        val registrar = Thread({
            runCatching {
                manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL, mainHandler)
            }
        }, "GuangXiaAlsRegister").apply { isDaemon = true }

        return try {
            registrar.start()
            if (latch.await(timeoutMillis, TimeUnit.MILLISECONDS)) result.get() else null
        } catch (t: Throwable) {
            null
        } finally {
            runCatching { manager.unregisterListener(listener) }
        }
    }
}
