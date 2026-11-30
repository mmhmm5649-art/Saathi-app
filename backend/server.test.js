const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const http = require("node:http");
const os = require("node:os");
const path = require("node:path");
const { WebSocketServer } = require("ws");

const {
  createVexylTtsProvider,
  parseWavBuffer,
  validatePlayableAudioBuffer,
  stitchWavBuffers,
  splitLongTextIntoChunks,
  SUPPORTED_LANGUAGE_CODES,
  LANGUAGE_CATALOG,
} = require("./vexylTtsProvider");
const { createVoiceService } = require("./voiceService");
const { createSecurityMiddleware } = require("./securityMiddleware");

function makeTempConfigPath() {
  return path.join(os.tmpdir(), `saathi-voice-test-${Date.now()}-${Math.random()}.json`);
}

/**
 * Synthesizes a genuine 16-bit mono PCM RIFF/WAVE audio buffer with a real audible sine wave
 * so tests verify actual playable WAV headers, sample rate, channels, and non-zero PCM payload.
 */
function createTestWavBuffer({ frequencyHz = 440, durationMs = 120, sampleRate = 24000 } = {}) {
  const numChannels = 1;
  const bitsPerSample = 16;
  const bytesPerSample = bitsPerSample / 8;
  const numSamples = Math.max(16, Math.floor((sampleRate * durationMs) / 1000));
  const dataSize = numSamples * numChannels * bytesPerSample;
  const buf = Buffer.alloc(44 + dataSize);

  buf.write("RIFF", 0, 4, "ascii");
  buf.writeUInt32LE(36 + dataSize, 4);
  buf.write("WAVE", 8, 4, "ascii");
  buf.write("fmt ", 12, 4, "ascii");
  buf.writeUInt32LE(16, 16); // PCM fmt chunk size
  buf.writeUInt16LE(1, 20); // PCM format
  buf.writeUInt16LE(numChannels, 22);
  buf.writeUInt32LE(sampleRate, 24);
  buf.writeUInt32LE(sampleRate * numChannels * bytesPerSample, 28); // byteRate
  buf.writeUInt16LE(numChannels * bytesPerSample, 32); // blockAlign
  buf.writeUInt16LE(bitsPerSample, 34);
  buf.write("data", 36, 4, "ascii");
  buf.writeUInt32LE(dataSize, 40);

  const amplitude = 12000;
  for (let i = 0; i < numSamples; i++) {
    const sample = Math.round(amplitude * Math.sin((2 * Math.PI * frequencyHz * i) / sampleRate));
    buf.writeInt16LE(sample, 44 + i * 2);
  }
  return buf;
}

function assertValidPlayableWav(buf, contextLabel = "WAV") {
  assert.ok(Buffer.isBuffer(buf), `${contextLabel}: expected Buffer`);
  assert.ok(buf.length > 44, `${contextLabel}: expected > 44 bytes, got ${buf.length}`);
  assert.equal(buf.toString("ascii", 0, 4), "RIFF", `${contextLabel}: missing RIFF header`);
  assert.equal(buf.toString("ascii", 8, 12), "WAVE", `${contextLabel}: missing WAVE format`);
  const parsed = parseWavBuffer(buf);
  assert.ok(parsed, `${contextLabel}: parseWavBuffer failed`);
  assert.equal(parsed.fmt.audioFormat, 1, `${contextLabel}: expected PCM format`);
  assert.ok(parsed.fmt.sampleRate >= 16000, `${contextLabel}: invalid sampleRate ${parsed.fmt.sampleRate}`);
  assert.ok(parsed.data.length > 0, `${contextLabel}: empty PCM data chunk`);
  // Verify actual non-zero audio waveform bytes exist
  let nonZeroCount = 0;
  for (let i = 0; i < parsed.data.length; i++) {
    if (parsed.data[i] !== 0) nonZeroCount++;
  }
  assert.ok(nonZeroCount > 10, `${contextLabel}: expected non-zero PCM audio samples`);
  return parsed;
}

/**
 * Starts a local deterministic mock vexyl-ai/vexyl-tts server on 127.0.0.1:0
 * supporting BOTH WebSocket synthesis AND Batch REST (/batch/synthesize + /batch/result/:jobId)
 * plus /health. Zero external network calls.
 */
