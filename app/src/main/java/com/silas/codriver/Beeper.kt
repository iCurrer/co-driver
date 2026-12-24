package com.silas.codriver

import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper

/**
 * 分级警报声：不用语音，用节奏+音高区分。
 * 紧急=急促连滴，警告=双滴，提示=单声；行人高音，前车低音。
 */
class Beeper(volume: Int = 100) {
    private var tone = ToneGenerator(AudioManager.STREAM_ALARM, volume.coerceIn(0, 100))

    fun setVolume(volume: Int) {
        tone.release()
        tone = ToneGenerator(AudioManager.STREAM_ALARM, volume.coerceIn(0, 100))
    }
    private val handler = Handler(Looper.getMainLooper())

    fun alert(event: AlertEvent) {
        // 行人/两轮车高音，前车低音，绿灯中音
        val toneType = when (event.kind) {
            HazardKind.PEDESTRIAN, HazardKind.TWO_WHEELER -> ToneGenerator.TONE_DTMF_9
            HazardKind.FRONT_CAR -> ToneGenerator.TONE_DTMF_1
            HazardKind.GREEN_LIGHT -> ToneGenerator.TONE_DTMF_5
        }
        when (event.level) {
            AlertLevel.INFO -> beep(toneType, 180)
            AlertLevel.WARNING -> {
                beep(toneType, 140)
                handler.postDelayed({ beep(toneType, 140) }, 220)
            }
            AlertLevel.URGENT -> {
                repeat(5) { i ->
                    handler.postDelayed({ beep(toneType, 110) }, i * 170L)
                }
            }
        }
    }

    private fun beep(toneType: Int, durationMs: Int) {
        tone.startTone(toneType, durationMs)
    }

    fun release() {
        handler.removeCallbacksAndMessages(null)
        tone.release()
    }
}
