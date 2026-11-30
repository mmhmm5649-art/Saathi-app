const fs = require("node:fs");
const path = require("node:path");
const {
  createVexylTtsProvider,
  parseSupportedLanguage,
  resolveVerifiedSpeaker,
  validatePlayableAudioBuffer,
  LANGUAGE_CATALOG,
  SUPPORTED_LANGUAGE_CODES,
  ENGINE_NAME,
  MODEL_ID,
  MODEL_SHORT_NAME,
  SOFTWARE_LICENSE,
  WEIGHTS_LICENSE,
} = require("./vexylTtsProvider");

const DEFAULT_CONFIG_PATH = path.join(__dirname, "voice-config.json");
const DEFAULT_STT_TIMEOUT_MS = 30_000;

const ROMAN_TO_SPOKEN_TELUGU_MAP = {
  arey: "అరే",
  ayyo: "అయ్యో",
  haha: "హాహా",
  hey: "హేయ్",
  hi: "హాయ్",
  saathi: "సాథీ",
  ela: "ఎలా",
  unnav: "ఉన్నావ్",
  unnavu: "ఉన్నావు",
  unna: "ఉన్నా",
  unnanu: "ఉన్నాను",
  undi: "ఉంది",
  ra: "రా",
  baagunnava: "బాగున్నావా",
  bagunnava: "బాగున్నావా",
  baagunna: "బాగున్నా",
  bagunna: "బాగున్నా",
  baagunnanu: "బాగున్నాను",
  baagundi: "బాగుంది",
  bagundi: "బాగుంది",
  baane: "బానే",
  bane: "బానే",
  eeroju: "ఈరోజు",
  em: "ఏం",
  chestunnav: "చేస్తున్నావ్",
  chestunnavu: "చేస్తున్నావు",
  chestunna: "చేస్తున్నా",
  nenu: "నేను",
  nuvvu: "నువ్వు",
  naaku: "నాకు",
  naku: "నాకు",
  neeku: "నీకు",
  nee: "నీ",
  naa: "నా",
  mana: "మన",
  manam: "మనం",
  iddaram: "ఇద్దరం",
  konchem: "కొంచెం",
  kaburlu: "కబుర్లు",
  cheppukundama: "చెప్పుకుందామా",
  cheppu: "చెప్పు",
  cheppava: "చెప్పవా",
  maatladukundam: "మాట్లాడుకుందాం",
  vintunnanu: "వింటున్నాను",
  vintunna: "వింటున్నా",
  vinte: "వింటే",
  maata: "మాట",
  chaala: "చాలా",
  chala: "చాలా",
  santhoshanga: "సంతోషంగా",
  baadhaga: "బాధగా",
  nemmadiga: "నెమ్మదిగా",
  nijamga: "నిజంగా",
  avunaa: "అవునా",
  avunu: "అవును",
  kaadu: "కాదు",
  enduku: "ఎందుకు",
  adaithe: "అదైతే",
  aithe: "అయితే",
  bhale: "భలే",
  ayindi: "అయింది",
  mari: "మరి",
  bore: "బోర్",
  koduthundi: "కొడుతుంది",
  nidra: "నిద్ర",
  vastundi: "వస్తుంది",
  phone: "ఫోన్",
  pakkana: "పక్కన",
  petti: "పెట్టి",
  rest: "రెస్ట్",
  teesuko: "తీసుకో",
  repu: "రేపు",
  malli: "మళ్ళీ",
  saayantram: "సాయంత్రం",
  chai: "చాయ్",
  thaaguthu: "తాగుతూ",
  inka: "ఇంకా",
  sare: "సరే",
  manchidi: "మంచిది",
};

