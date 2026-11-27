package ch.novusopus.claustrum.guard

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import ch.novusopus.claustrum.block.Geo
import ch.novusopus.claustrum.block.LatLon
import ch.novusopus.claustrum.block.Surroundings
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Where the phone is, for location and Wi-Fi conditions: the latest
 * location fix and the Wi-Fi networks it's connected to. Watched only
 * while some enabled schedule has such a condition and Claustrum has the
 * location permission, and only through Android's own providers: Claustrum
 * asks nothing of any server. The fix stays in memory; only the schedules'
 * own places are ever stored.
 *
 * Everything here runs on the main thread, except [current], which any
 * thread may call.
 */
// Holds the application context only, and only while attached.
@SuppressLint("StaticFieldLeak")
object Signals {
    private const val TAG = "Claustrum"
    /** An older fix counts as no fix: the phone may have moved. */
    private const val FIX_MAX_AGE_MS = 20 * 60_000L
    private const val INTERVAL_MS = 5 * 60_000L
    private const val GPS_INTERVAL_MS = 10 * 60_000L
    /** Moves smaller than this don't wake the guard. */
    private const val NOTIFY_MOVE_M = 25.0
    private const val UNKNOWN_SSID = "\u0000"

    @Volatile private var fix: Location? = null
    private val wifi = ConcurrentHashMap<Network, String>()
    /** Wi-Fi is watched and its first answer is in; until then the networks are unknown. */
    @Volatile private var wifiReady = false

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private var users = 0
    private var app: Context? = null
    private var locationListener: LocationListener? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var notifiedAt: LatLon? = null
    private var notifiedKnown = false
    private val rulesListener: () -> Unit = { app?.let(::refresh) }
    private val markWifiReady = Runnable {
        if (networkCallback != null && !wifiReady) {
            wifiReady = true
            changed()
        }
    }

    /** The surroundings now; unknown parts are null. */
    fun current(): Surroundings {
        val f = fix?.takeIf { ageMs(it) <= FIX_MAX_AGE_MS }
        val names = wifi.values.toList()
        val nets = if (!wifiReady || UNKNOWN_SSID in names) null else names.toSet()
        return Surroundings(f?.let { LatLon(it.latitude, it.longitude) }, nets)
    }

    fun hasLocationPermission(context: Context) =
        context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** "Allow all the time": the guard runs in the background, so it needs this to see the location. */
    fun hasBackgroundLocation(context: Context) = hasLocationPermission(context) &&
        context.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun locationEnabled(context: Context) = context.getSystemService(LocationManager::class.java).isLocationEnabled

    /** The guard (and the notification listener) use the signals while connected. */
    fun attach(context: Context) {
        users++
        if (users == 1) {
            app = context.applicationContext
            RulesStore.addListener(rulesListener)
        }
        refresh(context.applicationContext)
    }

    fun detach() {
        users = (users - 1).coerceAtLeast(0)
        if (users > 0) return
        RulesStore.removeListener(rulesListener)
        app?.let { stopLocation(it); stopWifi(it) }
        app = null
    }

    fun addListener(listener: () -> Unit) = listeners.add(listener)

    fun removeListener(listener: () -> Unit) = listeners.remove(listener)

    /** Starts or stops watching to match what the rules need and what Claustrum may. */
    fun refresh(context: Context) {
        if (users == 0) return
        val rules = RulesStore.get(context)
        if (rules.needsLocation && hasLocationPermission(context)) startLocation(context) else stopLocation(context)
        if (rules.needsWifi) startWifi(context) else stopWifi(context)
    }