async function startMockVexylServer({
  requiredApiKey = "",
  delayMs = 0,
  rejectWs = false,
  healthStatus = 200,
  batchPollPendingCount = 1,
} = {}) {
  const wsRequests = [];
  const batchRequests = [];
  const jobs = new Map();
  let jobCounter = 0;

  const httpServer = http.createServer(async (req, res) => {
    const providedKey = req.headers["x-api-key"] || "";
    if (requiredApiKey && providedKey !== requiredApiKey) {
      res.writeHead(401, { "Content-Type": "application/json" });
      res.end(JSON.stringify({ error: "Invalid internal VEXYL API key" }));
      return;
    }

    if (req.method === "GET" && req.url === "/health") {
      if (delayMs > 0) await new Promise((r) => setTimeout(r, delayMs));
      res.writeHead(healthStatus, { "Content-Type": "application/json" });
      res.end(
        JSON.stringify(
          healthStatus === 200
            ? { status: "ok", model: "ai4bharat/indic-parler-tts", device: "cpu" }
            : { status: "error", error: "Model worker unhealthy" }
        )
      );
      return;
    }

    if (req.method === "POST" && req.url === "/batch/synthesize") {
      const chunks = [];
      for await (const c of req) chunks.push(c);
      const body = JSON.parse(Buffer.concat(chunks).toString("utf8") || "{}");
      batchRequests.push(body);
      if (delayMs > 0) await new Promise((r) => setTimeout(r, delayMs));
      const jobId = `job_${++jobCounter}`;
      const freq = String(body.description || "").includes("male voice") ? 220 : 440;
      const wav = createTestWavBuffer({ frequencyHz: freq, durationMs: 100 });
      jobs.set(jobId, { wav, pollsRemaining: batchPollPendingCount });
      res.writeHead(200, { "Content-Type": "application/json" });
      res.end(JSON.stringify({ job_id: jobId, status: "queued" }));
      return;
    }

    if (req.method === "GET" && req.url.startsWith("/batch/result/")) {
      const jobId = decodeURIComponent(req.url.slice("/batch/result/".length));
      const job = jobs.get(jobId);
      if (!job) {
        res.writeHead(404, { "Content-Type": "application/json" });
        res.end(JSON.stringify({ error: "Job not found" }));
        return;
      }
      if (job.pollsRemaining > 0) {
        job.pollsRemaining -= 1;
        res.writeHead(202, { "Content-Type": "application/json" });
        res.end(JSON.stringify({ status: "processing" }));
        return;
      }
      if (delayMs > 0) await new Promise((r) => setTimeout(r, delayMs));
      res.writeHead(200, { "Content-Type": "audio/wav" });
      res.end(job.wav);
      return;
    }

    res.writeHead(404, { "Content-Type": "application/json" });
    res.end(JSON.stringify({ error: "Not found" }));
  });

  const wss = new WebSocketServer({ noServer: true });
  httpServer.on("upgrade", (req, socket, head) => {
    if (rejectWs) {
      socket.write("HTTP/1.1 404 Not Found\r\n\r\n");
      socket.destroy();
      return;
    }
    const providedKey = req.headers["x-api-key"] || "";
    if (requiredApiKey && providedKey !== requiredApiKey) {
      socket.write("HTTP/1.1 401 Unauthorized\r\n\r\n");
      socket.destroy();
      return;
    }
    wss.handleUpgrade(req, socket, head, (ws) => {
      wss.emit("connection", ws, req);
    });
  });

  wss.on("connection", (ws) => {
    ws.on("message", async (raw) => {
      let msg;
      try {
        msg = JSON.parse(raw.toString("utf8"));
      } catch {
        return;
      }
      if (msg.type === "synthesize") {
        wsRequests.push(msg);
        if (delayMs > 0) {
          await new Promise((r) => setTimeout(r, delayMs));
        }
        if (ws.readyState !== ws.OPEN) return;
        const freq = String(msg.description || "").includes("male voice") ? 220 : 440;
        const wav = createTestWavBuffer({ frequencyHz: freq, durationMs: 120 });
        ws.send(
          JSON.stringify({
            type: "audio",
            request_id: msg.request_id,
            audio_b64: wav.toString("base64"),
            final: true,
          })
        );
      }
    });
  });

  await new Promise((resolve, reject) => {
    httpServer.listen(0, "127.0.0.1");
    httpServer.once("listening", resolve);
    httpServer.once("error", reject);
  });

  const addr = httpServer.address();
  const baseUrl = `http://127.0.0.1:${addr.port}`;

  return {
    baseUrl,
    wsRequests,
    batchRequests,
    async close() {
      for (const client of wss.clients) {
        try {
          client.terminate();
        } catch {}
      }
      await new Promise((resolve) => wss.close(() => resolve()));
      httpServer.closeIdleConnections?.();
      httpServer.closeAllConnections?.();
      await new Promise((resolve) => httpServer.close(() => resolve()));
    },
  };
}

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

test("Telugu female (Lalitha) and Telugu male (Prakash) synthesis convert Roman Telugu and return valid WAV PCM audio", async () => {
  const cfgPath = makeTempConfigPath();
  const vexyl = await startMockVexylServer();
  try {
    const service = createVoiceService({
      env: { VEXYL_TTS_URL: vexyl.baseUrl, VEXYL_TTS_MODE: "ws" },
      configPath: cfgPath,
    });

    // 1. Telugu Female (Lalitha)
    const femaleRes = await service.synthesizeSpeech({
      text: "Arey, ela unnav ra? Nenu baane unna ra 😂",
      voiceSlot: "female",
      languageCode: "te",
      speed: 1.0,
      expressive: true,
    });
    assert.equal(femaleRes.ok, true);
    assert.equal(femaleRes.provider, "vexyl-tts");
    assert.equal(femaleRes.modelUsed, "indic-parler-tts");
    assert.equal(femaleRes.speaker, "Lalitha");
    assert.equal(femaleRes.voiceSlot, "female");
    assert.equal(femaleRes.languageCode, "te");
    assert.equal(femaleRes.contentType, "audio/wav");

    const femaleBytes = Buffer.from(await new Response(femaleRes.body).arrayBuffer());
    assertValidPlayableWav(femaleBytes, "Telugu Female (Lalitha)");

    // 2. Telugu Male (Prakash)
    const maleRes = await service.synthesizeSpeech({
      text: "హేయ్! నేను సాథీ, ఈరోజు ఏం చేస్తున్నావ్?",
      voiceSlot: "male",
      languageCode: "te",
      speed: 1.0,
      expressive: true,
    });
    assert.equal(maleRes.ok, true);
    assert.equal(maleRes.speaker, "Prakash");
    assert.equal(maleRes.voiceSlot, "male");
    assert.equal(maleRes.languageCode, "te");

    const maleBytes = Buffer.from(await new Response(maleRes.body).arrayBuffer());
    assertValidPlayableWav(maleBytes, "Telugu Male (Prakash)");

    assert.equal(vexyl.wsRequests.length, 2);
    assert.equal(vexyl.wsRequests[0].lang, "te-IN");
    assert.ok(vexyl.wsRequests[0].description.includes("Lalitha"));
    assert.ok(vexyl.wsRequests[0].description.includes("female voice"));
    assert.ok(vexyl.wsRequests[0].text.includes("అరే"), "Roman Telugu 'Arey' converted to spoken Telugu Unicode");
    assert.ok(vexyl.wsRequests[0].text.includes("ఎలా ఉన్నావ్ రా"), "Roman Telugu phrase converted to spoken Telugu");
    assert.ok(!vexyl.wsRequests[0].text.includes("😂"), "Emojis stripped before TTS");

    assert.equal(vexyl.wsRequests[1].lang, "te-IN");
    assert.ok(vexyl.wsRequests[1].description.includes("Prakash"));
    assert.ok(vexyl.wsRequests[1].description.includes("male voice"));
  } finally {
    await vexyl.close();
    if (fs.existsSync(cfgPath)) fs.unlinkSync(cfgPath);
  }
});

