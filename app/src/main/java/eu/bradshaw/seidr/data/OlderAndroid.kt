package eu.bradshaw.seidr.data

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.InetAddresses
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.view.Surface
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress

// What newer versions of Android have built in, for those before (Seiðr runs on Android 9 and later).

/** At most [n] bytes of what's left: `readNBytes`, which came with Android 13. */
fun InputStream.upTo(n: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (out.size() < n) {
        val read = read(buffer, 0, minOf(buffer.size, n - out.size()))
        if (read < 0) break
        out.write(buffer, 0, read)
    }
    return out.toByteArray()
}

private val IPV4 = Regex("""(25[0-5]|2[0-4]\d|1?\d?\d)(\.(25[0-5]|2[0-4]\d|1?\d?\d)){3}""")
private val IPV6 = Regex("""[0-9a-fA-F:.]*:[0-9a-fA-F:.]*(%\w+)?""")

/** An address rather than a name, so using it never asks a DNS server. */
fun isNumericAddress(s: String): Boolean =
    if (Build.VERSION.SDK_INT >= 29) InetAddresses.isNumericAddress(s) else looksNumeric(s)

internal fun looksNumeric(s: String) = IPV4.matches(s) || IPV6.matches(s)

/** Where a found service is. Before Android 14 only one address is given. */
@Suppress("DEPRECATION")
val NsdServiceInfo.addresses: List<InetAddress>
    get() = if (Build.VERSION.SDK_INT >= 34) hostAddresses else listOfNotNull(host)

private val MUSIC by lazy {
    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
}

/** Where Android sends music when several are connected, first to last. */
private val ROUTES = listOf(
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET,
    AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE,
    AudioDeviceInfo.TYPE_HDMI_ARC, AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
)

/** What music comes out of. Before Android 13 that's worked out from what's connected. */
fun AudioManager.musicOutput(): AudioDeviceInfo? = runCatching {
    if (Build.VERSION.SDK_INT >= 33) getAudioDevicesForAttributes(MUSIC).firstOrNull()
    else getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter { it.type in ROUTES }.minByOrNull { ROUTES.indexOf(it.type) }
}.getOrNull()

/** Tells the screen how often this draws, so a fast one can slow down to match. Older ones aren't asked. */
fun Surface.drawnAt(fps: Float) {
    if (Build.VERSION.SDK_INT >= 30) setFrameRate(fps, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
}

/** A context with system services of its own, not shared with this one's. */
fun Context.apart(): Context =
    if (Build.VERSION.SDK_INT >= 30) createAttributionContext(null) else createConfigurationContext(resources.configuration)
