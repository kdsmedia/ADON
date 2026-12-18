package com.altomedia.adon

/**
 * What the control code needs from one connection. The local player and the relay both
 * implement it, so gestures, typing and video frames have exactly one code path.
 */
interface Viewer {
    val addr: String
    var liveWidth: Int
    var kbps: Int
    var fps: Int
    var lastFrameCrc: Long

    fun send(text: String)
    fun sendBin(data: ByteArray)

    /** Returns false when this viewer needs a keyframe before it can show anything. */
    fun queueVideo(data: ByteArray, key: Boolean, config: Boolean): Boolean
}
