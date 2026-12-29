package io.github.pdftts.tts

/** Neural model families supported by [SpeechEngine]. */
enum class EngineType {
    /** Piper voices (VITS architecture). Fast: ~0.1 real-time factor on a phone. */
    PIPER_VITS,

    /** Kokoro-82M (StyleTTS2-based). More natural, ~5-10x slower than Piper. */
    KOKORO,
}

/** One selectable voice inside a [VoicePack]. Most Piper packs contain exactly one. */
data class Speaker(
    /** Speaker id passed to the model (`sid`). */
    val id: Int,
    val name: String,
    val description: String,
    /** espeak-ng voice used for phonemization; null = use the model's own metadata. */
    val espeakVoice: String? = null,
)

/**
 * A downloadable model archive.
 *
 * @property id the archive's top-level directory name; also the on-device install directory.
 */
data class VoicePack(
    val id: String,
    val title: String,
    val description: String,
    val engine: EngineType,
    val downloadUrl: String,
    /** Download size, shown to the user before downloading. */
    val downloadSizeMb: Int,
    val speakers: List<Speaker>,
    /** License of the voice's training data / weights, shown in the UI. */
    val license: String,
    val recommended: Boolean = false,
)

/** A concrete voice choice: pack + speaker. Persisted as "packId#speakerId". */
data class VoiceRef(val packId: String, val speakerId: Int) {
    fun encode(): String = "$packId#$speakerId"

    companion object {
        fun decode(value: String?): VoiceRef? {
            val parts = value?.split('#') ?: return null
            if (parts.size != 2) return null
            val sid = parts[1].toIntOrNull() ?: return null
            return VoiceRef(parts[0], sid)
        }
    }
}

/**
 * The voices this app knows how to install. All are English models converted
 * for sherpa-onnx and hosted on the sherpa-onnx GitHub "tts-models" release.
 *
 * To add a voice: append an entry whose [VoicePack.id] equals the archive's
 * top-level folder name (see README, "Adding more voices").
 */
object VoiceCatalog {
    private const val BASE_URL = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/"

    private fun piper(
        name: String,
        title: String,
        description: String,
        license: String,
        sizeMb: Int = 64,
        recommended: Boolean = false,
    ): VoicePack {
        val id = "vits-piper-$name"
        return VoicePack(
            id = id,
            title = title,
            description = description,
            engine = EngineType.PIPER_VITS,
            downloadUrl = "$BASE_URL$id.tar.bz2",
            downloadSizeMb = sizeMb,
            speakers = listOf(Speaker(0, title, description)),
            license = license,
            recommended = recommended,
        )
    }

