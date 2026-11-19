package dev.vexelray.gui.widget;

import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.layout.Rect;
import dev.vexelray.gui.core.layout.SemanticSnapshot;
import dev.vexelray.gui.core.model.SemanticNode;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A virtualised collection is described by its count and the place of each item that exists
 * (docs/reference/semantic-read-model.md §8), because the rows in the tree are a window and a reader counting them
 * learns the window.
 *
 * <p>Three claims, each a way the description could quietly stop being honest: the count is the list's and not the
 * window's; every realized row's index is its item's position in the list, through a scroll, a sort and an insert;
 * and nothing is published for a row that has no node.
 */
class CollectionSemanticsTest {

    private static final float ROW_REM = 2f;
    private static final float ROW_PX = 32f;

    @Test
    void aHundredThousandItemListPublishesItsCountAndTheWindowItsIndices() {
        try (HeadlessGui h = new HeadlessGui()) {
            List<String> names = names(100_000);
            ListView<String> list = mount(h, names);
            SemanticSnapshot sem = h.gui.semanticSnapshot();

            SemanticNode container = sem.node(list.node().id());
            assertEquals("list", container.role());
            assertEquals(100_000, container.itemCount(), "the list's count, not the thirty rows that exist");

            List<SemanticNode> items = itemsUnder(sem, list.node().id());
            assertEquals(list.realizedRows(), items.size(), "one index per row that exists, and none for the rest");
            assertTrue(items.size() < 20, "the window is still a window: " + items.size());
            assertIndicesAreTheirItems(items, names);
            assertEquals(0, items.getFirst().itemIndex(), "the list starts at the top");
            assertEquals(-1, container.itemIndex(), "the collection is not an item of itself");
        }
    }

    @Test
    void theIndicesFollowAScroll() {
        try (HeadlessGui h = new HeadlessGui()) {
            List<String> names = names(100_000);
            ListView<String> list = mount(h, names);

            scrollBy(h, list, 500 * ROW_PX);

            SemanticSnapshot sem = h.gui.semanticSnapshot();
            List<SemanticNode> items = itemsUnder(sem, list.node().id());
            assertEquals(list.realizedRows(), items.size());
            assertIndicesAreTheirItems(items, names);
            assertTrue(items.getFirst().itemIndex() >= 490,
                    "the window moved, and the indices say where to: " + items.getFirst().itemIndex());
            assertTrue(items.stream().noneMatch(n -> n.itemIndex() == 0), "the top row went with its node");
            assertEquals(100_000, sem.node(list.node().id()).itemCount(), "and a scroll does not change the count");
        }
    }

    @Test
    void theIndicesAndTheCountFollowAnInsert() {
        try (HeadlessGui h = new HeadlessGui()) {
            List<String> names = names(100_000);
            ListView<String> list = mount(h, names);

            List<String> grown = new ArrayList<>(names);
            grown.add(0, "inserted");
            list.items(grown);
            h.frame().frame();

            SemanticSnapshot sem = h.gui.semanticSnapshot();
            assertEquals(100_001, sem.node(list.node().id()).itemCount());
            List<SemanticNode> items = itemsUnder(sem, list.node().id());
            assertIndicesAreTheirItems(items, grown);
            assertEquals("inserted", items.getFirst().text(), "the new row is at the index it was inserted at");
            assertEquals("item00000", items.get(1).text(), "and every row below it moved down one");
            assertEquals(1, items.get(1).itemIndex());
        }
    }

    @Test
    void aShutListSaysItsCountAndHasNoRowsToIndex() {
        try (HeadlessGui h = new HeadlessGui()) {
            List<String> names = names(1_000);
            ListView<String> list = mount(h, names);
            list.showing(false);
            h.frame().frame();

            SemanticSnapshot sem = h.gui.semanticSnapshot();
            assertEquals(1_000, sem.node(list.node().id()).itemCount(), "a list nobody can see still has its items");
            assertTrue(itemsUnder(sem, list.node().id()).isEmpty(), "and publishes no place for a row that is gone");
        }
    }

    @Test
    void anEmptyListSaysSo() {
        try (HeadlessGui h = new HeadlessGui()) {
            ListView<String> list = mount(h, List.of());
            assertEquals(0, h.gui.semanticSnapshot().node(list.node().id()).itemCount(),
                    "none is an answer; an undeclared count is not");
        }
    }

    /** A table's rows are the body's items: the count is on the rowgroup, and a sort renumbers them. */
    @Test
    void aSortedTableIndexesItsRowsInTheOrderShown() {
        try (HeadlessGui h = new HeadlessGui()) {
            List<String> names = names(1_000);
            Table<String> table = new Table<>(h.gui, ROW_REM, List.of(
                    Table.Column.<String>of("Name", Length.grow(1), (g, s) -> g.text(s), Comparator.naturalOrder())));
            table.items(names);
            table.node().width(Length.FILL).height(Length.rem(12));
            h.gui.root().children(table.node());
            h.frame().frame();

            table.sortBy(0, Table.Sort.DESCENDING);
            h.frame().frame();

            List<String> shown = new ArrayList<>(names);
            shown.sort(Comparator.reverseOrder());
            SemanticSnapshot sem = h.gui.semanticSnapshot();
            long body = table.rows().node().id();
            assertEquals("rowgroup", sem.node(body).role());
            assertEquals(1_000, sem.node(body).itemCount(), "the body's count: the rows, not the header");
            assertEquals(-1, sem.node(table.node().id()).itemCount(),
                    "the table declares none, so there is one count and it is not the header's as well");

            List<SemanticNode> rows = itemsUnder(sem, body);
            assertFalse(rows.isEmpty());
            for (SemanticNode row : rows) {
                assertEquals("row", row.role());
                assertEquals(shown.get(row.itemIndex()), row.name(),
                        "row " + row.itemIndex() + " shows the item at that place in the sorted order");
            }
            assertEquals("item00999", rows.getFirst().name(), "descending: the last item is the first row");
        }
    }