test("Hindi, Tamil, English, and all 11 requested Indian/English languages synthesize valid WAV audio with verified speakers", async () => {
  const cfgPath = makeTempConfigPath();
  const vexyl = await startMockVexylServer();
  try {
    const service = createVoiceService({
      env: { VEXYL_TTS_URL: vexyl.baseUrl, VEXYL_TTS_MODE: "ws" },
      configPath: cfgPath,
    });

    const expectedLanguages = ["te", "hi", "ta", "ml", "kn", "bn", "pa", "mr", "gu", "bho", "en"];
    assert.deepEqual([...SUPPORTED_LANGUAGE_CODES], expectedLanguages);

    const sampleUtterances = [
      { lang: "te", vexylLang: "te-IN", female: "Lalitha", male: "Prakash", text: "నమస్కారం! ఎలా ఉన్నావ్?" },
      { lang: "hi", vexylLang: "hi-IN", female: "Divya", male: "Rohit", text: "नमस्ते! आज का दिन कैसा चल रहा है?" },
      { lang: "ta", vexylLang: "ta-IN", female: "Jaya", male: "Rohit", text: "வணக்கம்! நீங்கள் எப்படி இருக்கிறீர்கள்?" },
      { lang: "ml", vexylLang: "ml-IN", female: "Anjali", male: "Harish", text: "നമസ്കാരം! സുഖമാണോ?" },
      { lang: "kn", vexylLang: "kn-IN", female: "Anu", male: "Suresh", text: "ನಮಸ್ಕಾರ! ಹೇಗಿದ್ದೀರಾ?" },
      { lang: "bn", vexylLang: "bn-IN", female: "Aditi", male: "Arjun", text: "নমস্কার! কেমন আছেন?" },
      { lang: "pa", vexylLang: "pa-IN", female: "Divjot", male: "Gurpreet", text: "ਸਤ ਸ੍ਰੀ ਅਕਾਲ! ਤੁਸੀਂ ਕਿਵੇਂ ਹੋ?" },
      { lang: "mr", vexylLang: "mr-IN", female: "Sunita", male: "Sanjay", text: "नमस्कार! तुम्ही कसे आहात?" },
      { lang: "gu", vexylLang: "gu-IN", female: "Neha", male: "Yash", text: "નમસ્તે! કેમ છો?" },
      { lang: "bho", vexylLang: "hi-IN", female: "Divya", male: "Rohit", text: "प्रणाम! का हाल बा?" },
      { lang: "en", vexylLang: "en-IN", female: "Mary", male: "Thoma", text: "Hey! *Tell me*, how is your day going?" },
    ];

    for (const item of sampleUtterances) {
      for (const slot of ["female", "male"]) {
        const expectedSpeaker = slot === "female" ? item.female : item.male;
        const res = await service.synthesizeSpeech({
          text: item.text,
          voiceSlot: slot,
          languageCode: item.lang,
          speed: 1.0,
          expressive: true,
        });
        assert.equal(res.ok, true, `Failed synthesis for ${item.lang}/${slot}: ${res.error}`);
        assert.equal(res.speaker, expectedSpeaker, `Unexpected speaker for ${item.lang}/${slot}`);
        assert.equal(res.vexylLang, item.vexylLang);
        assert.equal(res.contentType, "audio/wav");

        const wavBytes = Buffer.from(await new Response(res.body).arrayBuffer());
        assertValidPlayableWav(wavBytes, `${item.lang}/${slot} (${expectedSpeaker})`);
      }
    }

    assert.equal(vexyl.wsRequests.length, 22);
    // Verify Markdown stripped on English text
    const englishReq = vexyl.wsRequests.find((r) => r.lang === "en-IN");
    assert.ok(englishReq && !englishReq.text.includes("*"), "Markdown asterisks stripped before TTS");

    // Verify library filter returns verified speakers across all 11 languages
    const library = await service.fetchIndianVoiceLibrary({});
    assert.equal(library.provider, "vexyl-tts");
    assert.equal(library.model, "ai4bharat/indic-parler-tts");
    assert.ok(library.voices.some((v) => v.speaker === "Lalitha" && v.language === "te"));
    assert.ok(library.voices.some((v) => v.speaker === "Prakash" && v.language === "te"));
    assert.ok(library.voices.some((v) => v.speaker === "Divya" && v.language === "hi"));
    assert.ok(library.voices.some((v) => v.speaker === "Jaya" && v.language === "ta"));
    assert.ok(library.voices.some((v) => v.speaker === "Mary" && v.language === "en"));
  } finally {
    await vexyl.close();
    if (fs.existsSync(cfgPath)) fs.unlinkSync(cfgPath);
  }
});

