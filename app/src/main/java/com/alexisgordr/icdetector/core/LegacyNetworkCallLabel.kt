package com.alexisgordr.icdetector.core

/**
 * 3.2.0 (#61) — A 2G/3G episode that coincides with a voice call is labelled, not hidden.
 *
 * On phones or networks without VoLTE every call falls back from 4G/5G to 3G/2G (CSFB), and the
 * 2G/3G notice fired on each one: users learn to ignore it. But a forced downgrade during a call is
 * also a moment an attacker could use, so the notice is not suppressed. It changes form:
 *
 *  - [Notice.DURING_CALL]: the episode starts while a call is ringing or in progress. Quiet notice
 *    (no sound even in "notification and sound" mode) that says so.
 *  - [Notice.CALL_STARTED_AFTER]: the episode started with no call, and a call begins within
 *    [RELABEL_WINDOW_MS]. On an incoming call the network falls back BEFORE the phone rings, so the
 *    first reading looks like a plain episode; the notice already posted is replaced by the quiet one.
 *  - [Notice.PERSISTS_AFTER_CALL]: the call ended and the phone is still on 2G/3G
 *    [PERSIST_AFTER_CALL_MS] later. That is the case that matters: full notice, as any episode.
 *  - [Notice.NORMAL]: everything else, exactly as before 3.2.0.
 *
 * FAIL SAFE: an unknown call state (null: permission missing, an exception) is never treated as a
 * call. An episode then starts as NORMAL, and an episode labelled during a call whose call state
 * becomes unknown is treated as if the call had ended, so it can still escalate.
 *
 * Only the state is read (idle, ringing, in a call), never a number. Pure and monotonic: [nowMs] is
 * the same elapsed-time clock as [LegacyNetworkEpisodeGate]. Nothing is stored; this does not touch
 * rules, scores or history.
 */
class LegacyNetworkCallLabel(
    private val persistAfterCallMs: Long = PERSIST_AFTER_CALL_MS,
    private val relabelWindowMs: Long = RELABEL_WINDOW_MS
) {
    enum class Notice { NORMAL, DURING_CALL, CALL_STARTED_AFTER, PERSISTS_AFTER_CALL }

    private var duringCall = false
    private var callEndedAtMs: Long? = null
    private var normalStartAtMs: Long? = null

    /**
     * Once per evaluated reading, after [LegacyNetworkEpisodeGate.observe].
     * @param opened what the gate returned for this reading (non-null: an episode just opened).
     * @param episodeOpen [LegacyNetworkEpisodeGate.open] after that call.
     * @param legacyNow this reading is 2G/3G.
     * @param callActive a call is ringing or in progress; null = unknown.
     */
    @Synchronized
    fun observe(opened: LegacyNetworkEpisodeGate.Trigger?, episodeOpen: Boolean, legacyNow: Boolean, callActive: Boolean?, nowMs: Long): Notice? {
        if (opened != null) {
            callEndedAtMs = null
            duringCall = callActive == true
            normalStartAtMs = if (duringCall) null else nowMs
            return if (duringCall) Notice.DURING_CALL else Notice.NORMAL
        }
        if (!episodeOpen) {
            reset()
            return null
        }
        if (!duringCall) {
            val startedAt = normalStartAtMs ?: return null
            if (nowMs - startedAt > relabelWindowMs || nowMs < startedAt) { normalStartAtMs = null; return null }
            if (callActive != true) return null
            normalStartAtMs = null
            duringCall = true
            return Notice.CALL_STARTED_AFTER
        }
        if (callActive == true) {
            callEndedAtMs = null
            return null
        }
        val endedAt = callEndedAtMs ?: nowMs.also { callEndedAtMs = it }
        if (legacyNow && nowMs - endedAt >= persistAfterCallMs) {
            duringCall = false
            callEndedAtMs = null
            return Notice.PERSISTS_AFTER_CALL
        }
        return null
    }

    @Synchronized
    fun reset() {
        duringCall = false
        callEndedAtMs = null
        normalStartAtMs = null
    }

    companion object {
        /** Still on 2G/3G this long after the call ended: a normal episode. A phone returns to 4G within seconds of hanging up. */
        const val PERSIST_AFTER_CALL_MS = 60_000L
        /** An incoming call rings a few seconds after the network has already fallen back. */
        const val RELABEL_WINDOW_MS = 10_000L

        /** TelephonyManager.CALL_STATE_*: 0 idle, 1 ringing, 2 off-hook. Anything else is unknown. */
        fun callActive(callState: Int): Boolean? = when (callState) {
            0 -> false
            1, 2 -> true
            else -> null
        }

        const val LOG_DURING_CALL = "Red 2G/3G en uso durante una llamada (probable llamada sin VoLTE)"
        const val LOG_CALL_STARTED_AFTER = "Red 2G/3G: el cambio coincide con una llamada (probable llamada sin VoLTE). Aviso sustituido por el de llamada."
        const val LOG_PERSISTS_AFTER_CALL = "Red 2G/3G: sigue en uso un minuto después de terminar la llamada"
    }
}
