const fs = require("node:fs");
const path = require("node:path");
const express = require("express");
const multer = require("multer");
const { createGeminiService } = require("./geminiService");
const { createVoiceService } = require("./voiceService");
const {
  createRateLimiter,
  createSecurityMiddleware,
  validateChatPayload,
  validateMemoryPayload,
} = require("./securityMiddleware");

function loadBackendEnvFile() {
  for (const candidate of [path.join(__dirname, ".env"), path.join(__dirname, "..", ".env")]) {
    try {
      if (!fs.existsSync(candidate)) continue;
      const lines = fs.readFileSync(candidate, "utf8").split(/\r?\n/);
      for (const rawLine of lines) {
        const line = rawLine.trim();
        if (!line || line.startsWith("#")) continue;
        const eqIdx = line.indexOf("=");
        if (eqIdx <= 0) continue;
        const key = line.slice(0, eqIdx).trim();
        const val = line.slice(eqIdx + 1).trim().replace(/^['"]|['"]$/g, "");
        if (key && !(key in process.env)) {
          process.env[key] = val;
        }
      }
    } catch {
      // Ignore unreadable env file and rely on process.env
    }
  }
}

loadBackendEnvFile();

function createApp({
  geminiService = createGeminiService(),
  voiceService = createVoiceService(),
  verifyRequestSecurity = createSecurityMiddleware(),
  chatRateLimit = createRateLimiter({ windowMs: 60_000, maxRequests: 45 }),
  voiceRateLimit = createRateLimiter({ windowMs: 60_000, maxRequests: 60 }),
  configRateLimit = createRateLimiter({ windowMs: 60_000, maxRequests: 30 }),
} = {}) {
  const app = express();
  app.set("trust proxy", 1);
  app.disable("x-powered-by");

  const upload = multer({
    storage: multer.memoryStorage(),
    limits: { fileSize: 15 * 1024 * 1024 },
  });

  app.use(express.json({ limit: "256kb" }));

  app.get("/health", async (req, res) => {
    res.setHeader("X-Content-Type-Options", "nosniff");
    res.setHeader("Cache-Control", "no-store");
    const forceRefresh = String(req.query.refresh || "").toLowerCase() === "true";
    const [config, ttsHealth] = await Promise.all([
      voiceService.getPublicConfiguredVoices(),
      voiceService.checkTtsHealth({ forceRefresh }),
    ]);
    const femaleReady = Boolean(ttsHealth.configured);
    const maleReady = Boolean(ttsHealth.configured);
    res.json({
      ok: true,
      service: "saathi-companion-backend",
      geminiConfigured: Boolean(geminiService.getApiKey()),
      geminiPrimaryModel: geminiService.getPrimaryModel(),
      geminiFallbackModel: geminiService.getFallbackModel(),
      ttsProvider: config.ttsProvider,
      ttsModel: config.ttsModel,
      modelRepo: config.modelRepo,
      ttsLicense: config.license,
      ttsConfigured: ttsHealth.configured,
      ttsReachable: ttsHealth.reachable,
      ttsDevice: ttsHealth.device,
      ttsStatusMessage: ttsHealth.reachable
        ? `Self-hosted VEXYL-TTS ready (${ttsHealth.model})`
        : (ttsHealth.error || "Self-hosted VEXYL-TTS is not reachable"),
      sttModel: config.sttModel,
      voicesReady: { female: femaleReady, male: maleReady },
      supportedLanguages: config.supportedLanguages,
    });
  });

  function createRequestAbortController(req, res) {
    const abortController = new AbortController();
    const onDisconnect = () => {
      if (!res.writableEnded) {
        abortController.abort();
      }
    };
    req.on("aborted", onDisconnect);
    res.on("close", onDisconnect);
    return {
      signal: abortController.signal,
      cleanup() {
        req.off("aborted", onDisconnect);
        res.off("close", onDisconnect);
      },
    };
  }

  // Live self-hosted VEXYL-TTS voice connection test (verifies reachability, Male/Female speakers & real WAV audio)
  async function handleVoiceConnectionTest(req, res) {
    const { signal, cleanup } = createRequestAbortController(req, res);
    try {
      const source = req.method === "GET" ? (req.query || {}) : (req.body || {});
      const voiceSlot = String(source.voiceSlot || "female").toLowerCase() === "male" ? "male" : "female";
      const languageCode = String(source.languageCode || "en").trim().toLowerCase();
      const synthesizeSample = source.synthesizeSample !== false && source.synthesizeSample !== "false";

      const result = await voiceService.testVoiceConnection({
        voiceSlot,
        languageCode,
        synthesizeSample,
        signal,
      });

      if (signal.aborted || res.writableEnded) return;
      if (!result.ok) {
        return res.status(result.status || 502).json(result);
      }
      return res.json(result);
    } catch (err) {
      if (!signal.aborted) {
        console.error("Voice connection test error:", err.message || "unknown error");
      }
      if (!res.headersSent) {
        return res.status(500).json({ ok: false, authenticated: false, error: "Voice connection test failed." });
      }
    } finally {
      cleanup();
    }
  }

  app.get("/v1/health/voice", verifyRequestSecurity, configRateLimit, handleVoiceConnectionTest);
  app.post("/v1/voice/test", verifyRequestSecurity, configRateLimit, handleVoiceConnectionTest);

  // Stream human-to-human Gemini companion replies via Server-Sent Events (SSE)
  app.post("/v1/chat/stream", verifyRequestSecurity, chatRateLimit, async (req, res) => {
    const validation = validateChatPayload(req.body);
    if (!validation.ok) {
      return res.status(400).json({ error: validation.error });
    }

    const { signal, cleanup } = createRequestAbortController(req, res);

    let sseStarted = false;
    const ensureSseHeaders = () => {
      if (sseStarted || res.headersSent) return;
      sseStarted = true;
      res.setHeader("Content-Type", "text/event-stream; charset=utf-8");
      res.setHeader("Cache-Control", "no-store, no-transform");
      res.setHeader("Connection", "keep-alive");
      res.flushHeaders?.();
    };

    try {
      const {
        systemInstruction = "",
        history = [],
        userMessage = "",
        maxOutputTokens = 384,
        modelName = "",
        thinkingLevel = "LOW",
      } = req.body || {};

      const result = await geminiService.streamConversation({
        systemInstruction,
        history,
        userMessage,
        maxOutputTokens,
        modelName,
        thinkingLevel,
        signal,
        onChunk: (piece) => {
          if (signal.aborted || res.writableEnded) return;
          ensureSseHeaders();
          res.write(`data: ${JSON.stringify({ text: piece })}\n\n`);
        },
      });

      if (signal.aborted || res.writableEnded) {
        return;
      }

      if (!result.ok) {
        if (!sseStarted && !res.headersSent) {
          return res.status(result.status).json({ error: result.error });
        }
        res.write(`data: ${JSON.stringify({ error: result.error })}\n\n`);
        return res.end();
      }

      ensureSseHeaders();
      res.write(`data: ${JSON.stringify({ done: true, modelUsed: result.modelUsed })}\n\n`);
      res.end();
    } catch (err) {
      if (!signal.aborted) {
        console.error("Gemini chat proxy error:", err.message || err);
      }
      if (!res.headersSent) {
        res.status(500).json({ error: "Internal Gemini proxy error." });
      } else if (!res.writableEnded) {
        res.end();
      }
    } finally {
      cleanup();
    }
  });

  // Structured JSON memory candidate extraction via Gemini
  app.post("/v1/memory/extract", verifyRequestSecurity, chatRateLimit, async (req, res) => {
    const validation = validateMemoryPayload(req.body);
    if (!validation.ok) {
      return res.status(400).json({ error: validation.error });
    }

    const { signal, cleanup } = createRequestAbortController(req, res);

    try {
      const result = await geminiService.extractMemoryCandidate({
        prompt: req.body.prompt,
        signal,
      });
      if (signal.aborted || res.writableEnded) return;
      if (!result.ok) {
        return res.status(result.status).json({ error: result.error });
      }
      res.json(result.suggestion);
    } catch (err) {
      if (!signal.aborted) {
        console.error("Memory extraction error:", err.message || err);
      }
      if (!res.headersSent) {
        res.status(500).json({ error: "Internal memory extraction error." });
      }
    } finally {
      cleanup();
    }
  });

  // Return sanitized open-source VEXYL-TTS Male & Female voice slots (language-aware via optional ?lang=)
  app.get("/v1/voices", verifyRequestSecurity, configRateLimit, async (req, res) => {
    const lang = String(req.query.lang || "te").trim();
    const config = await voiceService.getPublicConfiguredVoices(lang);
    res.json(config);
  });

  // List verified open-source Indian & English speakers supported by VEXYL-TTS / Indic Parler-TTS
  app.get("/v1/voices/library", verifyRequestSecurity, configRateLimit, async (req, res) => {
    const gender = String(req.query.gender || "").toLowerCase();
    const search = String(req.query.search || "");
    const language = String(req.query.lang || req.query.language || "");
    const result = await voiceService.fetchIndianVoiceLibrary({ gender, search, language });
    res.json(result);
  });

  // Update backend runtime preferred Male/Female verified speaker name (returns sanitized config)
  app.post("/v1/voices/config", verifyRequestSecurity, configRateLimit, async (req, res) => {
    const updated = await voiceService.updateVoiceConfig(req.body || {});
    if (!updated.ok) {
      return res.status(updated.status || 400).json({ error: updated.error });
    }
    res.json(voiceService.toPublicVoiceConfig(updated.config));
  });

  async function handleTtsStream(req, res, isPreview = false) {
    const { signal, cleanup } = createRequestAbortController(req, res);

    try {
      const {
        text,
        voiceSlot = "female",
        voiceId = "",
        modelId = "",
        languageCode = "en",
        speed = 1.0,
        expressive = true,
      } = req.body || {};

      const result = await voiceService.synthesizeSpeech({
        text,
        voiceSlot,
        voiceId,
        modelId,
        languageCode,
        speed,
        expressive,
        isPreview,
        signal,
      });

      if (signal.aborted || res.writableEnded) {
        return;
      }

      if (!result.ok) {
        return res.status(result.status).json({ error: result.error });
      }

      res.setHeader("Content-Type", result.contentType || "audio/wav");
      res.setHeader("Cache-Control", "no-store");
      res.setHeader("X-Saathi-Tts-Provider", result.provider || "vexyl-tts");
      res.setHeader("X-Saathi-Model-Used", result.modelUsed || "indic-parler-tts");
      res.setHeader("X-Saathi-Voice-Slot", result.voiceSlot || (String(voiceSlot).toLowerCase() === "male" ? "male" : "female"));
      if (result.speaker) {
        res.setHeader("X-Saathi-Speaker", result.speaker);
      }
      res.setHeader("X-Saathi-Language", result.languageCode);

      const reader = result.body.getReader();
      while (true) {
        if (signal.aborted) {
          await reader.cancel().catch(() => {});
          break;
        }
        const { done, value } = await reader.read();
        if (done) break;
        if (!res.writableEnded) {
          res.write(Buffer.from(value));
        }
      }
      if (!res.writableEnded) {
        res.end();
      }
    } catch (err) {
      if (!signal.aborted) {
        console.error("TTS proxy error:", err.message || err);
      }
      if (!res.headersSent) {
        res.status(500).json({ error: "Internal TTS proxy error" });
      } else if (!res.writableEnded) {
        res.end();
      }
    } finally {
      cleanup();
    }
  }

  // Stream natural conversational speech via self-hosted VEXYL-TTS (ai4bharat/indic-parler-tts)
  app.post("/v1/tts/stream", verifyRequestSecurity, voiceRateLimit, (req, res) => handleTtsStream(req, res, false));
  app.post("/v1/tts/preview", verifyRequestSecurity, voiceRateLimit, (req, res) => handleTtsStream(req, res, true));

  // Optional self-hosted Speech-to-Text endpoint (SAATHI uses Android Device SpeechRecognizer by default)
  app.post("/v1/stt", verifyRequestSecurity, voiceRateLimit, upload.single("audio"), async (req, res) => {
    if (!req.file || !req.file.buffer || req.file.buffer.length === 0) {
      return res.status(400).json({ error: "audio file is required" });
    }
    const { signal, cleanup } = createRequestAbortController(req, res);

    try {
      const result = await voiceService.transcribeAudio({
        audioBuffer: req.file.buffer,
        mimetype: req.file.mimetype || "audio/wav",
        originalname: req.file.originalname || "speech.wav",
        languageCode: req.body?.languageCode,
        modelId: req.body?.modelId,
        signal,
      });
      if (signal.aborted || res.writableEnded) {
        return;
      }
      if (!result.ok) {
        return res.status(result.status).json({ error: result.error });
      }
      res.json({
        text: result.text,
        modelUsed: result.modelUsed,
        languageCode: result.languageCode,
      });
    } catch (err) {
      if (!signal.aborted) {
        console.error("STT proxy error:", err.message || err);
      }
      if (!res.headersSent) {
        res.status(500).json({ error: "Internal STT proxy error" });
      }
    } finally {
      cleanup();
    }
  });

  // Return clean JSON errors for Multer upload limits and malformed JSON payloads
  app.use((err, _req, res, next) => {
    if (!err) return next();
    if (err instanceof multer.MulterError) {
      const status = err.code === "LIMIT_FILE_SIZE" ? 413 : 400;
      return res.status(status).json({ error: err.message || "Invalid audio upload." });
    }
    if (err.type === "entity.parse.failed") {
      return res.status(400).json({ error: "Invalid JSON payload." });
    }
    return next(err);
  });

  return app;
}

const PORT = process.env.PORT || 8080;
const defaultGeminiService = createGeminiService();
const defaultVoiceService = createVoiceService();
const app = createApp({
  geminiService: defaultGeminiService,
  voiceService: defaultVoiceService,
});
app.createApp = createApp;

if (require.main === module) {
  app.listen(PORT, () => {
    const geminiSet = Boolean(defaultGeminiService.getApiKey());
    const vexylTtsSet = Boolean(defaultVoiceService.getTtsBaseUrl());
    console.log(
      `SAATHI Companion Backend listening on port ${PORT} (geminiConfigured=${geminiSet}, vexylTtsConfigured=${vexylTtsSet})`
    );
  });
}

module.exports = app;
