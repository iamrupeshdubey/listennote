# ListenNote — Roadmap & Upcoming Features

Notes captured after testing on the Android emulator and OnePlus 15 (16 GB RAM). Nothing here is started yet—we'll review and prioritize together.

---

## 1. Speed & Efficiency
- [ ] **GPU / OpenCL Backend for LiteRT-LM (with CPU fallback)**
  - Cuts `Gemma 4 E2B` / `Qwen 3 1.7B` polishing & `Briefing` time ~3–5× on flagship Snapdragon phones like the OnePlus 15.
- [ ] **Pre-Render Commute Queue to Offline Audio Files**
  - While charging on Wi-Fi, pre-synthesize saved articles/PDFs to `.opus` / `.m4a` on disk so seeking anywhere in a 40-min paper is instant with minimal battery drain.
- [ ] **True Chunk-by-Chunk LLM → TTS Streaming**
  - Start speaking Chunk 1 immediately while the LLM polishes Chunk 2 in the background (instead of waiting for all chunks to finish first).
- [ ] **Persistent Disk Cache for Kokoro Audio Chunks**
  - Extend the current 24 MB in-memory `TtsAudioCache` to a bounded disk cache (e.g., 250 MB) so seeking stays instant even after closing the app.

## 2. Models & AI Flexibility
- [ ] **Side-by-Side Qwen vs. Gemma Options per RAM Tier**
  - Right now users can already download/use any of the 4 listed models manually, *plus* import any `.litertlm`. Adding **`Qwen 3.5 2B` (2.0 GB)** next to **`Gemma 4 E2B IT` (2.3 GB)** and **`Qwen 3 4B` / `Gemma 4 E4B IT`** for 12–16 GB phones gives direct family choice inside every tier.
- [ ] **Custom System Prompt / Narrator Style Picker**
  - Let students pick presets: *Clean News*, *Deep Study Paper*, *5-Min Commute Briefing*, *ELI5 / Simple English*, or edit their own prompt guidelines.
- [ ] **Optional Hinglish / Multi-Language Explanation Mode**
  - Only if desired later: summarize English PDFs/papers into simple Hindi/regional language paired with Kokoro multilingual (`hi`) or Piper `hi_IN` voices.
- [ ] **Safe Background Verification for Downloaded Weights**
  - Add SHA-256 / size integrity verification and an automatic storage usage indicator inside **Voices & AI** (with a 1-tap *Clear Audio Cache* button).

## 3. Extraction Quality (Web & PDF)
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
  - Folders/tags (*Exam Prep*, *News*, *Papers*), search bar, estimated daily listening streak, and swipe actions.
- [ ] **In-App Update Reminder & Keep-Data Notice**
  - Remind users to install APKs *on top* (never uninstall first) so downloaded 2+ GB models and Kokoro packs are never wiped.
- [ ] **Real Keystore Signing Config**
  - Replace the default debug signing key with a proper release keystore before distributing to students.

## 5. Why the Current 4 Models Were Picked (Quick Reference)
Every listed model is **open/ungated** (`gated=False`) on Hugging Face `litert-community` in `.litertlm` format—no login token needed:
- **2–4 GB RAM:** `Qwen 3 0.6B INT4 No-Think` (331 MB) — smallest reliable open no-think model.
- **6 GB RAM:** `Qwen 3.5 0.8B` (464 MB) — tightest modern 4/8-bit open model under ~1 GB RAM.
- **8 GB RAM:** `Qwen 3 1.7B INT4` (932 MB) — strong math/code quality under 1 GB file size.
- **12 GB+ RAM:** `Gemma 4 E2B IT` (2.3 GB) — most-downloaded open 2B-class `.litertlm` model on Hugging Face (~2.2M downloads). `Qwen 3.5 2B` (2.0 GB) is a great future side-by-side option.
