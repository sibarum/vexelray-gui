package dev.vexelray.gui.widget;

import dev.vexelray.gui.core.input.Menu;
import dev.vexelray.gui.core.layout.Rect;
import org.junit.jupiter.api.Test;
import sibarum.atchung.Sender;
import sibarum.atchung.Topic;
import sibarum.tactroller.api.Key;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link MenuBar}: a row of declared menus drawn by the tree's one {@link ContextMenu}. What is pinned: the targets
 * stand in the order declared; a click drops a menu and a second closes it; F10 drops the first menu on its first line
 * and closes it again; and in a menu the bar dropped, Right and Left go across the bar, round the ends and past an
 * empty menu, while Right on a submenu's line still opens it.
 */
class MenuBarTest {

    record Said(String what) { }

    private static final Topic<Said> SAID = Topic.edge("test.menubar.said", Said.class);

    private record Fixture(MenuBar bar, ContextMenu menu, List<Said> heard) { }

    private static Fixture bar(HeadlessGui h) {
        List<Said> heard = new ArrayList<>();
        h.bus.subscribe(SAID, heard::add);
        Sender<Said> to = h.bus.tick(() -> { }).inbox("view").sender(SAID);
        ContextMenu menu = new ContextMenu(h.gui);
        MenuBar bar = new MenuBar(h.gui)
                .menu("file", "File", Menu.builder()
                        .item("New", to, new Said("new"))
                        .submenu("Recent", Menu.builder()
                                .item("one.txt", to, new Said("one"))
                                .item("two.txt", to, new Said("two"))
                                .build())
                        .build())
                .menu("edit", "Edit", Menu.builder()
                        .item("Undo", to, new Said("undo"))
                        .item("Redo", to, new Said("redo"))
                        .build())
                .menu("empty", "Window", Menu.NONE)
                .menu("view", "View", Menu.builder()
                        .item("Word wrap", to, new Said("wrap")).toggle(true)
                        .build());
        h.gui.root().children(bar.node());
        h.frame();
        return new Fixture(bar, menu, heard);
    }

    private static Rect rect(HeadlessGui h, String landmark) {
        dev.vexelray.gui.core.Node node = h.gui.landmarkNode(landmark).orElseThrow(() ->
                new AssertionError("no " + landmark));
        return h.gui.layoutSnapshot().node(h.retained(node).id).rect();
    }

    private static void click(HeadlessGui h, String landmark) {
        Rect r = rect(h, landmark);
        h.click(r.x() + r.w() / 2f, r.y() + r.h() / 2f);
        h.frame();
    }

    private static void key(HeadlessGui h, Key key) {
        h.chord(key);
        h.frame();
    }

    private static String first(ContextMenu menu) {
        return menu.items().getFirst().label();
    }

    @Test
    void theTargetsStandInTheOrderDeclared() {
        try (HeadlessGui h = new HeadlessGui()) {
            bar(h);
            Rect file = rect(h, MenuBar.landmark("file"));
            Rect edit = rect(h, MenuBar.landmark("edit"));
            Rect view = rect(h, MenuBar.landmark("view"));
            assertTrue(file.x() + file.w() <= edit.x());
            assertTrue(edit.x() + edit.w() <= view.x());
        }
    }

    @Test
    void aClickDropsAMenuAnotherSwitchesAndItsOwnCloses() {
        try (HeadlessGui h = new HeadlessGui()) {
            Fixture f = bar(h);
            click(h, MenuBar.landmark("file"));
            assertTrue(f.menu().isOpen());
            assertEquals("file", f.bar().openMenu());
            Rect target = rect(h, MenuBar.landmark("file"));
            Rect panel = h.gui.layoutSnapshot().node(h.retained(f.menu().node()).id).rect();
            assertTrue(panel.y() >= target.y() + target.h(), "hung below its target");

            click(h, MenuBar.landmark("edit"));
            assertEquals("edit", f.bar().openMenu(), "one press goes from one menu to the next");
            assertEquals("Undo", first(f.menu()));

            click(h, MenuBar.landmark("edit"));
            assertFalse(f.menu().isOpen(), "its own target closes it");
            assertNull(f.bar().openMenu());
        }
    }

    @Test
    void f10DropsTheFirstMenuOnItsFirstLineAndClosesItAgain() {
        try (HeadlessGui h = new HeadlessGui()) {
            Fixture f = bar(h);
            key(h, Key.F10);
            assertEquals("file", f.bar().openMenu());
            assertEquals("0.0", f.menu().marked(), "dropped by a key, its first line is under the keyboard");
            key(h, Key.F10);
            assertFalse(f.menu().isOpen());
            assertNull(f.bar().openMenu());
        }
    }

    @Test
    void rightAndLeftGoAcrossTheBarPastAnEmptyMenu() {
        try (HeadlessGui h = new HeadlessGui()) {
            Fixture f = bar(h);
            key(h, Key.F10);
            key(h, Key.LEFT);
            assertEquals("view", f.bar().openMenu(), "Left from the first goes round to the last, past the empty one");
            assertEquals("0.0", f.menu().marked());
            key(h, Key.RIGHT);
            assertEquals("file", f.bar().openMenu(), "and Right on a command round again to the first");
            key(h, Key.RIGHT);
            assertEquals("edit", f.bar().openMenu());
            key(h, Key.DOWN);
            key(h, Key.ENTER);
            assertEquals(List.of(new Said("redo")), f.heard(), "a line sends its message, as in any menu");
            assertFalse(f.menu().isOpen());
        }
    }

    @Test
    void rightOnASubmenuOpensItAndLeftComesBackBeforeCrossing() {
        try (HeadlessGui h = new HeadlessGui()) {
            Fixture f = bar(h);
            key(h, Key.F10);
            key(h, Key.DOWN);                      // Recent
            key(h, Key.RIGHT);
            assertEquals(1, f.menu().openSubmenus(), "Right on a submenu's line opens it, not the next menu");
            assertEquals("file", f.bar().openMenu());
            key(h, Key.LEFT);
            assertEquals(0, f.menu().openSubmenus(), "Left in a submenu steps back out");
            assertEquals("file", f.bar().openMenu());
            key(h, Key.LEFT);
            assertEquals("view", f.bar().openMenu(), "and only then crosses the bar");
        }
    }

    @Test
    void aContextMenuKeepsItsLeftAndRight() {
        try (HeadlessGui h = new HeadlessGui()) {
            Fixture f = bar(h);
            dev.vexelray.gui.core.Node page = h.gui.box()
                    .width(dev.vexelray.gui.core.layout.Length.FILL)
                    .height(dev.vexelray.gui.core.layout.Length.FILL);
            dev.vexelray.gui.core.spi.Seams.of(h.gui).onContextMenu(page, m -> m.item("Here", () -> { }));
            h.gui.root().append(page);
            h.frame();
            h.rightClick(300f, 300f);
            h.frame();
            assertTrue(f.menu().isOpen());
            key(h, Key.DOWN);
            key(h, Key.RIGHT);
            assertNull(f.bar().openMenu(), "a menu no bar dropped does not cross into the bar");
            assertEquals("Here", first(f.menu()));
        }
    }
}
