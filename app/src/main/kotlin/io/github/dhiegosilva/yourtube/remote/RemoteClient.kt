package io.github.dhiegosilva.yourtube.remote

import io.github.dhiegosilva.yourtube.tr

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.SystemClock
import io.github.dhiegosilva.yourtube.App
import io.github.dhiegosilva.yourtube.yt.VideoItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.net.Inet4Address
import java.net.NetworkInterface

/** What plays in the car, as last reported; [position] moves on by itself while playing. */
data class CarState(val kind: String, val item: VideoItem?, val queue: List<VideoItem>, val playing: Boolean, val buffering: Boolean,
                    val pos: Long, val dur: Long, val vol: Int = -1, val volMax: Int = 0, val at: Long = SystemClock.elapsedRealtime()) {
    val idle get() = item == null
    fun position(now: Long = SystemClock.elapsedRealtime()) = if (playing && !buffering) (pos + now - at).let { if (dur > 0) it.coerceAtMost(dur) else it } else pos
}

/**
 * The phone side: finds a car (mDNS, else a scan of the hotspot's /24), pairs with its code, keeps [state] in sync by long polling
 * while a screen is open, and sends commands. With [sending] on, what the user taps in the app plays in the car instead of the phone.
 */
class RemoteClient(private val app: App) {
    class Car(val host: String, val port: Int, val name: String)

    private val _state = MutableStateFlow<CarState?>(null)
    /** null: not connected (or not reachable right now). */
    val state: StateFlow<CarState?> = _state
    private val _reachable = MutableStateFlow(false)
    val reachable: StateFlow<Boolean> = _reachable
    private val scope = CoroutineScope(Dispatchers.IO)
    private var sync: Job? = null
    private var users = 0

    val paired get() = app.prefs.remoteAddr != null && app.prefs.remoteToken != null
    val carName get() = app.prefs.remoteName ?: tr("the car")
    /** "Send to car" mode. */
    var sending: Boolean
        get() = paired && app.prefs.remoteOn
        set(v) { app.prefs.remoteOn = v; if (v) resync() else _state.value = null }

    // ---------------------------------------------------------------- sync while screens are open

    /** Screens call open() in onStart and close() in onStop; the long poll runs only while one is visible. */
    fun open() { users++; if (sending && sync?.isActive != true) startSync() }
    fun close() { users = (users - 1).coerceAtLeast(0); if (users == 0) { sync?.cancel(); sync = null; _reachable.value = false } }
    private fun resync() { sync?.cancel(); sync = null; if (users > 0 && sending) startSync() }

    private fun startSync() {
        sync = scope.launch {
            var since = 0L; var boot = ""
            while (isActive && sending) {
                val r = runCatching { get("/state?since=$since&boot=$boot", 26_000) }
                val j = r.getOrNull()
                if (j == null) { _reachable.value = false; _state.value = null; since = 0; delay(3000); continue }
                _reachable.value = true
                since = j.optLong("v"); boot = j.optString("boot")
                _state.value = parse(j)
            }
        }
    }

    private fun parse(j: JSONObject) = CarState(j.optString("kind", "idle"), j.optJSONObject("item")?.let { Wire.item(it) }, Wire.items(j.optJSONArray("queue")),
        j.optBoolean("playing"), j.optBoolean("buffering"), j.optLong("pos"), j.optLong("dur"), j.optInt("vol", -1), j.optInt("volMax"))

    private fun addr(): Pair<String, Int> { val a = app.prefs.remoteAddr ?: error(tr("No car paired")); return a.substringBeforeLast(':') to (a.substringAfterLast(':').toIntOrNull() ?: Wire.PORT) }

    private fun get(path: String, timeout: Int): JSONObject? {
        val (h, p) = addr()
        val (code, body) = Wire.call(h, p, "GET", path, token = app.prefs.remoteToken, timeoutMs = timeout)
        if (code == 401) { app.prefs.remoteOn = false; return null }
        return if (code == 200) JSONObject(body) else null
    }

    // ---------------------------------------------------------------- commands

    /** Sends a command; [done] gets null or an error text on the main thread. */
    fun send(op: String, extra: JSONObject = JSONObject(), done: (String?) -> Unit = {}) {
        scope.launch {
            val err = runCatching {
                val (h, p) = addr()
                val (code, body) = Wire.call(h, p, "POST", "/cmd", extra.put("op", op).toString(), app.prefs.remoteToken)
                when (code) { 200 -> null; 401 -> tr("{0} no longer knows this phone: connect again", carName); else -> runCatching { JSONObject(body).optString("error") }.getOrNull() ?: tr("Error {0}", code) }
            }.getOrElse { tr("Can't reach {0} (same Wi-Fi or hotspot? YourTube open there?)", carName) }
            withContext(Dispatchers.Main) { done(err) }
        }
    }

    /** Plays [list] from [index] in the car, as songs (music service) or videos (player). Local files stay on this phone. */
    fun play(list: List<VideoItem>, index: Int, music: Boolean, done: (String?) -> Unit) {
        val cur = list.getOrNull(index) ?: return
        // big lists (liked videos): a window around the tapped one keeps the request small
        val from = (index - 50).coerceAtLeast(0); val win = list.subList(from, minOf(list.size, index + 200)).filter { !it.isLocal }
        send("play", JSONObject().put("items", Wire.array(win)).put("index", win.indexOfFirst { it.id == cur.id }.coerceAtLeast(0)).put("kind", if (music) "music" else "video"), done)
    }

