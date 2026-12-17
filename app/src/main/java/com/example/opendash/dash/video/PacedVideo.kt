package com.example.opendash.dash.video

import kotlinx.coroutines.channels.Channel
import kotlin.math.max

data class EncodedAccessUnit(val nals: List<ByteArray>, val ptsUs: Long, val key: Boolean, val queuedMs: Long) {
    val bytes: Int = nals.sumOf { it.size }
}

/** Bounded FIFO. Never discard only a dependency frame and then send dependent P frames. */
class PacedVideoQueue(private val capacity: Int = 3) {
    data class Entry(val unit: EncodedAccessUnit, val epoch: Long)
    private val queue = ArrayDeque<Entry>()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var epoch=0L
    private var waitingForKey=true
    private var drops=0L
    private var resets=0L

    /** Returns true when the encoder should request a new IDR. */
    @Synchronized fun offer(unit:EncodedAccessUnit):Boolean {
        if(waitingForKey && !unit.key) { drops++; return false }
        var request=false
        if(queue.size>=capacity) {
            drops+=queue.size; queue.clear(); epoch++; resets++
            waitingForKey=true
            if(!unit.key) { drops++; request=true }
        }
        if(!waitingForKey || unit.key) {
            waitingForKey=false
            queue.addLast(Entry(unit,epoch))
            wake.trySend(Unit)
        }
        return request
    }
    @Synchronized fun poll():Entry? = queue.removeFirstOrNull()
    suspend fun take():Entry {
        while(true) { poll()?.let { return it }; wake.receive() }
    }
    @Synchronized fun isCurrent(entry:Entry) = entry.epoch==epoch
    @Synchronized fun reset() {
        drops+=queue.size; queue.clear(); epoch++; waitingForKey=true
    }
    @Synchronized fun counters():Pair<Long,Long> = drops to resets
}

/** RTP clock derived from codec presentation time, rebasing on encoder restart. */
class VideoRtpClock {
    private var previous:Long?=null
    private var ticks=0L
    fun next(ptsUs:Long, fps:Int):Long {
        val old=previous
        if(old!=null) {
            val delta=ptsUs-old
            val use=if(delta in 1L..5_000_000L) delta else 1_000_000L/fps.coerceAtLeast(1)
            ticks+=max(1L,use*9L/100L)
        }
        previous=ptsUs
        return ticks
    }
}

/** Monotonic send cadence. A long pause never creates a right to send a burst. */
object VideoSendCadence {
    fun delayMs(previousStart:Long,now:Long,fps:Int):Long {
        if(previousStart<0L) return 0L
        val period=1000L/fps.coerceAtLeast(1)
        // Small tolerance for millisecond scheduler rounding; not a higher FPS profile.
        val gap=(period-minOf(2L,period/12)).coerceAtLeast(1L)
        return (previousStart+gap-now).coerceAtLeast(0L)
    }
}

data class IntervalSummary(val mean:Float=0f,val worst:Long=0L,val count:Int=0)
class FrameIntervalWindow {
    private var last=-1L
    private var sum=0L
    private var max=0L
    private var n=0
    @Synchronized fun record(now:Long) {
        if(last>=0L && now>=last) {
            val value=now-last
            sum+=value; max=maxOf(max,value); n++
        }
        last=now
    }
    @Synchronized fun snapshot():IntervalSummary {
        val out=IntervalSummary(if(n==0) 0f else sum.toFloat()/n,max,n)
        sum=0; max=0; n=0
        return out
    }
    @Synchronized fun reset() { last=-1; sum=0; max=0; n=0 }
}

data class VideoDiagnostics(
    val rendered:IntervalSummary=IntervalSummary(),
    val encoded:IntervalSummary=IntervalSummary(),
    val sent:IntervalSummary=IntervalSummary(),
    val confirmed:IntervalSummary=IntervalSummary(),
    val sentFps:Float=0f,
    val worstRenderMs:Long=0L,
    val worstSendMs:Long=0L,
    val worstQueueMs:Long=0L,
    val lastIdrBytes:Int=0,
    val dropped:Long=0L,
    val resyncs:Long=0L,
)
