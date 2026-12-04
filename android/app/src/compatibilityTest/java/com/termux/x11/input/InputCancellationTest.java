package com.termux.x11.input;

import org.junit.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;

/** Exercises real forwarding receipts without MotionEvent mocks or a device. */
public final class InputCancellationTest {
    private static final class RecordingInput implements InputStub {
        final List<String> events = new ArrayList<>();
        @Override public void sendTouchEvent(int action, int id, int x, int y) {
            events.add("touch:" + action + ":" + id + ":" + x + ":" + y);
        }
        @Override public void sendMouseEvent(float x, float y, int button, boolean down, boolean relative) {
            events.add("mouse:" + button + ":" + down + ":" + relative);
        }
        @Override public boolean sendKeyEvent(int scan, int key, boolean down) {
            events.add("key:" + scan + ":" + key + ":" + down); return true;
        }
        @Override public void sendStylusEvent(float x, float y, int pressure, int tiltX, int tiltY,
                int orientation, int buttons, boolean eraser, boolean mouse) {
            events.add("stylus:" + pressure + ":" + buttons);
        }
        @Override public void sendMouseWheelEvent(float x, float y) { events.add("wheel"); }
        @Override public void sendTextEvent(byte[] text) { events.add("text"); }
        @Override public void sendLockKeysState(int state) { events.add("lock"); }
    }

    @Test public void cancellingMultipleTouchesEndsEveryTrackedPointerAtItsLastPosition() {
        RecordingInput output = new RecordingInput();
        InputEventSender input = new InputEventSender(null, output);
        input.sendTouchFrame(18, 3, 12, 34);
        input.sendTouchFrame(18, 17, 56, 78);
        input.sendTouchFrame(19, 17, 90, 123);
        output.events.clear();
        assertEquals(2, input.cancelInput());
        assertEquals(List.of("touch:20:3:12:34", "touch:20:17:90:123"), output.events);
        assertEquals(0, input.activeInputCount());
    }

    @Test public void staleMoveOrUpAfterCancellationCannotStartOrClickANewTouch() {
        RecordingInput output = new RecordingInput();
        InputEventSender input = new InputEventSender(null, output);
        input.sendTouchFrame(18, 0, 10, 20);
        input.cancelInput();
        output.events.clear();
        input.sendTouchFrame(19, 0, 30, 40);
        input.sendTouchFrame(20, 0, 30, 40);
        assertTrue(output.events.isEmpty());
        input.sendTouchFrame(18, 0, 30, 40);
        input.sendTouchFrame(20, 0, 30, 40);
        assertEquals(List.of("touch:18:0:30:40", "touch:20:0:30:40"), output.events);
    }

    @Test public void repeatedLifecycleCancellationIsIdempotent() {
        RecordingInput output = new RecordingInput();
        InputEventSender input = new InputEventSender(null, output);
        input.sendMouseDown(InputStub.BUTTON_LEFT, false);
        input.sendMouseDown(InputStub.BUTTON_RIGHT, true);
        input.sendTrackedKey(29, 113, true);
        output.events.clear();
        assertEquals(3, input.cancelInput());
        assertEquals(List.of("mouse:1:false:true", "mouse:3:false:true", "key:29:113:false"), output.events);
        output.events.clear();
        assertEquals(0, input.cancelInput());
        assertTrue(output.events.isEmpty());
    }

    @Test public void sparseMaximumAndroidPointerIdIsTrackedWithoutIndexOverflow() {
        RecordingInput output = new RecordingInput();
        InputEventSender input = new InputEventSender(null, output);
        input.sendTouchFrame(18, 31, 8, 9);
        input.sendTouchFrame(18, 32, 8, 9);
        input.sendTouchFrame(18, -1, 8, 9);
        assertEquals(1, input.activeInputCount());
        output.events.clear();
        input.cancelInput();
        assertEquals(List.of("touch:20:31:8:9"), output.events);
    }

    @Test public void cancelledTrackpadHoldIsReleasedAndForgotten() {
        RecordingInput output = new RecordingInput();
        InputEventSender input = new InputEventSender(null, output);
        InputStrategyInterface.TrackpadInputStrategy strategy = new InputStrategyInterface.TrackpadInputStrategy(input);
        strategy.onPressAndHold(InputStub.BUTTON_LEFT, true);
        strategy.cancel();
        strategy.cancel();
        input.cancelInput();
        assertEquals(List.of("mouse:1:true:true", "mouse:1:false:true"), output.events);
    }

    @Test public void cancelledStylusContactDropsPressureAndButtonsWithoutAnotherDown() {
        RecordingInput output = new RecordingInput();
        InputEventSender input = new InputEventSender(null, output);
        input.sendStylusEvent(1, 2, 30000, 0, 0, 0, 1, false, false);
        output.events.clear();
        assertEquals(1, input.cancelInput());
        assertEquals(List.of("stylus:0:0"), output.events);
        output.events.clear();
        input.cancelInput();
        assertTrue(output.events.isEmpty());
    }
}
