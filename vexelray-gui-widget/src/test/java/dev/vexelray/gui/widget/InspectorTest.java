package dev.vexelray.gui.widget;

import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.model.RetainedNode;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.DoubleConsumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The declarative panel and the three editors under it, checked on the properties that are actually load-bearing:
 * that a section is a heading drawn once rather than a sort key, that a row shows what it is told and announces
 * only what the user does, that folding and disabling <b>hide</b> rather than remove, and that the number field does not
 * validate what is still being typed.
 *
 * <p>Nothing here asserts a colour or a pixel. The look comes from the theme and is guarded elsewhere
 * ({@code PaletteGuardTest}); what an inspector owes its caller is the structure, and the structure is what a
 * second view of the same schema would read.
 */
class InspectorTest {

    /** Every text string in the tree, in tree order — the panel's structure as a reader would meet it. */
    private static List<String> texts(RetainedNode n) {
        List<String> out = new ArrayList<>();
        collect(n, out);
        return out;
    }

    private static void collect(RetainedNode n, List<String> out) {
        String s = n.textString();
        if (s != null && !s.isEmpty()) {
            out.add(s);
        }
        for (RetainedNode c : n.children) {
            collect(c, out);
        }
    }

    /** Whether {@code handle} is present and visible in the laid-out tree. */
    private static boolean showing(HeadlessGui h, Node handle) {
        RetainedNode r = h.retained(handle);
        return r != null && r.visible();
    }

    /** Every text node in the tree, paired with the height it was laid out at. */
    private static void heights(RetainedNode n, List<String> zero) {
        String s = n.textString();
        if (s != null && !s.isEmpty() && n.visible() && n.h <= 0f) {
            zero.add(s);
        }
        for (RetainedNode c : n.children) {
            heights(c, zero);
        }
    }

    /**
     * A visible label has a height, which sounds too obvious to assert and is the exact bug that shipped.
     *
     * <p>The cause was a node's kind being stored separately from its text, so the two could disagree: a box
     * given a text property laid out at {@code 179x0} and drew nothing, while the semantic snapshot still
     * announced the string. Every label in this panel was built that way, and the whole inspector came up as
     * furniture with no words on it while the suite stayed green — the other tests here assert the
     * <em>structure</em>, and the structure was right.
     *
     * <p>Kind is now derived from the text prop ({@code RetainedNode.hasText}), so that disagreement no longer
     * has anywhere to live — see {@link #aBoxGivenTextIsATextNode}, which is the real guarantee. This test stays
     * because it pins the <em>geometric</em> property directly, which is what a reader actually cares about, and
     * it would catch a future cause that is not this one.
     */
    @Test
    void everyVisibleLabelHasAHeight() {
        try (HeadlessGui h = new HeadlessGui()) {
            Inspector inspector = new Inspector(h.gui);
            inspector.add(
                    Property.range("opacity", "Look", "Opacity", 0, 100, 1),
                    Property.number("width", "Look", "Width", 1, 0, 9),
                    Property.flag("wireframe", "Look", "Wireframe"),
                    Property.choice("material", "Look", "Material", List.of(
                            new Property.Option<>("Solid", "solid"),
                            new Property.Option<>("SSS", "sss"))));
            Inspector.Card card = inspector.card("line", "Line", "3").open(true);
            card.add(Property.flag("drop", "", "Drop lines"));
            tell(h, inspector,
                    Map.of("opacity", 2.0, "width", 2.0, "wireframe", true, "material", "solid", "line", true));
            h.gui.root().children(inspector.node());
            h.frame();

            List<String> flat = new ArrayList<>();
            heights(h.retained(inspector.node()), flat);
            assertEquals(List.of(), flat,
                    "these labels laid out with no height, so they are in the tree and not on the screen. "
                            + "Build a label with gui.text(s), not gui.box().text(s) — a BOX with a text "
                            + "property set is still a box, and sizes like one.");
        }
    }

