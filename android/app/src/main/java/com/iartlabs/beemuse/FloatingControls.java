package com.iartlabs.beemuse;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;

/** Local, opt-in command surface owned by the enabled accessibility service. */
final class FloatingControls implements SharedPreferences.OnSharedPreferenceChangeListener {
    static final String PREFERENCE = "floating_controls";
    private final BeeAccessibilityService service;
    private final Context theme;
    private final WindowManager windows;
    private final SharedPreferences preferences;
    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean scheduled;
    private final Runnable sync = () -> {
        scheduled = false;
        syncWindow();
    };
    private View window;
    private BeeAccessibilityService.Target target;
    private EditText input;
    private TextView status;
    private SpeechRecognizer recognizer;
    private boolean pending;
    private boolean closed;
    private int generation;
    private String lastResult = "";

    FloatingControls(BeeAccessibilityService service) {
        this.service = service;
        theme = new ContextThemeWrapper(service, android.R.style.Theme_Material_Light);
        windows = service.getSystemService(WindowManager.class);
        preferences = service.getSharedPreferences("device", Context.MODE_PRIVATE);
        preferences.registerOnSharedPreferenceChangeListener(this);
        windowsChanged();
    }

    @Override public void onSharedPreferenceChanged(SharedPreferences prefs, String key) {
        if (key == null || PREFERENCE.equals(key)) {
            reset();
            windowsChanged();
        }
    }

    void windowsChanged() {
        if (!closed && preferences.getBoolean(PREFERENCE, false) && !scheduled) {
            scheduled = true;
            main.post(sync);
        }
    }

    private void syncWindow() {
        if (closed || !preferences.getBoolean(PREFERENCE, false)) return;
        AccessibilityNodeInfo app = service.applicationUnderControls();
        if (app == null) {
            // During IME/overlay teardown, the foreground check below owns the deadline.
            if ((window != null || target != null) && (!pending || !duringTeardown(service.getRootInActiveWindow()))) {
                reset();
            }
            return;
        }
        if (target != null && !target.matches(app)) {
            lastResult = "Cambió la ventana. Orden cancelada.";
            reset();
        }
        if (!pending && window == null) showBubble();
    }

    private int dp(int value) {
        return Math.round(value * service.getResources().getDisplayMetrics().density);
    }

