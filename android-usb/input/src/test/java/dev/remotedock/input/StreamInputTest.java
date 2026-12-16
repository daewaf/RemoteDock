package dev.remotedock.input;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;

public class StreamInputTest {
    private final List<String> events = new ArrayList<>();
    private final StreamInput input = new StreamInput(new StreamInput.Sink() {
        public void key(int vk, boolean down, int mods) {
            events.add((down ? "+" : "-") + vk + "/" + mods);
        }
        public void button(int button, boolean down) { events.add((down ? "press " : "lift ") + button); }
        public void move(int x, int y) { events.add("move " + x + " " + y); }
        public void scroll(int amount) { events.add("scroll " + amount); }
    });

    @Test public void repeatSnapshotsDoNotRepeatTransitions() {
        byte[] copy = Reports.keyboard(1, 6, 0, 0, 0, 0, 0);
        input.accept(copy);
        input.accept(copy);
        input.accept(Reports.releaseKeys());
        assertEquals(List.of("+162/2", "+67/2", "-67/2", "-162/0"), events);
    }

    @Test public void releaseHeldKeysAndMouseOnceOnDisconnect() {
        input.accept(Reports.keyboard(0x12, 65, 0, 0, 0, 0, 0));
        input.accept(Reports.mouse(1, 0, 0, 0));
        input.release();
        input.release();
        assertEquals(List.of("+160/1", "+163/3", "+119/3", "press 1",
                "-119/3", "-160/2", "-163/0", "lift 1"), events);
    }

    @Test public void translateButtonsAndClampSignedMovement() {
        input.accept(Reports.mouse(2, 250, -250, -1));
        input.accept(Reports.mouse(4, 0, 0, 0));
        input.release();
        assertEquals(List.of("press 3", "move 127 -127", "scroll -1", "lift 3", "press 2", "lift 2"), events);
    }

    @Test public void numberRowAndKeypadHaveDistinctCodes() {
        for (int i = 0; i < 10; ++i) {
            assertEquals('0' + (i + 1) % 10, StreamInput.virtualKey(30 + i));
            assertEquals(96 + (i + 1) % 10, StreamInput.virtualKey(89 + i));
        }
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectTruncatedReports() { input.accept(new byte[Reports.SIZE - 1]); }
}
