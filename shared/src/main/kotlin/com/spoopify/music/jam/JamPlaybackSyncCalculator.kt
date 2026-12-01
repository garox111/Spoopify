package com.spoopify.music.jam

import com.spoopify.music.domain.model.JamRoom
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import kotlin.math.abs

data class JamInviteDetails(
    val roomCode: String,
    val passcode: String? = null
)

object JamPlaybackSyncCalculator {

    const val DEFAULT_DRIFT_THRESHOLD_MS = 1400L
    const val DEFAULT_SEEK_COOLDOWN_MS = 2500L

    fun estimateServerOffsetMs(t0LocalMs: Long, serverTimeMs: Long, t1LocalMs: Long): Long {
        val midpoint = t0LocalMs + ((t1LocalMs - t0LocalMs) / 2L)
        return serverTimeMs - midpoint
    }

    fun computeExpectedPositionMs(room: JamRoom, serverNowMs: Long): Long {
        val basePos = room.playbackPositionMs.coerceAtLeast(0L)
        val duration = room.currentTrack?.durationMs ?: 0L
        val computed = if (room.isPlaying && room.updatedAtMs > 0L) {
            val elapsed = (serverNowMs - room.updatedAtMs).coerceAtLeast(0L)
            basePos + (elapsed * room.playbackSpeed.coerceIn(0.5f, 2.0f)).toLong()
        } else {
            basePos
        }
        return if (duration > 0L) computed.coerceIn(0L, duration) else computed.coerceAtLeast(0L)
    }

    fun computeDriftMs(localPositionMs: Long, expectedPositionMs: Long): Long =
        localPositionMs - expectedPositionMs

    fun shouldCorrectiveSeek(
        localPositionMs: Long,
        expectedPositionMs: Long,
        isBuffering: Boolean,
        nowMs: Long,
        lastSeekCorrectionAtMs: Long,
        thresholdMs: Long = DEFAULT_DRIFT_THRESHOLD_MS,
        cooldownMs: Long = DEFAULT_SEEK_COOLDOWN_MS
    ): Boolean {
        if (isBuffering) return false
        if (nowMs - lastSeekCorrectionAtMs < cooldownMs) return false
        return abs(localPositionMs - expectedPositionMs) >= thresholdMs
    }

    fun shouldAcceptSequence(incomingSeq: Long, lastAppliedSeq: Long): Boolean {
        if (incomingSeq <= 0L) return true
        return incomingSeq >= lastAppliedSeq
    }

    fun extractInviteRoomCode(rawInput: String?): String? =
        extractInviteDetails(rawInput)?.roomCode

    fun extractInviteDetails(rawInput: String?): JamInviteDetails? {
        val raw = rawInput?.trim().orEmpty()
        if (raw.isEmpty()) return null

        val passcodeMatch = Regex("""[?&](?:pass|passcode|p)=([^&#\s]+)""", RegexOption.IGNORE_CASE)
            .find(raw)
        val decodedPasscode = passcodeMatch?.groupValues?.getOrNull(1)?.let { enc ->
            runCatching { URLDecoder.decode(enc, StandardCharsets.UTF_8.name()) }.getOrDefault(enc)
        }?.trim()?.takeIf { it.isNotEmpty() }

        // Direct code: 6-12 alphanumeric chars
        if (raw.matches(Regex("^[A-Za-z0-9]{6,12}$"))) {
            return JamInviteDetails(roomCode = raw.uppercase(), passcode = decodedPasscode)
        }

        // URLs embedded anywhere in shared text: spoopify://jam/ABCD1234 or https://spoopify.pages.dev/jam/ABCD1234
        val pathMatch = Regex("""(?:spoopify://(?:jam|join)/|https?://[^/\s]+(?:/functions/v1/open-spoopify)?/(?:jam|join)/)([A-Za-z0-9]{6,12})""", RegexOption.IGNORE_CASE)
            .find(raw)
        if (pathMatch != null) {
            return JamInviteDetails(
                roomCode = pathMatch.groupValues[1].uppercase(),
                passcode = decodedPasscode
            )
        }

        val queryMatch = Regex("""[?&](?:code|room)=([A-Za-z0-9]{6,12})""", RegexOption.IGNORE_CASE)
            .find(raw)
        if (queryMatch != null) {
            return JamInviteDetails(
                roomCode = queryMatch.groupValues[1].uppercase(),
                passcode = decodedPasscode
            )
        }

        // Fallback: "Room code: ABCD1234" inside a shared invite message
        val labelMatch = Regex("""Room\s*code\s*:\s*([A-Za-z0-9]{6,12})""", RegexOption.IGNORE_CASE)
            .find(raw)
        return labelMatch?.let {
            JamInviteDetails(
                roomCode = it.groupValues[1].uppercase(),
                passcode = decodedPasscode
            )
        }
    }

    fun buildInviteDeepLink(roomCode: String, passcode: String? = null): String {
        val cleanCode = roomCode.trim().uppercase()
        val cleanPass = passcode?.trim()?.takeIf { it.isNotEmpty() }
        return if (cleanPass != null) {
            val enc = URLEncoder.encode(cleanPass, StandardCharsets.UTF_8.name())
            "spoopify://jam/$cleanCode?pass=$enc"
        } else {
            "spoopify://jam/$cleanCode"
        }
    }

    fun buildInviteWebLink(roomCode: String, passcode: String? = null): String {
        val cleanCode = roomCode.trim().uppercase()
        val cleanPass = passcode?.trim()?.takeIf { it.isNotEmpty() }
        val base = com.spoopify.music.sharing.SpoopifyLinkCodec.SHARE_BASE_URL
        return if (cleanPass != null) {
            val enc = URLEncoder.encode(cleanPass, StandardCharsets.UTF_8.name())
            "$base/jam/$cleanCode?pass=$enc"
        } else {
            "$base/jam/$cleanCode"
        }
    }

    fun buildShareInviteText(room: JamRoom, passcode: String? = null): String {
        val cleanPass = passcode?.trim()?.takeIf { it.isNotEmpty() && room.hasPasscode }
        val link = buildInviteWebLink(room.roomCode, cleanPass)
        val passcodeNote = when {
            cleanPass != null -> " (Passcode included)"
            room.hasPasscode -> " (Passcode required)"
            else -> ""
        }
        return "Join my Spoopify Jam \"${room.roomName}\"$passcodeNote!\n" +
            "$link\n" +
            "Room code: ${room.roomCode}"
    }
}
