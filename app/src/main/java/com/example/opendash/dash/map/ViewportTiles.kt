package com.example.opendash.dash.map

/** Pure geometry; no IO. Candidate order is recomputed only on tile-range changes. */
data class TileCoord(val x: Int, val y: Int)
data class TileRange(val zoom: Int, val minX: Int, val minY: Int, val maxX: Int, val maxY: Int,
                     val centerX: Int, val centerY: Int) {
    fun ordered(): List<TileCoord> {
        val limit = 1 shl zoom
        return buildList {
            for (x in minX..maxX) for (y in maxOf(0,minY)..minOf(maxY,limit-1)) add(TileCoord(x,y))
        }.sortedBy { val dx=it.x.toLong()-centerX; val dy=it.y.toLong()-centerY; dx*dx+dy*dy }
    }
}
object TileGeometry {
    fun key(z: Int, x: Int, y: Int): String {
        val max=1 shl z
        return "$z/${Math.floorMod(x,max)}/$y"
    }
    fun requestKey(z: Int, x: Int, y: Int): String {
        val shift=(z-19).coerceAtLeast(0)
        return key(z-shift, x shr shift, y shr shift)
    }
    fun child(x: Int,y: Int,dx: Int,dy: Int,depth: Int): TileCoord {
        val scale=1 shl depth
        return TileCoord(x*scale+dx,y*scale+dy)
    }
}
