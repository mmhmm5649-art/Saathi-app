const crypto = require("node:crypto");
const WebSocket = require("ws");

const ENGINE_NAME = "vexyl-tts";
const MODEL_ID = "ai4bharat/indic-parler-tts";
const MODEL_SHORT_NAME = "indic-parler-tts";
const SOFTWARE_LICENSE = "Apache-2.0";
const WEIGHTS_LICENSE = "Apache-2.0";

const DEFAULT_TTS_TIMEOUT_MS = 30_000;
const DEFAULT_HEALTH_TIMEOUT_MS = 6_000;
const DEFAULT_BATCH_POLL_INTERVAL_MS = 200;
const DEFAULT_MAX_TEXT_CHARS = 5_000;
const DEFAULT_CHUNK_CHARS = 450;
const CACHE_TTL_MS = 300_000;
const MAX_CACHE_ENTRIES = 32;
const MAX_CACHED_CLIP_BYTES = 1024 * 1024;

/**
 * Verified language and speaker catalog derived directly from
 * `vexyl-ai/vexyl-tts` and `ai4bharat/indic-parler-tts` (Apache-2.0).
 *
 * Note on honest support levels:
 * - Native Indic Parler-TTS speakers are explicitly named per language.
 * - Tamil (`ta-IN`) native recommended dataset speakers are Jaya and Kavitha (female);
 *   male Tamil synthesis uses cross-lingual male speaker profile `Rohit` with explicit male description.
 * - Punjabi (`pa-IN`) uses extended VEXYL-TTS speakers Divjot & Gurpreet.
 * - Bhojpuri (`bho`) is written in Devanagari and bridged cleanly to `hi-IN` using verified
 *   Devanagari speakers Divya (female) and Rohit (male) because base `indic-parler-tts` does
 *   not ship a separate native `bho-IN` speaker table.
 */
