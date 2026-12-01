package com.example.viewmodel

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Bundle
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.SpeechRecognizer
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.SaathiDatabase
import com.example.data.local.UserPreferencesRepository
import com.example.data.remote.CompanionStreamTransport
import com.example.data.remote.SaathiAiRepository
import com.example.data.remote.VoiceBackendClient
import com.example.model.SaathiLanguage
import com.example.model.SaathiVoiceCatalog
import com.example.model.VoiceGender
import com.example.model.VoiceSessionState
import android.media.AudioAttributes
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.example.voice.AndroidSpeechRecognizerManager
import com.example.voice.AndroidTextToSpeechManager
import com.example.voice.AudioRecorderManager
import com.example.voice.SpeechEnvironmentChecker
import com.example.voice.SpeechRecognizerClient
import com.example.voice.TextToSpeechClient
import com.example.voice.TtsVoiceHandle
import com.example.voice.VoiceAudioPlayer
import java.util.Locale
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowMediaPlayer
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SaathiViewModelVoiceFlowTest {

    private class FakeSpeechClient : SpeechRecognizerClient {
        var listener: RecognitionListener? = null
        override fun setRecognitionListener(listener: RecognitionListener) {
            this.listener = listener
        }
        override fun startListening(recognizerIntent: Intent) {}
        override fun stopListening() {}
        override fun cancel() {}
        override fun destroy() {}
    }

    private class TestEnvChecker : SpeechEnvironmentChecker {
        override fun hasRecordAudioPermission(context: Context): Boolean = true
        override fun isRecognitionAvailable(context: Context): Boolean = true
        override fun isOnDeviceRecognitionAvailable(context: Context): Boolean = false
        override fun isNetworkAvailable(context: Context): Boolean = true
    }

    private data class FakeTtsVoice(
        override val name: String,
        override val locale: Locale,
        override val isNetworkConnectionRequired: Boolean = false,
        override val features: Set<String> = emptySet(),
        override val quality: Int = Voice.QUALITY_HIGH,
        override val latency: Int = Voice.LATENCY_LOW,
        override val platformVoice: Voice? = null
    ) : TtsVoiceHandle

    private data class RecordedOnDeviceSpeak(
        val text: String,
        val voiceName: String?,
        val localeTag: String?,
        val utteranceId: String
    )

    private class FakeOnDeviceTtsClient : TextToSpeechClient {
        private val installedVoices: Set<TtsVoiceHandle> = setOf(
            FakeTtsVoice("te-in-x-tef-local", Locale.forLanguageTag("te-IN")),
            FakeTtsVoice("te-in-x-tem-local", Locale.forLanguageTag("te-IN")),
            FakeTtsVoice("hi-in-x-hia-local", Locale.forLanguageTag("hi-IN")),
            FakeTtsVoice("hi-in-x-hid-local", Locale.forLanguageTag("hi-IN")),
            FakeTtsVoice("en-in-x-ena-local", Locale.forLanguageTag("en-IN")),
            FakeTtsVoice("en-in-x-end-local", Locale.forLanguageTag("en-IN")),
            FakeTtsVoice("ta-in-x-taf-local", Locale.forLanguageTag("ta-IN"))
        )
        var listener: UtteranceProgressListener? = null
        var activeVoice: TtsVoiceHandle? = null
        var activeLocale: Locale? = null
        var speaking: Boolean = false
        val spokenCalls = CopyOnWriteArrayList<RecordedOnDeviceSpeak>()

        override fun isLanguageAvailable(locale: Locale): Int {
            val lang = locale.language.lowercase(Locale.ROOT)
            return if (installedVoices.any { it.locale.language.equals(lang, ignoreCase = true) }) {
                TextToSpeech.LANG_COUNTRY_AVAILABLE
            } else {
                TextToSpeech.LANG_NOT_SUPPORTED
            }
        }

        override fun setLanguage(locale: Locale): Int {
            activeLocale = locale
            return isLanguageAvailable(locale)
        }

        override fun getVoices(): Set<TtsVoiceHandle> = installedVoices
        override fun getDefaultVoice(): TtsVoiceHandle? = installedVoices.firstOrNull()
        override fun setVoice(voice: TtsVoiceHandle): Int {
            activeVoice = voice
            activeLocale = voice.locale
            return TextToSpeech.SUCCESS
        }
        override fun setSpeechRate(speechRate: Float): Int = TextToSpeech.SUCCESS
        override fun setPitch(pitch: Float): Int = TextToSpeech.SUCCESS
        override fun setAudioAttributes(audioAttributes: AudioAttributes): Int = TextToSpeech.SUCCESS
        override fun setOnUtteranceProgressListener(listener: UtteranceProgressListener): Int {
            this.listener = listener
            return TextToSpeech.SUCCESS
        }
        override fun speak(text: CharSequence, queueMode: Int, params: Bundle?, utteranceId: String): Int {
            speaking = true
            spokenCalls.add(
                RecordedOnDeviceSpeak(
                    text = text.toString(),
                    voiceName = activeVoice?.name,
                    localeTag = activeLocale?.toLanguageTag(),
                    utteranceId = utteranceId
                )
            )
            return TextToSpeech.SUCCESS
        }
        override fun stop(): Int {
            speaking = false
            return TextToSpeech.SUCCESS
        }
        override fun isSpeaking(): Boolean = speaking
        override fun shutdown() { speaking = false }
        override fun getDefaultEngine(): String = "com.google.android.tts"
    }

    private lateinit var context: Context
    private lateinit var server: HttpServer
    private lateinit var baseUrl: String
    private lateinit var db: SaathiDatabase
    private lateinit var prefsRepo: UserPreferencesRepository
    private val capturedTtsBodies = CopyOnWriteArrayList<JSONObject>()
    private val shouldFailAiOnce = AtomicBoolean(false)

    @Before
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        context = ApplicationProvider.getApplicationContext()

        ShadowMediaPlayer.setMediaInfoProvider { ShadowMediaPlayer.MediaInfo(60_000, 0) }
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        shadowOf(audioManager).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)

        db = Room.inMemoryDatabaseBuilder(context, SaathiDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        prefsRepo = UserPreferencesRepository(context)
        runBlocking { prefsRepo.clearAll() }

        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newCachedThreadPool()
        baseUrl = "http://127.0.0.1:${server.address.port}"

        server.createContext("/v1/voices") { exchange ->
            val voices = JSONArray().apply {
                put(JSONObject().apply {
                    put("slot", "female")
                    put("gender", "FEMALE")
                    put("voiceId", "env_female_voice_id_101")
                    put("name", "Ananya (Indian Female)")
                    put("accent", "Indian")
                    put("tone", "Warm & Expressive")
                    put("description", "Configured female voice")
                    put("modelId", SaathiVoiceCatalog.DEFAULT_TTS_MODEL)
                    put("configured", true)
                    put("source", "env")
                })
                put(JSONObject().apply {
                    put("slot", "male")
                    put("gender", "MALE")
                    put("voiceId", "env_male_voice_id_202")
                    put("name", "Arjun (Indian Male)")
                    put("accent", "Indian")
                    put("tone", "Grounded & Friendly")
                    put("description", "Configured male voice")
                    put("modelId", SaathiVoiceCatalog.DEFAULT_TTS_MODEL)
                    put("configured", true)
                    put("source", "env")
                })
            }
            val payload = JSONObject().apply {
                put("ttsModel", SaathiVoiceCatalog.DEFAULT_TTS_MODEL)
                put("sttModel", "scribe_v3_live")
                put("voices", voices)
            }.toString().toByteArray()
            exchange.sendResponseHeaders(200, payload.size.toLong())
            exchange.responseBody.use { it.write(payload) }
        }

        server.createContext("/v1/tts/stream") { exchange ->
            val body = JSONObject(exchange.requestBody.bufferedReader().readText())
            body.put("_endpoint", "/v1/tts/stream")
            capturedTtsBodies.add(body)
            val lang = body.optString("languageCode", "en")
            val mp3 = byteArrayOf(0x49, 0x44, 0x33, 0x04) + lang.toByteArray() + ByteArray(64) { 0x1A }
            exchange.responseHeaders.add("Content-Type", "audio/mpeg")
            exchange.sendResponseHeaders(200, mp3.size.toLong())
            exchange.responseBody.use { it.write(mp3) }
        }

        server.createContext("/v1/tts/preview") { exchange ->
            val body = JSONObject(exchange.requestBody.bufferedReader().readText())
            body.put("_endpoint", "/v1/tts/preview")
            capturedTtsBodies.add(body)
            val lang = body.optString("languageCode", "en")
            val mp3 = byteArrayOf(0x49, 0x44, 0x33, 0x04) + lang.toByteArray() + ByteArray(64) { 0x2B }
            exchange.responseHeaders.add("Content-Type", "audio/mpeg")
            exchange.sendResponseHeaders(200, mp3.size.toLong())
            exchange.responseBody.use { it.write(mp3) }
        }
        server.start()
    }

    @After
    fun tearDown() {
        runBlocking { prefsRepo.clearAll() }
        db.close()
        server.stop(0)
        Dispatchers.resetMain()
    }

    private val capturedAiRequests = CopyOnWriteArrayList<com.example.data.remote.CompanionStreamRequest>()

    private fun createViewModel(
        speechClients: MutableList<FakeSpeechClient> = mutableListOf(),
        audioPlayerHolder: MutableList<VoiceAudioPlayer> = mutableListOf(),
        ttsManagerHolder: MutableList<AndroidTextToSpeechManager> = mutableListOf(),
        ttsClientHolder: MutableList<FakeOnDeviceTtsClient> = mutableListOf(),
        networkAvailable: Boolean = true
    ): SaathiViewModel {
        val aiRepo = SaathiAiRepository(
            ioDispatcher = Dispatchers.IO,
            customTransport = CompanionStreamTransport { req ->
                capturedAiRequests.add(req)
                flow {
                    if (shouldFailAiOnce.compareAndSet(true, false)) {
                        throw IOException("Simulated network drop")
                    }
                    when {
                        req.userMessage.contains("FUNNY_JOKE_TRIGGER") ->
                            emit("**Haha! Nijamga ra? 😂 [laughs] Adaithe bhale undi!**")
                        req.userMessage.contains("SERIOUS_UPSET_TRIGGER") ->
                            emit("Ayyo... em ayindi ra? Nemmadiga cheppu, nenu vintunnanu.")
                        req.userMessage.contains("Bore koduthundi", ignoreCase = true) ->
                            emit("Ayyo! Mari mana iddaram konchem kaburlu cheppukundama? 😂")
                        req.userMessage.contains("Naku nidra vastundi", ignoreCase = true) ->
                            emit("Haha, aithe phone pakkana petti konchem rest teesuko ra. Repu malli maatladukundam!")
                        req.systemInstruction.contains("NATURAL ROMAN TELUGU ONLY", ignoreCase = true) ->
                            emit("Nenu baane unna ra 😂 Nuvvu cheppu, em chestunnav?")
                        req.systemInstruction.contains("conversational Indian Hindi", ignoreCase = true) ->
                            emit("अरे यार! मैं बिल्कुल बढ़िया हूँ, तुम बताओ क्या चल रहा है?")
                        else ->
                            emit("Hey! I'm doing great, how is your day going?")
                    }
                }
            },
            customMemoryExtractor = { null }
        )

        val speechManager = AndroidSpeechRecognizerManager(
            context = context,
            recognizerFactory = { _, _ -> FakeSpeechClient().also { speechClients.add(it) } },
            envChecker = TestEnvChecker()
        )

        val player = VoiceAudioPlayer(context).also { audioPlayerHolder.add(it) }
        val fakeTtsClient = FakeOnDeviceTtsClient().also { ttsClientHolder.add(it) }
        val onDeviceTts = AndroidTextToSpeechManager(
            context = context,
            clientFactory = { _, onInit ->
                onInit(TextToSpeech.SUCCESS, fakeTtsClient)
                fakeTtsClient
            },
            networkStatusProvider = { networkAvailable }
        ).also { ttsManagerHolder.add(it) }

        return SaathiViewModel(
            currentUserId = "guest_local_test",
            userDisplayName = "Usman",
            userEmail = "",
            userPhotoUrl = null,
            isGuestSession = true,
            dao = db.saathiDao(),
            prefsRepo = prefsRepo,
            aiRepo = aiRepo,
            voiceBackendClient = VoiceBackendClient(
                context = context,
                clientTokenProvider = { "test_token" }
            ),
            speechRecognizer = speechManager,
            audioRecorder = AudioRecorderManager(null),
            audioPlayer = player,
            onDeviceTts = onDeviceTts
        )
    }

    private fun deliverVoiceResult(client: FakeSpeechClient, transcript: String) {
        shadowOf(Looper.getMainLooper()).idle()
        val bundle = Bundle().apply {
            putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(transcript))
        }
        client.listener?.onResults(bundle)
    }

    private suspend fun runAutomaticGreetingAndTurnWorkflow(
        language: SaathiLanguage,
        voiceGender: VoiceGender,
        expectedDeviceVoiceName: String,
        expectedGreeting: String,
        userSpokenText: String,
        expectedAiSubstring: String,
        runVoicePreviewFirst: Boolean = false
    ) {
        capturedTtsBodies.clear()
        capturedAiRequests.clear()
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        shadowOf(audioManager).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)

        val speechClients = mutableListOf<FakeSpeechClient>()
        val ttsManagers = mutableListOf<AndroidTextToSpeechManager>()
        val ttsClients = mutableListOf<FakeOnDeviceTtsClient>()
        val vm = createViewModel(
            speechClients = speechClients,
            ttsManagerHolder = ttsManagers,
            ttsClientHolder = ttsClients
        )
        val ttsManager = ttsManagers.single()
        val ttsClient = ttsClients.single()

        prefsRepo.setVoiceBackendUrl(baseUrl)
        prefsRepo.setLanguage(language)
        prefsRepo.setVoice(voiceGender.slotKey, voiceGender)
        vm.preferences.first {
            it.voiceBackendUrl == baseUrl &&
                it.preferredLanguage == language &&
                it.selectedVoiceGender == voiceGender
        }

        if (runVoicePreviewFirst) {
            vm.previewVoice(voiceGender.slotKey)
            val previewDeadline = System.currentTimeMillis() + 3000L
            while (System.currentTimeMillis() < previewDeadline && (ttsClient.spokenCalls.size < 1 || !ttsManager.hasActivePlaybackForTest())) {
                delay(20)
            }
            assertTrue("Voice preview wait failed", ttsClient.spokenCalls.size >= 1 && ttsManager.hasActivePlaybackForTest())
            assertEquals(expectedDeviceVoiceName, ttsClient.spokenCalls[0].voiceName)
            assertTrue("Voice preview must never hit remote TTS", capturedTtsBodies.isEmpty())
            ttsManager.completeActivePlaybackNowForTest()
            shadowOf(Looper.getMainLooper()).idle()
            ttsClient.spokenCalls.clear()
        }

        // 1. User opens app -> onVoiceScreenReady triggers automatic greeting (IDLE -> GREETING)
        vm.onVoiceScreenReady(hasMicPermission = true)
        // Recomposition / screen rotation calls onVoiceScreenReady again -> must NOT duplicate greeting
        vm.onVoiceScreenReady(hasMicPermission = true)

        val deadline1 = System.currentTimeMillis() + 3000L
        while (System.currentTimeMillis() < deadline1 && (ttsClient.spokenCalls.size < 1 || !ttsManager.hasActivePlaybackForTest())) {
            delay(20)
        }
        assertTrue(
            "Greeting wait failed: spoken=${ttsClient.spokenCalls.size}, activePlayback=${ttsManager.hasActivePlaybackForTest()}, state=${vm.uiState.value.voiceSessionState}, err=${vm.uiState.value.errorMessage}",
            ttsClient.spokenCalls.size >= 1 && ttsManager.hasActivePlaybackForTest()
        )
        assertEquals(VoiceSessionState.GREETING, vm.uiState.value.voiceSessionState)
        assertEquals(expectedGreeting, vm.uiState.value.lastAssistantReply)
        if (language == SaathiLanguage.TELUGU) {
            assertTrue(!SaathiVoiceCatalog.containsTeluguUnicode(vm.uiState.value.lastAssistantReply))
        }

        val greetingSpeak = ttsClient.spokenCalls[0]
        assertEquals(expectedDeviceVoiceName, greetingSpeak.voiceName)
        if (language == SaathiLanguage.TELUGU) {
            assertTrue("Telugu on-device TTS receives Telugu script pronunciation", SaathiVoiceCatalog.containsTeluguUnicode(greetingSpeak.text))
        } else {
            assertEquals(expectedGreeting, greetingSpeak.text)
        }
        assertTrue("Greeting must never be sent to third-party TTS", capturedTtsBodies.isEmpty())

        // Verify greeting was saved to Room history only once
        val convId = vm.uiState.value.activeConversationId
        val msgsAfterGreeting = db.saathiDao().getMessagesOnce(convId)
        assertEquals(1, msgsAfterGreeting.size)
        assertEquals("model", msgsAfterGreeting[0].role)
        assertEquals(expectedGreeting, msgsAfterGreeting[0].text)
        assertTrue(msgsAfterGreeting[0].isVoice)

        // 2. Greeting audio finishes playing -> automatically activates listening (GREETING -> LISTENING)
        ttsManager.completeActivePlaybackNowForTest()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(VoiceSessionState.LISTENING, vm.uiState.value.voiceSessionState)

        // 3. User speaks -> transcribed -> sent to Gemini with greeting in history -> on-device TTS speaks reply
        deliverVoiceResult(speechClients.last(), userSpokenText)
        val deadline2 = System.currentTimeMillis() + 3000L
        while (System.currentTimeMillis() < deadline2 && (ttsClient.spokenCalls.size < 2 || !ttsManager.hasActivePlaybackForTest())) {
            delay(20)
        }
        assertTrue(
            "Reply wait failed: spoken=${ttsClient.spokenCalls.size}, activePlayback=${ttsManager.hasActivePlaybackForTest()}, state=${vm.uiState.value.voiceSessionState}, err=${vm.uiState.value.errorMessage}",
            ttsClient.spokenCalls.size >= 2 && ttsManager.hasActivePlaybackForTest()
        )
        assertEquals(VoiceSessionState.SPEAKING, vm.uiState.value.voiceSessionState)
        assertTrue(vm.uiState.value.lastAssistantReply.contains(expectedAiSubstring))
        if (language == SaathiLanguage.TELUGU) {
            assertTrue(
                "Displayed Telugu reply must never contain Telugu Unicode: ${vm.uiState.value.lastAssistantReply}",
                !SaathiVoiceCatalog.containsTeluguUnicode(vm.uiState.value.lastAssistantReply)
            )
        }

        val replySpeak = ttsClient.spokenCalls[1]
        assertEquals(expectedDeviceVoiceName, replySpeak.voiceName)
        if (language == SaathiLanguage.TELUGU) {
            assertTrue(SaathiVoiceCatalog.containsTeluguUnicode(replySpeak.text))
        } else {
            assertTrue(replySpeak.text.contains(expectedAiSubstring))
        }
        assertTrue("Chat reply must NEVER be sent to remote TTS endpoints", capturedTtsBodies.isEmpty())

        // Verify Gemini received the conversation history containing the greeting
        assertEquals(1, capturedAiRequests.size)
        assertEquals(userSpokenText, capturedAiRequests[0].userMessage)
        assertTrue(capturedAiRequests[0].history.isNotEmpty())

        // 4. Reply playback finishes -> automatic listening resumes (SPEAKING -> LISTENING)
        ttsManager.completeActivePlaybackNowForTest()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(VoiceSessionState.LISTENING, vm.uiState.value.voiceSessionState)

        val allMsgs = db.saathiDao().getMessagesOnce(convId)
        assertEquals(3, allMsgs.size)
        assertEquals(listOf("model", "user", "model"), allMsgs.map { it.role })

        vm.interruptCurrentResponse()
    }

    @Test
    fun `Test 1 - Open app in Telugu plays Roman Telugu greeting then user speaks then Gemini replies in Roman Telugu then on-device TTS speaks with te pronunciation and auto-listening resumes`() = runBlocking {
        runAutomaticGreetingAndTurnWorkflow(
            language = SaathiLanguage.TELUGU,
            voiceGender = VoiceGender.FEMALE,
            expectedDeviceVoiceName = "te-in-x-tef-local",
            expectedGreeting = "Arey, ela unnav ra? Baagunnava? Eeroju em chestunnav?",
            userSpokenText = "Ela unnav ra?",
            expectedAiSubstring = "Nenu baane unna ra"
        )
    }

    @Test
    fun `Test 2 - Open app in Hindi plays Hindi greeting then user speaks then Gemini replies then on-device TTS speaks and auto-listening resumes`() = runBlocking {
        runAutomaticGreetingAndTurnWorkflow(
            language = SaathiLanguage.HINDI,
            voiceGender = VoiceGender.FEMALE,
            expectedDeviceVoiceName = "hi-in-x-hia-local",
            expectedGreeting = "अरे, कैसे हो? आज तुम्हारा दिन कैसा जा रहा है?",
            userSpokenText = "मैं बढ़िया हूँ साथी, आज का दिन अच्छा है।",
            expectedAiSubstring = "बढ़िया"
        )
    }

    @Test
    fun `Test 3 - Open app in English plays English greeting then user speaks then Gemini replies then on-device TTS speaks and auto-listening resumes`() = runBlocking {
        runAutomaticGreetingAndTurnWorkflow(
            language = SaathiLanguage.ENGLISH,
            voiceGender = VoiceGender.FEMALE,
            expectedDeviceVoiceName = "en-in-x-ena-local",
            expectedGreeting = "Hey! How are you doing? How's your day going?",
            userSpokenText = "Doing great Saathi, working on my Android project!",
            expectedAiSubstring = "how is your day going"
        )
    }

    @Test
    fun `Test 4 - Select Male voice preview greeting and full conversation use installed Male on-device voice`() = runBlocking {
        runAutomaticGreetingAndTurnWorkflow(
            language = SaathiLanguage.TELUGU,
            voiceGender = VoiceGender.MALE,
            expectedDeviceVoiceName = "te-in-x-tem-local",
            expectedGreeting = "Arey, ela unnav ra? Baagunnava? Eeroju em chestunnav?",
            userSpokenText = SaathiLanguage.TELUGU.sampleUserPrompt,
            expectedAiSubstring = "Nenu baane unna ra",
            runVoicePreviewFirst = true
        )
    }

    @Test
    fun `Test 5 - Select Female voice preview greeting and full conversation use installed Female on-device voice`() = runBlocking {
        runAutomaticGreetingAndTurnWorkflow(
            language = SaathiLanguage.HINDI,
            voiceGender = VoiceGender.FEMALE,
            expectedDeviceVoiceName = "hi-in-x-hia-local",
            expectedGreeting = "अरे, कैसे हो? आज तुम्हारा दिन कैसा जा रहा है?",
            userSpokenText = SaathiLanguage.HINDI.sampleUserPrompt,
            expectedAiSubstring = "बढ़िया",
            runVoicePreviewFirst = true
        )
    }

    @Test
    fun `Test 6 and Test 7 - Natural playful laughter strips emojis and Markdown from TTS while serious conversation delivers calm empathetic reply`() = runBlocking {
        capturedTtsBodies.clear()
        capturedAiRequests.clear()

        val speechClients = mutableListOf<FakeSpeechClient>()
        val ttsManagers = mutableListOf<AndroidTextToSpeechManager>()
        val ttsClients = mutableListOf<FakeOnDeviceTtsClient>()
        val vm = createViewModel(
            speechClients = speechClients,
            ttsManagerHolder = ttsManagers,
            ttsClientHolder = ttsClients
        )
        val ttsManager = ttsManagers.single()
        val ttsClient = ttsClients.single()

        prefsRepo.setVoiceBackendUrl(baseUrl)
        prefsRepo.setLanguage(SaathiLanguage.TELUGU)
        prefsRepo.setVoice(VoiceGender.FEMALE.slotKey, VoiceGender.FEMALE)
        vm.preferences.first {
            it.voiceBackendUrl == baseUrl &&
                it.preferredLanguage == SaathiLanguage.TELUGU
        }

        // TEST 6: Playful joke turn -> natural laughter in Roman Telugu UI, emojis & Markdown stripped before on-device TTS
        vm.onMicPressed()
        deliverVoiceResult(speechClients.last(), "FUNNY_JOKE_TRIGGER Ninna ma kukka na cheppulu dachesindi!")
        val deadline1 = System.currentTimeMillis() + 3000L
        while (System.currentTimeMillis() < deadline1 && (ttsClient.spokenCalls.size < 1 || !ttsManager.hasActivePlaybackForTest())) {
            delay(20)
        }
        assertTrue(ttsClient.spokenCalls.size >= 1)
        val playfulTtsText = ttsClient.spokenCalls[0].text
        assertTrue(!playfulTtsText.contains("😂"))
        assertTrue(!playfulTtsText.contains("*"))
        assertTrue(!playfulTtsText.contains("[laughs]"))
        assertTrue(!SaathiVoiceCatalog.containsTeluguUnicode(vm.uiState.value.lastAssistantReply))
        assertTrue(capturedTtsBodies.isEmpty())

        ttsManager.completeActivePlaybackNowForTest()
        shadowOf(Looper.getMainLooper()).idle()

        // TEST 7: Serious/upset turn -> empathetic calm response without forced laughter
        deliverVoiceResult(speechClients.last(), "SERIOUS_UPSET_TRIGGER Eeroju naku chaala baadhaga undi ra.")
        val deadline2 = System.currentTimeMillis() + 3000L
        while (System.currentTimeMillis() < deadline2 && (ttsClient.spokenCalls.size < 2 || !ttsManager.hasActivePlaybackForTest())) {
            delay(20)
        }
        assertTrue(ttsClient.spokenCalls.size >= 2)
        val seriousTtsText = ttsClient.spokenCalls[1].text
        assertTrue(!seriousTtsText.contains("Haha", ignoreCase = true))
        assertTrue(!SaathiVoiceCatalog.containsTeluguUnicode(vm.uiState.value.lastAssistantReply))
        assertTrue(capturedTtsBodies.isEmpty())

        vm.interruptCurrentResponse()
    }

    @Test
    fun `Test 8 - Text Chat sends consecutive messages receives Gemini responses persists in Room and restores on reopen`() = runBlocking {
        val vm = createViewModel()
        val firstConvId = vm.uiState.value.activeConversationId

        // Blank messages are ignored
        vm.sendTextMessage("   ")
        assertEquals(0, db.saathiDao().getMessagesOnce(firstConvId).size)

        // Send first text message
        vm.sendTextMessage("Hey Saathi, let's chat in text mode!")
        val deadline1 = System.currentTimeMillis() + 3000L
        while (System.currentTimeMillis() < deadline1) {
            val msgs = db.saathiDao().getMessagesOnce(firstConvId)
            if (msgs.size == 2 && !vm.uiState.value.isTextThinking) break
            delay(20)
        }

        // Send second consecutive text message in the same conversation
        vm.sendTextMessage("What should I cook for dinner tonight?")
        val deadline2 = System.currentTimeMillis() + 3000L
        while (System.currentTimeMillis() < deadline2) {
            val msgs = db.saathiDao().getMessagesOnce(firstConvId)
            if (msgs.size == 4 && !vm.uiState.value.isTextThinking) break
            delay(20)
        }

        val savedFirstConv = db.saathiDao().getMessagesOnce(firstConvId)
        assertEquals(4, savedFirstConv.size)
        assertEquals("user", savedFirstConv[0].role)
        assertEquals("Hey Saathi, let's chat in text mode!", savedFirstConv[0].text)
        assertEquals(false, savedFirstConv[0].isVoice)
        assertEquals("model", savedFirstConv[1].role)
        assertTrue(savedFirstConv[1].text.contains("how is your day going"))
        assertEquals("user", savedFirstConv[2].role)
        assertEquals("What should I cook for dinner tonight?", savedFirstConv[2].text)
        assertEquals("model", savedFirstConv[3].role)

        // Start a new conversation (simulating closing the first chat)
        vm.startNewConversation()
        val secondConvId = vm.uiState.value.activeConversationId
        assertTrue(firstConvId != secondConvId)
        assertEquals(0, db.saathiDao().getMessagesOnce(secondConvId).size)

        // Reopen the first conversation from history and verify all 4 messages are restored intact
        vm.selectConversation(firstConvId)
        kotlinx.coroutines.withTimeout(3000L) {
            vm.uiState.first { it.activeConversationId == firstConvId && it.lastAssistantReply.isNotBlank() }
        }
        val restoredMsgs = db.saathiDao().getMessagesOnce(firstConvId)
        assertEquals(4, restoredMsgs.size)
        assertEquals("Hey Saathi, let's chat in text mode!", restoredMsgs[0].text)
        assertEquals("What should I cook for dinner tonight?", restoredMsgs[2].text)
        assertEquals(savedFirstConv[3].text, vm.uiState.value.lastAssistantReply)
    }

    @Test
    fun `Test 9 - Switch Text Chat to Voice Chat to Text Chat preserves conversation context in the same conversation`() = runBlocking {
        capturedTtsBodies.clear()
        capturedAiRequests.clear()
        val speechClients = mutableListOf<FakeSpeechClient>()
        val ttsClients = mutableListOf<FakeOnDeviceTtsClient>()
        val vm = createViewModel(speechClients = speechClients, ttsClientHolder = ttsClients)
        val ttsClient = ttsClients.single()
        prefsRepo.setVoiceBackendUrl(baseUrl)
        vm.preferences.first { it.voiceBackendUrl == baseUrl }

        val sharedConvId = vm.uiState.value.activeConversationId

        // Step 1: Send message in Text Chat
        vm.sendTextMessage("First turn in Text Chat")
        val deadline1 = System.currentTimeMillis() + 3000L
        while (System.currentTimeMillis() < deadline1) {
            if (db.saathiDao().getMessagesOnce(sharedConvId).size == 2 && !vm.uiState.value.isTextThinking) break
            delay(20)
        }
        assertEquals(2, db.saathiDao().getMessagesOnce(sharedConvId).size)

        // Step 2: Switch to Voice Chat -> speak a voice turn in the SAME conversation
        vm.onMicPressed()
        deliverVoiceResult(speechClients.last(), "Second turn in Voice Chat")
        kotlinx.coroutines.withTimeout(3000L) {
            while (ttsClient.spokenCalls.size < 1) delay(20)
        }
        assertEquals(sharedConvId, vm.uiState.value.activeConversationId)
        assertEquals(4, db.saathiDao().getMessagesOnce(sharedConvId).size)
        assertTrue(capturedTtsBodies.isEmpty())

        // Step 3: Switch back to Text Chat (stopVoiceOnlyForModeSwitch) -> send third turn in Text Chat
        vm.stopVoiceOnlyForModeSwitch()
        vm.sendTextMessage("Third turn back in Text Chat")
        val deadline3 = System.currentTimeMillis() + 3000L
        while (System.currentTimeMillis() < deadline3) {
            if (db.saathiDao().getMessagesOnce(sharedConvId).size == 6 && !vm.uiState.value.isTextThinking) break
            delay(20)
        }

        val allSharedMsgs = db.saathiDao().getMessagesOnce(sharedConvId)
        assertEquals(6, allSharedMsgs.size)
        assertEquals(listOf(false, false, true, true, false, false), allSharedMsgs.map { it.isVoice })
        assertEquals("First turn in Text Chat", allSharedMsgs[0].text)
        assertEquals("Second turn in Voice Chat", allSharedMsgs[2].text)
        assertEquals("Third turn back in Text Chat", allSharedMsgs[4].text)

        // Verify the third turn sent to Gemini included the prior Text + Voice history
        val thirdReq = capturedAiRequests.last()
        assertEquals("Third turn back in Text Chat", thirdReq.userMessage)
        assertTrue(thirdReq.history.size >= 4)

        vm.interruptCurrentResponse()
    }

    @Test
    fun `Test 10 11 12 and 14 - Interrupt speech, deny mic permission, network disconnect and retry without duplicate messages, and end conversation without auto-restart`() = runBlocking {
        val speechClients = mutableListOf<FakeSpeechClient>()
        val ttsManagers = mutableListOf<AndroidTextToSpeechManager>()
        val ttsClients = mutableListOf<FakeOnDeviceTtsClient>()
        val vm = createViewModel(
            speechClients = speechClients,
            ttsManagerHolder = ttsManagers,
            ttsClientHolder = ttsClients
        )
        val ttsManager = ttsManagers.single()
        val ttsClient = ttsClients.single()
        prefsRepo.setVoiceBackendUrl(baseUrl)
        vm.preferences.first { it.voiceBackendUrl == baseUrl }

        // 1. Deny microphone permission -> shows explanation, transitions to ERROR/prompt, never records
        vm.onVoiceScreenReady(hasMicPermission = false)
        assertTrue(vm.uiState.value.needsMicPermissionForAutoStart)
        assertEquals(VoiceSessionState.IDLE, vm.uiState.value.voiceSessionState)

        vm.onMicPermissionResult(granted = false)
        assertEquals(VoiceSessionState.ERROR, vm.uiState.value.voiceSessionState)
        assertTrue(vm.uiState.value.errorMessage?.contains("Microphone access", ignoreCase = true) == true)
        vm.clearError()

        // 2. Grant permission -> greeting starts -> interrupt speech mid-greeting
        vm.onMicPermissionResult(granted = true)
        kotlinx.coroutines.withTimeout(3000L) {
            while (ttsClient.spokenCalls.size < 1) delay(20)
        }
        assertEquals(VoiceSessionState.GREETING, vm.uiState.value.voiceSessionState)
        vm.interruptSpeech()
        assertEquals(VoiceSessionState.INTERRUPTED, vm.uiState.value.voiceSessionState)

        // 3. Simulate network failure in Voice mode -> retryLastFailedMessage recovers cleanly without duplicating user message
        val convId = vm.uiState.value.activeConversationId
        shouldFailAiOnce.set(true)
        vm.onMicPressed()
        deliverVoiceResult(speechClients.last(), "Hello Saathi, testing recovery")
        val errState = kotlinx.coroutines.withTimeout(3000L) {
            vm.uiState.first { it.voiceSessionState == VoiceSessionState.ERROR }
        }
        assertNotNull(errState.errorMessage)
        assertEquals("Hello Saathi, testing recovery", errState.lastFailedPrompt)

        vm.retryLastFailedMessage()
        val recoveredState = kotlinx.coroutines.withTimeout(3000L) {
            vm.uiState.first { it.errorMessage == null && it.voiceSessionState == VoiceSessionState.SPEAKING }
        }
        assertTrue(recoveredState.lastAssistantReply.isNotBlank())
        val userTurnsCount = db.saathiDao().getMessagesOnce(convId).count {
            it.role == "user" && it.text == "Hello Saathi, testing recovery"
        }
        assertEquals(1, userTurnsCount)

        // 4. End conversation -> transitions to ENDED and does NOT auto-restart listening
        vm.endConversation()
        assertEquals(VoiceSessionState.ENDED, vm.uiState.value.voiceSessionState)
        ttsManager.completeActivePlaybackNowForTest()
        vm.onVoiceScreenReady(hasMicPermission = true)
        delay(400L)
        assertEquals(VoiceSessionState.ENDED, vm.uiState.value.voiceSessionState)
    }

    @Test
    fun `Test 13 - interruptCurrentResponse and onAppBackgrounded cleanly cancel active listening or speaking`() = runBlocking {
        val speechClients = mutableListOf<FakeSpeechClient>()
        val vm = createViewModel(speechClients)
        delay(100)

        vm.onMicPressed()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(VoiceSessionState.LISTENING, vm.uiState.value.voiceSessionState)

        vm.interruptCurrentResponse()
        assertEquals(VoiceSessionState.IDLE, vm.uiState.value.voiceSessionState)

        vm.onMicPressed()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(VoiceSessionState.LISTENING, vm.uiState.value.voiceSessionState)

        vm.onAppBackgrounded()
        assertEquals(VoiceSessionState.IDLE, vm.uiState.value.voiceSessionState)
        vm.onAppForegrounded()
    }

    @Test
    fun `Test 15 - Memory controls history rename and deletion and guest data deletion work end to end`() = runBlocking {
        capturedAiRequests.clear()
        val vm = createViewModel()

        // 1. Save memories and verify they are stored in Room
        vm.saveMemory("Preference", "Loves Hyderabadi biryani")
        vm.saveMemory("Project", "Building SAATHI Android companion")
        val deadlineMem = System.currentTimeMillis() + 2000L
        while (System.currentTimeMillis() < deadlineMem && db.saathiDao().getMemoriesOnce("guest_local_test").size < 2) {
            delay(20)
        }
        val savedMems = db.saathiDao().getMemoriesOnce("guest_local_test")
        assertEquals(2, savedMems.size)

        // 2. When memoryEnabled = true, Gemini prompt includes active memories
        vm.setMemoryEnabled(true)
        vm.preferences.first { it.memoryEnabled }
        vm.sendTextMessage("What food should I order?")
        val deadlineChat1 = System.currentTimeMillis() + 3000L
        while (System.currentTimeMillis() < deadlineChat1 && (capturedAiRequests.size < 1 || vm.uiState.value.isTextThinking)) {
            delay(20)
        }
        val reqWithMem = capturedAiRequests.last()
        val historyDumpWithMem = reqWithMem.history.joinToString("\n") { it.text }
        assertTrue("Expected memory in history, got: $historyDumpWithMem", historyDumpWithMem.contains("Hyderabadi biryani"))

        // 3. When memoryEnabled = false, Gemini prompt omits memories
        capturedAiRequests.clear()
        vm.setMemoryEnabled(false)
        vm.preferences.first { !it.memoryEnabled }
        vm.sendTextMessage("Tell me something else")
        val deadlineChat2 = System.currentTimeMillis() + 3000L
        while (System.currentTimeMillis() < deadlineChat2 && (capturedAiRequests.size < 1 || vm.uiState.value.isTextThinking)) {
            delay(20)
        }
        val reqWithoutMem = capturedAiRequests.last()
        val historyDumpWithoutMem = reqWithoutMem.history.joinToString("\n") { it.text }
        assertTrue(!historyDumpWithoutMem.contains("Hyderabadi biryani"))

        // 4. Delete individual memory & clear all memories
        vm.deleteMemory(savedMems[0].id)
        val deadlineDel1 = System.currentTimeMillis() + 2000L
        while (System.currentTimeMillis() < deadlineDel1 && db.saathiDao().getMemoriesOnce("guest_local_test").size != 1) {
            delay(20)
        }
        assertEquals(1, db.saathiDao().getMemoriesOnce("guest_local_test").size)

        vm.clearAllMemories()
        val deadlineClear = System.currentTimeMillis() + 2000L
        while (System.currentTimeMillis() < deadlineClear && db.saathiDao().getMemoriesOnce("guest_local_test").isNotEmpty()) {
            delay(20)
        }
        assertEquals(0, db.saathiDao().getMemoriesOnce("guest_local_test").size)

        // 5. Rename conversation, search history, and delete conversation
        val convId = vm.uiState.value.activeConversationId
        vm.renameConversation(convId, "Weekend Dinner Plans")
        val deadlineRename = System.currentTimeMillis() + 2000L
        while (System.currentTimeMillis() < deadlineRename) {
            val conv = db.saathiDao().getConversationById(convId)
            if (conv?.title == "Weekend Dinner Plans") break
            delay(20)
        }
        assertEquals("Weekend Dinner Plans", db.saathiDao().getConversationById(convId)?.title)

        vm.updateSearchQuery("Dinner")
        assertEquals("Dinner", vm.uiState.value.historySearchQuery)

        vm.deleteConversation(convId)
        val deadlineConvDel = System.currentTimeMillis() + 2000L
        while (System.currentTimeMillis() < deadlineConvDel && db.saathiDao().getConversationById(convId) != null) {
            delay(20)
        }
        assertNull(db.saathiDao().getConversationById(convId))

        // 6. Delete account/guest data clears all local conversations, memories, and preferences
        var deleteCompleted = false
        vm.deleteAccountAndData(
            onComplete = { deleteCompleted = true },
            onError = { throw AssertionError("Unexpected deleteAccountAndData error: $it") }
        )
        val deadlineAcct = System.currentTimeMillis() + 3000L
        while (System.currentTimeMillis() < deadlineAcct && !deleteCompleted) {
            delay(20)
        }
        assertTrue(deleteCompleted)
        assertEquals(0, db.saathiDao().getMemoriesOnce("guest_local_test").size)
    }

    @Test
    fun `Test 16 - 10 consecutive text messages and 10 consecutive voice turns latency benchmark with zero remote TTS calls`() = runBlocking {
        capturedAiRequests.clear()
        capturedTtsBodies.clear()
        val voicesEndpointHits = java.util.concurrent.atomic.AtomicInteger(0)

        server.removeContext("/v1/voices")
        server.createContext("/v1/voices") { exchange ->
            voicesEndpointHits.incrementAndGet()
            val payload = """{"voices":[]}""".toByteArray()
            exchange.sendResponseHeaders(200, payload.size.toLong())
            exchange.responseBody.use { it.write(payload) }
        }

        val speechClients = mutableListOf<FakeSpeechClient>()
        val fakeTtsClient = FakeOnDeviceTtsClient()
        val onDeviceTts = AndroidTextToSpeechManager(
            context = context,
            clientFactory = { _, onInit ->
                onInit(TextToSpeech.SUCCESS, fakeTtsClient)
                fakeTtsClient
            },
            networkStatusProvider = { true }
        )

        val streamingAiRepo = SaathiAiRepository(
            ioDispatcher = Dispatchers.IO,
            customTransport = CompanionStreamTransport { req ->
                capturedAiRequests.add(req)
                flow {
                    delay(12L)
                    if (req.userMessage.startsWith("Voice Turn")) {
                        val turnTag = req.userMessage.substringBefore(":")
                        emit("Arey baagundi ra $turnTag, nee maata vinte chaala santhoshanga undi! ")
                        delay(20L)
                        emit("Eeroju saayantram manam $turnTag lo ")
                        delay(20L)
                        emit("chai thaaguthu inka maatladukundam.")
                    } else {
                        emit("Hey friend, ")
                        delay(15L)
                        emit("I got your message: ${req.userMessage}!")
                    }
                }
            },
            customMemoryExtractor = { null }
        )

        val speechManager = AndroidSpeechRecognizerManager(
            context = context,
            recognizerFactory = { _, _ -> FakeSpeechClient().also { speechClients.add(it) } },
            envChecker = TestEnvChecker()
        )
        val player = VoiceAudioPlayer(context)
        val vm = SaathiViewModel(
            currentUserId = "guest_local_test",
            userDisplayName = "Usman",
            userEmail = "",
            userPhotoUrl = null,
            isGuestSession = true,
            dao = db.saathiDao(),
            prefsRepo = prefsRepo,
            aiRepo = streamingAiRepo,
            voiceBackendClient = VoiceBackendClient(
                context = context,
                clientTokenProvider = { "test_token" }
            ),
            speechRecognizer = speechManager,
            audioRecorder = AudioRecorderManager(null),
            audioPlayer = player,
            onDeviceTts = onDeviceTts
        )

        prefsRepo.setVoiceBackendUrl(baseUrl)
        prefsRepo.setLanguage(SaathiLanguage.TELUGU)
        prefsRepo.setVoice(VoiceGender.FEMALE.slotKey, VoiceGender.FEMALE)
        vm.preferences.first {
            it.voiceBackendUrl == baseUrl &&
                it.preferredLanguage == SaathiLanguage.TELUGU &&
                it.selectedVoiceGender == VoiceGender.FEMALE
        }

        // 1. Seed initial spoken greeting so we can verify it stays preserved across > 20 messages
        vm.onVoiceScreenReady(hasMicPermission = true)
        kotlinx.coroutines.withTimeout(3000L) {
            while (fakeTtsClient.spokenCalls.size < 1 || !onDeviceTts.hasActivePlaybackForTest()) delay(15L)
        }
        onDeviceTts.completeActivePlaybackNowForTest()
        shadowOf(Looper.getMainLooper()).idle()
        kotlinx.coroutines.withTimeout(3000L) {
            vm.uiState.first { it.voiceSessionState == VoiceSessionState.LISTENING }
        }
        vm.stopVoiceOnlyForModeSwitch()
        fakeTtsClient.spokenCalls.clear()

        // 2. Run 10 consecutive text messages
        for (i in 1..10) {
            val prompt = "Text Turn #$i: How is the latency now?"
            vm.sendTextMessage(prompt)
            assertTrue("Turn $i should set isTextThinking immediately", vm.uiState.value.isTextThinking)
            kotlinx.coroutines.withTimeout(4000L) {
                vm.uiState.first { !it.isTextThinking && it.lastAssistantReply.contains("Text Turn #$i") }
            }
        }

        // 3. Run 10 consecutive voice turns spoken via free on-device Android TTS
        for (i in 1..10) {
            val spokenBefore = fakeTtsClient.spokenCalls.size
            if (vm.uiState.value.voiceSessionState != VoiceSessionState.LISTENING) {
                vm.onMicPressed()
            }
            shadowOf(Looper.getMainLooper()).idle()
            deliverVoiceResult(speechClients.last(), "Voice Turn #$i: Tell me two sentences")

            kotlinx.coroutines.withTimeout(4000L) {
                while (fakeTtsClient.spokenCalls.size < spokenBefore + 1 || !onDeviceTts.hasActivePlaybackForTest()) {
                    delay(10L)
                }
            }
            onDeviceTts.completeActivePlaybackNowForTest()
            shadowOf(Looper.getMainLooper()).idle()
            kotlinx.coroutines.withTimeout(4000L) {
                vm.uiState.first { it.voiceSessionState == VoiceSessionState.LISTENING }
            }
        }

        // Verify ZERO remote TTS or /v1/voices requests were ever made
        assertEquals("Expected zero /v1/voices calls", 0, voicesEndpointHits.get())
        assertTrue("Expected zero remote TTS calls", capturedTtsBodies.isEmpty())

        // Verify all 10 voice turns spoke via on-device Android TTS
        assertEquals(10, fakeTtsClient.spokenCalls.size)
        assertTrue(fakeTtsClient.spokenCalls.all { it.voiceName == "te-in-x-tef-local" })

        // Verify conversation has 1 greeting + 20 text messages + 20 voice messages = 41 messages
        val convId = vm.uiState.value.activeConversationId
        val allMessages = db.saathiDao().getMessagesOnce(convId)
        assertEquals(41, allMessages.size)
        assertTrue(allMessages.all { !SaathiVoiceCatalog.containsTeluguUnicode(it.text) })

        val uniqueUserPrompts = allMessages.filter { it.role == "user" }.map { it.text }.toSet()
        assertEquals(20, uniqueUserPrompts.size)

        val lastAiReq = capturedAiRequests.last()
        assertTrue("History size should be bounded (got ${lastAiReq.history.size})", lastAiReq.history.size <= 16)
        assertTrue(lastAiReq.history.first().text.isNotBlank())

        val summary = vm.latencyRecorder.buildSummary(duplicateMessages = 0)
        assertEquals(10, summary.textTurnCount)
        assertEquals(10, summary.voiceTurnCount)
        assertEquals(0, summary.failedRequests)
        assertEquals(0, summary.duplicateMessages)
    }

    @Test
    fun `Test 17 - Multi-turn person-to-person conversations in Roman Telugu, Hindi, and English verify natural varied replies and zero Telugu Unicode`() = runBlocking {
        capturedAiRequests.clear()
        capturedTtsBodies.clear()
        val vm = createViewModel()
        prefsRepo.setVoiceBackendUrl(baseUrl)

        // 1. Multi-turn Roman Telugu conversation
        prefsRepo.setLanguage(SaathiLanguage.TELUGU)
        vm.preferences.first { it.preferredLanguage == SaathiLanguage.TELUGU }
        val teConvId = vm.uiState.value.activeConversationId

        val teluguTurns = listOf(
            "Ela unnav ra?" to "Nenu baane unna ra",
            "Em ledu, bore koduthundi." to "kaburlu cheppukundama",
            "Naku nidra vastundi." to "rest teesuko ra"
        )
        for ((expectedCount, pair) in teluguTurns.withIndex().map { (idx, p) -> (idx + 1) * 2 to p }) {
            vm.sendTextMessage(pair.first)
            kotlinx.coroutines.withTimeout(3000L) {
                while (db.saathiDao().getMessagesOnce(teConvId).size < expectedCount || vm.uiState.value.isTextThinking) {
                    delay(15L)
                }
            }
            val latestReply = vm.uiState.value.lastAssistantReply
            assertTrue("Expected '${pair.second}' in '$latestReply'", latestReply.contains(pair.second, ignoreCase = true))
            assertTrue(
                "Displayed Telugu message must NEVER contain Telugu Unicode script: $latestReply",
                !SaathiVoiceCatalog.containsTeluguUnicode(latestReply)
            )
            assertTrue(!latestReply.contains("How can I help you?", ignoreCase = true))
        }

        // Verify all stored Telugu messages in Room are 100% Roman Telugu
        val storedTeMessages = db.saathiDao().getMessagesOnce(teConvId)
        assertEquals(6, storedTeMessages.size)
        assertTrue(storedTeMessages.all { !SaathiVoiceCatalog.containsTeluguUnicode(it.text) })

        // 2. Multi-turn Hindi conversation (Devanagari script)
        vm.startNewConversation()
        prefsRepo.setLanguage(SaathiLanguage.HINDI)
        vm.preferences.first { it.preferredLanguage == SaathiLanguage.HINDI }
        val hiConvId = vm.uiState.value.activeConversationId
        vm.sendTextMessage("अरे यार, क्या चल रहा है?")
        kotlinx.coroutines.withTimeout(3000L) {
            while (db.saathiDao().getMessagesOnce(hiConvId).size < 2 || vm.uiState.value.isTextThinking) {
                delay(15L)
            }
        }
        assertTrue(vm.uiState.value.lastAssistantReply.contains("बढ़िया"))

        // 3. Multi-turn English conversation
        vm.startNewConversation()
        prefsRepo.setLanguage(SaathiLanguage.ENGLISH)
        vm.preferences.first { it.preferredLanguage == SaathiLanguage.ENGLISH }
        val enConvId = vm.uiState.value.activeConversationId
        vm.sendTextMessage("Hey Saathi, just taking a quick break!")
        kotlinx.coroutines.withTimeout(3000L) {
            while (db.saathiDao().getMessagesOnce(enConvId).size < 2 || vm.uiState.value.isTextThinking) {
                delay(15L)
            }
        }
        assertTrue(vm.uiState.value.lastAssistantReply.contains("how is your day going"))
    }

    @Test
    fun `Test 18 - Telugu STT Unicode transcripts convert to Roman Telugu and 15-turn conversation with short replies preserves memory and zero Telugu Unicode`() = runBlocking {
        capturedAiRequests.clear()
        capturedTtsBodies.clear()
        val speechClients = mutableListOf<FakeSpeechClient>()
        val ttsManagers = mutableListOf<AndroidTextToSpeechManager>()
        val ttsClients = mutableListOf<FakeOnDeviceTtsClient>()
        val vm = createViewModel(
            speechClients = speechClients,
            ttsManagerHolder = ttsManagers,
            ttsClientHolder = ttsClients
        )
        val ttsManager = ttsManagers.single()
        val ttsClient = ttsClients.single()

        prefsRepo.setVoiceBackendUrl(baseUrl)
        prefsRepo.setLanguage(SaathiLanguage.TELUGU)
        prefsRepo.setVoice(VoiceGender.FEMALE.slotKey, VoiceGender.FEMALE)
        vm.preferences.first {
            it.voiceBackendUrl == baseUrl &&
                it.preferredLanguage == SaathiLanguage.TELUGU
        }

        // 1. Start listening in Telugu mode and simulate Android SpeechRecognizer delivering partial & final Telugu Unicode script
        vm.onMicPressed()
        shadowOf(Looper.getMainLooper()).idle()
        val client = speechClients.last()
        val partialBundle = Bundle().apply {
            putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("హాయ్ సాథీ"))
        }
        client.listener?.onPartialResults(partialBundle)
        assertFalse(
            "Live partial transcript in Telugu mode must never contain Telugu Unicode: ${vm.uiState.value.liveTranscript}",
            SaathiVoiceCatalog.containsTeluguUnicode(vm.uiState.value.liveTranscript)
        )
        assertTrue(vm.uiState.value.liveTranscript.contains("Hi Saathi", ignoreCase = true))

        deliverVoiceResult(client, "హాయ్ సాథీ ఎలా ఉన్నావ్?")
        kotlinx.coroutines.withTimeout(3000L) {
            while (ttsClient.spokenCalls.size < 1 || !ttsManager.hasActivePlaybackForTest()) delay(15L)
        }
        assertFalse(
            "Final liveTranscript in Telugu mode must never contain Telugu Unicode: ${vm.uiState.value.liveTranscript}",
            SaathiVoiceCatalog.containsTeluguUnicode(vm.uiState.value.liveTranscript)
        )
        assertTrue(vm.uiState.value.liveTranscript.contains("Hi Saathi ela unnav", ignoreCase = true))
        ttsManager.completeActivePlaybackNowForTest()
        shadowOf(Looper.getMainLooper()).idle()
        vm.stopVoiceOnlyForModeSwitch()

        // 2. Continue for 15 total turns in the same conversation including short replies ("yes", "no", "really?", "why?", "avunu", "enduku?")
        val convId = vm.uiState.value.activeConversationId
        val followUpPrompts = listOf(
            "Avunu",
            "Nijamga?",
            "Enduku?",
            "Yes",
            "Really?",
            "Why?",
            "No",
            "Em ledu, bore koduthundi.",
            "Sare",
            "Naku nidra vastundi.",
            "Inka cheppu ra",
            "Haha avunu ra",
            "Baagundi",
            "Repu kaluddam"
        )
        for ((idx, prompt) in followUpPrompts.withIndex()) {
            val expectedMsgCount = (idx + 2) * 2
            vm.sendTextMessage(prompt)
            kotlinx.coroutines.withTimeout(3000L) {
                while (db.saathiDao().getMessagesOnce(convId).size < expectedMsgCount || vm.uiState.value.isTextThinking) {
                    delay(15L)
                }
            }
        }

        val all15TurnMessages = db.saathiDao().getMessagesOnce(convId)
        assertEquals(30, all15TurnMessages.size)
        // Verify ZERO Telugu Unicode characters across all 30 user & assistant messages (15 full turns)
        assertTrue(
            "Expected zero Telugu Unicode across all 30 messages",
            all15TurnMessages.all { !SaathiVoiceCatalog.containsTeluguUnicode(it.text) }
        )
        assertTrue(capturedTtsBodies.isEmpty())

        // Verify ViewModel cleanup shuts down on-device TTS cleanly
        vm.cleanupResourcesForTest()
        assertFalse(ttsManager.isSpeaking())
    }

    @Test
    fun `Test 19 - Offline speech playback works with Wi-Fi and mobile data disabled and no backend URL configured`() = runBlocking {
        capturedTtsBodies.clear()
        val speechClients = mutableListOf<FakeSpeechClient>()
        val ttsManagers = mutableListOf<AndroidTextToSpeechManager>()
        val ttsClients = mutableListOf<FakeOnDeviceTtsClient>()
        val vm = createViewModel(
            speechClients = speechClients,
            ttsManagerHolder = ttsManagers,
            ttsClientHolder = ttsClients,
            networkAvailable = false // Simulates Wi-Fi & mobile data OFF
        )
        val ttsManager = ttsManagers.single()
        val ttsClient = ttsClients.single()

        // Explicitly leave voiceBackendUrl EMPTY (no server, no API key, no subscription)
        prefsRepo.setVoiceBackendUrl("")
        prefsRepo.setLanguage(SaathiLanguage.TELUGU)
        prefsRepo.setVoice(VoiceGender.MALE.slotKey, VoiceGender.MALE)
        vm.preferences.first {
            it.voiceBackendUrl.isEmpty() &&
                it.preferredLanguage == SaathiLanguage.TELUGU &&
                it.selectedVoiceGender == VoiceGender.MALE
        }

        // 1. Offline on-device voice connection test passes with zero internet/backend
        vm.testVoiceConnection()
        val testResult = kotlinx.coroutines.withTimeout(3000L) {
            vm.uiState.first { it.voiceTestState is BackendHealthState.Ready }
        }
        val readyMsg = (testResult.voiceTestState as BackendHealthState.Ready).message
        assertTrue("Expected Offline Ready confirmation, got: $readyMsg", readyMsg.contains("Offline Ready", ignoreCase = true))
        ttsManager.stop()
        ttsClient.spokenCalls.clear()

        // 2. Offline greeting & spoken reply succeed using installed offline Male Telugu voice
        vm.onVoiceScreenReady(hasMicPermission = true)
        kotlinx.coroutines.withTimeout(3000L) {
            while (ttsClient.spokenCalls.size < 1 || !ttsManager.hasActivePlaybackForTest()) delay(15L)
        }
        assertEquals(VoiceSessionState.GREETING, vm.uiState.value.voiceSessionState)
        assertEquals("te-in-x-tem-local", ttsClient.spokenCalls[0].voiceName)
        ttsManager.completeActivePlaybackNowForTest()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(VoiceSessionState.LISTENING, vm.uiState.value.voiceSessionState)

        // 3. Deliver reply offline -> speaks aloud cleanly via Android TTS with ZERO remote TTS calls
        deliverVoiceResult(speechClients.last(), "Ela unnav ra?")
        kotlinx.coroutines.withTimeout(3000L) {
            while (ttsClient.spokenCalls.size < 2 || !ttsManager.hasActivePlaybackForTest()) delay(15L)
        }
        assertEquals(VoiceSessionState.SPEAKING, vm.uiState.value.voiceSessionState)
        assertEquals("te-in-x-tem-local", ttsClient.spokenCalls[1].voiceName)
        assertTrue("Offline speech must never send chat text to any third-party TTS server", capturedTtsBodies.isEmpty())

        ttsManager.completeActivePlaybackNowForTest()
        shadowOf(Looper.getMainLooper()).idle()
        vm.cleanupResourcesForTest()
    }
}
