package dev.vexelray.gui.keymap;

import dev.vexelray.gui.core.input.Gesture;
import dev.vexelray.gui.core.input.Hold;
import dev.vexelray.gui.core.input.Shortcut;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.widget.TextField;
import org.junit.jupiter.api.Test;
import sibarum.tactroller.api.Key;
import sibarum.tactroller.api.Modifier;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A hold declared on the keymap (docs/plans/hold.md §6.1): an action of its own kind whose chords hold a hold, stored
 * and rebound as any action, reached only by keys, left out of the palette, marked in the editor, and cancelled by a
 * pause.
 */
class KeymapHoldTest {

    private static final Shortcut A = Shortcut.of(Key.A);
    private static final Shortcut K = Shortcut.of(Key.K);
    private static final Shortcut CTRL_S = Shortcut.of(Key.S, Modifier.CONTROL);

    /** The last state of the hold at {@code name} in {@code h}'s tree, as the bus carried it. */
    private static List<Hold> heard(Headless h, String name) {
        List<Hold> heard = new ArrayList<>();
        String address = h.gui.address(name);
        h.bus.subscribe(Hold.HELD, s -> {
            if (s.address().equals(address)) {
                heard.add(s);
            }
        });
        return heard;
    }

    private static Hold last(List<Hold> heard) {
        return heard.get(heard.size() - 1);
    }

    @Test
    void itsChordHoldsTheHoldAtTheTreesAddress() {
        try (Headless h = new Headless()) {
            Keymap keys = new Keymap(h.gui);
            Hold.Ref pan = keys.hold("view.pan-left", "Pan left", A);
            List<Hold> heard = heard(h, pan.name());

            h.frame().down(Key.A).frame();
            assertTrue(last(heard).down());
            h.up(Key.A).frame();
            assertEquals(Hold.End.RELEASED, last(heard).end());
            assertEquals(1, last(heard).starts());
        }
    }

    /** It is an action: listed, rebound, and its old chord holds nothing once rebound. */
    @Test
    void itIsReboundAsAnyAction() {
        try (Headless h = new Headless()) {
            Keymap keys = new Keymap(h.gui);
            keys.hold("view.pan-left", "Pan left", A);
            Action pan = keys.action("view.pan-left").orElseThrow();
            List<Hold> heard = heard(h, "view.pan-left");

            assertTrue(pan.holds());
            assertTrue(keys.actions().contains(pan));
            keys.bind(pan, List.of(K));
            h.frame().down(Key.A).frame().up(Key.A).frame();
            assertEquals(List.of(), heard, "A reaches nothing now");

            h.down(Key.K).frame().up(Key.K).frame();
            assertEquals(1, last(heard).starts());
            assertTrue(keys.text().contains("view.pan-left"), "stored as any action's change is");
        }
    }

    /** One chord, one action, per place: a hold and a command are both actions there. */
    @Test
    void aHoldAndACommandCannotShareADefault() {
        try (Headless h = new Headless()) {
            Keymap keys = new Keymap(h.gui);
            keys.action("file.save", "Save", CTRL_S).on(() -> { });
            assertThrows(IllegalStateException.class, () -> keys.hold("view.peek", "Peek", CTRL_S));
        }
    }

    /** Binding a chord a command has takes it, as any bind does. */
    @Test
    void bindingAHoldTakesTheChordFromACommand() {
        try (Headless h = new Headless()) {
            List<String> log = new ArrayList<>();
            Keymap keys = new Keymap(h.gui);
            Action save = keys.action("file.save", "Save", CTRL_S).on(() -> log.add("save"));
            keys.hold("view.peek", "Peek");
            Action peek = keys.action("view.peek").orElseThrow();

            Keymap.Bound b = keys.bind(peek, List.of(CTRL_S));

            assertEquals(List.of(save), b.displaced());
            List<Hold> heard = heard(h, "view.peek");
            h.frame().chord(Key.S, Key.LEFT_CONTROL);
            assertEquals(List.of(), log);
            assertEquals(1, last(heard).starts());
        }
    }

