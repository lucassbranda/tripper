package com.example.opendash.dash.map

import kotlin.math.*

data class RadarAlertStyle(val sizePercent:Int=100,val horizontal:Int=50,val vertical:Int=90) {
    fun clamped()=RadarAlertStyle(sizePercent.coerceIn(60,160),horizontal.coerceIn(0,100),vertical.coerceIn(0,100))
}
data class RadarAlertBounds(val cx:Float,val cy:Float,val halfW:Float,val halfH:Float,val scale:Float)

/** Keep every corner inside the round viewing area and out of the attribution strip. */
object RadarAlertLayout {
    fun bounds(w:Float,h:Float,baseWidth:Float,baseHeight:Float,style:RadarAlertStyle):RadarAlertBounds {
        val p=style.clamped()
        val radius=min(w,h)*0.47f
        val scale=min(p.sizePercent/100f, min(radius*1.68f/baseWidth.coerceAtLeast(1f), radius*0.45f/baseHeight.coerceAtLeast(1f)))
        val hw=baseWidth*scale/2f
        val hh=baseHeight*scale/2f
        val maxDy=(sqrt((radius*radius-hw*hw).coerceAtLeast(0f))-hh).coerceAtLeast(0f)
        val minY=max(h/2-maxDy,38f+hh)
        val maxY=min(h/2+maxDy,h-24f-hh).coerceAtLeast(minY)
        val cy=minY+(maxY-minY)*(p.vertical/100f)
        val farY=abs(cy-h/2)+hh
        val maxDx=(sqrt((radius*radius-farY*farY).coerceAtLeast(0f))-hw).coerceAtLeast(0f)
        val cx=w/2f+maxDx*(p.horizontal/50f-1f)
        return RadarAlertBounds(cx,cy,hw,hh,scale)
    }
}
