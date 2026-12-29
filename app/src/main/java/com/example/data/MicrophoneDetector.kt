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
    val isExternal: Boolean
)

object MicrophoneDetector {

    /**
     * Detects real user-facing microphones and strictly removes duplicates reported by Android
     * (for example: multi-mic built-in arrays, USB_DEVICE + USB_HEADSET pairs, or
     * BLUETOOTH_SCO + BLE_HEADSET + BLUETOOTH_A2DP pairs for the same headset).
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

        // Order external microphones first, then built-in microphone
        return bestByKey.values
            .map { it.second }
            .sortedWith(
                compareBy<DetectedMicrophone> { !it.isExternal }
                    .thenBy { it.category.ordinal }
                    .thenBy { it.productName.lowercase() }
            )
    }

    fun findDeviceById(audioManager: AudioManager, deviceId: Int): AudioDeviceInfo? {
        if (deviceId <= 0) return null
        return audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
            .firstOrNull { it.id == deviceId }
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
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> {
                val key = if (normalizedName.isNotEmpty()) "wireless:$normalizedName" else "wireless:default"
                40 to DetectedMicrophone(
                    canonicalKey = key,
                    deviceId = device.id,
                    category = MicCategory.WIRELESS,
                    typeLabel = "Wireless / Bluetooth Mic",
                    productName = cleanName.ifEmpty { "Bluetooth Headset" },
                    isExternal = true
                )
            }
            AudioDeviceInfo.TYPE_BLE_HEADSET -> {
                val key = if (normalizedName.isNotEmpty()) "wireless:$normalizedName" else "wireless:default"
                38 to DetectedMicrophone(
                    canonicalKey = key,
                    deviceId = device.id,
                    category = MicCategory.WIRELESS,
                    typeLabel = "Wireless / Bluetooth Mic",
                    productName = cleanName.ifEmpty { "BLE Wireless Headset" },
                    isExternal = true
                )
            }
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> {
                val key = if (normalizedName.isNotEmpty()) "wireless:$normalizedName" else "wireless:default"
                15 to DetectedMicrophone(
                    canonicalKey = key,
                    deviceId = device.id,
                    category = MicCategory.WIRELESS,
                    typeLabel = "Wireless / Bluetooth Mic",
                    productName = cleanName.ifEmpty { "Bluetooth Audio" },
                    isExternal = true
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
