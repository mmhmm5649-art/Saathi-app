const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const os = require("node:os");
const path = require("node:path");
const { createVoiceService, extractElevenLabsVoiceId } = require("./voiceService");
const { createSecurityMiddleware } = require("./securityMiddleware");

function makeTempConfigPath() {
  return path.join(os.tmpdir(), `saathi-voice-test-${Date.now()}-${Math.random()}.json`);
}

test("voice IDs are configurable via backend settings without hardcoding unavailable IDs", async () => {
  const cfgPath = makeTempConfigPath();
  const service = createVoiceService({
    env: { ELEVENLABS_API_KEY: "test_secret_key" },
    configPath: cfgPath,
    fetchImpl: async () => new Response(JSON.stringify({ voices: [] }), { status: 200 }),
  });

  const initial = await service.getConfiguredVoices();
  assert.equal(initial.voices.length, 2);
  assert.equal(initial.voices[0].configured, false);
  assert.equal(initial.voices[1].configured, false);
  assert.equal(initial.ttsModel, "eleven_v4_turbo");
  assert.equal(initial.sttModel, "scribe_v3_live");

  const updated = await service.updateVoiceConfig({
    femaleVoiceId: "lib_indian_female_01",
    femaleVoiceName: "Ananya (Hyderabad)",
    maleVoiceId: "lib_indian_male_01",
    maleVoiceName: "Arjun (Mumbai)",
  });

  assert.equal(updated.voices.find((v) => v.slot === "female").voiceId, "lib_indian_female_01");
  assert.equal(updated.voices.find((v) => v.slot === "male").voiceId, "lib_indian_male_01");

  if (fs.existsSync(cfgPath)) fs.unlinkSync(cfgPath);
});

test("auto-discovers natural Indian Male and Female voices from ElevenLabs Voice Library", async () => {
  const cfgPath = makeTempConfigPath();
  const service = createVoiceService({
    env: { ELEVENLABS_API_KEY: "test_secret_key" },
    configPath: cfgPath,
    fetchImpl: async (url) => {
      if (url.includes("/v1/voices")) {
        return new Response(JSON.stringify({ voices: [] }), { status: 200 });
      }
      if (url.includes("/v1/shared-voices")) {
        return new Response(
          JSON.stringify({
            voices: [
              {
                voice_id: "indian_f_voice_99",
                name: "Kavya - Warm Conversational",
                gender: "female",
                accent: "indian",
                language: "en, hi, te",
                descriptive: "warm, conversational",
                description: "Natural Telugu and Hindi fluent Indian female companion voice.",
              },
              {
                voice_id: "indian_m_voice_88",
                name: "Rohan - Friendly Indian",
                gender: "male",
                accent: "indian",
                language: "en, hi, te",
                descriptive: "calm, friendly",
                description: "Natural Indian male voice for daily conversations.",
              },
            ],
          }),
          { status: 200 }
        );
      }
      return new Response("{}", { status: 404 });
    },
  });

  const config = await service.getConfiguredVoices();
  const female = config.voices.find((v) => v.slot === "female");
  const male = config.voices.find((v) => v.slot === "male");
  assert.equal(female.voiceId, "indian_f_voice_99");
  assert.equal(female.source, "voice_library");
  assert.equal(male.voiceId, "indian_m_voice_88");
  assert.equal(male.source, "voice_library");

  if (fs.existsSync(cfgPath)) fs.unlinkSync(cfgPath);
});