const LANGUAGE_CATALOG = Object.freeze({
  te: Object.freeze({
    code: "te",
    vexylLang: "te-IN",
    name: "Telugu",
    nativeName: "తెలుగు",
    supportLevel: "native",
    defaultFemale: "Lalitha",
    defaultMale: "Prakash",
    speakers: Object.freeze([
      Object.freeze({ name: "Lalitha", gender: "female", recommended: true, accent: "Telugu (Indian)" }),
      Object.freeze({ name: "Prakash", gender: "male", recommended: true, accent: "Telugu (Indian)" }),
      Object.freeze({ name: "Kiran", gender: "male", recommended: false, accent: "Telugu (Indian)" }),
    ]),
  }),
  hi: Object.freeze({
    code: "hi",
    vexylLang: "hi-IN",
    name: "Hindi",
    nativeName: "हिन्दी",
    supportLevel: "native",
    defaultFemale: "Divya",
    defaultMale: "Rohit",
    speakers: Object.freeze([
      Object.freeze({ name: "Divya", gender: "female", recommended: true, accent: "Hindi (Indian)" }),
      Object.freeze({ name: "Rohit", gender: "male", recommended: true, accent: "Hindi (Indian)" }),
      Object.freeze({ name: "Rani", gender: "female", recommended: false, accent: "Hindi (Indian)" }),
      Object.freeze({ name: "Aman", gender: "male", recommended: false, accent: "Hindi (Indian)" }),
    ]),
  }),
  ta: Object.freeze({
    code: "ta",
    vexylLang: "ta-IN",
    name: "Tamil",
    nativeName: "தமிழ்",
    supportLevel: "native",
    defaultFemale: "Jaya",
    defaultMale: "Rohit",
    speakers: Object.freeze([
      Object.freeze({ name: "Jaya", gender: "female", recommended: true, accent: "Tamil (Indian)" }),
      Object.freeze({ name: "Kavitha", gender: "female", recommended: false, accent: "Tamil (Indian)" }),
      Object.freeze({ name: "Rohit", gender: "male", recommended: false, accent: "Indian (cross-lingual male)" }),
    ]),
  }),
  ml: Object.freeze({
    code: "ml",
    vexylLang: "ml-IN",
    name: "Malayalam",
    nativeName: "മലയാളം",
    supportLevel: "native",
    defaultFemale: "Anjali",
    defaultMale: "Harish",
    speakers: Object.freeze([
      Object.freeze({ name: "Anjali", gender: "female", recommended: true, accent: "Malayalam (Indian)" }),
      Object.freeze({ name: "Harish", gender: "male", recommended: true, accent: "Malayalam (Indian)" }),
      Object.freeze({ name: "Anju", gender: "female", recommended: false, accent: "Malayalam (Indian)" }),
    ]),
  }),
  kn: Object.freeze({
    code: "kn",
    vexylLang: "kn-IN",
    name: "Kannada",
    nativeName: "ಕನ್ನಡ",
    supportLevel: "native",
    defaultFemale: "Anu",
    defaultMale: "Suresh",
    speakers: Object.freeze([
      Object.freeze({ name: "Anu", gender: "female", recommended: true, accent: "Kannada (Indian)" }),
      Object.freeze({ name: "Suresh", gender: "male", recommended: true, accent: "Kannada (Indian)" }),
      Object.freeze({ name: "Vidya", gender: "female", recommended: false, accent: "Kannada (Indian)" }),
      Object.freeze({ name: "Chetan", gender: "male", recommended: false, accent: "Kannada (Indian)" }),
    ]),
  }),
  bn: Object.freeze({
    code: "bn",
    vexylLang: "bn-IN",
    name: "Bengali",
    nativeName: "বাংলা",
    supportLevel: "native",
    defaultFemale: "Aditi",
    defaultMale: "Arjun",
    speakers: Object.freeze([
      Object.freeze({ name: "Aditi", gender: "female", recommended: true, accent: "Bengali (Indian)" }),
      Object.freeze({ name: "Arjun", gender: "male", recommended: true, accent: "Bengali (Indian)" }),
      Object.freeze({ name: "Rashmi", gender: "female", recommended: false, accent: "Bengali (Indian)" }),
      Object.freeze({ name: "Riya", gender: "female", recommended: false, accent: "Bengali (Indian)" }),
      Object.freeze({ name: "Tapan", gender: "male", recommended: false, accent: "Bengali (Indian)" }),
      Object.freeze({ name: "Arnav", gender: "male", recommended: false, accent: "Bengali (Indian)" }),
    ]),
  }),
  pa: Object.freeze({
    code: "pa",
    vexylLang: "pa-IN",
    name: "Punjabi",
    nativeName: "ਪੰਜਾਬੀ",
    supportLevel: "extended",
    defaultFemale: "Divjot",
    defaultMale: "Gurpreet",
    speakers: Object.freeze([
      Object.freeze({ name: "Divjot", gender: "female", recommended: true, accent: "Punjabi (Indian)" }),
      Object.freeze({ name: "Gurpreet", gender: "male", recommended: true, accent: "Punjabi (Indian)" }),
    ]),
  }),
  mr: Object.freeze({
    code: "mr",
    vexylLang: "mr-IN",
    name: "Marathi",
    nativeName: "मराठी",
    supportLevel: "native",
    defaultFemale: "Sunita",
    defaultMale: "Sanjay",
    speakers: Object.freeze([
      Object.freeze({ name: "Sunita", gender: "female", recommended: true, accent: "Marathi (Indian)" }),
      Object.freeze({ name: "Sanjay", gender: "male", recommended: true, accent: "Marathi (Indian)" }),
      Object.freeze({ name: "Radha", gender: "female", recommended: false, accent: "Marathi (Indian)" }),
      Object.freeze({ name: "Isha", gender: "female", recommended: false, accent: "Marathi (Indian)" }),
      Object.freeze({ name: "Nikhil", gender: "male", recommended: false, accent: "Marathi (Indian)" }),
      Object.freeze({ name: "Varun", gender: "male", recommended: false, accent: "Marathi (Indian)" }),
    ]),
  }),
  gu: Object.freeze({
    code: "gu",
    vexylLang: "gu-IN",
    name: "Gujarati",
    nativeName: "ગુજરાતી",
    supportLevel: "native",
    defaultFemale: "Neha",
    defaultMale: "Yash",
    speakers: Object.freeze([
      Object.freeze({ name: "Neha", gender: "female", recommended: true, accent: "Gujarati (Indian)" }),
      Object.freeze({ name: "Yash", gender: "male", recommended: true, accent: "Gujarati (Indian)" }),
    ]),
  }),
  bho: Object.freeze({
    code: "bho",
    vexylLang: "hi-IN",
    name: "Bhojpuri",
    nativeName: "भोजपुरी",
    supportLevel: "devanagari_bridge",
    defaultFemale: "Divya",
    defaultMale: "Rohit",
    speakers: Object.freeze([
      Object.freeze({ name: "Divya", gender: "female", recommended: true, accent: "Bhojpuri / Devanagari" }),
      Object.freeze({ name: "Rohit", gender: "male", recommended: true, accent: "Bhojpuri / Devanagari" }),
    ]),
  }),
  en: Object.freeze({
    code: "en",
    vexylLang: "en-IN",
    name: "English",
    nativeName: "English (Indian)",
    supportLevel: "native",
    defaultFemale: "Mary",
    defaultMale: "Thoma",
    speakers: Object.freeze([
      Object.freeze({ name: "Mary", gender: "female", recommended: true, accent: "Indian English" }),
      Object.freeze({ name: "Thoma", gender: "male", recommended: true, accent: "Indian English" }),
      Object.freeze({ name: "Meera", gender: "female", recommended: false, accent: "Indian English" }),
      Object.freeze({ name: "Swapna", gender: "female", recommended: false, accent: "Indian English" }),
      Object.freeze({ name: "Sneha", gender: "female", recommended: false, accent: "Indian English" }),
      Object.freeze({ name: "Priya", gender: "female", recommended: false, accent: "Indian English" }),
      Object.freeze({ name: "Dinesh", gender: "male", recommended: false, accent: "Indian English" }),
      Object.freeze({ name: "Jatin", gender: "male", recommended: false, accent: "Indian English" }),
      Object.freeze({ name: "Aakash", gender: "male", recommended: false, accent: "Indian English" }),
      Object.freeze({ name: "Kabir", gender: "male", recommended: false, accent: "Indian English" }),
      Object.freeze({ name: "Tarun", gender: "male", recommended: false, accent: "Indian English" }),
    ]),
  }),
});

const SUPPORTED_LANGUAGE_CODES = Object.freeze(Object.keys(LANGUAGE_CATALOG));

const LANGUAGE_ALIASES = Object.freeze({
  te: "te",
  "te-in": "te",
  telugu: "te",
  hi: "hi",
  "hi-in": "hi",
  hindi: "hi",
  ta: "ta",
  "ta-in": "ta",
  tamil: "ta",
  ml: "ml",
  "ml-in": "ml",
  malayalam: "ml",
  kn: "kn",
  "kn-in": "kn",
  kannada: "kn",
  bn: "bn",
  "bn-in": "bn",
  bengali: "bn",
  bangla: "bn",
  pa: "pa",
  "pa-in": "pa",
  punjabi: "pa",
  mr: "mr",
  "mr-in": "mr",
  marathi: "mr",
  gu: "gu",
  "gu-in": "gu",
  gujarati: "gu",
  bho: "bho",
  "bho-in": "bho",
  bhojpuri: "bho",
  en: "en",
  "en-in": "en",
  "en-us": "en",
  "en-gb": "en",
  english: "en",
});

