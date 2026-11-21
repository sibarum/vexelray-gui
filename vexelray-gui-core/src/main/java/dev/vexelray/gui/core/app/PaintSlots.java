package dev.vexelray.gui.core.app;

import dev.vexelray.canvas.Color;
import dev.vexelray.canvas.shadelet.LookTable;
import dev.vexelray.gui.core.style.Paint;
import dev.vexelray.gui.core.style.Theme;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * The paint region of a device's {@link LookTable}, as the tree renderer fills it: each {@link Paint} it draws, in each
 * theme it draws it in, interned into a slot ({@link LookTable#paint(Color)}), so what reaches the canvas is
 * {@link Color#slot} — an index the shader reads the colour through — and not the colour
 * ({@code docs/plans/runtime-themes.md} R2).
 *
 * <p><b>Keyed by paint and theme.</b> A slot is one paint's colour in one theme, so two windows in different themes,
 * or a scoped subtree ({@code Node.theme}), never fight over a slot, and a fade between two themes is the element's
 * own {@code t} between two slots. A swap draws in new slots; the old ones go when nothing has drawn them for
 * {@link #IDLE_FRAMES} frames.
 *
 * <p><b>Resolved once a frame.</b> A slot is resolved ({@code paint.in(theme)}) the first time a frame draws it, and
 * written only when that changed, so a paint that reads something mutable is never stale, and a hundred spans in one
 * role cost one resolution rather than a hundred. Hits allocate nothing: an identity map per theme, then the paint's
 * own equality.
 *
 * <p>Main thread only, as the renderer and the table are.
 */
final class PaintSlots {

    /** How long a slot no frame drew stays: about ten seconds at sixty frames. */
    static final int IDLE_FRAMES = 600;

    private static final Map<LookTable, PaintSlots> BY_TABLE = new WeakHashMap<>();

    /** The slots kept in {@code table}; null for no table, which leaves the renderer resolving on the CPU. */
    static PaintSlots of(LookTable table) {
        return table == null ? null : BY_TABLE.computeIfAbsent(table, PaintSlots::new);
    }

    private static final class Slot {
        final int offset;
        Color colour;
        long resolved = -1;

        Slot(int offset, Color colour) {
            this.offset = offset;
            this.colour = colour;
        }
    }

    private final LookTable table;
    private final Map<Theme, Map<Paint, Slot>> slots = new IdentityHashMap<>();
    private long frame;

    private PaintSlots(LookTable table) {
        this.table = table;
    }

    /**
     * A frame begins: the count every slot's last use is measured against. Every {@link #IDLE_FRAMES} frames, the slots
     * no frame drew since the last sweep are given back to the table.
     */
    void frame() {
        frame++;
        if (frame % IDLE_FRAMES == 0) {
            sweep(frame - IDLE_FRAMES);
        }
    }

    /** {@code paint}'s slot in {@code theme}, resolved this frame; -1 for a paint with no colour there. */
    int slot(Paint paint, Theme theme) {
        Map<Paint, Slot> inTheme = slots.get(theme);
        if (inTheme == null) {
            inTheme = new HashMap<>();
            slots.put(theme, inTheme);
        }
        Slot slot = inTheme.get(paint);
        if (slot != null && slot.resolved == frame) {
            return slot.colour == null ? -1 : slot.offset;
        }
        Color colour = paint.in(theme);
        if (colour != null && colour.isSlot()) {
            colour = null;   // a paint that answers with a slot is not one this table can hold; draw nothing for it
        }
        if (slot == null) {
            if (colour == null) {
                return -1;   // nothing to hold: asked again next time, as the CPU route would have
            }
            slot = new Slot(table.paint(colour), colour);
            inTheme.put(paint, slot);
        } else if (colour != null && !colour.equals(slot.colour)) {
            table.paint(slot.offset, colour);
        }
        slot.colour = colour;
        slot.resolved = frame;
        return colour == null ? -1 : slot.offset;
    }

    /** Slots held: what the table has been asked to keep. */
    int size() {
        int n = 0;
        for (Map<Paint, Slot> inTheme : slots.values()) {
            n += inTheme.size();
        }
        return n;
    }

    private void sweep(long since) {
        List<Theme> empty = new ArrayList<>();
        for (Map.Entry<Theme, Map<Paint, Slot>> e : slots.entrySet()) {
            Iterator<Slot> it = e.getValue().values().iterator();
            while (it.hasNext()) {
                Slot slot = it.next();
                if (slot.resolved < since) {
                    table.release(slot.offset);
                    it.remove();
                }
            }
            if (e.getValue().isEmpty()) {
                empty.add(e.getKey());
            }
        }
        empty.forEach(slots::remove);
    }
}