    /**
     * A label is not squeezed to a vertical smear by the control beside it.
     *
     * <p>The row is label / control / value, and the label is the flexible one — so when the control is wide (a
     * three-option segment) and the panel is narrow, the label is what gives, down to one character per line. A
     * label taller than it is wide has stopped being a label. The fix was typographic, not geometric: the panel
     * sets its own type scale rather than inheriting body size, so the three fit.
     */
    @Test
    void aLabelIsNotCrushedByTheControlBesideIt() {
        try (HeadlessGui h = new HeadlessGui()) {
            Inspector inspector = new Inspector(h.gui);
            inspector.add(Property.choice("material", "", "Material", List.of(
                    new Property.Option<>("Solid", "solid"),
                    new Property.Option<>("Additive", "additive"),
                    new Property.Option<>("SSS", "sss"))));
            // The width the plot workspace gives it, so this is the real constraint and not a generous one.
            inspector.node().width(Length.dp(284));
            h.gui.root().children(inspector.node());
            h.frame();

            RetainedNode label = null;
            for (RetainedNode n : allOf(h.retained(inspector.node()))) {
                if ("Material".equals(n.textString())) {
                    label = n;
                }
            }
            assertNotNull(label, "the label is in the tree");
            assertTrue(label.w > label.h,
                    "the label is wider than it is tall — it got " + label.w + "x" + label.h
                            + ", which means the segment beside it took the row and the text wrapped per "
                            + "character");
        }
    }

    /**
     * The bug class, closed at the root: a box given text <b>is</b> a text node, and lays out and draws as one.
     *
     * <p>This is the property that makes "the label is in the tree and not on the screen" unreachable rather
     * than merely detected. There is no kind to contradict — {@code gui.text(s)} and {@code gui.box().text(s)}
     * produce the same node, because kind is a reading of the text prop and not a second fact stored beside it.
     *
     * <p>The empty case is asserted too, and is the reason the test is presence and not emptiness: a label whose
     * string has not arrived yet — a value column waiting for a number — has to hold its line's height, or every
     * row jumps when its value lands.
     */
    @Test
    void aBoxGivenTextIsATextNode() {
        try (HeadlessGui h = new HeadlessGui()) {
            Node viaBox = h.gui.box().text("HELLO").width(Length.dp(200));
            Node viaText = h.gui.text("HELLO").width(Length.dp(200));
            Node empty = h.gui.text("").width(Length.dp(200));
            Node bare = h.gui.box().width(Length.dp(200));
            h.gui.root().children(viaBox, viaText, empty, bare);
            h.frame();

            RetainedNode b = h.retained(viaBox);
            RetainedNode t = h.retained(viaText);
            assertEquals(t.kind(), b.kind(), "the two spellings produce the same kind of node");
            assertEquals(t.h, b.h, 0.01f, "and the same height");
            assertTrue(b.h > 0f, "which is a real one");
            assertNotNull(b.textMetrics, "a box with text gets text metrics, so the renderer draws it");

            assertTrue(h.retained(empty).h > 0f,
                    "an empty label still holds its line, so a row does not jump when its value arrives");
            assertEquals(0f, h.retained(bare).h, 0.01f, "a box that was never given text is still a box");
        }
    }

    private static List<RetainedNode> allOf(RetainedNode n) {
        List<RetainedNode> out = new ArrayList<>();
        gather(n, out);
        return out;
    }

    private static void gather(RetainedNode n, List<RetainedNode> out) {
        out.add(n);
        for (RetainedNode c : n.children) {
            gather(c, out);
        }
    }

    @Test
    void aRailPanelHeadingHasAHeightToo() {
        try (HeadlessGui h = new HeadlessGui()) {
            Rail rail = new Rail(h.gui).item("layers", h.gui.text("L"), "Layers");
            pages(h, rail, Map.of("layers", into -> into.append(h.gui.text("rows"))));
            h.gui.root().children(rail.node(), rail.panel());
            rail.select("layers").hint("5");
            h.frame();

            List<String> flat = new ArrayList<>();
            heights(h.retained(rail.panel()), flat);
            assertEquals(List.of(), flat, "the panel's title, hint and close mark must all have a height");
        }
    }