// Build lookup map of all verified speaker names (case-insensitive)
const ALL_VERIFIED_SPEAKERS = (() => {
  const map = new Map();
  for (const [langCode, entry] of Object.entries(LANGUAGE_CATALOG)) {
    for (const spk of entry.speakers) {
      const key = spk.name.toLowerCase();
      if (!map.has(key)) {
        map.set(key, {
          name: spk.name,
          gender: spk.gender,
          accent: spk.accent,
          recommended: spk.recommended,
          languages: [langCode],
        });
      } else {
        const existing = map.get(key);
        if (!existing.languages.includes(langCode)) {
          existing.languages.push(langCode);
        }
      }
    }
  }
  return map;
})();

function parseSupportedLanguage(languageCode) {
  if (languageCode === undefined || languageCode === null || String(languageCode).trim() === "") {
    return { ok: true, entry: LANGUAGE_CATALOG.en };
  }
  const raw = String(languageCode).trim().toLowerCase().replace(/_/g, "-");
  const mapped = LANGUAGE_ALIASES[raw];
  if (!mapped || !LANGUAGE_CATALOG[mapped]) {
    return {
      ok: false,
      error: `Unsupported language '${String(languageCode).trim()}'. Supported languages: ${SUPPORTED_LANGUAGE_CODES.join(", ")}.`,
    };
  }
  return { ok: true, entry: LANGUAGE_CATALOG[mapped] };
}

function resolveVerifiedSpeaker({ voiceSlot = "female", voiceId = "", languageCode = "en", preferredFemale = "", preferredMale = "" }) {
  const langCheck = parseSupportedLanguage(languageCode);
  if (!langCheck.ok) {
    return { ok: false, status: 400, error: langCheck.error };
  }
  const langEntry = langCheck.entry;
  const rawSlot = String(voiceSlot || "").trim().toLowerCase();
  const rawVoice = String(voiceId || "").trim();

  if (rawSlot && rawSlot !== "female" && rawSlot !== "male") {
    return {
      ok: false,
      status: 400,
      error: `Invalid voice slot '${voiceSlot}'. Use 'female' or 'male'.`,
    };
  }

  let slot = rawSlot === "male" ? "male" : "female";
  let speakerName = "";

  // Explicit speaker selection if caller passed a verified speaker name (not just "female"/"male")
  if (rawVoice && rawVoice.toLowerCase() !== "female" && rawVoice.toLowerCase() !== "male") {
    const matched = ALL_VERIFIED_SPEAKERS.get(rawVoice.toLowerCase());
    if (!matched) {
      return {
        ok: false,
        status: 400,
        error: `Invalid voice '${rawVoice}'. Choose 'female', 'male', or a verified VEXYL-TTS speaker name (e.g., Lalitha, Prakash, Divya, Rohit, Jaya, Mary, Thoma).`,
      };
    }
    speakerName = matched.name;
    slot = rawSlot || matched.gender;
  } else {
    if (rawVoice.toLowerCase() === "male") slot = "male";
    if (rawVoice.toLowerCase() === "female") slot = "female";

    // Language-aware speaker selection: prefer language's native verified female/male speaker
    // unless a custom verified speaker override matches this language
    const envOverride = slot === "male" ? preferredMale : preferredFemale;
    const overrideInfo = envOverride ? ALL_VERIFIED_SPEAKERS.get(String(envOverride).trim().toLowerCase()) : null;
    if (overrideInfo && overrideInfo.languages.includes(langEntry.code)) {
      speakerName = overrideInfo.name;
    } else {
      speakerName = slot === "male" ? langEntry.defaultMale : langEntry.defaultFemale;
    }
  }

  return {
    ok: true,
    slot,
    speaker: speakerName,
    language: langEntry,
  };
}

function buildVoiceDescription({ speaker, gender, speed = 1.0, expressive = true }) {
  const numericSpeed = Math.min(1.25, Math.max(0.75, Number(speed) || 1.0));
  const pacePhrase =
    numericSpeed <= 0.88
      ? "a calm, slightly slow pace"
      : numericSpeed >= 1.12
        ? "a lively, slightly brisk pace"
        : "a natural moderate pace";
  const tonePhrase = expressive
    ? "warm, expressive, conversational delivery"
    : "clear, calm, steady delivery";
  const genderWord = gender === "male" ? "male" : "female";
  return `${speaker} speaks in a clear ${genderWord} voice with ${tonePhrase} and ${pacePhrase}. The recording is studio quality with no background noise.`;
}

function splitLongTextIntoChunks(text, maxChunkChars = DEFAULT_CHUNK_CHARS) {
  const clean = String(text || "").replace(/\s+/g, " ").trim();
  if (!clean) return [];
  if (clean.length <= maxChunkChars) return [clean];

  const chunks = [];
  // Split at sentence boundaries (including Devanagari danda `।` and newlines)
  const sentences = clean.split(/(?<=[.!?।])\s+/).filter(Boolean);
  let current = "";

  const pushCurrent = () => {
    if (current.trim()) {
      chunks.push(current.trim());
      current = "";
    }
  };

  for (const sentence of sentences) {
    if (sentence.length <= maxChunkChars) {
      if (!current) {
        current = sentence;
      } else if (current.length + 1 + sentence.length <= maxChunkChars) {
        current = `${current} ${sentence}`;
      } else {
        pushCurrent();
        current = sentence;
      }
      continue;
    }

    // Sentence itself exceeds maxChunkChars: split on commas/spaces cleanly
    pushCurrent();
    const words = sentence.split(/\s+/);
    for (const word of words) {
      if (word.length > maxChunkChars) {
        pushCurrent();
        for (let i = 0; i < word.length; i += maxChunkChars) {
          chunks.push(word.slice(i, i + maxChunkChars));
        }
      } else if (!current) {
        current = word;
      } else if (current.length + 1 + word.length <= maxChunkChars) {
        current = `${current} ${word}`;
      } else {
        pushCurrent();
        current = word;
      }
    }
    pushCurrent();
  }
  pushCurrent();
  return chunks;
}

