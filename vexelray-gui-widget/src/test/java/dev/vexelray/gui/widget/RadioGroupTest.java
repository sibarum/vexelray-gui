package dev.vexelray.gui.widget;

import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.edit.History;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.layout.Rect;
import dev.vexelray.gui.core.model.SemanticNode;
import org.junit.jupiter.api.Test;
import sibarum.tactroller.api.Key;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link RadioGroup}: exclusivity across siblings, one tab stop that lands on the choice, and arrows that walk within
 * the group while Tab leaves it.
 */
class RadioGroupTest {

    /** Three options between two buttons, so Tab has somewhere to come from and somewhere to go. */
    private static final class Form implements AutoCloseable {

        final HeadlessGui h = new HeadlessGui();
        final Button before = new Button(h.gui, "Before");
        final RadioGroup<String> group = new RadioGroup<String>(h.gui)
                .option("Alpha", "a").option("Beta", "b").option("Gamma", "c");
        final Button after = new Button(h.gui, "After");

        Form() {
            h.gui.root().children(h.gui.column().width(Length.dp(400))
                    .children(before.node(), group.node(), after.node()));
            h.frame();
        }

        Node row(String value) {
            return group.row(value);
        }

        SemanticNode sem(Node n) {
            return h.gui.semanticSnapshot().node(n.id());
        }

        boolean focused(Node n) {
            h.frame();
            return sem(n).focused();
        }

        void click(Node n) {
            Rect r = n.layout().rect();
            h.click(r.x() + r.w() / 2f, r.y() + r.h() / 2f);
        }

        @Override
        public void close() {
            group.close();
            h.close();
        }
    }

    @Test
    void choosingOneUnchoosesTheOthersInTheSameAct() {
        try (Form f = new Form()) {
            List<RadioGroup.Changed> heard = f.h.heard(RadioGroup.CHANGED, f.group.address());
            assertEquals("a", f.group.selected(), "the first option added is chosen, so the tab stop exists");

            f.click(f.row("b"));
            assertEquals("b", f.group.selected());
            assertEquals(List.of("b"), heard.stream().map(RadioGroup.Changed::value).toList());

            f.h.frame();
            assertFalse(f.sem(f.row("a")).focusable(), "the old choice is no longer a stop");
            assertTrue(f.sem(f.row("b")).focusable());
            assertTrue(f.focused(f.row("b")), "a click puts the keyboard on what it chose");
        }
    }

    @Test
    void tabReachesTheGroupOnceOnTheChoiceAndLeavesIt() {
        try (Form f = new Form()) {
            f.group.select("b");
            f.h.focus(f.before.node());
            f.h.frame();

            f.h.tap(Key.TAB);
            assertTrue(f.focused(f.row("b")), "Tab lands on the chosen option, not the first");
            f.h.tap(Key.TAB);
            assertTrue(f.focused(f.after.node()), "and the next Tab leaves the group entirely");
            f.h.chord(Key.TAB, Key.LEFT_SHIFT);
            assertTrue(f.focused(f.row("b")), "Shift+Tab comes back to the choice too");
        }
    }

    @Test
    void arrowsWalkWithinTheGroupAndWrap() {
        try (Form f = new Form()) {
            f.h.focus(f.row("a"));
            f.h.frame();

            f.h.tap(Key.DOWN);
            assertEquals("b", f.group.selected(), "walking chooses");
            assertTrue(f.focused(f.row("b")), "and the keyboard goes with the choice");
            f.h.tap(Key.RIGHT);
            assertEquals("c", f.group.selected());
            f.h.tap(Key.DOWN);
            assertEquals("a", f.group.selected(), "past the end wraps to the start");
            f.h.tap(Key.UP);
            assertEquals("c", f.group.selected(), "and before the start to the end");
            f.h.tap(Key.LEFT);
            assertEquals("b", f.group.selected());
            assertTrue(f.focused(f.row("b")), "the keyboard never left the group");
        }
    }

    @Test
    void aWalkIsOneUndoStepAndAClickIsAnother() {
        try (Form f = new Form()) {
            History history = new History();
            f.h.gui.history(history);
            f.click(f.row("b"));
            assertEquals(1, history.undoDepth());
            f.h.tap(Key.DOWN).tap(Key.DOWN);
            assertEquals("a", f.group.selected());
            assertEquals(2, history.undoDepth(), "a walk with the arrows is one run");

            f.h.gui.undo(history);
            f.h.frames(3);
            assertEquals("b", f.group.selected(), "back to where the walk began");
            f.h.gui.undo(history);
            f.h.frames(3);
            assertEquals("a", f.group.selected());
        }
    }

    @Test
    void aSyncIsNotAChoice() {
        try (Form f = new Form()) {
            History history = new History();
            f.h.gui.history(history);
            List<RadioGroup.Changed> heard = f.h.heard(RadioGroup.CHANGED, f.group.address());
            f.group.show("c");
            f.group.show("nowhere");
            f.h.frame();
            assertEquals("c", f.group.selected());
            assertEquals(List.of(), heard);
            assertEquals(0, history.undoDepth());
        }
    }

    @Test
    void theGroupAndItsOptionsSayWhatTheyAre() {
        try (Form f = new Form()) {
            f.group.select("b");
            f.h.frame();
            assertEquals("radiogroup", f.sem(f.group.node()).role());
            SemanticNode beta = f.sem(f.row("b"));
            assertEquals("radio", beta.role());
            assertEquals("Beta", beta.name(), "named by its label; the dot is a part with a role of its own");
            assertEquals(List.of("radio.unchecked", "radio.checked", "radio.unchecked"),
                    List.of("a", "b", "c").stream().map(v -> dot(f, v)).toList());
        }
    }

    /** The role on the dot of option {@code value}: the one descendant of its row that declares one. */
    private static String dot(Form f, String value) {
        var snap = f.h.gui.semanticSnapshot();
        SemanticNode ring = snap.node(snap.node(f.row(value).id()).children().get(0));
        return snap.node(ring.children().get(0)).role();
    }
}
