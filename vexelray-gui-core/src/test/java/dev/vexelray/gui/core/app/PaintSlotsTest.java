package dev.vexelray.gui.core.app;

import dev.vexelray.canvas.Canvas;
import dev.vexelray.canvas.CanvasVertex;
import dev.vexelray.canvas.Color;
import dev.vexelray.canvas.shadelet.CoreShadelets;
import dev.vexelray.canvas.shadelet.LookTable;
import dev.vexelray.gui.core.model.PropKey;
import dev.vexelray.gui.core.model.RetainedNode;
import dev.vexelray.gui.core.style.Paint;
import dev.vexelray.gui.core.style.Role;
import dev.vexelray.gui.core.style.Theme;
import dev.vexelray.gui.draw.Sketch;
import dev.vexelray.gui.core.text.TextFaces;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A picture's named colour reaches the canvas as a slot in the paint table (runtime-themes.md R2): the vertex names
 * the slot, the slot holds the role's colour in the theme drawn, a swap draws in the other theme's slot, and nothing a
 * frame no longer draws is kept past {@link PaintSlots#IDLE_FRAMES}.
 */
class PaintSlotsTest {

    private static RetainedNode marked() {
        RetainedNode n = new RetainedNode(1);
        n.x = 0f;
        n.y = 0f;
        n.w = 100f;
        n.h = 50f;
        n.set(PropKey.PICTURE, new Sketch().fill(10, 10, 20, 20, Role.ACCENT).picture());
        return n;
    }

    /** The colour of the first vertex drawn, as the canvas holds it. */
    private static Color firstColour(Canvas canvas) {
        float[] v = canvas.toVertexArray();
        int c = CanvasVertex.OFF_COLOR / Float.BYTES;
        return new Color(v[c], v[c + 1], v[c + 2], v[c + 3]);
    }

    private static Color held(LookTable table, int slot) {
        float[] f = table.floats();
        return new Color(f[slot], f[slot + 1], f[slot + 2], f[slot + 3]);
    }

    @Test
    void aMarkInARoleIsDrawnFromTheSlotThatHoldsItsColour() {
        LookTable table = new LookTable(CoreShadelets.composition());
        Canvas canvas = new Canvas(200, 100).looks(table).begin();
        TreeRenderer.emit(marked(), canvas, TextFaces.standard(), Theme.DARK);

        Color drawn = firstColour(canvas);
        assertTrue(drawn.isSlot(), "the vertex names a slot, not the colour: " + drawn);
        assertEquals(Theme.DARK.color(Role.ACCENT), held(table, drawn.slotNow()));

        Canvas light = new Canvas(200, 100).looks(table).begin();
        TreeRenderer.emit(marked(), light, TextFaces.standard(), Theme.LIGHT);
        Color swapped = firstColour(light);
        assertNotEquals(drawn.slotNow(), swapped.slotNow(), "each theme's colour is its own slot");
        assertEquals(Theme.LIGHT.color(Role.ACCENT), held(table, swapped.slotNow()));
    }

    @Test
    void aCanvasWithNoTableIsHandedTheColour() {
        Canvas canvas = new Canvas(200, 100).begin();
        TreeRenderer.emit(marked(), canvas, TextFaces.standard(), Theme.DARK);
        assertEquals(Theme.DARK.color(Role.ACCENT), firstColour(canvas));
    }

    @Test
    void aSlotNoFrameDrawsIsGivenBack() {
        LookTable table = new LookTable(CoreShadelets.composition());
        PaintSlots slots = PaintSlots.of(table);
        slots.frame();
        int s = slots.slot(Role.ACCENT, Theme.DARK);
        assertEquals(s, slots.slot(Role.ACCENT, Theme.DARK), "one slot a paint, a theme");
        assertEquals(1, table.paints());
        for (int k = 0; k < 2 * PaintSlots.IDLE_FRAMES; k++) {
            slots.frame();
        }
        assertEquals(0, slots.size());
        assertEquals(0, table.paints());
    }

    @Test
    void aPaintWhoseColourChangesIsWrittenAgainTheNextFrame() {
        LookTable table = new LookTable(CoreShadelets.composition());
        PaintSlots slots = PaintSlots.of(table);
        Color[] now = {Color.WHITE};
        Paint moving = theme -> now[0];
        slots.frame();
        int s = slots.slot(moving, Theme.DARK);
        now[0] = Color.BLACK;
        assertEquals(Color.WHITE, held(table, slots.slot(moving, Theme.DARK)), "resolved once a frame");
        slots.frame();
        assertEquals(s, slots.slot(moving, Theme.DARK));
        assertEquals(Color.BLACK, held(table, s));
    }
}
