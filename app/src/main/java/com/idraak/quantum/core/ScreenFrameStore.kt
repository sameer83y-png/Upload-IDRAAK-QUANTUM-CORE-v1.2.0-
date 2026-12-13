package com.idraak.quantum.core

import android.graphics.Bitmap

/** In-memory hand-off for screen frames. Frames are never written to disk or uploaded. */
object ScreenFrameStore {
    private var latestFrame: Bitmap? = null
    @Volatile var isCapturing: Boolean = false
        private set
    @Volatile var lastFrameTimestamp: Long = 0L
        private set

    @Synchronized
    internal fun publish(frame: Bitmap) {
        val previous = latestFrame
        latestFrame = frame
        lastFrameTimestamp = System.currentTimeMillis()
        previous?.takeIf { it !== frame && !it.isRecycled }?.recycle()
    }

    /** Returns an owned copy. The caller must recycle it when finished. */
    @Synchronized
    fun copyLatestFrame(): Bitmap? {
        val frame = latestFrame ?: return null
        if (frame.isRecycled) return null
        return frame.copy(Bitmap.Config.ARGB_8888, false)
    }

    @Synchronized
    internal fun setCapturing(active: Boolean) {
        isCapturing = active
        if (!active) clearFrame()
    }

    @Synchronized
    private fun clearFrame() {
        val previous = latestFrame
        latestFrame = null
        lastFrameTimestamp = 0L
        if (previous != null && !previous.isRecycled) previous.recycle()
    }
}