    /**
     * A drop-down's options are a list, so its popup says how many there are and which option each row is. Shut, the
     * popup is not in the tree at all, so there is nothing to describe until it opens.
     */
    @Test
    void aSelectsOptionsAreCountedAndPlaced() {
        try (HeadlessGui h = new HeadlessGui()) {
            List<String> options = List.of("Small", "Medium", "Large");
            Select<String> select = new Select<>(h.gui, s -> s, SelectionModel.single());
            select.options(options);
            h.gui.root().children(h.gui.column().width(Length.FILL).height(Length.FILL).children(select.node()));
            h.frame().frame();
            Rect control = select.node().layout().visibleRect();
            h.click(control.centreX(), control.centreY());
            h.frame().frame();
            assertTrue(select.isOpen());

            SemanticSnapshot sem = h.gui.semanticSnapshot();
            SemanticNode listbox = sem.node(select.list().node().id());
            assertEquals("listbox", listbox.role());
            assertEquals(3, listbox.itemCount());
            List<SemanticNode> rows = itemsUnder(sem, select.list().node().id());
            assertIndicesAreTheirItems(rows, options);
            assertTrue(rows.stream().allMatch(n -> n.role().equals("option")));
            select.close();
        }
    }

    /** A tree's rows are not nested at the depth they mean, so each says its level. */
    @Test
    void aTreeRowSaysItsLevel() {
        try (HeadlessGui h = new HeadlessGui()) {
            TreeView<String> tree = Listing.tree(h, new Listing<>() {
                @Override
                public List<String> roots() {
                    return List.of("src");
                }

                @Override
                public String label(String item) {
                    return item;
                }

                @Override
                public boolean hasChildren(String item) {
                    return item.equals("src") || item.equals("main");
                }

                @Override
                public List<String> children(String item) {
                    return item.equals("src") ? List.of("main") : item.equals("main") ? List.of("App.java") : List.of();
                }
            });
            h.gui.root().children(tree.node());
            h.frame();
            tree.expand("src");
            h.frame().frame();
            tree.expand("main");
            h.frame().frame();

            SemanticSnapshot sem = h.gui.semanticSnapshot();
            assertEquals(0, level(sem, "src"));
            assertEquals(1, level(sem, "main"));
            assertEquals(2, level(sem, "App.java"));
            tree.close();
        }
    }

    /** A place written with nothing moving is still published: a description is not geometry. */
    @Test
    void aCountWrittenAloneIsRepublished() {
        try (HeadlessGui h = new HeadlessGui()) {
            Node box = h.gui.box().role("list").itemCount(3);
            h.gui.root().children(box);
            h.frame();
            assertEquals(3, h.gui.semanticSnapshot().node(box.id()).itemCount());

            box.itemCount(4);
            h.frame();
            assertEquals(4, h.gui.semanticSnapshot().node(box.id()).itemCount(), "no box moved, and it still says 4");

            box.itemCount(-1);
            h.frame();
            assertEquals(-1, h.gui.semanticSnapshot().node(box.id()).itemCount(), "and a negative clears it");
        }
    }

    // ------------------------------------------------------------------ helpers

    private static int level(SemanticSnapshot sem, String name) {
        return sem.nodes().values().stream()
                .filter(n -> n.role().equals("treeitem") && n.name().equals(name))
                .findFirst().orElse(SemanticNode.ABSENT).itemLevel();
    }

    /** Every item below {@code id} that declares an index, in index order. */
    private static List<SemanticNode> itemsUnder(SemanticSnapshot sem, long id) {
        List<SemanticNode> out = new ArrayList<>();
        collect(sem, id, out);
        out.sort(Comparator.comparingInt(SemanticNode::itemIndex));
        return out;
    }

    private static void collect(SemanticSnapshot sem, long id, List<SemanticNode> out) {
        SemanticNode n = sem.node(id);
        if (n.itemIndex() >= 0) {
            out.add(n);
        }
        for (long child : n.children()) {
            collect(sem, child, out);
        }
    }

    /** The whole claim, per row: the item at the index it says is the item it shows. And the window has no holes. */
    private static void assertIndicesAreTheirItems(List<SemanticNode> items, List<String> names) {
        assertFalse(items.isEmpty());
        for (int i = 0; i < items.size(); i++) {
            SemanticNode n = items.get(i);
            assertEquals(names.get(n.itemIndex()), n.text(), "index " + n.itemIndex() + " is the item at that place");
            assertEquals(items.getFirst().itemIndex() + i, n.itemIndex(), "the realized range is contiguous");
        }
    }

    private static ListView<String> mount(HeadlessGui h, List<String> names) {
        ListView<String> list = new ListView<>(h.gui, ROW_REM, (g, item) -> g.text(item));
        list.node().height(Length.rem(8));
        h.gui.root().children(list.node());
        list.items(names);
        h.frame().frame();
        return list;
    }

    private static List<String> names(int count) {
        List<String> items = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            items.add(String.format("item%05d", i));
        }
        return items;
    }

    private static void scrollBy(HeadlessGui h, ListView<String> list, float px) {
        Rect box = list.view().layout().rect();
        float x = box.x() + box.w() / 2f;
        float y = box.y() + box.h() / 2f;
        float target = list.view().layout().scrollY() + px;
        for (int i = 0; i < 2_000 && list.view().layout().scrollY() < target - 0.5f; i++) {
            h.wheel(0, -1, x, y);
        }
        h.frame().frame();
    }
}
