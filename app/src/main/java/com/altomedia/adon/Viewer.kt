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

/** Hosts the relay socket. Both the always-on sync service and the accessibility service can own it. */
interface RelayHost {
    fun onRelayOpen(c: Viewer)
    fun onRelayText(c: Viewer, msg: String)
    fun onRelayClosed(c: Viewer)
}

/** Whoever is currently able to push encoded video to the viewers. */
interface VideoSink {
    fun broadcastVideo(msg: ByteArray, key: Boolean)
    fun broadcastConfig(msg: ByteArray)

    /** JPEG frame: [5][jpeg bytes]. Needs no encoder and works on every device. */
    fun broadcastJpeg(msg: ByteArray)
}
