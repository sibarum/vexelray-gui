package dev.vexelray.gui.widget;

import dev.vexelray.gui.core.text.Attribute;
import dev.vexelray.gui.core.text.Span;
import org.junit.jupiter.api.Test;
import sibarum.tactroller.api.Key;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The WYSIWYG field (docs/plans/rich-text.md §4): formatting as undoable edits, and typing attributes. */
class WysiwygTest {

    private static TextField rich(HeadlessGui h, String initial) {
        TextField f = new TextField(h.gui, initial).formatting(true);
        h.gui.root().children(f.node());
        h.frame();
        h.focus(f.node());
        return f;
    }

    @Test
    void aSentenceIsTypedAWordBoldedUndoneRedoneAndCopied() {
        try (HeadlessGui h = new HeadlessGui()) {
            TextField f = rich(h, "");
            h.type("the quick fox");
            h.chord(Key.LEFT, Key.LEFT_CONTROL, Key.LEFT_SHIFT);   // select "fox"
            h.chord(Key.B, Key.LEFT_CONTROL);
            assertEquals(List.of(Span.bold(10, 13)), f.spans());

            h.chord(Key.Z, Key.LEFT_CONTROL);
            assertEquals(List.of(), f.spans(), "the bold is its own undo entry");
            assertEquals("the quick fox", f.text(), "and the typing is still there");

            h.chord(Key.Y, Key.LEFT_CONTROL);
            assertEquals(List.of(Span.bold(10, 13)), f.spans(), "redo bolds it again");

            f.select(4, 13);
            h.chord(Key.C, Key.LEFT_CONTROL);
            assertEquals("quick <b>fox</b>", h.gui.clipboard().clip().html());

            h.chord(Key.Z, Key.LEFT_CONTROL);
            h.chord(Key.Z, Key.LEFT_CONTROL);
            assertEquals("", f.text(), "past the bold, the typing run");
        }
    }

    @Test
    void togglingAWhollyBoldSelectionTakesTheBoldOff() {
        try (HeadlessGui h = new HeadlessGui()) {
            TextField f = rich(h, "one two three");
            f.setSpans(List.of(Span.bold(0, 13)));
            f.select(4, 7);
            h.chord(Key.B, Key.LEFT_CONTROL);
            assertEquals(List.of(Span.bold(0, 4), Span.bold(7, 13)), f.spans());
            h.chord(Key.I, Key.LEFT_CONTROL);
            h.chord(Key.U, Key.LEFT_CONTROL);
            assertEquals(Set.of(Attribute.ITALIC, Attribute.UNDERLINE), f.formatAt(5));
        }
    }

    @Test
    void aCommandWithNoSelectionChangesWhatIsTypedNext() {
        try (HeadlessGui h = new HeadlessGui()) {
            TextField f = rich(h, "");
            h.type("a ");
            h.chord(Key.B, Key.LEFT_CONTROL);
            assertEquals(Set.of(Attribute.BOLD), f.typing());
            h.type("bold");
            h.chord(Key.B, Key.LEFT_CONTROL);
            h.type(" plain");
            assertEquals("a bold plain", f.text());
            assertEquals(List.of(Span.bold(2, 6)), f.spans(), "one span for the bold word, none after it");

            h.chord(Key.Z, Key.LEFT_CONTROL);
            h.chord(Key.Z, Key.LEFT_CONTROL);
            assertEquals("a ", f.text());
            assertEquals(List.of(), f.spans());
            h.chord(Key.Y, Key.LEFT_CONTROL);
            assertEquals("a bold", f.text());
            assertEquals(List.of(Span.bold(2, 6)), f.spans(), "redo brings the typing back in its attributes");
        }
    }

    @Test
    void typingAtTheEndOfABoldWordContinuesItAndAtItsStartDoesNotStretchIt() {
        try (HeadlessGui h = new HeadlessGui()) {
            TextField f = rich(h, "x bold");
            f.setSpans(List.of(Span.bold(2, 6)));
            f.caret(6);
            h.type("er");
            assertEquals(List.of(Span.bold(2, 8)), f.spans(), "the character left of the caret is bold");
            f.caret(2);
            h.type("_");
            assertEquals("x _bolder", f.text());
            assertTrue(f.spans().stream().noneMatch(s -> s.covers(2)), "left of the caret is plain: " + f.spans());
        }
    }

    @Test
    void aPlainFieldLeavesTheChordsAlone() {
        try (HeadlessGui h = new HeadlessGui()) {
            TextField f = new TextField(h.gui, "word");
            h.gui.root().children(f.node());
            h.frame();
            h.focus(f.node());
            f.select(0, 4);
            h.chord(Key.B, Key.LEFT_CONTROL);
            assertEquals(List.of(), f.spans());
        }
    }
}
