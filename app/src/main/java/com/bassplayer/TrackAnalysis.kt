package com.bassplayer

import android.content.Context
import android.content.SharedPreferences
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import org.json.JSONObject
import java.nio.ByteOrder
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

data class TrackAnalysis(
    val songId: Long,
    val bpm: Float = 0f,
    val keyName: String = "",
    val camelot: String = "",
    val bassIntensity: Float = 0f,
    val loudnessDb: Float = -14f,
    val peakDb: Float = 0f,
    val analyzedAt: Long = System.currentTimeMillis()
) {
    /** Safe gain toward -14 dBFS RMS, capped and peak-aware. */
    fun normalizationGainDb(): Float {
        val desired = (-14f - loudnessDb).coerceIn(-12f, 8f)
        val peakHeadroom = -1f - peakDb
        return min(desired, peakHeadroom).coerceIn(-12f, 8f)
    }
}

object AudioMath {
    fun rmsDb(samples: FloatArray): Float {
        if (samples.isEmpty()) return -60f
        var sum = 0.0
        samples.forEach { sum += it * it }
        val rms = sqrt(sum / samples.size)
        return if (rms <= 0.0) -60f else (20.0 * log10(rms)).toFloat()
    }
    fun peakDb(samples: FloatArray): Float {
        val peak = samples.maxOfOrNull { abs(it) } ?: 0f
        return if (peak <= 0f) -60f else (20.0 * log10(peak.toDouble())).toFloat()
    }

    /** Bass energy ratio using a one-pole low-pass around 120 Hz. */
    fun bassIntensity(samples: FloatArray, sampleRate: Int): Float {
        if (samples.size < 1024 || sampleRate <= 0) return 0f
        val alpha = (2.0 * PI * 120.0 / sampleRate).coerceIn(0.001, 0.5)
        var low = 0.0
        var lowEnergy = 0.0
        var totalEnergy = 0.0
        samples.forEach { sample ->
            low += alpha * (sample - low)
            lowEnergy += low * low
            totalEnergy += sample * sample
        }
        if (totalEnergy <= 0.0) return 0f
        // Low-pass energy is naturally smaller; scale into a useful 0..1 score.
        return (sqrt(lowEnergy / totalEnergy) * 1.65).toFloat().coerceIn(0f, 1f)
    }

    fun estimateBpm(samples: FloatArray, sampleRate: Int): Float {
        if (samples.size < sampleRate * 8) return 0f
        val hop = max(256, sampleRate / 100) // 10 ms envelope
        val frames = samples.size / hop
        if (frames < 800) return 0f
        val energy = FloatArray(frames)
        for (frame in 0 until frames) {
            var sum = 0.0
            val start = frame * hop
            for (i in start until min(samples.size, start + hop)) sum += samples[i] * samples[i]
            energy[frame] = sqrt(sum / hop).toFloat()
        }
        val onset = FloatArray(frames)
        var mean = 0.0
        for (i in 1 until frames) {
            onset[i] = max(0f, energy[i] - energy[i - 1])
            mean += onset[i]
        }
        mean /= frames
        for (i in onset.indices) onset[i] = max(0f, onset[i] - mean.toFloat() * 0.35f)
        val envelopeRate = sampleRate.toDouble() / hop
        var bestBpm = 0.0
        var bestScore = -1.0
        var bpm = 70.0
        while (bpm <= 180.0) {
            val lag = (60.0 * envelopeRate / bpm).toInt()
            if (lag in 20 until frames / 2) {
                var score = 0.0
                var count = 0
                var i = lag
                while (i < frames) {
                    score += onset[i] * onset[i - lag]
                    count++
                    i++
                }
                if (count > 0) score /= count
                // Mild preference against double-time errors in bass music.
                val weighted = score * when {
                    bpm in 120.0..160.0 -> 1.08
                    bpm in 85.0..115.0 -> 1.03
                    else -> 1.0
                }
                if (weighted > bestScore) { bestScore = weighted; bestBpm = bpm }
            }
            bpm += 0.5
        }
        return bestBpm.toFloat()
    }