test("Batch REST transport polls 202->200 audio/wav and auto mode falls back from WS to Batch REST cleanly", async () => {
  const cfgPath = makeTempConfigPath();
  const vexyl = await startMockVexylServer({ rejectWs: true, batchPollPendingCount: 1 });
  try {
    // 1. Explicit batch mode
    const batchService = createVoiceService({
      env: { VEXYL_TTS_URL: vexyl.baseUrl, VEXYL_TTS_MODE: "batch" },
      configPath: cfgPath,
      batchPollIntervalMs: 10,
    });

    const res1 = await batchService.synthesizeSpeech({
      text: "Hello from batch REST mode!",
      voiceSlot: "female",
      languageCode: "en",
    });
    assert.equal(res1.ok, true);
    assert.equal(res1.speaker, "Mary");
    const wav1 = Buffer.from(await new Response(res1.body).arrayBuffer());
    assertValidPlayableWav(wav1, "Batch REST explicit");
    assert.equal(vexyl.batchRequests.length, 1);

    // 2. Auto mode falls back to Batch REST when WS upgrade is rejected
    const autoService = createVoiceService({
      env: { VEXYL_TTS_URL: vexyl.baseUrl, VEXYL_TTS_MODE: "auto" },
      configPath: cfgPath,
      batchPollIntervalMs: 10,
    });
    const res2 = await autoService.synthesizeSpeech({
      text: "నమస్కారం! ఆటో ఫాల్‌బ్యాక్ పరీక్ష.",
      voiceSlot: "male",
      languageCode: "te",
    });
    assert.equal(res2.ok, true);
    assert.equal(res2.speaker, "Prakash");
    const wav2 = Buffer.from(await new Response(res2.body).arrayBuffer());
    assertValidPlayableWav(wav2, "Auto WS->Batch fallback");
    assert.equal(vexyl.batchRequests.length, 2);
  } finally {
    await vexyl.close();
    if (fs.existsSync(cfgPath)) fs.unlinkSync(cfgPath);
  }
});

test("Voice preview caches generated WAV audio and long text (>1000 chars) chunks and stitches into one valid continuous WAV", async () => {
  const cfgPath = makeTempConfigPath();
  const vexyl = await startMockVexylServer();
  try {
    const service = createVoiceService({
      env: { VEXYL_TTS_URL: vexyl.baseUrl, VEXYL_TTS_MODE: "ws" },
      configPath: cfgPath,
    });

    // 1. Voice preview + LRU cache verification
    const preview1 = await service.synthesizeSpeech({
      text: "Hey! Nenu SAATHI, baagunnava?",
      voiceSlot: "female",
      languageCode: "te",
      isPreview: true,
    });
    assert.equal(preview1.ok, true);
    assert.equal(preview1.cached, false);
    const previewBytes1 = Buffer.from(await new Response(preview1.body).arrayBuffer());
    assertValidPlayableWav(previewBytes1, "Voice preview first call");
    assert.equal(vexyl.wsRequests.length, 1);

    const preview2 = await service.synthesizeSpeech({
      text: "Hey! Nenu SAATHI, baagunnava?",
      voiceSlot: "female",
      languageCode: "te",
      isPreview: true,
    });
    assert.equal(preview2.ok, true);
    assert.equal(preview2.cached, true);
    const previewBytes2 = Buffer.from(await new Response(preview2.body).arrayBuffer());
    assert.deepEqual(previewBytes2, previewBytes1, "Cached preview WAV bytes must match exactly");
    assert.equal(vexyl.wsRequests.length, 1, "Cached preview must not hit VEXYL-TTS upstream again");

    // 2. Long text (>1000 chars) chunked and stitched into ONE valid continuous WAV file
    const sentence = "SAATHI is your warm multilingual friend who listens patiently and speaks naturally in Telugu, Hindi, Tamil, and English. ";
    const longText = sentence.repeat(10).trim(); // ~1210 chars -> 3 chunks at 450-char limit
    const expectedChunks = splitLongTextIntoChunks(longText, 450);
    assert.ok(expectedChunks.length >= 3, `Expected >= 3 chunks, got ${expectedChunks.length}`);

    const beforeLongCount = vexyl.wsRequests.length;
    const longRes = await service.synthesizeSpeech({
      text: longText,
      voiceSlot: "male",
      languageCode: "en",
    });
    assert.equal(longRes.ok, true);
    assert.equal(longRes.speaker, "Thoma");
    const longWav = Buffer.from(await new Response(longRes.body).arrayBuffer());
    const parsedLong = assertValidPlayableWav(longWav, "Long stitched WAV");
    assert.equal(vexyl.wsRequests.length - beforeLongCount, expectedChunks.length);

    const singleChunkWav = createTestWavBuffer({ frequencyHz: 220, durationMs: 120 });
    const singlePcmLen = parseWavBuffer(singleChunkWav).data.length;
    assert.equal(
      parsedLong.data.length,
      singlePcmLen * expectedChunks.length,
      "Stitched WAV PCM data length must equal exact sum of all chunk PCM payloads"
    );
    assert.equal(longWav.readUInt32LE(4), longWav.length - 8, "RIFF header chunk size must match stitched file size - 8");

    // Direct stitchWavBuffers sanity check
    const directStitched = stitchWavBuffers([singleChunkWav, singleChunkWav]);
    assert.equal(parseWavBuffer(directStitched).data.length, singlePcmLen * 2);
  } finally {
    await vexyl.close();
    if (fs.existsSync(cfgPath)) fs.unlinkSync(cfgPath);
  }
});

