package com.idraak.quantum.core

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.LongBuffer
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/**
 * Local, zero-shot icon-category recognition using quantized MobileCLIP-S0 ONNX
 * image/text encoders. Models and tokenizer are downloaded once into private
 * app storage. Screen frames and icon crops are never sent to a network endpoint.
 *
 * This identifies broad icon categories; it does not guarantee app-brand identity.
 */
object MobileClipIconUnderstanding {
    private const val MODEL_BASE = "https://huggingface.co/Xenova/mobileclip_s0/resolve/main/"
    private const val TOKENIZER_URL =
        "https://huggingface.co/Xenova/mobileclip_s0/resolve/1b1a1bd/tokenizer.json"
    private const val IMAGE_MODEL = "vision_model_uint8.onnx"
    private const val TEXT_MODEL = "text_model_quantized.onnx"
    private const val TOKENIZER_FILE = "tokenizer.json"
    private const val IMAGE_MODEL_SHA256 =
        "fcbd153d1aa1314fb72ea39b20c37e0572e7e7b05359b51f3efee5d682658472"
    private const val TEXT_MODEL_SHA256 =
        "b8557b10e5c23a0126c6d2e6eba48d240484979007917d128953b31618a04211"
    private const val MAX_MODEL_BYTES = 60L * 1024L * 1024L
    private const val MAX_TOKENIZER_BYTES = 3L * 1024L * 1024L
    private const val IMAGE_SIZE = 256
    private const val TEXT_LENGTH = 77
    private const val MIN_SIMILARITY = 0.16f
    private const val MIN_MARGIN = 0.012f
    private const val MODEL_RETRY_INTERVAL_MS = 60_000L
    private const val MIN_AVAILABLE_MEMORY_BYTES = 256L * 1024L * 1024L

    private data class IconLabel(val prompt: String, val spokenLabel: String)

