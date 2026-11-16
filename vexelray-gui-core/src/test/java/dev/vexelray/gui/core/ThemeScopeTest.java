package dev.vexelray.gui.core;

import dev.vexelray.canvas.Color;
import dev.vexelray.gui.core.layout.LayoutEnums.Axis;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.model.RetainedNode;
import dev.vexelray.gui.core.spi.Seams;
import dev.vexelray.gui.core.style.Density;
import dev.vexelray.gui.core.style.PaintMotion;
import dev.vexelray.gui.core.style.Role;
import dev.vexelray.gui.core.style.Shape;
import dev.vexelray.gui.core.style.Theme;
import dev.vexelray.gui.core.style.Type;
import org.junit.jupiter.api.Test;
import sibarum.atchung.Atchung;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A subtree put in a theme of its own ({@code Node.theme}): its paints are drawn in it and its lengths laid out in it,
 * the rest of the tree keeps the tree's, and a swap of the tree's reaches it through the scope. The case it was built
 * for is VexelRay IDE's retheme (FN-14): a quiet {@code LINE} for the cards quietened the dialogs too, because a role
 * override was global.
 */
class ThemeScopeTest {

    private static float noText(RetainedNode n, Axis axis, float px) {
        return 0f;
    }

    private static RetainedNode frame(Gui gui) {
        return Seams.of(gui).frame(400f, 300f, ThemeScopeTest::noText);
    }

    private static RetainedNode find(RetainedNode n, long id) {
        if (n.id == id) {
            return n;
        }
        for (RetainedNode c : n.children) {
            RetainedNode hit = find(c, id);
            if (hit != null) {
                return hit;
            }
        }
        return null;
    }

    /** A role mapped for the cards reaches the cards, and a dialog beside them still draws the tree's. */
    @Test
    void aRoleMappedInAScopeStaysInIt() {
        try (Gui gui = new Gui(Atchung.create())) {
            Node card = gui.box().width(Length.dp(40)).height(Length.dp(20)).border(Shape.HAIRLINE, Role.LINE);
            Node cards = gui.box().theme(t -> t.map(Role.LINE, Role.FAINT)).children(card);
            Node dialog = gui.box().width(Length.dp(40)).height(Length.dp(20)).border(Shape.HAIRLINE, Role.LINE);
            gui.root().children(cards, dialog);
            RetainedNode root = frame(gui);
            Theme tree = gui.drawnTheme();
            RetainedNode inside = find(root, card.id());
            RetainedNode outside = find(root, dialog.id());
            assertEquals(Theme.DARK.color(Role.FAINT), inside.borderColor(inside.theme(tree)), "the card's edge is quiet");
            assertEquals(Theme.DARK.color(Role.LINE), outside.borderColor(outside.theme(tree)),
                    "and the dialog's is not");
        }
    }

    /** Lengths the theme decides are laid out in the scope's: a corner, a border, a padding, a row, a text size. */
    @Test
    void aScopeLaysOutInItsOwnSteps() {
        Theme roomy = Theme.DARK
                .shape(new Shape(Length.rem(0.3f), Length.rem(1f), Length.rem(0.5f), Length.dp(3f), Length.rem(0.1f)))
                .density(new Density(Length.rem(0.2f), Length.rem(1f), Length.rem(0.5f), Length.dp(6f),
                        Length.rem(0.625f), Length.rem(3f), Length.rem(2f)))
                .type(new Type(Length.rem(0.75f), Length.rem(1.5f)));
        try (Gui gui = new Gui(Atchung.create())) {
            Node a = gui.box().width(Length.dp(60)).height(Density.ROW).corner(Shape.MEDIUM)
                    .border(Shape.HAIRLINE, Role.LINE).padding(Density.MEDIUM).textSize(Type.BODY);
            Node b = gui.box().width(Length.dp(60)).height(Density.ROW).corner(Shape.MEDIUM)
                    .border(Shape.HAIRLINE, Role.LINE).padding(Density.MEDIUM).textSize(Type.BODY);
            gui.root().children(gui.column().theme(t -> roomy).children(a), b);
            RetainedNode root = frame(gui);
            RetainedNode in = find(root, a.id());
            RetainedNode out = find(root, b.id());
            assertEquals(16f, in.cornerPx);
            assertEquals(3f, in.borderPx);
            assertEquals(48f, in.h, "a row is the scope's");
            assertEquals(24f, in.textSizePx);
            assertEquals(6.4f, out.cornerPx, 1e-6f);
            assertEquals(1f, out.borderPx);
            assertEquals(28f, out.h);
            assertEquals(16f, out.textSizePx);
        }
    }

    /**
     * A scope derives from the theme around it, so a swap of the tree's reaches it, still with its own decision on top:
     * the cards keep their quiet line in the light look as in the dark.
     */
    @Test
    void aSwapReachesTheScopeThroughIt() {
        try (Gui gui = new Gui(Atchung.create())) {
            Node card = gui.box().width(Length.dp(40)).height(Length.dp(20)).background(Role.PANEL)
                    .border(Shape.HAIRLINE, Role.LINE);
            gui.root().children(gui.box().theme(t -> t.map(Role.LINE, Role.FAINT)).children(card));
            frame(gui);
            gui.theme(Theme.LIGHT);
            RetainedNode inside = find(frame(gui), card.id());
            Theme now = inside.theme(gui.drawnTheme());
            assertEquals(Theme.LIGHT.color(Role.PANEL), inside.background(now));
            assertEquals(Theme.LIGHT.color(Role.FAINT), inside.borderColor(now));
        }
    }

