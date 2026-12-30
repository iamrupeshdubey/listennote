# ListenNote

[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)
[![Platform: Android 8.0+](https://img.shields.io/badge/Platform-Android%208.0%2B-3DDC84?logo=android&logoColor=white)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.4%20%2B%20Compose-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![TTS: sherpa-onnx](https://img.shields.io/badge/TTS-sherpa--onnx-orange)](https://github.com/k2-fsa/sherpa-onnx)
[![LLM: LiteRT-LM](https://img.shields.io/badge/LLM-LiteRT--LM-4285F4)](https://ai.google.dev/edge)

**Offline-first Android audiobook reader for students and commuters.** Share any PDF, web article, or note into ListenNote, clean it up for listening with an optional on-device LLM (`LiteRT-LM`), and hear it in natural neural speech (`Kokoro-82M` and `Piper` via `sherpa-onnx`).

No cloud AI APIs, no accounts, no ads, and no ongoing fees.

---

## Key Benefits

- **Natural, audiobook-quality speech** — Kokoro-82M (up to 28 US/UK voices in one pack) and lightweight Piper voices run entirely on-device with pitch-preserving speed control (`0.5×–2.0×`) and in-app voice previews.
- **Made for eyes-free earbud listening** — turns numbered steps (`1. 2. 3.`), tables, math/LaTeX, Big-O, numeric ranges (`6-8 degrees`, `40-50 million tonnes`), and messy web layouts into clean spoken English.
- **Ad-free web & PDF extraction** — strips cookie overlays, ads, navigation menus, footnotes, reference link clusters, and newsletter/social-bio plugs automatically.
- **Works on budget and flagship phones** — matches optional local LLM models to your phone's RAM tier, keeps a 250 MB lossless 16-bit PCM audio cache, and can pre-render your queue offline strictly while charging.
- **Background commute playback** — lock-screen & Bluetooth/headset controls, audio-focus pausing for calls/unplugging, bookmarks, chapter jump, and saved reading progress.

---

## Three Listening Modes

| Mode | What it does | When to use |
|---|---|---|
| **Full** | Complete ad-free article or PDF with instant startup (zero LLM wait) | News, textbooks, quick listens |
| **Smart** | Streams an eyes-free audiobook rewrite from your local LLM while keeping all real facts and dates | Dense articles, PDFs, formulas, lists |
| **Briefing** | Short spoken summary from your local LLM (or extractive fallback if no LLM is active) | 1-minute commute recaps |

---

## Performance & Runtime

Measured on a **4 GB budget phone** (Snapdragon 665, Android 10, `arm64-v8a`, `Qwen 3 0.6B INT4` + `Kokoro v1.0`):

| Task | Typical Time |
|---|---:|
| **Release APK size (ARM64)** | `25 MB` |
| **Cold app launch** | `~0.5–0.6 s` |
| **Play startup (cached / pre-rendered audio)** | **`~200 ms` after tap** |
| **One-time Kokoro thread probe** | `~19 s` (runs once per device) |
| **Briefing mode (news article, 0.6B CPU)** | `~30–38 s` |
| **Smart mode first playable chunk (0.6B CPU)** | `~35 s` (streams while remaining chunks finish) |
| **Active waveform animation** | `2.1%` janky frames (`~60 fps` GPU draw-only) |

> Faster mid-range and flagship chipsets (8–16 GB RAM with `Gemma 4 E2B IT` or `Qwen 3 1.7B`) complete Smart/Briefing rewrites and uncached Kokoro synthesis significantly faster.

---

## RAM & Storage Usage

| State | RAM / Storage |
|---|---|
| **Idle app / playing cached audio** | **`~73–76 MB` total PSS** (`~10–12 MB` native heap) — TTS model is not loaded |
| **Active Kokoro synthesis (uncached)** | `~180–200 MB` native heap *(auto-released after **2 minutes** paused)* |
| **Optional LLM burst (unloads before TTS)** | `~0.6 GB` (`Qwen 3 0.6B`) up to `~3.4 GB` (`Qwen 3.5 4B`) |
| **Lossless offline audio cache** | Capped at **`250 MB`** (16-bit PCM, live usage & 1-tap **Clear** in **Voices & AI**) |

---

## Privacy & Transparency

ListenNote is designed to be offline-first and private. Here is **every** place data stays local or touches the network:

- **What stays on your device:** all PDFs, extracted articles, rewritten scripts, synthesized audio cache, bookmarks, reading positions, and settings. There are **no accounts, no analytics SDKs, no crash-reporting trackers, no ads, and no cloud LLM/TTS calls**.
- **The only network requests the app makes:**
  1. **When you share a web URL:** ListenNote fetches that page directly from the website (the site sees your IP address and a standard mobile Chrome `User-Agent` header).
  2. **When you tap Download in Voices & AI:** downloads open/ungated voice packs from GitHub Releases (`k2-fsa/sherpa-onnx`) or LLM weights from Hugging Face (`litert-community`). You can also import `.tar.bz2` / `.litertlm` files offline for zero downloads.
- **No background network usage:** charging-only pre-rendering uses Android's built-in `JobScheduler` with `NETWORK_TYPE_NONE` (100% offline, pauses when unplugged, on Play, or under severe heat).
- **Signing transparency:** release builds currently use the standard debug signing key for easy sideloading; a dedicated release keystore should be configured before public store distribution.

---

## How to Install (APK)

1. Download or transfer `app-release.apk` (`~25 MB`, Android 8.0+ / `arm64-v8a`) to your phone.
2. Tap the APK file in **Files** (allow **Install unknown apps** if Android prompts once).
3. Open **ListenNote → Voices & AI**:
   - Download **Kokoro v1.0** (`126 MB`, best natural quality) or a fast **Piper** voice (`64 MB`, best for instant uncached reading on older phones).
   - *(Optional)* Download the recommended on-device LLM for your RAM tier to unlock AI-powered **Smart** and **Briefing** modes.
4. Open a PDF inside ListenNote, or share any web link/text from your browser to **ListenNote**.

> **Updating later:** Always install a newer APK **right on top** (never uninstall first), or your downloaded voice packs, LLM weights, and saved offline queue will be deleted.

### Build from Source

```bash
# Run unit tests (75 JVM tests)
./gradlew testDebugUnitTest

# Build ARM64 release APK (~25 MB)
./gradlew assembleRelease -Ppdftts.abis=arm64-v8a

# Install / update over USB (keeps all downloaded models)
adb install -r app/build/outputs/apk/release/app-release.apk
```

Requires **JDK 17+** and **Android SDK Platform 36**. First build fetches SHA-256-verified native AARs (`sherpa-onnx` and `piper-phonemize`) automatically into `app/libs/` (git-ignored).

---

## Models & Voice Packs

### On-Device LLMs (`.litertlm`, Open/Ungated on Hugging Face)

| RAM Tier | Model | Download | Notes |
|---|---|---:|---|
| 2–4 GB | `Qwen 3 0.6B (INT4)` | `331 MB` | Fast no-think model, runs CPU-first |
| 6 GB | `Qwen 3.5 0.8B (4/8-bit)` | `464 MB` | Lightweight daily driver |
| 8 GB | `Qwen 3 1.7B (INT4)` | `932 MB` | Balanced math, code, and prose |
| 12 GB+ | `Gemma 4 E2B IT` | `2.5 GB` | Flagship pick (mixed-bit + speculative decoding) |
| 8–12 GB+ | `Qwen 3.5 2B (INT8)` | `2.0 GB` | Text-only alternative |
| 12 GB+ | `Qwen 3.5 4B (INT4)` | `2.5 GB` | Text-only 4B experimental alternative |

### Voice Packs (`sherpa-onnx` Releases)

| Pack | Voices | Size | License |
|---|---|---:|---|
| **Kokoro v1.0** *(recommended)* | 28 US/UK English | `126 MB` | Apache-2.0 |
| **Kokoro v1.1** | 3 new English (pairs with v1.0) | `140 MB` | Apache-2.0 |
| **Kokoro v0.19** *(legacy)* | 11 US/UK English | `99 MB` | Apache-2.0 |
| **Piper Lessac / Ryan / Kristin / John / Norman / Alba** | 6 medium English packs | `64 MB` each | See in-app labels |
| **Piper Cori** | British English (high quality) | `110 MB` | Public domain |

---

## Known Limitations

- **Scanned (image-only) PDFs** are detected and reported, but OCR is not implemented yet.
- **Paywalled / bot-blocked sites (`HTTP 403`)** cannot be fetched directly — select the article text in your browser and share or paste it into **Link or Text**.
- **Uncached Kokoro on older CPUs** synthesizes slower than real time (`~5× RTF` on Snapdragon 665); use Piper for instant live playback or enable **Pre-render while charging** for effortless Kokoro listening.
- **Highlighting** is per-sentence (word-level highlighting is planned).

---

## Roadmap

See **[ROADMAP.md](ROADMAP.md)** for the full checklist. Planned upcoming releases:

- **Sleep Timer** (`15 / 30 / 45 min / End of section`) and **Bluetooth / earbud quick-bookmark**
- **Narrator style presets** (*Clean News*, *Deep Study Paper*, *5-Min Briefing*, *ELI5*)
- **In-app WebView fallback** for JS-rendered / bot-blocked sites & **offline OCR** for scanned PDFs
- **Export Briefing + bookmarks** (Markdown / audio), **folders/tags**, and **word-level karaoke highlighting**
- **SHA-256 weight verification**, **in-app keep-data update reminder**, and **release keystore signing**

---

## License & Attribution

Licensed under the **[GNU General Public License v3.0](LICENSE)** (matches statically linked `espeak-ng` inside `piper-phonemize`).

- Built on the open-source **[`pdf-tts`](https://github.com/n30dyn4m1c/pdf-tts)** foundation by **Neo Malesa** (`n30dyn4m1c`).
- Core libraries: `sherpa-onnx` (Apache-2.0), `ONNX Runtime` (MIT), `piper-phonemize` (MIT), `espeak-ng` (GPL-3.0), `LiteRT-LM` (Apache-2.0), `PdfBox-Android` (Apache-2.0), `Jsoup` (MIT), `Apache Commons Compress` (Apache-2.0), AndroidX & Jetpack Compose (Apache-2.0).
- Voice packs and LLM weights retain their own upstream licenses, displayed inside **Voices & AI**.