test("Rejects empty text, invalid voice, invalid slot, and unsupported languages with HTTP 400 cleanly", async () => {
  const cfgPath = makeTempConfigPath();
  const vexyl = await startMockVexylServer();
  try {
    const service = createVoiceService({
      env: { VEXYL_TTS_URL: vexyl.baseUrl, VEXYL_TTS_MODE: "ws" },
      configPath: cfgPath,
    });

    // 1. Empty text
    const emptyRes = await service.synthesizeSpeech({ text: "   ", voiceSlot: "female", languageCode: "te" });
    assert.equal(emptyRes.ok, false);
    assert.equal(emptyRes.status, 400);

    // 2. Emoji/markdown-only text that normalizes to empty
    const emojiOnly = await service.synthesizeSpeech({ text: "😂 ** [laughs]", voiceSlot: "female", languageCode: "te" });
    assert.equal(emojiOnly.ok, false);
    assert.equal(emojiOnly.status, 400);

    // 3. Invalid voice / fabricated speaker name
    const badVoice = await service.synthesizeSpeech({
      text: "Hello",
      voiceSlot: "female",
      voiceId: "nonexistent_fake_speaker_xyz",
      languageCode: "en",
    });
    assert.equal(badVoice.ok, false);
    assert.equal(badVoice.status, 400);
    assert.ok(badVoice.error.toLowerCase().includes("invalid voice"));

    // 4. Invalid voice slot
    const badSlot = await service.synthesizeSpeech({
      text: "Hello",
      voiceSlot: "robot",
      languageCode: "en",
    });
    assert.equal(badSlot.ok, false);
    assert.equal(badSlot.status, 400);

    // 5. Unsupported language (French, German)
    for (const badLang of ["fr", "de-DE", "ja"]) {
      const unsupported = await service.synthesizeSpeech({
        text: "Bonjour",
        voiceSlot: "female",
        languageCode: badLang,
      });
      assert.equal(unsupported.ok, false);
      assert.equal(unsupported.status, 400);
      assert.ok(unsupported.error.includes("Unsupported language"));
      assert.ok(unsupported.error.includes("te"));
    }

    // Confirm zero upstream calls were fired for invalid requests
    assert.equal(vexyl.wsRequests.length, 0);
  } finally {
    await vexyl.close();
    if (fs.existsSync(cfgPath)) fs.unlinkSync(cfgPath);
  }
});

test("Handles network timeout (HTTP 504) and client interruption/cancellation (HTTP 499) without hanging", async () => {
  const cfgPath = makeTempConfigPath();
  const slowVexyl = await startMockVexylServer({ delayMs: 400 });
  try {
    // 1. Timeout returns HTTP 504 quickly
    const timeoutService = createVoiceService({
      env: { VEXYL_TTS_URL: slowVexyl.baseUrl, VEXYL_TTS_MODE: "ws" },
      configPath: cfgPath,
      ttsTimeoutMs: 90,
    });
    const t0 = Date.now();
    const timedOut = await timeoutService.synthesizeSpeech({
      text: "Timeout test phrase",
      voiceSlot: "male",
      languageCode: "en",
    });
    const elapsed = Date.now() - t0;
    assert.equal(timedOut.ok, false);
    assert.equal(timedOut.status, 504);
    assert.ok(elapsed < 1000, `Timeout should finish promptly, took ${elapsed}ms`);

    // 2. Client interruption aborts cleanly with HTTP 499
    const interruptService = createVoiceService({
      env: { VEXYL_TTS_URL: slowVexyl.baseUrl, VEXYL_TTS_MODE: "ws" },
      configPath: cfgPath,
      ttsTimeoutMs: 2000,
    });
    const ac = new AbortController();
    setTimeout(() => ac.abort(), 30);
    const aborted = await interruptService.synthesizeSpeech({
      text: "User interrupted playback",
      voiceSlot: "female",
      languageCode: "te",
      signal: ac.signal,
    });
    assert.equal(aborted.ok, false);
    assert.equal(aborted.status, 499);
  } finally {
    await slowVexyl.close();
    if (fs.existsSync(cfgPath)) fs.unlinkSync(cfgPath);
  }
});

