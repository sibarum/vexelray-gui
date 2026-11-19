package dev.vexelray.gui.core.app;

import dev.vexelray.diag.Diagnostics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The two decisions of todo §6.10 that need no GPU to watch: how far a window's vertex buffer grows, and that a window
 * whose surface the device cannot present to is refused loudly. The native halves (the grow itself, the surface query)
 * run in every harness window.
 */
class WindowSurfaceAndBufferTest {

    @BeforeEach
    void silence() {
        Diagnostics.reset();
    }

    @Test
    void theBufferDoublesToFitAndStopsAtTheCeiling() {
        int start = GuiWindow.CAPACITY_FLOATS;
        int max = GuiWindow.MAX_CAPACITY_FLOATS;
        assertEquals(start, GuiWindow.grownCapacity(start, start, max), "a frame that fits grows nothing");
        assertEquals(start, GuiWindow.grownCapacity(start, 10, max));
        assertEquals(2 * start, GuiWindow.grownCapacity(start, start + 1, max), "one over doubles");
        assertEquals(4 * start, GuiWindow.grownCapacity(start, 3L * start, max), "and doubles until it holds it");
        assertEquals(max, GuiWindow.grownCapacity(start, 100L * start, max), "but never past the ceiling");
        assertEquals(max, GuiWindow.grownCapacity(max, max + 1L, max), "and at the ceiling stays there");
        assertTrue(max > start, "the ceiling is above the start, or nothing ever grows");
    }

    @Test
    void aSurfaceThatCanBePresentedToPassesSilently() {
        SurfaceSupport.require(true, "main");
        assertEquals(List.of(), Diagnostics.recorded());
    }

    @Test
    void aSurfaceThatCannotIsRefusedAndSaidSo() {
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> SurfaceSupport.require(false, "0x1234"));
        assertTrue(e.getMessage().contains("0x1234"), e.getMessage());
        List<String> recorded = Diagnostics.recorded();
        assertEquals(1, recorded.size(), "and reported through Diagnostics, not only thrown");
        assertTrue(recorded.get(0).contains("main window's surface"), recorded.get(0));
    }
}
