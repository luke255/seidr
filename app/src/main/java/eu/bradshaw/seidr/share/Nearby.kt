package eu.bradshaw.seidr.share

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import android.util.Log
import eu.bradshaw.seidr.connect.ConnectChannel
import eu.bradshaw.seidr.ui.isTv
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/**
 * Shared queues over Bluetooth LE, for where there's no Wi-Fi and no signal: a car in
 * the hills. The host advertises, the guest looks and connects, so the phone that's
 * also talking to the car does the least. No pairing: the socket is plain, and
 * [ConnectChannel] encrypts what goes over it.
 *
 * The advert says nothing about whose it is: a random tag, new each time, and the
 * socket's number ([ShareRules.advert]).
 */
@SuppressLint("MissingPermission") // every way in asks [ready] first
class Nearby(private val context: Context, private val scope: CoroutineScope) {
    private val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter

    /** Bluetooth is on, and Seiðr may use it. */
    val ready: Boolean get() = supported(context) && missing(context).isEmpty() && adapter?.isEnabled == true

    /** A device advertising a queue. Its address changes every so often: use it soon. */
    class Spot(internal val device: BluetoothDevice, val tag: String, internal val psm: Int)

    // --- Host ------------------------------------------------------------------------

    private var server: BluetoothServerSocket? = null
    private var accepting: Job? = null
    private var advert: AdvertiseCallback? = null
    private var advertised: Pair<String, Boolean>? = null

    /**
     * Keeps this device findable as [tag] (null: not at all), [eager]ly while someone's likely to be
     * looking. Cheap to call again; also how it comes back after Bluetooth was off.
     */
    fun host(tag: String?, eager: Boolean, onLine: suspend (BluetoothSocket) -> Unit) {
        if (tag == null || !ready) { if (server != null || advert != null) stopHosting(); return }
        if (accepting?.isActive != true) {
            stopHosting()
            if (Build.VERSION.SDK_INT < 31) return
            val s = try { adapter!!.listenUsingInsecureL2capChannel() } catch (e: Exception) { Log.i(TAG, "can't listen: $e"); return }
            server = s
            accepting = scope.launch(Dispatchers.IO) {
                try {
                    while (true) { val line = s.accept(); scope.launch(Dispatchers.IO) { try { onLine(line) } finally { runCatching { line.close() } } } }
                } catch (e: IOException) {
                    Log.i(TAG, "stopped listening: ${e.message}")
                }
            }
        }
        if (advertised == tag to eager) return
        stopAdvert()
        val psm = server?.let { if (Build.VERSION.SDK_INT >= 29) it.psm else null } ?: return
        val callback = object : AdvertiseCallback() {
            override fun onStartSuccess(settings: AdvertiseSettings) { Log.i(TAG, "advertising${if (eager) " eagerly" else ""}") }
            override fun onStartFailure(error: Int) { Log.w(TAG, "advertising failed: $error") }
        }
        advert = callback
        advertised = tag to eager
        try {
            adapter!!.bluetoothLeAdvertiser!!.startAdvertising(
                AdvertiseSettings.Builder()
                    .setAdvertiseMode(if (eager) AdvertiseSettings.ADVERTISE_MODE_BALANCED else AdvertiseSettings.ADVERTISE_MODE_LOW_POWER)
                    .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM).setConnectable(true).build(),
                AdvertiseData.Builder().setIncludeDeviceName(false).addServiceData(SERVICE, ShareRules.advert(psm, tag)).build(),
                callback,
            )
        } catch (e: Exception) {
            Log.w(TAG, "advertising failed: $e")
            stopAdvert()
        }
    }

    private fun stopAdvert() {
        advert?.let { runCatching { adapter?.bluetoothLeAdvertiser?.stopAdvertising(it) } }
        advert = null
        advertised = null
    }

    private fun stopHosting() {
        stopAdvert()
        runCatching { server?.close() }
        server = null
        accepting?.cancel()
        accepting = null
    }

    fun close() = stopHosting()

    // --- Guest -----------------------------------------------------------------------

    /** Every queue advertised near, again each time it's heard. [tag]: only that one. Filtered, so it carries on with the screen off. */
    fun look(tag: String? = null, hard: Boolean = true): Flow<Spot> = callbackFlow {
        val scanner = adapter?.bluetoothLeScanner?.takeIf { ready }
        if (scanner == null) { close(); return@callbackFlow }
        val callback = object : ScanCallback() {
            override fun onScanResult(type: Int, result: ScanResult) {
                val (psm, t) = ShareRules.readAdvert(result.scanRecord?.getServiceData(SERVICE)) ?: return
                trySend(Spot(result.device, t, psm))
            }
            override fun onScanFailed(error: Int) { Log.i(TAG, "can't look: $error"); close() }
        }
        val (data, mask) = ShareRules.advertFilter(tag)
        val settings = ScanSettings.Builder().setScanMode(if (hard) ScanSettings.SCAN_MODE_LOW_LATENCY else ScanSettings.SCAN_MODE_BALANCED).build()
        runCatching { scanner.startScan(listOf(ScanFilter.Builder().setServiceData(SERVICE, data, mask).build()), settings, callback) }
            .onFailure { Log.i(TAG, "can't look: $it"); close() }
        awaitClose { runCatching { scanner.stopScan(callback) } }
    }

    suspend fun find(tag: String): Spot? = withTimeoutOrNull(FIND_MS) { runCatching { look(tag).first() }.getOrNull() }

    /** A line to [spot], with [greet]'s handshake done. Null if it can't be reached, or is too slow about it. */
    suspend fun dial(spot: Spot, greet: (BluetoothSocket) -> ConnectChannel): ConnectChannel? = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < 31) return@withContext null
        val line = try { spot.device.createInsecureL2capChannel(spot.psm) } catch (e: Exception) { return@withContext null }
        try {
            inTime(line) { line.connect(); greet(line) }
        } catch (e: Exception) {
            runCatching { line.close() }
            if (e is CancellationException) throw e
            Log.i(TAG, "no line: $e")
            null
        }
    }

    companion object {
        private const val TAG = ShareSession.TAG
        /** Seiðr's own: nobody else's adverts have it. */
        private val SERVICE = ParcelUuid.fromString("7d1f6a52-3c0e-4b7b-9a53-5e1dd75e1d72")
        private const val FIND_MS = 10_000L
        private const val TIMEOUT_MS = 12_000L

        private val PERMISSIONS = if (Build.VERSION.SDK_INT < 31) emptyList() else listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT)

        /**
         * Not TVs: they stay where the Wi-Fi is. Nor before Android 12, which would want to know
         * where the phone is to look for anyone.
         */
        fun supported(context: Context) = Build.VERSION.SDK_INT >= 31 && context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE) && !isTv(context)

        fun on(context: Context) = context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true

        /** What's still to be allowed ("Nearby devices", one question for all of them). */
        fun missing(context: Context): List<String> =
            if (!supported(context)) emptyList() else PERMISSIONS.filter { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }

        /** Bluetooth sockets have no read timeout: [line] is closed under [block] if it takes too long. */
        suspend fun <T> inTime(line: java.io.Closeable, block: suspend () -> T): T = coroutineScope {
            // Not on the threads that may all be waiting for somebody to speak.
            val watch = launch(Dispatchers.Default) { delay(TIMEOUT_MS); runCatching { line.close() } }
            try { block() } finally { watch.cancel() }
        }
    }
}
