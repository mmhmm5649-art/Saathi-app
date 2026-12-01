package com.example.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Bundle
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import androidx.test.core.app.ApplicationProvider
import com.example.model.SaathiLanguage
import com.example.model.SaathiVoiceCatalog
import com.example.model.VoiceGender
import kotlinx.coroutines.runBlocking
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
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AndroidTextToSpeechManagerTest {

    private data class FakeVoiceHandle(
        override val name: String,
        override val locale: Locale,
        override val isNetworkConnectionRequired: Boolean = false,
        override val features: Set<String> = emptySet(),
        override val quality: Int = Voice.QUALITY_HIGH,
        override val latency: Int = Voice.LATENCY_LOW,
        override val platformVoice: Voice? = null
    ) : TtsVoiceHandle

    private data class SpokenCall(
        val text: String,
        val queueMode: Int,
        val utteranceId: String,
        val voiceName: String?,
        val localeTag: String?,
        val speechRate: Float,
        val volume: Float
    )

    private class FakeTtsClient(
        private val voices: Set<TtsVoiceHandle>,
        private val languageSupportMap: Map<String, Int> = emptyMap(),
        private val defaultEngineName: String = "com.google.android.tts"
    ) : TextToSpeechClient {
        var listener: UtteranceProgressListener? = null
        var selectedVoice: TtsVoiceHandle? = null
        var selectedLocale: Locale? = null
        var lastSpeechRate: Float = 1.0f
        var stopCount: Int = 0
        var shutdownCount: Int = 0
        var speakingNow: Boolean = false
        var failNextSpeak: Boolean = false
        val spokenCalls = CopyOnWriteArrayList<SpokenCall>()

        override fun isLanguageAvailable(locale: Locale): Int {
            val lang = locale.language.lowercase(Locale.ROOT)
            languageSupportMap[lang]?.let { return it }
            val matching = voices.filter { it.locale.language.equals(lang, ignoreCase = true) }
            return when {
                matching.any { !it.features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) } ->
                    TextToSpeech.LANG_COUNTRY_AVAILABLE
                matching.isNotEmpty() -> TextToSpeech.LANG_MISSING_DATA
                else -> TextToSpeech.LANG_NOT_SUPPORTED
            }
        }

        override fun setLanguage(locale: Locale): Int {
            selectedLocale = locale
            return isLanguageAvailable(locale)
        }

        override fun getVoices(): Set<TtsVoiceHandle> = voices

        override fun getDefaultVoice(): TtsVoiceHandle? = voices.firstOrNull()

        override fun setVoice(voice: TtsVoiceHandle): Int {
            selectedVoice = voice
            selectedLocale = voice.locale
            return TextToSpeech.SUCCESS
        }

        override fun setSpeechRate(speechRate: Float): Int {
            lastSpeechRate = speechRate
            return TextToSpeech.SUCCESS
        }

        override fun setPitch(pitch: Float): Int = TextToSpeech.SUCCESS

        override fun setAudioAttributes(audioAttributes: AudioAttributes): Int = TextToSpeech.SUCCESS

        override fun setOnUtteranceProgressListener(listener: UtteranceProgressListener): Int {
            this.listener = listener
            return TextToSpeech.SUCCESS
        }

        override fun speak(text: CharSequence, queueMode: Int, params: Bundle?, utteranceId: String): Int {
            if (failNextSpeak) {
                failNextSpeak = false
                return TextToSpeech.ERROR
            }
            speakingNow = true
            val vol = params?.getFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1f) ?: 1f
            spokenCalls.add(
                SpokenCall(
                    text = text.toString(),
                    queueMode = queueMode,
                    utteranceId = utteranceId,
                    voiceName = selectedVoice?.name,
                    localeTag = selectedLocale?.toLanguageTag(),
                    speechRate = lastSpeechRate,
                    volume = vol
                )
            )
            return TextToSpeech.SUCCESS
        }

        override fun stop(): Int {
            stopCount++
            speakingNow = false
            return TextToSpeech.SUCCESS
        }

        override fun isSpeaking(): Boolean = speakingNow

        override fun shutdown() {
            shutdownCount++
            speakingNow = false
        }

        override fun getDefaultEngine(): String = defaultEngineName

        fun simulateStartAndDoneAll() {
            for (call in spokenCalls) {
                listener?.onStart(call.utteranceId)
                listener?.onDone(call.utteranceId)
            }
            speakingNow = false
        }
    }

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        shadowOf(audioManager).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
    }

    @Test
    fun `dynamically detects offline, online-only, missing-data, and unsupported status across all 11 languages honestly`() {
        val voices = setOf<TtsVoiceHandle>(
            // Telugu: offline female + offline male
            FakeVoiceHandle("te-in-x-tef-local", Locale.forLanguageTag("te-IN"), isNetworkConnectionRequired = false),
            FakeVoiceHandle("te-in-x-tem-local", Locale.forLanguageTag("te-IN"), isNetworkConnectionRequired = false),
            // Hindi: offline female + online male
            FakeVoiceHandle("hi-in-x-hia-local", Locale.forLanguageTag("hi-IN"), isNetworkConnectionRequired = false),
            FakeVoiceHandle("hi-in-x-hid-network", Locale.forLanguageTag("hi-IN"), isNetworkConnectionRequired = true),
            // English: offline female + offline male
            FakeVoiceHandle("en-in-x-ena-local", Locale.forLanguageTag("en-IN"), isNetworkConnectionRequired = false),
            FakeVoiceHandle("en-in-x-end-local", Locale.forLanguageTag("en-IN"), isNetworkConnectionRequired = false),
            // Tamil: offline female only (no male voice on device)
            FakeVoiceHandle("ta-in-x-taf-local", Locale.forLanguageTag("ta-IN"), isNetworkConnectionRequired = false),
            // Malayalam: online-only voice
            FakeVoiceHandle("ml-in-x-mlf-network", Locale.forLanguageTag("ml-IN"), isNetworkConnectionRequired = true),
            // Kannada: listed by engine, NOT installed yet
            FakeVoiceHandle(
                "kn-in-x-knf-local",
                Locale.forLanguageTag("kn-IN"),
                isNetworkConnectionRequired = false,
                features = setOf(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)
            ),
            // Bengali: offline male only
            FakeVoiceHandle("bn-in-x-bnm-local", Locale.forLanguageTag("bn-IN"), isNetworkConnectionRequired = false),
            // Marathi: offline unspecified voice
            FakeVoiceHandle("mr-in-x-default-local", Locale.forLanguageTag("mr-IN"), isNetworkConnectionRequired = false),
            // Gujarati: offline female
            FakeVoiceHandle("gu-in-x-guf-local", Locale.forLanguageTag("gu-IN"), isNetworkConnectionRequired = false),
            // Punjabi: missing data via language map
            // Bhojpuri: NOT supported on engine
        )

        val fakeClient = FakeTtsClient(
            voices = voices,
            languageSupportMap = mapOf(
                "pa" to TextToSpeech.LANG_MISSING_DATA,
                "bho" to TextToSpeech.LANG_NOT_SUPPORTED
            )
        )

        val manager = AndroidTextToSpeechManager(
            context = context,
            clientFactory = { _, onInit ->
                onInit(TextToSpeech.SUCCESS, fakeClient)
                fakeClient
            },
            networkStatusProvider = { true }
        )

        val snap = manager.snapshot.value
        assertEquals(TtsEngineInitState.READY, snap.initState)
        assertEquals("Google Speech Services (On-Device)", snap.engineLabel)
        assertEquals(11, snap.languages.size)

        // Telugu: offline ready with BOTH female & male
        val te = snap.forLanguage(SaathiLanguage.TELUGU)
        assertEquals(TtsLanguageAvailability.AVAILABLE_OFFLINE, te.availability)
        assertTrue(te.hasFemaleVoice)
        assertTrue(te.hasMaleVoice)
        assertEquals("te-in-x-tef-local", te.bestFemaleVoice?.name)
        assertEquals("te-in-x-tem-local", te.bestMaleVoice?.name)

        // Tamil: offline ready, ONLY female (never pretends male exists!)
        val ta = snap.forLanguage(SaathiLanguage.TAMIL)
        assertEquals(TtsLanguageAvailability.AVAILABLE_OFFLINE, ta.availability)
        assertTrue(ta.hasFemaleVoice)
        assertFalse(ta.hasMaleVoice)
        assertNull(ta.bestMaleVoice)

        // Malayalam: online-only
        val ml = snap.forLanguage(SaathiLanguage.MALAYALAM)
        assertEquals(TtsLanguageAvailability.AVAILABLE_ONLINE_ONLY, ml.availability)
        assertFalse(ml.isSpeakableOffline)

        // Kannada & Punjabi: missing data
        assertEquals(TtsLanguageAvailability.MISSING_DATA, snap.forLanguage(SaathiLanguage.KANNADA).availability)
        assertEquals(TtsLanguageAvailability.MISSING_DATA, snap.forLanguage(SaathiLanguage.PUNJABI).availability)

        // Bengali, Marathi, Gujarati, Hindi, English: offline ready
        assertEquals(TtsLanguageAvailability.AVAILABLE_OFFLINE, snap.forLanguage(SaathiLanguage.BENGALI).availability)
        assertEquals(TtsLanguageAvailability.AVAILABLE_OFFLINE, snap.forLanguage(SaathiLanguage.MARATHI).availability)
        assertEquals(TtsLanguageAvailability.AVAILABLE_OFFLINE, snap.forLanguage(SaathiLanguage.GUJARATI).availability)
        assertEquals(TtsLanguageAvailability.AVAILABLE_OFFLINE, snap.forLanguage(SaathiLanguage.HINDI).availability)
        assertEquals(TtsLanguageAvailability.AVAILABLE_OFFLINE, snap.forLanguage(SaathiLanguage.ENGLISH).availability)

        // Bhojpuri: NEVER falsely marked supported when engine reports LANG_NOT_SUPPORTED
        val bho = snap.forLanguage(SaathiLanguage.BHOJPURI)
        assertEquals(TtsLanguageAvailability.NOT_SUPPORTED, bho.availability)
        assertFalse(bho.isSpeakableNow)
        assertTrue(bho.statusDetail.contains("Bhojpuri", ignoreCase = true))

        manager.shutdown()
        assertEquals(TtsEngineInitState.SHUTDOWN, manager.snapshot.value.initState)
        assertEquals(1, fakeClient.shutdownCount)
    }

    @Test
    fun `voice selection picks matching Female or Male offline voice and reports honest fallback when gender is absent`() {
        val voices = setOf<TtsVoiceHandle>(
            FakeVoiceHandle("te-in-x-tef-network", Locale.forLanguageTag("te-IN"), isNetworkConnectionRequired = true),
            FakeVoiceHandle("te-in-x-tef-local", Locale.forLanguageTag("te-IN"), isNetworkConnectionRequired = false),
            FakeVoiceHandle("te-in-x-tem-local", Locale.forLanguageTag("te-IN"), isNetworkConnectionRequired = false),
            FakeVoiceHandle("ta-in-x-taf-local", Locale.forLanguageTag("ta-IN"), isNetworkConnectionRequired = false)
        )
        val fakeClient = FakeTtsClient(voices)
        val manager = AndroidTextToSpeechManager(
            context = context,
            clientFactory = { _, onInit -> onInit(TextToSpeech.SUCCESS, fakeClient); fakeClient },
            networkStatusProvider = { true }
        )

        // Female Telugu strictly prefers offline voice over network voice
        val teFemale = manager.resolveVoiceSelection(SaathiLanguage.TELUGU, VoiceGender.FEMALE)
        assertEquals("te-in-x-tef-local", teFemale.voice?.name)
        assertTrue(teFemale.matchedRequestedGender)
        assertTrue(teFemale.offlineCapable)

        // Male Telugu picks installed offline Male voice
        val teMale = manager.resolveVoiceSelection(SaathiLanguage.TELUGU, VoiceGender.MALE)
        assertEquals("te-in-x-tem-local", teMale.voice?.name)
        assertTrue(teMale.matchedRequestedGender)
        assertTrue(teMale.offlineCapable)

        // Tamil Male falls back honestly to installed Tamil Female voice with matchedRequestedGender = false
        val taMale = manager.resolveVoiceSelection(SaathiLanguage.TAMIL, VoiceGender.MALE)
        assertEquals("ta-in-x-taf-local", taMale.voice?.name)
        assertFalse(taMale.matchedRequestedGender)
        assertTrue(taMale.statusNote.contains("No separate Male voice installed", ignoreCase = true))

        manager.shutdown()
    }

    @Test
    fun `speaks a reply completely offline when Wi-Fi and mobile data are disabled using installed offline voice data`() = runBlocking {
        val networkOnline = AtomicBoolean(false) // Simulates Wi-Fi & mobile data OFF (Airplane mode)
        val voices = setOf<TtsVoiceHandle>(
            FakeVoiceHandle("te-in-x-tef-local", Locale.forLanguageTag("te-IN"), isNetworkConnectionRequired = false),
            FakeVoiceHandle("te-in-x-tem-local", Locale.forLanguageTag("te-IN"), isNetworkConnectionRequired = false),
            FakeVoiceHandle("ml-in-x-mlf-network", Locale.forLanguageTag("ml-IN"), isNetworkConnectionRequired = true)
        )
        val fakeClient = FakeTtsClient(voices)
        val manager = AndroidTextToSpeechManager(
            context = context,
            clientFactory = { _, onInit -> onInit(TextToSpeech.SUCCESS, fakeClient); fakeClient },
            networkStatusProvider = { networkOnline.get() }
        )

        assertFalse(manager.snapshot.value.isNetworkAvailable)

        // 1. Offline Telugu reply succeeds with Roman Telugu -> Telugu Unicode phonetic conversion
        var started = false
        var completed = false
        var error: String? = null
        manager.speak(
            rawText = "Nenu baane unna ra 😂 Nuvvu cheppu, em chestunnav?",
            language = SaathiLanguage.TELUGU,
            voiceGender = VoiceGender.MALE,
            speed = 1.05f,
            volume = 0.9f,
            onSpeechStarted = { started = true },
            onCompletion = { completed = true },
            onError = { error = it }
        )

        assertNull("Offline speech should not fail when offline voice data is installed", error)
        assertEquals(1, fakeClient.spokenCalls.size)
        val call = fakeClient.spokenCalls[0]
        assertEquals("te-in-x-tem-local", call.voiceName)
        assertEquals(1.05f, call.speechRate, 0.01f)
        assertEquals(0.9f, call.volume, 0.01f)
        // Spoken text should be Telugu script for authentic Android TTS pronunciation with emoji stripped
        assertTrue(SaathiVoiceCatalog.containsTeluguUnicode(call.text))
        assertFalse(call.text.contains("😂"))

        // Verify playback state transitions: PREPARING -> SPEAKING -> COMPLETED
        assertEquals(TtsPlaybackState.PREPARING, manager.playbackState.value)
        fakeClient.listener?.onStart(call.utteranceId)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(TtsPlaybackState.SPEAKING, manager.playbackState.value)
        assertTrue(started)

        fakeClient.listener?.onDone(call.utteranceId)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(TtsPlaybackState.COMPLETED, manager.playbackState.value)
        assertTrue(completed)

        // 2. Offline testOnDeviceVoice succeeds offline for Telugu
        val testRes = manager.testOnDeviceVoice(SaathiLanguage.TELUGU, VoiceGender.FEMALE)
        assertTrue(testRes.isSuccess)
        assertTrue(testRes.getOrNull().orEmpty().contains("Offline Ready", ignoreCase = true))

        // 3. Offline Malayalam (online-only voice) fails honestly with offline install guidance
        var mlError: String? = null
        manager.speak(
            rawText = "എനിക്ക് സുഖമാണ്!",
            language = SaathiLanguage.MALAYALAM,
            voiceGender = VoiceGender.FEMALE,
            onError = { mlError = it }
        )
        assertNotNull(mlError)
        assertTrue(mlError!!.contains("offline", ignoreCase = true))
        assertEquals(TtsPlaybackState.ERROR, manager.playbackState.value)

        manager.shutdown()
    }

    @Test
    fun `cancellation stops playback safely and ignores stale utterance callbacks`() = runBlocking {
        val voices = setOf<TtsVoiceHandle>(
            FakeVoiceHandle("en-in-x-ena-local", Locale.forLanguageTag("en-IN"), isNetworkConnectionRequired = false)
        )
        val fakeClient = FakeTtsClient(voices)
        val manager = AndroidTextToSpeechManager(
            context = context,
            clientFactory = { _, onInit -> onInit(TextToSpeech.SUCCESS, fakeClient); fakeClient },
            networkStatusProvider = { false }
        )

        var completionCount = 0
        manager.speak(
            rawText = "Hey friend, let's catch up today!",
            language = SaathiLanguage.ENGLISH,
            voiceGender = VoiceGender.FEMALE,
            onCompletion = { completionCount++ }
        )
        val uttId = fakeClient.spokenCalls.last().utteranceId
        fakeClient.listener?.onStart(uttId)
        assertEquals(TtsPlaybackState.SPEAKING, manager.playbackState.value)

        // Cancel mid-speech
        manager.stop()
        assertEquals(TtsPlaybackState.STOPPED, manager.playbackState.value)

        // Stale onDone callback from previous cancelled utterance must be ignored
        fakeClient.listener?.onDone(uttId)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, completionCount)
        assertEquals(TtsPlaybackState.STOPPED, manager.playbackState.value)

        manager.shutdown()
    }

    @Test
    fun `handles engine initialization failure gracefully without crashing`() = runBlocking {
        val fakeClient = FakeTtsClient(emptySet())
        val manager = AndroidTextToSpeechManager(
            context = context,
            clientFactory = { _, onInit ->
                onInit(TextToSpeech.ERROR, fakeClient)
                fakeClient
            },
            networkStatusProvider = { false }
        )

        assertEquals(TtsEngineInitState.ERROR, manager.snapshot.value.initState)
        assertNotNull(manager.snapshot.value.errorMessage)

        var errMsg: String? = null
        manager.speak(
            rawText = "Hello",
            language = SaathiLanguage.ENGLISH,
            voiceGender = VoiceGender.FEMALE,
            onError = { errMsg = it }
        )
        assertNotNull(errMsg)
        assertEquals(TtsPlaybackState.ERROR, manager.playbackState.value)

        manager.shutdown()
    }

    @Test
    fun `chunks long replies safely using QUEUE_FLUSH then QUEUE_ADD`() = runBlocking {
        val voices = setOf<TtsVoiceHandle>(
            FakeVoiceHandle("en-in-x-ena-local", Locale.forLanguageTag("en-IN"), isNetworkConnectionRequired = false)
        )
        val fakeClient = FakeTtsClient(voices)
        val manager = AndroidTextToSpeechManager(
            context = context,
            clientFactory = { _, onInit -> onInit(TextToSpeech.SUCCESS, fakeClient); fakeClient },
            networkStatusProvider = { false }
        )

        val longReply = (1..80).joinToString(" ") {
            "This is a warm conversational sentence number $it about our day together."
        }
        var completed = false
        manager.speak(
            rawText = longReply,
            language = SaathiLanguage.ENGLISH,
            voiceGender = VoiceGender.FEMALE,
            onCompletion = { completed = true }
        )

        assertTrue("Long reply should be split into multiple TTS queue chunks", fakeClient.spokenCalls.size >= 2)
        assertEquals(TextToSpeech.QUEUE_FLUSH, fakeClient.spokenCalls.first().queueMode)
        assertEquals(TextToSpeech.QUEUE_ADD, fakeClient.spokenCalls[1].queueMode)

        // Completing only first chunk must NOT fire completion yet
        fakeClient.listener?.onStart(fakeClient.spokenCalls.first().utteranceId)
        fakeClient.listener?.onDone(fakeClient.spokenCalls.first().utteranceId)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(completed)

        // Completing final chunk fires completion
        fakeClient.listener?.onDone(fakeClient.spokenCalls.last().utteranceId)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(completed)
        assertEquals(TtsPlaybackState.COMPLETED, manager.playbackState.value)

        manager.shutdown()
    }
}
