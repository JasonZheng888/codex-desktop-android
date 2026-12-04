// Copyright 2016 The Chromium Authors
// Use of this source code is governed by a BSD-style license that can be
// found in the LICENSE file.

package com.termux.x11.input;

import static android.view.KeyEvent.*;
import static android.view.MotionEvent.*;
import static androidx.core.math.MathUtils.clamp;
import static com.termux.x11.input.InputStub.*;
import static java.nio.charset.StandardCharsets.UTF_8;

import android.graphics.PointF;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;

import com.termux.x11.MainActivity;

import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * A set of functions to send users' activities, which are represented by Android classes, to
 * remote host machine. This class uses a {@link InputStub} to do the real injections.
 */
public final class InputEventSender {
    private static final int XI_TouchBegin = 18;
    private static final int XI_TouchUpdate = 19;
    private static final int XI_TouchEnd = 20;

    private static final Set<Integer> TOUCH_NAV_KEYCODES = Set.of(
        KEYCODE_BACK,
        KEYCODE_HOME,
        KEYCODE_APP_SWITCH
    );

    private final MainActivity mActivity;
    private final InputStub mInjector;
    private final float[] mappedPoint = new float[2];

    public boolean tapToMove = false;
    public boolean preferScancodes = false;
    public boolean pointerCapture = false;
    public boolean scaleTouchpad = false;
    public float capturedPointerSpeedFactor = 100;
    public boolean dexMetaKeyCapture = false;
    public boolean pauseKeyInterceptingWithEsc = false;
    public boolean stylusIsMouse = false;
    public boolean stylusButtonContactModifierMode = false;

    /** Set of pressed keys for which we've sent TextEvent. */
    private final TreeSet<Integer> mPressedTextKeys;
    private final TreeSet<Integer> mPressedKeys;
    private final Map<Integer, Integer> mPressedScancodes = new HashMap<>();
    private final boolean[] mMouseButtons = new boolean[4];
    private boolean mStylusActive, mStylusEraser, mStylusMouse;
    private float mStylusX, mStylusY;

    /** Last Caps/Num/Scroll Lock state sent to the host, or -1 if none has been sent yet. */
    private int mLockKeysState = -1;

    public InputEventSender(MainActivity activity, InputStub injector) {
        if (injector == null)
            throw new NullPointerException();
        mActivity = activity;
        mInjector = injector;
        mPressedTextKeys = new TreeSet<>();
        mPressedKeys = new TreeSet<>();
    }

    private static final int[][] MODIFIER_KEYS = {
        {META_SHIFT_ON, KEYCODE_SHIFT_LEFT, KEYCODE_SHIFT_RIGHT},
        {META_CTRL_ON, KEYCODE_CTRL_LEFT, KEYCODE_CTRL_RIGHT},
        {META_ALT_ON, KEYCODE_ALT_LEFT, KEYCODE_ALT_RIGHT},
        {META_META_ON, KEYCODE_META_LEFT, KEYCODE_META_RIGHT},
    };

    /**
     * Releases modifier keys that are tracked as pressed in mPressedKeys but are absent from
     * the incoming event's metaState. Call this at the start of real (non-synthetic) event
     * handling to clear modifiers that were "stuck" because their key-up events were swallowed
     * by the system (e.g. after Alt+Tab app switching). Synthetic events and extra-key-bar events
     * arrive with deviceId < 0 and must be filtered by the caller before invoking this method.
     *
     * Entries are removed from mPressedKeys before the corresponding sendKeyEvent call to prevent
     * re-entrant invocations from attempting a double-release.
     */
    public void releaseStuckModifiers(int eventMetaState) {
        for (int[] mod : MODIFIER_KEYS) {
            if ((eventMetaState & mod[0]) == 0) {
                for (int i = 1; i < mod.length; i++) {
                    if (mPressedKeys.contains(mod[i]))
                        sendTrackedKey(mPressedScancodes.getOrDefault(mod[i], 0), mod[i], false);
                }
            }
        }
    }

