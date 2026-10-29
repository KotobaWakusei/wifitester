package me.paranoid.wifikill;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * The chipset verdict must follow the driver evidence, not the brand. These
 * fixtures are trimmed real probe outputs: a QCACLD-3.0 phone (OnePlus 15,
 * peach_v2), a Broadcom radio that does not advertise monitor, and a USB
 * adapter with a mainline injection driver.
 */
public class ChipsetDetectorTest {

    private static final String QUALCOMM = String.join("\n",
            ChipsetDetector.IWLIST_BEGIN,
            "Wiphy phy0",
            "\twiphy 0",
            "\tSupported interface modes:",
            "\t\t * IBSS",
            "\t\t * managed",
            "\t\t * AP",
            "\t\t * monitor",
            "\tBand 1:",
            "\t\tFrequencies:",
            ChipsetDetector.IWLIST_END,
            ChipsetDetector.PLATFORM_PREFIX + "kalama",
            ChipsetDetector.PHY_DRIVER_PREFIX + "0:qca_cld3_peach_v2",
            "CON_MODE:/sys/module/qca_cld3_peach_v2/parameters/con_mode");

    private static final String BROADCOM = String.join("\n",
            ChipsetDetector.IWLIST_BEGIN,
            "Wiphy phy0",
            "\tSupported interface modes:",
            "\t\t * IBSS",
            "\t\t * managed",
            "\t\t * AP",
            "\tBand 1:",
            "\t\tFrequencies:",
            ChipsetDetector.IWLIST_END,
            ChipsetDetector.PLATFORM_PREFIX + "bcm2711",
            ChipsetDetector.PHY_DRIVER_PREFIX + "0:brcmfmac",
            ChipsetDetector.NET_DRIVER_PREFIX + "wlan1:brcmfmac",
            "CON_MODE:none");

    private static final String OTG = String.join("\n",
            ChipsetDetector.IWLIST_BEGIN,
            "Wiphy phy1",
            "\tSupported interface modes:",
            "\t\t * IBSS",
            "\t\t * managed",
            "\t\t * monitor",
            ChipsetDetector.IWLIST_END,
            ChipsetDetector.PLATFORM_PREFIX + "kalama",
            ChipsetDetector.PHY_DRIVER_PREFIX + "0:qca_cld3_peach_v2",
            ChipsetDetector.PHY_DRIVER_PREFIX + "1:ath9k_htc",
            ChipsetDetector.NET_DRIVER_PREFIX + "wlan2:ath9k_htc",
            "CON_MODE:none");

    @Test public void aQualcommPhoneWithMonitorIsMonitorOnly() {
        ChipsetDetector.Report report = ChipsetDetector.evaluate(QUALCOMM, true);
        assertEquals(ToolPackageManager.DeviceMonitorCapability.MONITOR_ONLY,
                report.capability);
        assertEquals("qualcomm_qcacld_3.0", report.chipsetId);
        assertTrue(report.probed);
        assertTrue("driver should be named", report.evidence.contains("driver=qca_cld3_peach_v2"));
        assertTrue("monitor advertisement should be recorded",
                report.evidence.contains("iw-list=monitor"));
        assertTrue("con_mode should be recorded", report.evidence.contains("con-mode=present"));
    }

    @Test public void aDriverThatDoesNotAdvertiseMonitorIsNoMonitor() {
        ChipsetDetector.Report report = ChipsetDetector.evaluate(BROADCOM, true);
        assertEquals(ToolPackageManager.DeviceMonitorCapability.NO_MONITOR, report.capability);
        assertEquals("broadcom", report.chipsetId);
        assertTrue(report.evidence.contains("iw-list=no-monitor"));
        assertFalse("injection must never be inferred", report.evidence.contains("otg="));
    }

    @Test public void anInjectionCapableUsbAdapterUnlocksFullCapability() {
        ChipsetDetector.Report report = ChipsetDetector.evaluate(OTG, true);
        assertEquals(ToolPackageManager.DeviceMonitorCapability.FULL_MONITOR_INJECTION,
                report.capability);
        assertEquals("otg_ath9k_htc", report.chipsetId);
        assertTrue(report.evidence.contains("otg=ath9k_htc"));
    }

    @Test public void noProbeYetIsUnknownRatherThanAGuess() {
        ChipsetDetector.Report report = ChipsetDetector.evaluate(null, false);
        assertEquals(ToolPackageManager.DeviceMonitorCapability.UNKNOWN, report.capability);
        assertEquals("", report.chipsetId);
        assertEquals("probe=no-data", report.evidence);
    }

    @Test public void outputWithoutTheMarkersIsNotTrusted() {
        // su denied prints a message, not a probe report; treating it as
        // "no monitor" would be wrong.
        ChipsetDetector.Report report = ChipsetDetector.evaluate("su: permission denied", false);
        assertEquals(ToolPackageManager.DeviceMonitorCapability.UNKNOWN, report.capability);
        assertEquals("probe=no-data", report.evidence);
    }

    @Test public void anUnreadableIwSectionStaysUnknown() {
        // iw missing: the section is empty and the driver is silent. The old
        // brand table would have claimed a capability here.
        String raw = ChipsetDetector.IWLIST_BEGIN + "\n"
                + "sh: iw: not found\n"
                + ChipsetDetector.IWLIST_END + "\n"
                + "CON_MODE:none\n";
        ChipsetDetector.Report report = ChipsetDetector.evaluate(raw, true);
        assertEquals(ToolPackageManager.DeviceMonitorCapability.UNKNOWN, report.capability);
        assertTrue(report.evidence.contains("iw-list=unavailable"));
    }

