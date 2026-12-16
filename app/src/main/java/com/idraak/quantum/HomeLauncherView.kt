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
    private val voiceIndicatorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val themePreferences =
        context.getSharedPreferences("idraak_settings", Context.MODE_PRIVATE)
    // Read the saved theme when drawing so a theme changed in Settings is
    // reflected when the launcher becomes visible again.
    private val themeBackground: Int
        get() = themePreferences.getInt("background", Color.rgb(5, 10, 23))
    private var avatarMovie: Movie? = loadAvatarMovie()
    private var movieStartedAt = SystemClock.uptimeMillis()
    private var backgroundBitmap: Bitmap? = if (avatarMovie == null) loadBackground() else null
    private val avatarPreferenceListener =
        android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "avatar_animation_set") {
                avatarMovie = loadAvatarMovie()
                movieStartedAt = SystemClock.uptimeMillis()
                invalidate()
            }
        }

    init {
        themePreferences.registerOnSharedPreferenceChangeListener(avatarPreferenceListener)
    }

    // Retained for command-state compatibility; spoken progress is not painted on the home.
    @Volatile private var currentMode: String = "idle"

    fun setState(nextMode: String, text: String) {
        // The command processor reports lifecycle states (executing/completed/error),
        // while voice callbacks report speaking/listening. Normalize both vocabularies
        // into the six authored avatar poses; never cycle through emotions at random.
        currentMode = normalizeAvatarMode(nextMode, text)
        invalidate()
    }

    private fun normalizeAvatarMode(mode: String, detail: String): String {
        val value = mode.trim().lowercase(java.util.Locale.ROOT)
            .replace('-', '_').replace(' ', '_')
        return when (value) {
            "speaking", "speak", "tts", "talking" -> "speaking"
            "happy", "laughing", "joy", "success", "successful", "completed",
            "complete", "command_completed", "done" -> "happy"
            "greeting", "greet", "wave", "welcoming", "welcome" -> "greeting"
            "sad", "concerned", "error", "failed", "failure", "rejected" -> "sad"
            "thinking", "processing", "executing", "working", "analyzing" -> "thinking"
            "listening", "listening_for_command" -> "listening"
            else -> "idle"
        }
    }

    private fun avatarFrameIndex(mode: String, selectedSet: String): Int {
        // Combined is a true 12-frame sequence: six expressions followed by
        // six natural gestures. Select the matching authored expression pose.
        if (selectedSet == "combined") {
            return when (mode) {
                "speaking" -> 2
                "happy" -> 4
                "greeting" -> 6
                "sad" -> 8
                "thinking" -> 10
                else -> 0
            }
        }
        if (selectedSet == "set2") {
            // Natural-movement set: gestures are tied to assistant state.
            return when (mode) {
                "speaking" -> 1
                "happy" -> 2
                "greeting" -> 5
                "sad" -> 3
                "thinking" -> 4
                else -> 0
            }
        }
        // Set 1: normal, speaking, happy/laughing, greeting/wave,
        // sad/concerned, and thinking.
        return when (mode) {
            "speaking" -> 1
            "happy" -> 2
            "greeting" -> 3
            "sad" -> 4
            "thinking" -> 5
            else -> 0
        }
    }

    private fun loadAvatarMovie(): Movie? {
        val selectedSet = themePreferences.getString("avatar_animation_set", "combined")
            ?.takeIf { it in setOf("set1", "set2", "combined", "portrait") } ?: "combined"
        val id = resources.getIdentifier(
            "idraak_avatar_$selectedSet",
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
            val selectedSet = themePreferences.getString("avatar_animation_set", "combined")
                ?.takeIf { it in setOf("set1", "set2", "combined", "portrait") } ?: "combined"
            val frameIndex = avatarFrameIndex(currentMode, selectedSet)
            // Portrait loops continuously. Set 1/Set 2 contain six states;
            // Combined contains twelve (six expressions + six movement poses).
            val frameCount = if (selectedSet == "combined") 12L else 6L
            val elapsed = if (selectedSet == "portrait") {
                (SystemClock.uptimeMillis() - movieStartedAt) % duration
            } else {
                ((duration.toLong() * frameIndex) / frameCount + 1L)
                    .coerceAtMost(duration.toLong() - 1L)
            }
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
            drawVoiceIndicator(canvas, w, h)
            // GIF playback is independent of voice state; keep natural idle animation alive.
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
        drawVoiceIndicator(canvas, w, h)
        if (currentMode != "idle") postInvalidateDelayed(33L)
    }

    /**
     * A small animated voice-state HUD keeps the text-free launcher responsive to
     * listening, processing, speaking and error callbacks. The original artwork
     * remains fully visible and is never cropped or replaced.
     */
    private fun drawVoiceIndicator(canvas: Canvas, w: Float, h: Float) {
        val state = currentMode
        if (state == "idle") return

        val density = resources.displayMetrics.density
        val centerX = w / 2f
        val centerY = h * 0.88f
        val phase = (SystemClock.uptimeMillis() % 900L) / 900f
        val pulse = 0.5f + 0.5f * kotlin.math.sin(phase * Math.PI * 2.0).toFloat()
        val color = when (state) {
            "speaking" -> Color.rgb(55, 220, 255)
            "listening" -> Color.rgb(65, 255, 165)
            "processing", "thinking" -> Color.rgb(70, 150, 255)
            "happy" -> Color.rgb(255, 205, 75)
            "sad", "error" -> Color.rgb(255, 90, 105)
            else -> Color.rgb(55, 220, 255)
        }

        voiceIndicatorPaint.color = color
        voiceIndicatorPaint.alpha = 105 + (pulse * 110f).toInt()
        voiceIndicatorPaint.strokeWidth = 1.6f * density
        canvas.drawCircle(centerX, centerY, (15f + pulse * 5f) * density, voiceIndicatorPaint)
        voiceIndicatorPaint.alpha = 150
        canvas.drawCircle(centerX, centerY, 9f * density, voiceIndicatorPaint)

        voiceIndicatorPaint.style = Paint.Style.FILL
        val barWidth = 3f * density
        val gap = 5f * density
        for (index in -4..4) {
            val strength = 0.25f + 0.75f *
                kotlin.math.abs(kotlin.math.sin((phase * 2.0 * Math.PI) + index * 0.62)).toFloat()
            val barHeight = (5f + strength * 13f) * density
            val left = centerX + index * (barWidth + gap) - barWidth / 2f
            canvas.drawRoundRect(
                left,
                centerY + 29f * density - barHeight / 2f,
                left + barWidth,
                centerY + 29f * density + barHeight / 2f,
                barWidth,
                barWidth,
                voiceIndicatorPaint
            )
        }
        voiceIndicatorPaint.style = Paint.Style.STROKE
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

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // A view can be detached and reattached by a parent without being recreated.
        // Reload released assets so the same instance remains visually complete.
        themePreferences.registerOnSharedPreferenceChangeListener(avatarPreferenceListener)
        if (avatarMovie == null && backgroundBitmap == null) {
            avatarMovie = loadAvatarMovie()
            if (avatarMovie == null) backgroundBitmap = loadBackground()
            movieStartedAt = SystemClock.uptimeMillis()
        }
    }

    override fun onDetachedFromWindow() {
        // MainActivity can rebuild the dashboard when returning from Settings.
        // Release the full-resolution bitmap immediately instead of waiting for
        // a later GC cycle to reclaim its native pixel buffer.
        backgroundBitmap?.let { bitmap ->
            if (!bitmap.isRecycled) bitmap.recycle()
        }
        backgroundBitmap = null
        avatarMovie = null
        themePreferences.unregisterOnSharedPreferenceChangeListener(avatarPreferenceListener)
        super.onDetachedFromWindow()
    }
}
