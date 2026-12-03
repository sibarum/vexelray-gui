package dev.vexelray.gui.widget;

import dev.vexelray.gui.core.input.Menu;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.layout.Rect;
import dev.vexelray.gui.core.text.TextMetrics;
import org.junit.jupiter.api.Test;
import sibarum.atchung.Sender;
import sibarum.atchung.Topic;
import sibarum.tactroller.api.Key;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A menu at a place in a field's text ({@link TextField#menuAt}): what a chooser, a completion or a quick fix opens at
 * the caret from a key. Hung from under the character, not from the pointer or the field's corner, and walked from
 * its first line at once.
 */
class MenuAtTest {

    record Module(String name) { }

    private static final Topic<Module> FROM = Topic.edge("test.menuat.from", Module.class);

    private static final String TEXT = "requires\n\nfirst second total(41)\n";

    private static Menu modules(List<Module> sent) {
        Sender<Module> from = Sender.collecting(FROM, sent);
        return Menu.builder()
                .item("my.books", from, new Module("my.books"))
                .item("my.ledger", from, new Module("my.ledger"))
                .build();
    }

    private static TextField field(HeadlessGui h) {
        TextField f = new TextField(h.gui, TEXT).multiline(true);
        f.node().width(Length.dp(400)).height(Length.dp(200));
        h.gui.root().children(f.node());
        h.frame();
        h.focus(f.node()).frame();
        return f;
    }

    @Test
    void theMenuHangsUnderTheCharacterAndStartsOnItsFirstLine() {
        try (HeadlessGui h = new HeadlessGui()) {
            ContextMenu menu = new ContextMenu(h.gui);
            List<Module> sent = new ArrayList<>();
            TextField f = field(h);
            int at = TEXT.indexOf("total");

            assertTrue(f.menuAt(at, modules(sent)));
            h.frame();
            assertTrue(menu.isOpen());
            assertEquals("my.books", menu.items().getFirst().label());
            assertEquals("0.0", menu.marked(), "opened from a key, it starts on its first line");

            TextMetrics m = f.node().layout().text();
            Rect panel = h.gui.layoutSnapshot().node(h.retained(menu.node()).id).rect();
            assertEquals(m.caretX(at), panel.x(), 1f, "at the character's left edge");
            assertTrue(panel.y() >= m.caretTop(at) + m.caretHeight(at), "below its line, so the name stays in view");
            assertTrue(panel.y() <= m.caretTop(at) + m.caretHeight(at) + 12f, "and just below it");
            Rect box = f.node().layout().rect();
            assertTrue(panel.y() < box.y() + box.h() - 40f, "not from the field's lower corner");

            h.chord(Key.DOWN).frame();
            h.chord(Key.ENTER).frame();
            assertEquals(List.of(new Module("my.ledger")), sent, "walked and chosen as any menu is");
            assertFalse(menu.isOpen());
        }
    }

    @Test
    void escapeClosesItAndChoosesNothing() {
        try (HeadlessGui h = new HeadlessGui()) {
            ContextMenu menu = new ContextMenu(h.gui);
            List<Module> sent = new ArrayList<>();
            TextField f = field(h);
            f.menuAt(TEXT.indexOf("total"), modules(sent));
            h.frame();
            h.chord(Key.ESCAPE).frame();
            assertFalse(menu.isOpen());
            assertEquals(List.of(), sent);
            assertEquals(TEXT, f.text(), "the field's own Escape did nothing to the text");
        }
    }

    @Test
    void anEmptyMenuOpensNothing() {
        try (HeadlessGui h = new HeadlessGui()) {
            ContextMenu menu = new ContextMenu(h.gui);
            TextField f = field(h);
            assertFalse(f.menuAt(3, Menu.NONE));
            h.frame();
            assertFalse(menu.isOpen());
        }
    }
}