    @Test public void conModeAloneIsEnoughForMonitorSupport() {
        // QCACLD builds can refuse a monitor vdev while still exposing the
        // global switch; that is what the OnePlus 15 path relies on.
        String raw = String.join("\n",
                ChipsetDetector.IWLIST_BEGIN,
                "Wiphy phy0",
                "\tSupported interface modes:",
                "\t\t * managed",
                ChipsetDetector.IWLIST_END,
                "CON_MODE:/sys/module/qca_cld3_kiwi_v2/parameters/con_mode");
        ChipsetDetector.Report report = ChipsetDetector.evaluate(raw, true);
        assertEquals(ToolPackageManager.DeviceMonitorCapability.MONITOR_ONLY, report.capability);
        assertEquals("qualcomm_qcacld_3.0", report.chipsetId);
    }

    @Test public void monitorIsOnlyReadInsideTheInterfaceModeBlock() {
        String raw = String.join("\n",
                "Wiphy phy0",
                "\tSupported interface modes:",
                "\t\t * IBSS",
                "\t\t * managed",
                "Band 1:",
                "\t\t * monitor",
                "\tDevice support:");
        List<String> modes = ChipsetDetector.parseSupportedModes(raw);
        assertNotNull(modes);
        assertTrue(modes.contains("managed"));
        assertFalse("entries outside the block must not count", modes.contains("monitor"));
    }

    @Test public void missingInterfaceModeSectionIsNullNotEmpty() {
        assertNull(ChipsetDetector.parseSupportedModes("Wiphy phy0\n\tBand 1:"));
        assertNull(ChipsetDetector.parseSupportedModes(null));
    }

    @Test public void driversAndPlatformAreParsedWithoutDuplicates() {
        List<String> drivers = ChipsetDetector.parseDrivers(OTG);
        assertEquals(Arrays.asList("qca_cld3_peach_v2", "ath9k_htc"), drivers);
        assertEquals("kalama", ChipsetDetector.parsePlatform(OTG));
        assertEquals("", ChipsetDetector.parsePlatform(null));
        assertEquals(Collections.emptyList(), ChipsetDetector.parseDrivers(null));
    }

    @Test public void platformClassificationCoversOldAndNewQualcommNaming() {
        assertTrue(ChipsetDetector.isQualcommPlatform("msm8998"));
        assertTrue(ChipsetDetector.isQualcommPlatform("sdm845"));
        assertTrue(ChipsetDetector.isQualcommPlatform("kalama"));
        assertTrue(ChipsetDetector.isQualcommPlatform("pineapple"));
        assertTrue(ChipsetDetector.isQualcommPlatform("canoe"));
        assertFalse(ChipsetDetector.isQualcommPlatform("mt6893"));
        assertFalse(ChipsetDetector.isQualcommPlatform("exynos2200"));
        assertFalse(ChipsetDetector.isQualcommPlatform(""));
    }

    /**
     * Captured on a OnePlus PLK110 (SM8850, Android 16). The WLAN device is
     * bound to the {@code cnss_pci} glue driver, not to the QCACLD module, so
     * detecting QCACLD from the driver name alone missed this whole generation
     * of devices.
     */
    @Test public void aRealCnssDeviceIsIdentifiedFromItsConModeModule() {
        String raw = String.join("\n",
                ChipsetDetector.IWLIST_BEGIN,
                "Wiphy phy1",
                "\tSupported interface modes:",
                "\t\t * managed",
                "\t\t * AP",
                "\t\t * monitor",
                "\t\t * P2P-client",
                "\tBand 1:",
                ChipsetDetector.IWLIST_END,
                ChipsetDetector.PLATFORM_PREFIX + "canoe",
                ChipsetDetector.PHY_DRIVER_PREFIX + "1:cnss_pci",
                ChipsetDetector.NET_DRIVER_PREFIX + "wlan0:cnss_pci",
                "CON_MODE:/sys/module/qca_cld3_peach_v2/parameters/con_mode");
        ChipsetDetector.Report report = ChipsetDetector.evaluate(raw, true);
        assertEquals(ToolPackageManager.DeviceMonitorCapability.MONITOR_ONLY, report.capability);
        assertEquals("qualcomm_qcacld_3.0", report.chipsetId);
        assertTrue(report.evidence.contains("platform=canoe"));
    }

    @Test public void cnssWithoutAConModeModuleIsStillQualcomm() {
        // Some builds hide the parameter; the glue driver plus the SoC platform
        // still identify the vendor, without claiming a QCACLD generation.
        String raw = String.join("\n",
                ChipsetDetector.IWLIST_BEGIN,
                "Wiphy phy1",
                "\tSupported interface modes:",
                "\t\t * managed",
                ChipsetDetector.IWLIST_END,
                ChipsetDetector.PLATFORM_PREFIX + "canoe",
                ChipsetDetector.PHY_DRIVER_PREFIX + "1:cnss_pci",
                "CON_MODE:none");
        ChipsetDetector.Report report = ChipsetDetector.evaluate(raw, true);
        assertEquals(ToolPackageManager.DeviceMonitorCapability.NO_MONITOR, report.capability);
        assertEquals("qualcomm", report.chipsetId);
    }
}