test("sample conversations in Telugu (te), Hindi (hi), and English (en) preserve voice identity and use Eleven v4 Turbo", async () => {
  const cfgPath = makeTempConfigPath();
  const recordedCalls = [];

  const service = createVoiceService({
    env: {
      ELEVENLABS_API_KEY: "test_secret_key",
      ELEVENLABS_FEMALE_VOICE_ID: "indian_female_voice_id",
      ELEVENLABS_MALE_VOICE_ID: "indian_male_voice_id",
    },
    configPath: cfgPath,
    fetchImpl: async (url, init) => {
      recordedCalls.push({ url, body: JSON.parse(init.body) });
      const audioChunk = new Uint8Array([0x49, 0x44, 0x33, 0x01]);
      return new Response(new ReadableStream({
        start(controller) {
          controller.enqueue(audioChunk);
          controller.close();
        },
      }), { status: 200 });
    },
  });

  const sampleTurns = [
    {
      lang: "te",
      text: "హేయ్! బాగున్నా... నువ్వెలా ఉన్నావ్? ఈరోజు ఏం చేస్తున్నావ్? 😊",
    },
    {
      lang: "hi",
      text: "अरे! मैं बढ़िया हूँ, तुम बताओ — आज का दिन कैसा जा रहा है?",
    },
    {
      lang: "en",
      text: "Hey! I'm doing great... *Tell me*, how's your day going?",
    },
  ];

  // Keep the exact same selected voice slot ("female") across all 3 languages
  for (const turn of sampleTurns) {
    const res = await service.synthesizeSpeech({
      text: turn.text,
      voiceSlot: "female",
      languageCode: turn.lang,
      speed: 1.0,
      expressive: true,
    });
    assert.equal(res.ok, true);
    assert.equal(res.modelUsed, "eleven_v4_turbo");
    assert.equal(res.voiceId, "indian_female_voice_id");
    assert.equal(res.languageCode, turn.lang);
  }

  assert.equal(recordedCalls.length, 3);
  assert.equal(recordedCalls[0].body.language_code, "te");
  assert.ok(!recordedCalls[0].body.text.includes("😊"), "Emojis stripped for natural Telugu pronunciation");
  assert.ok(recordedCalls[0].body.text.includes("..."), "Natural pause ellipsis preserved");
  assert.equal(recordedCalls[1].body.language_code, "hi");
  assert.equal(recordedCalls[2].body.language_code, "en");
  assert.ok(!recordedCalls[2].body.text.includes("*"), "Markdown stripped before TTS");

  // Verify Roman Telugu text from the Android UI is converted to natural Telugu phonetic script for ElevenLabs TTS
  const romanTeRes = await service.synthesizeSpeech({
    text: "Arey, ela unnav ra? Nenu baane unna ra 😂",
    voiceSlot: "female",
    languageCode: "te",
    speed: 1.0,
    expressive: true,
  });
  assert.equal(romanTeRes.ok, true);
  assert.equal(recordedCalls[3].body.language_code, "te");
  assert.ok(recordedCalls[3].body.text.includes("అరే"), "Roman Telugu 'Arey' converted to Telugu script for natural pronunciation");
  assert.ok(recordedCalls[3].body.text.includes("ఎలా ఉన్నావ్ రా"), "Roman Telugu 'ela unnav ra' converted to Telugu phonetic script");
  assert.ok(recordedCalls[3].body.text.includes("నేను బానే ఉన్నా రా"), "Roman Telugu 'Nenu baane unna ra' converted to Telugu phonetic script");

  if (fs.existsSync(cfgPath)) fs.unlinkSync(cfgPath);
});

test("falls back gracefully if eleven_v4_turbo or scribe_v3_live is unavailable on account tier", async () => {
  const cfgPath = makeTempConfigPath();
  const ttsModelsAttempted = [];
  const sttModelsAttempted = [];

  const service = createVoiceService({
    env: {
      ELEVENLABS_API_KEY: "test_secret_key",
      ELEVENLABS_MALE_VOICE_ID: "indian_male_voice_id",
    },
    configPath: cfgPath,
    fetchImpl: async (url, init) => {
      if (url.includes("/text-to-speech/")) {
        const body = JSON.parse(init.body);
        ttsModelsAttempted.push(body.model_id);
        if (body.model_id === "eleven_v4_turbo") {
          return new Response(JSON.stringify({ detail: { message: "model not available on plan" } }), { status: 403 });
        }
        return new Response(new ReadableStream({
          start(controller) {
            controller.enqueue(new Uint8Array([1, 2, 3]));
            controller.close();
          },
        }), { status: 200 });
      }
      if (url.includes("/speech-to-text")) {
        const model = init.body.get("model_id");
        sttModelsAttempted.push(model);
        if (model === "scribe_v3_live") {
          return new Response(JSON.stringify({ detail: { message: "model_id scribe_v3_live not available" } }), { status: 400 });
        }
        return new Response(JSON.stringify({ text: "హాయ్ సాథీ", language_code: "te" }), { status: 200 });
      }
      return new Response("{}", { status: 404 });
    },
  });

  const ttsRes = await service.synthesizeSpeech({
    text: "Hey there, good to hear from you!",
    voiceSlot: "male",
    languageCode: "en",
  });
  assert.equal(ttsRes.ok, true);
  assert.deepEqual(ttsModelsAttempted, ["eleven_v4_turbo", "eleven_v4"]);
  assert.equal(ttsRes.modelUsed, "eleven_v4");

  const sttRes = await service.transcribeAudio({
    audioBuffer: Buffer.from("RIFFDATA"),
    languageCode: "te",
  });
  assert.equal(sttRes.ok, true);
  assert.deepEqual(sttModelsAttempted, ["scribe_v3_live", "scribe_v3"]);
  assert.equal(sttRes.text, "హాయ్ సాథీ");
  assert.equal(sttRes.modelUsed, "scribe_v3");

  if (fs.existsSync(cfgPath)) fs.unlinkSync(cfgPath);
});