    val packs: List<VoicePack> = listOf(
        piper(
            "en_US-lessac-medium", "Lessac", "US English · female · clear, expressive narrator",
            license = "Blizzard 2013 Lessac dataset licence (non-commercial)", recommended = true,
        ),
        piper(
            "en_US-ryan-medium", "Ryan", "US English · male · warm, steady narrator",
            license = "CC BY-NC-SA 4.0 (non-commercial)", recommended = true,
        ),
        piper("en_US-kristin-medium", "Kristin", "US English · female", license = "Public domain"),
        piper("en_US-john-medium", "John", "US English · male", license = "Public domain"),
        piper("en_US-norman-medium", "Norman", "US English · male · older voice", license = "Public domain"),
        piper(
            "en_GB-cori-high", "Cori", "British English · female · high quality model",
            license = "Public domain", sizeMb = 110,
        ),
        piper("en_GB-alba-medium", "Alba", "Scottish English · female", license = "CC BY 4.0"),
        VoicePack(
            id = "kokoro-int8-multi-lang-v1_0",
            title = "Kokoro v1.0 (28 English voices)",
            description = "Upgraded Kokoro release with 28 US/UK voices including Heart, Bella, Fenrir, " +
                "Puck, Michael & Fable. Best offline quality in sherpa-onnx.",
            engine = EngineType.KOKORO,
            downloadUrl = "${BASE_URL}kokoro-int8-multi-lang-v1_0.tar.bz2",
            downloadSizeMb = 126,
            speakers = listOf(
                Speaker(0, "Kokoro v1 · Alloy", "US English · female", espeakVoice = "en-us"),
                Speaker(1, "Kokoro v1 · Aoede", "US English · female · warm", espeakVoice = "en-us"),
                Speaker(2, "Kokoro v1 · Bella", "US English · female · expressive", espeakVoice = "en-us"),
                Speaker(3, "Kokoro v1 · Heart", "US English · female · flagship", espeakVoice = "en-us"),
                Speaker(4, "Kokoro v1 · Jessica", "US English · female", espeakVoice = "en-us"),
                Speaker(5, "Kokoro v1 · Kore", "US English · female", espeakVoice = "en-us"),
                Speaker(6, "Kokoro v1 · Nicole", "US English · female · soft", espeakVoice = "en-us"),
                Speaker(7, "Kokoro v1 · Nova", "US English · female", espeakVoice = "en-us"),
                Speaker(8, "Kokoro v1 · River", "US English · female", espeakVoice = "en-us"),
                Speaker(9, "Kokoro v1 · Sarah", "US English · female", espeakVoice = "en-us"),
                Speaker(10, "Kokoro v1 · Sky", "US English · female", espeakVoice = "en-us"),
                Speaker(11, "Kokoro v1 · Adam", "US English · male", espeakVoice = "en-us"),
                Speaker(12, "Kokoro v1 · Echo", "US English · male", espeakVoice = "en-us"),
                Speaker(13, "Kokoro v1 · Eric", "US English · male", espeakVoice = "en-us"),
                Speaker(14, "Kokoro v1 · Fenrir", "US English · male · crisp", espeakVoice = "en-us"),
                Speaker(15, "Kokoro v1 · Liam", "US English · male", espeakVoice = "en-us"),
                Speaker(16, "Kokoro v1 · Michael", "US English · male · warm narrator", espeakVoice = "en-us"),
                Speaker(17, "Kokoro v1 · Onyx", "US English · male · deep", espeakVoice = "en-us"),
                Speaker(18, "Kokoro v1 · Puck", "US English · male · lively", espeakVoice = "en-us"),
                Speaker(19, "Kokoro v1 · Santa", "US English · male", espeakVoice = "en-us"),
                Speaker(20, "Kokoro v1 · Alice", "British English · female", espeakVoice = "en-gb"),
                Speaker(21, "Kokoro v1 · Emma", "British English · female", espeakVoice = "en-gb"),
                Speaker(22, "Kokoro v1 · Isabella", "British English · female", espeakVoice = "en-gb"),
                Speaker(23, "Kokoro v1 · Lily", "British English · female", espeakVoice = "en-gb"),
                Speaker(24, "Kokoro v1 · Daniel", "British English · male", espeakVoice = "en-gb"),
                Speaker(25, "Kokoro v1 · Fable", "British English · male · storyteller", espeakVoice = "en-gb"),
                Speaker(26, "Kokoro v1 · George", "British English · male", espeakVoice = "en-gb"),
                Speaker(27, "Kokoro v1 · Lewis", "British English · male", espeakVoice = "en-gb"),
            ),
            license = "Apache-2.0",
            recommended = true,
        ),
        VoicePack(
            id = "kokoro-int8-multi-lang-v1_1",
            title = "Kokoro v1.1 (3 new English voices)",
            description = "Latest Kokoro v1.1 build adding Maple, Sol & Vale (the other 100 voices in " +
                "this pack are Mandarin). Pair with v1.0 for the full catalog.",
            engine = EngineType.KOKORO,
            downloadUrl = "${BASE_URL}kokoro-int8-multi-lang-v1_1.tar.bz2",
            downloadSizeMb = 140,
            speakers = listOf(
                Speaker(0, "Kokoro v1.1 · Maple", "US English · female", espeakVoice = "en-us"),
                Speaker(1, "Kokoro v1.1 · Sol", "US English · female", espeakVoice = "en-us"),
                Speaker(2, "Kokoro v1.1 · Vale", "British English · female", espeakVoice = "en-gb"),
            ),
            license = "Apache-2.0",
        ),
        VoicePack(
            id = "kokoro-int8-en-v0_19",
            title = "Kokoro v0.19 (legacy, 11 voices)",
            description = "Most natural-sounding, but needs a fast phone (needs roughly 4 big CPU cores " +
                "to keep up in real time). One download, 11 US/UK voices.",
            engine = EngineType.KOKORO,
            downloadUrl = "${BASE_URL}kokoro-int8-en-v0_19.tar.bz2",
            downloadSizeMb = 99,
            speakers = listOf(
                Speaker(0, "Kokoro · Default", "US English · female (blend)"),
                Speaker(1, "Kokoro · Bella", "US English · female"),
                Speaker(2, "Kokoro · Nicole", "US English · female · soft"),
                Speaker(3, "Kokoro · Sarah", "US English · female"),
                Speaker(4, "Kokoro · Sky", "US English · female"),
                Speaker(5, "Kokoro · Adam", "US English · male"),
                Speaker(6, "Kokoro · Michael", "US English · male"),
                Speaker(7, "Kokoro · Emma", "British English · female", espeakVoice = "en-gb"),
                Speaker(8, "Kokoro · Isabella", "British English · female", espeakVoice = "en-gb"),
                Speaker(9, "Kokoro · George", "British English · male", espeakVoice = "en-gb"),
                Speaker(10, "Kokoro · Lewis", "British English · male", espeakVoice = "en-gb"),
            ),
            license = "Apache-2.0",
        ),
    )

    /** Pre-selected voice once installed. */
    val DEFAULT = VoiceRef("vits-piper-en_US-lessac-medium", 0)

    fun pack(id: String): VoicePack? = packs.firstOrNull { it.id == id }

    fun speaker(ref: VoiceRef): Speaker? = pack(ref.packId)?.speakers?.firstOrNull { it.id == ref.speakerId }
}
