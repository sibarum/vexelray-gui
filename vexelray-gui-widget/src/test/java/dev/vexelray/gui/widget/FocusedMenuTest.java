package dev.vexelray.gui.widget;

import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.layout.Rect;
import dev.vexelray.gui.core.spi.Seams;
import org.junit.jupiter.api.Test;
import sibarum.tactroller.api.Key;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A context menu opened from the keyboard: Shift+F10 (or the Menu key) opens the menu the focused node would open on
 * a right click,
 * found by the same walk up the tree, hung from the lower left of the focused node's box, with its first line under
 * the keyboard. Nothing focused, nothing opens.
 */
class FocusedMenuTest {

    private record Page(Node field, Node inner, ContextMenu menu) { }

    /** A small focusable field with a menu, and a focusable box inside a panel that has one. */
    private static Page page(HeadlessGui h, List<String> chose) {
        ContextMenu menu = new ContextMenu(h.gui);
        Node field = h.gui.box().width(Length.dp(120)).height(Length.dp(30));
        h.gui.focusable(field, true);
        Seams.of(h.gui).onContextMenu(field, m -> m
                .item("Cut", () -> chose.add("Cut"))
                .item("Copy", () -> chose.add("Copy")));
        Node inner = h.gui.box().width(Length.dp(60)).height(Length.dp(30));
        h.gui.focusable(inner, true);
        Node panel = h.gui.column().width(Length.dp(200)).height(Length.dp(100)).children(inner);
        Seams.of(h.gui).onContextMenu(panel, m -> m.item("Panel", () -> chose.add("Panel")));
        h.gui.root().children(field, panel);
        h.frame();
        return new Page(field, inner, menu);
    }

    private static Rect rect(HeadlessGui h, Node node) {
        return h.gui.layoutSnapshot().node(h.retained(node).id).rect();
    }

    @Test
    void shiftF10OpensTheFocusedNodesMenuUnderItsBoxOnItsFirstLine() {
        try (HeadlessGui h = new HeadlessGui()) {
            List<String> chose = new ArrayList<>();
            Page p = page(h, chose);
            h.focus(p.field()).frame();
            h.chord(Key.F10, Key.LEFT_SHIFT).frame();

            assertTrue(p.menu().isOpen(), "Shift+F10 opens the focused node's menu");
            assertEquals("Cut", p.menu().items().getFirst().label());
            assertEquals("0.0", p.menu().marked(), "opened by a key, it starts on its first line");

            Rect field = rect(h, p.field());
            Rect panel = rect(h, p.menu().node());
            assertEquals(field.x(), panel.x(), 1f, "hung from the field's left edge");
            assertEquals(field.y() + field.h(), panel.y(), 1f, "and its bottom, not from the pointer");

            h.chord(Key.DOWN).frame();
            h.chord(Key.ENTER).frame();
            assertEquals(List.of("Copy"), chose, "and is walked as any menu is");
            assertFalse(p.menu().isOpen());
        }
    }

    @Test
    void theMenuKeyDoesWhatShiftF10Does() {
        try (HeadlessGui h = new HeadlessGui()) {
            List<String> chose = new ArrayList<>();
            Page p = page(h, chose);
            h.focus(p.field()).frame();
            h.chord(Key.MENU).frame();

            assertTrue(p.menu().isOpen(), "the Menu key opens the focused node's menu");
            assertEquals("Cut", p.menu().items().getFirst().label());
            assertEquals("0.0", p.menu().marked(), "on its first line, as Shift+F10 opens it");

            Rect field = rect(h, p.field());
            Rect panel = rect(h, p.menu().node());
            assertEquals(field.x(), panel.x(), 1f, "hung from the field's left edge");
            assertEquals(field.y() + field.h(), panel.y(), 1f, "and its bottom");

            h.chord(Key.ENTER).frame();
            assertEquals(List.of("Cut"), chose);
        }
    }

    @Test
    void theMenuIsFoundByTheSameWalkUpAsARightClick() {
        try (HeadlessGui h = new HeadlessGui()) {
            Page p = page(h, new ArrayList<>());
            h.focus(p.inner()).frame();
            h.chord(Key.F10, Key.LEFT_SHIFT).frame();
            assertTrue(p.menu().isOpen(), "a focused node with no menu of its own opens its nearest ancestor's");
            assertEquals("Panel", p.menu().items().getFirst().label());
        }
    }

    @Test
    void nothingFocusedOpensNothing() {
        try (HeadlessGui h = new HeadlessGui()) {
            Page p = page(h, new ArrayList<>());
            h.chord(Key.F10, Key.LEFT_SHIFT).frame();
            assertFalse(p.menu().isOpen());
        }
    }

    @Test
    void aFocusedClaimOutranksTheDefault() {
        try (HeadlessGui h = new HeadlessGui()) {
            List<String> heard = new ArrayList<>();
            Page p = page(h, new ArrayList<>());
            Seams.of(h.gui).claim(p.field(), dev.vexelray.gui.core.input.Shortcut.of(Key.F10,
                            sibarum.tactroller.api.Modifier.SHIFT),
                    dev.vexelray.gui.core.input.ClaimScope.FOCUSED, () -> heard.add("mine"));
            h.focus(p.field()).frame();
            h.chord(Key.F10, Key.LEFT_SHIFT).frame();
            assertEquals(List.of("mine"), heard, "Shift+F10 is a default claim, so a field that wants it has it");
            assertFalse(p.menu().isOpen());
        }
    }
}
