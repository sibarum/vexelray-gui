package dev.vexelray.gui.widget;

import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.nav.Address;
import org.junit.jupiter.api.Test;
import sibarum.tactroller.api.Key;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A breadcrumb and a status bar fed from the semantic read model and nothing else (todo.md §4.6): what the model is
 * enough for, and what the projections had to supply themselves.
 */
class ReadModelProjectionTest {

    @Test
    void theBreadcrumbIsTheLandmarksTheFocusedNodeIsInside() {
        try (HeadlessGui h = new HeadlessGui()) {
            Breadcrumb<Address> crumbs = Breadcrumb.following(h.gui);
            Node field = h.gui.box().size(Length.dp(100), Length.dp(20));
            h.gui.focusable(field, true);
            Node group = h.gui.column().children(field);
            Node section = h.gui.column().children(group);
            Node elsewhere = h.gui.box().size(Length.dp(100), Length.dp(20));
            h.gui.focusable(elsewhere, true);
            h.gui.landmark("prefs", section).landmark("prefs.theme", group);
            h.gui.root().children(crumbs.node(), section, elsewhere);
            h.frame();

            h.focus(field).frames(3);
            assertEquals(List.of(Address.of("prefs"), Address.of("prefs.theme")), crumbs.path(),
                    "root first, and only the landmarks: the field has none of its own, so the theme group is where");
        }
    }

    @Test
    void focusInTheBarOrNowhereLeavesTheChainWhereItWasAndAPressGoesThere() {
        try (HeadlessGui h = new HeadlessGui()) {
            List<Object> went = new ArrayList<>();
            Breadcrumb<Address> crumbs = Breadcrumb.following(h.gui);
            h.gui.mailbox(Breadcrumb.NAVIGATED, crumbs.address(), n -> went.add(n.item()));
            Node field = h.gui.box().size(Length.dp(100), Length.dp(20));
            h.gui.focusable(field, true);
            Node group = h.gui.column().children(field);
            Node section = h.gui.column().children(group);
            h.gui.landmark("prefs", section).landmark("prefs.theme", group);
            h.gui.root().children(crumbs.node(), section);
            h.frame();
            h.focus(field).frames(3);
            List<Address> chain = crumbs.path();
            assertEquals(1, crumbs.ancestors().size());

            h.focus(crumbs.ancestors().get(0).node()).frames(3);
            assertEquals(chain, crumbs.path(), "its own button is not a place: the chain stays under the key");
            h.tap(Key.ENTER);
            h.frames(3);
            assertEquals(List.of(Address.of("prefs")), went);
            assertEquals(List.of(Address.of("prefs")), crumbs.path(), "and went there, so that is where the keyboard is");

            h.gui.blur();
            h.frames(3);
            assertEquals(List.of(Address.of("prefs")), crumbs.path(), "focus nowhere: where you were is still the answer");
        }
    }

    @Test
    void theStatusBarSaysWhatHasTheKeyboardAndWhereItsCaretIs() {
        try (HeadlessGui h = new HeadlessGui()) {
            StatusBar bar = StatusBar.following(h.gui);
            TextField field = new TextField(h.gui).multiline(true);
            field.node().size(Length.dp(300), Length.dp(100));
            h.gui.root().children(field.node(), bar.node());
            h.frame();

            h.focus(field.node());
            h.type("one");
            h.tap(Key.ENTER);
            h.type("two");
            h.frames(3);
            assertEquals("Ln 2, Col 4", h.retained(bar.slot(StatusBar.CARET)).textString());
            assertEquals("textfield", h.retained(bar.slot(StatusBar.FOCUS)).textString().split(" ")[0]);

            h.gui.blur();
            h.frames(3);
            assertEquals("", h.retained(bar.slot(StatusBar.FOCUS)).textString(), "nothing has the keyboard");
            assertEquals("", h.retained(bar.slot(StatusBar.CARET)).textString());
        }
    }

    @Test
    void theCaretIsCountedFromOneAndASelectionIsSaid() {
        assertEquals("Ln 1, Col 1", StatusBar.caret("", 0, -1, -1));
        assertEquals("Ln 2, Col 3", StatusBar.caret("ab\ncd", 5, -1, -1));
        assertEquals("Ln 1, Col 3 (2 selected)", StatusBar.caret("abcd", 2, 0, 2));
    }
}
