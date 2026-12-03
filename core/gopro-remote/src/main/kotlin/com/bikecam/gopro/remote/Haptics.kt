package com.bikecam.gopro.remote

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/** Vibrações de confirmação, diferentes para dar para sentir sem olhar (com luva, no guidão). */
internal class Haptics(context: Context) {
    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        context.getSystemService(VibratorManager::class.java)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Vibrator::class.java)
    }

    /** Uma vibração longa. */
    fun started() = pattern(0, 600)

    /** Duas curtas. */
    fun stopped() = pattern(0, 150, 120, 150)

    /** Uma bem curta. */
    fun tick() = pattern(0, 80)

    /** Três curtas e rápidas. */
    fun failed() = pattern(0, 80, 80, 80, 80, 80)

    private fun pattern(vararg timings: Long) {
        val v = vibrator ?: return
        if (!v.hasVibrator()) return
        v.vibrate(VibrationEffect.createWaveform(timings, -1))
    }
}