test("Concurrent requests coalesce identical in-flight calls and run distinct multilingual requests cleanly in parallel", async () => {
  const cfgPath = makeTempConfigPath();
  const vexyl = await startMockVexylServer({ delayMs: 45 });
  try {
    const service = createVoiceService({
      env: { VEXYL_TTS_URL: vexyl.baseUrl, VEXYL_TTS_MODE: "ws" },
      configPath: cfgPath,
    });

    // 1. Three identical concurrent requests -> coalesced into 1 upstream VEXYL-TTS call
    const identicalResults = await Promise.all([
      service.synthesizeSpeech({ text: "Ela unnav ra?", voiceSlot: "female", languageCode: "te" }),
      service.synthesizeSpeech({ text: "Ela unnav ra?", voiceSlot: "female", languageCode: "te" }),
      service.synthesizeSpeech({ text: "Ela unnav ra?", voiceSlot: "female", languageCode: "te" }),
    ]);
    for (const r of identicalResults) {
      assert.equal(r.ok, true);
      assert.equal(r.speaker, "Lalitha");
      const wav = Buffer.from(await new Response(r.body).arrayBuffer());
      assertValidPlayableWav(wav, "Coalesced concurrent request");
    }
    assert.equal(vexyl.wsRequests.length, 1, "Identical concurrent requests must coalesce to 1 upstream call");

    // 2. Four distinct parallel requests (Telugu Male, Hindi Female, Tamil Female, English Male)
    const distinctResults = await Promise.all([
      service.synthesizeSpeech({ text: "Nenu baagunna!", voiceSlot: "male", languageCode: "te" }),
      service.synthesizeSpeech({ text: "मैं बिल्कुल ठीक हूँ!", voiceSlot: "female", languageCode: "hi" }),
      service.synthesizeSpeech({ text: "வணக்கம் நண்பரே!", voiceSlot: "female", languageCode: "ta" }),
      service.synthesizeSpeech({ text: "Good evening friend!", voiceSlot: "male", languageCode: "en" }),
    ]);
    assert.deepEqual(
      distinctResults.map((r) => [r.ok, r.speaker, r.languageCode]),
      [
        [true, "Prakash", "te"],
        [true, "Divya", "hi"],
        [true, "Jaya", "ta"],
        [true, "Thoma", "en"],
      ]
    );
    for (const r of distinctResults) {
      const wav = Buffer.from(await new Response(r.body).arrayBuffer());
      assertValidPlayableWav(wav, `Distinct concurrent ${r.languageCode}/${r.speaker}`);
    }
    assert.equal(vexyl.wsRequests.length, 5);
  } finally {
    await vexyl.close();
    if (fs.existsSync(cfgPath)) fs.unlinkSync(cfgPath);
  }
});

test("Unavailable or unconfigured VEXYL-TTS returns HTTP 503 with zero paid fallback while Gemini chat keeps working", async () => {
  const cfgPath = makeTempConfigPath();
  const { createApp } = require("./server");
  const { createGeminiService } = require("./geminiService");

  let externalFetchAttempted = false;
  const unconfiguredVoice = createVoiceService({
    env: {}, // VEXYL_TTS_URL intentionally omitted
    configPath: cfgPath,
    fetchImpl: async () => {
      externalFetchAttempted = true;
      throw new Error("Should never call any commercial TTS API when VEXYL_TTS_URL is missing");
    },
  });

  const mockGemini = createGeminiService({
    env: { GEMINI_API_KEY: "test_gemini_key" },
    fetchImpl: async () =>
      new Response(
        'data: {"candidates":[{"content":{"parts":[{"text":"Text chat still works!"}]}}]}\n\n',
        { status: 200, headers: { "content-type": "text/event-stream" } }
      ),
  });

  const app = createApp({
    voiceService: unconfiguredVoice,
    geminiService: mockGemini,
    verifyRequestSecurity: createSecurityMiddleware({ getAccessToken: () => "", requireHttps: () => true }),
  });

  const local = await startLocalTestServer(app);
  try {
    // 1. /health reports ttsConfigured=false, ttsReachable=false, geminiConfigured=true
    const healthRes = await fetchWithTimeout(`${local.baseUrl}/health?refresh=true`);
    assert.equal(healthRes.status, 200);
    const healthJson = await healthRes.json();
    assert.equal(healthJson.geminiConfigured, true);
    assert.equal(healthJson.ttsProvider, "vexyl-tts");
    assert.equal(healthJson.ttsConfigured, false);
    assert.equal(healthJson.ttsReachable, false);

    // 2. /v1/tts/stream returns HTTP 503 with clear error and zero external calls
    const ttsRes = await fetchWithTimeout(`${local.baseUrl}/v1/tts/stream`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ text: "Hello", voiceSlot: "female", languageCode: "en" }),
    });
    assert.equal(ttsRes.status, 503);
    const ttsJson = await ttsRes.json();
    assert.ok(ttsJson.error.includes("VEXYL_TTS_URL"));
    assert.equal(externalFetchAttempted, false, "Must NEVER silently fall back to ElevenLabs or any paid API");

    // 3. Gemini text chat still succeeds even while TTS is unavailable
    const chatRes = await fetchWithTimeout(`${local.baseUrl}/v1/chat/stream`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ userMessage: "Hi Saathi", history: [] }),
    });
    assert.equal(chatRes.status, 200);
    const sseBody = await chatRes.text();
    assert.ok(sseBody.includes("Text chat still works!"));
  } finally {
    await local.close();
    if (fs.existsSync(cfgPath)) fs.unlinkSync(cfgPath);
  }
});