    /**
     * Mirrors Android's current Caps/Num/Scroll Lock state onto the host, e.g. after regaining
     * focus with the state possibly having changed while backgrounded. Every KeyEvent and
     * MotionEvent carries the current state in its metaState regardless of which key or pointer
     * action it represents, so callers can just forward it on every real (non-synthetic) event;
     * this only actually notifies the host when the state actually changed.
     */
    public void syncLockKeysState(int eventMetaState) {
        int state = (((eventMetaState & META_CAPS_LOCK_ON) != 0) ? 1 : 0)
                | (((eventMetaState & META_NUM_LOCK_ON) != 0) ? 2 : 0)
                | (((eventMetaState & META_SCROLL_LOCK_ON) != 0) ? 4 : 0);
        if (state != mLockKeysState) {
            mLockKeysState = state;
            mInjector.sendLockKeysState(state);
        }
    }

    private static final List<Integer> buttons = List.of(BUTTON_UNDEFINED, BUTTON_LEFT, BUTTON_MIDDLE, BUTTON_RIGHT);
    public void sendMouseEvent(PointF pos, int button, boolean down, boolean relative) {
        if (!buttons.contains(button))
            return;
        if (button != BUTTON_UNDEFINED) mMouseButtons[button] = down;
        mInjector.sendMouseEvent(pos != null ? (int) pos.x : 0, pos != null ? (int) pos.y : 0, button, down, relative);
    }

    public void sendStylusEvent(float x, float y, int pressure, int tiltX, int tiltY, int orientation, int buttons, boolean eraser, boolean mouse) {
        mStylusX = x; mStylusY = y;
        mStylusActive = pressure != 0 || buttons != 0;
        mStylusEraser = eraser; mStylusMouse = mouse;
        mInjector.sendStylusEvent(x, y, pressure, tiltX, tiltY, orientation, buttons, eraser, mouse);
    }

    public void sendMouseDown(int button, boolean relative) {
        if (!buttons.contains(button))
            return;
        sendMouseEvent(null, button, true, relative);
    }

    public void sendMouseUp(int button, boolean relative) {
        if (!buttons.contains(button))
            return;
        sendMouseEvent(null, button, false, relative);
    }

    public void sendMouseClick(int button, boolean relative) {
        if (!buttons.contains(button))
            return;
        sendMouseDown(button, relative);
        sendMouseUp(button, relative);
    }

    public void sendCursorMove(float x, float y, boolean relative) {
        mInjector.sendMouseEvent(x, y, BUTTON_UNDEFINED, false, relative);
    }

    public void sendMouseWheelEvent(float distanceX, float distanceY) {
        mInjector.sendMouseWheelEvent(distanceX, distanceY);
    }

    // Android pointer IDs are 0..31, independent of the number of fingers.
    final boolean[] pointers = new boolean[32];
    private final int[] pointerX = new int[32], pointerY = new int[32];

    /** End only touches actually forwarded, without creating an Update/Begin. */
    int endTouches() {
        int released = 0;
        for (int id = 0; id < pointers.length; id++) if (pointers[id]) {
            pointers[id] = false;
            mInjector.sendTouchEvent(XI_TouchEnd, id, pointerX[id], pointerY[id]);
            released++;
        }
        return released;
    }

    // Kept separate from MotionEvent decoding so interrupted sequences can be
    // regression-tested with the same forwarding/state logic used by the UI.
    void sendTouchFrame(int action, int id, int x, int y) {
        if (id < 0 || id >= pointers.length) return;
        if (action == XI_TouchBegin) {
            if (pointers[id]) mInjector.sendTouchEvent(XI_TouchEnd, id, pointerX[id], pointerY[id]);
            pointers[id] = true;
        } else if (!pointers[id]) return;
        pointerX[id] = x; pointerY[id] = y;
        if (action == XI_TouchEnd) pointers[id] = false;
        mInjector.sendTouchEvent(action, id, x, y);
    }

    /** Release input on focus/surface loss, never synthesize a new click. */
    public int activeInputCount() {
        int count = mPressedKeys.size() + (mStylusActive ? 1 : 0);
        for (boolean active : pointers) if (active) count++;
        for (boolean active : mMouseButtons) if (active) count++;
        return count;
    }

    public int cancelInput() {
        int released = endTouches();
        for (int button = 1; button < mMouseButtons.length; button++) if (mMouseButtons[button]) {
            mMouseButtons[button] = false;
            // Relative zero leaves the cursor in place while releasing buttons.
            mInjector.sendMouseEvent(0, 0, button, false, true);
            released++;
        }
        for (int key : new TreeSet<>(mPressedKeys)) {
            sendTrackedKey(mPressedScancodes.getOrDefault(key, 0), key, false);
            released++;
        }
        mPressedTextKeys.clear();
        mLockKeysState = -1;
        if (mStylusActive) {
            mStylusActive = false;
            mInjector.sendStylusEvent(mStylusX, mStylusY, 0, 0, 0, 0, 0, mStylusEraser, mStylusMouse);
            released++;
        }
        return released;
    }

