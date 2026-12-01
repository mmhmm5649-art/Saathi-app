package com.example.voice

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import com.example.model.SaathiLanguage
import com.example.model.SaathiVoiceCatalog
import com.example.model.VoiceGender
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

enum class TtsEngineInitState {
    INITIALIZING,
    READY,
    ERROR,
    SHUTDOWN
}

enum class TtsLanguageAvailability {
    AVAILABLE_OFFLINE,
    AVAILABLE_ONLINE_ONLY,
    MISSING_DATA,
    NOT_SUPPORTED,
    ENGINE_UNAVAILABLE
}

enum class DetectedVoiceGender {
    FEMALE,
    MALE,
    UNSPECIFIED
}

enum class TtsPlaybackState {
    IDLE,
    PREPARING,
    SPEAKING,
    STOPPED,
    COMPLETED,
    ERROR
}

data class DeviceTtsVoiceInfo(
    val name: String,
    val displayName: String,
    val localeTag: String,
    val languageIso: String,
    val detectedGender: DetectedVoiceGender,
    val isOfflineReady: Boolean,
    val isInstalled: Boolean,
    val quality: Int,
    val latency: Int
)

data class LanguageVoiceAvailability(
    val language: SaathiLanguage,
    val availability: TtsLanguageAvailability,
    val installedVoices: List<DeviceTtsVoiceInfo> = emptyList(),
    val offlineVoiceCount: Int = 0,
    val hasFemaleVoice: Boolean = false,
    val hasMaleVoice: Boolean = false,
    val bestFemaleVoice: DeviceTtsVoiceInfo? = null,
    val bestMaleVoice: DeviceTtsVoiceInfo? = null,
    val bestDefaultVoice: DeviceTtsVoiceInfo? = null,
    val statusDetail: String = ""
) {
    val isSpeakableOffline: Boolean
        get() = availability == TtsLanguageAvailability.AVAILABLE_OFFLINE

    val isSpeakableNow: Boolean
        get() = availability == TtsLanguageAvailability.AVAILABLE_OFFLINE ||
            availability == TtsLanguageAvailability.AVAILABLE_ONLINE_ONLY
}

data class OnDeviceTtsSnapshot(
    val initState: TtsEngineInitState = TtsEngineInitState.INITIALIZING,
    val enginePackage: String = "",
    val engineLabel: String = "Android Text-to-Speech",
    val isNetworkAvailable: Boolean = true,
    val errorMessage: String? = null,
    val languages: Map<SaathiLanguage, LanguageVoiceAvailability> = emptyMap()
) {
    fun forLanguage(language: SaathiLanguage): LanguageVoiceAvailability {
        return languages[language] ?: LanguageVoiceAvailability(
            language = language,
            availability = when (initState) {
                TtsEngineInitState.INITIALIZING -> TtsLanguageAvailability.ENGINE_UNAVAILABLE
                TtsEngineInitState.ERROR, TtsEngineInitState.SHUTDOWN -> TtsLanguageAvailability.ENGINE_UNAVAILABLE
                TtsEngineInitState.READY -> TtsLanguageAvailability.NOT_SUPPORTED
            },
            statusDetail = when (initState) {
                TtsEngineInitState.INITIALIZING -> "Checking installed Android TTS voices..."
                TtsEngineInitState.ERROR -> errorMessage ?: "Android TTS engine unavailable on this device."
                TtsEngineInitState.SHUTDOWN -> "TTS engine stopped."
                TtsEngineInitState.READY -> "${language.displayName} is not reported by the installed TTS engine."
            }
        )
    }
}

data class VoiceSelectionResult(
    val voice: DeviceTtsVoiceInfo?,
    val locale: Locale,
    val matchedRequestedGender: Boolean,
    val offlineCapable: Boolean,
    val statusNote: String
)

interface TtsVoiceHandle {
    val name: String
    val locale: Locale
    val quality: Int
    val latency: Int
    val isNetworkConnectionRequired: Boolean
    val features: Set<String>
    val platformVoice: Voice?
}

class PlatformTtsVoiceHandle(
    override val platformVoice: Voice
) : TtsVoiceHandle {
    override val name: String get() = platformVoice.name.orEmpty()
    override val locale: Locale get() = platformVoice.locale ?: Locale.getDefault()
    override val quality: Int get() = platformVoice.quality
    override val latency: Int get() = platformVoice.latency
    override val isNetworkConnectionRequired: Boolean get() = platformVoice.isNetworkConnectionRequired
    override val features: Set<String> get() = platformVoice.features.orEmpty()
}

interface TextToSpeechClient {
    fun isLanguageAvailable(locale: Locale): Int
    fun setLanguage(locale: Locale): Int
    fun getVoices(): Set<TtsVoiceHandle>
    fun getDefaultVoice(): TtsVoiceHandle?
    fun setVoice(voice: TtsVoiceHandle): Int
    fun setSpeechRate(speechRate: Float): Int
    fun setPitch(pitch: Float): Int
    fun setAudioAttributes(audioAttributes: AudioAttributes): Int
    fun setOnUtteranceProgressListener(listener: UtteranceProgressListener): Int
    fun speak(text: CharSequence, queueMode: Int, params: Bundle?, utteranceId: String): Int
    fun stop(): Int
    fun isSpeaking(): Boolean
    fun shutdown()
    fun getDefaultEngine(): String
}

fun interface TextToSpeechClientFactory {
    fun create(context: Context, onInit: (status: Int, client: TextToSpeechClient) -> Unit): TextToSpeechClient
}