    // ---------------------------------------------------------------- sections

    @Test
    void aSectionHeadingIsDrawnOnceAndRowsKeepTheirDeclaredOrder() {
        try (HeadlessGui h = new HeadlessGui()) {
            Inspector inspector = new Inspector(h.gui);
            inspector.add(
                    Property.number("alpha", "Look", "Alpha", 1, 0, 9),
                    Property.number("beta", "Look", "Beta", 1, 0, 9),
                    Property.number("gamma", "Sampling", "Gamma", 1, 0, 9));
            tell(h, inspector, Map.of("alpha", 1.0, "beta", 2.0, "gamma", 3.0));
            h.gui.root().children(inspector.node());
            h.frame();

            List<String> seen = texts(h.retained(inspector.node()));
            // The heading appears once, before the first row of its section, and the rows follow in the order
            // they were declared -- not alphabetically, and not with Sampling hoisted above Look.
            assertEquals(List.of("LOOK", "Alpha", "1", "Beta", "2", "SAMPLING", "Gamma", "3"), seen);
        }
    }

    @Test
    void anUngroupedRowGetsNoHeading() {
        try (HeadlessGui h = new HeadlessGui()) {
            Inspector inspector = new Inspector(h.gui);
            inspector.add(Property.number("loose", "", "Loose", 1, 0, 9));
            tell(h, inspector, Map.of("loose", 7.0));
            h.gui.root().children(inspector.node());
            h.frame();

            assertEquals(List.of("Loose", "7"), texts(h.retained(inspector.node())));
        }
    }

    // ---------------------------------------------------------------- told values, announced edits

    /** Tell {@code inspector} {@code values}, as the application's logic would: they land in the next frame. */
    private static void tell(HeadlessGui h, Inspector inspector, Map<String, Object> values) {
        h.bus.publish(Inspector.VALUES, new Inspector.Values(inspector.address(), values));
    }

    /** Every edit {@code inspector} announces, in order. */
    private static List<Inspector.Edited> edits(HeadlessGui h, Inspector inspector) {
        List<Inspector.Edited> heard = new ArrayList<>();
        h.bus.subscribe(Inspector.EDITED, e -> {
            if (e.inspector().equals(inspector.address())) {
                heard.add(e);
            }
        });
        return heard;
    }

    /**
     * The model is the application's, so the panel shows what it is told and reports nothing for it. Were a told
     * value reported as an edit, the application would write it to the model, the model would tell the panel again,
     * and the two would chase each other without bound, whatever the values were.
     */
    @Test
    void aToldValueIsShownAndAnnouncesNothing() {
        try (HeadlessGui h = new HeadlessGui()) {
            Inspector inspector = new Inspector(h.gui);
            List<Inspector.Edited> edits = edits(h, inspector);
            inspector.add(
                    Property.flag("wireframe", "", "Wireframe"),
                    Property.choice("material", "", "Material",
                            List.of(new Property.Option<>("Solid", "solid"), new Property.Option<>("SSS", "sss"))),
                    Property.range("scale", "", "Scale", 0, 1, 0.01),
                    Property.number("count", "", "Count", 1, 0, 10));
            h.gui.root().children(inspector.node());
            h.frame();

            tell(h, inspector, Map.of("wireframe", true, "material", "sss", "scale", 0.75, "count", 7.0));
            h.frame();

            assertEquals(List.of(), edits, "a told value was announced as the user's edit");
            List<String> seen = texts(h.retained(inspector.node()));
            assertTrue(seen.contains("0.75"), "the range shows what it was told: " + seen);
            assertTrue(seen.contains("7"), "and so does the number: " + seen);
        }
    }

