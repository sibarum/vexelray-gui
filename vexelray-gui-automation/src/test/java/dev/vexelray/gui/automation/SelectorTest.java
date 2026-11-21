package dev.vexelray.gui.automation;

import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.layout.LayoutEnums.Axis;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.layout.TextMeasurer;
import dev.vexelray.gui.core.model.RetainedNode;
import dev.vexelray.gui.core.spi.Seams;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The selector grammar of docs/plans/otter.md §3.2 and its one rule: a target resolves to exactly one node or it is a
 * refusal that says which selector would have picked each candidate. Resolved against a real tree's two published
 * snapshots, which is what the server resolves against.
 */
class SelectorTest {

    private static final TextMeasurer NO_TEXT = new TextMeasurer() {
        @Override
        public float intrinsic(RetainedNode node, Axis axis, float px) {
            return axis == Axis.VERTICAL ? 20f : 40f;
        }

        @Override
        public int offsetAt(String text, float localX, float px) {
            return 0;
        }

        @Override
        public float[] caretAdvances(String text, float px) {
            return new float[(text == null ? 0 : text.length()) + 1];
        }
    };

    /** A tree with an @tree of treeitems, an @list of rows, a Save button and a field, and a "c" in both regions. */
    private static final class Fixture implements AutoCloseable {
        final Gui gui = new Gui(sibarum.atchung.Atchung.create());
        final Node tree;
        final Node list;
        final Node itemC;
        final Node rowC;
        final Node[] rows = new Node[3];
        final Node[] labels = new Node[3];
        final Node save;
        final Node field;

        Fixture() {
            itemC = gui.text("c").role("treeitem");
            tree = gui.column().role("tree").children(gui.text("System Volume Information").role("treeitem"), itemC);
            list = gui.column().role("list").name("Files");
            for (int i = 0; i < rows.length; i++) {
                labels[i] = gui.text("file" + i + ".txt");
                rows[i] = gui.row().role("row").children(labels[i]);
                list.append(rows[i]);
            }
            rowC = gui.text("c");
            list.append(rowC);
            save = gui.row().role("button").children(gui.text("Save"));
            field = gui.text("hello").role("textfield").editable(true);
            gui.root().children(tree, list, save, field);
            gui.landmark("tree", tree);
            gui.landmark("list", list);
            Seams.of(gui).frame(800, 600, NO_TEXT);
            gui.focusable(field, true);
            gui.focus(field);
            Seams.of(gui).frame(800, 600, NO_TEXT);
        }

        Selector.View view() {
            return new Selector.View(gui.semanticSnapshot(), gui.layoutSnapshot());
        }

        long resolve(String s) {
            return Selector.parse(s).resolve(view());
        }

        @Override
        public void close() {
            gui.close();
        }
    }

    @Test
    void aSingleBareTokenKeepsItsLegacyMeaning() {
        Selector point = Selector.parse("120,340");
        assertTrue(point.isPoint() && point.legacy());
        assertArrayEquals(new int[]{120, 340}, point.point());
        assertEquals("tree", Selector.parse("tree").landmark());
        assertEquals("viewport/view.canvas", Selector.parse("viewport/view.canvas").landmark());
        // A role alone is still the landmark of that name: roles are never bare on their own.
        assertEquals("button", Selector.parse("button").landmark());
        assertTrue(Selector.parse("41").legacy());
        assertFalse(Selector.parse("@tree").legacy());
        try (Fixture f = new Fixture()) {
            assertEquals(f.tree.id(), f.resolve("tree"));
            assertEquals(f.tree.id(), f.resolve("@tree"));
            assertEquals(f.save.id(), f.resolve(String.valueOf(f.save.id())));
            assertEquals(f.save.id(), f.resolve("#" + f.save.id()));
        }
    }

    @Test
    void aRoleAndANameInsideALandmarkNameOneNode() {
        try (Fixture f = new Fixture()) {
            assertEquals(f.itemC.id(), f.resolve("treeitem \"c\" in @tree"));
            assertEquals(f.save.id(), f.resolve("button \"Save\""));
            assertEquals(f.save.id(), f.resolve("button ~\"sav\""));
            assertEquals(f.field.id(), f.resolve("textfield [focused]"));
            assertEquals(f.field.id(), f.resolve("[editable]"));
        }
    }

    @Test
    void anExactMatchIsCaseSensitiveAndAContainsMatchIsNot() {
        try (Fixture f = new Fixture()) {
            Selector.Refusal none = assertThrows(Selector.Refusal.class, () -> f.resolve("button \"save\""));
            assertTrue(none.getMessage().startsWith("no node matches button \"save\""), none.getMessage());
            assertEquals(f.save.id(), f.resolve("button ~\"SAVE\""));
        }
    }