const CONNECTION_TEST_SAMPLES = {
  te: "Hey! Nenu SAATHI, baagunnava?",
  hi: "नमस्ते! मैं साथी हूँ, आवाज़ कनेक्शन तैयार है।",
  ta: "வணக்கம்! நான் சாத்தி, உங்கள் குரல் இணைப்பு தயாராக உள்ளது.",
  ml: "നമസ്കാരം! ഞാൻ സാത്തി, ശബ്ദ കണക്ഷൻ തയ്യാറാണ്.",
  kn: "ನಮಸ್ಕಾರ! ನಾನು ಸಾಥಿ, ಧ್ವನಿ ಸಂಪರ್ಕ ಸಿದ್ಧವಾಗಿದೆ.",
  bn: "নমস্কার! আমি সাথী, ভয়েস সংযোগ প্রস্তুত।",
  pa: "ਸਤ ਸ੍ਰੀ ਅਕਾਲ! ਮੈਂ ਸਾਥੀ ਹਾਂ, ਆਵਾਜ਼ ਕਨੈਕਸ਼ਨ ਤਿਆਰ ਹੈ।",
  mr: "नमस्कार! मी साथी आहे, आवाज कनेक्शन तयार आहे.",
  gu: "નમસ્તે! હું સાથી છું, અવાજ કનેક્શન તૈયાર છે.",
  bho: "प्रणाम! हम साथी हईं, आवाज कनेक्शन तैयार बा।",
  en: "Hey! I am SAATHI, your open-source voice connection is ready.",
};

