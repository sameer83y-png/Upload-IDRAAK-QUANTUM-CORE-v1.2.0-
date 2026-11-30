package com.idraak.quantum

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import kotlin.math.min

/**
 * Clean, text-free Idraak home surface.
 *
 * The supplied original launcher artwork is drawn without a HUD, tint, crop, or
 * text overlay so the avatar artwork remains the visual focus. Launcher controls
 * are added as separate movable views by MainActivity.
 */
class HomeLauncherView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        isFilterBitmap = true
        isDither = true
    }
    private val themePreferences =
        context.getSharedPreferences("idraak_settings", Context.MODE_PRIVATE)
    private val themeBackground =
        themePreferences.getInt("background", Color.rgb(5, 10, 23))
    private var backgroundBitmap: Bitmap? = loadBackground()

    // Retained for command-state compatibility; the clean home surface shows no text.
    @Volatile private var currentMode: String = "idle"

    fun setState(nextMode: String, text: String) {
        currentMode = nextMode.lowercase().take(20)
        // Spoken progress is delivered through Urdu TTS, not painted over the avatar.
        invalidate()
    }

    private fun loadBackground(): Bitmap? {
        val id = resources.getIdentifier(
            "idraak_home_background",
            "drawable",
            context.packageName
        )
        if (id == 0) return null
        return try {
            BitmapFactory.decodeResource(resources, id)
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(
                context.applicationContext,
                "launcher.background_load",
                error
            )
            null
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        canvas.drawColor(themeBackground)
        val image = backgroundBitmap
        if (image != null && !image.isRecycled) {
            // Preserve the complete supplied portrait artwork; never crop the avatar.
            val scale = min(w / image.width, h / image.height)
            val drawWidth = image.width * scale
            val drawHeight = image.height * scale
            val destination = RectF(
                (w - drawWidth) / 2f,
                (h - drawHeight) / 2f,
                (w + drawWidth) / 2f,
                (h + drawHeight) / 2f
            )
            canvas.drawBitmap(image, null, destination, paint)
        } else {
            paint.shader = LinearGradient(
                0f,
                0f,
                w,
                h,
                intArrayOf(
                    themeBackground,
                    Color.rgb(
                        Color.red(themeBackground) / 2,
                        Color.green(themeBackground) / 2,
                        Color.blue(themeBackground) / 2
                    )
                ),
                null,
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, 0f, w, h, paint)
            paint.shader = null
            drawFallbackCity(canvas, w, h)
        }
    }

    private fun drawFallbackCity(canvas: Canvas, w: Float, h: Float) {
        paint.color = 0x5530BFFF
        paint.strokeWidth = 1.2f
        val step = w / 12f
        for (i in 0..11) {
            val x = i * step
            val top = h * (0.12f + ((i * 17) % 35) / 100f)
            canvas.drawRect(x, top, x + step * 0.55f, h * 0.78f, paint)
        }
        paint.color = 0xAA12DFFF.toInt()
        canvas.drawLine(0f, h * 0.52f, w, h * 0.48f, paint)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        // The activity owns no audio resources through this view.
    }
}