    /** A gesture cannot be held: one bound to a hold is kept for writing back and reaches nothing. */
    @Test
    void aGestureOnAHoldIsKeptAndReachesNothing() {
        try (Headless h = new Headless()) {
            Keymap keys = new Keymap(h.gui);
            keys.hold("view.pan-left", "Pan left", A);
            Action pan = keys.action("view.pan-left").orElseThrow();
            Gesture swipe = Gesture.swipe(3, Gesture.Motion.SWIPE_LEFT);

            keys.bind(pan, List.of(A, swipe));

            assertEquals(List.of(A), pan.chords(), "only the key reaches it");
            assertTrue(keys.text().contains(swipe.text()), "the gesture is still written back: " + keys.text());
        }
    }

    @Test
    void aHoldSendsNothing() {
        try (Headless h = new Headless()) {
            Keymap keys = new Keymap(h.gui);
            keys.hold("view.pan-left", "Pan left", A);
            Action pan = keys.action("view.pan-left").orElseThrow();
            assertThrows(IllegalStateException.class, () -> pan.on(() -> { }));
            pan.run();   // nothing to run, and nothing thrown: a hold is held
        }
    }

    /** A pause means stop: the hold in progress is cancelled, its key's release ends nothing, and its chord is let go. */
    @Test
    void pausingCancelsTheHoldInProgress() {
        try (Headless h = new Headless()) {
            Keymap keys = new Keymap(h.gui);
            keys.hold("view.pan-left", "Pan left", A);
            List<Hold> heard = heard(h, "view.pan-left");

            h.frame().down(Key.A).frame();
            keys.paused(true);
            h.frame();
            assertEquals(Hold.End.CANCELLED, last(heard).end());

            h.up(Key.A).frame();
            assertEquals(Hold.End.CANCELLED, last(heard).end(), "its release is nobody's");
            h.down(Key.A).frame().up(Key.A).frame();
            assertEquals(1, last(heard).starts(), "paused: A holds nothing");

            keys.paused(false);
            h.down(Key.A).frame().up(Key.A).frame();
            assertEquals(2, last(heard).starts(), "resumed, it holds again");
        }
    }

    /** The palette has no release, so it offers no holds. */
    @Test
    void thePaletteOffersNoHolds() {
        try (Headless h = new Headless()) {
            Keymap keys = new Keymap(h.gui);
            keys.action("file.save", "Save", CTRL_S).on(() -> { });
            keys.hold("view.pan-left", "Pan left", A);
            CommandPalette palette = new CommandPalette(h.gui, keys);
            TextField editor = new TextField(h.gui);
            h.gui.root().children(h.gui.column().width(Length.FILL).height(Length.FILL).children(editor.node()));
            h.gui.focus(editor.node());
            h.frame().frame();

            h.chord(Key.P, Key.LEFT_CONTROL, Key.LEFT_SHIFT);
            h.frame();

            assertTrue(palette.isOpen());
            assertEquals(List.of("Save"), palette.matches().stream().map(e -> e.action().label()).toList());
        }
    }

    /** The editor marks a hold's row, and leaves the same room empty on every other row so the chips line up. */
    @Test
    void theEditorMarksAHoldsRow() {
        try (Headless h = new Headless()) {
            Keymap keys = new Keymap(h.gui);
            keys.action("file.save", "Save", CTRL_S).on(() -> { });
            keys.hold("view.pan-left", "Pan left", A);
            KeymapEditor editor = new KeymapEditor(h.gui, keys);
            h.gui.root().children(editor.node());
            h.frame();

            assertEquals(List.of("", "hold"), h.textsWithRole("keymap-held"));
        }
    }

    /** With no hold declared, no column is reserved for the mark. */
    @Test
    void theEditorReservesNoMarkWithoutHolds() {
        try (Headless h = new Headless()) {
            Keymap keys = new Keymap(h.gui);
            keys.action("file.save", "Save", CTRL_S).on(() -> { });
            KeymapEditor editor = new KeymapEditor(h.gui, keys);
            h.gui.root().children(editor.node());
            h.frame();

            assertFalse(h.textsWithRole("keymap-held").iterator().hasNext());
        }
    }
}