fun interface NetworkStatusProvider {
    fun isNetworkAvailable(): Boolean
}

object DefaultTextToSpeechClientFactory : TextToSpeechClientFactory {
    override fun create(context: Context, onInit: (status: Int, client: TextToSpeechClient) -> Unit): TextToSpeechClient {
        var wrapper: TextToSpeechClient? = null
        val appContext = context.applicationContext
        val tts = TextToSpeech(appContext) { status ->
            wrapper?.let { onInit(status, it) }
        }
        val created = object : TextToSpeechClient {
            override fun isLanguageAvailable(locale: Locale): Int =
                runCatching { tts.isLanguageAvailable(locale) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)

            override fun setLanguage(locale: Locale): Int =
                runCatching { tts.setLanguage(locale) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)

            override fun getVoices(): Set<TtsVoiceHandle> =
                runCatching {
                    tts.voices.orEmpty().map { PlatformTtsVoiceHandle(it) }.toSet()
                }.getOrDefault(emptySet())

            override fun getDefaultVoice(): TtsVoiceHandle? =
                runCatching { tts.defaultVoice?.let { PlatformTtsVoiceHandle(it) } }.getOrNull()

            override fun setVoice(voice: TtsVoiceHandle): Int =
                runCatching {
                    val platform = voice.platformVoice ?: return TextToSpeech.ERROR
                    tts.setVoice(platform)
                }.getOrDefault(TextToSpeech.ERROR)

            override fun setSpeechRate(speechRate: Float): Int =
                runCatching { tts.setSpeechRate(speechRate) }.getOrDefault(TextToSpeech.ERROR)

            override fun setPitch(pitch: Float): Int =
                runCatching { tts.setPitch(pitch) }.getOrDefault(TextToSpeech.ERROR)

            override fun setAudioAttributes(audioAttributes: AudioAttributes): Int =
                runCatching { tts.setAudioAttributes(audioAttributes) }.getOrDefault(TextToSpeech.ERROR)

            override fun setOnUtteranceProgressListener(listener: UtteranceProgressListener): Int =
                runCatching { tts.setOnUtteranceProgressListener(listener) }.getOrDefault(TextToSpeech.ERROR)

            override fun speak(text: CharSequence, queueMode: Int, params: Bundle?, utteranceId: String): Int =
                runCatching { tts.speak(text, queueMode, params, utteranceId) }.getOrDefault(TextToSpeech.ERROR)

            override fun stop(): Int =
                runCatching { tts.stop() }.getOrDefault(TextToSpeech.ERROR)

            override fun isSpeaking(): Boolean =
                runCatching { tts.isSpeaking }.getOrDefault(false)

            override fun shutdown() {
                runCatching { tts.stop() }
                runCatching { tts.shutdown() }
            }

            override fun getDefaultEngine(): String =
                runCatching { tts.defaultEngine.orEmpty() }.getOrDefault("")
        }
        wrapper = created
        return created
    }
}

class DefaultNetworkStatusProvider(private val context: Context) : NetworkStatusProvider {
    override fun isNetworkAvailable(): Boolean {
        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val activeNetwork = cm.activeNetwork ?: return false
        val capabilities = cm.getNetworkCapabilities(activeNetwork) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN))
    }
}

/**
 * Completely free, on-device Android native [TextToSpeech] manager for SAATHI.
 *
 * - Uses zero commercial API keys, subscriptions, or remote TTS endpoints.
 * - Never sends chat text to any third-party TTS service.
 * - Dynamically queries installed Android TTS engines, languages, offline voice data, and Female/Male voices.
 * - Strictly prefers offline installed voices so playback works with mobile data and Wi-Fi disabled.
 * - Handles audio focus, cancellation, multi-chunk long replies, and lifecycle shutdown safely.
 */