/**
 * Parses a RIFF/WAVE binary buffer to validate audio integrity and extract PCM metadata/data.
 */
function parseWavBuffer(buf) {
  if (!Buffer.isBuffer(buf) || buf.length < 44) return null;
  if (buf.toString("ascii", 0, 4) !== "RIFF" || buf.toString("ascii", 8, 12) !== "WAVE") {
    return null;
  }
  let offset = 12;
  let fmt = null;
  let data = null;

  while (offset + 8 <= buf.length) {
    const chunkId = buf.toString("ascii", offset, offset + 4);
    const chunkSize = buf.readUInt32LE(offset + 4);
    const chunkStart = offset + 8;
    const chunkEnd = Math.min(buf.length, chunkStart + chunkSize);

    if (chunkId === "fmt " && chunkEnd - chunkStart >= 16) {
      fmt = {
        audioFormat: buf.readUInt16LE(chunkStart),
        numChannels: buf.readUInt16LE(chunkStart + 2),
        sampleRate: buf.readUInt32LE(chunkStart + 4),
        byteRate: buf.readUInt32LE(chunkStart + 8),
        blockAlign: buf.readUInt16LE(chunkStart + 12),
        bitsPerSample: buf.readUInt16LE(chunkStart + 14),
        rawFmtChunk: buf.subarray(chunkStart, chunkEnd),
      };
    } else if (chunkId === "data") {
      data = buf.subarray(chunkStart, chunkEnd);
    }

    // Chunks are word-aligned (padded to even byte boundary)
    offset = chunkStart + chunkSize + (chunkSize % 2);
  }

  if (!fmt || !data || data.length === 0 || fmt.sampleRate <= 0 || fmt.numChannels <= 0) {
    return null;
  }
  return { fmt, data };
}

function validatePlayableAudioBuffer(buf) {
  if (!Buffer.isBuffer(buf) || buf.length < 16) {
    return { valid: false, contentType: "", reason: "Audio buffer is empty or too short." };
  }
  const wav = parseWavBuffer(buf);
  if (wav) {
    return {
      valid: true,
      contentType: "audio/wav",
      sampleRate: wav.fmt.sampleRate,
      numChannels: wav.fmt.numChannels,
      bitsPerSample: wav.fmt.bitsPerSample,
      pcmBytes: wav.data.length,
    };
  }
  // Also accept valid MP3 (ID3 tag or MPEG frame sync) if a custom proxy transcodes to MP3
  const isId3 = buf[0] === 0x49 && buf[1] === 0x44 && buf[2] === 0x33;
  const isMpegSync = buf[0] === 0xff && (buf[1] & 0xe0) === 0xe0;
  if (isId3 || isMpegSync) {
    return { valid: true, contentType: "audio/mpeg", pcmBytes: buf.length };
  }
  return { valid: false, contentType: "", reason: "Upstream TTS response did not contain valid WAV or MP3 audio bytes." };
}

function stitchWavBuffers(wavBuffers) {
  if (!Array.isArray(wavBuffers) || wavBuffers.length === 0) return null;
  if (wavBuffers.length === 1) return wavBuffers[0];

  const parsed = wavBuffers.map(parseWavBuffer);
  if (parsed.some((p) => !p)) {
    return null;
  }
  const refFmt = parsed[0].fmt;
  const totalDataBytes = parsed.reduce((sum, item) => sum + item.data.length, 0);
  const fmtChunkLen = refFmt.rawFmtChunk.length;
  const headerSize = 12 + 8 + fmtChunkLen + 8;
  const out = Buffer.alloc(headerSize + totalDataBytes);

  out.write("RIFF", 0, 4, "ascii");
  out.writeUInt32LE(headerSize + totalDataBytes - 8, 4);
  out.write("WAVE", 8, 4, "ascii");
  out.write("fmt ", 12, 4, "ascii");
  out.writeUInt32LE(fmtChunkLen, 16);
  refFmt.rawFmtChunk.copy(out, 20);
  const dataHeaderOffset = 20 + fmtChunkLen;
  out.write("data", dataHeaderOffset, 4, "ascii");
  out.writeUInt32LE(totalDataBytes, dataHeaderOffset + 4);

  let writeOffset = headerSize;
  for (const item of parsed) {
    item.data.copy(out, writeOffset);
    writeOffset += item.data.length;
  }
  return out;
}

function buildWebSocketUrl(baseUrl, wsPath = "") {
  const u = new URL(baseUrl);
  u.protocol = u.protocol === "https:" ? "wss:" : "ws:";
  if (wsPath) {
    const cleanPath = wsPath.startsWith("/") ? wsPath : `/${wsPath}`;
    u.pathname = `${u.pathname.replace(/\/$/, "")}${cleanPath}`;
  }
  return u.toString();
}

function createAbortError(message = "TTS request cancelled.") {
  const err = new Error(message);
  err.name = "AbortError";
  return err;
}

function createTimeoutError(message = "Self-hosted VEXYL-TTS request timed out.") {
  const err = new Error(message);
  err.code = "UPSTREAM_TIMEOUT";
  return err;
}

function sleep(ms, signal) {
  return new Promise((resolve, reject) => {
    if (signal?.aborted) return reject(createAbortError());
    const timer = setTimeout(() => {
      signal?.removeEventListener("abort", onAbort);
      resolve();
    }, ms);
    const onAbort = () => {
      clearTimeout(timer);
      reject(createAbortError());
    };
    signal?.addEventListener("abort", onAbort, { once: true });
  });
}

