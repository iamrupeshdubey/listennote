# ListenNote — Roadmap & Upcoming Features

Notes captured after real-device testing on budget (4 GB RAM) and flagship (16 GB RAM) Android phones plus the emulator. Items marked `[x]` are already shipped.

---

## 1. Speed & Efficiency
- [x] **GPU / OpenCL Backend for LiteRT-LM (with CPU-first for compact `< 600 MB` models)**
  - Uses GPU/OpenCL on larger models and CPU-first on compact models (`Qwen 3 0.6B INT4`) to avoid GPU timeouts and battery heat on budget phones.
- [x] **Pre-Render Commute Queue While Charging (Offline `JobScheduler`)**
  - Pre-synthesizes up to 5 recent saved items into the lossless disk cache strictly while plugged in with zero idle battery drain and no Wi-Fi required.
- [x] **True Chunk-by-Chunk LLM → TTS Streaming**
  - Smart mode streams completed chunks straight into the player while the remaining chunks polish in the background.
- [x] **Persistent Disk Cache & Cache-First Lazy Playback**
  - Bounded 250 MB lossless 16-bit PCM disk cache with instant cold-Play (`195 ms` post-tap on Snapdragon 665), lazy engine loading, 2-minute paused auto-release, and GPU draw-only `MiniWaveform`.

## 2. Models & AI Flexibility
- [x] **Side-by-Side Qwen vs. Gemma Options per RAM Tier**
  - Catalog now includes `Qwen 3 0.6B`, `Qwen 3.5 0.8B`, `Qwen 3 1.7B`, `Qwen 3.5 2B`, `Qwen 3.5 4B`, and `Gemma 4 E2B IT`, plus `.litertlm` import.
- [ ] **Custom System Prompt / Narrator Style Picker**
  - Let students pick presets: *Clean News*, *Deep Study Paper*, *5-Min Commute Briefing*, *ELI5 / Simple English*, or edit their own prompt guidelines.
- [ ] **Optional Hinglish / Multi-Language Explanation Mode**
  - Only if desired later: summarize English PDFs/papers into simple Hindi/regional language paired with Kokoro multilingual (`hi`) or Piper `hi_IN` voices.
- [ ] **Safe Background Verification for Downloaded Weights**
  - Add SHA-256 / size integrity verification. *(Storage readout and 1-tap Clear Audio Cache button are already shipped in **Voices & AI**.)*

## 3. Extraction Quality (Web & PDF)
- [x] **Site-Agnostic Extraction & Eyes-Free Audiobook Formatting**
  - Structural link-density filtering, double-escaped HTML entity decoding, glued heading/reference tail stripping, footnote superscript removal, universal newsletter/social-bio stripping, ordinalized list steps (`First, ... Second, ...`), hyphenated magnitude range normalization, and compact `0.6B–0.8B` prompts.
- [ ] **In-App WebView Fallback for Bot-Blocked Sites**
  - When a site returns `HTTP 403` or requires JS rendering (some financial/news sites), let the user open the article in a mini reader WebView once and extract the rendered DOM directly (respecting logins/paywalls).
- [ ] **On-Device OCR for Scanned PDFs**
  - Add lightweight offline OCR (ML Kit Text Recognition / Tesseract) for image-only lecture slides and scanned textbooks.
- [ ] **Math-Aware Formula Rendering in Reader View**
  - Keep original clean math notation visible on screen while speaking the LLM-translated plain-English phrasing underneath.

## 4. Commute UX & Visual Polish
- [ ] **Sleep Timer** (`15 / 30 / 45 min / End of section`)
- [ ] **Headphone / Bluetooth Quick Bookmark**
  - Double-tap earbud button (or MediaSession custom action) to bookmark a confusing formula/paragraph without taking your phone out.
- [ ] **Word-Level Karaoke Highlighting**
  - Upgrade from sentence-level highlight to smooth word-by-word tracking where supported by timings.
- [ ] **Export Study Notes & Audio**
  - Export your **Briefing** summary + saved **Bookmarks** as Markdown/text (or share the rendered audio file).
- [ ] **Rich Library Organization**
  - Folders/tags (*Exam Prep*, *News*, *Papers*), estimated daily listening streak, and swipe actions. *(Search bar is already shipped when 3+ items are saved.)*
- [ ] **In-App Update Reminder & Keep-Data Notice**
  - Remind users to install APKs *on top* (never uninstall first) so downloaded 2+ GB models and Kokoro packs are never wiped.
- [ ] **Real Keystore Signing Config**
  - Replace the default debug signing key with a proper release keystore before distributing to students.

## 5. Why the Current Model Catalog Was Picked (Quick Reference)
Every listed model is **open/ungated** (`gated=False`) on Hugging Face `litert-community` in `.litertlm` format—no login token needed:
- **2–4 GB RAM:** `Qwen 3 0.6B INT4 No-Think` (331 MB) — smallest reliable open no-think model (runs CPU-first).
- **6 GB RAM:** `Qwen 3.5 0.8B` (464 MB) — tightest modern 4/8-bit open model under ~1 GB RAM.
- **8 GB RAM:** `Qwen 3 1.7B INT4` (932 MB) — strong math/code quality under 1 GB file size.
- **12 GB+ RAM:** `Gemma 4 E2B IT` (2.5 GB) — proven fastest & best balance on flagship phones (mixed 2/4/8-bit + speculative decoding).
- **Side-by-side alternatives:** `Qwen 3.5 2B (INT8)` (2.0 GB) and `Qwen 3.5 4B (INT4)` (2.5 GB) text-only options for comparing families.
