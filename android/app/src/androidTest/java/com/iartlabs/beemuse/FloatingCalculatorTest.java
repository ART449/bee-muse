package com.iartlabs.beemuse;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Instrumentation;
import android.app.UiAutomation;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class FloatingCalculatorTest {
    private static final String BEE = "com.iartlabs.beemuse";
    private static final String CALC = "org.fossify.math";
    private static final String DISPLAY = CALC + ":id/result";
    private static final String COMMAND = BEE + ":id/bee_command";
    private static final String BUBBLE = BEE + ":id/bee_bubble";
    private UiAutomation ui;
    private File evidence;
    private Context app;

    @Test public void issueCommandOverCalculatorAndReadItsDisplay() throws Exception {
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        ui = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
        assertTrue("This probe requires a disposable emulator", shell("getprop ro.kernel.qemu").equals("1")
                || shell("getprop ro.boot.qemu").equals("1"));
        AccessibilityServiceInfo info = ui.getServiceInfo();
        info.flags |= AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS | AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
        ui.setServiceInfo(info);
        app = instrumentation.getTargetContext();
        evidence = new File(app.getFilesDir(), "overlay-proof");
        assertTrue(evidence.isDirectory() || evidence.mkdirs());
        String enabled = shell("settings get secure enabled_accessibility_services");
        String global = shell("settings get secure accessibility_enabled");
        SharedPreferences prefs = app.getSharedPreferences("device", Context.MODE_PRIVATE);
        boolean wasFloating = prefs.getBoolean(FloatingControls.PREFERENCE, false);
        String component = BEE + "/" + BEE + ".BeeAccessibilityService";
        try {
            if (!Arrays.asList(enabled.split(":")).contains(component)) {
                String list = enabled.equals("null") || enabled.isEmpty() ? component : enabled + ":" + component;
                shell("settings put secure enabled_accessibility_services " + list);
            }
            shell("settings put secure accessibility_enabled 1");
            waitFor("BeeAccessibilityService connected", () -> {
                AtomicBoolean connected = new AtomicBoolean();
                instrumentation.runOnMainSync(() -> connected.set(BeeAccessibilityService.active != null));
                return connected.get();
            });
            shell("am start -W -n " + BEE + "/.DeviceActivity");
            String toggle = "Mostrar abeja flotante sobre las aplicaciones";
            waitFor("floating control switch", () -> byText(BEE, toggle) != null);
            if (!byText(BEE, toggle).isChecked()) tap(byText(BEE, toggle));
            waitFor("floating control enabled", () -> prefs.getBoolean(FloatingControls.PREFERENCE, false));
            launchCalculator();
            waitFor("zero in org.fossify.math:id/result", () -> displayIs("0"));
            waitFor("bee bubble visible over Calculator", () -> byId(BEE, BUBBLE) != null);
            screenshot("01-calculadora-cero");
            String boundary = latestEventId();

            openAndType();
            shell("am start -W -a android.settings.SETTINGS");
            waitFor("discard draft after switching to Settings", () ->
                    hasApplication("com.android.settings") && byId(BEE, COMMAND) == null);
            launchCalculator();
            waitFor("original value after the cancelled draft", () -> displayIs("0") && byId(BEE, BUBBLE) != null);
            assertNull("The cancelled draft must not generate a verified receipt", receiptAfter(boundary));

            openAndType();
            screenshot("02-orden-sobre-calculadora");
            // The test touches only Bee-Muse. The production accessibility service presses the digit.
            tap(byId(BEE, BEE + ":id/bee_send"));
            waitFor("7 in Calculator's result field", () -> displayIs("7"));
            waitFor("a new Bee-Muse readback receipt", () -> receiptAfter(boundary) != null);
            waitFor("controls collapsed", () -> byId(BEE, COMMAND) == null && byId(BEE, BUBBLE) != null);
            screenshot("03-calculadora-siete");
            JSONObject proof = new JSONObject().put("android_api", Build.VERSION.SDK_INT)
                    .put("device", Build.MODEL).put("package", CALC).put("readout_id", DISPLAY)
                    .put("before", "0").put("after", "7").put("command", "pulsa 7")
                    .put("input", "typed in accessibility overlay").put("cancelled_draft_display", "0")
                    .put("receipt", receiptAfter(boundary));
            try (FileOutputStream out = new FileOutputStream(new File(evidence, "resultado.json"))) {
                out.write(proof.toString(2).getBytes(StandardCharsets.UTF_8));
            }
            android.util.Log.i("BeeMuseOverlayProof", proof.toString());
        } catch (AssertionError | RuntimeException | IOException failure) {
            android.util.Log.e("BeeMuseOverlayProof", "Estado antes de la limpieza: " + windowSummary());
            try { screenshot("fallo-en-la-prueba"); } catch (Exception | AssertionError ignored) { }
            throw failure;
        } finally {
            prefs.edit().putBoolean(FloatingControls.PREFERENCE, wasFloating).commit();
            restoreSetting("enabled_accessibility_services", enabled);
            restoreSetting("accessibility_enabled", global);
        }
    }

    private void openAndType() {
        tap(byId(BEE, BUBBLE));
        waitFor("command editor over Calculator", () -> byId(BEE, COMMAND) != null && displayIs("0"));
        Bundle args = new Bundle();
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "pulsa 7");
        assertTrue(byId(BEE, COMMAND).performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args));
        waitFor("typed command", () -> {
            AccessibilityNodeInfo field = byId(BEE, COMMAND);
            return field != null && "pulsa 7".contentEquals(String.valueOf(field.getText()));
        });
    }

    private void launchCalculator() throws IOException {
        Intent launch = app.getPackageManager().getLaunchIntentForPackage(CALC);
        assertNotNull("Installed Calculator must expose a launcher", launch);
        ComponentName activity = launch.getComponent();
        assertNotNull("Launcher activity", activity);
        assertEquals(CALC, activity.getPackageName());
        String reply = shell("am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n "
                + activity.flattenToString());
        android.util.Log.i("BeeMuseOverlayProof", "Lanzamiento: " + reply);
        assertTrue(reply, reply.contains("Status: ok"));
        waitFor("visible Fossify Calculator application window", () -> hasApplication(CALC));
    }

    private String windowSummary() {
        StringBuilder summary = new StringBuilder();
        for (AccessibilityWindowInfo window : ui.getWindows()) {
            AccessibilityNodeInfo root = window.getRoot();
            summary.append("\nventana ").append(window.getId()).append(" tipo ").append(window.getType())
                    .append(" activa ").append(window.isActive()).append(" foco ").append(window.isFocused());
            if (root == null) continue;
            String owner = String.valueOf(root.getPackageName());
            summary.append(" paquete ").append(owner);
            if (!CALC.equals(owner) && !BEE.equals(owner)) continue;
            ArrayDeque<AccessibilityNodeInfo> nodes = new ArrayDeque<>();
            nodes.add(root);
            int count = 0;
            while (!nodes.isEmpty() && ++count <= 150) {
                AccessibilityNodeInfo node = nodes.removeFirst();
                String id = node.getViewIdResourceName();
                if (id != null) {
                    summary.append(' ').append(id);
                    if (DISPLAY.equals(id)) summary.append('=').append(node.getText());
                }
                for (int i = 0; i < node.getChildCount(); i++) {
                    AccessibilityNodeInfo child = node.getChild(i);
                    if (child != null) nodes.addLast(child);
                }
            }
        }
        return summary.toString();
    }

    private void restoreSetting(String key, String value) throws IOException {
        shell(value.equals("null") || value.isEmpty() ? "settings delete secure " + key
                : "settings put secure " + key + " " + value);
    }

    private String shell(String command) throws IOException {
        try (InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(command));
             ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            byte[] buf = new byte[2048];
            int n;
            while ((n = in.read(buf)) >= 0) bytes.write(buf, 0, n);
            return bytes.toString("UTF-8").trim();
        }
    }

    private static void waitFor(String step, BooleanSupplier predicate) {
        long stop = SystemClock.uptimeMillis() + 12000;
        while (SystemClock.uptimeMillis() < stop) {
            if (predicate.getAsBoolean()) return;
            SystemClock.sleep(100);
        }
        fail(step);
    }

    private boolean hasApplication(String pkg) {
        for (AccessibilityWindowInfo window : ui.getWindows()) {
            AccessibilityNodeInfo root = window.getRoot();
            if (window.getType() == AccessibilityWindowInfo.TYPE_APPLICATION && root != null
                    && pkg.equals(String.valueOf(root.getPackageName()))) return true;
        }
        return false;
    }

    private AccessibilityNodeInfo byId(String pkg, String id) { return find(pkg, id, false); }
    private AccessibilityNodeInfo byText(String pkg, String label) { return find(pkg, label, true); }

    private AccessibilityNodeInfo find(String pkg, String selector, boolean text) {
        for (AccessibilityWindowInfo window : ui.getWindows()) {
            AccessibilityNodeInfo root = window.getRoot();
            if (root == null || !pkg.equals(String.valueOf(root.getPackageName()))) continue;
            List<AccessibilityNodeInfo> nodes = text ? root.findAccessibilityNodeInfosByText(selector)
                    : root.findAccessibilityNodeInfosByViewId(selector);
            for (AccessibilityNodeInfo node : nodes) {
                if (node.refresh() && node.isVisibleToUser() &&
                        (!text || selector.equals(String.valueOf(node.getText())))) return node;
            }
        }
        return null;
    }

    private boolean displayIs(String value) {
        AccessibilityNodeInfo field = byId(CALC, DISPLAY);
        return field != null && value.equals(String.valueOf(field.getText()));
    }

    private void tap(AccessibilityNodeInfo node) {
        assertNotNull("Expected an overlay control or the setup switch", node);
        Rect bounds = new Rect();
        node.getBoundsInScreen(bounds);
        long down = SystemClock.uptimeMillis();
        for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            MotionEvent event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                    bounds.exactCenterX(), bounds.exactCenterY(), 0);
            event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
            try { assertTrue(ui.injectInputEvent(event, true)); } finally { event.recycle(); }
        }
    }

    private JSONArray journal() {
        try {
            return new JSONArray(app.getSharedPreferences("device-actions", Context.MODE_PRIVATE)
                    .getString("receipts", "[]"));
        } catch (org.json.JSONException e) { throw new AssertionError(e); }
    }

    private String latestEventId() {
        JSONObject row = journal().optJSONObject(0);
        return row == null ? "" : row.optString("event_id");
    }

    private JSONObject receiptAfter(String boundary) {
        JSONArray rows = journal();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null || row.optString("event_id").equals(boundary)) break;
            if ("label".equals(row.optString("action"))
                    && ("Visor verificado: 0 → 7 (" + DISPLAY + ")").equals(row.optString("result"))) return row;
        }
        return null;
    }

    private void screenshot(String name) throws IOException {
        Bitmap bitmap = ui.takeScreenshot();
        assertNotNull("emulator screenshot", bitmap);
        try (FileOutputStream out = new FileOutputStream(new File(evidence, name + ".png"))) {
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out));
        } finally { bitmap.recycle(); }
    }
}
