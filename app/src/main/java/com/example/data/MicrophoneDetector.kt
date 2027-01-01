package com.example.data

import android.media.AudioDeviceInfo
import android.media.AudioManager

enum class MicCategory {
    USB,
    WIRED,
    WIRELESS,
    BUILTIN
}

data class DetectedMicrophone(
    val canonicalKey: String,
    val deviceId: Int,
    val category: MicCategory,
    val typeLabel: String,
    val productName: String,
    val isExternal: Boolean,
    val isLowBandwidthSco: Boolean = false
)

object MicrophoneDetector {

    /**
     * Detects real user-facing microphones and strictly removes duplicates reported by Android
     * (for example: multi-mic built-in arrays, USB_DEVICE + USB_HEADSET pairs, or
     * BLUETOOTH_SCO + BLE_HEADSET pairs for the same headset).
     *
     * Classic Bluetooth SCO (HFP 8–16 kHz call mode) is placed after built-in/HD mics so
     * simply wearing wireless headphones keeps crisp A2DP stereo audio during recording
     * unless the user explicitly selects the Bluetooth SCO microphone.
     */
    fun getDeduplicatedMicrophones(audioManager: AudioManager): List<DetectedMicrophone> {
        val rawDevices = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)

        // Score priority so when two entries collapse into one canonical mic, we keep the best recordable deviceId
        val bestByKey = linkedMapOf<String, Pair<Int, DetectedMicrophone>>()

        for (device in rawDevices) {
            val mapped = mapDevice(device) ?: continue
            val (priority, mic) = mapped
            val existing = bestByKey[mic.canonicalKey]
            if (existing == null || priority > existing.first) {
                bestByKey[mic.canonicalKey] = priority to mic
            }
        }

        // Order: Wired/USB HD external mics -> Built-in Mic -> Wireless Bluetooth mics (last to keep Wi-Fi & A2DP clean)
        return bestByKey.values
            .map { it.second }
            .sortedWith(
                compareBy<DetectedMicrophone> { it.category == MicCategory.WIRELESS }
                    .thenBy { !it.isExternal }
                    .thenBy { it.category.ordinal }
                    .thenBy { it.productName.lowercase() }
            )
    }

    fun findDeviceById(audioManager: AudioManager, deviceId: Int): AudioDeviceInfo? {
        if (deviceId <= 0) return null
        return audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
            .firstOrNull { it.id == deviceId && it.type != AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
    }

    /**
     * Finds the best non-wireless microphone (USB -> Wired -> Built-in) so Auto mode
     * keeps wireless Bluetooth headphones in pure A2DP stereo and avoids 2.4 GHz Wi-Fi/BT coex.
     */
    fun findPreferredNonWirelessDevice(audioManager: AudioManager): AudioDeviceInfo? {
        val inputs = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
        val order = intArrayOf(
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_BUILTIN_MIC
        )
        for (targetType in order) {
            val match = inputs.firstOrNull { it.type == targetType }
            if (match != null) return match
        }
        return null
    }

    /**
     * Selects a hardware-native sample rate supported by [device], avoiding
     * sample-rate mismatch buzzing on Bluetooth SCO (8/16 kHz) or BLE Audio (32 kHz) headsets.
     */
    fun pickBestHardwareSampleRate(device: AudioDeviceInfo?, targetRate: Int): Int {
        if (device == null) return targetRate
        val supported = device.sampleRates
        if (device.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
            val scoOrder = intArrayOf(16000, 8000, targetRate, 48000, 44100)
            if (supported.isEmpty()) return 16000
            return scoOrder.firstOrNull { it in supported } ?: supported.maxOrNull() ?: 16000
        }
        if (supported.isEmpty()) return targetRate
        if (targetRate in supported) return targetRate
        val preferredOrder = intArrayOf(48000, 44100, 32000, 24000, 16000, 8000)
        return preferredOrder.firstOrNull { it in supported } ?: supported.maxOrNull() ?: targetRate
    }

    private fun mapDevice(device: AudioDeviceInfo): Pair<Int, DetectedMicrophone>? {
        val cleanName = device.productName?.toString()
            ?.trim()
            ?.replace(Regex("\\s+"), " ")
            .orEmpty()
        val normalizedName = cleanName
            .lowercase()
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')

        return when (device.type) {
            AudioDeviceInfo.TYPE_USB_HEADSET -> {
                val key = if (normalizedName.isNotEmpty()) "usb:$normalizedName" else "usb:default"
                40 to DetectedMicrophone(
                    canonicalKey = key,
                    deviceId = device.id,
                    category = MicCategory.USB,
                    typeLabel = "USB Type-C Microphone",
                    productName = cleanName.ifEmpty { "USB Audio Device" },
                    isExternal = true
                )
            }
            AudioDeviceInfo.TYPE_USB_DEVICE -> {
                val key = if (normalizedName.isNotEmpty()) "usb:$normalizedName" else "usb:default"
                35 to DetectedMicrophone(
                    canonicalKey = key,
                    deviceId = device.id,
                    category = MicCategory.USB,
                    typeLabel = "USB Type-C Microphone",
                    productName = cleanName.ifEmpty { "USB Audio Device" },
                    isExternal = true
                )
            }
            AudioDeviceInfo.TYPE_WIRED_HEADSET -> {
                30 to DetectedMicrophone(
                    canonicalKey = "wired:jack",
                    deviceId = device.id,
                    category = MicCategory.WIRED,
                    typeLabel = "3.5mm Audio Jack Headset",
                    productName = cleanName.ifEmpty { "Wired Headset Mic" },
                    isExternal = true
                )
            }
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> {
                20 to DetectedMicrophone(
                    canonicalKey = "wired:jack",
                    deviceId = device.id,
                    category = MicCategory.WIRED,
                    typeLabel = "3.5mm Audio Jack Headset",
                    productName = cleanName.ifEmpty { "Wired Audio Device" },
                    isExternal = true
                )
            }
            AudioDeviceInfo.TYPE_BLE_HEADSET -> {
                val key = if (normalizedName.isNotEmpty()) "wireless:$normalizedName" else "wireless:default"
                42 to DetectedMicrophone(
                    canonicalKey = key,
                    deviceId = device.id,
                    category = MicCategory.WIRELESS,
                    typeLabel = "Wireless Mic (BLE HD Audio)",
                    productName = cleanName.ifEmpty { "BLE Wireless Headset" },
                    isExternal = true,
                    isLowBandwidthSco = false
                )
            }
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> {
                val key = if (normalizedName.isNotEmpty()) "wireless:$normalizedName" else "wireless:default"
                25 to DetectedMicrophone(
                    canonicalKey = key,
                    deviceId = device.id,
                    category = MicCategory.WIRELESS,
                    typeLabel = "BT Call Mode · lowers BT audio & shares 2.4 GHz Wi-Fi",
                    productName = cleanName.ifEmpty { "Bluetooth Headset" },
                    isExternal = true,
                    isLowBandwidthSco = true
                )
            }
            AudioDeviceInfo.TYPE_BUILTIN_MIC -> {
                // Always collapse all internal mic array capsules (top, bottom, back) into one Built-in entry
                val labelName = cleanName.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
                    ?: "Phone Internal Mic"
                10 to DetectedMicrophone(
                    canonicalKey = "builtin:mic",
                    deviceId = device.id,
                    category = MicCategory.BUILTIN,
                    typeLabel = "Built-in Microphone",
                    productName = labelName,
                    isExternal = false
                )
            }
            else -> null
        }
    }
}
