package com.poise.android.rek

object MixMath {
    /** Mix independent source levels, apply the master level, soft saturation above 90% full scale. */
    fun sample(voice: Int, playback: Int, voiceLevel: Float, playbackLevel: Float, master: Float = 1f): Short {
        // Voice up to 6x (+15.6 dB) so automatic balance can lift a quiet voice; saturation stays soft.
        val x = (voice * voiceLevel.coerceIn(0f, 6f) + playback * playbackLevel.coerceIn(0f, 1.5f)) * master.coerceIn(0f, 1.5f) / 32767f
        return saturate(x)
    }

    /**
     * Three-source mix for split recordings: voice + game/media + call (friends' voices),
     * each with its own level, same master and soft saturation as [sample]. With call = 0
     * this is exactly [sample], so the combined (non-split) path is unchanged.
     */
    fun sample3(voice: Int, game: Int, call: Int, voiceLevel: Float, gameLevel: Float,
                callLevel: Float, master: Float = 1f): Short {
        val x = (voice * voiceLevel.coerceIn(0f, 6f) + game * gameLevel.coerceIn(0f, 1.5f) +
            call * callLevel.coerceIn(0f, 1.5f)) * master.coerceIn(0f, 1.5f) / 32767f
        return saturate(x)
    }

    private fun saturate(x: Float): Short {
        val a = kotlin.math.abs(x)
        val y = if (a <= 0.9f) a else 0.9f + 0.1f * ((a - 0.9f) / (a - 0.8f))
        return (kotlin.math.sign(x) * y * 32767f).toInt().coerceIn(-32767, 32767).toShort()
    }
}

/**
 * Voice priority ("ducking"), recording only: while the user's voice is active the game/combined
 * track is lowered by [depthDb], then restored smoothly. A split call track is never ducked:
 * friends' voices stay at their mixer level while the user talks. Discord levels friends' voices loudly, so the
 * user's own voice sounded quieter in Beta 11 recordings (same as the Samsung recorder).
 */
class Ducker(rate: Int, depthDb: Float, thresholdDb: Float = -40f,
             attackMs: Float = 15f, releaseMs: Float = 400f, holdMs: Float = 250f) {
    private val duck = AudioMath.linear(-depthDb.coerceIn(0f, 24f))
    private val threshold = AudioMath.linear(thresholdDb)
    private val envUp = 1f - kotlin.math.exp(-1f / (0.005f * rate))
    private val envDown = 1f - kotlin.math.exp(-1f / (0.120f * rate))
    private val attack = 1f - kotlin.math.exp(-1f / (attackMs / 1000f * rate))
    private val release = 1f - kotlin.math.exp(-1f / (releaseMs / 1000f * rate))
    private val holdSamples = (holdMs / 1000f * rate).toInt()
    private var env = 0f
    private var hold = 0
    var gain = 1f
        private set
    /** @param voice current voice sample in -1..1; returns the gain to apply to the game/combined track. */
    fun next(voice: Float): Float {
        val a = kotlin.math.abs(voice)
        env += (a - env) * (if (a > env) envUp else envDown)
        if (env > threshold) hold = holdSamples else if (hold > 0) hold--
        val target = if (hold > 0) duck else 1f
        gain += (target - gain) * (if (target < gain) attack else release)
        return gain
    }
}

/**
 * Automatic voice/call balance (Beta 17). Compares the energy-mean level of the active 10 ms blocks
 * of the voice and of the game/call track, then sets the voice [targetDb] above the call. Discord
 * normalizes friends' voices loudly; this keeps the user's voice from sounding quieter.
 */
object Loudness {
    fun activeDb(sample: (Long) -> Int, from: Long, to: Long, rate: Int, gateDb: Float = -45f): Float? {
        val block = (rate / 100).coerceAtLeast(1)
        val gate = AudioMath.linear(gateDb).toDouble().let { it * it }
        var sum = 0.0; var count = 0L
        var t = from
        while (t + block <= to) {
            var e = 0.0
            for (i in 0 until block) { val x = sample(t + i) / 32768.0; e += x * x }
            e /= block
            if (e > gate) { sum += e; count++ }
            t += block
        }
        return if (count < 50) null else (10 * kotlin.math.log10(sum / count)).toFloat()
    }

    fun balanceGainDb(voiceDb: Float?, otherDb: Float?, targetDb: Float = 2f, min: Float = -6f, max: Float = 12f): Float =
        if (voiceDb == null || otherDb == null) 0f else (otherDb + targetDb - voiceDb).coerceIn(min, max)
}

/** Accumulates the energy-mean level of active 10 ms blocks while recording (Beta 20), so automatic
 *  balance needs no extra pass over the files when saving. Thread-confined to one writer. */