test("End-to-end Express server never exposes internal VEXYL_TTS_URL or VEXYL_TTS_API_KEY and validates Multer 2.x STT & 401 handling", async () => {
  const cfgPath = makeTempConfigPath();
  const internalToken = "internal_vexyl_secret_token_999";
  const vexyl = await startMockVexylServer({ requiredApiKey: internalToken });

  // Local mock optional self-hosted STT server for Multer 2.x multipart test
  const sttServer = http.createServer(async (req, res) => {
    if (req.method === "POST" && req.url === "/transcribe") {
      for await (const _chunk of req) {
        // consume multipart body
      }
      res.writeHead(200, { "Content-Type": "application/json" });
      res.end(JSON.stringify({ text: "Ela unnav ra?", modelUsed: "vexyl-stt", languageCode: "te" }));
      return;
    }
    res.writeHead(404);
    res.end();
  });
  await new Promise((resolve) => sttServer.listen(0, "127.0.0.1", resolve));
  const sttUrl = `http://127.0.0.1:${sttServer.address().port}`;

  const { createApp } = require("./server");
  const { createGeminiService } = require("./geminiService");

  const voiceService = createVoiceService({
    env: {
      VEXYL_TTS_URL: vexyl.baseUrl,
      VEXYL_TTS_API_KEY: internalToken,
      VEXYL_TTS_MODE: "ws",
      VEXYL_STT_URL: sttUrl,
    },
    configPath: cfgPath,
  });

  const app = createApp({
    voiceService,
    geminiService: createGeminiService({ env: { GEMINI_API_KEY: "test_gemini_secret" } }),
    verifyRequestSecurity: createSecurityMiddleware({ getAccessToken: () => "", requireHttps: () => true }),
  });

  const local = await startLocalTestServer(app);
  try {
    const assertNoSecrets = (text, label) => {
      assert.ok(!text.includes(internalToken), `${label}: leaked VEXYL_TTS_API_KEY`);
      assert.ok(!text.includes(vexyl.baseUrl), `${label}: leaked internal VEXYL_TTS_URL`);
      assert.ok(!text.includes(sttUrl), `${label}: leaked internal VEXYL_STT_URL`);
    };

    // 1. /health
    const healthHttp = await fetchWithTimeout(`${local.baseUrl}/health?refresh=true`);
    assert.equal(healthHttp.status, 200);
    const healthText = await healthHttp.text();
    assertNoSecrets(healthText, "/health");
    const healthJson = JSON.parse(healthText);
    assert.equal(healthJson.ttsProvider, "vexyl-tts");
    assert.equal(healthJson.ttsModel, "indic-parler-tts");
    assert.equal(healthJson.ttsConfigured, true);
    assert.equal(healthJson.ttsReachable, true);
    assert.deepEqual(healthJson.voicesReady, { female: true, male: true });
    assert.equal(healthJson.supportedLanguages.length, 11);

    // 2. /v1/voices & /v1/voices/library
    const voicesHttp = await fetchWithTimeout(`${local.baseUrl}/v1/voices?lang=te`);
    assert.equal(voicesHttp.status, 200);
    const voicesText = await voicesHttp.text();
    assertNoSecrets(voicesText, "/v1/voices");
    const voicesJson = JSON.parse(voicesText);
    assert.equal(voicesJson.voices.find((v) => v.slot === "female").speaker, "Lalitha");
    assert.equal(voicesJson.voices.find((v) => v.slot === "male").speaker, "Prakash");

    const libHttp = await fetchWithTimeout(`${local.baseUrl}/v1/voices/library?lang=te`);
    assert.equal(libHttp.status, 200);
    const libJson = await libHttp.json();
    assert.ok(libJson.voices.some((v) => v.speaker === "Lalitha"));
    assert.ok(libJson.voices.some((v) => v.speaker === "Prakash"));

    // 3. /v1/voice/test (Male Telugu & Female Hindi)
    for (const [slot, lang, expectedSpeaker] of [
      ["male", "te", "Prakash"],
      ["female", "hi", "Divya"],
      ["female", "ta", "Jaya"],
      ["male", "en", "Thoma"],
    ]) {
      const vtHttp = await fetchWithTimeout(`${local.baseUrl}/v1/voice/test`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ voiceSlot: slot, languageCode: lang, synthesizeSample: true }),
      });
      assert.equal(vtHttp.status, 200);
      const vtText = await vtHttp.text();
      assertNoSecrets(vtText, `/v1/voice/test (${slot}/${lang})`);
      const vtJson = JSON.parse(vtText);
      assert.equal(vtJson.ok, true);
      assert.equal(vtJson.reachable, true);
      assert.equal(vtJson.speaker, expectedSpeaker);
      assert.ok(vtJson.audioBytes > 44);
    }

    // 4. /v1/tts/stream returns real RIFF/WAVE audio + safe headers
    const ttsHttp = await fetchWithTimeout(`${local.baseUrl}/v1/tts/stream`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ text: "Ela unnav ra?", voiceSlot: "male", languageCode: "te" }),
    });
    assert.equal(ttsHttp.status, 200);
    assert.equal(ttsHttp.headers.get("content-type"), "audio/wav");
    assert.equal(ttsHttp.headers.get("x-saathi-tts-provider"), "vexyl-tts");
    assert.equal(ttsHttp.headers.get("x-saathi-model-used"), "indic-parler-tts");
    assert.equal(ttsHttp.headers.get("x-saathi-voice-slot"), "male");
    assert.equal(ttsHttp.headers.get("x-saathi-speaker"), "Prakash");
    assert.equal(ttsHttp.headers.get("x-saathi-language"), "te");
    assertNoSecrets(JSON.stringify(Object.fromEntries(ttsHttp.headers.entries())), "/v1/tts/stream headers");
    const ttsBytes = Buffer.from(await ttsHttp.arrayBuffer());
    assertValidPlayableWav(ttsBytes, "HTTP /v1/tts/stream");

    // 5. /v1/tts/stream rejects unsupported language with HTTP 400
    const badLangHttp = await fetchWithTimeout(`${local.baseUrl}/v1/tts/stream`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ text: "Bonjour", voiceSlot: "female", languageCode: "fr" }),
    });
    assert.equal(badLangHttp.status, 400);

    // 6. Multer 2.x multipart audio upload endpoint (/v1/stt)
    const formData = new FormData();
    formData.append("audio", new Blob([createTestWavBuffer({ durationMs: 50 })], { type: "audio/wav" }), "speech.wav");
    formData.append("languageCode", "te");
    const sttHttp = await fetchWithTimeout(`${local.baseUrl}/v1/stt`, {
      method: "POST",
      body: formData,
    });
    assert.equal(sttHttp.status, 200);
    const sttJson = await sttHttp.json();
    assert.equal(sttJson.text, "Ela unnav ra?");

    // 7. Honest HTTP 401 reporting when internal VEXYL_TTS_API_KEY is wrong
    const badTokenService = createVoiceService({
      env: { VEXYL_TTS_URL: vexyl.baseUrl, VEXYL_TTS_API_KEY: "wrong_internal_token", VEXYL_TTS_MODE: "ws" },
      configPath: cfgPath,
    });
    const badHealth = await badTokenService.checkTtsHealth({ forceRefresh: true });
    assert.equal(badHealth.configured, true);
    assert.equal(badHealth.reachable, false);
    assert.equal(badHealth.status, 401);
    const badTest = await badTokenService.testVoiceConnection({ voiceSlot: "female", languageCode: "te" });
    assert.equal(badTest.ok, false);
    assert.equal(badTest.status, 401);
    assert.ok(!JSON.stringify(badTest).includes("wrong_internal_token"));
    assert.ok(!JSON.stringify(badTest).includes(vexyl.baseUrl));
  } finally {
    await local.close();
    await vexyl.close();
    sttServer.closeIdleConnections?.();
    sttServer.closeAllConnections?.();
    await new Promise((resolve) => sttServer.close(() => resolve()));
    if (fs.existsSync(cfgPath)) fs.unlinkSync(cfgPath);
  }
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
        return new Response("Overloaded", { status: 503 });
      }
      const ssePayload = [
        'data: {"candidates":[{"content":{"parts":[{"text":"Nenu baane unna ra! "}]}}]}\n\n',
        'data: {"candidates":[{"content":{"parts":[{"text":"Nuvvu cheppu, em chestunnav?"}]}}]}\n\n',
      ].join("");
      return new Response(
        new ReadableStream({
          start(controller) {
            controller.enqueue(new TextEncoder().encode(ssePayload));
            controller.close();
          },
        }),
        { status: 200, headers: { "content-type": "text/event-stream" } }
      );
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
});

