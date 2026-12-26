package com.poise.android.rek

/**
 * Protects the call app's microphone. Beta 03 kept REK's AudioRecord open while Discord joined a
 * voice channel; on the user's Galaxy A54 Discord then stalled while connecting and friends could
 * not hear the user. The guard makes REK step aside:
 *  - when another app starts capturing (or the phone enters call mode), REK releases its
 *    microphone and reopens only after a grace period, so the call app opens its input first;
 *  - if the call app is reported silenced while REK captures, REK releases again with a longer
 *    backoff and, after [maxSteals], stays off until the call app stops capturing.
 * Friends hearing the user always wins over the recording. Pure logic, unit tested.
 */
class CallGuard(private val graceMs: Long = 2500, private val stealBackoffMs: Long = 10_000, private val maxSteals: Int = 3) {
    companion object {
        /** DEFAULT, MIC, CAMCORDER, VOICE_RECOGNITION, VOICE_COMMUNICATION, UNPROCESSED, VOICE_PERFORMANCE.
         *  Excludes REMOTE_SUBMIX (REK's own internal audio) and system hotword listeners such as Bixby. */
        val USER_SOURCES = setOf(0, 1, 5, 6, 7, 9, 10)
    }
    private var primed = false
    private var known = emptySet<Int>()
    var steals = 0
        private set
    var yields = 0
        private set
    /** True when REK gave up for this call; reopen only after other captures end. */
    var blocked = false
        private set

    /**
     * @param others other apps' active captures: session id to "silenced by Android" (null if unknown)
     * @return time at which REK may reopen its microphone if it must release it now, else null
     */
    fun evaluate(now: Long, others: Map<Int, Boolean?>, micOpen: Boolean, enteredCall: Boolean): Long? {
        val sessions = others.keys
        if (!primed) { primed = true; known = sessions; return null }
        val appeared = sessions.any { it !in known }
        known = sessions
        if (!micOpen) return null
        if (others.values.any { it == true }) {
            steals++
            if (steals > maxSteals) { blocked = true; return Long.MAX_VALUE }
            return now + stealBackoffMs
        }
        if (appeared || enteredCall) { yields++; return now + graceMs }
        return null
    }

    /** Called while REK's mic is closed; true when a blocked guard may reopen. */
    fun mayRelease(others: Map<Int, Boolean?>): Boolean {
        if (blocked && others.isEmpty()) { blocked = false; steals = 0; return true }
        return false
    }
}

/** Game voice chat takes precedence over recording. Normal apps do not retry
 * while another physical microphone is active. A privileged/accessible capture
 * may share after a short grace period, but stops retrying after any conflict.
 * Only anonymous session IDs and silenced flags are examined, never app names.
 */
internal class MicCoexistenceGuard(private val allowConcurrent:Boolean,private val graceMs:Long=1200L) {
    private var known=emptySet<Int>()
    private var wasInCall=false
    private var resumeAt=0L
    var blocked=false
        private set
    var yields=0
        private set
    var reason="ready"
        private set
    private var selfRetryUsed=false
    fun blockUntilIdle(why:String="microphone unavailable"){
        if(!blocked)yields++
        blocked=true
        reason=why
    }
    /** One non-privacy-sensitive alternate input; never retry if the game was silenced. */
    fun retrySelfSilenced(now:Long,others:Map<Int,Boolean>?):Boolean{
        if(!allowConcurrent||blocked||selfRetryUsed||others.isNullOrEmpty()||others.values.any{it})return false
        selfRetryUsed=true
        yields++
        resumeAt=now+graceMs
        reason="REK silenced: one alternate source attempt"
        return true
    }
    fun mayCapture(now:Long,others:Map<Int,Boolean>?,inCall:Boolean,
                   authorizedVoip:Boolean=false,healthyInput:Boolean=false):Boolean {
        val sessions=others?.keys.orEmpty()
        val active=sessions.isNotEmpty()||inCall
        // Empty session list is NOT proof that another microphone is healthy.
        val unlisted=allowConcurrent&&authorizedVoip&&inCall&&others!=null&&sessions.isEmpty()
        val fresh=sessions.any{it !in known}||(inCall&&!wasInCall)
        if(others!=null)known=sessions
        wasInCall=inCall
        when{
            others?.values?.any{it}==true->blockUntilIdle("another microphone reported silenced")
            !allowConcurrent&&active->blockUntilIdle("ordinary capture: game has priority")
            inCall&&sessions.isEmpty()&&!unlisted->blockUntilIdle("call mode without visible external input")
        }
        if(blocked){
            if(active||others==null)return false
            blocked=false
            selfRetryUsed=false
            resumeAt=now+graceMs
            reason="external microphone ended; recovery grace"
        }else if(fresh){
            // Preserve an already healthy non-private authorized input. A cold
            // start still gives the voice app its normal grace period.
            if(!(unlisted&&healthyInput)){
                yields++
                resumeAt=maxOf(resumeAt,now+graceMs)
                reason="new external microphone; grace"
            }
        }else if(!active&&others!=null)selfRetryUsed=false
        val allowed=now>=resumeAt
        if(allowed)reason=if(unlisted)"authorized VoIP input; external input unverified" else "capture permitted"
        return allowed
    }
}


/** Enter Call immediately, return to Solo after stable idle. Unknown is not idle. */
internal class SmartMicMode(private val idleGraceMs:Long=1200L){
    var communication=false
        private set
    private var idleSince:Long?=null
    fun observe(now:Long,active:Boolean?):Boolean{
        when(active){
            true->{communication=true;idleSince=null}
            null->{idleSince=null}
            false->if(communication){
                val since=idleSince?:now.also{idleSince=it}
                if(now-since>=idleGraceMs){communication=false;idleSince=null}
            }
        }
        return communication
    }
}


/** Optional per-recording backend selection. No privilege elevation or dual input. */
internal object HybridMicPolicy {
    fun select(requested:Boolean,mic:Boolean,playback:Boolean,shellConnected:Boolean,accessibilityConnected:Boolean,visibleControls:Boolean):Boolean =
        requested && mic && playback && shellConnected && accessibilityConnected && visibleControls
    fun share(authorizedControls:Boolean,telephony:Boolean,configurationKnown:Boolean):Boolean =
        authorizedControls && !telephony && configurationKnown
}
