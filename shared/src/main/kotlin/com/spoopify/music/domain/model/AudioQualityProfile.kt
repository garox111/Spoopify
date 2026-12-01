package com.spoopify.music.domain.model

enum class AudioQualityProfile(
    val displayName: String,
    val bitrateBps: Int,
    val targetSampleRateHz: Int,
    val description: String
) {
    ORIGINAL("Original Quality", 0, 0, "Keep original audio without re-encoding"),
    KBPS_24("24 kbps (Low)", 24_000, 22_050, "Mono 22 kHz • Small file size"),
    KBPS_16("16 kbps (Very Low)", 16_000, 16_000, "Mono 16 kHz • Ultra-compact"),
    KBPS_12("12 kbps (Tiny)", 12_000, 16_000, "Mono 16 kHz • Opus / AMR-WB"),
    KBPS_8("8 kbps (Extreme)", 8_000, 16_000, "Mono 16 kHz • Minimum bandwidth");

    val isLowBitrate: Boolean
        get() = bitrateBps in 8_000..24_000
}