    private val noteNames = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")
    private val camelotMajor = arrayOf("8B", "3B", "10B", "5B", "12B", "7B", "2B", "9B", "4B", "11B", "6B", "1B")
    private val camelotMinor = arrayOf("5A", "12A", "7A", "2A", "9A", "4A", "11A", "6A", "1A", "8A", "3A", "10A")
    private val majorProfile = doubleArrayOf(6.35,2.23,3.48,2.33,4.38,4.09,2.52,5.19,2.39,3.66,2.29,2.88)
    private val minorProfile = doubleArrayOf(6.33,2.68,3.52,5.38,2.60,3.53,2.54,4.75,3.98,2.69,3.34,3.17)

    fun estimateKey(samples: FloatArray, sampleRate: Int): Pair<String, String> {
        if (samples.size < sampleRate * 4) return "" to ""
        val chroma = DoubleArray(12)
        // Analyze several windows with Goertzel filters for C2..B5 pitch classes.
        val window = min(samples.size, sampleRate * 2)
        val starts = listOf(0, max(0, samples.size / 3 - window / 2), max(0, samples.size * 2 / 3 - window / 2))
        for (start in starts) {
            for (midi in 36..83) {
                val frequency = 440.0 * 2.0.pow((midi - 69) / 12.0)
                val omega = 2.0 * PI * frequency / sampleRate
                val coeff = 2.0 * cos(omega)
                var s0 = 0.0; var s1 = 0.0; var s2 = 0.0
                var i = 0
                while (i < window && start + i < samples.size) {
                    val hann = 0.5 - 0.5 * cos(2.0 * PI * i / max(1, window - 1))
                    s0 = samples[start + i] * hann + coeff * s1 - s2
                    s2 = s1; s1 = s0; i++
                }
                val power = s1 * s1 + s2 * s2 - coeff * s1 * s2
                chroma[midi % 12] += sqrt(max(0.0, power))
            }
        }
        val total = chroma.sum()
        if (total <= 0.0) return "" to ""
        for (i in chroma.indices) chroma[i] /= total
        var bestScore = -1.0
        var bestRoot = 0
        var bestMinor = true
        for (root in 0..11) {
            for (minor in booleanArrayOf(true, false)) {
                val profile = if (minor) minorProfile else majorProfile
                var score = 0.0
                for (i in 0..11) score += chroma[(root + i) % 12] * profile[i]
                if (score > bestScore) { bestScore = score; bestRoot = root; bestMinor = minor }
            }
        }
        val key = noteNames[bestRoot] + if (bestMinor) " minor" else " major"
        val camelot = if (bestMinor) camelotMinor[bestRoot] else camelotMajor[bestRoot]
        return key to camelot
    }
}

class AnalysisCache(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences(SettingsStore.PREFS, Context.MODE_PRIVATE))
    fun get(songId: Long): TrackAnalysis? {
        val raw = prefs.getString(KEY_PREFIX + songId, null) ?: return null
        return try {
            val o = JSONObject(raw)
            TrackAnalysis(songId, o.optDouble("bpm").toFloat(), o.optString("key"), o.optString("camelot"),
                o.optDouble("bass").toFloat(), o.optDouble("loudness", -14.0).toFloat(),
                o.optDouble("peak").toFloat(), o.optLong("at"))
        } catch (_: Exception) { null }
    }
    fun put(analysis: TrackAnalysis) {
        val o = JSONObject().put("bpm", analysis.bpm).put("key", analysis.keyName)
            .put("camelot", analysis.camelot).put("bass", analysis.bassIntensity)
            .put("loudness", analysis.loudnessDb).put("peak", analysis.peakDb).put("at", analysis.analyzedAt)
        prefs.edit().putString(KEY_PREFIX + analysis.songId, o.toString()).apply()
    }
    fun all(songIds: Collection<Long>): Map<Long, TrackAnalysis> =
        songIds.mapNotNull { id -> get(id)?.let { id to it } }.toMap()
    companion object { private const val KEY_PREFIX = "track_analysis_v1_" }
}

