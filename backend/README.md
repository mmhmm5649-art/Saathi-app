# SAATHI Standalone AI & Self-Hosted Open-Source Voice Backend

This lightweight Express service runs on Render (even Render Free's 512 MB RAM tier) and proxies:
- **Google Gemini AI** (`GEMINI_API_KEY` stays strictly server-side, never in the Android APK).
- **Self-Hosted Open-Source Multilingual TTS** via **`vexyl-ai/vexyl-tts`** wrapping **`ai4bharat/indic-parler-tts`** (both **Apache-2.0** licensed — zero ElevenLabs or paid TTS API keys required).

## Why a Two-Service Architecture Is Required for Render Free
- **`vexyl-ai/vexyl-tts` + `ai4bharat/indic-parler-tts`** requires **~4–6 GB disk** and **~4–6 GB RAM on CPU** (or **3–4 GB VRAM** on GPU).
- Render Free provides only **512 MB RAM**, so running the neural TTS weights directly inside Render Free will fail with out-of-memory errors.
- **Recommended architecture:** Keep this lightweight Node.js backend (`backend/`) on Render Free (< 80 MB RAM) and connect it via `VEXYL_TTS_URL` to a separate self-hosted `vexyl-ai/vexyl-tts` instance (Hugging Face Spaces Free 16 GB CPU, Oracle Cloud Always Free 24 GB ARM VM, local PC + Cloudflare Tunnel, or a GPU container such as Cloud Run GPU).

## Verified Languages & Speakers (`ai4bharat/indic-parler-tts` / `vexyl-tts`)
| Language | Code | VEXYL Lang | Default Female | Default Male | Notes |
| --- | --- | --- | --- | --- | --- |
| Telugu | `te` | `te-IN` | **Lalitha** | **Prakash** | Also `Kiran`; Roman Telugu display auto-mapped to spoken Telugu |
| Hindi | `hi` | `hi-IN` | **Divya** | **Rohit** | Also `Rani`, `Aman` |
| Tamil | `ta` | `ta-IN` | **Jaya** | **Rohit** | Also `Kavitha` (female); male uses cross-lingual male profile |
| Malayalam | `ml` | `ml-IN` | **Anjali** | **Harish** | Also `Anju` |
| Kannada | `kn` | `kn-IN` | **Anu** | **Suresh** | Also `Vidya`, `Chetan` |
| Bengali | `bn` | `bn-IN` | **Aditi** | **Arjun** | Also `Rashmi`, `Riya`, `Tapan`, `Arnav` |
| Punjabi | `pa` | `pa-IN` | **Divjot** | **Gurpreet** | Extended VEXYL-TTS support |
| Marathi | `mr` | `mr-IN` | **Sunita** | **Sanjay** | Also `Radha`, `Isha`, `Nikhil`, `Varun` |
| Gujarati | `gu` | `gu-IN` | **Neha** | **Yash** | Native |
| Bhojpuri | `bho` | `hi-IN` | **Divya** | **Rohit** | Devanagari bridge via `hi-IN` |
| English | `en` | `en-IN` | **Mary** | **Thoma** | Also `Meera`, `Swapna`, `Sneha`, `Priya`, `Dinesh`, `Jatin`, `Aakash`, `Kabir`, `Tarun` |

## Endpoints
- `GET /health` -> Gemini + self-hosted VEXYL-TTS readiness, model, device, and supported languages (never exposes internal `VEXYL_TTS_URL` or credentials)
- `POST /v1/voice/test` & `GET /v1/health/voice` -> Live VEXYL-TTS health check + verified WAV synthesis test
- `POST /v1/chat/stream` -> SSE streaming Gemini conversation endpoint
- `POST /v1/memory/extract` -> Structured JSON memory suggestion endpoint
- `GET /v1/voices` -> Sanitized Female & Male voice slot metadata
- `GET /v1/voices/library?gender=female|male&lang=...&search=...` -> Browse verified open-source speakers
- `POST /v1/voices/config` -> Update runtime preferred verified speaker
- `POST /v1/tts/stream` & `POST /v1/tts/preview` -> Stream validated `audio/wav` audio (with LRU caching & concurrent request coalescing)
- `POST /v1/stt` -> Optional self-hosted STT proxy via `VEXYL_STT_URL` (Android Device Speech Recognition is used by default)

## Local Run (Node 20+)
```bash
cd backend
npm ci
export GEMINI_API_KEY="your_gemini_api_key"
export VEXYL_TTS_URL="https://your-self-hosted-vexyl-tts.example.com"
export REQUIRE_HTTPS="true"
npm start
```
