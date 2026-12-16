package com.example.opendash.dash.map

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import com.example.opendash.dash.nav.GeoPoint
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

data class RadarStatus(
    val lastUpdated: Long = 0L,
    val cttuUpdated: Long = 0L,
    val count: Int = 0,
    val busy: Boolean = false,
    val notice: String = "Aguardando localização",
)

/** On-device, bounded persistent cache; one low-priority refresh at a time, never on render thread. */
class RadarRepository(context: Context, private val scope: CoroutineScope) {
    private val db = Cache(context.applicationContext)
    private val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val _status = MutableStateFlow(RadarStatus())
    val updates = _status.asStateFlow()
    var status: RadarStatus
        get() = _status.value
        private set(value) { _status.value=value }
    @Volatile var points: List<RadarPoint> = emptyList()
        private set
    private var job: Job? = null
    private var lastKeys = ""
    private var lastCheck = -60_000L
    // Only touched by the single IO job; failed services back off independently.
    private val retryAt = mutableMapOf<String,Long>()
    private var lastOsmNetwork = -60_000L

    /** Call from the main dispatcher, on a low-frequency location loop; never changes GPS or FPS. */
    fun request(center: GeoPoint, ahead: GeoPoint?, automatic: Boolean, force: Boolean = false) {
        if (!RadarLogic.valid(center.lat, center.lng) || job?.isActive == true) return
        val current = RadarRegion.at(center.lat,center.lng)
        val next = ahead?.takeIf { RadarLogic.valid(it.lat,it.lng) }?.let { RadarRegion.at(it.lat,it.lng) }
            ?.takeIf { it != current }
        val nearRecife = listOfNotNull(center,ahead).any { GeoPoint.distMeters(it,GeoPoint(-8.05,-34.9)) < 100_000 }
        val keys = current.key + "|" + next?.key.orEmpty() + "|" + nearRecife + "|" + automatic
        val mono = SystemClock.elapsedRealtime()
        if (!force && keys == lastKeys && mono-lastCheck < 60_000L) return
        lastKeys = keys
        lastCheck = mono
        status = status.copy(busy=true,notice="Verificando cache")
        job = scope.launch(Dispatchers.IO) {
            try {
                val now = System.currentTimeMillis()
                val regions = listOfNotNull(current,next)
                val prior = points
                val local = regions.associate { it.key to db.read(it.key) }.toMutableMap()
                var cttu = if(nearRecife) db.read("cttu") else null
                fun publish(notice: String, busy: Boolean) {
                    val osm = local.values.filterNotNull().flatMap { it.points } +
                        (if(local[current.key] == null) prior.filter { it.source == "OSM" &&
                            GeoPoint.distMeters(center,GeoPoint(it.lat,it.lng)) <= 50_000 } else emptyList())
                    points = RadarLogic.merge(osm,cttu?.points.orEmpty())
                    status = RadarStatus(local[current.key]?.updated ?: 0L,cttu?.updated ?: 0L,points.size,busy,notice)
                }
                publish("Cache local",automatic || force)
                var failed = false
                var deferred = false
                if (automatic || force) {
                    for (region in regions) {
                        if (!force && !RadarLogic.stale(local[region.key]?.updated ?: 0L,now,RadarLogic.DAY_MS)) continue
                        val result = download(region.key) { fetchOsm(region) }
                        when {
                            result == null -> deferred = true
                            result.isFailure -> failed = true
                            else -> {
                                val saved = Entry(System.currentTimeMillis(),result.getOrThrow())
                                db.write(region.key,saved); local[region.key]=saved
                                publish("Atualizando radares",true)
                            }
                        }
                    }
                    if (nearRecife && (force || RadarLogic.stale(cttu?.updated ?: 0L,now,RadarLogic.WEEK_MS))) {
                        val result = download("cttu") { fetchCttu() }
                        when {
                            result == null -> deferred=true
                            result.isFailure -> failed=true
                            else -> { val saved=Entry(System.currentTimeMillis(),result.getOrThrow()); db.write("cttu",saved); cttu=saved }
                        }
                    }
                }
                val notice = when {
                    failed -> "Falha na consulta; dados anteriores preservados"
                    deferred -> "Aguardando próxima consulta"
                    local[current.key] == null && cttu == null -> "Ainda sem dados desta área"
                    else -> "Base local disponível"
                }
                publish(notice,false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status=status.copy(busy=false,notice="Não foi possível atualizar; cache preservado")
            } finally {
                if (status.busy) status=status.copy(busy=false)
            }
        }
    }

    private suspend fun download(key:String, fetch:()->List<RadarPoint>): Result<List<RadarPoint>>? {
        val now=SystemClock.elapsedRealtime()
        if (now < (retryAt[key] ?: 0L) || (key.startsWith("osm:") && now-lastOsmNetwork < 30_000L)) return null
        currentCoroutineContext().ensureActive()
        if(key.startsWith("osm:")) lastOsmNetwork=now
        return try {
            val data=fetch()
            currentCoroutineContext().ensureActive()
            retryAt.remove(key)
            Result.success(data)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            if(retryAt.size>80) retryAt.clear()
            retryAt[key]=SystemClock.elapsedRealtime()+600_000L
            Result.failure(e)
        }
    }

    private fun fetchOsm(region: RadarRegion):List<RadarPoint> {
        val q=String.format(Locale.US,
            "[out:json][timeout:20];node[\"highway\"=\"speed_camera\"](around:50000,%.5f,%.5f);out body;",region.lat,region.lng)
        val url="https://overpass-api.de/api/interpreter?data="+URLEncoder.encode(q,"UTF-8")
        val doc=JSONObject(get(url))
        require(!doc.has("remark")) // Do not replace valid cache with a partial response.
        val nodes=doc.getJSONArray("elements")
        return buildList {
            for(i in 0 until nodes.length()) {
                val n=nodes.getJSONObject(i)
                val lat=n.optDouble("lat"); val lng=n.optDouble("lon")
                if(!RadarLogic.valid(lat,lng)) continue
                add(RadarPoint("osm:"+n.getLong("id"),lat,lng,RadarLogic.limit(n.optJSONObject("tags")?.optString("maxspeed")),"OSM"))
            }
        }
    }

    private fun fetchCttu():List<RadarPoint> {
        // Published ODbL resource and field names (CKAN data dictionary).
        val doc=JSONObject(get("https://dados.recife.pe.gov.br/api/3/action/datastore_search?resource_id=36c2b47b-f439-4895-8b65-3f3dda36a4a7&limit=1000"))
        require(doc.getBoolean("success"))
        val result=doc.getJSONObject("result")
        val rows=result.getJSONArray("records")
        require(rows.length()>0 && result.getInt("total")<=rows.length())
        val data=buildList {
            for(i in 0 until rows.length()) {
                val row=rows.getJSONObject(i)
                val lat=row.optDouble("latitude"); val lng=row.optDouble("longitude")
                val kind=row.optString("tipo_equipamento").lowercase(Locale.ROOT)
                val limit=RadarLogic.limit(row.optString("velocidade_fiscalizada"))
                if(!RadarLogic.valid(lat,lng) || lat !in -9.0..-7.0 || lng !in -36.0..-34.0) continue
                if(limit==null && listOf("radar","lombada","velocidade","fotossensor","foto sensor","foto-sensor").none { kind.contains(it) }) continue
                add(RadarPoint("cttu:"+row.getInt("_id"),lat,lng,limit,"CTTU"))
            }
        }
        require(data.isNotEmpty())
        return data
    }

    @Suppress("DEPRECATION")
    private fun get(address:String):String {
        // Same validated internet path used by the map; dashboard Wi-Fi is local only.
        val network=cm.allNetworks.firstOrNull { n ->
            cm.getNetworkCapabilities(n)?.let {
                it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            } == true
        } ?: error("Sem internet validada")
        val conn=network.openConnection(URL(address)) as HttpURLConnection
        try {
            conn.connectTimeout=6000; conn.readTimeout=25000
            conn.setRequestProperty("User-Agent","HimalayanConnect450/0.21 (+https://github.com/lucassbranda/tripper)")
            require(conn.responseCode==200)
            return conn.inputStream.use { input ->
                val out=java.io.ByteArrayOutputStream()
                val buffer=ByteArray(8192)
                while(true) {
                    val read=input.read(buffer); if(read<0) break
                    require(out.size()+read<=4*1024*1024)
                    out.write(buffer,0,read)
                }
                out.toString("UTF-8")
            }
        } finally { conn.disconnect() }
    }

    private data class Entry(val updated:Long,val points:List<RadarPoint>)
    private class Cache(context:Context):SQLiteOpenHelper(context,"radars_v1.db",null,1) {
        override fun onCreate(d:SQLiteDatabase) {
            d.execSQL("CREATE TABLE region (key TEXT PRIMARY KEY, updated INTEGER NOT NULL, data TEXT NOT NULL)")
        }
        override fun onUpgrade(d:SQLiteDatabase,oldVersion:Int,newVersion:Int) = Unit
        fun read(key:String):Entry? = readableDatabase.query("region",arrayOf("updated","data"),"key=?",arrayOf(key),null,null,null).use { c ->
            if(!c.moveToFirst()) null else {
                val arr=JSONArray(c.getString(1))
                val pts=buildList {
                    for(i in 0 until arr.length()) {
                        val p=arr.getJSONObject(i)
                        add(RadarPoint(p.getString("id"),p.getDouble("lat"),p.getDouble("lng"),
                            if(p.isNull("limit")) null else p.getInt("limit"),p.getString("source")))
                    }
                }
                Entry(c.getLong(0),pts)
            }
        }
        fun write(key:String,entry:Entry) {
            val arr=JSONArray()
            for(p in entry.points) arr.put(JSONObject().put("id",p.id).put("lat",p.lat).put("lng",p.lng)
                .put("limit",p.limit ?: JSONObject.NULL).put("source",p.source))
            val values=ContentValues().apply { put("key",key); put("updated",entry.updated); put("data",arr.toString()) }
            writableDatabase.insertWithOnConflict("region",null,values,SQLiteDatabase.CONFLICT_REPLACE)
            // Bound regional storage; preserve the separate official dataset.
            writableDatabase.execSQL("DELETE FROM region WHERE key LIKE 'osm:%' AND key NOT IN (SELECT key FROM region WHERE key LIKE 'osm:%' ORDER BY updated DESC LIMIT 40)")
        }
    }
}