    /** Scopes nest: each is applied to what the one above it made. */
    @Test
    void scopesNest() {
        try (Gui gui = new Gui(Atchung.create())) {
            Node leaf = gui.box().width(Length.dp(10)).height(Length.dp(10)).background(Role.LINE)
                    .border(Shape.HAIRLINE, Role.EDGE);
            Node inner = gui.box().theme(t -> t.map(Role.EDGE, Role.ACCENT)).children(leaf);
            gui.root().children(gui.box().theme(t -> Theme.LIGHT.map(Role.LINE, Role.FAINT)).children(inner));
            RetainedNode n = find(frame(gui), leaf.id());
            Theme t = n.theme(gui.drawnTheme());
            assertEquals(Theme.LIGHT.color(Role.FAINT), n.background(t), "the outer scope's light look and mapping");
            assertEquals(Theme.LIGHT.color(Role.ACCENT), n.borderColor(t), "and the inner's mapping on top");
        }
    }

    /**
     * Putting a subtree in another theme is a change of look like a swap, and is reported as one, node by node, so a
     * window that fades its colours fades the subtree from one look to the other rather than cutting.
     */
    @Test
    void aScopeChangeIsReportedAsTheColoursItChanges() {
        List<Color[]> told = new ArrayList<>();
        try (Gui gui = new Gui(Atchung.create())) {
            gui.paintMotion(new PaintMotion() {
                @Override
                public void repainted(long node, Channel channel, Color from, Color to) {
                    if (node != PaintMotion.TREE && channel == Channel.BACKGROUND) {
                        told.add(new Color[] {from, to});
                    }
                }

                @Override
                public Color drawn(long node, Channel channel, Color settled) {
                    return settled;
                }

                @Override
                public long draw(Frame frame) {
                    return Frame.NEVER;
                }
            });
            Node panel = gui.box().width(Length.dp(10)).height(Length.dp(10)).background(Role.PANEL);
            Node holder = gui.box().children(panel);
            gui.root().children(holder);
            frame(gui);
            holder.theme(t -> Theme.LIGHT);
            frame(gui);
            assertEquals(1, told.size(), "the panel, from the dark look's colour to the light one's");
            assertEquals(Theme.DARK.color(Role.PANEL), told.get(0)[0]);
            assertEquals(Theme.LIGHT.color(Role.PANEL), told.get(0)[1]);
        }
    }

    /**
     * Finding the theme a node is in allocates nothing once its scope has been derived: asked of every node the
     * renderer draws in every frame, so the frame path keeps the no-allocation rule it has without scopes. Measured
     * over the two themes a frame asks for while a swap fades (the one drawn and the one before), on a three-deep
     * nesting.
     */
    @Test
    void findingTheThemeInForceAllocatesNothing() {
        try (Gui gui = new Gui(Atchung.create())) {
            Node leaf = gui.box().width(Length.dp(10)).height(Length.dp(10));
            Node mid = gui.box().theme(t -> t.map(Role.LINE, Role.FAINT)).children(leaf);
            gui.root().children(gui.box().theme(t -> t.map(Role.EDGE, Role.ACCENT)).children(mid));
            RetainedNode n = find(frame(gui), leaf.id());
            Theme drawn = gui.drawnTheme();
            Theme before = Theme.LIGHT;
            Theme first = n.theme(drawn);
            assertSame(first, n.theme(drawn), "derived once, and kept");
            assertNotEquals(first, n.theme(before));
            long sink = 0;
            for (int i = 0; i < 20_000; i++) {
                sink += System.identityHashCode(n.theme(drawn)) + System.identityHashCode(n.theme(before));
            }
            com.sun.management.ThreadMXBean threads =
                    (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
            long id = Thread.currentThread().threadId();
            long empty = threads.getThreadAllocatedBytes(id);
            empty = threads.getThreadAllocatedBytes(id) - empty;   // what asking costs, to take off
            long start = threads.getThreadAllocatedBytes(id);
            for (int i = 0; i < 100_000; i++) {
                sink += System.identityHashCode(n.theme(drawn)) + System.identityHashCode(n.theme(before));
            }
            long allocated = threads.getThreadAllocatedBytes(id) - start - empty;
            assertTrue(sink != 1);
            // A kilobyte for the bean and the JIT, once; an ask that allocated would do it 200,000 times.
            assertTrue(allocated < 1024L, "200,000 asks allocated " + allocated + " bytes");
        }
    }

    /** A tree with no scope in it pays one map lookup per node for the feature, and no context is made for it. */
    @Test
    void aTreeWithNoScopeMakesNoScopedContext() {
        try (Gui gui = new Gui(Atchung.create())) {
            Node a = gui.box().width(Length.dp(10)).height(Density.ROW).corner(Shape.MEDIUM);
            gui.root().children(a);
            RetainedNode n = find(frame(gui), a.id());
            assertEquals(null, n.innerCtx);
            assertSame(gui.drawnTheme(), n.layoutCtx.theme(), "laid out in the tree's own theme");
        }
    }
}