    /** What the user does leaves as a message naming the row, and the panel keeps nothing of the model's. */
    @Test
    void anEditIsAnnouncedByTheRowsId() {
        try (HeadlessGui h = new HeadlessGui()) {
            Inspector inspector = new Inspector(h.gui).name("settings");
            List<Inspector.Edited> edits = edits(h, inspector);
            inspector.add(Property.flag("wireframe", "", "Wireframe"));
            h.gui.root().children(inspector.node());
            h.frame();

            RetainedNode track = null;
            for (RetainedNode n : allOf(h.retained(inspector.node()))) {
                if ("switch".equals(n.role())) {
                    track = n;
                }
            }
            assertNotNull(track);
            h.click(track.x + track.w / 2f, track.y + track.h / 2f);
            h.frame();

            assertEquals(List.of(new Inspector.Edited(h.gui.address("settings"), "wireframe", true)), edits);
        }
    }

    /** Values and rows may arrive in either order: a row added after its value was told is built showing it. */
    @Test
    void aValueToldBeforeItsRowIsShownWhenTheRowIsBuilt() {
        try (HeadlessGui h = new HeadlessGui()) {
            Inspector inspector = new Inspector(h.gui);
            h.gui.root().children(inspector.node());
            tell(h, inspector, Map.of("count", 5.0));
            h.frame();

            inspector.add(Property.number("count", "", "Count", 1, 0, 10));
            h.frame();

            assertEquals(List.of("Count", "5"), texts(h.retained(inspector.node())));
        }
    }

