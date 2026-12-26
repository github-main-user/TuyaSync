package app.tuyasync.android

import android.os.Build
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.VibrationEffect.Composition.PRIMITIVE_CLICK
import android.os.VibrationEffect.Composition.PRIMITIVE_LOW_TICK
import android.os.VibratorManager
import android.view.HapticFeedbackConstants as Haptic
import android.view.View
import androidx.annotation.RequiresApi
import app.tuyasync.android.ui.Feedback
import kotlin.math.abs

class TouchFeedback(private val view: View) : Feedback {
    private val texture = if (Build.VERSION.SDK_INT >= 33) SliderTexture(view) else null

    override fun click(toggleTo: Boolean?) {
        val effect = when {
            Build.VERSION.SDK_INT < 34 -> Haptic.CLOCK_TICK
            toggleTo == true -> Haptic.TOGGLE_ON
            toggleTo == false -> Haptic.TOGGLE_OFF
            else -> Haptic.SEGMENT_TICK
        }
        view.performHapticFeedback(effect)
    }

    override fun threshold() {
        view.performHapticFeedback(if (Build.VERSION.SDK_INT >= 34) Haptic.GESTURE_THRESHOLD_ACTIVATE else Haptic.VIRTUAL_KEY)
    }

    override fun slider(): (Float, Float) -> Unit {
        var last = -1f
        var lastTime = 0L
        return move@{ position, width ->
            if (!view.isHapticFeedbackEnabled || position == last) return@move
            val now = SystemClock.uptimeMillis()
            val elapsed = (now - lastTime).coerceAtLeast(1)
            val distance = abs(position - last)
            val edge = position == 0f || position == 1f
            if (!edge && (distance < 0.015f || elapsed < (texture?.interval ?: 40))) return@move
            val speed = if (last < 0) 0f else (distance * width / (2f * elapsed)).coerceAtMost(1f)
            if (Build.VERSION.SDK_INT >= 33 && texture != null && texture.supported) {
                texture.play(position, speed, edge)
            } else {
                view.performHapticFeedback(when {
                    edge -> Haptic.VIRTUAL_KEY
                    Build.VERSION.SDK_INT >= 34 -> Haptic.SEGMENT_FREQUENT_TICK
                    else -> Haptic.CLOCK_TICK
                })
            }
            lastTime = now
            last = position
        }
    }
}

@RequiresApi(33)
private class SliderTexture(view: View) {
    private val vibrator = view.context.getSystemService(VibratorManager::class.java).defaultVibrator
    private val attributes = VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH)
    val supported = vibrator.areAllPrimitivesSupported(PRIMITIVE_LOW_TICK, PRIMITIVE_CLICK)
    private val ticks = 5
    val interval = if (supported) vibrator.getPrimitiveDurations(PRIMITIVE_LOW_TICK).first().coerceAtLeast(6) * ticks else 40

    fun play(position: Float, speed: Float, edge: Boolean) {
        val effect = VibrationEffect.startComposition()
        if (edge) {
            effect.addPrimitive(PRIMITIVE_CLICK, 0.15f + 0.85f * speed * speed)
        } else {
            val strength = 0.04f + 0.16f * position * position + 0.15f * speed * speed
            repeat(ticks) { effect.addPrimitive(PRIMITIVE_LOW_TICK, strength) }
        }
        vibrator.vibrate(effect.compose(), attributes)
    }
}
