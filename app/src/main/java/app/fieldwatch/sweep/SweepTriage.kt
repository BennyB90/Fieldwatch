package app.fieldwatch.sweep

import app.fieldwatch.domain.Rssi

const val STRONG_RSSI_THRESHOLD = -65
const val MODERATE_RSSI_THRESHOLD = -79

enum class SignalBand(val label: String) {
    STRONG("Strong · nearby"), MODERATE("Moderate"), WEAK("Weak · distant"), UNAVAILABLE("Strength unknown")
}

data class TriageSummary(
    val totalCount: Int,
    val priorityCount: Int,
    val strongNearbyCount: Int,
    val nearbyOrPriorityCount: Int,
    val backgroundCount: Int,
    val cameraCount: Int,
    val droneCount: Int,
    val dedicatedOrStrongTrackerCount: Int,
    val backgroundFindMyCount: Int,
    val headline: String,
    val detail: String,
)

/** A view of recorded observations. Classifying a signal never removes or rewrites the record. */
object SweepTriage {
    internal const val FIND_MY_NAME = "Apple Find My device"
    internal const val SAMSUNG_NAME = "Samsung BLE device"
    internal const val FIND_MY_INTERPRETATION = "Apple Find My / Offline Finding broadcast. Commonly sent by iPhones, Macs, iPads, AirPods cases, or AirTags — weak signals are frequently neighbors or passersby. Signal strength is not a distance measurement."
    internal const val SAMSUNG_INTERPRETATION = "Generic Samsung Bluetooth broadcast (company ID 0x0075) — commonly a Samsung TV, phone, watch, earbuds, or appliance rather than a SmartTag."

    fun band(rssi: Int): SignalBand = when {
        !Rssi.measured(rssi) -> SignalBand.UNAVAILABLE
        rssi >= STRONG_RSSI_THRESHOLD -> SignalBand.STRONG
        rssi >= MODERATE_RSSI_THRESHOLD -> SignalBand.MODERATE
        else -> SignalBand.WEAK
    }

    fun isSharedFindMyBroadcast(finding: SweepFinding): Boolean {
        if (finding.category != SweepCategory.TRACKER) return false
        if (finding.evidence.any { it.label == "Dedicated finder match" }) return false
        if (finding.evidence.any { it.label == "Broadcast scope" && it.value.contains("Apple Find My", ignoreCase = true) }) return true
        // Alpha 6 stored the catalog label and the individual matched rules.
        if (finding.evidence.any {
                it.label == "Advertised name rule" ||
                    it.label == "Bluetooth service rule" ||
                    it.label == "Bluetooth payload rule"
            }
        ) return false
        val appleOnlyOrUnlabelled = finding.signatureNames.isEmpty() || "Apple AirTags" in finding.signatureNames
        return (finding.name == FIND_MY_NAME && appleOnlyOrUnlabelled) || "Apple AirTags" in finding.signatureNames
    }

    internal fun displayName(finding: SweepFinding): String =
        if (finding.name == "Apple AirTags" && isSharedFindMyBroadcast(finding)) FIND_MY_NAME
        else finding.name.ifBlank { SweepMapper.categoryLabel(finding.category) }

    internal fun displayInterpretation(finding: SweepFinding): String =
        if (isSharedFindMyBroadcast(finding)) FIND_MY_INTERPRETATION else finding.interpretation

    fun isPriority(finding: SweepFinding): Boolean = when (finding.category) {
        SweepCategory.CAMERA, SweepCategory.DRONE -> true
        SweepCategory.TRACKER -> !isSharedFindMyBroadcast(finding) || band(finding.rssi) == SignalBand.STRONG
        SweepCategory.OTHER -> false
    }

    fun isNearbyOrPriority(finding: SweepFinding): Boolean = band(finding.rssi) == SignalBand.STRONG || isPriority(finding)

    fun plainSummary(finding: SweepFinding): String {
        val signature = finding.signatureNames.firstOrNull()
        return when (finding.category) {
            SweepCategory.CAMERA -> "Camera signature match" + (signature?.let { " ($it)" } ?: "") + " — check visually"
            SweepCategory.DRONE -> if (finding.evidence.any { it.label == "Remote ID" }) "Remote ID broadcast decoded" else "Drone radio signature match"
            SweepCategory.TRACKER -> if (isSharedFindMyBroadcast(finding)) "Apple Find My (iPhone, Mac, AirPods, or AirTag)"
                else "Item-finder tag signature" + (signature?.let { " ($it)" } ?: "")
            SweepCategory.OTHER -> when {
                finding.transport == "WIFI" -> when {
                    finding.evidence.any { it.label == "Hidden network rule" || (it.label == "Network name" && it.value == "Hidden SSID") } -> "Hidden Wi-Fi network"
                    signature != null -> "$signature · Wi-Fi"
                    else -> "Wi-Fi network or router"
                }
                finding.transport != "BLE" -> "${finding.transport} radio observation"
                finding.name == SAMSUNG_NAME || finding.evidence.any { it.label == "Broadcast scope" && "0x0075" in it.value } ->
                    "Generic Samsung Bluetooth (TV, phone, watch, or appliance)"
                "Apple audio" in finding.signatureNames -> "Apple audio accessory (AirPods/Beats)"
                "Apple Device" in finding.signatureNames -> "Apple device (phone, Mac, watch, or audio)"
                signature != null -> "$signature · Bluetooth"
                finding.randomizedAddress -> "Unrecognized Bluetooth device (rotating address)"
                else -> "Unrecognized Bluetooth device"
            }
        }
    }

    internal fun backgroundRange(findings: List<SweepFinding>): String =
        if (findings.any { band(it.rssi) == SignalBand.UNAVAILABLE }) "< $STRONG_RSSI_THRESHOLD dBm or strength unknown"
        else "< $STRONG_RSSI_THRESHOLD dBm"

    fun summarize(findings: List<SweepFinding>): TriageSummary {
        val cameras = findings.count { it.category == SweepCategory.CAMERA }
        val drones = findings.count { it.category == SweepCategory.DRONE }
        val trackers = findings.count { it.category == SweepCategory.TRACKER && isPriority(it) }
        val backgroundFindMy = findings.count { it.category == SweepCategory.TRACKER } - trackers
        val priority = cameras + drones + trackers
        val strong = findings.count { band(it.rssi) == SignalBand.STRONG }
        val nearbyOrPriority = findings.count(::isNearbyOrPriority)
        val headline = when {
            findings.isEmpty() -> "No wireless signals observed yet"
            priority > 0 -> "$priority priority ${if (priority == 1) "indicator" else "indicators"} to review"
            strong > 0 -> "No priority indicators · $strong strong ${if (strong == 1) "signal" else "signals"} observed"
            findings.any { band(it.rssi) == SignalBand.UNAVAILABLE } -> "Only background signals observed"
            else -> "Only weaker background signals observed"
        }
        val detail = "Camera indicators $cameras · drone indicators $drones · dedicated or strong tracker signals $trackers · background Find My $backgroundFindMy. " +
            "RSSI of $STRONG_RSSI_THRESHOLD dBm or stronger is a rough proximity clue, not distance, and silent, wired or unsupported devices do not appear."
        return TriageSummary(findings.size, priority, strong, nearbyOrPriority, findings.size - nearbyOrPriority,
            cameras, drones, trackers, backgroundFindMy, headline, detail)
    }
}
