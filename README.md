# SAATHI — Your Friend. Your World.

**Created by Usman**

SAATHI is a standalone native Android AI Voice Companion built with Kotlin, Jetpack Compose, Material 3, Room, DataStore, Android SpeechRecognizer, and a secure HTTPS Node.js backend proxying **Google Gemini AI** and **self-hosted open-source multilingual TTS (`vexyl-ai/vexyl-tts` / `ai4bharat/indic-parler-tts`, Apache-2.0)**.

---

## 1. Standalone Privacy-First Architecture
- **No Accounts or Login Required**: SAATHI opens directly into the companion experience (Splash -> First-Launch Onboarding -> Voice Companion) using private on-device Room & DataStore storage.
- **Zero Commercial TTS API Keys**: Speech generation uses self-hosted open-source `vexyl-ai/vexyl-tts` (`ai4bharat/indic-parler-tts`, Apache-2.0) — no ElevenLabs, Azure Speech, Google Cloud TTS, or Amazon Polly subscriptions or API keys.
- **Zero Secrets in APK**: `GEMINI_API_KEY`, `VEXYL_TTS_URL`, and any optional self-hosted server credentials stay strictly on the backend (`backend/server.js`) and are never compiled into `BuildConfig`, resources, or the Android APK.
- **Local On-Device Persistence**: Conversation threads, messages, approved long-term memories, language settings (Telugu, Hindi, English), and voice preferences are stored locally in Room and DataStore.

## 2. Two-Service Deployment Architecture (Render + Self-Hosted VEXYL-TTS)
- **Service 1 — SAATHI Node.js Backend (`/backend`):** Lightweight Express API (< 80 MB RAM) suitable for Render Free. Handles Gemini streaming (`/v1/chat/stream`), memory extraction (`/v1/memory/extract`), security middleware, caching, and TTS routing (`/v1/tts/stream`, `/v1/tts/preview`, `/v1/voice/test`).
- **Service 2 — Self-Hosted VEXYL-TTS (`vexyl-ai/vexyl-tts`):** Requires ~4–6 GB RAM (CPU) or 3–4 GB VRAM (GPU) and ~4–6 GB disk for `ai4bharat/indic-parler-tts` weights. Deploy on Hugging Face Spaces (Free 16 GB CPU), Oracle Cloud Always Free (24 GB ARM VM), a local machine + Cloudflare Tunnel, or a GPU container, then set `VEXYL_TTS_URL` on your SAATHI Render service.

```bash
cd backend
npm ci
export GEMINI_API_KEY="your_gemini_api_key"
export VEXYL_TTS_URL="https://your-self-hosted-vexyl-tts.example.com"
export REQUIRE_HTTPS="true"
npm start
```

## 3. Running Tests & Building APKs
```bash
# Run backend unit & HTTP/WebSocket tests
npm --prefix backend ci
npm --prefix backend test

# Run Android unit & Robolectric tests
gradle :app:testDebugUnitTest

# Build Debug APK
gradle :app:assembleDebug

# Build Release APK (requires KEYSTORE_PATH / STORE_PASSWORD / KEY_PASSWORD env vars)
gradle :app:assembleRelease
```