test("retries HTTP 429 rate limits with Retry-After and coalesces duplicate preview calls", async () => {
  const cfgPath = makeTempConfigPath();
  let upstreamCalls = 0;

  const service = createVoiceService({
    env: {
      ELEVENLABS_API_KEY: "test_secret_key",
      ELEVENLABS_FEMALE_VOICE_ID: "indian_female_voice_id",
    },
    configPath: cfgPath,
    fetchImpl: async () => {
      upstreamCalls += 1;
      if (upstreamCalls === 1) {
        return new Response("Rate limit", { status: 429, headers: { "retry-after": "0.1" } });
      }
      const audioChunk = new Uint8Array([0x49, 0x44, 0x33, 0x09, 0x10]);
      return new Response(new ReadableStream({
        start(controller) {
          controller.enqueue(audioChunk);
          controller.close();
        },
      }), { status: 200 });
    },
  });

  const first = await service.synthesizeSpeech({
    text: "హేయ్! బాగున్నా...",
    voiceSlot: "female",
    languageCode: "te",
    isPreview: true,
  });
  assert.equal(first.ok, true);
  const firstBytes = new Uint8Array(await new Response(first.body).arrayBuffer());
  assert.equal(firstBytes.length, 5);
  assert.equal(upstreamCalls, 2);

  // Give the async cache tee a microtask turn to settle, then verify duplicate preview uses cache
  await new Promise((r) => setTimeout(r, 20));
  const second = await service.synthesizeSpeech({
    text: "హేయ్! బాగున్నా...",
    voiceSlot: "female",
    languageCode: "te",
    isPreview: true,
  });
  assert.equal(second.ok, true);
  const secondBytes = new Uint8Array(await new Response(second.body).arrayBuffer());
  assert.equal(secondBytes.length, 5);
  assert.equal(upstreamCalls, 2, "Duplicate preview should not trigger extra upstream ElevenLabs call");

  if (fs.existsSync(cfgPath)) fs.unlinkSync(cfgPath);
});

test("aborts upstream ElevenLabs call on timeout or client interruption", async () => {
  const cfgPath = makeTempConfigPath();
  const service = createVoiceService({
    env: {
      ELEVENLABS_API_KEY: "test_secret_key",
      ELEVENLABS_MALE_VOICE_ID: "indian_male_voice_id",
    },
    configPath: cfgPath,
    ttsTimeoutMs: 60,
    fetchImpl: async (_url, init) => {
      return await new Promise((_resolve, reject) => {
        init.signal?.addEventListener("abort", () => {
          const err = new Error("Aborted");
          err.name = "AbortError";
          reject(err);
        });
      });
    },
  });

  const ac = new AbortController();
  setTimeout(() => ac.abort(), 15);
  const aborted = await service.synthesizeSpeech({
    text: "Interrupt test",
    voiceSlot: "male",
    languageCode: "en",
    signal: ac.signal,
  });
  assert.equal(aborted.ok, false);
  assert.equal(aborted.status, 499);

  if (fs.existsSync(cfgPath)) fs.unlinkSync(cfgPath);
});

