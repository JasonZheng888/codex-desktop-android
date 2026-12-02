package com.ai.codex;

import android.app.Activity;
import android.content.Context;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Display;
import android.view.WindowManager;
import androidx.core.util.Consumer;
import androidx.window.WindowSdkExtensions;
import androidx.window.java.layout.WindowInfoTrackerCallbackAdapter;
import androidx.window.layout.DisplayFeature;
import androidx.window.layout.FoldingFeature;
import androidx.window.layout.WindowInfoTracker;
import androidx.window.layout.WindowLayoutInfo;

/**
 * Observes physical folding features using the OEM's public WindowManager extension.
 *
 * The display-area WindowContext is deliberately independent from the Activity:
 * an inner-screen split window may not intersect the hinge and must not be
 * classified as folded. No dimensions, Samsung state IDs, sensors with guessed
 * thresholds, hidden DeviceStateManager APIs or device-state requests are used.
 */
final class CodexPostureController implements AutoCloseable {
    enum State { WAITING, INNER, NO_INNER_FEATURE, UNAVAILABLE }
    interface Listener { void onPostureChanged(State state); }

    private final Activity activity;
    private final Listener listener;
    private final DisplayManager displays;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final WindowInfoTrackerCallbackAdapter tracker;
    private final Consumer<WindowLayoutInfo> layoutListener = this::onLayout;
    private final DisplayManager.DisplayListener displayListener = new DisplayManager.DisplayListener() {
        @Override public void onDisplayAdded(int id) { refreshDisplay(); }
        @Override public void onDisplayRemoved(int id) { refreshDisplay(); }
        @Override public void onDisplayChanged(int id) { refreshDisplay(); }
    };
    private Context displayArea;
    private int trackedDisplay = Display.INVALID_DISPLAY;
    private boolean running;
    private boolean displayAreaSupported;
    private boolean activityRegistered;
    private boolean displayRegistered;
    private State state = State.WAITING;

    CodexPostureController(Activity activity, Listener listener) {
        this.activity = activity;
        this.listener = listener;
        displays = activity.getSystemService(DisplayManager.class);
        tracker = new WindowInfoTrackerCallbackAdapter(WindowInfoTracker.getOrCreate(activity));
    }

    State getState() { return state; }

    void start() {
        if (running) return;
        running = true;
        int extension;
        try { extension = WindowSdkExtensions.getInstance().getExtensionVersion(); }
        catch (RuntimeException | LinkageError unavailable) { extension = 0; }
        Log.i("Codex-Posture", "Window extension=" + extension);
        displayAreaSupported = Build.VERSION.SDK_INT >= 31 && extension >= 2;
        if (displays != null) {
            displays.registerDisplayListener(displayListener, main);
            displayRegistered = true;
        }
        refreshDisplay();
    }

    void refreshDisplay() {
        if (!running) return;
        if (!displayAreaSupported) {
            observeActivity();
            return;
        }
        Display display = activity.getDisplay();
        if (display == null || !display.isValid()) {
            detachContext();
            publish(State.WAITING);
            return;
        }
        if (displayArea != null && trackedDisplay == display.getDisplayId()) return;
        detachContext();
        publish(State.WAITING);
        try {
            // No overlay/window is added and no overlay permission is requested.
            // Android associates this context with the display's application area.
            displayArea = activity.getApplicationContext().createWindowContext(
                    display, WindowManager.LayoutParams.TYPE_APPLICATION, null);
            trackedDisplay = display.getDisplayId();
            tracker.addWindowLayoutInfoListener(displayArea, activity.getMainExecutor(), layoutListener);
        } catch (RuntimeException | LinkageError exception) {
            detachContext();
            Log.w("Codex-Posture", "Display-area posture API unavailable", exception);
            displayAreaSupported = false;
            observeActivity();
        }
    }

    private void observeActivity() {
        if (activityRegistered) return;
        try {
            activityRegistered = true;
            tracker.addWindowLayoutInfoListener(activity, activity.getMainExecutor(), layoutListener);
        } catch (RuntimeException | LinkageError unavailable) {
            activityRegistered = false;
            Log.w("Codex-Posture", "Activity posture API unavailable", unavailable);
            publish(State.UNAVAILABLE);
        }
    }

    private void onLayout(WindowLayoutInfo info) {
        if (!running) return;
        boolean inner = false;
        for (DisplayFeature feature : info.getDisplayFeatures()) {
            if (!(feature instanceof FoldingFeature)) continue;
            CodexFoldableLayout.remember(activity);
            FoldingFeature.State fold = ((FoldingFeature) feature).getState();
            if (fold == FoldingFeature.State.FLAT || fold == FoldingFeature.State.HALF_OPENED) {
                inner = true;
                break;
            }
        }
        Log.i("Codex-Posture", "Display-area layout=" + info + " inner=" + inner);
        // Empty layout means there is no usable inner folding feature on this
        // display, not a claim about a Samsung physical posture identifier.
        // An Activity-only listener can miss a hinge outside a split window.
        // Retain the conservative inner-display gate when display-area data is unavailable.
        publish(inner ? State.INNER : (displayAreaSupported ? State.NO_INNER_FEATURE : State.UNAVAILABLE));
    }

    private void publish(State next) {
        if (state == next) return;
        state = next;
        listener.onPostureChanged(next);
    }

    private void detachContext() {
        if (displayArea != null) tracker.removeWindowLayoutInfoListener(layoutListener);
        displayArea = null;
        trackedDisplay = Display.INVALID_DISPLAY;
    }

    @Override public void close() {
        running = false;
        if (displayRegistered) displays.unregisterDisplayListener(displayListener);
        displayRegistered = false;
        if (activityRegistered) tracker.removeWindowLayoutInfoListener(layoutListener);
        activityRegistered = false;
        detachContext();
    }
}
