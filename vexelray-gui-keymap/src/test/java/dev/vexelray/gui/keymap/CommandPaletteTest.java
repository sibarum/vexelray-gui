package dev.vexelray.gui.keymap;

import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.spi.Seams;
import dev.vexelray.gui.core.edit.Change;
import dev.vexelray.gui.core.edit.History;
import dev.vexelray.gui.core.input.ClaimScope;
import dev.vexelray.gui.core.input.Shortcut;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.layout.Rect;
import dev.vexelray.gui.widget.TextField;
import org.junit.jupiter.api.Test;
import sibarum.tactroller.api.Key;
import sibarum.tactroller.api.Modifier;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Every declared action, one chord away: the palette reads the keymap rather than a list of its own, shows each
 * action's chord as it is now, runs the action as its chord would, holds Up, Down, Enter and Escape only while it is
 * up, and moves nothing while a query is typed or the pointer passes over it.
 */
class CommandPaletteTest {

    private static final Shortcut CTRL_S = Shortcut.of(Key.S, Modifier.CONTROL);
    private static final Shortcut CTRL_O = Shortcut.of(Key.O, Modifier.CONTROL);
    private static final Shortcut CTRL_K = Shortcut.of(Key.K, Modifier.CONTROL);

    private record Fixture(Headless h, Keymap keys, Action save, Action saveAs, Action open, CommandPalette palette,
                           TextField editor, List<String> log) {
    }

    /** A page holding one field, focused, under a keymap with three actions and a palette. */
    private static Fixture fixture(Headless h) {
        List<String> log = new ArrayList<>();
        Keymap keys = new Keymap(h.gui);
        Action save = keys.action("file.save", "Save", CTRL_S).on(() -> log.add("save"));
        Action saveAs = keys.action("file.save-as", "Save As").on(() -> log.add("save-as"));
        Action open = keys.action("file.open", "Open", CTRL_O).on(() -> log.add("open"));
        CommandPalette palette = new CommandPalette(h.gui, keys);
        TextField editor = new TextField(h.gui);
        h.gui.root().children(h.gui.column().width(Length.FILL).height(Length.FILL).children(editor.node()));
        h.gui.focus(editor.node());
        h.frame().frame();
        return new Fixture(h, keys, save, saveAs, open, palette, editor, log);
    }

    private static void openPalette(Headless h) {
        h.chord(Key.P, Key.LEFT_CONTROL, Key.LEFT_SHIFT);
        h.frame();
    }

    private static List<String> labels(CommandPalette palette) {
        return palette.matches().stream().map(e -> e.action().label()).toList();
    }

    @Test
    void theChordOpensItOverEveryHandledActionButItsOwnWithTheKeyboardInTheQuery() {
        try (Headless h = new Headless()) {
            Fixture f = fixture(h);
            keysWithoutHandler(f);

            openPalette(h);

            assertTrue(f.palette().isOpen());
            assertEquals(List.of("Save", "Save As", "Open"), labels(f.palette()),
                    "declared order, the palette's own action and the unhandled one left out");
            assertEquals(f.palette().queryNode().id(), Seams.of(h.gui).focusState().nodeId());
            assertEquals(List.of(), f.log(), "opening runs nothing");
        }
    }

    private static void keysWithoutHandler(Fixture f) {
        f.keys().action("file.print", "Print");
    }

    @Test
    void eachActionShowsTheChordItHasNowNotTheOneItStartedWith() {
        try (Headless h = new Headless()) {
            Fixture f = fixture(h);
            f.keys().bind(f.save(), List.of(CTRL_K));

            openPalette(h);

            List<CommandPalette.Entry> shown = f.palette().matches();
            assertEquals(CTRL_K, shown.get(0).chord(), "Save, rebound");
            assertEquals(null, shown.get(1).chord(), "Save As has none");
            assertEquals(CTRL_O, shown.get(2).chord());
            Node row = f.palette().list().rowNode(shown.get(0));
            assertNotNull(row, "the row is realized while the palette is up");
        }
    }

