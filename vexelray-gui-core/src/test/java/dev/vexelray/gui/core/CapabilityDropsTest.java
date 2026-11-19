package dev.vexelray.gui.core;

import dev.vexelray.diag.Diagnostics;
import dev.vexelray.gui.core.spi.Seams;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The capability drops that used to go to the console go through {@link Diagnostics} (todo §6.5), and each is watched
 * firing here — a warning nobody has seen fire is one more instrument taken on faith. The others need a device or a
 * file system that refuses ({@code GuiApp}'s screenshot write, {@code WindowMemory.save}) or a socket
 * ({@code AutomationServer}), and are read by the console guard instead.
 */
class CapabilityDropsTest {

    @BeforeEach
    void silence() {
        Diagnostics.reset();
    }

    @Test
    void aScreenshotOfNoWindowSaysItWasDropped() {
        WindowControls.NONE.capture("nowhere.png");
        List<String> recorded = Diagnostics.recorded();
        assertEquals(1, recorded.size(), "a screenshot that never appears must say so");
        assertTrue(recorded.get(0).contains("nowhere.png"), "naming the picture that was asked for: " + recorded);
        WindowControls.NONE.capture("again.png");
        assertEquals(1, Diagnostics.recorded().size(), "once per call site, not once per shot");
    }

    @Test
    void aWakeListenerThatThrowsSaysFramesMayStop() {
        Gui gui = new Gui();
        try {
            Seams.of(gui).onWork(() -> {
                throw new IllegalStateException("the loop is gone");
            });
            gui.requestFrame();   // the wake must not throw into its caller
            List<String> recorded = Diagnostics.recorded();
            assertEquals(1, recorded.size(), "the lost wake is reported: " + recorded);
            assertTrue(recorded.get(0).contains("the loop is gone"), "with what the listener threw");
            assertTrue(recorded.get(0).contains("frames may stop arriving"), "and what that costs");
        } finally {
            gui.close();
        }
    }
}
