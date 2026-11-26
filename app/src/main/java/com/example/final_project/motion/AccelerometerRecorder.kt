package com.example.final_project.motion

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock

// Raw acceleration stays only in memory. No sensor values are written to files or sent to Supabase.
class AccelerometerRecorder(context: Context) : AutoCloseable {
    private val manager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val sensor = manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val thread = HandlerThread("practice-accelerometer").apply { start() }
    private val handler = Handler(thread.looper)
    private var listener: SensorEventListener? = null
    private var samples = ArrayList<AccelerationSample>()
    private var startedNs = 0L
    private var segment = 0
    private var generation = 0
    private var failure: String? = null

    @Synchronized
    fun begin(timestampNs: Long) {
        pause()
        samples = ArrayList()
        startedNs = timestampNs
        segment = 0
        failure = null
        resume()
    }

    @Synchronized
    fun resume() {
        if (listener != null || failure != null || startedNs == 0L) return
        if (sensor == null) {
            failure = "This device has no accelerometer."
            return
        }
        val token = ++generation
        val segmentStartNs = SystemClock.elapsedRealtimeNanos()
        val activeSegment = segment
        val callback = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                synchronized(this@AccelerometerRecorder) {
                    // Discard queued callbacks from an earlier pause or stale/batched sensor events.
                    if (token != generation || event.timestamp < segmentStartNs) return
                    if (samples.size >= 1_000_000) {
                        failure = "The recording exceeded the on-device analysis limit."
                        pause()
                        samples = ArrayList()
                        return
                    }
                    samples += AccelerationSample(
                        event.timestamp,
                        event.values[0].toDouble(),
                        event.values[1].toDouble(),
                        event.values[2].toDouble(),
                        activeSegment
                    )
                }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        listener = callback
        try {
            // Request 100 Hz (10,000 microseconds), matching the model's sample rate, with no batching.
            // Android may deliver a different rate; analysis uses sensor timestamps, not this request.
            if (!manager.registerListener(callback, sensor, 10_000, 0, handler)) {
                failure = "Accelerometer recording could not be started."
                pause()
            }
        } catch (_: Exception) {
            failure = "Accelerometer recording is unavailable on this device."
            pause()
        }
    }

    @Synchronized
    fun pause() {
        generation++
        listener?.let { manager.unregisterListener(it) }
        listener = null
        segment++
    }

    @Synchronized
    fun finish(endedNs: Long): AccelerationRecording {
        pause()
        // Transfer ownership instead of copying a potentially long recording on the main thread.
        val result = AccelerationRecording(startedNs, endedNs, samples, failure)
        samples = ArrayList()
        startedNs = 0
        return result
    }

    @Synchronized
    override fun close() {
        pause()
        samples = ArrayList()
        startedNs = 0
        thread.quitSafely()
    }
}
