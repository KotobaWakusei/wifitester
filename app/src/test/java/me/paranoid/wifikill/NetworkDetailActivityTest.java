package me.paranoid.wifikill;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;

import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.widget.Button;

import androidx.appcompat.app.AlertDialog;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

/**
 * Regression test for the "forget network" confirmation dialog.
 *
 * <p>The positive button used to be labelled {@code action_cancel}, so the
 * dialog showed two identical "cancel" buttons and tapping the left one
 * deleted the saved network. The positive button must carry the explicit
 * {@code action_yes} label, and the two buttons must never read the same.</p>
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class NetworkDetailActivityTest {

    private static final String SSID = "TestNet";
    private static final String BSSID = "aa:bb:cc:dd:ee:ff";

    @Test
    public void forgetDialogConfirmAndCancelButtonsDiffer() throws Exception {
        Context app = RuntimeEnvironment.getApplication();
        Intent intent = new Intent(app, NetworkDetailActivity.class);
        intent.putExtra(NetworkDetailActivity.EXTRA_SSID, SSID);
        intent.putExtra(NetworkDetailActivity.EXTRA_BSSID, BSSID);
        intent.putExtra(NetworkDetailActivity.EXTRA_CAPABILITIES, "[WPA2-PSK-CCMP]");
        intent.putExtra(NetworkDetailActivity.EXTRA_LEVEL, -45);
        intent.putExtra(NetworkDetailActivity.EXTRA_FREQUENCY, 2437);

        // A saved current connection is required, otherwise the activity shows
        // the "unavailable" variant instead of the removal confirmation.
        WifiManager manager =
                (WifiManager) app.getSystemService(Context.WIFI_SERVICE);
        WifiInfo info = manager.getConnectionInfo();
        if (info == null) {
            Constructor<WifiInfo> ctor = WifiInfo.class.getDeclaredConstructor();
            ctor.setAccessible(true);
            info = ctor.newInstance();
        }
        Shadows.shadowOf(info).setNetworkId(42);
        // The merged findNetworkId also verifies the BSSID of the current
        // connection before handing out the network id; without this the
        // activity falls into the "unavailable" dialog instead.
        Shadows.shadowOf(info).setBSSID(BSSID);
        Shadows.shadowOf(manager).setConnectionInfo(info);

        try (ActivityController<NetworkDetailActivity> controller =
                Robolectric.buildActivity(NetworkDetailActivity.class, intent)) {
            NetworkDetailActivity activity = controller.setup().get();

            Method forget =
                    NetworkDetailActivity.class.getDeclaredMethod("forgetNetwork");
            forget.setAccessible(true);
            forget.invoke(activity);

            Dialog latest = ShadowDialog.getLatestDialog();
            assertNotNull("forget confirmation dialog must be shown", latest);

            AlertDialog dialog = (AlertDialog) latest;
            Button positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            Button negative = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
            assertNotNull(positive);
            assertNotNull(negative);

            String yes = activity.getString(R.string.action_yes);
            String cancel = activity.getString(R.string.action_cancel);
            assertEquals("positive button must read the explicit confirm label",
                    yes, positive.getText().toString());
            assertEquals("negative button must read cancel",
                    cancel, negative.getText().toString());
            assertNotEquals("the two buttons must never share one label",
                    positive.getText().toString(), negative.getText().toString());
        }
    }
}
