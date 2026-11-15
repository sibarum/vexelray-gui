package dev.vexelray.gui.core.app;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A lent compute queue taken back at shutdown (vexelray-framework's threading.md T6.6): from then on nothing can be made
 * on it, and a part that still asks is told why, by name, rather than failing on a device that has gone. No device is
 * needed: what is held is the refusal.
 */
class ComputeQueueTakeBackTest {

    @Test
    void takenBackItRefusesEveryAccessorAndSaysWhy() {
        ComputeQueue queue = ComputeQueue.of(null, null, 3);
        assertEquals(3, queue.family(), "lent: it answers");
        assertFalse(queue.takenBack());
        queue.takeBack();
        assertTrue(queue.takenBack());
        IllegalStateException e = assertThrows(IllegalStateException.class, queue::family);
        assertTrue(e.getMessage().contains("taken back at shutdown"), e.getMessage());
        assertThrows(IllegalStateException.class, queue::device);
        assertThrows(IllegalStateException.class, queue::instance);
        assertDoesNotThrow(queue::takeBack, "taking it back twice does nothing");
    }
}
