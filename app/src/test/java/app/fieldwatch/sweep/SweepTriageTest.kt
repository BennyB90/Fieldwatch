package app.fieldwatch.sweep

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SweepTriageTest {
    private val other = SweepFinding("radio", "Radio", SweepCategory.OTHER, "BLE", -90, 100, 200, 3)
    private val finder = other.copy(category = SweepCategory.TRACKER)
    private val legacyApple = finder.copy(name = "Apple AirTags", signatureNames = listOf("Apple AirTags"),
        evidence = listOf(SweepEvidence("Manufacturer payload rule", "Apple AirTags: manufacturer data matched the catalog prefix")))

    @Test fun strengthBandsRespectMeasuredBoundariesAndUnavailableValues() {
        mapOf(-40 to SignalBand.STRONG, -65 to SignalBand.STRONG, -66 to SignalBand.MODERATE,
            -79 to SignalBand.MODERATE, -80 to SignalBand.WEAK, -127 to SignalBand.WEAK,
            127 to SignalBand.UNAVAILABLE, -128 to SignalBand.UNAVAILABLE).forEach { (rssi, expected) ->
            assertEquals("RSSI $rssi", expected, SweepTriage.band(rssi))
        }
    }

    @Test fun identifiesNewAndLegacyFindMyEvidenceWithoutMislabelingSpecificTrackers() {
        assertTrue(SweepTriage.isSharedFindMyBroadcast(finder.copy(name = "Apple Find My device")))
        assertTrue(SweepTriage.isSharedFindMyBroadcast(finder.copy(name = "Keys",
            evidence = listOf(SweepEvidence("Broadcast scope", "Shared Apple Find My format")))))
        assertTrue(SweepTriage.isSharedFindMyBroadcast(legacyApple))
        assertEquals("Apple Find My device", SweepTriage.displayName(legacyApple))
        assertFalse(SweepTriage.isSharedFindMyBroadcast(legacyApple.copy(category = SweepCategory.OTHER)))
        listOf("Advertised name rule", "Bluetooth service rule", "Bluetooth payload rule").forEach { label ->
            val specific = legacyApple.copy(evidence = legacyApple.evidence + SweepEvidence(label, "Matched"))
            assertFalse(SweepTriage.isSharedFindMyBroadcast(specific))
            assertTrue(SweepTriage.isPriority(specific))
        }
        val spoofedNonApple = finder.copy(name = "Apple Find My device", signatureNames = listOf("Google Find Hub"))
        assertFalse(SweepTriage.isSharedFindMyBroadcast(spoofedNonApple))
        assertTrue(SweepTriage.isPriority(spoofedNonApple))
    }

    @Test fun nearbyScopeIncludesPriorityIndicatorsAtAnyStrengthAndOtherStrongSignals() {
        val priority = listOf(other.copy(category = SweepCategory.CAMERA), other.copy(category = SweepCategory.DRONE, rssi = 127),
            finder.copy(signatureNames = listOf("Samsung SmartTags")), finder.copy(signatureNames = listOf("Tile trackers")),
            legacyApple.copy(rssi = -65))
        for (finding in priority) {
            assertTrue(SweepTriage.isPriority(finding))
            assertTrue(SweepTriage.isNearbyOrPriority(finding))
        }
        assertFalse(SweepTriage.isPriority(other.copy(rssi = -39)))
        assertTrue(SweepTriage.isNearbyOrPriority(other.copy(rssi = -39)))
        for (rssi in listOf(-66, -80, 127)) {
            assertFalse(SweepTriage.isPriority(legacyApple.copy(rssi = rssi)))
            assertFalse(SweepTriage.isNearbyOrPriority(legacyApple.copy(rssi = rssi)))
            assertFalse(SweepTriage.isNearbyOrPriority(other.copy(rssi = rssi)))
        }
    }

    @Test fun explanationsDescribeWhatTheRadioActuallyAdvertised() {
        fun summary(finding: SweepFinding) = SweepTriage.plainSummary(finding)
        assertEquals("Apple Find My (iPhone, Mac, AirPods, or AirTag)", summary(legacyApple))
        assertEquals("Item-finder tag signature (Tile)", summary(finder.copy(signatureNames = listOf("Tile"))))
        assertEquals("Camera signature match (Tapo) — check visually",
            summary(other.copy(category = SweepCategory.CAMERA, signatureNames = listOf("Tapo"))))
        val drone = other.copy(category = SweepCategory.DRONE)
        assertEquals("Drone radio signature match", summary(drone))
        assertEquals("Remote ID broadcast decoded", summary(drone.copy(evidence = listOf(SweepEvidence("Remote ID", "Decoded")))))
        val wifi = other.copy(transport = "WIFI")
        assertEquals("Wi-Fi network or router", summary(wifi))
        assertEquals("Hidden Wi-Fi network", summary(wifi.copy(evidence = listOf(SweepEvidence("Hidden network rule", "matched")))))
        assertEquals("UniFi · Wi-Fi", summary(wifi.copy(signatureNames = listOf("UniFi"))))
        assertEquals("Unrecognized Bluetooth device", summary(other))
        assertEquals("Unrecognized Bluetooth device (rotating address)", summary(other.copy(randomizedAddress = true)))
        assertEquals("Sonos · Bluetooth", summary(other.copy(signatureNames = listOf("Sonos"))))
        assertTrue(summary(other.copy(name = "Samsung BLE device")).startsWith("Generic Samsung Bluetooth"))
        assertTrue(summary(other.copy(signatureNames = listOf("Apple Device"))).contains("phone, Mac"))
        assertTrue(summary(other.copy(signatureNames = listOf("Apple Device", "Apple audio"))).contains("AirPods/Beats"))
    }

    @Test fun realisticRoomScanAccountsForAll197Signals() {
        val strong = List(8) { other.copy(id = "near-$it", rssi = -39 - 2 * it) }
        val findMy = List(53) { legacyApple.copy(id = "find-my-$it", rssi = -80 - it % 20) }
        val distant = List(136) { other.copy(id = "background-$it", rssi = -66 - it % 34) }
        val summary = SweepTriage.summarize(strong + findMy + distant)
        assertEquals(197, summary.totalCount)
        assertEquals(0, summary.priorityCount)
        assertEquals(8, summary.strongNearbyCount)
        assertEquals(8, summary.nearbyOrPriorityCount)
        assertEquals(189, summary.backgroundCount)
        assertEquals(53, summary.backgroundFindMyCount)
        assertEquals(0, summary.cameraCount)
        assertEquals(0, summary.droneCount)
        assertEquals(0, summary.dedicatedOrStrongTrackerCount)
        assertEquals("No priority indicators · 8 strong signals observed", summary.headline)
        assertTrue(summary.detail.contains("53"))
        assertTrue(summary.detail.contains("silent, wired or unsupported"))
    }

    @Test fun countsPriorityAndNearbyOverlapOnceAndDescribesUnknownStrengthHonestly() {
        val mixed = SweepTriage.summarize(listOf(other.copy(category = SweepCategory.CAMERA, rssi = -50),
            other.copy(category = SweepCategory.DRONE, rssi = 127), finder, legacyApple.copy(rssi = -55),
            legacyApple, other.copy(rssi = -65)))
        assertEquals(4, mixed.priorityCount)
        assertEquals(3, mixed.strongNearbyCount)
        assertEquals(5, mixed.nearbyOrPriorityCount)
        assertEquals(1, mixed.backgroundCount)
        assertEquals(1, mixed.cameraCount)
        assertEquals(1, mixed.droneCount)
        assertEquals(2, mixed.dedicatedOrStrongTrackerCount)
        assertEquals(1, mixed.backgroundFindMyCount)
        assertEquals("4 priority indicators to review", mixed.headline)
        assertEquals("1 priority indicator to review", SweepTriage.summarize(listOf(finder)).headline)
        assertEquals("No wireless signals observed yet", SweepTriage.summarize(emptyList()).headline)
        assertEquals("Only weaker background signals observed", SweepTriage.summarize(listOf(other)).headline)
        assertEquals("Only background signals observed", SweepTriage.summarize(listOf(other.copy(rssi = 127))).headline)
    }
}
