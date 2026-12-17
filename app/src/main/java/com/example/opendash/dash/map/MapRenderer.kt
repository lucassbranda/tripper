package com.example.opendash.dash.map

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import com.example.opendash.dash.nav.GeoPoint

/**
 * Draws the navigation frame for the Tripper Dash (526 × 300).
 *
 * Layers: OSM raster tiles (optional cached GPU color filter) → road route polyline
 * → destination pin → rider marker → top banner (name + remaining) → maneuver chip.
 * Optional heading-up rotation. Paint/Path/Rect objects are reused across frames
 * to avoid per-frame allocation churn.
 */
class MapRenderer(private val tiles: TileProvider) {

    data class Frame(
        val centerLat: Double,
        val centerLng: Double,
        val zoom: Int,
        val panX: Float = 0f,
        val panY: Float = 0f,
        val headingUp: Boolean = false,
        val heading: Float = 0f,           // travel bearing, degrees
        val riderLat: Double? = null,
        val riderLng: Double? = null,
        val destLat: Double? = null,
        val destLng: Double? = null,
        val destName: String? = null,
        val route: List<GeoPoint> = emptyList(),
        val maneuverText: String? = null,  // e.g. "Turn left · 400 m"
        val remainingText: String? = null, // e.g. "186 km"
        val tilt3d: Boolean = false,       // perspective 3D view (nav heading-up only)
        val etaPrimary: String? = null,    // big glance value, e.g. "24 min" (nav only)
        val etaSecondary: String? = null,  // smaller line, e.g. "18 km · 13:32"
        val gpsWeak: Boolean = false,
        val gpsLost: Boolean = false,
        val darkTheme: Boolean = false,
        val radars: RadarDisplay = RadarDisplay(),
        val radarAlertStyle: RadarAlertStyle = RadarAlertStyle(),
    )

    private val bgColor = Color.rgb(229, 227, 223)
    private val darkBgColor = Color.rgb(25, 28, 33)
    private val darkRouteBlue = Color.rgb(92, 172, 255)
    private val routeBlue = Color.rgb(66, 133, 244)  // Google Maps directions blue (#4285F4)
    private val googleRed = Color.rgb(234, 67, 53)   // Google destination pin red (#EA4335)

