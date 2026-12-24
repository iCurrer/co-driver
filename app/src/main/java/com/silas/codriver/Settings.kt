package com.silas.codriver

import android.content.Context

/** 用户设置：灵敏度三档 + 警报音量，SharedPreferences 持久化。 */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("codriver", Context.MODE_PRIVATE)

    /** 0=低（少误报）1=标准 2=高（更早报） */
    var sensitivity: Int
        get() = prefs.getInt("sensitivity", 1)
        set(v) = prefs.edit().putInt("sensitivity", v).apply()

    /** 警报音量 0..100 */
    var volume: Int
        get() = prefs.getInt("volume", 100)
        set(v) = prefs.edit().putInt("volume", v.coerceIn(0, 100)).apply()

    /** 按灵敏度生成 AlertEngine：高灵敏度降低速度/增长率阈值。 */
    fun createEngine(): AlertEngine = when (sensitivity) {
        0 -> AlertEngine(
            pedestrianApproachSpeed = 0.09f,
            carAreaGrowthRate = 0.75f, carAreaGrowthUrgentRate = 1.40f,
        )
        2 -> AlertEngine(
            pedestrianApproachSpeed = 0.04f,
            carAreaGrowthRate = 0.40f, carAreaGrowthUrgentRate = 0.85f,
        )
        else -> AlertEngine()
    }
}