test("geminiService handles client cancellation and structured JSON memory extraction", async () => {
  const { createGeminiService } = require("./geminiService");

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

  const memService = createGeminiService({
    env: { GEMINI_API_KEY: "test_server_gemini_key" },
    fetchImpl: async () =>
      new Response(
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

  const limiter = createRateLimiter({ windowMs: 60_000, maxRequests: 2 });
  assert.equal((await invoke(limiter)).nextCalled, true);
  assert.equal((await invoke(limiter)).nextCalled, true);
  const blocked = await invoke(limiter);
  assert.equal(blocked.nextCalled, false);
  assert.equal(blocked.statusCode, 429);
  assert.ok(Number(blocked.responseHeaders["Retry-After"]) >= 1);

  assert.equal(validateChatPayload({ userMessage: "" }).ok, false);
  assert.equal(validateChatPayload({ userMessage: "a".repeat(4001) }).ok, false);
  assert.equal(validateChatPayload({ userMessage: "Ela unnav ra?", history: [] }).ok, true);
  assert.equal(validateMemoryPayload({ prompt: "short" }).ok, false);
  assert.equal(validateMemoryPayload({ prompt: "User shared a long-term hobby preference." }).ok, true);
});

// Optional live test: runs ONLY when a real self-hosted VEXYL_TTS_URL is explicitly configured in the environment.
if (process.env.VEXYL_TTS_URL) {
  test("LIVE SELF-HOSTED VEXYL-TTS INTEGRATION: verifies Telugu, Hindi, Tamil, and English WAV synthesis", async () => {
    const cfgPath = makeTempConfigPath();
    const service = createVoiceService({ configPath: cfgPath });
    const samples = [
      { lang: "te", slot: "female", text: "హేయ్! నేను సాథీ... నువ్వెలా ఉన్నావ్?" },
      { lang: "te", slot: "male", text: "హేయ్! నేను సాథీ, ఈరోజు ఏం చేస్తున్నావ్?" },
      { lang: "hi", slot: "female", text: "अरे! मैं बढ़िया हूँ, तुम बताओ?" },
      { lang: "ta", slot: "female", text: "வணக்கம்! நீங்கள் எப்படி இருக்கிறீர்கள்?" },
      { lang: "en", slot: "male", text: "Hey there! How is your day going?" },
    ];
    for (const s of samples) {
      const res = await service.synthesizeSpeech({ text: s.text, voiceSlot: s.slot, languageCode: s.lang });
      assert.equal(res.ok, true, `Live VEXYL-TTS failed for ${s.lang}/${s.slot}: ${res.error}`);
      const buf = Buffer.from(await new Response(res.body).arrayBuffer());
      assertValidPlayableWav(buf, `Live ${s.lang}/${s.slot}`);
    }
    if (fs.existsSync(cfgPath)) fs.unlinkSync(cfgPath);
  });
}
