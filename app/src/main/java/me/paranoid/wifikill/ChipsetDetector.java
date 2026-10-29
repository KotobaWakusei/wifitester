package me.paranoid.wifikill;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Evidence-based chipset capability detection.
 *
 * <p>The previous implementation guessed the capability from the manufacturer
 * string ({@code samsung} was assumed to have NexMon, {@code xiaomi} was assumed
 * to be MediaTek, the chip generation was inferred from the Android SDK level).
 * None of those hold: every vendor ships both supported and unsupported Wi-Fi
 * parts, and the Android API level says nothing about the driver. This class
 * replaces the guesswork with facts collected from the device:</p>
 *
 * <ul>
 *   <li>{@code iw list} — the driver's own advertisement of the interface modes
 *       it supports; {@code monitor} there is the only portable signal.</li>
 *   <li>{@code /sys/class/ieee80211/phy*&#47;device/uevent} and
 *       {@code /sys/class/net/*&#47;device/driver} — the bound driver name
 *       ({@code qca_cld3_*}, {@code brcmfmac}, {@code ath9k_htc}, ...).</li>
 *   <li>{@code getprop ro.board.platform} — the SoC platform codename.</li>
 *   <li>the QCACLD {@code con_mode} module parameter — the global monitor switch
 *       Qualcomm builds expose instead of a monitor vdev.</li>
 * </ul>
 *
 * <p>Frame injection is never inferred: no probe can prove that a driver will
 * accept injected frames, so injection is only reported for external adapters
 * whose out-of-tree driver is known to support it. Everything else is reported
 * as monitor-only, which is what the project README already warns about.</p>
 *
 * <p>All parsing is static and free of Android APIs so it can be unit tested
 * without a device. Only {@link #probe(Context)} and the cache helpers touch
 * Android.</p>
 */
final class ChipsetDetector {

    /** Begin/end markers around the {@code iw list} dump. */
    static final String IWLIST_BEGIN = "__CHIP_IWLIST__";
    static final String IWLIST_END = "__CHIP_IWLIST_END__";
    static final String PLATFORM_PREFIX = "CHIP_PLATFORM ";
    static final String PHY_DRIVER_PREFIX = "CHIP_PHYDRIVER ";
    static final String NET_DRIVER_PREFIX = "CHIP_IFDRIVER ";

    private static final String PREFS = "chipset_probe";
    private static final String KEY_RAW = "raw";

    /**
     * External adapters whose in-tree driver supports both monitor mode and
     * frame injection. These are the only setups where "supports injection" is
     * a fact rather than a promise.
     */
    static final String[] INJECTION_DRIVERS = {"ath9k_htc", "rt2800usb", "zd1211rw"};

    /** Qualcomm SoC platform codenames reported by {@code ro.board.platform}. */
    static final String[] QUALCOMM_PLATFORMS = {
            // SM/older naming
            "kona", "lahaina", "taro", "pineapple", "sun", "kalama", "crow",
            "bengal", "atoll", "holi", "parrot", "trinket", "msmnile",
            "niobe", "diwali", "blair", "chora", "malabar", "cindy",
            // Newer platform codenames seen on shipping Android 15/16 devices.
            "canoe", "pakala", "glymur", "pitti", "mahua", "shikra", "cliffs",
            "hamoa", "purwa", "tuna"
    };

    /**
     * Driver names that mean "Qualcomm WLAN". Android binds the WLAN device to
     * the CNSS PCIe glue driver ({@code cnss_pci}) rather than to the QCACLD
     * module, so the driver name alone does not say QCACLD; the con_mode module
     * name ({@code qca_cld3_*}) does.
     */
    static final String[] QUALCOMM_DRIVERS = {"cnss_pci", "cnss_sdio", "qca_cld3", "wlan"};

    /** Outcome of one detection run, together with the facts it was based on. */
    static final class Report {
        /** Capability shown to the user and used to gate the active modules. */
        final ToolPackageManager.DeviceMonitorCapability capability;
        /** Key into {@code tool_packages/config.json#supported_devices}, or "". */
        final String chipsetId;
        /** Language-neutral technical tokens; numbers and names only. */
        final String evidence;
        /** True when a root probe actually ran and produced parsable output. */
        final boolean probed;

        Report(ToolPackageManager.DeviceMonitorCapability capability, String chipsetId,
               String evidence, boolean probed) {
            this.capability = capability;
            this.chipsetId = chipsetId == null ? "" : chipsetId;
            this.evidence = evidence == null ? "" : evidence;
            this.probed = probed;
        }

        @Override public String toString() {
            return capability + " chipset=" + chipsetId + " evidence=" + evidence;
        }
    }

    private ChipsetDetector() {
    }

    // ---- probing ----------------------------------------------------------

    /**
     * One root command that collects every fact the detector needs. Markers are
     * plain prefixed lines so the output stays readable in the diagnostic
     * report even when a section is empty.
     */
    static String probeCommand() {
        return "echo " + IWLIST_BEGIN + "; iw list 2>&1; echo " + IWLIST_END + "; "
                + platformLines()
                + driverLines()
                + IwMonitorModeBackend.CON_MODE_DISCOVERY;
    }

    /** Platform line only; separated so a merged probe can reuse it. */
    static String platformLines() {
        return "echo \"" + PLATFORM_PREFIX + "$(getprop ro.board.platform 2>/dev/null)\"; ";
    }

    /** Driver discovery lines only; separated so a merged probe can reuse them. */
    static String driverLines() {
        return
                // phy*/device links to the SDIO/PCIe/USB function whose bound
                // driver is the WLAN driver. Virtual interfaces do not have one.
                "for u in /sys/class/ieee80211/phy*/device/uevent; do "
                + "[ -r \"$u\" ] || continue; "
                + "p=${u%/uevent}; p=${p%/*}; p=${p##*/phy}; "
                + "d=$(sed -n 's/^DRIVER=//p' \"$u\" 2>/dev/null | head -n 1); "
                + "[ -n \"$d\" ] && echo \"" + PHY_DRIVER_PREFIX + "$p:$d\"; "
                + "done 2>/dev/null; "
                // Physical netdevs with a device node (USB dongles) report the
                // driver as a symlink basename.
                + "for i in /sys/class/net/*; do "
                + "[ -e \"$i/device\" ] || continue; "
                + "b=${i##*/}; "
                + "d=$(basename \"$(readlink -f \"$i/device/driver\" 2>/dev/null)\" 2>/dev/null); "
                + "[ -n \"$d\" ] && [ \"$d\" != \"/\" ] && echo \"" + NET_DRIVER_PREFIX + "$b:$d\"; "
                + "done 2>/dev/null; ";
    }

    /**
     * Runs {@link #probeCommand()} under root, caches the raw output and returns
     * the parsed report. A failed probe (no root, timeout) leaves the previous
     * cache untouched and falls back to it.
     */
    static Report probe(Context context) {
        RootShell.Result result = RootShell.run(context, probeCommand(), RootShell.TIMEOUT_PROBE);
        String raw = result == null ? null : result.output;
        if (raw == null || !raw.contains(IWLIST_BEGIN)) {
            return cached(context);
        }
        return adopt(context, raw);
    }

    /**
     * Parses a probe report that was already produced by a merged root session
     * and caches it. Callers that batch several probes into one {@code su}
     * invocation use this to avoid a second {@code iw list} round trip.
     */
    static Report adopt(Context context, String raw) {
        if (raw == null || !raw.contains(IWLIST_BEGIN)) {
            return cached(context);
        }
        cache(context, raw);
        return evaluate(raw, true);
    }

    /** Report for the last cached probe, without touching the device. */
    static Report cached(Context context) {
        return evaluate(raw(context), false);
    }

    static void cache(Context context, String raw) {
        prefs(context).edit().putString(KEY_RAW, raw).apply();
    }

    private static String raw(Context context) {
        if (context == null) return null;
        return prefs(context).getString(KEY_RAW, null);
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ---- evaluation -------------------------------------------------------

    /**
     * Turns raw probe output into a capability decision.
     *
     * <p>Order matters: an external adapter that is known to inject outranks
     * the internal radio, because the adapter is what the user would actually
     * test with.</p>
     */
    static Report evaluate(String probeOutput, boolean probed) {
        if (probeOutput == null || !probeOutput.contains(IWLIST_BEGIN)) {
            return new Report(ToolPackageManager.DeviceMonitorCapability.UNKNOWN, "",
                    "probe=no-data", probed);
        }

        String iwList = parseSection(probeOutput, IWLIST_BEGIN, IWLIST_END);
        List<String> drivers = parseDrivers(probeOutput);
        String platform = parsePlatform(probeOutput);
        List<String> modes = parseSupportedModes(iwList);
        boolean monitor = modes != null && modes.contains("monitor");
        String conMode = IwMonitorModeBackend.parseConModePath(probeOutput);
        String otg = injectionDriver(drivers);
        String chipset = classifyChipset(drivers, platform, conMode);
        String evidence = evidence(drivers, platform, modes, monitor, conMode, otg);

        ToolPackageManager.DeviceMonitorCapability capability;
        if (otg != null) {
            // A dongle with a mainline injection driver: the reported capability
            // belongs to that adapter, not to the internal radio.
            capability = ToolPackageManager.DeviceMonitorCapability.FULL_MONITOR_INJECTION;
            chipset = "otg_" + otg;
        } else if (monitor || conMode != null) {
            // The driver accepts a monitor interface. Injection stays unproven.
            capability = ToolPackageManager.DeviceMonitorCapability.MONITOR_ONLY;
        } else if (modes != null) {
            // The driver listed its interface modes and monitor was not among
            // them: a definitive negative.
            capability = ToolPackageManager.DeviceMonitorCapability.NO_MONITOR;
        } else {
            // No usable "Supported interface modes" block: iw is missing or the
            // driver is silent. Saying NO_MONITOR here would be a guess.
            capability = ToolPackageManager.DeviceMonitorCapability.UNKNOWN;
        }
        return new Report(capability, chipset, evidence, probed);
    }

    /** Body of a marker-delimited section, or null when a marker is missing. */
    static String parseSection(String output, String begin, String end) {
        if (output == null) return null;
        int from = output.indexOf(begin);
        if (from < 0) return null;
        int bodyStart = output.indexOf('\n', from);
        if (bodyStart < 0) return null;
        int to = output.indexOf(end, bodyStart);
        if (to < 0) to = output.length();
        return output.substring(bodyStart + 1, to);
    }

    /**
     * Interface modes listed under "Supported interface modes" in {@code iw
     * list}. Returns null when the driver printed no such section (iw missing,
     * or the PHY was not readable), which is different from an empty list.
     */
    static List<String> parseSupportedModes(String iwList) {
        if (iwList == null) return null;
        String header = "Supported interface modes:";
        int at = iwList.indexOf(header);
        if (at < 0) return null;
        List<String> modes = new ArrayList<>();
        String tail = iwList.substring(at + header.length());
        for (String line : tail.split("\n", -1)) {
            if (line.isEmpty()) continue;
            // Entries are indented; the next top-level key starts at column 0.
            if (!(line.startsWith(" ") || line.startsWith("\t"))) break;
            String entry = line.trim();
            if (entry.startsWith("* ") || entry.startsWith("- ")) {
                entry = entry.substring(2).trim();
            }
            if (!entry.isEmpty()) modes.add(entry);
        }
        return modes;
    }

    /** Driver names from the {@code CHIP_PHYDRIVER} / {@code CHIP_IFDRIVER} lines. */
    static List<String> parseDrivers(String output) {
        LinkedHashSet<String> drivers = new LinkedHashSet<>();
        for (String line : markerValues(output)) {
            int colon = line.indexOf(':');
            if (colon <= 0 || colon == line.length() - 1) continue;
            drivers.add(line.substring(colon + 1).trim().toLowerCase(java.util.Locale.ROOT));
        }
        return new ArrayList<>(drivers);
    }

    private static List<String> markerValues(String output) {
        List<String> values = new ArrayList<>();
        if (output == null) return values;
        for (String line : output.split("\n", -1)) {
            String trimmed = line.trim();
            if (trimmed.startsWith(PHY_DRIVER_PREFIX)) {
                values.add(trimmed.substring(PHY_DRIVER_PREFIX.length()).trim());
            } else if (trimmed.startsWith(NET_DRIVER_PREFIX)) {
                values.add(trimmed.substring(NET_DRIVER_PREFIX.length()).trim());
            }
        }
        return values;
    }

    static String parsePlatform(String output) {
        if (output == null) return "";
        for (String line : output.split("\n", -1)) {
            String trimmed = line.trim();
            if (trimmed.startsWith(PLATFORM_PREFIX)) {
                return trimmed.substring(PLATFORM_PREFIX.length()).trim()
                        .toLowerCase(java.util.Locale.ROOT);
            }
        }
        return "";
    }

    /** The first driver known to support injection, or null. */
    static String injectionDriver(List<String> drivers) {
        for (String known : INJECTION_DRIVERS) {
            for (String driver : drivers) {
                // Driver names carry suffixes ("ath9k_htc" vs "ath9k_htc_usb").
                if (driver.startsWith(known)) return known;
            }
        }
        return null;
    }

    static boolean isQualcommPlatform(String platform) {
        if (platform == null || platform.isEmpty()) return false;
        if (platform.matches("^(msm|sdm|sm)[0-9].*")) return true;
        for (String name : QUALCOMM_PLATFORMS) {
            if (name.equals(platform)) return true;
        }
        return false;
    }

    /**
     * Best-supported chipset key for the collected evidence. Keys mirror
     * {@code tool_packages/config.json#supported_devices}; "" means the device
     * did not reveal enough to name its part.
     *
     * <p>The con_mode module name is the most specific Qualcomm evidence
     * available: {@code qca_cld3_peach_v2} names the QCACLD generation and the
     * platform integration, while the device driver is only {@code cnss_pci}.</p>
     */
    static String classifyChipset(List<String> drivers, String platform, String conMode) {
        if (conMode != null && conMode.contains("/qca_cld3_"))
            return "qualcomm_qcacld_3.0";
        if (conMode != null && conMode.contains("/qca_cld2_"))
            return "qualcomm_qcacld_2.0";
        for (String driver : drivers) {
            if (driver.contains("cld3") || driver.contains("qcacld"))
                return "qualcomm_qcacld_3.0";
        }
        if (conMode != null && conMode.contains("qca_cld3")) return "qualcomm_qcacld_3.0";
        for (String driver : drivers) {
            if (driver.contains("brcmfmac") || driver.contains("bcmdhd")
                    || driver.startsWith("bcm"))
                return "broadcom";
        }
        for (String driver : drivers) {
            if (driver.matches("^mt[0-9].*") || driver.contains("mediatek")
                    || driver.contains("mtk") || driver.startsWith("connac"))
                return "mediatek";
        }
        for (String driver : drivers) {
            if (driver.contains("hisi") || driver.contains("wcn")) return "hisilicon";
        }
        for (String driver : drivers) {
            if (driver.contains("slsi")) return "samsung";
        }
        if (platform != null) {
            if (platform.matches("^mt[0-9].*") || platform.contains("mediatek")) return "mediatek";
            if (platform.matches("^hi[0-9].*") || platform.contains("kirin")) return "hisilicon";
            if (platform.startsWith("exynos")) return "samsung";
            if (isQualcommPlatform(platform)) return "qualcomm";
        }
        for (String driver : drivers) {
            for (String known : QUALCOMM_DRIVERS) {
                if (driver.equals(known) || driver.startsWith(known + "_")
                        || driver.startsWith(known + "-")) return "qualcomm";
            }
        }
        return "";
    }

    /** Language-neutral evidence tokens, in a stable order. */
    private static String evidence(List<String> drivers, String platform, List<String> modes,
                                   boolean monitor, String conMode, String otg) {
        StringBuilder out = new StringBuilder();
        append(out, "driver", drivers.isEmpty() ? "none" : String.join("+", drivers));
        append(out, "platform", platform == null || platform.isEmpty() ? "none" : platform);
        append(out, "iw-list", modes == null ? "unavailable" : monitor ? "monitor" : "no-monitor");
        append(out, "con-mode", conMode == null ? "absent" : "present");
        if (otg != null) append(out, "otg", otg);
        return out.toString();
    }

    private static void append(StringBuilder out, String key, String value) {
        if (out.length() > 0) out.append("; ");
        out.append(key).append('=').append(value);
    }
}