object TrackAnalyzer {
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "BassTrackAnalysis").apply { isDaemon = true; priority = Thread.MIN_PRIORITY + 1 }
    }

    fun analyzeAsync(context: Context, song: Song, callback: (TrackAnalysis?) -> Unit) {
        val cache = AnalysisCache(context.applicationContext)
        cache.get(song.id)?.let { callback(it); return }
        executor.execute {
            val result = try { analyze(context.applicationContext, song) } catch (_: Exception) { null }
            if (result != null) cache.put(result)
            callback(result)
        }
    }

    fun analyzeLibraryAsync(context: Context, songs: List<Song>, onProgress: (Int, Int) -> Unit = { _, _ -> }) {
        val appContext = context.applicationContext
        executor.execute {
            val cache = AnalysisCache(appContext)
            songs.forEachIndexed { index, song ->
                if (cache.get(song.id) == null) {
                    try { analyze(appContext, song)?.let(cache::put) } catch (_: Exception) { }
                }
                onProgress(index + 1, songs.size)
            }
        }
    }

    /**
     * Decodes three representative excerpts (start/middle/end) rather than a
     * whole long file. This bounds CPU, memory and battery use.
     */
    fun analyze(context: Context, song: Song): TrackAnalysis? {
        val excerpts = mutableListOf<FloatArray>()
        var sampleRate = 44100
        val fractions = doubleArrayOf(0.08, 0.42, 0.72)
        for (fraction in fractions) {
            val decoded = decodeExcerpt(context, song, fraction, seconds = 24) ?: continue
            sampleRate = decoded.second
            excerpts += decoded.first
        }
        if (excerpts.isEmpty()) return null
        val combined = FloatArray(excerpts.sumOf { it.size })
        var offset = 0
        excerpts.forEach { it.copyInto(combined, offset); offset += it.size }
        val bpmCandidates = excerpts.map { AudioMath.estimateBpm(it, sampleRate) }.filter { it > 0f }.sorted()
        val bpm = if (bpmCandidates.isEmpty()) 0f else bpmCandidates[bpmCandidates.size / 2]
        val (key, camelot) = AudioMath.estimateKey(combined, sampleRate)
        return TrackAnalysis(
            songId = song.id,
            bpm = bpm,
            keyName = key,
            camelot = camelot,
            bassIntensity = AudioMath.bassIntensity(combined, sampleRate),
            loudnessDb = AudioMath.rmsDb(combined),
            peakDb = AudioMath.peakDb(combined)
        )
    }

    private fun decodeExcerpt(context: Context, song: Song, fraction: Double, seconds: Int): Pair<FloatArray, Int>? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, song.uri, null)
            var track = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val candidate = extractor.getTrackFormat(i)
                if (candidate.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    track = i; format = candidate; break
                }
            }
            if (track < 0 || format == null) return null
            extractor.selectTrack(track)
            val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else song.durationMs * 1000
            val startUs = (durationUs * fraction).toLong().coerceAtLeast(0L)
            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            val output = ArrayList<Float>(44100 * seconds)
            var sampleRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) format.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 44100
            var channels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 2
            var inputDone = false
            var outputDone = false
            val deadline = System.currentTimeMillis() + 20_000L
            while (!outputDone && output.size < sampleRate * seconds && System.currentTimeMillis() < deadline) {
                if (!inputDone) {
                    val inputIndex = codec.dequeueInputBuffer(10_000)
                    if (inputIndex >= 0) {
                        val buffer = codec.getInputBuffer(inputIndex)
                        val size = if (buffer == null) -1 else extractor.readSampleData(buffer, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(inputIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inputIndex, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outputIndex = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    outputIndex >= 0 -> {
                        val buffer = codec.getOutputBuffer(outputIndex)
                        if (buffer != null && info.size > 0) {
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            buffer.order(ByteOrder.LITTLE_ENDIAN)
                            val frames = info.size / (2 * max(1, channels))
                            var frame = 0
                            while (frame < frames && output.size < sampleRate * seconds) {
                                var sum = 0f
                                for (channel in 0 until max(1, channels)) {
                                    if (buffer.remaining() >= 2) sum += buffer.short / 32768f
                                }
                                output += sum / max(1, channels)
                                frame++
                            }
                        }
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                        codec.releaseOutputBuffer(outputIndex, false)
                    }
                    outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val newFormat = codec.outputFormat
                        if (newFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) sampleRate = newFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        if (newFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) channels = newFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    }
                }
            }
            if (output.size < sampleRate * 4) return null
            return output.toFloatArray() to sampleRate
        } finally {
            try { codec?.stop() } catch (_: Exception) { }
            try { codec?.release() } catch (_: Exception) { }
            extractor.release()
        }
    }
}

private fun ArrayList<Float>.toFloatArray(): FloatArray {
    val result = FloatArray(size)
    forEachIndexed { index, value -> result[index] = value }
    return result
}
