package com.example

import androidx.test.core.app.ApplicationProvider
import com.example.data.remote.TtsAudioSource
import com.example.data.remote.VoiceBackendClient
import com.example.data.remote.VoiceBackendResult
import com.example.model.SaathiLanguage
import com.example.model.SaathiVoiceCatalog
import com.example.model.VoiceGender
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VoiceBackendClientTest {

    private lateinit var server: HttpServer
    private lateinit var baseUrl: String
    private val capturedTtsRequests = CopyOnWriteArrayList<JSONObject>()
    private val capturedTtsPaths = CopyOnWriteArrayList<String>()
    private val capturedClientHeaders = CopyOnWriteArrayList<String>()
    private val capturedClientTokens = CopyOnWriteArrayList<String>()
    private val scriptedTtsStatuses = java.util.concurrent.ConcurrentLinkedQueue<Pair<Int, String?>>()
    private val scriptedSttStatuses = java.util.concurrent.ConcurrentLinkedQueue<Pair<Int, String?>>()
    private val ttsRequestCounter = AtomicInteger(0)
    private val sttRequestCounter = AtomicInteger(0)
    private val sttArtificialDelayMs = AtomicInteger(0)
    @Volatile
    private var sttStartedLatch: java.util.concurrent.CountDownLatch? = null
    private var configuredFemaleSpeaker = "Lalitha"
    private var configuredMaleSpeaker = "Prakash"

    /**
     * Generates a genuine 16-bit mono PCM RIFF/WAVE binary with non-zero audible waveform samples.
     */
    private fun createTestWavBytes(frequencyHz: Double = 440.0, durationMs: Int = 80, sampleRate: Int = 24000): ByteArray {
        val numSamples = (sampleRate * durationMs) / 1000
        val dataSize = numSamples * 2
        val buf = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray(Charsets.US_ASCII))
        buf.putInt(36 + dataSize)
        buf.put("WAVE".toByteArray(Charsets.US_ASCII))
        buf.put("fmt ".toByteArray(Charsets.US_ASCII))
        buf.putInt(16)
        buf.putShort(1) // PCM
        buf.putShort(1) // mono
        buf.putInt(sampleRate)
        buf.putInt(sampleRate * 2)
        buf.putShort(2)
        buf.putShort(16)
        buf.put("data".toByteArray(Charsets.US_ASCII))
        buf.putInt(dataSize)
        for (i in 0 until numSamples) {
            val sample = (12000.0 * sin(2.0 * PI * frequencyHz * i / sampleRate)).roundToInt().toShort()
            buf.putShort(sample)
        }
        return buf.array()
    }

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newCachedThreadPool()
        baseUrl = "http://127.0.0.1:${server.address.port}"

        server.createContext("/health") { exchange ->
            val json = JSONObject().apply {
                put("ok", true)
                put("geminiConfigured", true)
                put("ttsProvider", "vexyl-tts")
                put("ttsModel", "indic-parler-tts")
                put("ttsConfigured", true)
                put("ttsReachable", true)
                put("ttsDevice", "cpu")
                put("ttsStatusMessage", "Self-hosted VEXYL-TTS ready (ai4bharat/indic-parler-tts)")
                put("voicesReady", JSONObject().put("female", true).put("male", true))
                put("sttModel", "device-android-speech")
            }.toString().toByteArray()
            exchange.sendResponseHeaders(200, json.size.toLong())
            exchange.responseBody.use { it.write(json) }
        }

        server.createContext("/v1/voice/test") { exchange ->
            exchange.requestHeaders.getFirst("X-Saathi-Client")?.let { capturedClientHeaders.add(it) }
            exchange.requestHeaders.getFirst("X-Saathi-Client-Token")?.let { capturedClientTokens.add(it) }
            val reqBody = JSONObject(exchange.requestBody.bufferedReader().readText())
            val slot = reqBody.optString("voiceSlot", "female")
            val lang = reqBody.optString("languageCode", "en")
            val speaker = when (lang) {
                "te" -> if (slot == "male") "Prakash" else "Lalitha"
                "hi" -> if (slot == "male") "Rohit" else "Divya"
                else -> if (slot == "male") "Thoma" else "Mary"
            }
            val payload = JSONObject().apply {
                put("ok", true)
                put("provider", "vexyl-tts")
                put("authenticated", true)
                put("reachable", true)
                put("voiceSlot", slot)
                put("speaker", speaker)
                put("languageCode", lang)
                put("modelUsed", "indic-parler-tts")
                put("audioBytes", 3884)
                put("voicesVerified", JSONObject().put("female", true).put("male", true))
            }.toString().toByteArray()
            exchange.sendResponseHeaders(200, payload.size.toLong())
            exchange.responseBody.use { it.write(payload) }
        }

        server.createContext("/v1/voices") { exchange ->
            exchange.requestHeaders.getFirst("X-Saathi-Client")?.let { capturedClientHeaders.add(it) }
            exchange.requestHeaders.getFirst("X-Saathi-Client-Token")?.let { capturedClientTokens.add(it) }
            val path = exchange.requestURI.path
            if (path.endsWith("/config") && exchange.requestMethod == "POST") {
                val reqBody = JSONObject(exchange.requestBody.bufferedReader().readText())
                if (reqBody.has("femaleVoiceId")) configuredFemaleSpeaker = reqBody.getString("femaleVoiceId")
                if (reqBody.has("maleVoiceId")) configuredMaleSpeaker = reqBody.getString("maleVoiceId")
            }

            val voices = JSONArray().apply {
                put(JSONObject().apply {
                    put("slot", "female")
                    put("gender", "FEMALE")
                    put("voiceId", configuredFemaleSpeaker)
                    put("speaker", configuredFemaleSpeaker)
                    put("name", "$configuredFemaleSpeaker (Indian Female)")
                    put("accent", "Indian Multilingual")
                    put("tone", "Warm & Expressive")
                    put("description", "Open-source Indic Parler-TTS female voice")
                    put("modelId", "indic-parler-tts")
                    put("configured", true)
                    put("source", "vexyl-tts")
                })
                put(JSONObject().apply {
                    put("slot", "male")
                    put("gender", "MALE")
                    put("voiceId", configuredMaleSpeaker)
                    put("speaker", configuredMaleSpeaker)
                    put("name", "$configuredMaleSpeaker (Indian Male)")
                    put("accent", "Indian Multilingual")
                    put("tone", "Grounded & Friendly")
                    put("description", "Open-source Indic Parler-TTS male voice")
                    put("modelId", "indic-parler-tts")
                    put("configured", true)
                    put("source", "vexyl-tts")
                })
            }
            val payload = JSONObject().apply {
                put("ttsProvider", "vexyl-tts")
                put("ttsModel", "indic-parler-tts")
                put("sttModel", "device-android-speech")
                put("voices", voices)
            }.toString().toByteArray()
            exchange.sendResponseHeaders(200, payload.size.toLong())
            exchange.responseBody.use { it.write(payload) }
        }

        val ttsHandler: (com.sun.net.httpserver.HttpExchange) -> Unit = { exchange ->
            exchange.requestHeaders.getFirst("X-Saathi-Client")?.let { capturedClientHeaders.add(it) }
            exchange.requestHeaders.getFirst("X-Saathi-Client-Token")?.let { capturedClientTokens.add(it) }
            ttsRequestCounter.incrementAndGet()
            capturedTtsPaths.add(exchange.requestURI.path)
            val body = JSONObject(exchange.requestBody.bufferedReader().readText())
            capturedTtsRequests.add(body)

            val scripted = scriptedTtsStatuses.poll()
            if (scripted != null) {
                val (statusCode, retryAfter) = scripted
                if (retryAfter != null) {
                    exchange.responseHeaders.add("Retry-After", retryAfter)
                }
                val errPayload = JSONObject().put("error", "Rate limited").toString().toByteArray()
                exchange.sendResponseHeaders(statusCode, errPayload.size.toLong())
                exchange.responseBody.use { it.write(errPayload) }
            } else {
                val isMale = body.optString("voiceSlot", "female") == "male"
                val wavBytes = createTestWavBytes(frequencyHz = if (isMale) 220.0 else 440.0, durationMs = 80)
                exchange.responseHeaders.add("Content-Type", "audio/wav")
                exchange.responseHeaders.add("X-Saathi-Tts-Provider", "vexyl-tts")
                exchange.responseHeaders.add("X-Saathi-Model-Used", "indic-parler-tts")
                exchange.sendResponseHeaders(200, wavBytes.size.toLong())
                exchange.responseBody.use { it.write(wavBytes) }
            }
        }
        server.createContext("/v1/tts/stream", ttsHandler)
        server.createContext("/v1/tts/preview", ttsHandler)

        server.createContext("/v1/stt") { exchange ->
            exchange.requestHeaders.getFirst("X-Saathi-Client")?.let { capturedClientHeaders.add(it) }
            exchange.requestHeaders.getFirst("X-Saathi-Client-Token")?.let { capturedClientTokens.add(it) }
            sttRequestCounter.incrementAndGet()
            sttStartedLatch?.countDown()
            val delayMs = sttArtificialDelayMs.get()
            if (delayMs > 0) {
                runCatching { Thread.sleep(delayMs.toLong()) }
            }
            val raw = exchange.requestBody.readBytes().decodeToString()
            val scripted = scriptedSttStatuses.poll()
            if (scripted != null) {
                val (statusCode, retryAfter) = scripted
                if (retryAfter != null) {
                    exchange.responseHeaders.add("Retry-After", retryAfter)
                }
                val errPayload = JSONObject().put("error", "Self-hosted STT busy").toString().toByteArray()
                exchange.sendResponseHeaders(statusCode, errPayload.size.toLong())
                exchange.responseBody.use { it.write(errPayload) }
                return@createContext
            }
            val detectedLang = Regex("name=\"languageCode\"[\\s\\S]*?\\r\\n\\r\\n(te|hi|en)\\b")
                .find(raw)
                ?.groupValues
                ?.get(1)
            val text = when (detectedLang) {
                "te" -> SaathiLanguage.TELUGU.sampleUserPrompt
                "hi" -> SaathiLanguage.HINDI.sampleUserPrompt
                else -> SaathiLanguage.ENGLISH.sampleUserPrompt
            }
            val payload = JSONObject().put("text", text).toString().toByteArray()
            exchange.sendResponseHeaders(200, payload.size.toLong())
            exchange.responseBody.use { it.write(payload) }
        }

        server.start()
    }

    @After
    fun tearDown() {
        server.stop(0)
    }

    @Test
    fun `sample conversations in Telugu, Hindi, and English preview both voices and preserve selected voice identity with real WAV audio`() = runTest {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val client = VoiceBackendClient(context = context, clientTokenProvider = { "test_saathi_client_token" })

        val health = client.checkHealth(baseUrl)
        assertTrue(health is VoiceBackendResult.Success)
        assertTrue((health as VoiceBackendResult.Success).data.contains("indic-parler-tts"))
        assertTrue(health.data.contains("Gemini"))

        // Fetch open-source VEXYL-TTS Male & Female voices from backend
        val voicesRes = client.fetchConfiguredVoices(baseUrl)
        assertTrue(voicesRes is VoiceBackendResult.Success)
        val voices = (voicesRes as VoiceBackendResult.Success).data.voices
        assertEquals(2, voices.size)

        // Preview both Female (Lalitha) and Male (Prakash) Telugu voices and verify real RIFF/WAVE files
        val previewFemale = client.synthesizeSpeechToCacheFile(
            baseUrl = baseUrl,
            text = SaathiLanguage.TELUGU.sampleReply,
            voiceSlot = SaathiVoiceCatalog.SLOT_FEMALE,
            voiceId = configuredFemaleSpeaker,
            modelId = SaathiVoiceCatalog.DEFAULT_TTS_MODEL,
            language = SaathiLanguage.TELUGU,
            speed = 1.0f,
            isPreview = true
        )
        val previewMale = client.synthesizeSpeechToCacheFile(
            baseUrl = baseUrl,
            text = SaathiLanguage.TELUGU.sampleReply,
            voiceSlot = SaathiVoiceCatalog.SLOT_MALE,
            voiceId = configuredMaleSpeaker,
            modelId = SaathiVoiceCatalog.DEFAULT_TTS_MODEL,
            language = SaathiLanguage.TELUGU,
            speed = 1.0f,
            isPreview = true
        )
        assertTrue(previewFemale is VoiceBackendResult.Success)
        assertTrue(previewMale is VoiceBackendResult.Success)
        val femaleFile = (previewFemale as VoiceBackendResult.Success).data
        val maleFile = (previewMale as VoiceBackendResult.Success).data
        assertTrue("Expected .wav cached audio file, got ${femaleFile.name}", femaleFile.name.endsWith(".wav"))
        assertTrue("Expected .wav cached audio file, got ${maleFile.name}", maleFile.name.endsWith(".wav"))
        val femaleWavBytes = femaleFile.readBytes()
        assertArrayEquals("RIFF".toByteArray(Charsets.US_ASCII), femaleWavBytes.copyOfRange(0, 4))
        assertArrayEquals("WAVE".toByteArray(Charsets.US_ASCII), femaleWavBytes.copyOfRange(8, 12))
        assertTrue(femaleWavBytes.size > 44)
        femaleFile.delete()
        maleFile.delete()

        // Configure verified speaker via backend settings
        val configUpdate = client.updateBackendVoiceConfig(
            baseUrl = baseUrl,
            gender = VoiceGender.FEMALE,
            voiceId = "Divya",
            voiceName = "Divya (Indian Female)"
        )
        assertTrue(configUpdate is VoiceBackendResult.Success)
        assertEquals(
            "Divya",
            (configUpdate as VoiceBackendResult.Success).data.voices.first { it.gender == VoiceGender.FEMALE }.configuredVoiceId
        )

        // Sample 3-language conversation maintaining the exact same Female voice slot across te, hi, en
        capturedTtsRequests.clear()
        capturedTtsPaths.clear()

        for (lang in listOf(SaathiLanguage.TELUGU, SaathiLanguage.HINDI, SaathiLanguage.ENGLISH)) {
            val sttRes = client.transcribeWithScribe(baseUrl, "RIFFWAVE".toByteArray(), lang)
            assertTrue(sttRes is VoiceBackendResult.Success)
            assertEquals(lang.sampleUserPrompt, (sttRes as VoiceBackendResult.Success).data)

            val ttsRes = client.synthesizeSpeechToCacheFile(
                baseUrl = baseUrl,
                text = lang.sampleReply,
                voiceSlot = SaathiVoiceCatalog.SLOT_FEMALE,
                voiceId = "Divya",
                modelId = SaathiVoiceCatalog.DEFAULT_TTS_MODEL,
                language = lang,
                speed = 1.0f,
                isPreview = false
            )
            assertTrue(ttsRes is VoiceBackendResult.Success)
            val file = (ttsRes as VoiceBackendResult.Success).data
            val wav = file.readBytes()
            assertArrayEquals("RIFF".toByteArray(Charsets.US_ASCII), wav.copyOfRange(0, 4))
            file.delete()
        }

        assertEquals(3, capturedTtsRequests.size)
        assertEquals(listOf("te", "hi", "en"), capturedTtsRequests.map { it.getString("languageCode") })
        assertTrue(capturedTtsRequests.all { it.getString("voiceSlot") == "female" })
        assertTrue(capturedTtsRequests.all { it.getString("voiceId") == "Divya" })
        assertTrue(capturedTtsRequests.all { it.getString("modelId") == "indic-parler-tts" })
        assertTrue(capturedTtsPaths.all { it == "/v1/tts/stream" })
    }

    @Test
    fun `openTtsAudioSource returns ProgressiveStream immediately with initial WAV bytes for Telugu Hindi English`() = runTest {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val client = VoiceBackendClient(context = context, clientTokenProvider = { "test_saathi_client_token" })

        for (lang in listOf(SaathiLanguage.TELUGU, SaathiLanguage.HINDI, SaathiLanguage.ENGLISH)) {
            val res = client.openTtsAudioSource(
                baseUrl = baseUrl,
                text = lang.sampleReply,
                voiceSlot = SaathiVoiceCatalog.SLOT_MALE,
                voiceId = configuredMaleSpeaker,
                modelId = SaathiVoiceCatalog.DEFAULT_TTS_MODEL,
                language = lang,
                speed = 1.0f,
                isPreview = false
            )
            assertTrue(res is VoiceBackendResult.Success)
            val source = (res as VoiceBackendResult.Success).data
            assertTrue(source is TtsAudioSource.ProgressiveStream)
            val stream = source as TtsAudioSource.ProgressiveStream
            assertEquals("audio/wav", stream.contentType)
            assertTrue(stream.initialBytes.isNotEmpty())
            val remaining = stream.byteStream.readBytes()
            val all = stream.initialBytes + remaining
            assertArrayEquals("RIFF".toByteArray(Charsets.US_ASCII), all.copyOfRange(0, 4))
            assertArrayEquals("WAVE".toByteArray(Charsets.US_ASCII), all.copyOfRange(8, 12))
            stream.closeQuietly()
            stream.onStreamAborted(stream.cacheKey)
        }
    }

    @Test
    fun `openTtsAudioSource retries HTTP 429 with Retry-After and HTTP 503 then succeeds`() = runTest {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val client = VoiceBackendClient(context = context, clientTokenProvider = { "test_saathi_client_token" })

        scriptedTtsStatuses.add(429 to "0.3")
        scriptedTtsStatuses.add(503 to null)

        val res = client.synthesizeSpeechToCacheFile(
            baseUrl = baseUrl,
            text = "Rate limit recovery test",
            voiceSlot = SaathiVoiceCatalog.SLOT_FEMALE,
            voiceId = configuredFemaleSpeaker,
            modelId = SaathiVoiceCatalog.DEFAULT_TTS_MODEL,
            language = SaathiLanguage.ENGLISH,
            speed = 1.0f,
            isPreview = false
        )

        assertTrue(res is VoiceBackendResult.Success)
        assertEquals(3, ttsRequestCounter.get())
        (res as VoiceBackendResult.Success).data.delete()
    }

    @Test
    fun `duplicate concurrent and sequential TTS requests coalesce and hit cache then invalidate on voice update`() = runTest {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val client = VoiceBackendClient(context = context, clientTokenProvider = { "test_saathi_client_token" })

        // Concurrent identical synthesis calls must coalesce onto a single backend HTTP request
        val results = listOf(
            async {
                client.synthesizeSpeechToCacheFile(
                    baseUrl = baseUrl,
                    text = "Hey! I'm SAATHI",
                    voiceSlot = SaathiVoiceCatalog.SLOT_FEMALE,
                    voiceId = configuredFemaleSpeaker,
                    modelId = SaathiVoiceCatalog.DEFAULT_TTS_MODEL,
                    language = SaathiLanguage.ENGLISH,
                    speed = 1.0f,
                    isPreview = true
                )
            },
            async {
                client.synthesizeSpeechToCacheFile(
                    baseUrl = baseUrl,
                    text = "Hey! I'm SAATHI",
                    voiceSlot = SaathiVoiceCatalog.SLOT_FEMALE,
                    voiceId = configuredFemaleSpeaker,
                    modelId = SaathiVoiceCatalog.DEFAULT_TTS_MODEL,
                    language = SaathiLanguage.ENGLISH,
                    speed = 1.0f,
                    isPreview = true
                )
            }
        ).awaitAll()

        assertTrue(results.all { it is VoiceBackendResult.Success })
        assertEquals(1, ttsRequestCounter.get())

        // Subsequent identical request hits short-lived TTS cache cleanly
        val cachedHit = client.openTtsAudioSource(
            baseUrl = baseUrl,
            text = "Hey! I'm SAATHI",
            voiceSlot = SaathiVoiceCatalog.SLOT_FEMALE,
            voiceId = configuredFemaleSpeaker,
            modelId = SaathiVoiceCatalog.DEFAULT_TTS_MODEL,
            language = SaathiLanguage.ENGLISH,
            speed = 1.0f,
            isPreview = true
        )
        assertTrue(cachedHit is VoiceBackendResult.Success)
        assertTrue((cachedHit as VoiceBackendResult.Success).data is TtsAudioSource.CachedFile)
        assertEquals(1, ttsRequestCounter.get())

        // Changing backend voice config invalidates cached audio so fresh synthesis uses updated voice
        val update = client.updateBackendVoiceConfig(
            baseUrl = baseUrl,
            gender = VoiceGender.FEMALE,
            voiceId = "Mary",
            voiceName = "Mary (Indian English)"
        )
        assertTrue(update is VoiceBackendResult.Success)

        val afterConfigChange = client.synthesizeSpeechToCacheFile(
            baseUrl = baseUrl,
            text = "Hey! I'm SAATHI",
            voiceSlot = SaathiVoiceCatalog.SLOT_FEMALE,
            voiceId = configuredFemaleSpeaker,
            modelId = SaathiVoiceCatalog.DEFAULT_TTS_MODEL,
            language = SaathiLanguage.ENGLISH,
            speed = 1.0f,
            isPreview = true
        )
        assertTrue(afterConfigChange is VoiceBackendResult.Success)
        assertEquals(2, ttsRequestCounter.get())
    }

    @Test
    fun `transcribeWithScribe retries transient HTTP 429 and recovers cleanly`() = runTest {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val client = VoiceBackendClient(context = context, clientTokenProvider = { "test_saathi_client_token" })

        scriptedSttStatuses.add(429 to "0.3")
        val res = client.transcribeWithScribe(baseUrl, "RIFFWAVE".toByteArray(), SaathiLanguage.TELUGU)

        assertTrue(res is VoiceBackendResult.Success)
        assertEquals(SaathiLanguage.TELUGU.sampleUserPrompt, (res as VoiceBackendResult.Success).data)
        assertEquals(2, sttRequestCounter.get())
    }

    @Test
    fun `cancelActiveSttRequest cancels in-flight STT call cleanly`() = kotlinx.coroutines.runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val client = VoiceBackendClient(context = context, clientTokenProvider = { "test_saathi_client_token" })
        val latch = java.util.concurrent.CountDownLatch(1)
        sttStartedLatch = latch
        sttArtificialDelayMs.set(800)

        var thrown: Throwable? = null
        val job = async(kotlinx.coroutines.Dispatchers.Default) {
            try {
                client.transcribeWithScribe(baseUrl, "RIFFWAVE".toByteArray(), SaathiLanguage.HINDI)
            } catch (t: Throwable) {
                thrown = t
                null
            }
        }
        assertTrue("Expected STT request to reach local test server", latch.await(3, java.util.concurrent.TimeUnit.SECONDS))
        client.cancelActiveSttRequest()
        job.await()

        assertTrue(
            "Expected CancellationException when cancelActiveSttRequest() aborts in-flight STT upload, got $thrown",
            thrown is kotlinx.coroutines.CancellationException
        )
    }

    @Test
    fun `voice backend works standalone with client headers and enforces HTTPS for remote hosts`() = runTest {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val client = VoiceBackendClient(
            context = context,
            clientTokenProvider = { "standalone_client_token_xyz" }
        )

        val voicesRes = client.fetchConfiguredVoices(baseUrl)
        assertTrue(voicesRes is VoiceBackendResult.Success)

        val ttsRes = client.synthesizeSpeechToCacheFile(
            baseUrl = baseUrl,
            text = "Hello from standalone SAATHI companion",
            voiceSlot = SaathiVoiceCatalog.SLOT_FEMALE,
            voiceId = configuredFemaleSpeaker,
            modelId = SaathiVoiceCatalog.DEFAULT_TTS_MODEL,
            language = SaathiLanguage.ENGLISH,
            speed = 1.0f,
            isPreview = false
        )
        assertTrue(ttsRes is VoiceBackendResult.Success)
        (ttsRes as VoiceBackendResult.Success).data.delete()

        val sttRes = client.transcribeWithScribe(baseUrl, "RIFFWAVE".toByteArray(), SaathiLanguage.ENGLISH)
        assertTrue(sttRes is VoiceBackendResult.Success)

        assertEquals(3, capturedClientHeaders.size)
        assertTrue(capturedClientHeaders.all { it == "saathi-android" })
        assertEquals(3, capturedClientTokens.size)
        assertTrue(capturedClientTokens.all { it == "standalone_client_token_xyz" })

        val cleartextCheck = client.checkHealth("http://insecure-remote.example.com")
        assertTrue(cleartextCheck is VoiceBackendResult.Error)
        assertTrue((cleartextCheck as VoiceBackendResult.Error).message.contains("HTTPS", ignoreCase = true))

        val cleartextVoiceTest = client.testVoiceConnection(
            baseUrl = "http://insecure-remote.example.com",
            voiceGender = VoiceGender.FEMALE,
            language = SaathiLanguage.TELUGU
        )
        assertTrue(cleartextVoiceTest is VoiceBackendResult.Error)
        assertTrue((cleartextVoiceTest as VoiceBackendResult.Error).message.contains("HTTPS", ignoreCase = true))
    }

    @Test
    fun `testVoiceConnection verifies Male and Female voices across Telugu Hindi English and reports unreachable VEXYL-TTS honestly`() = runTest {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val client = VoiceBackendClient(context = context, clientTokenProvider = { "test_token" })

        for (gender in listOf(VoiceGender.FEMALE, VoiceGender.MALE)) {
            for (lang in listOf(SaathiLanguage.TELUGU, SaathiLanguage.HINDI, SaathiLanguage.ENGLISH)) {
                val res = client.testVoiceConnection(baseUrl, gender, lang)
                assertTrue(res is VoiceBackendResult.Success)
                val msg = (res as VoiceBackendResult.Success).data
                assertTrue(msg.contains(gender.displayName))
                assertTrue(msg.contains(lang.displayName))
                assertTrue(msg.contains("indic-parler-tts"))
            }
        }

        // Verify checkHealth does NOT claim connected when self-hosted VEXYL-TTS is unreachable
        val downServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        downServer.createContext("/health") { exchange ->
            val json = JSONObject().apply {
                put("ok", true)
                put("geminiConfigured", true)
                put("ttsProvider", "vexyl-tts")
                put("ttsConfigured", true)
                put("ttsReachable", false)
                put("ttsStatusMessage", "Could not reach self-hosted VEXYL-TTS server.")
            }.toString().toByteArray()
            exchange.sendResponseHeaders(200, json.size.toLong())
            exchange.responseBody.use { it.write(json) }
        }
        downServer.start()
        try {
            val downUrl = "http://127.0.0.1:${downServer.address.port}"
            val health = client.checkHealth(downUrl)
            assertTrue(health is VoiceBackendResult.Error)
            assertTrue((health as VoiceBackendResult.Error).message.contains("VEXYL-TTS", ignoreCase = true))
        } finally {
            downServer.stop(0)
        }
    }
}