    @SuppressLint("MissingPermission") // Checked by hasLocationPermission before every call.
    private fun startLocation(context: Context) {
        if (locationListener != null) return
        val lm = context.getSystemService(LocationManager::class.java)
        val listener = LocationListener { offer(it) }
        try {
            lm.getProviders(true).forEach { p -> lm.getLastKnownLocation(p)?.let(::offer) }
            val balanced = LocationRequest.Builder(INTERVAL_MS)
                .setQuality(LocationRequest.QUALITY_BALANCED_POWER_ACCURACY)
                .setMinUpdateIntervalMillis(60_000)
                .build()
            val network = when {
                lm.hasProvider(LocationManager.FUSED_PROVIDER) -> LocationManager.FUSED_PROVIDER
                lm.hasProvider(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
                else -> null
            }
            network?.let { lm.requestLocationUpdates(it, balanced, context.mainExecutor, listener) }
            // Without network location (GrapheneOS's default), only satellites know: ask them now and then.
            if (!lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) && lm.hasProvider(LocationManager.GPS_PROVIDER)) {
                val gps = LocationRequest.Builder(GPS_INTERVAL_MS).setQuality(LocationRequest.QUALITY_HIGH_ACCURACY).build()
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, gps, context.mainExecutor, listener)
            }
            // Whatever other apps ask for comes for free.
            lm.requestLocationUpdates(LocationManager.PASSIVE_PROVIDER, balanced, context.mainExecutor, listener)
            locationListener = listener
        } catch (e: SecurityException) {
            Log.w(TAG, "location not allowed", e)
            lm.removeUpdates(listener)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "location provider missing", e)
            lm.removeUpdates(listener)
        }
    }

    private fun stopLocation(context: Context) {
        val listener = locationListener ?: return
        context.getSystemService(LocationManager::class.java).removeUpdates(listener)
        locationListener = null
        fix = null
        changed()
    }

    private fun startWifi(context: Context) {
        if (networkCallback != null) return
        val callback = object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                wifi[network] = ssidOf(caps) ?: UNKNOWN_SSID
                main.post { if (!wifiReady) wifiReady = true; changed() }
            }

            override fun onLost(network: Network) {
                wifi.remove(network)
                main.post { changed() }
            }
        }
        try {
            context.getSystemService(ConnectivityManager::class.java).registerNetworkCallback(
                NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), callback,
            )
            networkCallback = callback
            // Connected networks answer at once; if none does, there is none.
            main.postDelayed(markWifiReady, 1_500)
        } catch (e: RuntimeException) {
            Log.w(TAG, "wifi callback", e)
        }
    }

    private fun stopWifi(context: Context) {
        val callback = networkCallback ?: return
        runCatching { context.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(callback) }
        networkCallback = null
        main.removeCallbacks(markWifiReady)
        wifi.clear()
        wifiReady = false
        changed()
    }

    /** The network's name without quotes; null if Android won't say (no location permission, location off). */
    private fun ssidOf(caps: NetworkCapabilities): String? {
        val info = caps.transportInfo as? WifiInfo ?: return null
        val ssid = info.ssid ?: return null
        if (ssid == WifiManager.UNKNOWN_SSID || ssid.isEmpty()) return null
        return ssid.removeSurrounding("\"")
    }

    private fun offer(location: Location) {
        val old = fix
        if (old != null && old.elapsedRealtimeNanos >= location.elapsedRealtimeNanos) return
        fix = location
        val here = LatLon(location.latitude, location.longitude)
        val last = notifiedAt
        if (!notifiedKnown || last == null || Geo.distanceM(last, here) >= NOTIFY_MOVE_M) {
            notifiedAt = here
            notifiedKnown = true
            changed()
        }
    }

    private fun changed() {
        notifiedKnown = fix != null && notifiedKnown
        listeners.forEach { it() }
    }

    private fun ageMs(location: Location) =
        (SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos) / 1_000_000

    /** For the editor: one fix now (or the last known one), or null after [timeoutMs]. */
    @SuppressLint("MissingPermission")
    fun locateOnce(context: Context, timeoutMs: Long = 30_000, done: (Location?) -> Unit) {
        if (!hasLocationPermission(context)) return done(null)
        val lm = context.getSystemService(LocationManager::class.java)
        val provider = listOf(LocationManager.FUSED_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)
            .firstOrNull { lm.hasProvider(it) && lm.isProviderEnabled(it) }
        val last = lm.getProviders(true).mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull { it.elapsedRealtimeNanos }
        if (provider == null) return done(last)
        val cancel = CancellationSignal()
        var answered = false
        val answer = { l: Location? ->
            if (!answered) {
                answered = true
                done(l)
            }
        }
        main.postDelayed({ cancel.cancel(); answer(last) }, timeoutMs)
        try {
            lm.getCurrentLocation(provider, cancel, context.mainExecutor) { l -> answer(l ?: last) }
        } catch (e: RuntimeException) {
            answer(last)
        }
    }

    /** For the editor: the names of the Wi-Fi networks connected right now (null: unknown). */
    fun readWifiOnce(context: Context, done: (Set<String>?) -> Unit) {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val found = HashMap<Network, String?>()
        var answered = false
        lateinit var callback: ConnectivityManager.NetworkCallback
        val finish = Runnable {
            if (answered) return@Runnable
            answered = true
            runCatching { cm.unregisterNetworkCallback(callback) }
            done(if (found.values.any { it == null }) null else found.values.filterNotNull().toSet())
        }
        callback = object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                main.post { found[network] = ssidOf(caps) }
            }
        }
        try {
            cm.registerNetworkCallback(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), callback)
            main.postDelayed(finish, 1_500)
        } catch (e: RuntimeException) {
            done(null)
        }
    }
}
