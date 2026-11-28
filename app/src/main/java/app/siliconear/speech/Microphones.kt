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
 * Výber mikrofónu pre vlastné nahrávanie (podľa MicRouter z Hermesoidu).
 *
 * [AUTO] = mikrofón vyberie systém (vstavaný, alebo drôtové/USB slúchadlá, keď sú pripojené).
 * Zvolený mikrofón používateľom má prednosť; keď práve nie je pripojený, platí automatika.
 *
 * Mikrofón Bluetooth funguje len v „telefonickom“ režime (SCO), ktorý sa zapína len na čas
 * nahrávania; zvuk z neho má telefonickú kvalitu (16 kHz), čo na prepis stačí.
 */
object Microphones {
    const val AUTO = "auto"

    data class Mic(val key: String, val label: String, val device: AudioDeviceInfo) {
        val bluetooth get() = device.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || device.type == AudioDeviceInfo.TYPE_BLE_HEADSET
    }

    /** Čo sa naozaj použije pri nahrávaní. [device] null = podľa systému. */
    data class Choice(val device: AudioDeviceInfo?, val bluetooth: Boolean, val label: String)

    private val TYPES = mapOf(
        AudioDeviceInfo.TYPE_BUILTIN_MIC to R.string.mic_phone,
        AudioDeviceInfo.TYPE_WIRED_HEADSET to R.string.mic_wired,
        AudioDeviceInfo.TYPE_USB_DEVICE to R.string.mic_usb,
        AudioDeviceInfo.TYPE_USB_HEADSET to R.string.mic_usb_headset,
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO to R.string.mic_bt,
        AudioDeviceInfo.TYPE_BLE_HEADSET to R.string.mic_ble,
    )

    /** Umiestnenie vstavaného mikrofónu (adresa zariadenia na Pixeloch). */
    private val PLACE = mapOf("bottom" to R.string.mic_bottom, "back" to R.string.mic_back, "top" to R.string.mic_top, "front" to R.string.mic_front)

    private fun audio(c: Context) = c.getSystemService(AudioManager::class.java)

    /** Pripojené mikrofóny, ktoré sa dajú zvoliť. */
    fun list(c: Context): List<Mic> =
        audio(c).getDevices(AudioManager.GET_DEVICES_INPUTS).mapNotNull { d ->
            val kind = TYPES[d.type]?.let { c.getString(it) } ?: return@mapNotNull null
            val name = d.productName?.toString()?.trim().orEmpty()
            val label = when {
                d.type == AudioDeviceInfo.TYPE_BUILTIN_MIC -> kind + (d.address.takeIf { it.isNotBlank() }?.let { " – ${PLACE[it]?.let { p -> c.getString(p) } ?: it}" } ?: "")
                name.isNotEmpty() && name != android.os.Build.MODEL -> "$kind: $name"
                else -> kind
            }
            // Kľúč prežije odpojenie a pripojenie (id zariadenia sa mení, adresa a názov nie).
            Mic("${d.type}:${d.address.ifBlank { name }}", label, d)
        }.distinctBy { it.key }

    /** Zvolený mikrofón, ak je pripojený; inak automatika. */
    fun choose(c: Context, key: String = Prefs.microphone(c)): Choice {
        if (key == AUTO) return Choice(null, false, c.getString(R.string.mic_auto))
        val mic = list(c).firstOrNull { it.key == key } ?: return Choice(null, false, c.getString(R.string.mic_auto_missing))
        return Choice(mic.device, mic.bluetooth, mic.label)
    }

    /**
     * Pripraví mikrofón a zavolá [ready] (na hlavnom vlákne). Pri Bluetooth zapne telefonický režim
     * a počká, kým sa spojenie nadviaže (najviac 2 s); ak sa nepodarí, nahrá sa automaticky.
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
            log("mikrofón Bluetooth sa nedá zapnúť, nahrávam automaticky")
            main.post { ready(fallback) }
            return
        }
        val started = SystemClock.elapsedRealtime()
        fun check() {
            val waited = SystemClock.elapsedRealtime() - started
            when {
                am.communicationDevice?.id == sco.id && waited >= 300 -> { log("mikrofón: ${choice.label} (po $waited ms)"); ready(choice) }
                waited >= 2_000 -> { log("mikrofón Bluetooth neodpovedá, nahrávam automaticky"); release(c); ready(fallback) }
                else -> main.postDelayed({ check() }, 100)
            }
        }
        main.post { check() }
    }

    /** Vypne telefonický režim Bluetooth. Bezpečné volať vždy. */
    fun release(c: Context) {
        runCatching { audio(c).clearCommunicationDevice() }
    }
}