function createVexylTtsProvider({
  env = process.env,
  fetchImpl = globalThis.fetch,
  WebSocketImpl = WebSocket,
  ttsTimeoutMs = DEFAULT_TTS_TIMEOUT_MS,
  healthTimeoutMs = DEFAULT_HEALTH_TIMEOUT_MS,
  batchPollIntervalMs = DEFAULT_BATCH_POLL_INTERVAL_MS,
  maxTextChars = DEFAULT_MAX_TEXT_CHARS,
  chunkChars = DEFAULT_CHUNK_CHARS,
} = {}) {
  const audioCache = new Map();
  const inFlightSyntheses = new Map();
  let cachedHealth = null;

  function getBaseUrl() {
    return String(env.VEXYL_TTS_URL || "").trim().replace(/\/+$/, "");
  }

  function getInternalApiKey() {
    // Optional shared secret for securing your own self-hosted VEXYL-TTS container (not a commercial API key)
    return String(env.VEXYL_TTS_API_KEY || "").trim();
  }

  function getTransportMode() {
    const mode = String(env.VEXYL_TTS_MODE || "auto").trim().toLowerCase();
    if (mode === "ws" || mode === "batch") return mode;
    return "auto";
  }

  function getWsPath() {
    return String(env.VEXYL_TTS_WS_PATH || "").trim();
  }

  function getPreferredSpeakerName(isMale) {
    return String(isMale ? (env.VEXYL_TTS_MALE_SPEAKER || "") : (env.VEXYL_TTS_FEMALE_SPEAKER || "")).trim();
  }

  function redactInternalSecrets(message) {
    let out = String(message || "");
    for (const secret of [getInternalApiKey(), getBaseUrl()]) {
      if (secret && secret.length >= 6) {
        out = out.split(secret).join("[redacted]");
      }
    }
    return out;
  }

  function buildAuthHeaders(extra = {}) {
    const headers = { ...extra };
    const key = getInternalApiKey();
    if (key) {
      headers["X-API-Key"] = key;
    }
    return headers;
  }

  async function fetchWithTimeout(url, init = {}, timeoutMs = ttsTimeoutMs, parentSignal = null) {
    const controller = new AbortController();
    let timedOut = false;
    const timer = setTimeout(() => {
      timedOut = true;
      controller.abort();
    }, timeoutMs);
    const onParentAbort = () => controller.abort();
    if (parentSignal) {
      if (parentSignal.aborted) {
        clearTimeout(timer);
        throw createAbortError();
      }
      parentSignal.addEventListener("abort", onParentAbort, { once: true });
    }
    try {
      return await fetchImpl(url, { ...init, signal: controller.signal });
    } catch (err) {
      if (timedOut) throw createTimeoutError();
      if (parentSignal?.aborted || err.name === "AbortError") throw createAbortError();
      throw err;
    } finally {
      clearTimeout(timer);
      if (parentSignal) parentSignal.removeEventListener("abort", onParentAbort);
    }
  }

  async function checkHealth({ forceRefresh = false, signal } = {}) {
    const baseUrl = getBaseUrl();
    if (!baseUrl) {
      return {
        configured: false,
        reachable: false,
        status: 503,
        provider: ENGINE_NAME,
        model: MODEL_ID,
        device: "unconfigured",
        error: "VEXYL_TTS_URL is not configured on the backend server. Deploy vexyl-ai/vexyl-tts and set VEXYL_TTS_URL.",
      };
    }

    if (!forceRefresh && cachedHealth && Date.now() - cachedHealth.checkedAt < 30_000) {
      return cachedHealth.value;
    }

    try {
      const res = await fetchWithTimeout(
        `${baseUrl}/health`,
        { method: "GET", headers: buildAuthHeaders({ Accept: "application/json" }) },
        healthTimeoutMs,
        signal
      );
      const data = await res.json().catch(() => ({}));
      const healthy = res.ok && data.status !== "error" && data.ok !== false;
      const result = healthy
        ? {
            configured: true,
            reachable: true,
            status: 200,
            provider: ENGINE_NAME,
            model: data.model || MODEL_ID,
            device: data.device || "cpu",
            error: "",
          }
        : {
            configured: true,
            reachable: false,
            status: res.status || 503,
            provider: ENGINE_NAME,
            model: MODEL_ID,
            device: "unknown",
            error: `Self-hosted VEXYL-TTS health check returned HTTP ${res.status}.`,
          };
      cachedHealth = { checkedAt: Date.now(), value: result };
      return result;
    } catch (err) {
      if (err.name === "AbortError" || signal?.aborted) {
        return { configured: true, reachable: false, status: 499, provider: ENGINE_NAME, model: MODEL_ID, device: "unknown", error: "Cancelled." };
      }
      const message =
        err.code === "UPSTREAM_TIMEOUT"
          ? "Self-hosted VEXYL-TTS health check timed out."
          : "Could not reach self-hosted VEXYL-TTS server.";
      const result = {
        configured: true,
        reachable: false,
        status: err.code === "UPSTREAM_TIMEOUT" ? 504 : 503,
        provider: ENGINE_NAME,
        model: MODEL_ID,
        device: "unknown",
        error: message,
      };
      cachedHealth = { checkedAt: Date.now(), value: result };
      return result;
    }
  }

  /**
   * Real-time WebSocket synthesis against vexyl-ai/vexyl-tts.
   * Sends JSON `{ type: "synthesize", text, lang, style, description, request_id }`
   * and collects base64 WAV audio chunks (`audio_b64`).
   */
  function synthesizeChunkViaWebSocket({ text, vexylLang, style, description, signal }) {
    const baseUrl = getBaseUrl();
    const wsUrl = buildWebSocketUrl(baseUrl, getWsPath());
    const requestId = `saathi_${crypto.randomBytes(6).toString("hex")}`;

    return new Promise((resolve, reject) => {
      if (signal?.aborted) {
        return reject(createAbortError());
      }

      let settled = false;
      let sentPayload = false;
      const wavChunks = [];
      let ws = null;

      const finish = (err, value) => {
        if (settled) return;
        settled = true;
        clearTimeout(timer);
        if (signal) signal.removeEventListener("abort", onAbort);
        if (ws && ws.readyState === WebSocketImpl.OPEN) {
          try { ws.close(1000, "done"); } catch {}
        } else if (ws && ws.readyState === WebSocketImpl.CONNECTING) {
          try { ws.terminate(); } catch {}
        }
        if (err) reject(err);
        else resolve(value);
      };

      const onAbort = () => finish(createAbortError());
      if (signal) signal.addEventListener("abort", onAbort, { once: true });

      const timer = setTimeout(() => {
        finish(createTimeoutError());
      }, ttsTimeoutMs);

      try {
        ws = new WebSocketImpl(wsUrl, {
          headers: buildAuthHeaders(),
          handshakeTimeout: Math.min(ttsTimeoutMs, 6_000),
        });
      } catch (err) {
        return finish(err);
      }

      const sendRequest = () => {
        if (sentPayload || settled || ws.readyState !== WebSocketImpl.OPEN) return;
        sentPayload = true;
        ws.send(
          JSON.stringify({
            type: "synthesize",
            text,
            lang: vexylLang,
            style,
            description,
            request_id: requestId,
          })
        );
      };

      ws.on("open", () => {
        // Send synthesis payload immediately on open (VEXYL-TTS also accepts immediate messages)
        sendRequest();
      });

      ws.on("message", (rawMessage, isBinary) => {
        if (settled) return;
        if (isBinary) {
          const bin = Buffer.isBuffer(rawMessage) ? rawMessage : Buffer.from(rawMessage);
          if (bin.length > 0) wavChunks.push(bin);
          return;
        }
        let msg;
        try {
          msg = JSON.parse(rawMessage.toString("utf8"));
        } catch {
          return;
        }
        if (msg.type === "ready") {
          sendRequest();
          return;
        }
        if (msg.type === "error") {
          const status = Number(msg.status) || 502;
          const err = new Error(redactInternalSecrets(msg.error || msg.message || "VEXYL-TTS synthesis error"));
          err.httpStatus = status;
          return finish(err);
        }
        if (msg.type === "audio" && typeof msg.audio_b64 === "string" && msg.audio_b64.length > 0) {
          wavChunks.push(Buffer.from(msg.audio_b64, "base64"));
          // If server indicates final chunk (or single-message response without explicit `final: false`)
          if (msg.final === true || msg.is_final === true || msg.final === undefined) {
            const combined = wavChunks.length === 1 ? wavChunks[0] : (stitchWavBuffers(wavChunks) || Buffer.concat(wavChunks));
            return finish(null, combined);
          }
          return;
        }
        if (msg.type === "done" || msg.type === "complete") {
          if (wavChunks.length === 0) {
            return finish(new Error("VEXYL-TTS completed without returning audio bytes."));
          }
          const combined = wavChunks.length === 1 ? wavChunks[0] : (stitchWavBuffers(wavChunks) || Buffer.concat(wavChunks));
          return finish(null, combined);
        }
      });

      ws.on("error", (err) => {
        finish(err);
      });

      ws.on("close", () => {
        if (settled) return;
        if (wavChunks.length > 0) {
          const combined = wavChunks.length === 1 ? wavChunks[0] : (stitchWavBuffers(wavChunks) || Buffer.concat(wavChunks));
          return finish(null, combined);
        }
        finish(new Error("VEXYL-TTS WebSocket closed before delivering audio."));
      });
    });
  }

  /**
   * Batch REST synthesis against vexyl-ai/vexyl-tts:
   * POST /batch/synthesize -> poll GET /batch/result/{job_id} (202 while processing, 200 when ready).
   */
  async function synthesizeChunkViaBatchRest({ text, vexylLang, style, description, signal }) {
    const baseUrl = getBaseUrl();
    const startedAt = Date.now();

    const submitRes = await fetchWithTimeout(
      `${baseUrl}/batch/synthesize`,
      {
        method: "POST",
        headers: buildAuthHeaders({
          "Content-Type": "application/json",
          Accept: "application/json, audio/wav",
        }),
        body: JSON.stringify({
          text,
          lang: vexylLang,
          style,
          description,
        }),
      },
      ttsTimeoutMs,
      signal
    );

    if (!submitRes.ok) {
      const errText = await submitRes.text().catch(() => "");
      const err = new Error(redactInternalSecrets(errText || `VEXYL-TTS returned HTTP ${submitRes.status}`));
      err.httpStatus = submitRes.status;
      throw err;
    }

    const submitType = (submitRes.headers.get("content-type") || "").toLowerCase();
    if (submitType.includes("audio/")) {
      return Buffer.from(await submitRes.arrayBuffer());
    }

    const submitJson = await submitRes.json().catch(() => ({}));
    if (typeof submitJson.audio_b64 === "string" && submitJson.audio_b64.length > 0) {
      return Buffer.from(submitJson.audio_b64, "base64");
    }

    const jobId = submitJson.job_id || submitJson.jobId || submitJson.id;
    if (!jobId) {
      throw new Error("VEXYL-TTS batch response did not include audio or job_id.");
    }

    // Poll GET /batch/result/{job_id} until 200 or timeout
    while (true) {
      const elapsed = Date.now() - startedAt;
      const remaining = ttsTimeoutMs - elapsed;
      if (remaining <= 0) {
        throw createTimeoutError();
      }

      const pollRes = await fetchWithTimeout(
        `${baseUrl}/batch/result/${encodeURIComponent(jobId)}`,
        {
          method: "GET",
          headers: buildAuthHeaders({ Accept: "audio/wav, application/json" }),
        },
        remaining,
        signal
      );

      if (pollRes.status === 202) {
        await sleep(Math.min(batchPollIntervalMs, remaining), signal);
        continue;
      }

      if (!pollRes.ok) {
        const errText = await pollRes.text().catch(() => "");
        const err = new Error(redactInternalSecrets(errText || `VEXYL-TTS job failed with HTTP ${pollRes.status}`));
        err.httpStatus = pollRes.status;
        throw err;
      }

      const resultType = (pollRes.headers.get("content-type") || "").toLowerCase();
      if (resultType.includes("audio/")) {
        return Buffer.from(await pollRes.arrayBuffer());
      }
      const resultJson = await pollRes.json().catch(() => ({}));
      if (resultJson.status === "queued" || resultJson.status === "processing") {
        await sleep(Math.min(batchPollIntervalMs, remaining), signal);
        continue;
      }
      if (typeof resultJson.audio_b64 === "string" && resultJson.audio_b64.length > 0) {
        return Buffer.from(resultJson.audio_b64, "base64");
      }
      throw new Error("VEXYL-TTS batch result did not contain valid audio.");
    }
  }

  async function synthesizeSingleChunk({ text, vexylLang, style, description, signal }) {
    const mode = getTransportMode();
    if (mode === "batch") {
      return synthesizeChunkViaBatchRest({ text, vexylLang, style, description, signal });
    }
    if (mode === "ws") {
      return synthesizeChunkViaWebSocket({ text, vexylLang, style, description, signal });
    }
    // mode === "auto": try fast WebSocket streaming first, gracefully fall back to Batch REST if WS is blocked/unsupported
    try {
      return await synthesizeChunkViaWebSocket({ text, vexylLang, style, description, signal });
    } catch (wsErr) {
      if (wsErr.name === "AbortError" || signal?.aborted || wsErr.code === "UPSTREAM_TIMEOUT") {
        throw wsErr;
      }
      if (wsErr.httpStatus === 401 || wsErr.httpStatus === 403 || wsErr.httpStatus === 400) {
        throw wsErr;
      }
      return synthesizeChunkViaBatchRest({ text, vexylLang, style, description, signal });
    }
  }

  function getCachedAudio(cacheKey) {
    const entry = audioCache.get(cacheKey);
    if (!entry) return null;
    if (Date.now() - entry.createdAt > CACHE_TTL_MS) {
      audioCache.delete(cacheKey);
      return null;
    }
    // Refresh LRU order
    audioCache.delete(cacheKey);
    audioCache.set(cacheKey, entry);
    return entry;
  }

  function setCachedAudio(cacheKey, bytes, contentType, speaker) {
    if (!Buffer.isBuffer(bytes) || bytes.length === 0 || bytes.length > MAX_CACHED_CLIP_BYTES) return;
    if (audioCache.size >= MAX_CACHE_ENTRIES) {
      const oldestKey = audioCache.keys().next().value;
      audioCache.delete(oldestKey);
    }
    audioCache.set(cacheKey, {
      bytes,
      contentType,
      speaker,
      createdAt: Date.now(),
    });
  }

  function clearCache() {
    audioCache.clear();
  }

  function bufferToReadableStream(buf) {
    return new ReadableStream({
      start(controller) {
        controller.enqueue(new Uint8Array(buf));
        controller.close();
      },
    });
  }

  async function synthesize({
    text,
    voiceSlot = "female",
    voiceId = "",
    languageCode = "en",
    speed = 1.0,
    expressive = true,
    isPreview = false,
    preferredFemale = "",
    preferredMale = "",
    signal,
  } = {}) {
    const resolved = resolveVerifiedSpeaker({
      voiceSlot,
      voiceId,
      languageCode,
      preferredFemale: preferredFemale || getPreferredSpeakerName(false),
      preferredMale: preferredMale || getPreferredSpeakerName(true),
    });
    if (!resolved.ok) {
      return { ok: false, status: resolved.status, error: resolved.error };
    }

    const cleanText = String(text || "").trim();
    if (!cleanText) {
      return { ok: false, status: 400, error: "text is required" };
    }
    if (cleanText.length > maxTextChars) {
      return {
        ok: false,
        status: 400,
        error: `text exceeds maximum allowed length of ${maxTextChars} characters.`,
      };
    }

    const baseUrl = getBaseUrl();
    if (!baseUrl) {
      return {
        ok: false,
        status: 503,
        error: "Self-hosted VEXYL-TTS service is not configured (VEXYL_TTS_URL missing on backend). Gemini text chat remains available.",
      };
    }

    const clampedSpeed = Math.min(1.25, Math.max(0.75, Number(speed) || 1.0));
    const style = expressive ? "warm" : "default";
    const description = buildVoiceDescription({
      speaker: resolved.speaker,
      gender: resolved.slot,
      speed: clampedSpeed,
      expressive,
    });

    const cacheKey = crypto
      .createHash("sha256")
      .update(`${resolved.language.code}|${resolved.slot}|${resolved.speaker}|${clampedSpeed.toFixed(2)}|${style}|${cleanText}`)
      .digest("hex");

    // 1. Check LRU audio cache for previews & repeated short phrases
    const cached = getCachedAudio(cacheKey);
    if (cached) {
      return {
        ok: true,
        status: 200,
        provider: ENGINE_NAME,
        modelUsed: MODEL_SHORT_NAME,
        voiceSlot: resolved.slot,
        speaker: resolved.speaker,
        languageCode: resolved.language.code,
        vexylLang: resolved.language.vexylLang,
        contentType: cached.contentType,
        audioBytes: cached.bytes.length,
        cached: true,
        body: bufferToReadableStream(cached.bytes),
      };
    }

    // 2. Coalesce identical concurrent in-flight synthesis requests so the TTS model is not overloaded
    const existingPromise = inFlightSyntheses.get(cacheKey);
    if (existingPromise && !signal?.aborted) {
      try {
        const shared = await existingPromise;
        if (signal?.aborted) {
          return { ok: false, status: 499, error: "TTS request cancelled." };
        }
        if (shared.ok) {
          return {
            ...shared,
            cached: true,
            body: bufferToReadableStream(shared.buffer),
          };
        }
        return shared;
      } catch {
        // Fall through to fresh execution if shared promise rejected
      }
    }

    const chunks = splitLongTextIntoChunks(cleanText, chunkChars);
    const workPromise = (async () => {
      const chunkBuffers = [];
      for (const chunk of chunks) {
        if (signal?.aborted) {
          throw createAbortError();
        }
        const audioBuf = await synthesizeSingleChunk({
          text: chunk,
          vexylLang: resolved.language.vexylLang,
          style,
          description,
          signal,
        });
        const check = validatePlayableAudioBuffer(audioBuf);
        if (!check.valid) {
          throw new Error(check.reason);
        }
        chunkBuffers.push(audioBuf);
      }

      const finalBuffer =
        chunkBuffers.length === 1
          ? chunkBuffers[0]
          : (stitchWavBuffers(chunkBuffers) || chunkBuffers[0]);

      const validation = validatePlayableAudioBuffer(finalBuffer);
      if (!validation.valid) {
        return {
          ok: false,
          status: 502,
          error: validation.reason,
        };
      }

      // Cache previews and short-to-medium phrases (<= 1 MB)
      if (isPreview || cleanText.length <= 280) {
        setCachedAudio(cacheKey, finalBuffer, validation.contentType, resolved.speaker);
      }

      return {
        ok: true,
        status: 200,
        provider: ENGINE_NAME,
        modelUsed: MODEL_SHORT_NAME,
        voiceSlot: resolved.slot,
        speaker: resolved.speaker,
        languageCode: resolved.language.code,
        vexylLang: resolved.language.vexylLang,
        contentType: validation.contentType,
        audioBytes: finalBuffer.length,
        cached: false,
        buffer: finalBuffer,
      };
    })();

    inFlightSyntheses.set(cacheKey, workPromise);

    try {
      const outcome = await workPromise;
      if (!outcome.ok) {
        return outcome;
      }
      return {
        ok: true,
        status: 200,
        provider: outcome.provider,
        modelUsed: outcome.modelUsed,
        voiceSlot: outcome.voiceSlot,
        speaker: outcome.speaker,
        languageCode: outcome.languageCode,
        vexylLang: outcome.vexylLang,
        contentType: outcome.contentType,
        audioBytes: outcome.audioBytes,
        cached: outcome.cached,
        body: bufferToReadableStream(outcome.buffer),
      };
    } catch (err) {
      if (err.name === "AbortError" || signal?.aborted) {
        return { ok: false, status: 499, error: "TTS request cancelled." };
      }
      if (err.code === "UPSTREAM_TIMEOUT") {
        return {
          ok: false,
          status: 504,
          error: "Self-hosted VEXYL-TTS voice generation timed out. Please try again.",
        };
      }
      if (err.httpStatus === 401 || err.httpStatus === 403) {
        return {
          ok: false,
          status: 502,
          error: "Self-hosted VEXYL-TTS rejected the internal server token. Verify VEXYL_TTS_API_KEY on the backend.",
        };
      }
      return {
        ok: false,
        status: err.httpStatus && err.httpStatus >= 400 && err.httpStatus < 600 ? err.httpStatus : 503,
        error: redactInternalSecrets(err.message) || "Self-hosted VEXYL-TTS service is currently unavailable. Gemini text chat remains available.",
      };
    } finally {
      if (inFlightSyntheses.get(cacheKey) === workPromise) {
        inFlightSyntheses.delete(cacheKey);
      }
    }
  }

  function listCatalogSpeakers({ gender = "", search = "", languageCode = "" } = {}) {
    const g = String(gender || "").trim().toLowerCase();
    const q = String(search || "").trim().toLowerCase();
    const langFilter = String(languageCode || "").trim().toLowerCase();
    const results = [];

    for (const entry of Object.values(LANGUAGE_CATALOG)) {
      if (langFilter && entry.code !== langFilter && entry.vexylLang.toLowerCase() !== langFilter) {
        continue;
      }
      for (const spk of entry.speakers) {
        if (g && spk.gender !== g) continue;
        const searchable = `${spk.name} ${entry.name} ${entry.code} ${spk.accent} ${spk.gender}`.toLowerCase();
        if (q && !searchable.includes(q)) continue;
        results.push({
          voiceId: spk.name,
          name: `${spk.name} (${entry.name} ${spk.gender === "male" ? "Male" : "Female"})`,
          speaker: spk.name,
          gender: spk.gender,
          accent: spk.accent,
          language: entry.code,
          vexylLang: entry.vexylLang,
          recommended: spk.recommended,
          supportLevel: entry.supportLevel,
          tone: spk.gender === "male" ? "Warm, Grounded & Natural" : "Warm, Expressive & Natural",
          description: `Verified open-source Indic Parler-TTS speaker for ${entry.name} (${entry.vexylLang}).`,
          previewUrl: "",
          source: ENGINE_NAME,
        });
      }
    }
    return results;
  }

  return {
    ENGINE_NAME,
    MODEL_ID,
    MODEL_SHORT_NAME,
    SOFTWARE_LICENSE,
    WEIGHTS_LICENSE,
    getBaseUrl,
    getTransportMode,
    getPreferredSpeakerName,
    redactInternalSecrets,
    checkHealth,
    synthesize,
    listCatalogSpeakers,
    clearCache,
  };
}

module.exports = {
  createVexylTtsProvider,
  parseSupportedLanguage,
  resolveVerifiedSpeaker,
  buildVoiceDescription,
  splitLongTextIntoChunks,
  parseWavBuffer,
  validatePlayableAudioBuffer,
  stitchWavBuffers,
  LANGUAGE_CATALOG,
  SUPPORTED_LANGUAGE_CODES,
  ENGINE_NAME,
  MODEL_ID,
  MODEL_SHORT_NAME,
  SOFTWARE_LICENSE,
  WEIGHTS_LICENSE,
};
