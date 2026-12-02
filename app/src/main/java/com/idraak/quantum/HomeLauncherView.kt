package com.idraak.quantum

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Movie
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import kotlin.math.min

/**
 * Clean, text-free Idraak home surface.
 *
 * When the original avatar GIF is added as res/raw/idraak_avatar_animation.gif,
 * it is played here without an extra dashboard or text overlay. Until then the
 * existing supplied portrait JPG remains the safe fallback.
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
    private var avatarMovie: Movie? = loadAvatarMovie()
    private var movieStartedAt = SystemClock.uptimeMillis()
    private var backgroundBitmap: Bitmap? = if (avatarMovie == null) loadBackground() else null

    // Retained for command-state compatibility; spoken progress is not painted on the home.
    @Volatile private var currentMode: String = "idle"

    fun setState(nextMode: String, text: String) {
        currentMode = nextMode.lowercase().take(20)
        invalidate()
    }

    private fun loadAvatarMovie(): Movie? {
        val id = resources.getIdentifier(
            "idraak_avatar_animation",
            "raw",
            context.packageName
        )
        if (id == 0) return null
        return try {
            resources.openRawResource(id).use { Movie.decodeStream(it) }
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(
                context.applicationContext,
                "launcher.avatar_animation_load",
                error
            )
            null
        }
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
        val movie = avatarMovie
        if (movie != null && movie.width() > 0 && movie.height() > 0) {
            val duration = movie.duration().takeIf { it > 0 } ?: 1000
            val elapsed = (SystemClock.uptimeMillis() - movieStartedAt) % duration
            movie.setTime(elapsed.toInt())
            val scale = min(w / movie.width(), h / movie.height())
            val drawWidth = movie.width() * scale
            val drawHeight = movie.height() * scale
            val left = (w - drawWidth) / 2f
            val top = (h - drawHeight) / 2f
            canvas.save()
            canvas.translate(left, top)
            canvas.scale(scale, scale)
            movie.draw(canvas, 0f, 0f, paint)
            canvas.restore()
            postInvalidateDelayed(33L)
            return
        }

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
    }
}
