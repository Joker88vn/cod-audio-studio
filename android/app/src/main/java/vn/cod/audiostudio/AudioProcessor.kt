package vn.cod.audiostudio

import android.content.ContentValues
import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.nio.ByteOrder
import kotlin.math.roundToInt

object AudioProcessor {
    const val FOLDER = "COD Audio Studio"

    fun tag(speed: Int, pitch: Int) = "_x${speed}_${if (pitch > 0) "+" else ""}${pitch}st"

    /** Giải mã file nguồn → đổi tốc độ/cao độ → WAV trong Music/COD Audio Studio. Trả về Uri file WAV. */
    fun process(ctx: Context, src: Uri, displayName: String, speed: Int, pitch: Int, onProgress: (Int) -> Unit): Uri {
        val base = displayName.substringBeforeLast('.') + tag(speed, pitch)
        val tmp = File(ctx.cacheDir, "proc_${System.nanoTime()}.wav")
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        var writer: WavSonicWriter? = null
        try {
            ex.setDataSource(ctx, src, null)
            val track = (0 until ex.trackCount).firstOrNull {
                ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: error("File không có âm thanh")
            ex.selectTrack(track)
            val fmt = ex.getTrackFormat(track)
            val mime = fmt.getString(MediaFormat.KEY_MIME)!!
            val durationUs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) else 0L
            var rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var encoding = AudioFormat.ENCODING_PCM_16BIT

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(fmt, null, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var stereo = ShortArray(0)
            var lastPct = -1

            while (!outputDone) {
                if (!inputDone) {
                    val ii = codec.dequeueInputBuffer(10_000)
                    if (ii >= 0) {
                        val ib = codec.getInputBuffer(ii)!!
                        val n = ex.readSampleData(ib, 0)
                        if (n < 0) {
                            codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(ii, 0, n, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val oi = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val of = codec.outputFormat
                        rate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        if (of.containsKey(MediaFormat.KEY_PCM_ENCODING)) encoding = of.getInteger(MediaFormat.KEY_PCM_ENCODING)
                    }
                    oi >= 0 -> {
                        if (writer == null) writer = WavSonicWriter(tmp, rate, speed.toFloat(), pitch)
                        val ob = codec.getOutputBuffer(oi)!!.order(ByteOrder.LITTLE_ENDIAN)
                        ob.position(info.offset); ob.limit(info.offset + info.size)
                        val frames: Int
                        if (encoding == AudioFormat.ENCODING_PCM_FLOAT) {
                            val fb = ob.asFloatBuffer()
                            frames = fb.remaining() / channels
                            if (stereo.size < frames * 2) stereo = ShortArray(frames * 2)
                            for (f in 0 until frames) {
                                val l = fb.get(f * channels)
                                val r = if (channels > 1) fb.get(f * channels + 1) else l
                                stereo[f * 2] = (l.coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
                                stereo[f * 2 + 1] = (r.coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
                            }
                        } else {
                            val sb = ob.asShortBuffer()
                            frames = sb.remaining() / channels
                            if (stereo.size < frames * 2) stereo = ShortArray(frames * 2)
                            for (f in 0 until frames) {
                                val l = sb.get(f * channels)
                                stereo[f * 2] = l
                                stereo[f * 2 + 1] = if (channels > 1) sb.get(f * channels + 1) else l
                            }
                        }
                        writer.write(stereo, frames)
                        codec.releaseOutputBuffer(oi, false)
                        if (durationUs > 0) {
                            val pct = (info.presentationTimeUs * 100 / durationUs).toInt().coerceIn(0, 99)
                            if (pct != lastPct) { lastPct = pct; onProgress(pct) }
                        }
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                }
            }
            (writer ?: error("Không giải mã được file")).finish()
            writer = null
            return saveToMusic(ctx, tmp, "$base.wav")
        } catch (e: Throwable) {
            writer?.abort()
            throw e
        } finally {
            try { codec?.stop() } catch (_: Throwable) {}
            codec?.release()
            ex.release()
            tmp.delete()
        }
    }

    private fun saveToMusic(ctx: Context, file: File, name: String): Uri {
        val cr = ctx.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, name)
            put(MediaStore.Audio.Media.MIME_TYPE, "audio/wav")
            put(MediaStore.Audio.Media.RELATIVE_PATH, Environment.DIRECTORY_MUSIC + "/" + FOLDER)
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val uri = cr.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values) ?: error("Không lưu được vào thư mục Music")
        try {
            cr.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out, 1 shl 16) } }
            cr.update(uri, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null)
            return uri
        } catch (e: Throwable) {
            cr.delete(uri, null, null)
            throw e
        }
    }

    fun displayName(ctx: Context, uri: Uri): String {
        ctx.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) return it.getString(0) ?: "audio"
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "audio"
    }
}