    boolean sendTrackedKey(int scanCode, int keyCode, boolean pressed) {
        if (pressed) { mPressedKeys.add(keyCode); mPressedScancodes.put(keyCode, scanCode); }
        else { mPressedKeys.remove(keyCode); mPressedScancodes.remove(keyCode); }
        return mInjector.sendKeyEvent(scanCode, keyCode, pressed);
    }
    /**
     * Extracts the touch point data from a MotionEvent, converts each point into a marshallable
     * object and passes the set of points to the JNI layer to be transmitted to the remote host.
     *
     * @param event The event to send to the remote host for injection.  NOTE: This object must be
     *              updated to represent the remote machine's coordinate system before calling this
     *              function.
     */
    public void sendTouchEvent(MotionEvent event, RenderData renderData) {
        int action = event.getActionMasked();
        if (action == ACTION_CANCEL) { endTouches(); return; }
        if (action == MotionEvent.ACTION_DOWN) endTouches();

        if (action == ACTION_MOVE || action == ACTION_HOVER_MOVE || action == ACTION_HOVER_ENTER || action == ACTION_HOVER_EXIT) {
            // In order to process all of the events associated with an ACTION_MOVE event, we need
            // to walk the list of historical events in order and add each event to our list, then
            // retrieve the current move event data.
            int pointerCount = event.getPointerCount();

            boolean[] present = new boolean[pointers.length];
            for (int p = 0; p < pointerCount; p++) {
                renderData.mapScreenPoint(event.getX(p), event.getY(p), mappedPoint);
                int x = clamp((int) mappedPoint[0], 0, renderData.screenWidth);
                int y = clamp((int) mappedPoint[1], 0, renderData.screenHeight);
                int id = event.getPointerId(p);
                if (id >= 0 && id < present.length) present[id] = true;
                sendTouchFrame(XI_TouchUpdate, id, x, y);
            }

            // Sometimes Android does not send ACTION_POINTER_UP/ACTION_UP so some pointers are "stuck" in pressed state.
            for (int p = 0; p < pointers.length; p++) {
                if (pointers[p] && !present[p])
                    sendTouchFrame(XI_TouchEnd, p, pointerX[p], pointerY[p]);
            }
        } else {
            // For all other events, we only want to grab the current/active pointer.  The event
            // contains a list of every active pointer but passing all of of these to the host can
            // cause confusion on the remote OS side and result in broken touch gestures.
            int activePointerIndex = event.getActionIndex();
            int id = event.getPointerId(activePointerIndex);
            renderData.mapScreenPoint(event.getX(activePointerIndex), event.getY(activePointerIndex), mappedPoint);
            int x =  clamp((int) mappedPoint[0], 0, renderData.screenWidth);
            int y =  clamp((int) mappedPoint[1], 0, renderData.screenHeight);
            int a = (action == MotionEvent.ACTION_DOWN || action == ACTION_POINTER_DOWN) ? XI_TouchBegin : XI_TouchEnd;
            if (a == XI_TouchEnd) sendTouchFrame(XI_TouchUpdate, id, x, y);
            sendTouchFrame(a, id, x, y);
        }
    }