test("extracts ElevenLabs Voice IDs cleanly whether provided as raw IDs or URLs", async () => {
  assert.equal(
    extractElevenLabsVoiceId("https://elevenlabs.io/app/voice-library?voiceId=CustomMaleVoice123"),
    "CustomMaleVoice123"
  );
  assert.equal(
    extractElevenLabsVoiceId("https://elevenlabs.io/app/voice-lab/share/CustomFemaleVoice456/ananya-indian-voice"),
    "CustomFemaleVoice456"
  );
  assert.equal(
    extractElevenLabsVoiceId("https://elevenlabs.io/app/voice-library/voice/UploadedFemaleID99"),
    "UploadedFemaleID99"
  );
  assert.equal(
    extractElevenLabsVoiceId("https://api.elevenlabs.io/v1/voices/UploadedMaleID77"),
    "UploadedMaleID77"
  );

  const cfgPath = makeTempConfigPath();
  const service = createVoiceService({
    env: {
      ELEVENLABS_API_KEY: "test_secret_key",
      ELEVENLABS_MALE_VOICE_ID: "https://elevenlabs.io/app/voice-library/voice/UploadedMaleID77",
      ELEVENLABS_FEMALE_VOICE_ID: "https://elevenlabs.io/app/voice-library?voiceId=UploadedFemaleID99",
    },
    configPath: cfgPath,
  });

  const configured = await service.getConfiguredVoices();
  assert.equal(configured.voices.find((v) => v.slot === "male").voiceId, "UploadedMaleID77");
  assert.equal(configured.voices.find((v) => v.slot === "female").voiceId, "UploadedFemaleID99");

  if (fs.existsSync(cfgPath)) fs.unlinkSync(cfgPath);
});

test("geminiService streams SSE conversation replies with system instructions, history context, and model fallback", async () => {
  const { createGeminiService } = require("./geminiService");
  const recordedCalls = [];

  const service = createGeminiService({
    env: {
      GEMINI_API_KEY: "test_server_gemini_key",
      GEMINI_PRIMARY_MODEL: "gemini-2.5-flash",
      GEMINI_FALLBACK_MODEL: "gemini-2.5-flash-lite",
    },
    fetchImpl: async (url, init) => {
      const body = JSON.parse(init.body);
      recordedCalls.push({ url, headers: init.headers, body });
      if (url.includes("gemini-2.5-flash:")) {
        // Simulate transient upstream outage on primary model to verify fallback
        return new Response("Overloaded", { status: 503 });
      }
      const ssePayload = [
        'data: {"candidates":[{"content":{"parts":[{"text":"Nenu baane unna ra! "}]}}]}\n\n',
        'data: {"candidates":[{"content":{"parts":[{"text":"Nuvvu cheppu, em chestunnav?"}]}}]}\n\n',
      ].join("");
      return new Response(new ReadableStream({
        start(controller) {
          controller.enqueue(new TextEncoder().encode(ssePayload));
          controller.close();
        },
      }), { status: 200, headers: { "content-type": "text/event-stream" } });
    },
  });

  const chunks = [];
  const res = await service.streamConversation({
    systemInstruction: "You are SAATHI, a warm Roman Telugu friend.",
    history: [
      { role: "user", text: "Hey Saathi" },
      { role: "model", text: "Arey, ela unnav ra? Baagunnava?" },
    ],
    userMessage: "Ela unnav ra?",
    maxOutputTokens: 256,
    onChunk: (piece) => chunks.push(piece),
  });

  assert.equal(res.ok, true);
  assert.equal(res.modelUsed, "gemini-2.5-flash-lite");
  assert.equal(chunks.join(""), "Nenu baane unna ra! Nuvvu cheppu, em chestunnav?");
  assert.ok(recordedCalls.length >= 2);
  assert.equal(recordedCalls[0].headers["x-goog-api-key"], "test_server_gemini_key");
  assert.ok(!recordedCalls[0].url.includes("test_server_gemini_key"), "API key must never appear in URL");
  assert.equal(recordedCalls[0].body.systemInstruction.parts[0].text, "You are SAATHI, a warm Roman Telugu friend.");
  assert.equal(recordedCalls[0].body.contents.length, 3);
  assert.equal(recordedCalls[0].body.contents[2].parts[0].text, "Ela unnav ra?");
});

