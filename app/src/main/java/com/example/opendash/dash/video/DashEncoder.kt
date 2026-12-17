package com.example.opendash.dash.video

import android.graphics.Canvas
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.view.Surface
import com.example.opendash.util.DebugLog

/**
 * MediaCodec H.264 encoder for the Tripper Dash stream:
 *   526 x 300, adaptive 2-30 fps (experimental above 4), Baseline L4.1, 1-second IDR interval.
 *
 * [FPS] is the maximum encoder hint. The frame loop feeds 4 fps while moving and
 * throttles to 2 fps when stopped, matching the stable RE projection envelope.
 * The hardware encoder auto-timestamps each frame from the input surface, so the
 * variable feed rate is fine. Tiny resolution → still far under the OLED-projection
 * draw this whole project exists to avoid.
 *
 * Frames are drawn with Android Canvas via the input Surface's hardware
 * canvas — call [renderFrame] with a draw lambda, then [drain] to pull
 * encoded NAL data out.
 *
 * @param onEncodedData  called with (annexBBytes, presentationTimeUs) for each complete output buffer.
 */
class DashEncoder(
    private val onEncodedData: (ByteArray, Long) -> Unit,
    private val mode: FrameRateMode = FrameRateMode.COMPATIBILITY,
) {
    companion object {
        const val WIDTH   = 526
        const val HEIGHT  = 300
        const val FPS     = 4
        const val BITRATE = 200_000
        private const val MIME = MediaFormat.MIMETYPE_VIDEO_AVC
        private const val MAX_DRAIN_BUFFERS = 16
        private const val TAG = "DashEncoder"
    }

    private var codec: MediaCodec? = null
    private var inputSurface: Surface? = null
    private val bufferInfo = MediaCodec.BufferInfo()
    private var partial: java.io.ByteArrayOutputStream? = null
    private var partialPtsUs = 0L

    fun prepare() {
        val format = MediaFormat.createVideoFormat(MIME, WIDTH, HEIGHT).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, mode.bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, mode.maxFps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            setInteger(MediaFormat.KEY_PROFILE,
                MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
            setInteger(MediaFormat.KEY_LEVEL,
                MediaCodecInfo.CodecProfileLevel.AVCLevel41)
        }
        // Prefer an explicit HARDWARE AVC encoder — a software fallback runs the
        // CPU hot, which is exactly what this whole project exists to avoid.
        val name = selectHardwareEncoder(format)
        if (mode != FrameRateMode.COMPATIBILITY && name == null) error("Hardware encoder unavailable for selected FPS")
        val c = if (name != null) MediaCodec.createByCodecName(name) else MediaCodec.createEncoderByType(MIME)
        codec = c
        try {
            DebugLog.i(TAG) { "Encoder: ${c.name}" }
            c.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            inputSurface = c.createInputSurface()
            c.start()
        } catch (e: Exception) {
            release()
            throw e
        }
    }

    /** Find a hardware AVC encoder that supports this format; null → let the OS pick. */
    private fun selectHardwareEncoder(format: MediaFormat): String? {
        val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        // First try true hardware-accelerated encoders (API 29+ flag).
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            for (info in list.codecInfos) {
                if (!info.isEncoder) continue
                if (!info.supportedTypes.any { it.equals(MIME, true) }) continue
                if (info.isHardwareAccelerated && !info.isSoftwareOnly &&
                    runCatching { info.getCapabilitiesForType(MIME).isFormatSupported(format) }.getOrDefault(false)) {
                    return info.name
                }
            }
        }
        // Avoid hot software encoding for experimental rates.
        if (mode != FrameRateMode.COMPATIBILITY) return null
        // Fallback: the OS-preferred encoder for this format.
        return runCatching { list.findEncoderForFormat(format) }.getOrNull()
    }

    /** Draw one frame into the encoder via hardware canvas. */
    fun renderFrame(draw: (Canvas) -> Unit) {
        val surface = inputSurface ?: error("Encoder surface unavailable")
        val canvas = surface.lockHardwareCanvas()
        try {
            draw(canvas)
        } finally {
            surface.unlockCanvasAndPost(canvas)
        }
    }

    /** Pull all available encoded buffers; call after every [renderFrame]. */
    fun drain() {
        val codec = codec ?: return
        val info = bufferInfo
        repeat(MAX_DRAIN_BUFFERS) {
            val idx = codec.dequeueOutputBuffer(info, 0L)
            when {
                idx == MediaCodec.INFO_TRY_AGAIN_LATER -> return
                idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> Unit // SPS/PPS come as CODEC_CONFIG buffer
                idx >= 0 -> {
                    val buf = codec.getOutputBuffer(idx) ?: run {
                        codec.releaseOutputBuffer(idx, false); return@repeat
                    }
                    // Pass EVERY buffer through, including CODEC_CONFIG (SPS/PPS) — the
                    // NAL processor needs the parameter sets to bundle them with each IDR,
                    // otherwise the dash can't initialise its decoder and times out.
                    if (info.size > 0) {
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        val data = ByteArray(info.size).also { buf.get(it) }
                        // Some encoders split a frame across several output buffers.
                        if ((info.flags and MediaCodec.BUFFER_FLAG_PARTIAL_FRAME) != 0) {
                            val pending = partial ?: java.io.ByteArrayOutputStream().also { partial=it; partialPtsUs=info.presentationTimeUs }
                            pending.write(data)
                            if(pending.size()>2*1024*1024) { partial=null; error("Incomplete encoded frame too large") }
                        } else {
                            val pending=partial
                            if(pending!=null) {
                                pending.write(data); partial=null
                                onEncodedData(pending.toByteArray(),partialPtsUs)
                            } else onEncodedData(data,info.presentationTimeUs)
                        }
                    }
                    codec.releaseOutputBuffer(idx, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return
                }
            }
        }
    }

    /** Request a fresh IDR when projection resumes; encoder format is unchanged. */
    fun requestSyncFrame() {
        codec?.setParameters(android.os.Bundle().apply {
            putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
        })
    }

    fun release() {
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        codec = null
        partial=null
        inputSurface?.release(); inputSurface = null
    }
}