    /**
     * Converts the {@link KeyEvent} into low-level events and sends them to the host as either
     * key-events or text-events. This contains some logic for handling some special keys, and
     * avoids sending a key-up event for a key that was previously injected as a text-event.
     */
    public boolean sendKeyEvent(KeyEvent e) {
        int keyCode = e.getKeyCode();
        boolean pressed = e.getAction() == KeyEvent.ACTION_DOWN;

        if (e.getDeviceId() >= 0)
            syncLockKeysState(e.getMetaState());

        if ((e.getFlags() & KeyEvent.FLAG_CANCELED) == KeyEvent.FLAG_CANCELED) {
            android.util.Log.d("KeyEvent", "We've got key event with FLAG_CANCELED, it will not be consumed. Details: " + e);
            return true;
        }

        if (shouldBlockKeyEvent(e))
            return true;

        // Events received from software keyboards generate TextEvent in two
        // cases:
        //   1. This is an ACTION_MULTIPLE event.
        //   2. Ctrl, Alt and Meta are not pressed.
        // This ensures that on-screen keyboard always injects input that
        // correspond to what user sees on the screen, while physical keyboard
        // acts as if it is connected to the remote host.
        if (e.getAction() == ACTION_MULTIPLE) {
            if (e.getCharacters() != null)
                mInjector.sendTextEvent(e.getCharacters().getBytes(UTF_8));
            else if (e.getUnicodeChar() != 0)
                mInjector.sendTextEvent(String.valueOf((char)e.getUnicodeChar()).getBytes(UTF_8));
            return true;
        }

        boolean no_modifiers = (!e.isAltPressed() && !e.isCtrlPressed() && !e.isMetaPressed())
                || ((e.getMetaState() & META_ALT_RIGHT_ON) != 0 && (e.getCharacters() != null || e.getUnicodeChar() != 0)); // For layouts with AltGr
        // For Enter getUnicodeChar() returns 10 (line feed), but we still
        // want to send it as KeyEvent.
        char unicode = keyCode != KEYCODE_ENTER ? (char) e.getUnicodeChar() : 0;
        int scancode = (preferScancodes || !no_modifiers) ? e.getScanCode(): 0;

        if (!preferScancodes) {
            if (pressed && unicode != 0 && no_modifiers) {
                mPressedTextKeys.add(keyCode);
                if ((e.getMetaState() & META_ALT_RIGHT_ON) != 0)
                    sendTrackedKey(0, KEYCODE_ALT_RIGHT, false); // For layouts with AltGr

                mInjector.sendTextEvent(String.valueOf(unicode).getBytes(UTF_8));

                if ((e.getMetaState() & META_ALT_RIGHT_ON) != 0)
                    sendTrackedKey(0, KEYCODE_ALT_RIGHT, true); // For layouts with AltGr
                return true;
            }

            if (!pressed && mPressedTextKeys.contains(keyCode)) {
                mPressedTextKeys.remove(keyCode);
                return true;
            }
        }

        // KEYCODE_AT, KEYCODE_POUND, KEYCODE_STAR and KEYCODE_PLUS are
        // deprecated, but they still need to be here for older devices and
        // third-party keyboards that may still generate these events. See
        // https://source.android.com/devices/input/keyboard-devices.html#legacy-unsupported-keys
        char[][] chars = {
                { KEYCODE_AT, '@', KEYCODE_2 },
                { KEYCODE_POUND, '#', KEYCODE_3 },
                { KEYCODE_STAR, '*', KEYCODE_8 },
                { KEYCODE_PLUS, '+', KEYCODE_EQUALS }
        };

        for (char[] i: chars) {
            if (e.getKeyCode() != i[0])
                continue;

            if ((e.getCharacters() != null && String.valueOf(i[1]).contentEquals(e.getCharacters()))
                    || e.getUnicodeChar() == i[1]) {
                sendTrackedKey(0, KEYCODE_SHIFT_LEFT, pressed);
                sendTrackedKey(0, i[2], pressed);
                return true;
            }
        }

        // Ignoring Android's autorepeat.
        // But some weird IMEs (or firmwares) send first event with repeatCount=1 (not 0)
        // Probably related to preceding event with FLAG_CANCELLED flag
        if (e.getRepeatCount() > 0 && mPressedKeys.contains(keyCode))
            return true;

        if (keyCode == KEYCODE_ESCAPE && !pressed && e.hasNoModifiers())
            mActivity.setCapturingEnabled(false);

        // We try to send all other key codes to the host directly.
        return sendTrackedKey(scancode, keyCode, pressed);
    }

    // Some touchpanel/touchpad hardware occasionally reports spurious key
    // events (e.g. unexpected function keys) alongside its normal touch
    // input, likely due to a firmware or driver quirk in the underlying
    // input device. Filter these out to avoid having them misinterpreted
    // as real keyboard input.
    private boolean shouldBlockKeyEvent(KeyEvent event) {
        InputDevice device = event.getDevice();
        int sources = device != null ? device.getSources() : 0;
        return (sources & InputDevice.SOURCE_KEYBOARD) != 0
                && (sources & (InputDevice.SOURCE_TOUCHSCREEN | InputDevice.SOURCE_TOUCHPAD)) != 0
                && (sources & InputDevice.SOURCE_STYLUS) == 0
                && !TOUCH_NAV_KEYCODES.contains(event.getKeyCode());
    }
}