test("geminiService handles client cancellation and structured JSON memory extraction", async () => {
  const { createGeminiService } = require("./geminiService");

  // 1. Cancellation aborts upstream Gemini fetch cleanly
  const abortService = createGeminiService({
    env: { GEMINI_API_KEY: "test_server_gemini_key" },
    fetchImpl: async (_url, init) => {
      return await new Promise((_resolve, reject) => {
        init.signal?.addEventListener("abort", () => {
          const err = new Error("Aborted");
          err.name = "AbortError";
          reject(err);
        });
      });
    },
  });
  const ac = new AbortController();
  setTimeout(() => ac.abort(), 15);
  const cancelled = await abortService.streamConversation({
    userMessage: "Stop test",
    signal: ac.signal,
  });
  assert.equal(cancelled.ok, false);
  assert.equal(cancelled.status, 499);

  // 2. Memory extraction parses structured JSON response
  const memService = createGeminiService({
    env: { GEMINI_API_KEY: "test_server_gemini_key" },
    fetchImpl: async () => new Response(
      JSON.stringify({
        candidates: [
          {
            content: {
              parts: [
                {
                  text: JSON.stringify({
                    shouldSuggest: true,
                    category: "Interest",
                    content: "Loves late-night Telugu movie discussions",
                  }),
                },
              ],
            },
          },
        ],
      }),
      { status: 200, headers: { "content-type": "application/json" } }
    ),
  });
  const memRes = await memService.extractMemoryCandidate({
    prompt: "User said: I love watching Telugu movies late at night.",
  });
  assert.equal(memRes.ok, true);
  assert.equal(memRes.suggestion.shouldSuggest, true);
  assert.equal(memRes.suggestion.category, "Interest");
  assert.ok(memRes.suggestion.content.includes("Telugu movies") || memRes.suggestion.content.includes("Telugu movie"));
});

test("standalone securityMiddleware enforces rate limiting, optional access token, HTTPS, and payload validation", async () => {
  const {
    createRateLimiter,
    createSecurityMiddleware,
    validateChatPayload,
    validateMemoryPayload,
  } = require("./securityMiddleware");

  const invoke = async (middleware, reqInit = {}) => {
    const req = { headers: {}, ip: "203.0.113.10", secure: true, ...reqInit };
    let statusCode = 200;
    let jsonBody = null;
    let nextCalled = false;
    const responseHeaders = {};
    const res = {
      setHeader(k, v) {
        responseHeaders[k] = v;
      },
      status(code) {
        statusCode = code;
        return this;
      },
      json(body) {
        jsonBody = body;
        return this;
      },
    };
    await middleware(req, res, () => {
      nextCalled = true;
    });
    return { statusCode, jsonBody, nextCalled, responseHeaders };
  };

  // 1. Optional shared access token enforcement + hardened headers
  const secured = createSecurityMiddleware({
    getAccessToken: () => "saathi_secret_token_xyz",
    requireHttps: () => true,
  });

  const missingToken = await invoke(secured, { headers: { host: "api.example.com", "x-forwarded-proto": "https" } });
  assert.equal(missingToken.nextCalled, false);
  assert.equal(missingToken.statusCode, 401);
  assert.equal(missingToken.responseHeaders["X-Content-Type-Options"], "nosniff");

  const cleartextRemote = await invoke(secured, {
    secure: false,
    headers: { host: "api.example.com", "x-forwarded-proto": "http", "x-saathi-client-token": "saathi_secret_token_xyz" },
  });
  assert.equal(cleartextRemote.nextCalled, false);
  assert.equal(cleartextRemote.statusCode, 426);

  const validToken = await invoke(secured, {
    secure: false,
    headers: { host: "api.example.com", "x-forwarded-proto": "https", "x-saathi-client-token": "saathi_secret_token_xyz" },
  });
  assert.equal(validToken.nextCalled, true);

  // 2. Per-IP sliding-window rate limiter blocks excessive requests with 429 + Retry-After
  const limiter = createRateLimiter({ windowMs: 60_000, maxRequests: 2 });
  assert.equal((await invoke(limiter)).nextCalled, true);
  assert.equal((await invoke(limiter)).nextCalled, true);
  const blocked = await invoke(limiter);
  assert.equal(blocked.nextCalled, false);
  assert.equal(blocked.statusCode, 429);
  assert.ok(Number(blocked.responseHeaders["Retry-After"]) >= 1);

  // 3. Payload validation rejects empty/oversized inputs
  assert.equal(validateChatPayload({ userMessage: "" }).ok, false);
  assert.equal(validateChatPayload({ userMessage: "a".repeat(4001) }).ok, false);
  assert.equal(validateChatPayload({ userMessage: "Ela unnav ra?", history: [] }).ok, true);
  assert.equal(validateMemoryPayload({ prompt: "short" }).ok, false);
  assert.equal(validateMemoryPayload({ prompt: "User shared a long-term hobby preference." }).ok, true);
});

async function startLocalTestServer(app) {
  const server = await new Promise((resolve, reject) => {
    const s = app.listen(0, "127.0.0.1");
    s.once("listening", () => resolve(s));
    s.once("error", reject);
  });
  server.keepAliveTimeout = 1000;
  const addr = server.address();
  const baseUrl = `http://127.0.0.1:${addr.port}`;
  return {
    baseUrl,
    async close() {
      server.closeIdleConnections?.();
      server.closeAllConnections?.();
      await new Promise((resolve) => server.close(() => resolve()));
    },
  };
}

