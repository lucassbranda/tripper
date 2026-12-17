package com.example.opendash.dash.video

import com.example.opendash.dash.map.MotionInterpolator
import kotlin.math.*

/** A display-only trajectory. Never published to LocationTracker, routing or recording. */
class TrialDrive(private val interpolate:Boolean, adaptive:Boolean) {
    data class Pose(val lat:Double,val lng:Double,val heading:Float)
    private val motion=MotionInterpolator().apply { adaptiveMotion=adaptive }
    private var lastFix=-1L
    private var lastTime=-1L
    private var heading=0f
    fun exact(ms:Long):Pose {
        val t=ms.coerceIn(0,30000)/1000.0
        val speed=15.0
        val angle=(t-10).coerceIn(0.0,10.0)*PI/20
        val radius=speed*20/PI
        val north=min(t,10.0)*speed+radius*sin(angle)
        val east=radius*(1-cos(angle))+max(t-20,0.0)*speed
        return Pose(-8.063+north/111195.0,-34.88+east/(111195.0*cos(Math.toRadians(-8.063))),Math.toDegrees(angle).toFloat())
    }
    fun sample(ms:Long):Pose {
        if(!interpolate) return exact(ms)
        val fix=ms/1000*1000
        val p=exact(fix)
        if(lastFix!=fix) {
            lastFix=fix
            motion.accept(p.lat,p.lng,15.0,p.heading.toDouble(),4.0,ms,ms-fix)
        }
        val point=motion.position(ms)!!
        val dh=p.heading-heading
        val tau=if(abs(dh)>25f) 0.08 else if(abs(dh)>8f) 0.12 else 0.20
        heading+=dh*(1-exp(-((ms-lastTime)/1000.0).coerceIn(0.0,0.5)/tau)).toFloat()
        lastTime=ms
        return Pose(point.lat,point.lng,heading)
    }
}

class TrialLog(val mode:Int,val start:Long,val fps:Int,val zoom:Int,val adaptive:Boolean) {
    val drive=TrialDrive(mode==4,adaptive)
    private class Series {
        var last=-1L
        val gaps=ArrayList<Long>()
        var peakAt=0L
        var peak=-1L
        fun add(time:Long) {
            if(last>=0 && time>=last) {
                val gap=time-last
                gaps.add(gap)
                if(gap>peak) {peak=gap; peakAt=time}
            }
            last=time
        }
        fun describe(start:Long,fps:Int):String {
            if(gaps.isEmpty()) return "sem intervalos"
            val a=gaps.sorted()
            return "n=${a.size}, média ${a.average().roundToInt()}, p95 ${a[ceil(a.size*0.95).toInt()-1]}, máx ${a.last()} ms em ${peakAt-start} ms, >1,5× alvo ${a.count { it*fps>1500 }}"
        }
    }
    private val series=Array(4){Series()}
    private var drawn=0
    private var missing=0
    private var worstDraw=0L
    private var queueMax=0L
    private var idrMax=0
    private var idrCount=0
    private var slowSend=0L
    private var errors=0
    private var previousPose:TrialDrive.Pose?=null
    private var previousTime=0L
    private var minSpeed=Double.MAX_VALUE
    private var maxSpeed=0.0
    private var countSpeed=0
    private var lowFps=Int.MAX_VALUE
    private var highFps=0
    @Synchronized fun pose(ms:Long):TrialDrive.Pose {
        val p=drive.sample(ms)
        val old=previousPose
        if(old!=null && ms>previousTime) {
            val speed=hypot(p.lat-old.lat,(p.lng-old.lng)*cos(Math.toRadians(p.lat)))*111195000/(ms-previousTime)
            minSpeed=min(minSpeed,speed); maxSpeed=max(maxSpeed,speed); countSpeed++
        }
        previousPose=p; previousTime=ms
        return p
    }
    @Synchronized fun render(at:Long,cost:Long,miss:Boolean,target:Int) {
        series[0].add(at); drawn++; if(miss) missing++
        worstDraw=max(worstDraw,cost)
        lowFps=min(lowFps,target); highFps=max(highFps,target)
    }
    @Synchronized fun encode(at:Long) {series[1].add(at)}
    @Synchronized fun ack(at:Long) {series[3].add(at)}
    @Synchronized fun send(at:Long,delay:Long,cost:Long,bytes:Int,key:Boolean,failed:Boolean) {
        series[2].add(at); queueMax=max(queueMax,delay); slowSend=max(slowSend,cost)
        if(key) {idrCount++; idrMax=max(idrMax,bytes)}
        if(failed) errors++
    }
    @Synchronized fun report(end:Long,reason:String,drops:Long,resync:Long):String = buildString {
        appendLine("V0.23 • Teste ${" ABCD"[mode]} • ${end-start} ms • $reason")
        appendLine("Perfil $fps FPS • alvo observado ${if(drawn>0) lowFps else 0}–$highFps • zoom inicial $zoom • adaptativo $adaptive")
        listOf("Desenho","Encoder","RTP","ACK").forEachIndexed { i,label -> appendLine("$label: ${series[i].describe(start,fps)}") }
        appendLine("Quadros com mapa incompleto ou substituído $missing/$drawn • pior desenho $worstDraw ms")
        appendLine("Fila máx $queueMax ms • envio máx $slowSend ms • IDR $idrCount (máx $idrMax bytes) • falhas locais $errors • descartes $drops • resync $resync")
        if(countSpeed>0) appendLine("Movimento visual %.1f–%.1f m/s (esperado 15)".format(minSpeed,maxSpeed))
    }
}