class LevelTracker(rate: Int, gateDb: Float = -45f) {
    private val block = (rate / 100).coerceAtLeast(1)
    private val gate = AudioMath.linear(gateDb).toDouble().let { it * it }
    private var acc = 0.0; private var n = 0
    private var sum = 0.0; private var count = 0L
    fun add(x: Float) {
        acc += x.toDouble() * x; n++
        if (n == block) { val e = acc / block; if (e > gate) { sum += e; count++ }; acc = 0.0; n = 0 }
    }
    fun add(samples: FloatArray, length: Int = samples.size) { for (i in 0 until length) add(samples[i]) }
    /** Level in dBFS, or null with less than 0.5 s of active audio. */
    val db: Float? get() = if (count < 50) null else (10 * kotlin.math.log10(sum / count)).toFloat()
}

/** OBS-style mixer meter logic (Beta 22). Pure and unit-tested; the UI only draws it. */
object MixerMath {
    const val FLOOR_DB = -60f
    const val CLIP_DB = -1f
    /** 0..1 position of a level on the meter. */
    fun fraction(db: Float?): Float = (((db ?: -120f) - FLOOR_DB) / -FLOOR_DB).coerceIn(0f, 1f)
    /** 0 = green, 1 = yellow (above -12 dB), 2 = red (above -3 dB). */
    fun zone(db: Float?): Int = when { db == null || db < -12f -> 0; db < -3f -> 1; else -> 2 }
    fun isClipping(db: Float?): Boolean = db != null && db >= CLIP_DB
    /** Gain a channel contributes to the final mix; mute wins over the slider. */
    fun effective(level: Float, muted: Boolean): Float = if (muted) 0f else level.coerceIn(0f, 1.5f)
    /** Level shown on the meter: source level after the channel slider (post-fader, like OBS). */
    fun postFader(db: Float?, level: Float, muted: Boolean): Float? {
        if (db == null || muted || level <= 0f) return null
        return db + AudioMath.db(level)
    }
    fun step(level: Float, delta: Float): Float = (level + delta).coerceIn(0f, 1.5f)
}

/**
 * Peak marker: holds the highest level for [holdMs], then falls at [fallDbPerSec].
 * Also latches the clip indicator for [clipHoldMs] after the level reaches the clip point,
 * so a short overload stays visible instead of blinking past.
 */
class PeakHold(private val holdMs: Long = 2000, private val fallDbPerSec: Float = 12f,
               private val clipHoldMs: Long = 3000) {
    var peakDb: Float? = null
        private set
    private var peakAt = 0L
    private var clipUntil = 0L
    fun update(db: Float?, nowMs: Long): Float? {
        if (MixerMath.isClipping(db)) clipUntil = nowMs + clipHoldMs
        val current = peakDb
        peakDb = when {
            db == null -> decayed(current, nowMs)
            current == null || db >= current -> { peakAt = nowMs; db }
            else -> maxOf(db, decayed(current, nowMs) ?: db)
        }
        return peakDb
    }
    private fun decayed(current: Float?, nowMs: Long): Float? {
        if (current == null) return null
        val heldFor = nowMs - peakAt
        if (heldFor <= holdMs) return current
        val fallen = current - fallDbPerSec * (heldFor - holdMs) / 1000f
        return if (fallen <= MixerMath.FLOOR_DB) null else fallen
    }
    fun clipping(nowMs: Long): Boolean = nowMs < clipUntil
    fun reset() { peakDb = null; peakAt = 0; clipUntil = 0 }
}

/**
 * Display smoothing for the live mixer bars. The backend publishes a peak sample
 * about every 50 ms (20 Hz, MicService.mixerLevels); the in-app UI calls [update] once per
 * display frame (~60 fps) and the floating panel once per 50 ms tick, so the bar moves
 * continuously instead of jumping 4x per second like the old 250 ms state tick.
 *
 * Attack is instant (a louder sample shows immediately, like OBS); decay falls at
 * [decayDbPerSec] towards the latest sample and never overshoots below it. A null target
 * (silence, mute, stale samples) decays to [floorDb] and then reads as null. Time is
 * injected, so irregular frame times and long pauses (app in background) land exactly on
 * the target instead of animating through stale values. Pure and unit-tested.
 */
class MeterSmoother(private val decayDbPerSec: Float = 30f,
                    private val floorDb: Float = MixerMath.FLOOR_DB) {
    var db: Float? = null
        private set
    private var lastMs: Long? = null
    fun update(targetDb: Float?, nowMs: Long): Float? {
        val target = targetDb?.takeIf { it > floorDb }
        val current = db
        val last = lastMs
        if (last == null || nowMs > last) lastMs = nowMs
        db = when {
            target != null && (current == null || target >= current) -> target
            current == null -> null
            else -> {
                val dtMs = if (last == null) 0L else (nowMs - last).coerceAtLeast(0L)
                val fallen = current - decayDbPerSec.coerceAtLeast(0f) * dtMs / 1000f
                val next = maxOf(fallen, target ?: floorDb)
                if (next <= floorDb) null else next
            }
        }
        return db
    }
    fun reset() { db = null; lastMs = null }
}
