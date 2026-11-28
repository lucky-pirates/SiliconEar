package app.siliconear.speech

import app.siliconear.R
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import app.siliconear.Prefs

/**
 * Microphone choice for the app's own recording (based on MicRouter from Hermesoid).
 *
 * [AUTO] = the system picks the microphone (built-in, or a wired/USB headset when connected).
 * A microphone chosen by the user takes precedence; when it isn't connected, automatic applies.
 *
 * A Bluetooth microphone only works in "call" mode (SCO), which is switched on only while recording;
 * its audio is phone-call quality (16 kHz), which is enough for transcription.
 */
object Microphones {
    const val AUTO = "auto"

    data class Mic(val key: String, val label: String, val device: AudioDeviceInfo) {
        val bluetooth get() = device.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || device.type == AudioDeviceInfo.TYPE_BLE_HEADSET
    }

    /** What is actually used for recording. [device] null = up to the system. */
    data class Choice(val device: AudioDeviceInfo?, val bluetooth: Boolean, val label: String)

    private val TYPES = mapOf(
        AudioDeviceInfo.TYPE_BUILTIN_MIC to R.string.mic_phone,
        AudioDeviceInfo.TYPE_WIRED_HEADSET to R.string.mic_wired,
        AudioDeviceInfo.TYPE_USB_DEVICE to R.string.mic_usb,
        AudioDeviceInfo.TYPE_USB_HEADSET to R.string.mic_usb_headset,
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO to R.string.mic_bt,
        AudioDeviceInfo.TYPE_BLE_HEADSET to R.string.mic_ble,
    )

    /** Location of a built-in microphone (device address on Pixels). */
    private val PLACE = mapOf("bottom" to R.string.mic_bottom, "back" to R.string.mic_back, "top" to R.string.mic_top, "front" to R.string.mic_front)

    private fun audio(c: Context) = c.getSystemService(AudioManager::class.java)

    /** Connected microphones that can be chosen. */
    fun list(c: Context): List<Mic> =
        audio(c).getDevices(AudioManager.GET_DEVICES_INPUTS).mapNotNull { d ->
            val kind = TYPES[d.type]?.let { c.getString(it) } ?: return@mapNotNull null
            val name = d.productName?.toString()?.trim().orEmpty()
            val label = when {
                d.type == AudioDeviceInfo.TYPE_BUILTIN_MIC -> kind + (d.address.takeIf { it.isNotBlank() }?.let { " – ${PLACE[it]?.let { p -> c.getString(p) } ?: it}" } ?: "")
                name.isNotEmpty() && name != android.os.Build.MODEL -> "$kind: $name"
                else -> kind
            }
            // The key survives disconnecting and reconnecting (the device id changes, address and name don't).
            Mic("${d.type}:${d.address.ifBlank { name }}", label, d)
        }.distinctBy { it.key }

    /** The chosen microphone if it is connected; otherwise automatic. */
    fun choose(c: Context, key: String = Prefs.microphone(c)): Choice {
        if (key == AUTO) return Choice(null, false, c.getString(R.string.mic_auto))
        val mic = list(c).firstOrNull { it.key == key } ?: return Choice(null, false, c.getString(R.string.mic_auto_missing))
        return Choice(mic.device, mic.bluetooth, mic.label)
    }

    /**
     * Prepares the microphone and calls [ready] (on the main thread). For Bluetooth it switches on call
     * mode and waits for the link (at most 2 s); if that fails, recording uses automatic.
     */
    fun prepare(c: Context, choice: Choice, log: (String) -> Unit, ready: (Choice) -> Unit) {
        val main = Handler(Looper.getMainLooper())
        if (!choice.bluetooth) { main.post { ready(choice) }; return }
        val am = audio(c)
        val sco = am.availableCommunicationDevices.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
        }
        val fallback = Choice(null, false, c.getString(R.string.mic_auto))
        if (sco == null || !am.setCommunicationDevice(sco)) {
            log("Bluetooth microphone can't be switched on, recording automatically")
            main.post { ready(fallback) }
            return
        }
        val started = SystemClock.elapsedRealtime()
        fun check() {
            val waited = SystemClock.elapsedRealtime() - started
            when {
                am.communicationDevice?.id == sco.id && waited >= 300 -> { log("microphone: ${choice.label} (after $waited ms)"); ready(choice) }
                waited >= 2_000 -> { log("Bluetooth microphone not responding, recording automatically"); release(c); ready(fallback) }
                else -> main.postDelayed({ check() }, 100)
            }
        }
        main.post { check() }
    }

    /** Switches Bluetooth call mode off. Always safe to call. */
    fun release(c: Context) {
        runCatching { audio(c).clearCommunicationDevice() }
    }
}