function fetchWithTimeout(url, options = {}, timeoutMs = 5000) {
  return fetch(url, {
    ...options,
    signal: AbortSignal.timeout(timeoutMs),
  });
}

test("Public voice config and authenticated voice connection test never expose ELEVENLABS_API_KEY or raw Male/Female Voice IDs", async () => {
  const cfgPath = makeTempConfigPath();

  const secretApiKey = "sk_live_super_secret_eleven_key_999";
  const secretFemaleId = "SECRET_FEMALE_VOICE_ID_777";
  const secretMaleId = "SECRET_MALE_VOICE_ID_888";

  const mockVoiceService = createVoiceService({
    env: {
      ELEVENLABS_API_KEY: secretApiKey,
      ELEVENLABS_FEMALE_VOICE_ID: secretFemaleId,
      ELEVENLABS_MALE_VOICE_ID: secretMaleId,
    },
    configPath: cfgPath,
    fetchImpl: async (url, init) => {
      assert.equal(init.headers["xi-api-key"], secretApiKey);
      if (url.endsWith("/v1/models")) {
        return new Response(JSON.stringify([{ model_id: "eleven_v4_turbo" }, { model_id: "eleven_multilingual_v2" }]), { status: 200 });
      }
      if (url.includes(`/v1/voices/${secretFemaleId}`) || url.includes(`/v1/voices/${secretMaleId}`)) {
        return new Response(JSON.stringify({ voice_id: "ok", name: "Verified Indian Voice" }), { status: 200 });
      }
      if (url.includes("/v1/text-to-speech/")) {
        const audio = new Uint8Array([0x49, 0x44, 0x33, 0x04, 0x10, 0x20, 0x30, 0x40]);
        return new Response(new ReadableStream({
          start(controller) {
            controller.enqueue(audio);
            controller.close();
          },
        }), { status: 200 });
      }
      if (url.endsWith("/v1/speech-to-text")) {
        return new Response(JSON.stringify({ text: "Ela unnav ra?", language_code: "te" }), { status: 200 });
      }
      return new Response("Not found", { status: 404 });
    },
  });

  try {
    // 1. Authenticated ElevenLabs check succeeds with real model list
    const auth = await mockVoiceService.checkElevenLabsAuth({ forceRefresh: true });
    assert.equal(auth.configured, true);
    assert.equal(auth.authenticated, true);
    assert.ok(auth.models.includes("eleven_v4_turbo"));

    // 2. Public voice configuration strips raw Voice IDs while preserving configured status
    const publicVoices = await mockVoiceService.getPublicConfiguredVoices();
    const publicVoicesJson = JSON.stringify(publicVoices);
    assert.equal(publicVoices.voices.length, 2);
    assert.equal(publicVoices.voices[0].configured, true);
    assert.equal(publicVoices.voices[1].configured, true);
    assert.equal(publicVoices.voices[0].voiceId, undefined);
    assert.equal(publicVoices.voices[1].voiceId, undefined);
    assert.ok(!publicVoicesJson.includes(secretApiKey));
    assert.ok(!publicVoicesJson.includes(secretFemaleId));
    assert.ok(!publicVoicesJson.includes(secretMaleId));

    // 3. TTS returns voiceSlot for safe response headers
    const synthRes = await mockVoiceService.synthesizeSpeech({
      text: "Ela unnav ra?",
      voiceSlot: "male",
      languageCode: "te",
    });
    assert.equal(synthRes.ok, true);
    assert.equal(synthRes.voiceSlot, "male");
    assert.equal(synthRes.languageCode, "te");

    // 4. Authenticated voice connection test verifies both Male & Female slots across te/hi/en with zero secret leakage
    for (const [slot, lang] of [["female", "te"], ["male", "hi"], ["female", "en"]]) {
      const testRes = await mockVoiceService.testVoiceConnection({
        voiceSlot: slot,
        languageCode: lang,
        synthesizeSample: true,
      });
      const testText = JSON.stringify(testRes);
      assert.equal(testRes.ok, true);
      assert.equal(testRes.authenticated, true);
      assert.equal(testRes.voiceSlot, slot);
      assert.equal(testRes.languageCode, lang);
      assert.ok(testRes.audioBytes > 0);
      assert.deepEqual(testRes.voicesVerified, { female: true, male: true });
      assert.ok(!testText.includes(secretApiKey));
      assert.ok(!testText.includes(secretFemaleId));
      assert.ok(!testText.includes(secretMaleId));
    }

    // 5. Verify live local Express HTTP endpoints, headers, voice test, and Multer 2.x STT upload end-to-end
    let expressAvailable = false;
    try {
      require.resolve("express");
      require.resolve("multer");
      expressAvailable = true;
    } catch {}

    if (expressAvailable) {
      const { createApp } = require("./server");
      const { createGeminiService } = require("./geminiService");
      const mockGeminiService = createGeminiService({ env: { GEMINI_API_KEY: "test_gemini_secret" } });
      const testApp = createApp({
        voiceService: mockVoiceService,
        geminiService: mockGeminiService,
        verifyRequestSecurity: createSecurityMiddleware({
          getAccessToken: () => "",
          requireHttps: () => true,
        }),
      });
      const local = await startLocalTestServer(testApp);
      try {
        // Health endpoint
        const healthHttp = await fetchWithTimeout(`${local.baseUrl}/health?refresh=true`);
        assert.equal(healthHttp.status, 200);
        const healthText = await healthHttp.text();
        assert.ok(!healthText.includes(secretApiKey) && !healthText.includes(secretFemaleId) && !healthText.includes(secretMaleId));
        const healthJson = JSON.parse(healthText);
        assert.equal(healthJson.elevenLabsAuthenticated, true);
        assert.deepEqual(healthJson.voicesReady, { female: true, male: true });

        // Public voices endpoint
        const voicesHttp = await fetchWithTimeout(`${local.baseUrl}/v1/voices`);
        assert.equal(voicesHttp.status, 200);
        const voicesText = await voicesHttp.text();
        assert.ok(!voicesText.includes(secretApiKey) && !voicesText.includes(secretFemaleId) && !voicesText.includes(secretMaleId));

        // Authenticated voice connection test endpoint
        const voiceTestHttp = await fetchWithTimeout(`${local.baseUrl}/v1/voice/test`, {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ voiceSlot: "male", languageCode: "te", synthesizeSample: true }),
        });
        assert.equal(voiceTestHttp.status, 200);
        const voiceTestText = await voiceTestHttp.text();
        assert.ok(!voiceTestText.includes(secretApiKey) && !voiceTestText.includes(secretFemaleId) && !voiceTestText.includes(secretMaleId));
        const voiceTestJson = JSON.parse(voiceTestText);
        assert.equal(voiceTestJson.ok, true);
        assert.equal(voiceTestJson.authenticated, true);
        assert.ok(voiceTestJson.audioBytes > 0);

        // Streaming TTS endpoint
        const ttsHttp = await fetchWithTimeout(`${local.baseUrl}/v1/tts/stream`, {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ text: "Ela unnav ra?", voiceSlot: "male", languageCode: "te" }),
        });
        assert.equal(ttsHttp.status, 200);
        assert.equal(ttsHttp.headers.get("x-saathi-voice-slot"), "male");
        assert.equal(ttsHttp.headers.get("x-saathi-voice-id"), null);
        const ttsBytes = new Uint8Array(await ttsHttp.arrayBuffer());
        assert.ok(ttsBytes.length > 0);
        const allHeadersText = JSON.stringify(Object.fromEntries(ttsHttp.headers.entries()));
        assert.ok(!allHeadersText.includes(secretApiKey) && !allHeadersText.includes(secretFemaleId) && !allHeadersText.includes(secretMaleId));

        // Multer 2.x multipart audio upload endpoint (/v1/stt)
        const formData = new FormData();
        formData.append("audio", new Blob([new Uint8Array([0x52, 0x49, 0x46, 0x46, 0x24, 0x00, 0x00, 0x00])], { type: "audio/wav" }), "speech.wav");
        formData.append("languageCode", "te");
        const sttHttp = await fetchWithTimeout(`${local.baseUrl}/v1/stt`, {
          method: "POST",
          body: formData,
        });
        assert.equal(sttHttp.status, 200);
        const sttJson = await sttHttp.json();
        assert.equal(sttJson.text, "Ela unnav ra?");
      } finally {
        await local.close();
      }
    }
  } finally {
    if (fs.existsSync(cfgPath)) fs.unlinkSync(cfgPath);
  }
});