    @Test
    void typingRanksAndEnterRunsTheBestMatchOnceThenHandsTheKeyboardBack() {
        try (Headless h = new Headless()) {
            Fixture f = fixture(h);
            openPalette(h);

            h.type("sa");
            assertEquals(List.of("Save", "Save As"), labels(f.palette()), "both start with it: declared order");
            h.type(" a");
            assertEquals(List.of("Save As"), labels(f.palette()));

            h.chord(Key.ENTER);

            assertEquals(List.of("save-as"), f.log());
            assertFalse(f.palette().isOpen());
            assertEquals(f.editor().node().id(), Seams.of(h.gui).focusState().nodeId(), "back where it was");
            assertEquals("", f.editor().text(), "and nothing typed into the palette reached the editor");
        }
    }

    /**
     * Regression (found driving the demo): the chord, the query and Enter arriving in one burst, with no frame
     * between them, as a person who types the chord and goes straight on does. The query must get every character,
     * and Enter must choose what they matched — never the top of the unfiltered list.
     */
    @Test
    void typingStraightAfterTheChordIsNeverLost() {
        try (Headless h = new Headless()) {
            Fixture f = fixture(h);

            h.down(Key.LEFT_CONTROL).down(Key.LEFT_SHIFT).down(Key.P).up(Key.P).up(Key.LEFT_SHIFT)
                    .up(Key.LEFT_CONTROL);
            h.chars("open");
            h.down(Key.ENTER).up(Key.ENTER);
            for (int i = 0; i < 6; i++) {
                h.frame();
            }

            assertEquals(List.of("open"), f.log(), "the typed match, not Save at the top");
            assertFalse(f.palette().isOpen());
            assertEquals("", f.editor().text(), "and not one character reached the editor underneath");
        }
    }

    /** Enter before the palette has ever been laid out chooses nothing: nobody could have seen what it would run. */
    @Test
    void enterBeforeThePaletteIsDrawnChoosesNothing() {
        try (Headless h = new Headless()) {
            Fixture f = fixture(h);

            f.palette().open();   // from a menu, say: no chord, so nothing held
            h.down(Key.ENTER).up(Key.ENTER).frame();

            assertEquals(List.of(), f.log());
            assertTrue(f.palette().isOpen());

            h.chord(Key.ENTER);   // drawn now, and Enter means what it says
            assertEquals(List.of("save"), f.log());
        }
    }

    @Test
    void downMovesTheCursorAndEnterRunsWhatItIsOn() {
        try (Headless h = new Headless()) {
            Fixture f = fixture(h);
            openPalette(h);

            h.chord(Key.DOWN);
            h.chord(Key.DOWN);
            h.chord(Key.DOWN);   // stops at the end
            h.chord(Key.UP);
            h.chord(Key.ENTER);

            assertEquals(List.of("save-as"), f.log());
        }
    }

    @Test
    void escapeRunsNothingAndGivesTheKeysBack() {
        try (Headless h = new Headless()) {
            Fixture f = fixture(h);
            List<String> downs = new ArrayList<>();
            f.keys().action("cursor.down", "Down", Shortcut.of(Key.DOWN)).on(() -> downs.add("down"));
            openPalette(h);

            h.chord(Key.DOWN);
            assertEquals(List.of(), downs, "while it is up, Down is the palette's");

            h.chord(Key.ESCAPE);
            assertFalse(f.palette().isOpen());
            assertEquals(List.of(), f.log());
            assertEquals(f.editor().node().id(), Seams.of(h.gui).focusState().nodeId());

            h.chord(Key.DOWN);
            assertEquals(List.of("down"), downs, "once it is away, Down is whoever had it before");
        }
    }

    @Test
    void enterWithNothingMatchingDoesNothingAndSaysSo() {
        try (Headless h = new Headless()) {
            Fixture f = fixture(h);
            openPalette(h);

            h.type("qqq");
            h.chord(Key.ENTER);

            assertTrue(f.palette().isOpen());
            assertEquals(List.of(), f.log());
            assertTrue(h.text(f.palette().statusNode()).contains("No command matches"),
                    h.text(f.palette().statusNode()));
        }
    }

