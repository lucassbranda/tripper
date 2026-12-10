package com.example.opendash.dash.video

/** Logical viewport inside the unchanged 526x300 opaque H264 stream. */
object ProjectionLayout {
    data class Viewport(val left: Float, val top: Float, val scale: Float)
    fun viewport(width: Int, height: Int, reduced: Boolean): Viewport {
        if (!reduced) return Viewport(0f, 0f, 1f)
        val scale = 0.70f
        return Viewport((width-width*scale)/2f, height-height*scale-8f, scale)
    }
}
