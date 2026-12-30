package dev.vexelray.gui.widget;

import dev.vexelray.gui.core.layout.Length;
import org.junit.jupiter.api.Test;
import sibarum.tactroller.api.Key;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A breadcrumb is a projection of the chain it is handed: it reaches every ancestor and never the current place. */
class BreadcrumbTest {

    @Test
    void withoutTheEllipsisTheHiddenAncestorsAreDropped() {
        try (HeadlessGui h = new HeadlessGui()) {
            Breadcrumb<String> crumbs = new Breadcrumb<String>(h.gui, s -> s).maxSegments(3).ellipsis(false);
            h.gui.root().children(crumbs.node());
            crumbs.path(List.of("a", "b", "c", "d", "e"));
            h.frame();

            assertEquals(null, crumbs.overflow(), "no ellipsis");
            assertEquals(2, crumbs.ancestors().size(), "c and d, then the current place, e");
        }
    }

    /** Short of room, the furthest name is cut first and the current place last, and it is never pushed out of view. */
    @Test
    void aNarrowBarCutsTheFurthestNameFirstAndKeepsTheCurrentPlace() {
        try (HeadlessGui h = new HeadlessGui()) {
            Breadcrumb<String> crumbs = new Breadcrumb<String>(h.gui, s -> s);
            h.gui.root().children(h.gui.row().width(Length.FILL).children(crumbs.node()));
            crumbs.node().width(Length.dp(2000));
            crumbs.path(List.of("a-long-grandparent", "a-long-parent", "current-project"));
            h.frame();
            float grandparent = width(crumbs.ancestors().get(0).node());
            float parent = width(crumbs.ancestors().get(1).node());
            float current = width(crumbs.current());
            float all = right(crumbs.current()) - crumbs.node().layout().rect().x();

            crumbs.node().width(Length.dp(all - 20f));
            h.frame();
            assertEquals(grandparent - 20f, width(crumbs.ancestors().get(0).node()), 0.5f, "the furthest gives it all");
            assertEquals(parent, width(crumbs.ancestors().get(1).node()), 0.5f);
            assertEquals(current, width(crumbs.current()), 0.5f);

            crumbs.node().width(Length.dp(all - (grandparent - 48f) - 10f));   // 48: the 3rem an ancestor keeps
            h.frame();
            assertEquals(48f, width(crumbs.ancestors().get(0).node()), 0.5f, "a few letters stay");
            assertEquals(parent - 10f, width(crumbs.ancestors().get(1).node()), 0.5f, "then the next");
            assertEquals(current, width(crumbs.current()), 0.5f, "the current place is whole");
            assertEquals(right(crumbs.node()), right(crumbs.current()), 0.5f, "and in view");
        }
    }

    private static float width(dev.vexelray.gui.core.Node node) {
        return node.layout().rect().w();
    }

    private static float right(dev.vexelray.gui.core.Node node) {
        return node.layout().rect().x() + width(node);
    }

    /** The current place is a button where the owner says a press there means something, and is still the current place. */
    @Test
    void theCurrentPlaceIsPressedWhereItIsAskedToBe() {
        try (HeadlessGui h = new HeadlessGui()) {
            List<String> went = new ArrayList<>();
            Breadcrumb<String> crumbs = new Breadcrumb<String>(h.gui, s -> s).currentPressable(true);
            h.gui.mailbox(Breadcrumb.NAVIGATED, crumbs.address(), n -> went.add((String) n.item()));
            h.gui.root().children(crumbs.node());
            crumbs.path(List.of("Users", "james"));
            h.frame();

            assertEquals(1, crumbs.ancestors().size(), "it is not one of the ancestors");
            h.focus(crumbs.current());
            h.tap(Key.ENTER);
            assertEquals(List.of("james"), went);

            crumbs.currentPressable(false);
            h.frame();
            var r = crumbs.current().layout().rect();
            h.click(r.x() + r.w() / 2f, r.y() + r.h() / 2f);
            h.frame();
            assertEquals(List.of("james"), went, "plain text again");
        }
    }

    /** Every segment, the current place's too, offers the bar's actions about its own item, but those it hides. */
    @Test
    void eachSegmentsMenuIsAboutItsItem() {
        try (HeadlessGui h = new HeadlessGui()) {
            List<Breadcrumb.Chosen> chosen = new ArrayList<>();
            Breadcrumb<String> crumbs = new Breadcrumb<String>(h.gui, s -> s)
                    .action(MenuAction.of("copy", "Copy"))
                    .action(MenuAction.of("up", "Up"))
                    .hides(s -> s.equals("Users") ? java.util.Set.of("up") : java.util.Set.of());
            h.gui.mailbox(Breadcrumb.CHOSEN, crumbs.address(), chosen::add);
            h.gui.root().children(crumbs.node());
            crumbs.path(List.of("This PC", "Users", "james"));
            h.frame();

            ContextMenu menu = rightClick(h, crumbs.ancestors().get(1).node());
            assertEquals(List.of("Copy"), menu.items().stream().map(dev.vexelray.gui.core.input.MenuItem::label).toList(),
                    "Users hides Up");
            menu.items().get(0).action().run();
            h.frame();
            assertEquals(List.of(new Breadcrumb.Chosen(crumbs.address(), "copy", "Users")), chosen);

            menu = rightClick(h, crumbs.current());
            assertEquals(List.of("Copy", "Up"),
                    menu.items().stream().map(dev.vexelray.gui.core.input.MenuItem::label).toList(),
                    "the current place has a menu too");
        }
    }