test("health check and voice connection test honestly report failure when ElevenLabs API key is rejected (HTTP 401)", async () => {
  const cfgPath = makeTempConfigPath();
  const badService = createVoiceService({
    env: {
      ELEVENLABS_API_KEY: "invalid_key_123456",
      ELEVENLABS_FEMALE_VOICE_ID: "female_id_123456",
      ELEVENLABS_MALE_VOICE_ID: "male_id_123456",
    },
    configPath: cfgPath,
    fetchImpl: async () => new Response(JSON.stringify({ detail: { message: "Invalid API key" } }), { status: 401 }),
  });

  try {
    const auth = await badService.checkElevenLabsAuth({ forceRefresh: true });
    assert.equal(auth.configured, true);
    assert.equal(auth.authenticated, false);
    assert.equal(auth.status, 401);

    const connTest = await badService.testVoiceConnection({ voiceSlot: "female", languageCode: "te" });
    assert.equal(connTest.ok, false);
    assert.equal(connTest.authenticated, false);
    assert.equal(connTest.status, 401);
    assert.ok(!JSON.stringify(connTest).includes("invalid_key_123456"));
    assert.ok(!JSON.stringify(connTest).includes("female_id_123456"));

    let expressAvailable = false;
    try {
      require.resolve("express");
      expressAvailable = true;
    } catch {}

    if (expressAvailable) {
      const { createApp } = require("./server");
      const { createGeminiService } = require("./geminiService");
      const testApp = createApp({
        voiceService: badService,
        geminiService: createGeminiService({ env: { GEMINI_API_KEY: "test_gemini_secret" } }),
        verifyRequestSecurity: createSecurityMiddleware({
          getAccessToken: () => "",
          requireHttps: () => true,
        }),
      });
      const local = await startLocalTestServer(testApp);
      try {
        const healthHttp = await fetchWithTimeout(`${local.baseUrl}/health?refresh=true`);
        assert.equal(healthHttp.status, 200);
        const healthText = await healthHttp.text();
        assert.ok(!healthText.includes("invalid_key_123456") && !healthText.includes("female_id_123456"));
        const healthJson = JSON.parse(healthText);
        assert.equal(healthJson.elevenLabsAuthenticated, false);
        assert.equal(healthJson.elevenV4TurboAvailable, false);

        const voiceTestHttp = await fetchWithTimeout(`${local.baseUrl}/v1/voice/test`, {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ voiceSlot: "female", languageCode: "te" }),
        });
        assert.equal(voiceTestHttp.status, 401);
        const voiceTestText = await voiceTestHttp.text();
        assert.ok(!voiceTestText.includes("invalid_key_123456") && !voiceTestText.includes("female_id_123456"));
      } finally {
        await local.close();
      }
    }
  } finally {
    if (fs.existsSync(cfgPath)) fs.unlinkSync(cfgPath);
  }
});