    /** An id is what edits and values name a row by, so it means one row, cards included. */
    @Test
    void anIdIsOneRow() {
        try (HeadlessGui h = new HeadlessGui()) {
            Inspector inspector = new Inspector(h.gui);
            inspector.add(Property.flag("visible", "", "Visible"));
            org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                    () -> inspector.add(Property.flag("visible", "", "Shown")));
            org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                    () -> inspector.card("visible", "Layer", ""));
        }
    }

    @Test
    void aSegmentShownAValueItDoesNotHaveReportsNothing() {
        try (HeadlessGui h = new HeadlessGui()) {
            List<String> chosen = new ArrayList<>();
            Segment<String> seg = new Segment<String>(h.gui).onChange(chosen::add);
            h.gui.root().children(seg.node());
            h.frame();

            // No options at all: there is nothing to select, so nothing may be reported. Asking whether the
            // selection *landed* cannot answer this -- with no options the selection is null, and so is the
            // value, and "unchanged" reads as "taken". The question is whether the option exists.
            seg.select(null);
            assertEquals(List.of(), chosen, "an empty segment reported a selection it does not have");
            assertNull(seg.selected());

            seg.option("Solid", "solid").option("SSS", "sss");
            seg.show("sss");
            assertEquals("sss", seg.selected(), "show moves the selection");
            assertEquals(List.of(), chosen, "but show is a sync, and a sync is not an edit");

            seg.select("solid");
            assertEquals(List.of("solid"), chosen, "select still reports, because that one is an edit");
        }
    }

    // ---------------------------------------------------------------- cards

    @Test
    void aFoldedCardHidesItsRowsAndDoesNotRemoveThem() {
        try (HeadlessGui h = new HeadlessGui()) {
            Inspector inspector = new Inspector(h.gui);
            Inspector.Card card = inspector.card("line", "Line", "3");
            card.add(Property.number("width", "", "Width", 1, 0, 9));
            tell(h, inspector, Map.of("line", true, "width", 2.0));
            h.gui.root().children(inspector.node());
            h.frame();

            assertFalse(card.open(), "a card starts folded shut");
            card.open(true);
            h.frame();
            assertTrue(texts(h.retained(inspector.node())).contains("Width"));

            card.open(false);
            h.frame();
            // Hidden, not removed: the node is still in the tree, so its registrations are still live and opening
            // the card hands back the control that was there -- not a fresh one that cannot take a keystroke.
            RetainedNode root = h.retained(inspector.node());
            assertNotNull(root);
            card.open(true);
            h.frame();
            assertTrue(texts(h.retained(inspector.node())).contains("Width"),
                    "reopening shows the same rows, so nothing was dropped while folded");
        }
    }

    @Test
    void switchingACardOffDimsItRatherThanEmptyingIt() {
        try (HeadlessGui h = new HeadlessGui()) {
            Inspector inspector = new Inspector(h.gui);
            Inspector.Card card = inspector.card("line", "Line", "").open(true);
            card.add(Property.number("width", "", "Width", 1, 0, 9));
            tell(h, inspector, Map.of("line", true, "width", 2.0));
            h.gui.root().children(inspector.node());
            h.frame();

            tell(h, inspector, Map.of("line", false));
            h.frame();
            // Still readable, so it is clear what turning it back on would do.
            assertTrue(texts(h.retained(inspector.node())).contains("Width"));
        }
    }

    /**
     * A card hands out its heading, and takes an application's control into it: after the badge, before the caret,
     * in the order added, and a click on it does not fold the card (loudness.md D5).
     */
    @Test
    void aHeaderControlSitsBeforeTheCaretAndDoesNotFoldTheCard() {
        try (HeadlessGui h = new HeadlessGui()) {
            Inspector inspector = new Inspector(h.gui);
            AtomicInteger pressed = new AtomicInteger();
            Node reset = h.gui.text("reset");
            Node lock = h.gui.text("lock");
            dev.vexelray.gui.core.spi.Seams.of(h.gui).onClick(reset, pressed::incrementAndGet);
            Inspector.Card card = inspector.card("line", "Line", "3").headerControl(reset).headerControl(lock);
            h.gui.root().children(inspector.node());
            h.frame();

            RetainedNode head = h.retained(card.head());
            assertEquals("inspector-card-head", head.role());
            List<Long> order = head.children.stream().map(c -> c.id).toList();
            assertEquals(List.of(reset.id(), lock.id()), order.subList(3, 5),
                    "the controls follow the switch, the title and the badge, in the order added");
            assertEquals(5, order.size() - 1, "and the caret is still last");

            dev.vexelray.gui.core.layout.Rect r = reset.layout().rect();
            h.click(r.x() + r.w() / 2, r.y() + r.h() / 2);
            h.frame();
            assertEquals(1, pressed.get(), "the control hears its own click");
            assertFalse(card.open(), "and the card does not fold under it");
        }
    }

    /** The card's caret and switch show no words; each is called by the card's title (the widget checklist). */
    @Test
    void aCardsCaretAndSwitchAreCalledByItsTitle() {
        try (HeadlessGui h = new HeadlessGui()) {
            Inspector inspector = new Inspector(h.gui);
            Inspector.Card card = inspector.card("line", "Line", "3");
            h.gui.root().children(inspector.node());
            h.frame();

            RetainedNode head = h.retained(card.head());
            RetainedNode toggle = head.children.get(0);
            RetainedNode caret = head.children.get(head.children.size() - 1);
            assertEquals("Line", h.gui.semanticSnapshot().node(toggle.id).name());
            assertEquals("Line", h.gui.semanticSnapshot().node(caret.id).name());
        }
    }

    /** The rail hands out the third surface it composes, the tile, which an application styles in place. */
    @Test
    void aRailHandsOutEachTile() {
        try (HeadlessGui h = new HeadlessGui()) {
            Rail rail = new Rail(h.gui).item("layers", h.gui.text("L"), "Layers").item("colour", h.gui.text("C"), "Colour");
            h.gui.root().children(rail.node(), rail.panel());
            h.gui.landmark("colour-tile", rail.tile("colour"));
            h.frame();

            RetainedNode tile = h.retained(rail.tile("colour"));
            assertEquals("rail-item", tile.role());
            assertEquals("Colour", h.gui.semanticSnapshot().node(tile.id).name());
            assertEquals(tile.id, h.gui.landmarkNode("colour-tile").orElseThrow().id(), "and an application can mark it");
            org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> rail.tile("nope"));
        }
    }

    // ---------------------------------------------------------------- Toggle

    @Test
    void aToggleFlipsOnClickAndReportsIt() {
        try (HeadlessGui h = new HeadlessGui()) {
            AtomicInteger fired = new AtomicInteger();
            Toggle t = new Toggle(h.gui, false).onChange(v -> fired.incrementAndGet());
            h.gui.root().children(t.node());
            h.frame();

            dev.vexelray.gui.core.layout.Rect r = t.node().layout().rect();
            h.click(r.x() + r.w() / 2, r.y() + r.h() / 2);
            h.frame();

            assertTrue(t.on());
            assertEquals(1, fired.get());
        }
    }

    /**
     * A ramp that keeps every consumer that asked it for time, so a test can step them all — one panel hands the
     * same ramp to every switch it built, and a stepper that only remembered the last would drive one knob.
     */
    private static final class Shared implements Ramp {
        final List<DoubleConsumer> progress = new ArrayList<>();
        final List<Runnable> done = new ArrayList<>();

        @Override
        public void run(DoubleConsumer p, Runnable d) {
            progress.add(p);
            done.add(d);
        }

        void to(double t) {
            for (DoubleConsumer p : progress) {
                p.accept(t);
            }
        }

        void finish() {
            for (Runnable d : done) {
                d.run();
            }
        }
    }

    /**
     * Where a switch's knob is across its track, 0 to 1, read from the two spacers that place it — which is the
     * only honest way to ask, because that ratio <em>is</em> the mechanism (see {@link Toggle}).
     */
    private static float knobAt(HeadlessGui h, Node track) {
        RetainedNode t = h.retained(track);
        float before = t.children.get(0).w;
        float after = t.children.get(2).w;
        return before + after <= 0f ? 0f : before / (before + after);
    }

    @Test
    void aKnobGivenTimeTravelsAcrossItsTrackInsteadOfJumping() {
        try (HeadlessGui h = new HeadlessGui()) {
            Shared ramp = new Shared();
            Toggle t = new Toggle(h.gui, false).transition(TestClocks.drive(h, ramp));
            h.gui.root().children(t.node());
            h.frame();
            assertEquals(0f, knobAt(h, t.node()), 0.03f);

            t.on(true);
            h.frame();
            assertTrue(t.on(), "the state is not what is being animated -- it changed at the click");
            assertEquals(0f, knobAt(h, t.node()), 0.03f, "while the knob has not left yet: a ramp starts at 0");

            ramp.to(0.5);
            h.frame();
            assertEquals(0.5f, knobAt(h, t.node()), 0.03f);

            ramp.to(1.0);
            ramp.finish();
            h.frame();
            assertEquals(1f, knobAt(h, t.node()), 0.03f);
        }
    }

    /**
     * A duration is a window in which the user can act again, and a switch is the control most likely to be
     * clicked twice: a knob caught mid-track reverses <b>from where it is</b>, and the flip it superseded must
     * not be able to finish and put the knob at the end the switch is no longer at. That last one is a wrong
     * reading rather than a wrong animation, which is what makes it worth a generation and not just a comment.
     */
    @Test
    void aSecondFlipReversesFromTheKnobAndDropsTheFlipItSuperseded() {
        try (HeadlessGui h = new HeadlessGui()) {
            Shared first = new Shared();
            Toggle t = new Toggle(h.gui, false).transition(TestClocks.drive(h, first));
            h.gui.root().children(t.node());
            h.frame();

            t.on(true);
            first.to(0.4);
            h.frame();
            assertEquals(0.4f, knobAt(h, t.node()), 0.03f);

            Shared second = new Shared();
            t.transition(TestClocks.drive(h, second));
            t.on(false);            // flipped back with the knob 40% of the way across
            second.to(0.0);
            h.frame();
            assertEquals(0.4f, knobAt(h, t.node()), 0.03f, "it reverses from there, not from the far end");

            second.to(0.5);
            h.frame();
            assertEquals(0.2f, knobAt(h, t.node()), 0.03f, "so half of the way back is a fifth of the track");

            first.to(1.0);
            first.finish();         // the flip that lost, reporting in from a loop that cannot be recalled
            h.frame();
            assertEquals(0.2f, knobAt(h, t.node()), 0.03f, "and it cannot move the knob");
            assertFalse(t.on());

            second.to(1.0);
            second.finish();
            h.frame();
            assertEquals(0f, knobAt(h, t.node()), 0.03f);
        }
    }

    /**
     * The panel builds its own switches — a card head's is the card's, a {@link Property#flag} row's is the
     * property's — so before {@link Inspector#motion} there was no reach into any of them, and the knob motion
     * {@code Toggle} has always had was unreachable from a panel without replacing the widget.
     *
     * <p>Both are covered by one call, and the row here is declared <em>after</em> it, which is the case that
     * needs the ramp remembered rather than merely forwarded.
     */
    @Test
    void aPanelsMotionReachesTheSwitchesItBuiltItself() {
        try (HeadlessGui h = new HeadlessGui()) {
            Shared ramp = new Shared();
            Inspector ins = new Inspector(h.gui);
            List<Inspector.Edited> edits = edits(h, ins);
            ins.card("layer", "Layer", "");
            ins.motion(TestClocks.drive(h, ramp));
            ins.add(Property.flag("visible", "", "Visible"));
            h.gui.root().children(ins.node());
            h.frame();

            List<RetainedNode> tracks = new ArrayList<>();
            for (RetainedNode n : allOf(h.retained(ins.node()))) {
                if ("switch".equals(n.role())) {
                    tracks.add(n);
                }
            }
            assertEquals(2, tracks.size(), "the card head's switch and the flag row's");
            for (RetainedNode track : tracks) {
                h.click(track.x + track.w / 2f, track.y + track.h / 2f);
            }
            h.frame();

            assertEquals(List.of("layer", "visible"), edits.stream().map(Inspector.Edited::property).toList(),
                    "the card switch flipped, and so did the row's");
            assertEquals(2, ramp.progress.size(), "and both asked the panel's ramp for their time");

            ramp.to(0.5);
            h.frame();
            for (RetainedNode track : allOf(h.retained(ins.node()))) {
                if ("switch".equals(track.role())) {
                    float before = track.children.get(0).w;
                    float after = track.children.get(2).w;
                    assertEquals(0.5f, before / (before + after), 0.03f, "both knobs are mid-track");
                }
            }
        }
    }

    // ---------------------------------------------------------------- Segment

    @Test
    void aSegmentHoldsExactlyOneOptionAndIgnoresAValueItDoesNotHave() {
        try (HeadlessGui h = new HeadlessGui()) {
            List<String> chosen = new ArrayList<>();
            Segment<String> seg = new Segment<String>(h.gui)
                    .option("Solid", "solid")
                    .option("Additive", "additive")
                    .option("SSS", "sss")
                    .onChange(chosen::add);
            h.gui.root().children(seg.node());
            h.frame();

            assertEquals("solid", seg.selected(), "the first option added is the selection");

            seg.select("sss");
            assertEquals("sss", seg.selected());

            // A value with no option is not a selection, and must not silently become one or clear the one held.
            seg.select("emissive");
            assertEquals("sss", seg.selected());
            assertEquals(List.of("sss"), chosen, "and it does not report a change that did not happen");
        }
    }

    // ---------------------------------------------------------------- NumberField

    @Test
    void aNumberFieldDoesNotJudgeWhatIsStillBeingTyped() {
        try (HeadlessGui h = new HeadlessGui()) {
            NumberField n = new NumberField(h.gui, 5, 1);
            h.gui.root().children(n.node());
            h.frame();

            // "-" is half of every negative number there is. A field that refused it could not be typed into.
            n.field().text("-");
            h.frame();
            assertEquals(5, n.value(), "the agreed number is unchanged while the text is mid-edit");

            n.field().text("-1.5");
            h.gui.focus(n.node());
            h.frame();
            assertEquals(5, n.value(), "still unchanged: nothing has committed");
        }
    }

    @Test
    void anUnparseableCommitPutsTheLastAgreedNumberBack() {
        try (HeadlessGui h = new HeadlessGui()) {
            NumberField n = new NumberField(h.gui, 5, 1);
            h.gui.root().children(n.node());
            h.frame();

            n.field().text("banana");
            h.gui.focus(n.node());
            h.tap(sibarum.tactroller.api.Key.ENTER);
            h.frame();

            assertEquals(5, n.value());
            assertEquals("5", n.field().text(), "the field always shows a number, and it is the one held");
        }
    }

    @Test
    void steppingIsExact() {
        try (HeadlessGui h = new HeadlessGui()) {
            NumberField n = new NumberField(h.gui, 0, 0.1);
            h.gui.root().children(n.node());
            h.gui.focus(n.node());
            h.frame();

            for (int i = 0; i < 10; i++) {
                h.tap(sibarum.tactroller.api.Key.UP);
                h.frame();
            }
            // Ten tenths is one. In double addition it is 0.9999999999999999, and a field the user stepped up ten
            // times and down ten times would not read what it read before.
            assertEquals("1", n.field().text());
            assertEquals(1.0, n.value(), 0.0);
        }
    }

    @Test
    void boundsAreHeldOnEveryRouteIn() {
        try (HeadlessGui h = new HeadlessGui()) {
            NumberField n = new NumberField(h.gui, 5, 1, 0, 10);
            h.gui.root().children(n.node());
            h.gui.focus(n.node());
            h.frame();

            n.value(99);
            assertEquals(10, n.value(), "set programmatically");

            n.field().text("-40");
            h.tap(sibarum.tactroller.api.Key.ENTER);
            h.frame();
            assertEquals(0, n.value(), "and typed");
        }
    }

    // ---------------------------------------------------------------- Rail

    @Test
    void aRailBuildsAPageOnceAndOnlyWhenItIsFirstShown() {
        try (HeadlessGui h = new HeadlessGui()) {
            AtomicInteger builtLayers = new AtomicInteger();
            AtomicInteger builtColor = new AtomicInteger();
            Rail rail = new Rail(h.gui)
                    .item("layers", h.gui.text("L"), "Layers")
                    .item("color", h.gui.text("C"), "Color");
            pages(h, rail, Map.of(
                    "layers", into -> {
                        builtLayers.incrementAndGet();
                        into.append(h.gui.text("layer rows"));
                    },
                    "color", into -> {
                        builtColor.incrementAndGet();
                        into.append(h.gui.text("colour rows"));
                    }));
            h.gui.root().children(rail.node(), rail.panel());
            h.frame();

            assertEquals(0, builtLayers.get(), "nothing is built before it is asked for");
            assertEquals(0, builtColor.get());
            assertFalse(showing(h, rail.panel()), "and the panel starts shut");

            rail.select("layers");
            h.frame();
            assertEquals(1, builtLayers.get());
            assertEquals(0, builtColor.get(), "the panel not on show has cost nothing");

            rail.select("color");
            rail.select("layers");
            h.frame();
            assertEquals(1, builtLayers.get(), "and coming back does not rebuild it");
            assertEquals(1, builtColor.get());
        }
    }

    @Test
    void noneIsAnAnswerARailCanGive() {
        try (HeadlessGui h = new HeadlessGui()) {
            Rail rail = new Rail(h.gui).item("layers", h.gui.text("L"), "Layers");
            pages(h, rail, Map.of("layers", into -> into.append(h.gui.text("rows"))));
            h.gui.root().children(rail.node(), rail.panel());
            h.frame();

            rail.select("layers");
            h.frame();
            assertEquals("layers", rail.selected());
            assertTrue(showing(h, rail.panel()));

            // Clicking the icon that is already showing puts the panel away. This is the state a tab bar does not
            // have, and the whole reason a rail is a different widget rather than a vertical Tabs.
            rail.toggle("layers");
            h.frame();
            assertNull(rail.selected());
            assertFalse(showing(h, rail.panel()));
            assertTrue(showing(h, rail.node()), "the rail itself stays -- the tools did not go away with the panel");
        }
    }

    /**
     * Build each of {@code rail}'s pages the first time it opens, as a view does: by hearing {@link Rail#OPENED} and
     * building into {@link Rail#page}, in the widget tick of the frame it opened.
     */
    static void pages(HeadlessGui h, Rail rail, Map<String, java.util.function.Consumer<Node>> builders) {
        h.gui.mailbox(Rail.OPENED, rail.address(), o -> builders.get(o.key()).accept(rail.page(o.key())));
    }
}