    private val labels = listOf(
        IconLabel("a mobile app icon for making phone calls", "فون"),
        IconLabel("a mobile app icon for text messages and chat", "پیغامات یا چیٹ"),
        IconLabel("a mobile app icon for taking photographs with a camera", "کیمرہ"),
        IconLabel("a mobile app icon for a photo gallery and pictures", "تصاویر"),
        IconLabel("a mobile app icon for an internet web browser", "انٹرنیٹ براؤزر"),
        IconLabel("a mobile app icon for maps and navigation", "نقشہ"),
        IconLabel("a mobile app icon for device settings with a gear", "سیٹنگز"),
        IconLabel("a mobile app icon for watching online videos", "ویڈیو"),
        IconLabel("a mobile app icon for playing music", "موسیقی"),
        IconLabel("a mobile app icon for email", "ای میل"),
        IconLabel("a mobile app icon for a calendar and events", "کیلنڈر"),
        IconLabel("a mobile app icon for a clock and alarms", "گھڑی یا الارم"),
        IconLabel("a mobile app icon for contacts and address book", "رابطے"),
        IconLabel("a mobile app icon for files and folders", "فائلیں"),
        IconLabel("a mobile app icon for a calculator", "کیلکولیٹر"),
        IconLabel("a mobile app icon for a social network", "سوشل میڈیا"),
        IconLabel("a mobile app icon for Wi-Fi and network settings", "وائی فائی"),
        IconLabel("a mobile app icon for Bluetooth settings", "بلو ٹوتھ"),
        IconLabel("a mobile app icon for battery and power settings", "بیٹری"),
        IconLabel("a mobile app icon for security and device lock", "سیکیورٹی")
    )

    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "IdraakMobileClip").apply { isDaemon = true }
    }
    private val busy = AtomicBoolean(false)

    @Volatile private var environment: OrtEnvironment? = null
    @Volatile private var imageSession: OrtSession? = null
    @Volatile private var textSession: OrtSession? = null
    @Volatile private var textEmbeddings: List<FloatArray>? = null
    @Volatile private var retryAfterAt = 0L

    fun analyze(
        context: Context,
        frame: Bitmap,
        screenBounds: List<Rect>,
        screenWidth: Int,
        screenHeight: Int,
        onResult: (String) -> Unit,
        onFailure: (Throwable) -> Unit
    ) {
        if (screenBounds.isEmpty() || screenWidth <= 0 || screenHeight <= 0) {
            onResult("")
            return
        }
        if (!busy.compareAndSet(false, true)) {
            onResult("")
            return
        }

        val ownedFrame = try {
            frame.copy(Bitmap.Config.ARGB_8888, false)
                ?: throw IllegalStateException("Could not copy screen frame for icon recognition.")
        } catch (error: Exception) {
            busy.set(false)
            onFailure(error)
            return
        }
        val boundsCopy = screenBounds.take(4).map(::Rect)

        worker.execute {
            try {
                if (System.currentTimeMillis() < retryAfterAt && imageSession == null) {
                    throw IllegalStateException("MobileCLIP model retry is temporarily delayed.")
                }
                ensureReady(context.applicationContext)
                val imageModel = imageSession
                    ?: throw IllegalStateException("MobileCLIP image encoder is unavailable.")
                val embeddings = textEmbeddings
                    ?: throw IllegalStateException("MobileCLIP text embeddings are unavailable.")

                val found = LinkedHashSet<String>()
                for (bounds in boundsCopy) {
                    val crop = cropIcon(ownedFrame, bounds, screenWidth, screenHeight) ?: continue
                    try {
                        val imageVector = encodeImage(imageModel, crop)
                        val ranked = labels.indices.map { index ->
                            index to cosine(imageVector, embeddings[index])
                        }.sortedByDescending { it.second }
                        val best = ranked.firstOrNull() ?: continue
                        val second = ranked.getOrNull(1)?.second ?: 0f
                        if (best.second >= MIN_SIMILARITY &&
                            best.second - second >= MIN_MARGIN
                        ) {
                            found.add(labels[best.first].spokenLabel)
                        }
                    } finally {
                        if (!crop.isRecycled) crop.recycle()
                    }
                }

                onResult(if (found.isNotEmpty()) {
                    "ممکنہ آئیکنز: " + found.joinToString("، ")
                } else "")
                retryAfterAt = 0L
            } catch (error: Exception) {
                if (error.message != "MobileCLIP model retry is temporarily delayed.") {
                    retryAfterAt = System.currentTimeMillis() + MODEL_RETRY_INTERVAL_MS
                }
                onFailure(error)
            } finally {
                if (!ownedFrame.isRecycled) ownedFrame.recycle()
                busy.set(false)
            }
        }
    }

    fun release() {
        worker.execute {
            runCatching { imageSession?.close() }
            runCatching { textSession?.close() }
            imageSession = null
            textSession = null
            textEmbeddings = null
        }
    }

    private fun ensureReady(context: Context) {
        if (imageSession != null && textSession != null && textEmbeddings != null) return

        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: throw IllegalStateException("Device memory information is unavailable.")
        val memoryInfo = ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(memoryInfo)
        if (memoryInfo.lowMemory || memoryInfo.availMem < MIN_AVAILABLE_MEMORY_BYTES) {
            throw IllegalStateException("MobileCLIP is waiting for at least 256 MB of available memory.")
        }

        val directory = File(context.filesDir, "mobileclip_s0")
        if (!directory.exists() && !directory.mkdirs()) {
            throw IllegalStateException("Could not create private MobileCLIP model directory.")
        }

        val imageFile = File(directory, IMAGE_MODEL)
        val textFile = File(directory, TEXT_MODEL)
        val tokenizerFile = File(directory, TOKENIZER_FILE)

        ensureModelFile(
            imageFile, MODEL_BASE + "onnx/" + IMAGE_MODEL,
            IMAGE_MODEL_SHA256, 1L * 1024L * 1024L, MAX_MODEL_BYTES
        )
        ensureModelFile(
            textFile, MODEL_BASE + "onnx/" + TEXT_MODEL,
            TEXT_MODEL_SHA256, 1L * 1024L * 1024L, MAX_MODEL_BYTES
        )
        ensureTokenizerFile(tokenizerFile)

        val env = OrtEnvironment.getEnvironment()
        val options = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(2)
            setInterOpNumThreads(1)
        }
        val image = try {
            env.createSession(imageFile.absolutePath, options)
        } catch (error: Exception) {
            options.close()
            throw error
        }
        val text = try {
            env.createSession(textFile.absolutePath, options)
        } catch (error: Exception) {
            image.close()
            options.close()
            throw error
        }
        options.close()

        val bpe = ClipBpeTokenizer(tokenizerFile)
        val embeddings = try {
            buildTextEmbeddings(env, text, bpe)
        } catch (error: Exception) {
            image.close()
            text.close()
            throw error
        }

        environment = env
        imageSession = image
        textSession = text
        textEmbeddings = embeddings
    }

    private fun buildTextEmbeddings(
        env: OrtEnvironment,
        session: OrtSession,
        bpe: ClipBpeTokenizer
    ): List<FloatArray> {
        val inputNames = session.inputNames
        val idsName = inputNames.firstOrNull { it.contains("input_ids", true) }
            ?: inputNames.singleOrNull()
            ?: throw IllegalStateException("Unsupported MobileCLIP text encoder inputs.")

        return labels.map { label ->
            val ids = bpe.encode(label.prompt)
            val mask = LongArray(TEXT_LENGTH) { index ->
                if (index < bpe.lastTokenCount) 1L else 0L
            }
            val inputs = LinkedHashMap<String, OnnxTensor>()
            try {
                inputs[idsName] = OnnxTensor.createTensor(
                    env, LongBuffer.wrap(ids), longArrayOf(1, TEXT_LENGTH.toLong())
                )
                inputNames.filter { it != idsName }.forEach { name ->
                    when {
                        name.contains("attention_mask", true) -> {
                            inputs[name] = OnnxTensor.createTensor(
                                env, LongBuffer.wrap(mask), longArrayOf(1, TEXT_LENGTH.toLong())
                            )
                        }
                        name.contains("position_ids", true) -> {
                            val positions = LongArray(TEXT_LENGTH) { it.toLong() }
                            inputs[name] = OnnxTensor.createTensor(
                                env, LongBuffer.wrap(positions), longArrayOf(1, TEXT_LENGTH.toLong())
                            )
                        }
                        else -> throw IllegalStateException("Unsupported MobileCLIP text input: " + name)
                    }
                }

                session.run(inputs).use { result ->
                    val outputName = session.outputNames.firstOrNull { it.contains("text_embeds", true) }
                        ?: session.outputNames.firstOrNull()
                        ?: throw IllegalStateException("MobileCLIP text encoder returned no output.")
                    val tensor = result.get(outputName).orElse(null) as? OnnxTensor
                        ?: throw IllegalStateException("MobileCLIP text output was not a tensor.")
                    normalize(readFloatVector(tensor))
                }
            } finally {
                inputs.values.forEach { runCatching { it.close() } }
            }
        }
    }

    private fun encodeImage(session: OrtSession, bitmap: Bitmap): FloatArray {
        val env = environment ?: throw IllegalStateException("ONNX Runtime is not initialized.")
        val inputName = session.inputNames.firstOrNull { it.contains("pixel_values", true) }
            ?: session.inputNames.singleOrNull()
            ?: throw IllegalStateException("Unsupported MobileCLIP image encoder inputs.")

        val pixels = FloatArray(3 * IMAGE_SIZE * IMAGE_SIZE)
        val row = IntArray(IMAGE_SIZE)
        for (y in 0 until IMAGE_SIZE) {
            bitmap.getPixels(row, 0, IMAGE_SIZE, 0, y, IMAGE_SIZE, 1)
            for (x in 0 until IMAGE_SIZE) {
                val color = row[x]
                val offset = y * IMAGE_SIZE + x
                pixels[offset] = android.graphics.Color.red(color) / 255f
                pixels[IMAGE_SIZE * IMAGE_SIZE + offset] =
                    android.graphics.Color.green(color) / 255f
                pixels[2 * IMAGE_SIZE * IMAGE_SIZE + offset] =
                    android.graphics.Color.blue(color) / 255f
            }
        }

        val inputInfo = session.inputInfo[inputName]?.info as? TensorInfo
            ?: throw IllegalStateException("MobileCLIP image input metadata is unavailable.")
        val shape = longArrayOf(1, 3, IMAGE_SIZE.toLong(), IMAGE_SIZE.toLong())
        val inputTensor = when (inputInfo.type) {
            OnnxJavaType.FLOAT -> {
                val buffer = ByteBuffer.allocateDirect(pixels.size * 4)
                    .order(ByteOrder.nativeOrder()).asFloatBuffer()
                buffer.put(pixels)
                buffer.rewind()
                OnnxTensor.createTensor(env, buffer, shape)
            }
            OnnxJavaType.UINT8 -> {
                val buffer = ByteBuffer.allocateDirect(pixels.size)
                pixels.forEach { buffer.put((it * 255f).toInt().toByte()) }
                buffer.rewind()
                OnnxTensor.createTensor(env, buffer, shape, OnnxJavaType.UINT8)
            }
            else -> throw IllegalStateException(
                "Unsupported MobileCLIP image input type: " + inputInfo.type
            )
        }

        try {
            session.run(mapOf(inputName to inputTensor)).use { result ->
                val outputName = session.outputNames.firstOrNull { it.contains("image_embeds", true) }
                    ?: session.outputNames.firstOrNull()
                    ?: throw IllegalStateException("MobileCLIP image encoder returned no output.")
                val tensor = result.get(outputName).orElse(null) as? OnnxTensor
                    ?: throw IllegalStateException("MobileCLIP image output was not a tensor.")
                return normalize(readFloatVector(tensor))
            }
        } finally {
            inputTensor.close()
        }
    }

    private fun cropIcon(
        frame: Bitmap,
        bounds: Rect,
        screenWidth: Int,
        screenHeight: Int
    ): Bitmap? {
        val scaleX = frame.width.toFloat() / screenWidth.toFloat()
        val scaleY = frame.height.toFloat() / screenHeight.toFloat()
        val left = (bounds.left * scaleX).toInt().coerceIn(0, frame.width - 1)
        val top = (bounds.top * scaleY).toInt().coerceIn(0, frame.height - 1)
        val right = (bounds.right * scaleX).toInt().coerceIn(left + 1, frame.width)
        val bottom = (bounds.bottom * scaleY).toInt().coerceIn(top + 1, frame.height)
        val width = right - left
        val height = bottom - top
        val side = minOf(width, height)
        if (side < 12) return null

        val cropLeft = (left + (width - side) / 2).coerceIn(0, frame.width - side)
        val cropTop = (top + (height - side) / 2).coerceIn(0, frame.height - side)
        val square = Bitmap.createBitmap(frame, cropLeft, cropTop, side, side)
        val scaled = Bitmap.createScaledBitmap(square, IMAGE_SIZE, IMAGE_SIZE, true)
        if (scaled !== square && !square.isRecycled) square.recycle()
        return scaled
    }

    private fun readFloatVector(tensor: OnnxTensor): FloatArray {
        val buffer = tensor.floatBuffer
        val values = FloatArray(buffer.remaining())
        buffer.get(values)
        if (values.isEmpty()) throw IllegalStateException("MobileCLIP returned an empty embedding.")
        return values
    }

    private fun normalize(values: FloatArray): FloatArray {
        val norm = sqrt(values.sumOf { it.toDouble() * it.toDouble() }).toFloat()
        if (norm <= 0f || !norm.isFinite()) {
            throw IllegalStateException("MobileCLIP returned an invalid embedding.")
        }
        return FloatArray(values.size) { values[it] / norm }
    }

    private fun cosine(left: FloatArray, right: FloatArray): Float {
        if (left.size != right.size) return -1f
        var score = 0f
        for (index in left.indices) score += left[index] * right[index]
        return score
    }

    private fun ensureModelFile(
        destination: File,
        url: String,
        expectedSha256: String,
        minBytes: Long,
        maxBytes: Long
    ) {
        if (destination.isFile && sha256(destination) == expectedSha256) return
        destination.delete()
        val temporary = File(destination.parentFile, destination.name + ".part")
        temporary.delete()
        download(url, temporary, minBytes, maxBytes)
        if (sha256(temporary) != expectedSha256) {
            temporary.delete()
            throw IllegalStateException("MobileCLIP model failed SHA-256 verification.")
        }
        if (!temporary.renameTo(destination)) {
            temporary.delete()
            throw IllegalStateException("Could not install the verified MobileCLIP model.")
        }
    }

    private fun ensureTokenizerFile(destination: File) {
        if (destination.isFile && runCatching {
                val json = JSONObject(destination.readText())
                json.getJSONObject("model").has("vocab") &&
                    json.getJSONObject("model").has("merges")
            }.getOrDefault(false)
        ) return

        destination.delete()
        val temporary = File(destination.parentFile, TOKENIZER_FILE + ".part")
        temporary.delete()
        download(TOKENIZER_URL, temporary, 1_500_000L, MAX_TOKENIZER_BYTES)
        val valid = runCatching {
            val json = JSONObject(temporary.readText())
            json.getJSONObject("model").getJSONObject("vocab").length() > 40_000 &&
                json.getJSONObject("model").getJSONArray("merges").length() > 40_000
        }.getOrDefault(false)
        if (!valid || !temporary.renameTo(destination)) {
            temporary.delete()
            throw IllegalStateException("MobileCLIP tokenizer was invalid or incomplete.")
        }
    }

    private fun download(url: String, destination: File, minBytes: Long, maxBytes: Long) {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 90_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Idraak-Quantum-MobileCLIP")
        }
        try {
            connection.connect()
            if (connection.responseCode !in 200..299 || connection.url.protocol != "https") {
                throw IllegalStateException("MobileCLIP model download was unavailable.")
            }
            val expected = connection.contentLengthLong
            if (expected >= 0L && expected !in minBytes..maxBytes) {
                throw IllegalStateException("MobileCLIP download size was outside its safety limit.")
            }
            var received = 0L
            connection.inputStream.use { input ->
                FileOutputStream(destination).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        received += count
                        if (received > maxBytes) {
                            throw IllegalStateException("MobileCLIP download exceeded its size limit.")
                        }
                        output.write(buffer, 0, count)
                    }
                    output.fd.sync()
                }
            }
            if ((expected >= 0L && received != expected) || received < minBytes) {
                throw IllegalStateException("MobileCLIP download was incomplete.")
            }
        } catch (error: Exception) {
            destination.delete()
            throw error
        } finally {
            connection.disconnect()
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** Minimal CLIP byte-level BPE tokenizer loaded from tokenizer.json. */
    private class ClipBpeTokenizer(file: File) {
        private val vocabulary = HashMap<String, Long>()
        private val mergeRanks = HashMap<String, Int>()
        private val byteEncoder = CharArray(256)
        private val tokenPattern = Regex(
            """<\|startoftext\|>|<\|endoftext\|>|'s|'t|'re|'ve|'m|'ll|'d|[^\r\n\p{L}\p{N}]?\p{L}+|\p{N}| ?[^\s\p{L}\p{N}]+[\r\n]*|\s*[\r\n]+|\s+(?!\S)|\s+"""
        )
        private val bosId: Long
        private val eosId: Long
        private val padId: Long
        @Volatile var lastTokenCount: Int = 0
            private set

        init {
            val json = JSONObject(file.readText())
            val model = json.getJSONObject("model")
            val vocab = model.getJSONObject("vocab")
            val keys = vocab.keys()
            while (keys.hasNext()) {
                val token = keys.next()
                vocabulary[token] = vocab.getLong(token)
            }
            val addedTokens = json.optJSONArray("added_tokens") ?: JSONArray()
            for (index in 0 until addedTokens.length()) {
                val item = addedTokens.optJSONObject(index) ?: continue
                val token = item.optString("content")
                if (token.isNotBlank()) vocabulary[token] = item.optLong("id")
            }
            bosId = vocabulary["<|startoftext|>"]
                ?: throw IllegalStateException("MobileCLIP tokenizer is missing BOS token.")
            eosId = vocabulary["<|endoftext|>"]
                ?: throw IllegalStateException("MobileCLIP tokenizer is missing EOS token.")
            padId = vocabulary["!"]
                ?: throw IllegalStateException("MobileCLIP tokenizer is missing padding token.")

            val merges = model.getJSONArray("merges")
            for (index in 0 until merges.length()) {
                val item = merges.opt(index)
                val pair = when (item) {
                    is String -> item
                    is JSONArray -> if (item.length() >= 2) {
                        item.getString(0) + " " + item.getString(1)
                    } else ""
                    else -> ""
                }
                if (pair.isNotBlank()) mergeRanks[pair] = index
            }
            initializeByteEncoder()
        }

        fun encode(text: String): LongArray {
            val normalized = Normalizer.normalize(
                text.lowercase(Locale.ROOT), Normalizer.Form.NFKC
            ).replace(Regex("\\s+"), " ").trim()
            val ids = ArrayList<Long>(TEXT_LENGTH)
            ids.add(bosId)
            tokenPattern.findAll(normalized).forEach { match ->
                bpe(encodeBytes(match.value)).forEach { token ->
                    val tokenId = vocabulary[token]
                        ?: throw IllegalStateException("MobileCLIP tokenizer is missing a BPE token.")
                    ids.add(tokenId)
                }
            }
            ids.add(eosId)
            if (ids.size > TEXT_LENGTH) {
                ids.subList(TEXT_LENGTH, ids.size).clear()
                ids[TEXT_LENGTH - 1] = eosId
            }
            lastTokenCount = ids.size
            return LongArray(TEXT_LENGTH) { index ->
                if (index < ids.size) ids[index] else padId
            }
        }

        private fun initializeByteEncoder() {
            val bytes = ArrayList<Int>()
            for (value in 33..126) bytes.add(value)
            for (value in 161..172) bytes.add(value)
            for (value in 174..255) bytes.add(value)
            val codePoints = ArrayList<Int>(bytes)
            var extra = 0
            for (value in 0..255) {
                if (value !in bytes) {
                    bytes.add(value)
                    codePoints.add(256 + extra)
                    extra++
                }
            }
            for (index in bytes.indices) {
                byteEncoder[bytes[index]] = codePoints[index].toChar()
            }
        }

        private fun encodeBytes(value: String): String {
            val bytes = value.toByteArray(Charsets.UTF_8)
            return buildString(bytes.size) {
                bytes.forEach { byte -> append(byteEncoder[byte.toInt() and 0xff]) }
            }
        }

        private fun bpe(value: String): List<String> {
            if (value.isEmpty()) return emptyList()
            var pieces = value.map { it.toString() }
            while (pieces.size > 1) {
                var bestIndex = -1
                var bestRank = Int.MAX_VALUE
                for (index in 0 until pieces.lastIndex) {
                    val rank = mergeRanks[pieces[index] + " " + pieces[index + 1]]
                        ?: Int.MAX_VALUE
                    if (rank < bestRank) {
                        bestRank = rank
                        bestIndex = index
                    }
                }
                if (bestIndex < 0) break
                val merged = ArrayList<String>(pieces.size)
                var index = 0
                while (index < pieces.size) {
                    if (index == bestIndex) {
                        merged.add(pieces[index] + pieces[index + 1])
                        index += 2
                    } else {
                        merged.add(pieces[index])
                        index++
                    }
                }
                pieces = merged
            }
            return pieces
        }
    }
}
