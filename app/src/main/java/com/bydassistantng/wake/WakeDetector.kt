package com.bydassistantng.wake

import android.content.Context
import com.bydassistantng.util.AppLogger
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import java.io.File

/** Hears the wake word in a stream of sound. Used from one thread at a time. */
interface WakeDetector {
    /** Takes the next 16 kHz mono samples (-1..1) and returns the phrase heard in what it has been given, or null. */
    fun accept(samples: FloatArray): String?

    /** Forgets what it has heard so far: the next samples are a new stream. */
    fun reset()

    fun close()
}

/**
 * Song PLUS 1.8.0: the wake word's detector, the keyword spotter of sherpa-onnx (Apache-2.0) with its small English
 * Zipformer model (3.3 M parameters, about 5 MB, Apache-2.0). Everything runs on the head unit: no sound leaves the car.
 *
 * It is an open-vocabulary spotter: the words to listen for are a text file of word pieces written by [WakeTokenizer],
 * so the driver's own word needs no training and no key.
 */
class SherpaWakeDetector(modelDir: File, keywordsFile: File) : WakeDetector {
    private val spotter: KeywordSpotter
    private var stream: OnlineStream

    init {
        val transducer = OnlineTransducerModelConfig().apply {
            encoder = File(modelDir, WakeModelFiles.ENCODER).absolutePath
            decoder = File(modelDir, WakeModelFiles.DECODER).absolutePath
            joiner = File(modelDir, WakeModelFiles.JOINER).absolutePath
        }
        val model = OnlineModelConfig().apply {
            this.transducer = transducer
            tokens = File(modelDir, WakeModelFiles.TOKENS).absolutePath
            // One thread is ample (the model runs many times faster than real time) and keeps the other cores free.
            numThreads = 1
            provider = "cpu"
            debug = false
        }
        val keywordsPath = keywordsFile.absolutePath
        val config = KeywordSpotterConfig().apply {
            featConfig = FeatureConfig().apply {
                sampleRate = SAMPLE_RATE
                featureDim = 80
            }
            modelConfig = model
            maxActivePaths = 4
            this.keywordsFile = keywordsPath
            // Each line of the keyword list carries its own bonus and bar; these are only what a bare line would get.
            keywordsScore = 1.0f
            keywordsThreshold = 0.25f
            numTrailingBlanks = 1
        }
        // A null asset manager: the files are read from the app's own storage, where [WakeModelFiles] put them.
        spotter = KeywordSpotter(null, config)
        stream = spotter.createStream("")
    }

    override fun accept(samples: FloatArray): String? {
        stream.acceptWaveform(samples, SAMPLE_RATE)
        var heard: String? = null
        while (spotter.isReady(stream)) {
            spotter.decode(stream)
            val keyword = spotter.getResult(stream).keyword
            if (keyword.isNotBlank()) {
                heard = WakeTokenizer.phraseOf(keyword)
                // The spotter keeps reporting the same word until its stream is reset.
                spotter.reset(stream)
            }
        }
        return heard
    }

    override fun reset() {
        stream.release()
        stream = spotter.createStream("")
    }

    override fun close() {
        runCatching { stream.release() }
        runCatching { spotter.release() }
    }

    companion object {
        const val SAMPLE_RATE = 16_000
    }
}

/** The detector's files: packed in the APK as assets, used from the app's private storage (the engine reads plain files). */
object WakeModelFiles {
    private const val TAG = "WakeWord"
    private const val ASSET_DIR = "wakeword"

    // Raised when the packed model changes, so an update never runs on an older copy.
    private const val VERSION = "gigaspeech-3.3M-2024-01-01"

    const val ENCODER = "encoder.int8.onnx"
    const val DECODER = "decoder.int8.onnx"
    const val JOINER = "joiner.int8.onnx"
    const val TOKENS = "tokens.txt"
    const val PIECES = "pieces.tsv"
    private val FILES = listOf(ENCODER, DECODER, JOINER, TOKENS)

    /** The folder holding the model, copied out of the APK the first time (and again after an update of the model). */
    fun prepare(context: Context): File? {
        val dir = File(File(context.filesDir, ASSET_DIR), VERSION)
        val done = File(dir, ".complete")
        if (done.isFile && FILES.all { File(dir, it).length() > 0 }) return dir
        return try {
            File(context.filesDir, ASSET_DIR).deleteRecursively()
            dir.mkdirs()
            for (name in FILES) {
                context.assets.open("$ASSET_DIR/$name").use { input -> File(dir, name).outputStream().use { input.copyTo(it) } }
            }
            done.writeText(VERSION)
            AppLogger.log(TAG, "Wake-word model unpacked (${FILES.sumOf { File(dir, it).length() } / 1024} KB)")
            dir
        } catch (t: Throwable) {
            AppLogger.logError(TAG, "Could not unpack the wake-word model", t)
            null
        }
    }

    fun tokenizer(context: Context): WakeTokenizer? = try {
        context.assets.open("$ASSET_DIR/$PIECES").bufferedReader(Charsets.UTF_8).useLines { WakeTokenizer(it.toList().asSequence()) }
            .takeIf { it.isUsable }
    } catch (t: Throwable) {
        AppLogger.logError(TAG, "Could not read the wake-word pieces", t)
        null
    }

    /** Writes the keyword list for these settings and returns it, or null when none of the spellings can be used. */
    fun writeKeywords(context: Context, tokenizer: WakeTokenizer, phrases: List<String>, sensitivity: Int): File? {
        val text = tokenizer.keywordsFile(phrases, sensitivity)
        if (text.isBlank()) return null
        return File(File(context.filesDir, ASSET_DIR), "keywords.txt").apply {
            parentFile?.mkdirs()
            writeText(text, Charsets.UTF_8)
        }
    }
}