if (process.env.ELEVENLABS_API_KEY) {
  test("LIVE ELEVENLABS INTEGRATION: tests BOTH configured Male and Female Voice IDs across Telugu, Hindi, and English", async () => {
    const cfgPath = makeTempConfigPath();
    const service = createVoiceService({ configPath: cfgPath });
    const config = await service.getConfiguredVoices();
    const female = config.voices.find((v) => v.slot === "female");
    const male = config.voices.find((v) => v.slot === "male");
    assert.ok(female?.voiceId, "Missing ELEVENLABS_FEMALE_VOICE_ID");
    assert.ok(male?.voiceId, "Missing ELEVENLABS_MALE_VOICE_ID");

    const samples = {
      te: "హేయ్! నేను సాథీ... నువ్వెలా ఉన్నావ్?",
      hi: "अरे! मैं बढ़िया हूँ, तुम बताओ?",
      en: "Hey there! How is your day going?",
    };

    for (const voice of [female, male]) {
      for (const [lang, text] of Object.entries(samples)) {
        const res = await service.synthesizeSpeech({
          text,
          voiceSlot: voice.slot,
          voiceId: voice.voiceId,
          languageCode: lang,
        });
        assert.equal(res.ok, true, `Failed live synthesis for ${voice.slot} in ${lang}: ${res.error}`);
        const bytes = new Uint8Array(await new Response(res.body).arrayBuffer());
        assert.ok(bytes.length > 500, `Expected non-empty MPEG audio for ${voice.slot}/${lang}, got ${bytes.length} bytes`);
      }
    }

    if (fs.existsSync(cfgPath)) fs.unlinkSync(cfgPath);
  });
}

