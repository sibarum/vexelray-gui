package dev.vexelray.gui.widget;

import dev.vexelray.canvas.Color;
import dev.vexelray.gui.core.TextClipboard;
import dev.vexelray.gui.core.style.Paint;
import dev.vexelray.gui.core.text.Span;
import org.junit.jupiter.api.Test;
import sibarum.tactroller.api.Key;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A clipboard that carries formatting (docs/plans/rich-text.md §3), through the field's own keys. */
class RichClipboardTest {

    private static final Color RED = Color.rgb(0xff0000);

    @Test
    void copyingAStyledRangeAndPastingItIntoASecondFieldReproducesItsSpans() {
        try (HeadlessGui h = new HeadlessGui()) {
            TextField from = new TextField(h.gui, "say bold red words");
            TextField to = new TextField(h.gui, "[]");
            h.gui.root().children(from.node(), to.node());
            h.frame();
            from.setSpans(List.of(Span.bold(4, 8), Span.foreground(9, 12, RED), Span.effect(13, 18, "hot")));
            h.focus(from.node());
            from.select(4, 18);
            h.chord(Key.C, Key.LEFT_CONTROL);
            TextClipboard.Clip clip = h.gui.clipboard().clip();
            assertEquals("bold red words", clip.plain());
            assertTrue(clip.html().contains("<b>bold</b>"), clip.html());

            h.focus(to.node());
            to.caret(1);
            h.chord(Key.V, Key.LEFT_CONTROL);
            assertEquals("[bold red words]", to.text());
            assertEquals(List.of(Span.bold(1, 5), Span.foreground(6, 9, Paint.of(RED)), Span.effect(10, 15, "hot")),
                    to.spans());

            h.chord(Key.Z, Key.LEFT_CONTROL);
            assertEquals("[]", to.text(), "the paste is one undo entry");
            assertEquals(List.of(), to.spans(), "and its spans went with its text");
        }
    }

    @Test
    void ctrlShiftCCopiesTheTextAlone() {
        try (HeadlessGui h = new HeadlessGui()) {
            TextField f = new TextField(h.gui, "a bold word");
            h.gui.root().children(f.node());
            h.frame();
            f.setSpans(List.of(Span.bold(2, 6)));
            h.focus(f.node());
            f.select(0, 11);
            h.chord(Key.C, Key.LEFT_CONTROL, Key.LEFT_SHIFT);
            assertEquals("a bold word", h.gui.clipboard().clip().plain());
            assertNull(h.gui.clipboard().clip().html(), "no formatting rides along");
        }
    }

    @Test
    void aPlainReaderPastesTheTextAlone() {
        try (HeadlessGui h = new HeadlessGui()) {
            TextField f = new TextField(h.gui, "");
            f.clipReader(dev.vexelray.gui.core.text.ClipReader.PLAIN);
            h.gui.root().children(f.node());
            h.frame();
            h.gui.clipboard().set(new TextClipboard.Clip("x y", "<b>x</b> y"));
            h.focus(f.node());
            h.chord(Key.V, Key.LEFT_CONTROL);
            assertEquals("x y", f.text());
            assertEquals(List.of(), f.spans());
        }
    }
}
