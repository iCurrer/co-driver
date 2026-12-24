package com.silas.codriver

import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper

/** Single-channel, priority-aware alert tones. Voice is intentionally not used. */
class Beeper {
    private data class Pulse(val delayMs: Long, val toneType: Int, val durationMs: Int)

    private val tone = ToneGenerator(AudioManager.STREAM_ALARM, 100)
    private val handler = Handler(Looper.getMainLooper())
    private val callbacks = mutableListOf<Runnable>()
    private var generation = 0
    private var activePriority = -1
    private var released = false

    /** A higher-priority cue may interrupt the current pattern; equal/lower cues cannot overlap it. */
    fun alert(event: AlertEvent) {
        handler.post {
            if (released) return@post
            val priority = event.level.priority
            if (priority <= activePriority) return@post

            cancelCurrentOnMain()
            activePriority = priority
            val token = generation
            val pulses = pattern(event)
            pulses.forEach { pulse ->
                val callback = Runnable {
                    if (!released && token == generation) {
                        tone.startTone(pulse.toneType, pulse.durationMs)
                    }
                }
                callbacks += callback
                handler.postDelayed(callback, pulse.delayMs)
            }
            val finishAt = (pulses.maxOfOrNull { it.delayMs + it.durationMs } ?: 0L) + 80L
            val finish = Runnable {
                if (!released && token == generation) {
                    tone.stopTone()
                    callbacks.clear()
                    activePriority = -1
                }
            }
            callbacks += finish
            handler.postDelayed(finish, finishAt)
        }
    }

    /** Stops any pending or playing tone, for mute and lifecycle teardown. */
    fun cancel() {
        handler.post { if (!released) cancelCurrentOnMain() }
    }

    private fun cancelCurrentOnMain() {
        generation++
        callbacks.forEach(handler::removeCallbacks)
        callbacks.clear()
        tone.stopTone()
        activePriority = -1
    }

    private fun pattern(event: AlertEvent): List<Pulse> {
        val toneType = when (event.kind) {
            HazardKind.PEDESTRIAN, HazardKind.TWO_WHEELER -> ToneGenerator.TONE_DTMF_9
            HazardKind.FRONT_CAR -> ToneGenerator.TONE_DTMF_1
            HazardKind.GREEN_LIGHT -> ToneGenerator.TONE_DTMF_5
        }
        return when (event.level) {
            AlertLevel.INFO -> listOf(Pulse(0L, toneType, 180))
            AlertLevel.WARNING -> listOf(
                Pulse(0L, toneType, 140),
                Pulse(260L, toneType, 140),
            )
            AlertLevel.URGENT -> (0 until 5).map { index ->
                Pulse(index * 190L, toneType, 110)
            }
        }
    }

    fun release() {
        handler.post {
            if (released) return@post
            cancelCurrentOnMain()
            released = true
            tone.release()
        }
    }

    private val AlertLevel.priority: Int
        get() = when (this) {
            AlertLevel.INFO -> 0
            AlertLevel.WARNING -> 1
            AlertLevel.URGENT -> 2
        }
}