    // ---------------------------------------------------------------- finding and pairing

    /** YourTube cars on this network: mDNS answers plus a quick scan of each local /24 (hotspots often block multicast). */
    suspend fun discover(): List<Car> = withContext(Dispatchers.IO) {
        val found = java.util.concurrent.ConcurrentHashMap<String, Car>()
        val mdns = async { nsd(found) }
        val gate = Semaphore(48)
        subnets().flatMap { base -> (1..254).map { "$base.$it" } }.filter { it !in own() }.map { ip ->
            async { gate.withPermit { hello(ip, Wire.PORT, 350)?.let { found[ip] = it } } }
        }.awaitAll()
        mdns.await()
        found.values.sortedBy { it.name }
    }

    private fun own(): Set<String> = runCatching { NetworkInterface.getNetworkInterfaces().toList().flatMap { i -> i.inetAddresses.toList() }.filterIsInstance<Inet4Address>().map { it.hostAddress.orEmpty() }.toSet() }.getOrDefault(emptySet())

    private fun subnets(): Set<String> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
            .flatMap { it.interfaceAddresses }.filter { it.address is Inet4Address && it.networkPrefixLength in 16..30 }
            .map { it.address.hostAddress.orEmpty().substringBeforeLast('.') }.toSet()
    }.getOrDefault(emptySet())

    fun hello(host: String, port: Int, connectMs: Int = 2500): Car? = runCatching {
        val (code, body) = Wire.call(host, port, "GET", "/hello", timeoutMs = 2000, connectMs = connectMs)
        val j = JSONObject(body)
        if (code == 200 && j.optString("app") == "YourTube") Car(host, port, j.optString("name", host)) else null
    }.getOrNull()

    private suspend fun nsd(found: MutableMap<String, Car>) {
        val nsd = app.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
        val queue = java.util.concurrent.LinkedBlockingQueue<NsdServiceInfo>()
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(t: String) {}
            override fun onDiscoveryStopped(t: String) {}
            override fun onStartDiscoveryFailed(t: String, e: Int) {}
            override fun onStopDiscoveryFailed(t: String, e: Int) {}
            override fun onServiceFound(i: NsdServiceInfo) { queue.add(i) }
            override fun onServiceLost(i: NsdServiceInfo) {}
        }
        runCatching { nsd.discoverServices(Wire.NSD_TYPE, NsdManager.PROTOCOL_DNS_SD, l) }.onFailure { return }
        val end = SystemClock.elapsedRealtime() + 3500
        while (SystemClock.elapsedRealtime() < end) {
            val i = withContext(Dispatchers.IO) { queue.poll(200, java.util.concurrent.TimeUnit.MILLISECONDS) } ?: continue
            val r = withTimeoutOrNull(2000) { resolve(nsd, i) } ?: continue
            val host = r.host?.hostAddress ?: continue
            if (host !in found && r.host is Inet4Address) hello(host, r.port)?.let { found[host] = it }
        }
        runCatching { nsd.stopServiceDiscovery(l) }
    }

    @Suppress("DEPRECATION")
    private suspend fun resolve(nsd: NsdManager, i: NsdServiceInfo): NsdServiceInfo? = kotlinx.coroutines.suspendCancellableCoroutine { k ->
        nsd.resolveService(i, object : NsdManager.ResolveListener {
            override fun onResolveFailed(s: NsdServiceInfo, e: Int) { if (k.isActive) k.resumeWith(Result.success(null)) }
            override fun onServiceResolved(s: NsdServiceInfo) { if (k.isActive) k.resumeWith(Result.success(s)) }
        })
    }

    /** Pairs with the code shown in the car's settings; on success "send to car" is switched on. */
    suspend fun pair(car: Car, code: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            val (status, body) = Wire.call(car.host, car.port, "POST", "/pair", JSONObject().put("code", code.trim()).toString())
            val j = JSONObject(body)
            if (status != 200) return@runCatching j.optString("error", tr("Error {0}", status))
            app.prefs.remoteAddr = "${car.host}:${car.port}"; app.prefs.remoteToken = j.getString("token"); app.prefs.remoteName = j.optString("name", car.name)
            app.prefs.remoteOn = true
            withContext(Dispatchers.Main) { resync() }
            null
        }.getOrElse { tr("Can't reach {0}: {1}", car.name, it.message) }
    }

    fun forget() { sync?.cancel(); sync = null; _state.value = null; app.prefs.remoteOn = false; app.prefs.remoteAddr = null; app.prefs.remoteToken = null; app.prefs.remoteName = null }

    /** The car may get another address from the hotspot next time: look for it again by name. */
    suspend fun relocate(): Boolean {
        val name = app.prefs.remoteName ?: return false
        val c = discover().firstOrNull { it.name == name } ?: return false
        app.prefs.remoteAddr = "${c.host}:${c.port}"; withContext(Dispatchers.Main) { resync() }
        return true
    }
}