    private GradientDrawable background(int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    private void attach(View view, int width, int height, boolean focusable) {
        int flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL;
        if (!focusable) flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(width, height,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, flags, PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.START;
        params.x = dp(6);
        params.y = dp(64);
        params.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN;
        params.setTitle("Bee-Muse");
        try {
            windows.addView(view, params);
            window = view;
        } catch (WindowManager.BadTokenException | WindowManager.InvalidDisplayException e) {
            reset();
        }
    }

    private void showBubble() {
        Button bee = new Button(theme);
        bee.setId(R.id.bee_bubble);
        bee.setText("🐝");
        bee.setTextSize(25);
        bee.setPadding(0, 0, 0, 0);
        bee.setContentDescription("Bee-Muse, dar una orden");
        bee.setBackground(background(0xffffc34d, 28));
        bee.setOnClickListener(v -> openPanel());
        attach(bee, dp(54), dp(54), false);
    }

    private void openPanel() {
        BeeAccessibilityService.Target recipient = service.pinApplication();
        if (recipient == null) {
            toast("Esta pantalla requiere interacción directa.");
            return;
        }
        removeWindow();
        target = recipient;
        LinearLayout panel = new LinearLayout(theme);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(12), dp(8), dp(12), dp(6));
        panel.setBackground(background(0xfffdf5e6, 12));
        TextView title = new TextView(theme);
        title.setText("Bee-Muse · " + appName(recipient.pkg));
        title.setTextColor(Color.BLACK);
        panel.addView(title);
        input = new EditText(theme);
        input.setId(R.id.bee_command);
        input.setSingleLine(true);
        input.setHint("Orden para esta app");
        input.setImeOptions(EditorInfo.IME_ACTION_SEND);
        input.setOnEditorActionListener((v, id, event) -> {
            if (id != EditorInfo.IME_ACTION_SEND) return false;
            submit(v.getText().toString());
            return true;
        });
        panel.addView(input);
        LinearLayout row = new LinearLayout(theme);
        Button send = button("Enviar", () -> submit(input.getText().toString()));
        send.setId(R.id.bee_send);
        row.addView(send);
        row.addView(button("Dictar", this::listen));
        row.addView(button("Cerrar", () -> { reset(); windowsChanged(); }));
        panel.addView(row);
        status = new TextView(theme);
        status.setTextColor(Color.DKGRAY);
        status.setText(lastResult);
        panel.addView(status);
        int width = Math.min(dp(320), service.getResources().getDisplayMetrics().widthPixels - dp(12));
        attach(panel, width, WindowManager.LayoutParams.WRAP_CONTENT, true);
    }

    private String appName(String pkg) {
        PackageManager pm = service.getPackageManager();
        try {
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (PackageManager.NameNotFoundException e) {
            return pkg;
        }
    }

    private Button button(String label, Runnable action) {
        Button b = new Button(theme);
        b.setText(label);
        b.setAllCaps(false);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setOnClickListener(v -> action.run());
        return b;
    }

    private void submit(String text) {
        if (target == null || pending) return;
        DeviceActions action;
        try {
            action = DeviceActions.parse(text);
        } catch (IllegalArgumentException e) {
            status.setText(e.getMessage());
            return;
        }
        if (action.type.equals("open") || action.type.equals("unlock")) {
            status.setText("La abeja recibe gestos para la aplicación que estás viendo.");
            return;
        }
        BeeAccessibilityService.Target recipient = target;
        int request = ++generation;
        pending = true;
        removeWindow();
        main.post(() -> sendWhenReady(request, action, recipient, SystemClock.uptimeMillis() + 1600));
    }

    private boolean current(int request) {
        return !closed && pending && generation == request && preferences.getBoolean(PREFERENCE, false);
    }

    private void sendWhenReady(int request, DeviceActions action, BeeAccessibilityService.Target recipient, long deadline) {
        if (!current(request)) return;
        AccessibilityNodeInfo active = service.getRootInActiveWindow();
        AccessibilityNodeInfo app = service.applicationUnderControls();
        if (recipient.matches(active) && recipient.matches(app)) {
            service.execute(action, recipient, () -> current(request), result -> complete(request, result));
        } else if ((app == null || recipient.matches(app)) && (recipient.matches(active) || duringTeardown(active))
                && SystemClock.uptimeMillis() < deadline) {
            main.postDelayed(() -> sendWhenReady(request, action, recipient, deadline), 60);
        } else {
            complete(request, "La ventana elegida dejó de estar al frente. Orden cancelada.");
        }
    }

    private boolean duringTeardown(AccessibilityNodeInfo root) {
        if (service.getSystemService(android.app.KeyguardManager.class).isDeviceLocked()) return false;
        if (root == null) return true;
        AccessibilityWindowInfo info = root.getWindow();
        return info != null && (info.getType() == AccessibilityWindowInfo.TYPE_INPUT_METHOD
                || (info.getType() == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY
                && service.getPackageName().equals(String.valueOf(root.getPackageName()))));
    }

    private void complete(int request, String result) {
        if (!current(request)) return;
        lastResult = result;
        reset();
        toast(result);
        windowsChanged();
    }

    private void toast(String text) {
        Toast.makeText(service, text, Toast.LENGTH_SHORT).show();
    }

    private void listen() {
        if (recognizer != null || input == null) return;
        if (service.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            status.setText("Autoriza el micrófono en «Asistente y control del teléfono» o escribe la orden.");
            return;
        }
        int request = generation;
        try {
            boolean onDevice = Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(service);
            if (!onDevice && !SpeechRecognizer.isRecognitionAvailable(service)) {
                status.setText("Este Android no ofrece dictado. Puedes escribir la orden.");
                return;
            }
            SpeechRecognizer speech = onDevice ? SpeechRecognizer.createOnDeviceSpeechRecognizer(service)
                    : SpeechRecognizer.createSpeechRecognizer(service);
            recognizer = speech;
            speech.setRecognitionListener(new RecognitionListener() {
                public void onReadyForSpeech(Bundle b) {}
                public void onBeginningOfSpeech() {}
                public void onRmsChanged(float rms) {}
                public void onBufferReceived(byte[] data) {}
                public void onEndOfSpeech() {}
                public void onPartialResults(Bundle results) {}
                public void onEvent(int event, Bundle params) {}
                public void onError(int error) {
                    if (request != generation || recognizer != speech) return;
                    stopListening();
                    status.setText("Dictado no disponible (" + error + "). Puedes escribir la orden.");
                }
                public void onResults(Bundle results) {
                    if (request != generation || recognizer != speech) return;
                    stopListening();
                    ArrayList<String> words = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (words == null || words.isEmpty()) {
                        status.setText("Sin voz reconocida.");
                        return;
                    }
                    input.setText(words.get(0));
                    submit(words.get(0));
                }
            });
            Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-MX");
            status.setText("Escuchando una orden…");
            speech.startListening(intent);
        } catch (RuntimeException e) {
            stopListening();
            status.setText("No se pudo iniciar el dictado. Puedes escribir la orden.");
        }
    }

    private void stopListening() {
        SpeechRecognizer old = recognizer;
        recognizer = null;
        if (old != null) old.destroy();
    }

    private void removeWindow() {
        stopListening();
        if (window != null) {
            if (input != null) service.getSystemService(InputMethodManager.class)
                    .hideSoftInputFromWindow(input.getWindowToken(), 0);
            windows.removeViewImmediate(window);
            window = null;
        }
        input = null;
        status = null;
    }

    private void reset() {
        generation++;
        pending = false;
        target = null;
        removeWindow();
    }

    void interrupt() {
        reset();
        windowsChanged();
    }

    void close() {
        closed = true;
        preferences.unregisterOnSharedPreferenceChangeListener(this);
        main.removeCallbacksAndMessages(null);
        reset();
    }
}