function sanitizeSpeakerInput(rawValue) {
  if (typeof rawValue !== "string") return "";
  return rawValue.trim().replace(/^['"]|['"]$/g, "");
}

function createVoiceService({
  env = process.env,
  fetchImpl = globalThis.fetch,
  WebSocketImpl,
  configPath = DEFAULT_CONFIG_PATH,
  ttsTimeoutMs,
  healthTimeoutMs,
  batchPollIntervalMs,
  sttTimeoutMs = DEFAULT_STT_TIMEOUT_MS,
  ttsProvider,
} = {}) {
  let runtimeConfig = loadRuntimeConfig(configPath);

  const provider =
    ttsProvider ||
    createVexylTtsProvider({
      env,
      fetchImpl,
      ...(WebSocketImpl ? { WebSocketImpl } : {}),
      ...(ttsTimeoutMs ? { ttsTimeoutMs } : {}),
      ...(healthTimeoutMs ? { healthTimeoutMs } : {}),
      ...(batchPollIntervalMs ? { batchPollIntervalMs } : {}),
    });

  function loadRuntimeConfig(filePath) {
    try {
      if (filePath && fs.existsSync(filePath)) {
        const raw = fs.readFileSync(filePath, "utf8");
        const parsed = JSON.parse(raw);
        return typeof parsed === "object" && parsed ? parsed : {};
      }
    } catch (err) {
      console.warn("Could not read runtime voice-config.json:", err.message);
    }
    return {};
  }

  function persistRuntimeConfig(nextConfig) {
    runtimeConfig = { ...runtimeConfig, ...nextConfig };
    provider.clearCache();
    if (!configPath) return;
    try {
      fs.writeFileSync(configPath, JSON.stringify(runtimeConfig, null, 2), "utf8");
    } catch (err) {
      console.warn("Could not persist voice-config.json to disk (using in-memory config):", err.message);
    }
  }

  function normalizeLanguageCode(languageCode) {
    const parsed = parseSupportedLanguage(languageCode);
    return parsed.ok ? parsed.entry.code : null;
  }

  function normalizeSpeechText(rawText, langCode) {
    if (typeof rawText !== "string") return "";
    let cleaned = rawText
      .replace(/\[([^\]]+)\]\([^)]+\)/g, "$1")
      .replace(/\[(?:laughs?|chuckles?|sighs?|smiles?|giggles?|pause)\]/gi, "")
      .replace(/[\u{1F000}-\u{1FFFF}\u2600-\u27BF\uFE00-\uFE0F\u200D\u20E3]/gu, "")
      .replace(/[*_`~#]+/g, "")
      .replace(/^\s*[-•+]\s+/gm, "")
      .replace(/\s+/g, " ")
      .trim();

    if (langCode === "te" && cleaned) {
      cleaned = cleaned.replace(/[A-Za-z]+/g, (token) => {
        return ROMAN_TO_SPOKEN_TELUGU_MAP[token.toLowerCase()] || token;
      });
    }
    return cleaned;
  }

  function getPreferredSpeaker(isMale) {
    const runtimeOverride = sanitizeSpeakerInput(isMale ? runtimeConfig.maleSpeaker : runtimeConfig.femaleSpeaker);
    if (runtimeOverride) return runtimeOverride;
    return provider.getPreferredSpeakerName(isMale);
  }

  function getConfiguredVoices(languageCode = "te") {
    const langParsed = parseSupportedLanguage(languageCode);
    const langEntry = langParsed.ok ? langParsed.entry : LANGUAGE_CATALOG.te;

    const femaleResolved = resolveVerifiedSpeaker({
      voiceSlot: "female",
      languageCode: langEntry.code,
      preferredFemale: getPreferredSpeaker(false),
    });
    const maleResolved = resolveVerifiedSpeaker({
      voiceSlot: "male",
      languageCode: langEntry.code,
      preferredMale: getPreferredSpeaker(true),
    });

    const femaleSpeaker = femaleResolved.ok ? femaleResolved.speaker : langEntry.defaultFemale;
    const maleSpeaker = maleResolved.ok ? maleResolved.speaker : langEntry.defaultMale;
    const isTtsConfigured = Boolean(provider.getBaseUrl());

    return {
      ttsProvider: ENGINE_NAME,
      ttsModel: MODEL_SHORT_NAME,
      modelRepo: MODEL_ID,
      license: SOFTWARE_LICENSE,
      weightsLicense: WEIGHTS_LICENSE,
      sttModel: getSelfHostedSttUrl() ? "vexyl-stt" : "device-android-speech",
      supportedLanguages: [...SUPPORTED_LANGUAGE_CODES],
      languageCatalog: Object.values(LANGUAGE_CATALOG).map((l) => ({
        code: l.code,
        vexylLang: l.vexylLang,
        name: l.name,
        nativeName: l.nativeName,
        supportLevel: l.supportLevel,
        defaultFemale: l.defaultFemale,
        defaultMale: l.defaultMale,
      })),
      voices: [
        {
          slot: "female",
          gender: "FEMALE",
          speaker: femaleSpeaker,
          voiceId: femaleSpeaker,
          name: runtimeConfig.femaleVoiceName || `${femaleSpeaker} (Indian Female)`,
          accent: "Indian Multilingual",
          tone: "Warm, Expressive & Natural",
          description: `Open-source Indic Parler-TTS female voice (Telugu: Lalitha, Hindi: Divya, Tamil: Jaya, English: Mary).`,
          modelId: MODEL_SHORT_NAME,
          configured: isTtsConfigured,
          source: runtimeConfig.femaleSpeaker ? "backend_settings" : ENGINE_NAME,
        },
        {
          slot: "male",
          gender: "MALE",
          speaker: maleSpeaker,
          voiceId: maleSpeaker,
          name: runtimeConfig.maleVoiceName || `${maleSpeaker} (Indian Male)`,
          accent: "Indian Multilingual",
          tone: "Warm, Grounded & Friendly",
          description: `Open-source Indic Parler-TTS male voice (Telugu: Prakash, Hindi: Rohit, Malayalam: Harish, English: Thoma).`,
          modelId: MODEL_SHORT_NAME,
          configured: isTtsConfigured,
          source: runtimeConfig.maleSpeaker ? "backend_settings" : ENGINE_NAME,
        },
      ],
    };
  }

  function toPublicVoiceConfig(config) {
    return {
      ...config,
      voices: (config.voices || []).map((v) => ({
        slot: v.slot,
        gender: v.gender,
        speaker: v.speaker,
        name: v.name,
        accent: v.accent,
        tone: v.tone,
        description: v.description,
        modelId: v.modelId,
        configured: Boolean(v.configured),
        source: v.source,
      })),
    };
  }

  async function getPublicConfiguredVoices(languageCode = "te") {
    return toPublicVoiceConfig(getConfiguredVoices(languageCode));
  }

  async function fetchIndianVoiceLibrary({ gender = "", search = "", language = "" } = {}) {
    return {
      provider: ENGINE_NAME,
      model: MODEL_ID,
      voices: provider.listCatalogSpeakers({ gender, search, languageCode: language }),
    };
  }

  async function updateVoiceConfig(body = {}) {
    const patch = {};
    if (typeof body.femaleVoiceId === "string" || typeof body.femaleSpeaker === "string") {
      const candidate = sanitizeSpeakerInput(body.femaleSpeaker || body.femaleVoiceId);
      if (candidate) {
        const check = resolveVerifiedSpeaker({ voiceSlot: "female", voiceId: candidate, languageCode: "en" });
        if (!check.ok) {
          return { ok: false, status: 400, error: check.error };
        }
        patch.femaleSpeaker = check.speaker;
      } else {
        patch.femaleSpeaker = "";
      }
    }
    if (typeof body.maleVoiceId === "string" || typeof body.maleSpeaker === "string") {
      const candidate = sanitizeSpeakerInput(body.maleSpeaker || body.maleVoiceId);
      if (candidate) {
        const check = resolveVerifiedSpeaker({ voiceSlot: "male", voiceId: candidate, languageCode: "en" });
        if (!check.ok) {
          return { ok: false, status: 400, error: check.error };
        }
        patch.maleSpeaker = check.speaker;
      } else {
        patch.maleSpeaker = "";
      }
    }
    if (typeof body.femaleVoiceName === "string") {
      patch.femaleVoiceName = body.femaleVoiceName.trim().slice(0, 80);
    }
    if (typeof body.maleVoiceName === "string") {
      patch.maleVoiceName = body.maleVoiceName.trim().slice(0, 80);
    }

    persistRuntimeConfig(patch);
    return { ok: true, config: getConfiguredVoices() };
  }

  async function checkTtsHealth({ forceRefresh = false, signal } = {}) {
    return provider.checkHealth({ forceRefresh, signal });
  }

  async function synthesizeSpeech({
    text,
    voiceSlot = "female",
    voiceId = "",
    languageCode = "en",
    speed = 1.0,
    expressive = true,
    isPreview = false,
    signal,
  } = {}) {
    const langParsed = parseSupportedLanguage(languageCode);
    if (!langParsed.ok) {
      return { ok: false, status: 400, error: langParsed.error };
    }
    const langCode = langParsed.entry.code;
    const cleanedText = normalizeSpeechText(text, langCode);
    if (!cleanedText) {
      return { ok: false, status: 400, error: "text is required" };
    }

    return provider.synthesize({
      text: cleanedText,
      voiceSlot,
      voiceId,
      languageCode: langCode,
      speed,
      expressive,
      isPreview,
      preferredFemale: getPreferredSpeaker(false),
      preferredMale: getPreferredSpeaker(true),
      signal,
    });
  }

  async function testVoiceConnection({
    voiceSlot = "female",
    languageCode = "te",
    synthesizeSample = true,
    signal,
  } = {}) {
    const langParsed = parseSupportedLanguage(languageCode);
    if (!langParsed.ok) {
      return {
        ok: false,
        status: 400,
        provider: ENGINE_NAME,
        configured: Boolean(provider.getBaseUrl()),
        authenticated: false,
        reachable: false,
        voiceSlot,
        languageCode,
        audioBytes: 0,
        error: langParsed.error,
      };
    }

    const normalizedSlot = String(voiceSlot || "female").toLowerCase();
    if (normalizedSlot !== "female" && normalizedSlot !== "male") {
      return {
        ok: false,
        status: 400,
        provider: ENGINE_NAME,
        configured: Boolean(provider.getBaseUrl()),
        authenticated: false,
        reachable: false,
        voiceSlot: normalizedSlot,
        languageCode: langParsed.entry.code,
        audioBytes: 0,
        error: `Invalid voice slot '${voiceSlot}'. Use 'female' or 'male'.`,
      };
    }

    const health = await checkTtsHealth({ forceRefresh: true, signal });
    if (!health.configured || !health.reachable) {
      return {
        ok: false,
        status: health.status || 503,
        provider: ENGINE_NAME,
        configured: health.configured,
        authenticated: false,
        reachable: false,
        voiceSlot: normalizedSlot,
        languageCode: langParsed.entry.code,
        voicesReady: { female: health.configured, male: health.configured },
        voicesVerified: { female: false, male: false },
        audioBytes: 0,
        modelUsed: MODEL_SHORT_NAME,
        error: health.error || "Self-hosted VEXYL-TTS server is unreachable.",
      };
    }

    const speakerResolved = resolveVerifiedSpeaker({
      voiceSlot: normalizedSlot,
      languageCode: langParsed.entry.code,
      preferredFemale: getPreferredSpeaker(false),
      preferredMale: getPreferredSpeaker(true),
    });

    if (!synthesizeSample) {
      return {
        ok: true,
        status: 200,
        provider: ENGINE_NAME,
        configured: true,
        authenticated: true,
        reachable: true,
        voiceSlot: normalizedSlot,
        speaker: speakerResolved.speaker,
        languageCode: langParsed.entry.code,
        voicesReady: { female: true, male: true },
        voicesVerified: { female: true, male: true },
        audioBytes: 0,
        modelUsed: MODEL_SHORT_NAME,
        message: `VEXYL-TTS ready • ${speakerResolved.speaker} (${langParsed.entry.name})`,
      };
    }

    const sampleText = CONNECTION_TEST_SAMPLES[langParsed.entry.code] || CONNECTION_TEST_SAMPLES.en;
    const synth = await synthesizeSpeech({
      text: sampleText,
      voiceSlot: normalizedSlot,
      languageCode: langParsed.entry.code,
      speed: 1.0,
      expressive: true,
      isPreview: true,
      signal,
    });

    if (!synth.ok || !synth.body) {
      return {
        ok: false,
        status: synth.status || 503,
        provider: ENGINE_NAME,
        configured: true,
        authenticated: false,
        reachable: false,
        voiceSlot: normalizedSlot,
        speaker: speakerResolved.speaker,
        languageCode: langParsed.entry.code,
        voicesReady: { female: true, male: true },
        voicesVerified: { female: false, male: false },
        audioBytes: 0,
        modelUsed: MODEL_SHORT_NAME,
        error: synth.error || "Self-hosted VEXYL-TTS synthesis test failed.",
      };
    }

    try {
      const audioBuffer = Buffer.from(await new Response(synth.body).arrayBuffer());
      const audioCheck = validatePlayableAudioBuffer(audioBuffer);
      if (!audioCheck.valid) {
        return {
          ok: false,
          status: 502,
          provider: ENGINE_NAME,
          configured: true,
          authenticated: false,
          reachable: true,
          voiceSlot: normalizedSlot,
          speaker: synth.speaker,
          languageCode: langParsed.entry.code,
          voicesReady: { female: true, male: true },
          voicesVerified: { female: false, male: false },
          audioBytes: audioBuffer.length,
          modelUsed: synth.modelUsed,
          error: audioCheck.reason,
        };
      }

      return {
        ok: true,
        status: 200,
        provider: ENGINE_NAME,
        configured: true,
        authenticated: true,
        reachable: true,
        voiceSlot: normalizedSlot,
        speaker: synth.speaker,
        languageCode: langParsed.entry.code,
        contentType: audioCheck.contentType,
        voicesReady: { female: true, male: true },
        voicesVerified: { female: true, male: true },
        audioBytes: audioBuffer.length,
        modelUsed: synth.modelUsed,
        message: `VEXYL-TTS verified (${synth.speaker} • ${langParsed.entry.name} • ${audioBuffer.length} B WAV)`,
      };
    } catch {
      return {
        ok: false,
        status: 502,
        provider: ENGINE_NAME,
        configured: true,
        authenticated: false,
        reachable: true,
        voiceSlot: normalizedSlot,
        speaker: speakerResolved.speaker,
        languageCode: langParsed.entry.code,
        voicesReady: { female: true, male: true },
        voicesVerified: { female: false, male: false },
        audioBytes: 0,
        modelUsed: MODEL_SHORT_NAME,
        error: "Failed to read audio stream from self-hosted VEXYL-TTS during voice test.",
      };
    }
  }

  function getSelfHostedSttUrl() {
    return String(env.VEXYL_STT_URL || "").trim().replace(/\/+$/, "");
  }

  function getSelfHostedSttKey() {
    return String(env.VEXYL_STT_API_KEY || "").trim();
  }

  /**
   * STT remains completely independent of TTS.
   * SAATHI uses Android's built-in Device Speech Recognition by default;
   * optionally supports a self-hosted open-source STT endpoint via VEXYL_STT_URL.
   */
  async function transcribeAudio({
    audioBuffer,
    mimetype = "audio/wav",
    originalname = "speech.wav",
    languageCode = "en",
    signal,
  } = {}) {
    if (!audioBuffer || audioBuffer.length === 0) {
      return { ok: false, status: 400, error: "audio file is required" };
    }
    const sttUrl = getSelfHostedSttUrl();
    if (!sttUrl) {
      return {
        ok: false,
        status: 503,
        error: "Self-hosted cloud STT (VEXYL_STT_URL) is not configured. Use Device Speech Recognition in SAATHI Voice Settings.",
      };
    }

    const langParsed = parseSupportedLanguage(languageCode);
    const langCode = langParsed.ok ? langParsed.entry.code : "en";
    const form = new FormData();
    form.append("languageCode", langCode);
    form.append("file", new Blob([audioBuffer], { type: mimetype }), originalname);

    const headers = {};
    const sttKey = getSelfHostedSttKey();
    if (sttKey) headers["X-API-Key"] = sttKey;

    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), sttTimeoutMs);
    const onParentAbort = () => controller.abort();
    if (signal) {
      if (signal.aborted) {
        clearTimeout(timer);
        return { ok: false, status: 499, error: "STT request cancelled." };
      }
      signal.addEventListener("abort", onParentAbort, { once: true });
    }

    try {
      const upstream = await fetchImpl(`${sttUrl}/transcribe`, {
        method: "POST",
        headers,
        body: form,
        signal: controller.signal,
      });
      const data = await upstream.json().catch(() => ({}));
      if (upstream.ok) {
        return {
          ok: true,
          status: 200,
          text: String(data.text || "").trim(),
          modelUsed: data.modelUsed || "vexyl-stt",
          languageCode: data.languageCode || langCode,
        };
      }
      return {
        ok: false,
        status: upstream.status || 502,
        error: data.error || `Self-hosted STT returned HTTP ${upstream.status}.`,
      };
    } catch (err) {
      if (signal?.aborted) {
        return { ok: false, status: 499, error: "STT request cancelled." };
      }
      if (err.name === "AbortError") {
        return { ok: false, status: 504, error: "Self-hosted STT timed out." };
      }
      return { ok: false, status: 503, error: "Could not reach self-hosted STT server." };
    } finally {
      clearTimeout(timer);
      if (signal) signal.removeEventListener("abort", onParentAbort);
    }
  }

  return {
    ENGINE_NAME,
    MODEL_ID,
    MODEL_SHORT_NAME,
    getTtsBaseUrl: provider.getBaseUrl,
    normalizeLanguageCode,
    normalizeSpeechText,
    checkTtsHealth,
    fetchIndianVoiceLibrary,
    getConfiguredVoices,
    getPublicConfiguredVoices,
    toPublicVoiceConfig,
    testVoiceConnection,
    updateVoiceConfig,
    synthesizeSpeech,
    transcribeAudio,
    clearCache: provider.clearCache,
  };
}

module.exports = {
  createVoiceService,
  sanitizeSpeakerInput,
  LANGUAGE_CATALOG,
  SUPPORTED_LANGUAGE_CODES,
  ENGINE_NAME,
  MODEL_ID,
  MODEL_SHORT_NAME,
};
