package com.multistream.cam.engine

import android.media.MediaCodec
import android.media.MediaFormat
import java.nio.ByteBuffer

enum class SinkState { STARTING, ACTIVE, ERROR }

/** Receives encoded audio/video. Implementations must copy buffers they keep. */
interface MediaSink {
    fun onVideoFormat(format: MediaFormat)
    fun onAudioFormat(format: MediaFormat)
    fun onVideo(buf: ByteBuffer, info: MediaCodec.BufferInfo)
    fun onAudio(buf: ByteBuffer, info: MediaCodec.BufferInfo)
    fun stop()
    /** Human readable status (Hebrew) for the UI. */
    fun status(): String
    /** True when something is wrong (shown in red). */
    fun hasError(): Boolean
    fun state(): SinkState
}
