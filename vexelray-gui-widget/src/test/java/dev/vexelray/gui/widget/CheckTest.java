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
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link Check}: three states, of which a click can make two, and mixed resolving to checked. */
class CheckTest {

    private static void mount(HeadlessGui h, Node... nodes) {
        h.gui.root().children(h.gui.column().width(Length.dp(400)).children(nodes));
        h.frame();
    }

    private static void click(HeadlessGui h, Node n) {
        Rect r = n.layout().rect();
        h.click(r.x() + r.w() / 2f, r.y() + r.h() / 2f);
    }

    @Test
    void aClickOnAMixedBoxChecksItAndNeverUnchecksIt() {
        try (HeadlessGui h = new HeadlessGui()) {
            Check all = new Check(h.gui, "All", Check.State.MIXED);
            List<Check.Changed> heard = h.heard(Check.CHANGED, all.address());
            mount(h, all.node());

            click(h, all.node());
            assertEquals(Check.State.ON, all.state(), "mixed resolves to checked");
            h.pause();
            click(h, all.node());
            assertEquals(Check.State.OFF, all.state());
            h.pause();
            click(h, all.node());
            assertEquals(Check.State.ON, all.state(), "and a click never makes mixed: that is the application's");
            h.frame();
            assertEquals(List.of(Check.State.ON, Check.State.OFF, Check.State.ON),
                    heard.stream().map(Check.Changed::state).toList());
        }
    }

    @Test
    void everyStateTogglesToChecked() {
        // The rule lives on the state, so it is checkable without a tree.
        assertEquals(Check.State.ON, Check.State.OFF.toggled());
        assertEquals(Check.State.ON, Check.State.MIXED.toggled());
        assertEquals(Check.State.OFF, Check.State.ON.toggled());
    }

    @Test
    void spaceClicksTheFocusedBox() {
        try (HeadlessGui h = new HeadlessGui()) {
            Check c = new Check(h.gui, "Wrap", Check.State.MIXED);
            mount(h, c.node());
            h.focus(c.node());
            h.frame();
            h.tap(Key.SPACE);
            assertEquals(Check.State.ON, c.state());
            h.tap(Key.SPACE);
            assertEquals(Check.State.OFF, c.state());
        }
    }

    @Test
    void undoingTheClickThatResolvedAMixedBoxPutsItBackToMixed() {
        try (HeadlessGui h = new HeadlessGui()) {
            History history = new History();
            h.gui.history(history);
            Check c = new Check(h.gui, "All", Check.State.MIXED);
            mount(h, c.node());
            click(h, c.node());
            assertEquals(1, history.undoDepth());
            h.gui.undo(history);
            h.frames(3);
            assertEquals(Check.State.MIXED, c.state(), "the way back is to what it said, not to its opposite");
        }
    }

    @Test
    void aSyncIsNotAClick() {
        try (HeadlessGui h = new HeadlessGui()) {
            History history = new History();
            h.gui.history(history);
            Check c = new Check(h.gui, "All", Check.State.OFF);
            List<Check.Changed> heard = h.heard(Check.CHANGED, c.address());
            mount(h, c.node());
            c.show(Check.State.MIXED);
            h.frame();
            assertEquals(Check.State.MIXED, c.state());
            assertEquals(List.of(), heard);
            assertEquals(0, history.undoDepth());
        }
    }

    @Test
    void theBoxSaysWhatItIsAndItsMarkSaysWhichState() {
        try (HeadlessGui h = new HeadlessGui()) {
            Check c = new Check(h.gui, "Subtitles", Check.State.MIXED);
            mount(h, c.node());
            var snap = h.gui.semanticSnapshot();
            SemanticNode row = snap.node(c.node().id());
            assertEquals("checkbox", row.role());
            assertEquals("Subtitles", row.name());
            assertTrue(row.focusable());
            assertEquals("checkbox.mixed", mark(h, c));

            c.state(Check.State.ON);
            h.frame();
            assertEquals("checkbox.checked", mark(h, c));
            c.state(Check.State.OFF);
            h.frame();
            assertEquals("checkbox.unchecked", mark(h, c));
        }
    }

    private static String mark(HeadlessGui h, Check c) {
        var snap = h.gui.semanticSnapshot();
        SemanticNode box = snap.node(snap.node(c.node().id()).children().get(0));
        return snap.node(box.children().get(0)).role();
    }
}
