package dev.vexelray.gui.widget;

import dev.vexelray.canvas.Color;
import dev.vexelray.gui.core.edit.History;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.style.Hex;
import org.junit.jupiter.api.Test;
import sibarum.tactroller.api.Key;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link Field}'s commit protocol, on types that are not a number: what is on screen and what has been agreed are two
 * different things, and only a commit turns one into the other. {@code NumberField}'s own cases are in
 * {@code InspectorTest} and {@code ValueWidgetUndoTest}, unchanged, and pass through the same code.
 */
class FieldTest {

    private static final Field.Format<Color> HEX = Field.Format.of(Hex::parse, Hex::format);

    /** A whole percentage: an {@code int}, clamped to 0..100, stepped by one. */
    private static Field<Integer> percent(HeadlessGui h, int initial) {
        return new Field<>(h.gui, initial, Field.Format.of(FieldTest::integer, v -> v + "%"))
                .clamp(v -> Math.clamp(v, 0, 100))
                .step((v, direction) -> v + direction);
    }

    private static Optional<Integer> integer(String text) {
        String s = text.strip();
        if (s.endsWith("%")) {
            s = s.substring(0, s.length() - 1).strip();
        }
        try {
            return Optional.of(Integer.parseInt(s));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    private static void mount(HeadlessGui h, dev.vexelray.gui.core.Node... nodes) {
        h.gui.root().children(h.gui.column().width(Length.dp(400)).children(nodes));
        h.frame();
    }

    @Test
    void theTextIsNotJudgedUntilItCommits() {
        try (HeadlessGui h = new HeadlessGui()) {
            Field<Color> tint = new Field<>(h.gui, Hex.parse("#ff8800").orElseThrow(), HEX);
            List<Field.Changed> heard = h.heard(Field.CHANGED, tint.address());
            mount(h, tint.node());
            h.focus(tint.node());

            // Half of #00ff00 is #00ff, which is no colour at all; a field that judged it would refuse to be typed.
            tint.field().text("#00ff");
            h.frame();
            assertEquals("#ff8800", Hex.format(tint.value()), "nothing has committed");

            tint.field().text("#00ff00");
            h.tap(Key.ENTER).frame();
            assertEquals("#00ff00", Hex.format(tint.value()));
            assertEquals(1, heard.size(), "one agreed value, one message");
            assertEquals(tint.value(), heard.get(0).value());
        }
    }

    @Test
    void anUnparseableCommitPutsTheAgreedValueBackAndTellsNobody() {
        try (HeadlessGui h = new HeadlessGui()) {
            Field<Color> tint = new Field<>(h.gui, Hex.parse("#ff8800").orElseThrow(), HEX);
            List<Field.Changed> heard = h.heard(Field.CHANGED, tint.address());
            mount(h, tint.node());
            h.focus(tint.node());

            tint.field().text("banana");
            h.tap(Key.ENTER).frame();
            assertEquals("#ff8800", tint.field().text(), "the field always shows a value, and it is the one held");
            assertEquals(List.of(), heard, "an invalid value never reaches the application");
        }
    }

    @Test
    void escapePutsTheAgreedValueBackWithoutCommitting() {
        try (HeadlessGui h = new HeadlessGui()) {
            Field<Color> tint = new Field<>(h.gui, Hex.parse("#ff8800").orElseThrow(), HEX);
            List<Field.Changed> heard = h.heard(Field.CHANGED, tint.address());
            mount(h, tint.node());
            h.focus(tint.node());

            tint.field().text("#123456");   // a perfectly good colour, which the user has thought better of
            h.tap(Key.ESCAPE).frame();
            assertEquals("#ff8800", tint.field().text());
            assertEquals("#ff8800", Hex.format(tint.value()));
            assertEquals(List.of(), heard);
        }
    }

    @Test
    void focusLeavingCommits() {
        try (HeadlessGui h = new HeadlessGui()) {
            Field<Color> tint = new Field<>(h.gui, Hex.parse("#ff8800").orElseThrow(), HEX);
            Toggle elsewhere = new Toggle(h.gui, false);
            mount(h, tint.node(), elsewhere.node());
            h.focus(tint.node());
            h.frame();

            tint.field().text("#f00");
            h.focus(elsewhere.node());
            h.frame();
            assertEquals("#ff0000", Hex.format(tint.value()));
            assertEquals("#ff0000", tint.field().text(), "and shows it the way it is written, not the way it was typed");
        }
    }

    @Test
    void aValueValidationRefusesIsRefusedOnEveryRouteIn() {
        try (HeadlessGui h = new HeadlessGui()) {
            Field<Color> tint = new Field<>(h.gui, Hex.parse("#ff8800").orElseThrow(), HEX)
                    .validate(c -> c.a() == 1f);   // an opaque colour only
            List<Field.Changed> heard = h.heard(Field.CHANGED, tint.address());
            mount(h, tint.node());
            h.focus(tint.node());

            tint.field().text("#ff880080");
            h.tap(Key.ENTER).frame();
            assertEquals("#ff8800", tint.field().text(), "a colour, but not one this field holds: put back");

            tint.value(new Color(0f, 0f, 1f, 0.5f));
            h.frame();
            assertEquals("#ff8800", Hex.format(tint.value()), "and set programmatically, ignored");
            assertEquals(List.of(), heard);
        }
    }

    @Test
    void aClampMovesWhatIsOutOfRangeOnEveryRouteIn() {
        try (HeadlessGui h = new HeadlessGui()) {
            Field<Integer> p = percent(h, 50);
            mount(h, p.node());
            h.focus(p.node());

            p.field().text("250");
            h.tap(Key.ENTER).frame();
            assertEquals(100, p.value(), "typed");
            assertEquals("100%", p.field().text());

            p.value(-5);
            assertEquals(0, p.value(), "set programmatically");

            h.tap(Key.DOWN).frame();
            assertEquals(0, p.value(), "and stepped");
            h.tap(Key.UP).tap(Key.UP).frame();
            assertEquals(2, p.value());
        }
    }

    @Test
    void eachCommitIsOneUndoStepAndStepsAreOneRun() {
        try (HeadlessGui h = new HeadlessGui()) {
            History history = new History();
            h.gui.history(history);
            Field<Integer> p = percent(h, 50);
            mount(h, p.node());
            h.focus(p.node());

            p.field().text("10");
            h.tap(Key.ENTER).frame();
            p.field().text("20");
            h.tap(Key.ENTER).frame();
            assertEquals(2, history.undoDepth(), "two numbers typed and entered are two things the user did");

            h.tap(Key.UP).tap(Key.UP).tap(Key.UP).frame();
            assertEquals(23, p.value());
            assertEquals(3, history.undoDepth(), "a run of arrow keys is one step");

            h.gui.undo(history);
            h.frames(3);
            assertEquals(20, p.value());
            h.gui.undo(history);
            h.frames(3);
            assertEquals(10, p.value());
            assertEquals("10%", p.field().text(), "and the field shows it");
        }
    }

    @Test
    void aCommitThatChangesNothingIsNeitherAMessageNorAStep() {
        try (HeadlessGui h = new HeadlessGui()) {
            History history = new History();
            h.gui.history(history);
            Field<Integer> p = percent(h, 50);
            List<Field.Changed> heard = h.heard(Field.CHANGED, p.address());
            mount(h, p.node());
            h.focus(p.node());

            p.field().text(" 50 ");
            h.tap(Key.ENTER).frame();
            assertEquals(List.of(), heard);
            assertEquals(0, history.undoDepth());
            assertEquals("50%", p.field().text(), "the text is tidied to what was agreed all along");
        }
    }

    @Test
    void escapeRestoresANumberFieldToo() {
        try (HeadlessGui h = new HeadlessGui()) {
            NumberField n = new NumberField(h.gui, 5, 1);
            mount(h, n.node());
            h.focus(n.node());

            n.field().text("-1.");
            h.tap(Key.ESCAPE).frame();
            assertEquals("5", n.field().text());
            assertEquals(5, n.value());
        }
    }

    /**
     * The second instance the entry promised: a slider with a typed entry beside it, which is two views of one value
     * and no third widget. Each shows what the other agreed — {@code show}, never the notifying setter, or the two
     * would tell each other about it for ever — and only the one the user touched records a step.
     */
    @Test
    void aSliderWithATypedEntryBesideItIsTwoViewsOfOneValue() {
        try (HeadlessGui h = new HeadlessGui()) {
            History history = new History();
            h.gui.history(history);
            Slider slider = new Slider(h.gui, 0.5f).lattice(Lattice.intervals(100));
            Field<Integer> entry = percent(h, 50);
            h.gui.mailbox(Field.CHANGED, entry.address(), c -> slider.show((Integer) c.value() / 100f));
            h.gui.mailbox(Slider.CHANGED, slider.address(), c -> entry.show((int) Math.round(c.value() * 100)));
            mount(h, slider.node(), entry.node());
            h.focus(entry.node());

            entry.field().text("40");
            h.tap(Key.ENTER).frames(2);
            assertEquals(0.4f, slider.value(), 1e-5f, "the typed value moved the slider");
            assertEquals(1, history.undoDepth(), "one commit, one step; the slider's show recorded nothing");

            h.focus(slider.node());
            h.tap(Key.RIGHT).frames(2);
            assertEquals(41, entry.value(), "the slider's step shows in the entry");
            assertEquals("41%", entry.field().text());
            assertEquals(2, history.undoDepth());
            assertTrue(entry.value() == 41 && Math.abs(slider.value() - 0.41f) < 1e-5f, "and nothing echoed back");
        }
    }
}