    private val tilePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    // A single immutable filter, reused by the existing hardware canvas. The
    // downloaded raster and its parent/child fallbacks share the same tile cache.
    // No CPU pixel conversion, extra bitmap, request, or cache reset at theme switch.
    // Low saturation negative palette: pale land -> dark slate, dark labels -> light.
    private val darkFilter = ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
        -0.27f,-0.53f,-0.10f,0f,235f,
        -0.25f,-0.51f,-0.14f,0f,240f,
        -0.23f,-0.48f,-0.19f,0f,247f,
         0f,0f,0f,1f,0f
    )))
    private var appliedDark: Boolean? = null
    private fun applyTheme(dark: Boolean) {
        if (appliedDark == dark) return
        appliedDark = dark
        tilePaint.colorFilter = if (dark) darkFilter else null
        routeCasing.color = if (dark) Color.rgb(13,23,38) else Color.WHITE
        routePaint.color = if (dark) darkRouteBlue else routeBlue
        standbyPaint.color = if (dark) Color.rgb(226,232,240) else Color.rgb(60,64,67)
        attributionPaint.color = if (dark) Color.rgb(224,231,239) else Color.rgb(35,40,45)
        attributionBg.color = if (dark) Color.argb(225,18,22,28) else Color.argb(225,255,255,255)
    }
    private val routeCasing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; style = Paint.Style.STROKE
        strokeWidth = 11f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val routePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = routeBlue; style = Paint.Style.STROKE
        strokeWidth = 6f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val dotPaint     = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint    = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 22f; isFakeBoldText = true }
    private val subTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = routeBlue; textSize = 19f; isFakeBoldText = true }
    private val bannerPaint  = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(215, 13, 15, 17) }
    private val standbyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(60, 64, 67); textSize = 22f; isFakeBoldText = true }

    // ETA pill (drawn in screen space, bottom-centre, inside the round safe zone)
    private val etaBgPaint     = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(232, 20, 22, 26) }
    private val etaBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(46, 255, 255, 255); style = Paint.Style.STROKE; strokeWidth = 1.5f }
    private val etaBigPaint    = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(126, 217, 87); textSize = 20f; isFakeBoldText = true; textAlign = Paint.Align.CENTER }   // Google-nav green
    private val etaSmallPaint  = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(196, 201, 208); textSize = 12f; textAlign = Paint.Align.CENTER }
    private val gpsPillText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 13f
        isFakeBoldText = true
        textAlign = Paint.Align.CENTER
    }

    private val attributionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(35, 40, 45); textSize = 11f; textAlign = Paint.Align.CENTER }
    private val attributionBg = Paint().apply { color = Color.argb(225, 255, 255, 255) }

    // Reused across frames
    private val routePath = Path()
    private val parentSrc = Rect()
    private val childDst = RectF()
    private var tileRange: TileRange? = null
    private var orderedTiles: List<TileCoord> = emptyList()
    private var cachedRoute: List<GeoPoint>? = null
    private var cachedZoom = -1
    private var routeAnchorX = 0.0
    private var routeAnchorY = 0.0
    private val riderPath = Path()
    private val tmpRect = RectF()
    private val pillRect = RectF()
    private val textBounds = Rect()
    private val tiltMatrix = Matrix()
    private val tiltSrc = FloatArray(8)
    private val tiltDst = FloatArray(8)
    private data class ProjectedRadar(val x: Double, val y: Double, val label: String)
    private var radarList: List<RadarPoint>? = null
    private var radarZoom = -1
    private var radarProjected: List<ProjectedRadar> = emptyList()
    private var radarCredit = "© OpenStreetMap contributors"
    private var cachedRadarAlert: RadarAlert? = null
    private var cachedRadarText = ""
    private val radarInk = Paint(Paint.ANTI_ALIAS_FLAG)
    private val radarText = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign=Paint.Align.CENTER; isFakeBoldText=true; textSize=10f }
    private val radarAlertText = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign=Paint.Align.CENTER; isFakeBoldText=true; textSize=13f }
    private val radarX = FloatArray(24)
    private val radarY = FloatArray(24)

    /** Reproject georeferenced cached tiles, never a screenshot with stale positions.
     * Parent covers zoom-in; children cover zoom-out, with parent behind partial coverage.
     * Look only in RAM; no new network requests or bitmap creation for the fallback. */
    private fun drawCachedFallback(canvas: Canvas, z: Int, x: Int, y: Int) {
        for (delta in 1..minOf(3,z)) {
            val scale=1 shl delta
            val parent=tiles.cached(z-delta,Math.floorDiv(x,scale),Math.floorDiv(y,scale)) ?: continue
            val px=Math.floorMod(x,scale); val py=Math.floorMod(y,scale)
            parentSrc.set(px*parent.width/scale,py*parent.height/scale,
                (px+1)*parent.width/scale,(py+1)*parent.height/scale)
            canvas.drawBitmap(parent,parentSrc,tmpRect,tilePaint)
            break
        }
        if (z>=19) return
        val half=tmpRect.width()/2f
        for (dy in 0..1) for (dx in 0..1) {
            val child=TileGeometry.child(x,y,dx,dy,1)
            val l=tmpRect.left+dx*half; val t=tmpRect.top+dy*half
            val bmp=tiles.cached(z+1,child.x,child.y)
            if (bmp!=null) {
                childDst.set(l,t,l+half,t+half)
                canvas.drawBitmap(bmp,null,childDst,tilePaint)
            } else if (z<18) {
                val quarter=half/2f
                for (gy in 0..1) for (gx in 0..1) {
                    val grand=TileGeometry.child(child.x,child.y,gx,gy,1)
                    val cached=tiles.cached(z+2,grand.x,grand.y) ?: continue
                    val gl=l+gx*quarter; val gt=t+gy*quarter
                    childDst.set(gl,gt,gl+quarter,gt+quarter)
                    canvas.drawBitmap(cached,null,childDst,tilePaint)
                }
            }
        }
    }

    var missingTile=false
        private set
    fun draw(canvas: Canvas, f: Frame) {
        missingTile=false
        val w = canvas.width
        val h = canvas.height
        // drawColor ignores transforms; a rect respects reduced viewport clipping.
        applyTheme(f.darkTheme)
        dotPaint.color = if (f.darkTheme) darkBgColor else bgColor
        canvas.drawRect(0f,0f,w.toFloat(),h.toFloat(),dotPaint)

        val rotate = f.headingUp
        val tilt = rotate && f.tilt3d
        // Nav view: bias the rider toward the lower third so the road AHEAD fills the
        // screen (like Google Maps navigation). 3D pushes it lower still. North-up
        // view keeps the rider centred.
        val pivotY = if (rotate) (if (tilt) h * 0.74f else h * 0.66f) else h / 2f

        val ts = Mercator.TILE_SIZE
        val cx = Mercator.lngToTileX(f.centerLng, f.zoom) * ts + f.panX
        val cy = Mercator.latToTileY(f.centerLat, f.zoom) * ts + f.panY
        val left = cx - w / 2.0
        val top  = cy - pivotY

        fun sx(lng: Double) = (Mercator.lngToTileX(lng, f.zoom) * ts - left).toFloat()
        fun sy(lat: Double) = (Mercator.latToTileY(lat, f.zoom) * ts - top).toFloat()

        if (rotate) {
            canvas.save()
            if (tilt) {
                // Perspective tilt: warp the flat frame into a trapezoid that converges
                // toward the top, so the road ahead recedes into the distance (the
                // Google-Maps 3D look). Near things (rider, bottom) stay ~undistorted;
                // far things (dest, route ahead) shrink, which is exactly right.
                val inset = w * 0.18f
                tiltSrc[0] = 0f;          tiltSrc[1] = 0f
                tiltSrc[2] = w.toFloat(); tiltSrc[3] = 0f
                tiltSrc[4] = w.toFloat(); tiltSrc[5] = h.toFloat()
                tiltSrc[6] = 0f;          tiltSrc[7] = h.toFloat()
                tiltDst[0] = inset;          tiltDst[1] = 0f
                tiltDst[2] = w - inset;      tiltDst[3] = 0f
                tiltDst[4] = w.toFloat();    tiltDst[5] = h.toFloat()
                tiltDst[6] = 0f;             tiltDst[7] = h.toFloat()
                tiltMatrix.setPolyToPoly(tiltSrc, 0, tiltDst, 0, 4)
                canvas.concat(tiltMatrix)
            }
            canvas.rotate(-f.heading, w / 2f, pivotY)
        }

        // ── Tiles (padded when rotating so corners are covered) ──
        val pad = if (rotate) (maxOf(w, h) * 0.45).toInt() else 0
        val range = TileRange(f.zoom,
            kotlin.math.floor((left-pad)/ts).toInt(), kotlin.math.floor((top-pad)/ts).toInt(),
            kotlin.math.floor((left+w+pad)/ts).toInt(), kotlin.math.floor((top+h+pad)/ts).toInt(),
            kotlin.math.floor(cx/ts).toInt(), kotlin.math.floor(cy/ts).toInt())
        if (range != tileRange) {
            tileRange = range
            orderedTiles = range.ordered()
            tiles.updateViewport(f.zoom,orderedTiles)
        }
        for (tile in orderedTiles) {
            val tx=tile.x; val ty=tile.y
            val dstL = (tx * ts - left).toFloat()
            val dstT = (ty * ts - top).toFloat()
            tmpRect.set(dstL, dstT, dstL + ts, dstT + ts)
            // Conservative clip test after rotation/transformation. No request for
            // rectangles wholly outside the actual canvas clip.
            @Suppress("DEPRECATION")
            if (canvas.quickReject(tmpRect, Canvas.EdgeType.AA)) continue
            val bmp = tiles.get(f.zoom, tx, ty)
            if (bmp != null) {
                canvas.drawBitmap(bmp, null, tmpRect, tilePaint)
            } else {
                if(f.zoom<=19 || tiles.cached(19,tx shr 1,ty shr 1)==null) missingTile=true
                drawCachedFallback(canvas,f.zoom,tx,ty)
            }
        }

        // ── Road route polyline ──
        if (f.route.size >= 2) {
            if (cachedRoute !== f.route || cachedZoom != f.zoom) {
                cachedRoute = f.route; cachedZoom = f.zoom
                routeAnchorX = Mercator.lngToTileX(f.route[0].lng, f.zoom) * ts
                routeAnchorY = Mercator.latToTileY(f.route[0].lat, f.zoom) * ts
                routePath.reset(); routePath.moveTo(0f, 0f)
                for (i in 1 until f.route.size) {
                    val p = f.route[i]
                    routePath.lineTo((Mercator.lngToTileX(p.lng, f.zoom) * ts - routeAnchorX).toFloat(),
                        (Mercator.latToTileY(p.lat, f.zoom) * ts - routeAnchorY).toFloat())
                }
            }
            canvas.save()
            canvas.translate((routeAnchorX - left).toFloat(), (routeAnchorY - top).toFloat())
            canvas.drawPath(routePath, routeCasing)
            canvas.drawPath(routePath, routePaint)
            canvas.restore()
        }

        // Radar coordinates are projected only when the GPS-cadence list or zoom changes.
        if (radarList !== f.radars.points || radarZoom != f.zoom) {
            radarList=f.radars.points; radarZoom=f.zoom
            radarCredit=if(f.radars.points.any { it.source=="CTTU" }) "© OpenStreetMap contributors · CTTU Recife" else "© OpenStreetMap contributors"
            radarProjected=f.radars.points.map { p -> ProjectedRadar(
                Mercator.lngToTileX(p.lng,f.zoom)*ts, Mercator.latToTileY(p.lat,f.zoom)*ts,
                p.limit?.toString() ?: "R") }
        }
        var shown = 0
        for (p in radarProjected) {
            if(shown>=radarX.size) break
            val x=(p.x-left).toFloat(); val y=(p.y-top).toFloat()
            tmpRect.set(x-12,y-12,x+12,y+12)
            @Suppress("DEPRECATION")
            if(canvas.quickReject(tmpRect,Canvas.EdgeType.AA)) continue
            var overlap=false
            for(i in 0 until shown) if(kotlin.math.abs(radarX[i]-x)<26 && kotlin.math.abs(radarY[i]-y)<26) { overlap=true; break }
            if(overlap) continue
            radarX[shown]=x; radarY[shown]=y; shown++
            radarInk.color=Color.rgb(202,46,40); canvas.drawCircle(x,y,11f,radarInk)
            radarInk.color=Color.WHITE; canvas.drawCircle(x,y,8.2f,radarInk)
            radarText.color=Color.rgb(35,40,45)
            canvas.save(); if(rotate) canvas.rotate(f.heading,x,y)
            canvas.drawText(p.label,x,y+3.5f,radarText); canvas.restore()
        }

        // ── Destination pin ──
        if (f.destLat != null && f.destLng != null) {
            val dx = sx(f.destLng); val dy = sy(f.destLat)
            // Google-style red destination pin (white ring + red fill).
            dotPaint.color = Color.WHITE; canvas.drawCircle(dx, dy, 12f, dotPaint)
            dotPaint.color = googleRed; canvas.drawCircle(dx, dy, 9f, dotPaint)
            dotPaint.color = Color.WHITE; canvas.drawCircle(dx, dy, 3.5f, dotPaint)
        }

        // ── Rider marker (Google blue) ──
        if (f.riderLat != null && f.riderLng != null) {
            val rx = sx(f.riderLng); val ry = sy(f.riderLat)
            val markerColor = when {
                f.gpsLost -> Color.rgb(150, 154, 160)
                f.gpsWeak -> Color.rgb(251, 188, 5)
                else -> if (f.darkTheme) darkRouteBlue else routeBlue
            }
            dotPaint.color = Color.argb(
                60,
                Color.red(markerColor),
                Color.green(markerColor),
                Color.blue(markerColor),
            )
            canvas.drawCircle(rx, ry, 17f, dotPaint)
            if (rotate) {
                // Heading-up: blue chevron pointing up (travel direction)
                riderPath.reset()
                riderPath.moveTo(rx, ry - 11f)
                riderPath.lineTo(rx - 7f, ry + 7f)
                riderPath.lineTo(rx + 7f, ry + 7f)
                riderPath.close()
                canvas.save(); canvas.rotate(f.heading, rx, ry)
                dotPaint.color = Color.WHITE; canvas.drawCircle(rx, ry, 9f, dotPaint)
                dotPaint.color = markerColor; canvas.drawPath(riderPath, dotPaint)
                canvas.restore()
            } else {
                dotPaint.color = Color.WHITE; canvas.drawCircle(rx, ry, 8f, dotPaint)
                dotPaint.color = markerColor; canvas.drawCircle(rx, ry, 5.5f, dotPaint)
            }
        }

        if (rotate) canvas.restore()

        if (f.gpsLost || f.gpsWeak) {
            val label = if (f.gpsLost) "GPS lost" else "GPS weak"
            gpsPillText.color = if (f.gpsLost) googleRed else Color.rgb(251, 188, 5)
            val font = gpsPillText.fontMetrics
            val textHeight = font.descent - font.ascent
            val pillWidth = gpsPillText.measureText(label) + 28f
            val center = w / 2f
            val top = 14f
            val bottom = top + 12f + textHeight
            pillRect.set(center - pillWidth / 2f, top, center + pillWidth / 2f, bottom)
            val radius = (bottom - top) / 2f
            canvas.drawRoundRect(pillRect, radius, radius, etaBgPaint)
            canvas.drawRoundRect(pillRect, radius, radius, etaBorderPaint)
            canvas.drawText(label, center, top + 6f - font.ascent, gpsPillText)
        }

        f.radars.alert?.let { a ->
            if(cachedRadarAlert!=a) {
                cachedRadarAlert=a
                cachedRadarText="Radar próximo · ${a.distanceM} m" + (a.radar.limit?.let { " · $it km/h" } ?: "")
            }
            radarAlertText.textSize=13f
            val bounds=RadarAlertLayout.bounds(w.toFloat(),h.toFloat(),radarAlertText.measureText(cachedRadarText)+24f,25f,f.radarAlertStyle)
            radarAlertText.textSize=13f*bounds.scale
            radarInk.color=Color.argb(238,32,34,40)
            canvas.drawRoundRect(bounds.cx-bounds.halfW,bounds.cy-bounds.halfH,bounds.cx+bounds.halfW,bounds.cy+bounds.halfH,8f*bounds.scale,8f*bounds.scale,radarInk)
            radarAlertText.color=Color.rgb(255,210,115)
            val fm=radarAlertText.fontMetrics
            canvas.drawText(cachedRadarText,bounds.cx,bounds.cy-(fm.ascent+fm.descent)/2,radarAlertText)
        }
        val credit = radarCredit
        val creditW = attributionPaint.measureText(credit) + 12f
        val creditX = w / 2f
        canvas.drawRoundRect(creditX-creditW/2, h-22f, creditX+creditW/2, h-5f, 4f, 4f, attributionBg)
        canvas.drawText(credit, creditX, h-10f, attributionPaint)

        // No other on-map text overlays — the dash's own widgets show name/turn, and the
        // round bezel clips anything near the top edge.

        // ── Standby when nothing to show (dark text on the light map bg) ──
        if (f.riderLat == null && f.destLat == null) {
            val msg = "OpenDash · waiting for GPS"
            standbyPaint.getTextBounds(msg, 0, msg.length, textBounds)
            canvas.drawText(msg, (w - textBounds.width()) / 2f, h / 2f, standbyPaint)
        }
    }
}