    private static ContextMenu rightClick(HeadlessGui h, dev.vexelray.gui.core.Node node) {
        var r = node.layout().rect();
        h.rightClick(r.x() + r.w() / 2f, r.y() + r.h() / 2f);
        h.frame();
        return (ContextMenu) dev.vexelray.gui.core.spi.Seams.of(h.gui).menus();
    }

    @Test
    void everyAncestorIsReachableAndTheCurrentPlaceIsNot() {
        try (HeadlessGui h = new HeadlessGui()) {
            List<String> went = new ArrayList<>();
            Breadcrumb<String> crumbs = new Breadcrumb<String>(h.gui, s -> s);
            h.gui.mailbox(Breadcrumb.NAVIGATED, crumbs.address(), n -> went.add((String) n.item()));
            h.gui.root().children(crumbs.node());
            crumbs.path(List.of("This PC", "Users", "james", "Downloads"));
            h.frame();

            assertEquals(3, crumbs.ancestors().size(), "three ancestors and a current place");
            h.focus(crumbs.ancestors().get(1).node());
            h.tap(Key.ENTER);
            assertEquals(List.of("Users"), went);
        }
    }

    @Test
    void aLongPathCollapsesFromTheLeftAndTheEllipsisGoesToTheNearestHiddenAncestor() {
        try (HeadlessGui h = new HeadlessGui()) {
            List<String> went = new ArrayList<>();
            Breadcrumb<String> crumbs = new Breadcrumb<String>(h.gui, s -> s).maxSegments(3);
            h.gui.mailbox(Breadcrumb.NAVIGATED, crumbs.address(), n -> went.add((String) n.item()));
            h.gui.root().children(crumbs.node());
            crumbs.path(List.of("a", "b", "c", "d", "e"));
            h.frame();

            assertEquals(2, crumbs.ancestors().size(), "an ellipsis and two ancestors, then the current place");
            assertNotNull(crumbs.overflow(), "the ellipsis stands in for what is hidden");
            h.focus(crumbs.overflow().node());
            h.tap(Key.ENTER);
            assertEquals(List.of("b"), went, "the ellipsis stands for a and b, and goes to the nearer");
        }
    }

    /**
     * A breadcrumb built and laid out, then hidden in the very next frame, fades out like anything else. Its chevrons
     * are {@code IconView}s, which draw their icon once layout has given them a size, so that first drawing lands in the
     * drain after the one that built them: in the hide's. It is the icon finishing its own build, not a change of shape,
     * and does not make the panel go at once (Vexplore's top bar, as Two Folders opened just after a folder was listed).
     */
    @Test
    void aPathHiddenTheFrameAfterItWasBuiltStillFades() {
        try (HeadlessGui h = new HeadlessGui()) {
            h.gui.exitMotion(new dev.vexelray.gui.core.layout.ExitMotion() {
                @Override
                public boolean leave(dev.vexelray.gui.core.model.RetainedNode node) {
                    return true;   // takes everything, and never lets go
                }

                @Override
                public float presence(dev.vexelray.gui.core.model.RetainedNode node) {
                    return 1f;
                }

                @Override
                public void left(dev.vexelray.gui.core.model.RetainedNode node) {
                }
            });
            Breadcrumb<String> crumbs = new Breadcrumb<String>(h.gui, s -> s);
            dev.vexelray.gui.core.Node pill = h.gui.row().children(crumbs.node());
            h.gui.root().children(h.gui.column().children(pill));
            h.frame();

            crumbs.path(List.of("This PC", "Users", "james", "Downloads"));
            h.frame();
            pill.visible(false);
            h.frame();
            assertTrue(h.retained(pill).leaving, "fading out as it was drawn, not gone at once");
        }
    }

    @Test
    void aNewPathReplacesTheOldOneCompletely() {
        try (HeadlessGui h = new HeadlessGui()) {
            Breadcrumb<String> crumbs = new Breadcrumb<String>(h.gui, s -> s);
            h.gui.root().children(crumbs.node());
            crumbs.path(List.of("a", "b", "c"));
            crumbs.path(List.of("x", "y"));
            h.frame();
            assertEquals(1, crumbs.ancestors().size());
            assertEquals(List.of("x", "y"), crumbs.path());
        }
    }
}