class AndroidTextToSpeechManager(
    context: Context,
    private val clientFactory: TextToSpeechClientFactory = DefaultTextToSpeechClientFactory,
    private val networkStatusProvider: NetworkStatusProvider = DefaultNetworkStatusProvider(context)
) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val sessionCounter = AtomicLong(0L)
    private val isShutdownFlag = AtomicBoolean(false)

    @Volatile
    private var initDeferred = CompletableDeferred<Boolean>()

    @Volatile
    private var client: TextToSpeechClient? = null

    @Volatile
    private var voiceHandlesByName: Map<String, TtsVoiceHandle> = emptyMap()

    @Volatile
    private var activeSessionId: Long = 0L

    @Volatile
    private var activeFinalUtteranceId: String? = null

    @Volatile
    private var activeFirstAudioCallback: (() -> Unit)? = null

    @Volatile
    private var activeCompletionCallback: (() -> Unit)? = null

    @Volatile
    private var activeInterruptedCallback: (() -> Unit)? = null

    @Volatile
    private var activeErrorCallback: ((String) -> Unit)? = null

    @Volatile
    private var activeSpeechStartReported = false

    private var focusRequest: AudioFocusRequest? = null

    private val _snapshot = MutableStateFlow(OnDeviceTtsSnapshot())
    val snapshot: StateFlow<OnDeviceTtsSnapshot> = _snapshot.asStateFlow()

    private val _playbackState = MutableStateFlow(TtsPlaybackState.IDLE)
    val playbackState: StateFlow<TtsPlaybackState> = _playbackState.asStateFlow()

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                val interrupted = activeInterruptedCallback
                stop()
                interrupted?.invoke()
            }
            else -> {}
        }
    }

    private val utteranceListener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) {
            val id = utteranceId ?: return
            val session = parseSessionId(id) ?: return
            if (session != activeSessionId) return
            _playbackState.value = TtsPlaybackState.SPEAKING
            if (!activeSpeechStartReported) {
                activeSpeechStartReported = true
                val firstCb = activeFirstAudioCallback
                activeFirstAudioCallback = null
                dispatchToMain { firstCb?.invoke() }
            }
        }

        override fun onDone(utteranceId: String?) {
            val id = utteranceId ?: return
            val session = parseSessionId(id) ?: return
            if (session != activeSessionId) return
            if (id != activeFinalUtteranceId) return
            val completion = activeCompletionCallback
            clearActiveSessionCallbacks()
            abandonAudioFocus()
            _playbackState.value = TtsPlaybackState.COMPLETED
            dispatchToMain { completion?.invoke() }
        }

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) {
            handleUtteranceError(utteranceId, TextToSpeech.ERROR)
        }

        override fun onError(utteranceId: String?, errorCode: Int) {
            handleUtteranceError(utteranceId, errorCode)
        }

        override fun onStop(utteranceId: String?, interrupted: Boolean) {
            val id = utteranceId ?: return
            val session = parseSessionId(id) ?: return
            if (session != activeSessionId) return
            clearActiveSessionCallbacks()
            abandonAudioFocus()
            _playbackState.value = TtsPlaybackState.STOPPED
        }
    }

    init {
        initializeEngine()
    }

    private fun initializeEngine() {
        if (isShutdownFlag.get()) return
        _snapshot.value = _snapshot.value.copy(
            initState = TtsEngineInitState.INITIALIZING,
            errorMessage = null
        )
        initDeferred = CompletableDeferred()
        try {
            client = clientFactory.create(appContext) { status, initializedClient ->
                if (isShutdownFlag.get()) {
                    runCatching { initializedClient.shutdown() }
                    initDeferred.complete(false)
                    return@create
                }
                if (status == TextToSpeech.SUCCESS) {
                    client = initializedClient
                    runCatching { initializedClient.setAudioAttributes(buildSpeechAudioAttributes()) }
                    runCatching { initializedClient.setOnUtteranceProgressListener(utteranceListener) }
                    refreshAvailabilityInternal(initializedClient)
                    initDeferred.complete(true)
                } else {
                    _snapshot.value = OnDeviceTtsSnapshot(
                        initState = TtsEngineInitState.ERROR,
                        isNetworkAvailable = networkStatusProvider.isNetworkAvailable(),
                        errorMessage = "Android Text-to-Speech failed to initialize on this device (code $status). Open Android TTS Settings to select or install a speech engine."
                    )
                    initDeferred.complete(false)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to create Android TextToSpeech client", e)
            _snapshot.value = OnDeviceTtsSnapshot(
                initState = TtsEngineInitState.ERROR,
                isNetworkAvailable = networkStatusProvider.isNetworkAvailable(),
                errorMessage = "No Android Text-to-Speech engine is available on this device."
            )
            initDeferred.complete(false)
        }
    }

    /**
     * Re-queries installed languages and voices from Android's TTS engine.
     * Call when returning to the app after installing offline voice data in system settings.
     */
    fun refreshAvailability(): OnDeviceTtsSnapshot {
        if (isShutdownFlag.get()) return _snapshot.value
        val activeClient = client
        if (activeClient != null && _snapshot.value.initState == TtsEngineInitState.READY) {
            return refreshAvailabilityInternal(activeClient)
        }
        if (_snapshot.value.initState == TtsEngineInitState.ERROR) {
            initializeEngine()
        }
        return _snapshot.value
    }

    private fun refreshAvailabilityInternal(ttsClient: TextToSpeechClient): OnDeviceTtsSnapshot {
        val networkOnline = networkStatusProvider.isNetworkAvailable()
        val rawVoices = runCatching { ttsClient.getVoices() }.getOrDefault(emptySet())
        voiceHandlesByName = rawVoices.associateBy { it.name }
        val enginePkg = runCatching { ttsClient.getDefaultEngine() }.getOrDefault("")
        val engineLabel = friendlyEngineLabel(enginePkg)

        val languageMap = linkedMapOf<SaathiLanguage, LanguageVoiceAvailability>()
        for (lang in SaathiLanguage.entries) {
            languageMap[lang] = evaluateLanguageAvailability(ttsClient, lang, rawVoices)
        }

        val next = OnDeviceTtsSnapshot(
            initState = TtsEngineInitState.READY,
            enginePackage = enginePkg,
            engineLabel = engineLabel,
            isNetworkAvailable = networkOnline,
            errorMessage = null,
            languages = languageMap
        )
        _snapshot.value = next
        return next
    }

    private fun evaluateLanguageAvailability(
        ttsClient: TextToSpeechClient,
        language: SaathiLanguage,
        allVoices: Set<TtsVoiceHandle>
    ): LanguageVoiceAvailability {
        val candidateLocales = candidateLocalesFor(language)
        var bestLangCode = TextToSpeech.LANG_NOT_SUPPORTED
        for (loc in candidateLocales) {
            val code = runCatching { ttsClient.isLanguageAvailable(loc) }
                .getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
            if (code > bestLangCode) {
                bestLangCode = code
            }
        }

        val matchingRaw = allVoices.filter { voice ->
            voiceMatchesLanguage(voice, language)
        }

        val mappedAll = matchingRaw.map { toDeviceVoiceInfo(it, language) }
        val installed = mappedAll.filter { it.isInstalled }
            .sortedWith(voicePreferenceComparator(language))
        val offlineInstalled = installed.filter { it.isOfflineReady }
        val onlineOnlyInstalled = installed.filter { !it.isOfflineReady }

        val bestFemale = installed.firstOrNull { it.detectedGender == DetectedVoiceGender.FEMALE }
        val bestMale = installed.firstOrNull { it.detectedGender == DetectedVoiceGender.MALE }
        val bestDefault = offlineInstalled.firstOrNull() ?: installed.firstOrNull()

        val availability = when {
            offlineInstalled.isNotEmpty() -> TtsLanguageAvailability.AVAILABLE_OFFLINE
            onlineOnlyInstalled.isNotEmpty() -> TtsLanguageAvailability.AVAILABLE_ONLINE_ONLY
            bestLangCode >= TextToSpeech.LANG_AVAILABLE && matchingRaw.isEmpty() -> {
                // Legacy OEM TTS engine reports language available without enumerating Voice objects
                TtsLanguageAvailability.AVAILABLE_OFFLINE
            }
            bestLangCode == TextToSpeech.LANG_MISSING_DATA ||
                (matchingRaw.isNotEmpty() && installed.isEmpty()) -> TtsLanguageAvailability.MISSING_DATA
            else -> TtsLanguageAvailability.NOT_SUPPORTED
        }

        val detail = when (availability) {
            TtsLanguageAvailability.AVAILABLE_OFFLINE -> {
                when {
                    bestFemale != null && bestMale != null ->
                        "Offline ready • ${offlineInstalled.size} installed voice(s) (Female & Male)"
                    bestFemale != null ->
                        "Offline ready • Female voice installed (no separate Male voice detected on device)"
                    bestMale != null ->
                        "Offline ready • Male voice installed (no separate Female voice detected on device)"
                    offlineInstalled.isNotEmpty() ->
                        "Offline ready • ${offlineInstalled.size} device voice(s) installed (gender not tagged by engine)"
                    else ->
                        "Offline ready • Default engine voice available"
                }
            }
            TtsLanguageAvailability.AVAILABLE_ONLINE_ONLY -> {
                "Online voice only (${onlineOnlyInstalled.size}) • Download offline voice data in Android TTS Settings for offline speech"
            }
            TtsLanguageAvailability.MISSING_DATA -> {
                "${language.displayName} voice data is missing. Tap 'Install Offline Voice Data' to download."
            }
            TtsLanguageAvailability.NOT_SUPPORTED -> {
                if (language == SaathiLanguage.BHOJPURI) {
                    "Bhojpuri (bho-IN) is not installed on this Android TTS engine. Most Android engines require switching to Hindi or installing a compatible voice."
                } else {
                    "${language.displayName} (${language.localeTag}) is not supported by the active Android TTS engine."
                }
            }
            TtsLanguageAvailability.ENGINE_UNAVAILABLE -> {
                "Android Text-to-Speech engine is not ready."
            }
        }

        return LanguageVoiceAvailability(
            language = language,
            availability = availability,
            installedVoices = installed,
            offlineVoiceCount = offlineInstalled.size,
            hasFemaleVoice = bestFemale != null,
            hasMaleVoice = bestMale != null,
            bestFemaleVoice = bestFemale,
            bestMaleVoice = bestMale,
            bestDefaultVoice = bestDefault,
            statusDetail = detail
        )
    }

    /**
     * Resolves the best installed Android voice for [language], [requestedGender], and optional
     * [preferredVoiceName], strictly preferring offline voices when available or when offline.
     */
    fun resolveVoiceSelection(
        language: SaathiLanguage,
        requestedGender: VoiceGender,
        preferredVoiceName: String = "",
        requireOffline: Boolean = !networkStatusProvider.isNetworkAvailable()
    ): VoiceSelectionResult {
        val langInfo = _snapshot.value.forLanguage(language)
        val pool = if (requireOffline) {
            langInfo.installedVoices.filter { it.isOfflineReady }
        } else {
            // Always prefer offline voices first via comparator, falling back to online only when online
            langInfo.installedVoices
        }

        val cleanPref = preferredVoiceName.trim()
        val isExplicitDeviceVoice = cleanPref.isNotBlank() &&
            !cleanPref.equals(SaathiVoiceCatalog.SLOT_FEMALE, ignoreCase = true) &&
            !cleanPref.equals(SaathiVoiceCatalog.SLOT_MALE, ignoreCase = true)

        if (isExplicitDeviceVoice) {
            val exact = pool.firstOrNull { it.name.equals(cleanPref, ignoreCase = true) }
            if (exact != null) {
                return VoiceSelectionResult(
                    voice = exact,
                    locale = Locale.forLanguageTag(exact.localeTag),
                    matchedRequestedGender = true,
                    offlineCapable = exact.isOfflineReady,
                    statusNote = "Using selected device voice (${exact.displayName})"
                )
            }
        }

        val targetGender = if (requestedGender == VoiceGender.MALE) {
            DetectedVoiceGender.MALE
        } else {
            DetectedVoiceGender.FEMALE
        }

        val genderMatch = pool.firstOrNull { it.detectedGender == targetGender }
        if (genderMatch != null) {
            return VoiceSelectionResult(
                voice = genderMatch,
                locale = Locale.forLanguageTag(genderMatch.localeTag),
                matchedRequestedGender = true,
                offlineCapable = genderMatch.isOfflineReady,
                statusNote = "Using installed ${requestedGender.displayName} voice (${genderMatch.displayName})"
            )
        }

        val fallbackVoice = pool.firstOrNull()
        if (fallbackVoice != null) {
            return VoiceSelectionResult(
                voice = fallbackVoice,
                locale = Locale.forLanguageTag(fallbackVoice.localeTag),
                matchedRequestedGender = false,
                offlineCapable = fallbackVoice.isOfflineReady,
                statusNote = "No separate ${requestedGender.displayName} voice installed for ${language.displayName}; using ${fallbackVoice.displayName}"
            )
        }

        return VoiceSelectionResult(
            voice = null,
            locale = candidateLocalesFor(language).first(),
            matchedRequestedGender = false,
            offlineCapable = langInfo.availability == TtsLanguageAvailability.AVAILABLE_OFFLINE,
            statusNote = langInfo.statusDetail
        )
    }

    /**
     * Speaks [rawText] on-device using Android's native [TextToSpeech] engine.
     * Works completely offline with Wi-Fi and mobile data disabled when offline voice data is installed.
     */
    suspend fun speak(
        rawText: String,
        language: SaathiLanguage,
        voiceGender: VoiceGender,
        preferredVoiceName: String = "",
        speed: Float = 1.0f,
        volume: Float = 1.0f,
        onSpeechStarted: () -> Unit = {},
        onCompletion: () -> Unit = {},
        onInterrupted: () -> Unit = {},
        onError: (String) -> Unit = {}
    ) {
        if (isShutdownFlag.get()) {
            onError("Speech engine has been stopped.")
            return
        }

        val spokenText = prepareSpokenText(rawText, language)
        if (spokenText.isBlank()) {
            onCompletion()
            return
        }

        _playbackState.value = TtsPlaybackState.PREPARING

        // Wait briefly if engine is still initializing
        if (!initDeferred.isCompleted) {
            val initialized = withTimeoutOrNull(INIT_WAIT_TIMEOUT_MS) { initDeferred.await() } ?: false
            if (!initialized && _snapshot.value.initState != TtsEngineInitState.READY) {
                _playbackState.value = TtsPlaybackState.ERROR
                onError(
                    _snapshot.value.errorMessage
                        ?: "Android Text-to-Speech is still starting up. Please try again in a moment."
                )
                return
            }
        }

        val ttsClient = client
        if (ttsClient == null || _snapshot.value.initState != TtsEngineInitState.READY) {
            _playbackState.value = TtsPlaybackState.ERROR
            onError(
                _snapshot.value.errorMessage
                    ?: "Android Text-to-Speech engine is unavailable. Check Android TTS Settings."
            )
            return
        }

        // Refresh network status & check language availability dynamically
        val networkOnline = networkStatusProvider.isNetworkAvailable()
        val currentSnap = if (_snapshot.value.languages.isEmpty()) {
            refreshAvailabilityInternal(ttsClient)
        } else {
            _snapshot.value.copy(isNetworkAvailable = networkOnline).also { _snapshot.value = it }
        }

        val langAvail = currentSnap.forLanguage(language)
        when (langAvail.availability) {
            TtsLanguageAvailability.NOT_SUPPORTED -> {
                _playbackState.value = TtsPlaybackState.ERROR
                onError(
                    "${language.displayName} speech is not available on this device's Android TTS engine. " +
                        "Open Voice Settings to check installed languages or install a compatible TTS engine."
                )
                return
            }
            TtsLanguageAvailability.MISSING_DATA -> {
                _playbackState.value = TtsPlaybackState.ERROR
                onError(
                    "${language.displayName} voice data is not installed yet. " +
                        "Open Voice Settings → Install Offline Voice Data to download it for free."
                )
                return
            }
            TtsLanguageAvailability.AVAILABLE_ONLINE_ONLY -> {
                if (!networkOnline) {
                    _playbackState.value = TtsPlaybackState.ERROR
                    onError(
                        "You are offline and ${language.displayName} offline voice data is not installed. " +
                            "Connect briefly and tap 'Install Offline Voice Data' in Voice Settings."
                    )
                    return
                }
            }
            TtsLanguageAvailability.ENGINE_UNAVAILABLE -> {
                _playbackState.value = TtsPlaybackState.ERROR
                onError(
                    currentSnap.errorMessage
                        ?: "Android Text-to-Speech engine is unavailable on this device."
                )
                return
            }
            TtsLanguageAvailability.AVAILABLE_OFFLINE -> {
                // Ready for offline & online playback
            }
        }

        // Stop any previous speech before starting this session, then remain in PREPARING state
        stop()
        _playbackState.value = TtsPlaybackState.PREPARING

        val selection = resolveVoiceSelection(
            language = language,
            requestedGender = voiceGender,
            preferredVoiceName = preferredVoiceName,
            requireOffline = !networkOnline
        )

        // Apply selected voice or language locale to the Android TTS engine
        val voiceApplied = selection.voice?.let { info ->
            voiceHandlesByName[info.name]?.let { handle ->
                ttsClient.setVoice(handle) == TextToSpeech.SUCCESS
            }
        } ?: false

        if (!voiceApplied) {
            val setLangResult = applyBestLocale(ttsClient, language, selection.locale)
            if (setLangResult == TextToSpeech.LANG_MISSING_DATA) {
                _playbackState.value = TtsPlaybackState.ERROR
                onError(
                    "${language.displayName} offline voice data is missing. " +
                        "Open Voice Settings → Install Offline Voice Data."
                )
                return
            }
            if (setLangResult == TextToSpeech.LANG_NOT_SUPPORTED) {
                _playbackState.value = TtsPlaybackState.ERROR
                onError("${language.displayName} is not supported by the installed Android TTS engine.")
                return
            }
        }

        if (!requestAudioFocus()) {
            _playbackState.value = TtsPlaybackState.STOPPED
            onInterrupted()
            return
        }

        val sessionId = sessionCounter.incrementAndGet()
        activeSessionId = sessionId
        activeSpeechStartReported = false
        activeFirstAudioCallback = onSpeechStarted
        activeCompletionCallback = onCompletion
        activeInterruptedCallback = onInterrupted
        activeErrorCallback = onError

        ttsClient.setAudioAttributes(buildSpeechAudioAttributes())
        ttsClient.setSpeechRate(speed.coerceIn(0.75f, 1.35f))
        ttsClient.setPitch(1.0f)

        val chunks = splitForTtsEngine(spokenText, MAX_CHUNK_CHARS)
        activeFinalUtteranceId = buildUtteranceId(sessionId, chunks.lastIndex)

        val params = Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volume.coerceIn(0f, 1f))
        }

        for (index in chunks.indices) {
            val queueMode = if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            val uttId = buildUtteranceId(sessionId, index)
            val result = ttsClient.speak(chunks[index], queueMode, params, uttId)
            if (result != TextToSpeech.SUCCESS) {
                if (activeSessionId == sessionId) {
                    clearActiveSessionCallbacks()
                    abandonAudioFocus()
                    _playbackState.value = TtsPlaybackState.ERROR
                    onError("Android Text-to-Speech could not play this reply. Check Voice Settings.")
                }
                return
            }
        }
    }

    /**
     * Tests on-device speech readiness for [language] & [voiceGender] and speaks a short sample.
     * Never makes network calls or requires any API key.
     */
    suspend fun testOnDeviceVoice(
        language: SaathiLanguage,
        voiceGender: VoiceGender,
        preferredVoiceName: String = "",
        speed: Float = 1.0f,
        volume: Float = 1.0f
    ): Result<String> {
        if (!initDeferred.isCompleted) {
            withTimeoutOrNull(INIT_WAIT_TIMEOUT_MS) { initDeferred.await() }
        }
        val snap = refreshAvailability()
        if (snap.initState != TtsEngineInitState.READY) {
            return Result.failure(
                IllegalStateException(snap.errorMessage ?: "Android TTS engine is not ready on this device.")
            )
        }
        val langInfo = snap.forLanguage(language)
        if (langInfo.availability == TtsLanguageAvailability.NOT_SUPPORTED ||
            langInfo.availability == TtsLanguageAvailability.MISSING_DATA
        ) {
            return Result.failure(IllegalStateException(langInfo.statusDetail))
        }
        if (langInfo.availability == TtsLanguageAvailability.AVAILABLE_ONLINE_ONLY && !snap.isNetworkAvailable) {
            return Result.failure(
                IllegalStateException(
                    "Device is offline and ${language.displayName} offline voice data is not installed yet."
                )
            )
        }
        val selection = resolveVoiceSelection(
            language = language,
            requestedGender = voiceGender,
            preferredVoiceName = preferredVoiceName,
            requireOffline = !snap.isNetworkAvailable
        )
        var speakError: String? = null
        speak(
            rawText = language.spokenGreeting,
            language = language,
            voiceGender = voiceGender,
            preferredVoiceName = preferredVoiceName,
            speed = speed,
            volume = volume,
            onError = { speakError = it }
        )
        if (speakError != null) {
            return Result.failure(IllegalStateException(speakError))
        }
        val modeLabel = if (selection.offlineCapable) "Offline Ready" else "Online Voice"
        val voiceName = selection.voice?.displayName ?: "System ${language.displayName} Voice"
        return Result.success("On-device TTS active ($modeLabel) • $voiceName")
    }

    fun stop() {
        sessionCounter.incrementAndGet()
        activeSessionId = sessionCounter.get()
        clearActiveSessionCallbacks()
        runCatching { client?.stop() }
        abandonAudioFocus()
        if (_playbackState.value == TtsPlaybackState.SPEAKING || _playbackState.value == TtsPlaybackState.PREPARING) {
            _playbackState.value = TtsPlaybackState.STOPPED
        }
    }

    fun isSpeaking(): Boolean =
        _playbackState.value == TtsPlaybackState.SPEAKING || runCatching { client?.isSpeaking() == true }.getOrDefault(false)

    fun shutdown() {
        if (!isShutdownFlag.compareAndSet(false, true)) return
        stop()
        runCatching { client?.shutdown() }
        client = null
        voiceHandlesByName = emptyMap()
        _snapshot.value = _snapshot.value.copy(initState = TtsEngineInitState.SHUTDOWN)
        _playbackState.value = TtsPlaybackState.IDLE
        if (!initDeferred.isCompleted) {
            initDeferred.complete(false)
        }
    }

    internal fun hasActivePlaybackForTest(): Boolean = activeCompletionCallback != null

    internal fun completeActivePlaybackNowForTest() {
        val uttId = activeFinalUtteranceId ?: return
        utteranceListener.onStart(uttId)
        utteranceListener.onDone(uttId)
    }

    internal fun buildSpeechAudioAttributes(): AudioAttributes =
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

    private fun handleUtteranceError(utteranceId: String?, errorCode: Int) {
        val id = utteranceId
        if (id != null) {
            val session = parseSessionId(id)
            if (session != null && session != activeSessionId) return
        }
        val errCb = activeErrorCallback
        clearActiveSessionCallbacks()
        abandonAudioFocus()
        _playbackState.value = TtsPlaybackState.ERROR
        val message = when (errorCode) {
            TextToSpeech.ERROR_NETWORK, TextToSpeech.ERROR_NETWORK_TIMEOUT ->
                "Voice playback needs offline voice data while disconnected. Tap 'Install Offline Voice Data' in Voice Settings."
            TextToSpeech.ERROR_NOT_INSTALLED_YET ->
                "Voice data is not installed on this device yet. Open Voice Settings → Install Offline Voice Data."
            else ->
                "Android Text-to-Speech could not finish speaking this reply. You can still read it or retry."
        }
        dispatchToMain { errCb?.invoke(message) }
    }

    private fun clearActiveSessionCallbacks() {
        activeFinalUtteranceId = null
        activeFirstAudioCallback = null
        activeCompletionCallback = null
        activeInterruptedCallback = null
        activeErrorCallback = null
        activeSpeechStartReported = false
    }

    private fun applyBestLocale(ttsClient: TextToSpeechClient, language: SaathiLanguage, preferredLocale: Locale): Int {
        val locales = listOf(preferredLocale) + candidateLocalesFor(language)
        var lastResult = TextToSpeech.LANG_NOT_SUPPORTED
        for (loc in locales.distinct()) {
            val res = ttsClient.setLanguage(loc)
            if (res >= TextToSpeech.LANG_AVAILABLE) {
                return res
            }
            if (res == TextToSpeech.LANG_MISSING_DATA) {
                lastResult = TextToSpeech.LANG_MISSING_DATA
            }
        }
        return lastResult
    }

    private fun requestAudioFocus(): Boolean {
        val am = audioManager ?: return true
        val result = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(buildSpeechAudioAttributes())
                .setAcceptsDelayedFocusGain(false)
                .setOnAudioFocusChangeListener(focusChangeListener)
                .build()
            focusRequest = req
            am.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            am.requestAudioFocus(
                focusChangeListener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
            )
        }
        return result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED ||
            result == AudioManager.AUDIOFOCUS_REQUEST_DELAYED
    }

    private fun abandonAudioFocus() {
        val am = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let { runCatching { am.abandonAudioFocusRequest(it) } }
            focusRequest = null
        } else {
            @Suppress("DEPRECATION")
            runCatching { am.abandonAudioFocus(focusChangeListener) }
        }
    }

    private fun dispatchToMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    companion object {
        private const val TAG = "AndroidTtsManager"
        private const val INIT_WAIT_TIMEOUT_MS = 4000L
        private const val MAX_CHUNK_CHARS = 3000

        /**
         * Opens Android's built-in TTS voice data installer so the user can download free offline
         * voice packs (Telugu, Hindi, Tamil, Malayalam, Kannada, Punjabi, Bengali, Marathi, Gujarati, English).
         */
        fun openInstallVoiceData(context: Context): Boolean {
            val installIntent = Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            return runCatching {
                context.startActivity(installIntent)
                true
            }.getOrElse {
                openSystemTtsSettings(context)
            }
        }

        /**
         * Opens Android's system Text-to-Speech output settings screen safely across OEMs.
         */
        fun openSystemTtsSettings(context: Context): Boolean {
            val candidates = listOf(
                Intent("com.android.settings.TTS_SETTINGS"),
                Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS),
                Intent(Settings.ACTION_SETTINGS)
            )
            for (intent in candidates) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try {
                    context.startActivity(intent)
                    return true
                } catch (_: ActivityNotFoundException) {
                    // Try next fallback intent
                } catch (_: Exception) {
                    // Try next fallback intent
                }
            }
            return false
        }

        /**
         * Prepares text for Android's native TTS engine.
         * Telugu displayed text is Roman Telugu, so it is converted to Telugu Unicode script
         * strictly for spoken pronunciation while visible chat text stays 100% Roman Telugu.
         */
        fun prepareSpokenText(rawText: String, language: SaathiLanguage): String {
            return if (language == SaathiLanguage.TELUGU) {
                SaathiVoiceCatalog.toSpokenTeluguPronunciation(rawText)
            } else {
                SaathiVoiceCatalog.sanitizeSpeechText(rawText, language)
            }
        }

        internal fun candidateLocalesFor(language: SaathiLanguage): List<Locale> {
            return when (language) {
                SaathiLanguage.ENGLISH -> listOf(
                    Locale.forLanguageTag("en-IN"),
                    Locale.US,
                    Locale.UK,
                    Locale.ENGLISH
                )
                else -> listOf(
                    Locale.forLanguageTag(language.localeTag),
                    Locale(language.isoCode, "IN"),
                    Locale(language.isoCode)
                )
            }
        }

        private fun voiceMatchesLanguage(voice: TtsVoiceHandle, language: SaathiLanguage): Boolean {
            val voiceLang = voice.locale.language.lowercase(Locale.ROOT)
            val targetIso = language.isoCode.lowercase(Locale.ROOT)
            if (voiceLang == targetIso) return true
            // Legacy ISO-639 codes if any OEM maps them
            return false
        }

        private fun toDeviceVoiceInfo(voice: TtsVoiceHandle, language: SaathiLanguage): DeviceTtsVoiceInfo {
            val notInstalled = voice.features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)
            val isInstalled = !notInstalled
            val isOfflineReady = isInstalled && !voice.isNetworkConnectionRequired
            val gender = classifyVoiceGender(voice.name, voice.features)
            val tag = voice.locale.toLanguageTag().ifBlank { language.localeTag }
            val genderLabel = when (gender) {
                DetectedVoiceGender.FEMALE -> "Female"
                DetectedVoiceGender.MALE -> "Male"
                DetectedVoiceGender.UNSPECIFIED -> "Device Voice"
            }
            val modeLabel = if (isOfflineReady) "Offline" else "Online"
            val shortId = voice.name.substringAfterLast("-x-", "").substringBefore("-").ifBlank {
                voice.name.take(18)
            }
            val friendlyName = "${language.displayName} • $genderLabel ($shortId, $modeLabel)"
            return DeviceTtsVoiceInfo(
                name = voice.name,
                displayName = friendlyName,
                localeTag = tag,
                languageIso = voice.locale.language.lowercase(Locale.ROOT),
                detectedGender = gender,
                isOfflineReady = isOfflineReady,
                isInstalled = isInstalled,
                quality = voice.quality,
                latency = voice.latency
            )
        }

        /**
         * Classifies voice gender conservatively using explicit features/tokens and documented
         * Google Speech Services Indic/English voice identifiers. Never fabricates gender when unknown.
         */
        internal fun classifyVoiceGender(voiceName: String, features: Set<String> = emptySet()): DetectedVoiceGender {
            val combined = (voiceName + " " + features.joinToString(" ")).lowercase(Locale.ROOT)
            if (Regex("""\b(female|woman|girl)\b""").containsMatchIn(combined) ||
                combined.contains("_f_") || combined.contains("-f-")
            ) {
                return DetectedVoiceGender.FEMALE
            }
            if (Regex("""\b(male|man|boy)\b""").containsMatchIn(combined) ||
                combined.contains("_m_") || combined.contains("-m-")
            ) {
                return DetectedVoiceGender.MALE
            }

            // Documented Google Speech Services (com.google.android.tts) Indic & Indian English voice IDs
            val xCode = Regex("""-x-([a-z0-9]{3,5})""").find(combined)?.groupValues?.getOrNull(1)
            if (xCode != null) {
                return when (xCode) {
                    // Explicit Google TTS Female IDs across Telugu, Hindi, Tamil, Malayalam, Kannada, Bengali, Marathi, Gujarati, Punjabi, English
                    "tef", "hia", "hic", "hif", "taf", "tac", "mlf", "knf", "bnf", "bna", "bnc",
                    "mrf", "guf", "paf", "pag", "ena", "enc", "ahp", "sfg", "tpf", "iob", "rjs",
                    "fis", "gba" -> DetectedVoiceGender.FEMALE

                    // Explicit Google TTS Male IDs across Indic & English
                    "tem", "hid", "hie", "tam", "tad", "mlm", "knm", "bnm", "bnb", "bnd",
                    "mrm", "gum", "pam", "pah", "end", "ene", "iom", "gbb", "gbd", "tpd", "sfb" -> DetectedVoiceGender.MALE

                    else -> DetectedVoiceGender.UNSPECIFIED
                }
            }
            return DetectedVoiceGender.UNSPECIFIED
        }

        private fun voicePreferenceComparator(language: SaathiLanguage): Comparator<DeviceTtsVoiceInfo> =
            compareByDescending<DeviceTtsVoiceInfo> { it.isOfflineReady }
                .thenByDescending { it.localeTag.equals(language.localeTag, ignoreCase = true) }
                .thenByDescending { it.quality }
                .thenBy { it.latency }
                .thenBy { it.name }

        internal fun splitForTtsEngine(text: String, maxChars: Int = MAX_CHUNK_CHARS): List<String> {
            val clean = text.trim()
            if (clean.length <= maxChars) return listOf(clean)
            val sentences = clean.split(Regex("(?<=[.!?।])\\s+")).filter { it.isNotBlank() }
            val result = mutableListOf<String>()
            val current = StringBuilder()
            for (sentence in sentences) {
                if (sentence.length > maxChars) {
                    if (current.isNotEmpty()) {
                        result.add(current.toString().trim())
                        current.clear()
                    }
                    var idx = 0
                    while (idx < sentence.length) {
                        val end = minOf(idx + maxChars, sentence.length)
                        result.add(sentence.substring(idx, end).trim())
                        idx = end
                    }
                } else if (current.isEmpty()) {
                    current.append(sentence)
                } else if (current.length + 1 + sentence.length <= maxChars) {
                    current.append(' ').append(sentence)
                } else {
                    result.add(current.toString().trim())
                    current.clear()
                    current.append(sentence)
                }
            }
            if (current.isNotEmpty()) {
                result.add(current.toString().trim())
            }
            return result.ifEmpty { listOf(clean.take(maxChars)) }
        }

        private fun buildUtteranceId(sessionId: Long, chunkIndex: Int): String =
            "saathi_tts_${sessionId}_$chunkIndex"

        private fun parseSessionId(utteranceId: String): Long? {
            if (!utteranceId.startsWith("saathi_tts_")) return null
            val parts = utteranceId.removePrefix("saathi_tts_").split("_")
            return parts.firstOrNull()?.toLongOrNull()
        }

        private fun friendlyEngineLabel(enginePackage: String): String = when {
            enginePackage.contains("google", ignoreCase = true) -> "Google Speech Services (On-Device)"
            enginePackage.contains("samsung", ignoreCase = true) -> "Samsung Text-to-Speech (On-Device)"
            enginePackage.contains("rhvoice", ignoreCase = true) -> "RHVoice (On-Device)"
            enginePackage.contains("espeak", ignoreCase = true) -> "eSpeak NG (On-Device)"
            enginePackage.isBlank() -> "Android System Text-to-Speech"
            else -> enginePackage
        }
    }
}
