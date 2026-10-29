package me.paranoid.wifikill;

import static org.junit.Assert.assertTrue;

import android.content.Context;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.Arrays;
import java.util.List;

/**
 * Every chipset key the detector can report must exist in the packaged
 * manifest, otherwise the capability card would name a chipset that cannot be
 * looked up. Runs under Robolectric because org.json is part of the Android
 * runtime.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class ChipsetManifestTest {

    private static final List<String> DETECTABLE = Arrays.asList(
            "qualcomm_qcacld_3.0", "qualcomm_qcacld_2.0", "qualcomm",
            "broadcom", "mediatek", "hisilicon", "samsung",
            "otg_ath9k_htc", "otg_rt2800usb", "otg_zd1211rw");

    @Test public void everyDetectableChipsetHasAManifestEntry() throws Exception {
        Context app = RuntimeEnvironment.getApplication();
        String json = new String(readAll(app), java.nio.charset.StandardCharsets.UTF_8);
        JSONObject supported = new JSONObject(json).getJSONObject("supported_devices");
        for (String key : DETECTABLE) {
            assertTrue("config.json is missing " + key, supported.has(key));
        }
    }

    @Test public void theOldMisspelledQualcommKeyIsGone() throws Exception {
        Context app = RuntimeEnvironment.getApplication();
        String json = new String(readAll(app), java.nio.charset.StandardCharsets.UTF_8);
        JSONObject supported = new JSONObject(json).getJSONObject("supported_devices");
        assertTrue("qcald was a typo of qcacld and must not come back",
                !supported.has("qualcomm_qcald_3.0") && !supported.has("qualcomm_qcald_2.0"));
    }

    private static byte[] readAll(Context context) throws Exception {
        try (java.io.InputStream in = context.getAssets().open("tool_packages/config.json")) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) > 0) out.write(buffer, 0, read);
            return out.toByteArray();
        }
    }
}