    @Test
    void theOpeningChordIsRebindableLikeAnyOther() {
        try (Headless h = new Headless()) {
            Fixture f = fixture(h);
            f.keys().bind(f.palette().opener(), List.of(CTRL_K));

            openPalette(h);
            assertFalse(f.palette().isOpen(), "Ctrl+Shift+P no longer opens it");

            h.chord(Key.K, Key.LEFT_CONTROL);
            assertTrue(f.palette().isOpen());
        }
    }

    @Test
    void choosingRecordsInTheHistoryWhatTheChordRecordsAndTheQueryRecordsNothing() {
        try (Headless h = new Headless()) {
            History window = new History();
            h.gui.history(window);
            Fixture f = fixture(h);
            int[] value = {0};
            f.keys().action("edit.bump", "Bump", Shortcut.of(Key.B, Modifier.CONTROL)).on(() -> {
                value[0]++;
                window.record(new Change() {
                    @Override
                    public Change apply() {
                        value[0]--;
                        return this;
                    }
                });
            });

            h.chord(Key.B, Key.LEFT_CONTROL);
            int byChord = window.undoDepth();

            openPalette(h);
            h.type("bump");
            h.chord(Key.ENTER);

            assertEquals(2, value[0]);
            assertEquals(2 * byChord, window.undoDepth(),
                    "one entry each way, and the letters typed into the query are none of them");
        }
    }

    @Test
    void aClickOnARowRunsIt() {
        try (Headless h = new Headless()) {
            Fixture f = fixture(h);
            openPalette(h);

            CommandPalette.Entry open = f.palette().matches().get(2);
            Rect r = f.palette().list().rowNode(open).layout().visibleRect();
            h.click(r.centreX(), r.centreY());

            assertEquals(List.of("open"), f.log());
            assertFalse(f.palette().isOpen());
        }
    }

    @Test
    void aClickOutsidePutsItAwayRunningNothing() {
        try (Headless h = new Headless()) {
            Fixture f = fixture(h);
            openPalette(h);

            h.click(5f, 590f);

            assertFalse(f.palette().isOpen());
            assertEquals(List.of(), f.log());
        }
    }

    @Test
    void typingAQueryAndHoveringMoveNothing() {
        try (Headless h = new Headless()) {
            Fixture f = fixture(h);
            openPalette(h);
            Rect panel = f.palette().node().layout().rect();
            Rect query = f.palette().queryNode().layout().rect();
            assertTrue(panel.h() > 0f && query.h() > 0f, "both are laid out: " + panel + ", " + query);

            h.type("open");
            assertEquals(List.of("Open"), labels(f.palette()));
            Rect row = f.palette().list().rowNode(f.palette().matches().getFirst()).layout().visibleRect();
            h.hover(row.centreX(), row.centreY());

            assertEquals(panel, f.palette().node().layout().rect(), "the list is as tall holding one as three");
            assertEquals(query, f.palette().queryNode().layout().rect());
            assertTrue(f.palette().isOpen(), "and the pointer arriving chose nothing");
            assertEquals(List.of(), f.log());
        }
    }

    @Test
    void anActionNarrowedToANodeIsOfferedOnlyWhereItsChordWouldReachIt() {
        try (Headless h = new Headless()) {
            Fixture f = fixture(h);
            TextField other = new TextField(h.gui);
            h.gui.root().append(other.node());
            f.keys().action("editor.indent", "Indent").on(() -> f.log().add("indent"))
                    .within(h.gui, f.editor().node(), ClaimScope.FOCUSED);
            h.frame();

            openPalette(h);
            assertTrue(labels(f.palette()).contains("Indent"), "the editor had the keyboard");
            h.chord(Key.ESCAPE);

            h.gui.focus(other.node());
            h.frame();
            openPalette(h);
            assertFalse(labels(f.palette()).contains("Indent"), "from the other field Tab would not indent");
        }
    }
}