    /** The button's word is its label, not a second "Save": the name came from it. */
    @Test
    void aBareLabelCarryingItsAncestorsNameIsNotASecondCandidate() {
        try (Fixture f = new Fixture()) {
            assertEquals(f.save.id(), f.resolve("\"Save\""));
        }
    }

    /** A wrapper with no role is named by what is inside it, and is not a second answer to a name match. */
    @Test
    void aRolelessContainerOfAMatchIsNotASecondCandidate() {
        try (Gui gui = new Gui(sibarum.atchung.Atchung.create())) {
            Node chapter = gui.text("Drag & drop");
            Node rail = gui.column().children(gui.column().children(gui.text("Text"), chapter));
            gui.root().children(rail);
            Seams.of(gui).frame(800, 600, NO_TEXT);
            Selector.View v = new Selector.View(gui.semanticSnapshot(), gui.layoutSnapshot());
            assertEquals(chapter.id(), Selector.parse("~\"drag\"").resolve(v));
        }
    }

    @Test
    void anAmbiguousSelectorListsEachCandidateWithTheSelectorThatPicksIt() {
        try (Fixture f = new Fixture()) {
            Selector.Refusal e = assertThrows(Selector.Refusal.class, () -> f.resolve("\"c\""));
            String m = e.getMessage();
            assertTrue(m.startsWith("2 nodes match \"c\":"), m);
            assertTrue(m.contains("#" + f.itemC.id() + " treeitem \"c\" in @tree"), m);
            assertTrue(m.contains("try: treeitem \"c\" in @tree"), m);
            assertTrue(m.contains("#" + f.rowC.id() + " text \"c\" in @list"), m);
            assertTrue(m.contains("try: \"c\" in @list"), m);
            // Every suggestion resolves, alone, to the node it is beside.
            for (Node n : List.of(f.itemC, f.rowC)) {
                assertEquals(n.id(), f.resolve(Selector.suggest(f.view(), n.id())));
            }
        }
    }

    @Test
    void aPickCountsFromOneInPaintOrder() {
        try (Fixture f = new Fixture()) {
            assertEquals(f.rows[1].id(), f.resolve("row:2 in @list"));
            assertEquals(f.rows[0].id(), f.resolve("row:first in @list"));
            assertEquals(f.rows[2].id(), f.resolve("row:last"));
            assertThrows(Selector.Refusal.class, () -> f.resolve("row:4"));
            Selector.Refusal three = assertThrows(Selector.Refusal.class, () -> f.resolve("row in @list"));
            assertTrue(three.getMessage().startsWith("3 nodes match row in @list:"), three.getMessage());
            assertTrue(three.getMessage().contains("try: row \"file1.txt\" in @list"), three.getMessage());
        }
    }

    @Test
    void aScopeMustBeExactlyOneNode() {
        try (Fixture f = new Fixture()) {
            Selector.Refusal e = assertThrows(Selector.Refusal.class, () -> f.resolve("\"file0.txt\" in row"));
            assertTrue(e.getMessage().startsWith("3 nodes are the scope row"), e.getMessage());
            long label0 = f.labels[0].id();
            assertEquals(label0, f.resolve("\"file0.txt\" in (row \"file0.txt\" in @list)"),
                    "a parenthesised scope is a query of its own");
            long label1 = f.labels[1].id();
            assertEquals(label1, f.resolve("~\"file\" in row:2"), "inside a multi-token selector a bare word is a role");
        }
    }

    @Test
    void aTargetFollowedByArgumentsEndsWhereTheGrammarDoes() {
        List<Selector.Token> t = Selector.tokens("@x 3 -30 0");
        assertEquals(1, Selector.prefix(t, 0).next());
        t = Selector.tokens("treeitem \"a b\" in @tree 0 -3");
        assertEquals(4, Selector.prefix(t, 0).next());
        t = Selector.tokens("save 0 -3");
        assertEquals(1, Selector.prefix(t, 0).next());
        assertEquals("save", Selector.prefix(t, 0).selector().landmark());
    }

    @Test
    void aQuotedNameKeepsItsSpacesAndItsEscapes() {
        List<Selector.Token> t = Selector.tokens("\"say \\\"hi\\\"\" ~\"x\":2 [focused]");
        assertEquals("say \"hi\"", t.get(0).text());
        assertEquals(Selector.TokenKind.CONTAINS, t.get(1).kind());
        assertEquals(Selector.TokenKind.PICK, t.get(2).kind());
        assertEquals(Selector.TokenKind.FILTER, t.get(3).kind());
        assertThrows(Selector.Refusal.class, () -> Selector.parse("\"open"));
        assertThrows(Selector.Refusal.class, () -> Selector.parse("row [shiny]"));
        assertEquals("C:", Selector.tokens("C:").get(0).text(), "a colon with no pick after it is part of the word");
    }
}
