package dev.vexelray.gui.demo.chapter;

import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.spi.Seams;
import dev.vexelray.gui.core.text.TextFaces;
import dev.vexelray.gui.demo.Chapter;
import dev.vexelray.gui.demo.Console;
import dev.vexelray.gui.demo.Stage;
import dev.vexelray.gui.demo.Ui;
import dev.vexelray.gui.typeset.Box;
import dev.vexelray.gui.typeset.FaceKeys;
import dev.vexelray.gui.typeset.Placed;
import dev.vexelray.gui.typeset.Profile;
import dev.vexelray.gui.typeset.Recipes;
import dev.vexelray.gui.typeset.ToneMap;
import dev.vexelray.gui.typeset.Typeset;
import dev.vexelray.gui.typeset.TypesetBlock;
import dev.vexelray.gui.widget.Segment;
import dev.vexelray.text.FontSet;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * Structured text: a second composition world, embedded in the first as an atom.
 *
 * <p>A typeset block is not an extension of the flex engine and is deliberately not reachable from a text field.
 * Flex is one-dimensional and deterministic, which is what makes {@code TextField} fast; admitting arbitrary
 * two-dimensional composition into it forfeits that. So a block is a separate component with an intrinsic size,
 * flex places it the way it places anything else with a size, and what happens inside it is its own business.
 *
 * <p><b>Size is a ratio, not a number.</b> Every box declares its size relative to its parent's — a numerator is
 * some fraction of the fraction it is in, a superscript some fraction of its base — and the engine tone-maps the
 * whole block into a legible range at the end. That is what stops a script inside a script inside a fraction
 * from vanishing: the ladder is compressed globally rather than each step being clamped locally.
 *
 * <p>There is no parser here, and there is not going to be one. The application builds the structure, which is
 * what lets a new notation be pioneered without the framework learning about it — and what lets each run be
 * stamped with the application's own source reference, so a selection can later return offsets the application
 * already understands.
 *
 * <p>The controls are the three docs/reference/typeset.md P6 asks for. <b>Profile</b> swaps the compile-time record
 * the engine reads, which is how a profile is data. <b>Depth</b> adds and removes nesting levels on a script
 * tower: that is the axis the tone map responds on, pinning the block at the ceiling through depths four to six
 * while its interior redistributes. <b>Zoom</b> is the window's zoom, kept for the projection rather than the map:
 * every glyph is rebuilt on each zoom commit, so that is where node churn shows.
 */
public final class TypesetChapter implements Chapter {

    /** The deepest tower the depth control offers: past seven the contrast floor holds the slope still. */
    private static final int MAX_DEPTH = 9;

    /** A profile on offer, by the name the switcher shows. */
    private record Named(String label, Profile profile, String note) {
    }

    private Gui gui;
    private Console console;
    private Typeset engine;
    private Named profile;
    private int depth = 3;
    private final List<TypesetBlock> blocks = new ArrayList<>();
    private final List<Node> holders = new ArrayList<>();
    private final List<Function<Profile, Box>> contents = new ArrayList<>();
    private TypesetBlock tower;
    private Node towerHolder;
    private Node readout;

    @Override
    public String title() {
        return "Typeset";
    }

    @Override
    public String blurb() {
        return "Fractions, scripts, fences and grids composed from an open set of boxes, sized as ratios and "
                + "tone-mapped into a legible range.";
    }

    @Override
    public Node build(Stage stage) {
        this.gui = stage.gui();
        this.console = stage.console();

        List<Named> profiles = profiles();
        this.profile = profiles.get(0);
        try {
            this.engine = engine(profile.profile());
        } catch (RuntimeException e) {
            console.refused("typeset: no atlas on the classpath (" + e.getMessage() + ")");
            return Ui.card(gui, Ui.heading(gui, "Typeset"),
                    Ui.prose(gui, "This chapter needs the shipped font atlas on the classpath and did not find "
                            + "it. Everything else in the gallery is unaffected: the module is optional, and an "
                            + "application that does not want it does not depend on it."));
        }

        // ---- the four specimens, each in a holder the profile switch re-fills --------------------------------

        contents.add(TypesetChapter::quadratic);
        contents.add(TypesetChapter::series);
        contents.add(TypesetChapter::piecewise);
        contents.add(TypesetChapter::matrix);
        String[] captions = {
                "A fraction inside a fence, with a script on the base",
                "Nested fractions: the ratio ladder, compressed rather than clamped",
                "Cases: a grid with a fence on one side only",
                "A matrix, which is the same grid with both fences"};
        List<Node> specimens = new ArrayList<>();
        for (int i = 0; i < contents.size(); i++) {
            Node holder = gui.box().width(Length.FILL).height(Length.AUTO).scroll(false, false);
            holders.add(holder);
            specimens.add(specimen(gui, captions[i], holder));
        }

        // ---- the depth tower --------------------------------------------------------------------------------

        // A fixed height, room for the tallest tower at the ceiling: a depth change re-solves the block, and must
        // not move the readout and the controls under it.
        towerHolder = gui.box().width(Length.FILL).height(Length.rem(5f)).scroll(false, false);
        // One line, its height reserved whatever it says: a readout that changes length must not move the
        // controls under it.
        readout = Ui.prose(gui, " ").wordWrap(false).height(Length.rem(1.4f));

        install();

        // ---- the controls -----------------------------------------------------------------------------------

        Segment<Named> profileSwitch = new Segment<Named>(gui).name("typeset profile").undoable(false);
        for (Named n : profiles) {
            profileSwitch.option(n.label(), n);
        }
        gui.mailbox(Segment.CHANGED, profileSwitch.address(), c -> {
            profile = (Named) c.value();
            engine = engine(profile.profile());
            install();
            console.note("profile: " + profile.label() + " — " + profile.note());
        });

        Segment<Integer> depthSwitch = new Segment<Integer>(gui).name("typeset depth").undoable(false);
        for (int d = 1; d <= MAX_DEPTH; d++) {
            depthSwitch.option(Integer.toString(d), d);
        }
        depthSwitch.show(depth);
        gui.mailbox(Segment.CHANGED, depthSwitch.address(), c -> {
            depth = (Integer) c.value();
            tower.content(tower(profile.profile(), depth));
            report();
        });

        // The block re-projects itself on a zoom commit; the readout follows the same commit.
        Seams.of(gui).zoom().onCommit(v -> report());

        return Ui.card(gui,
                Ui.heading(gui, "Four constructs, one atom each"),
                Ui.controls(gui, Ui.label(gui, "Profile:", Length.rem(5.5f)), profileSwitch.node()),
                specimens.get(0), specimens.get(1), specimens.get(2), specimens.get(3),
                Ui.rule(gui),
                Ui.heading(gui, "Depth: one more level, the whole block re-solved"),
                Ui.controls(gui, Ui.label(gui, "Depth:", Length.rem(5.5f)), depthSwitch.node()),
                towerHolder,
                readout,
                Ui.rule(gui),
                Ui.controls(gui, Ui.label(gui, "Zoom:", Length.rem(5.5f)),
                        Ui.button(gui, "Smaller", gui::zoomOut),
                        Ui.button(gui, "100%", () -> gui.zoom(1f)),
                        Ui.button(gui, "Larger", gui::zoomIn),
                        Ui.button(gui, "Measure the first block", () -> {
                            // The one rule the framework enforces on a box: do not draw outside the box you
                            // declare. That is the whole of what a parent needs in order to place a child it
                            // knows nothing about, and it is what a custom Box implementation is held to.
                            Placed measured = blocks.get(0).placed();
                            console.note(String.format("declares %.1f x %.1f px, and draws %d marks inside it",
                                    measured.width(), measured.ascent() + measured.descent(),
                                    measured.draws().size()));
                        })),
                Ui.prose(gui, "Variables are drawn in Noto Sans Italic: the profile names a role, mathItalic, "
                        + "and this application binds it to the sans family's italic. Zoom re-lays every block "
                        + "rather than scaling it, against a basis that already has zoom and density in it."));
    }

    /**
     * The engine for {@code p}, over the GUI's own faces. The profile's roles are bound to the families this
     * application baked: upright math and text in sans, and the italic variables in sans's italic, which
     * vexelray-text ships. Without that face the binding would resolve to regular and variables would stand up.
     */
    private static Typeset engine(Profile p) {
        FaceKeys faces = FaceKeys.builder()
                .bind(FaceKeys.TEXT, "sans")
                .bind(Profile.FACE_MATH, "sans")
                .bind(Profile.FACE_MATH_ITALIC, "sans", 400, FontSet.Slope.ITALIC)
                .build();
        return new Typeset(TextFaces.standard(), p, faces);
    }

    /** Build every block afresh on the current engine, and drop the ones it replaces. */
    private void install() {
        for (TypesetBlock b : blocks) {
            b.close();
        }
        blocks.clear();
        for (int i = 0; i < contents.size(); i++) {
            TypesetBlock b = new TypesetBlock(gui, engine, contents.get(i).apply(profile.profile()));
            blocks.add(b);
            holders.get(i).arrange(List.of(b.node()));
        }
        if (tower != null) {
            tower.close();
        }
        tower = new TypesetBlock(gui, engine, tower(profile.profile(), depth));
        towerHolder.arrange(List.of(tower.node()));
        report();
    }

    /**
     * What the solve did with the tower, from the engine rather than from the projection, so it is right in the
     * same frame the block re-projects: the slope, the root's size and the deepest level's.
     */
    private void report() {
        double basis = Seams.of(gui).rootEmPx() * Seams.of(gui).zoom().value();
        Box root = tower(profile.profile(), depth);
        ToneMap map = engine.toneMapFor(root, basis);
        double deepest = map.px(Math.pow(profile.profile().sizes().script(), depth));
        readout.text(String.format("depth %d  ·  slope %.3f%s  ·  root %.1f px  ·  deepest level %.1f px"
                        + "  ·  %d nodes",
                depth, map.slope(), map.compresses() ? " (compressing)" : "", map.rootPx(), deepest,
                tower.placed().draws().size()));
    }

    /** The shipped profile, and two made from it in a line each: a profile is a record. */
    private static List<Named> profiles() {
        Profile math = Profile.math();
        Profile.ToneBounds t = math.tone();
        return List.of(
                new Named("Math", math, "the shipped profile: every glyph between 9 and 32 px"),
                new Named("Narrow", withTone(math, new Profile.ToneBounds(t.floorPx(), 20.0, t.ratioFloor(),
                        t.ratioCeil(), t.allowExpansion())), "the same, with a 20 px ceiling: it compresses sooner"),
                new Named("Unmapped", withTone(math, new Profile.ToneBounds(1.0, 1000.0, t.ratioFloor(),
                        t.ratioCeil(), t.allowExpansion())), "no window to fit: each level is 0.7 of the last, "
                        + "and a deep tower shrinks past reading"));
    }

    private static Profile withTone(Profile p, Profile.ToneBounds tone) {
        return new Profile(p.defaultFace(), p.sizes(), p.metrics(), p.spacing(), tone);
    }

    /**
     * A labelled specimen: the caption, then the block, in a column that does not grow. The caption is prose, sized
     * to its wrapped lines, so a zoom that wraps it pushes the block down rather than writing over it.
     */
    private static Node specimen(Gui gui, String caption, Node block) {
        return gui.column().width(Length.FILL).height(Length.AUTO).gap(Length.rem(0.125f))
                .children(Ui.prose(gui, caption), block);
    }

    /** {@code y = a}, then {@code depth} levels of superscript: {@code a^{b^{c^…}}}, each a script of the last. */
    private static Box tower(Profile p, int depth) {
        Box top = Recipes.variable(letter(depth));
        for (int level = depth - 1; level >= 0; level--) {
            top = Recipes.script(p, Recipes.variable(letter(level)), top, null);
        }
        return Box.row(Recipes.variable("y"), Recipes.relation("="), top);
    }

    private static String letter(int level) {
        return String.valueOf((char) ('a' + level));
    }

    /** {@code x = (-b + c²) / 2a}, fenced, with a superscript on the base. */
    private static Box quadratic(Profile p) {
        Box numerator = Box.row(
                Recipes.operator("-"), Recipes.variable("b"),
                Recipes.operator("+"),
                Recipes.script(p, Recipes.variable("c"), Recipes.number("2"), null));
        Box denominator = Box.row(Recipes.number("2"), Recipes.variable("a"));
        return Box.row(
                Recipes.variable("x"), Recipes.relation("="),
                Recipes.fenced(p, "(", ")", Recipes.fraction(p, numerator, denominator)));
    }

    /** A continued fraction, three deep — the case that a locally-clamped size ladder loses. */
    private static Box series(Profile p) {
        Box inner = Recipes.fraction(p, Recipes.number("1"),
                Box.row(Recipes.number("1"), Recipes.operator("+"), Recipes.variable("x")));
        Box middle = Recipes.fraction(p, Recipes.number("1"),
                Box.row(Recipes.number("1"), Recipes.operator("+"), inner));
        return Box.row(Recipes.variable("f"), Recipes.relation("="),
                Recipes.fraction(p, Recipes.number("1"),
                        Box.row(Recipes.number("1"), Recipes.operator("+"), middle)));
    }

    /** A piecewise definition. */
    private static Box piecewise(Profile p) {
        return Box.row(
                Recipes.function("sgn"),
                Recipes.fenced(p, "(", ")", Recipes.variable("x")),
                Recipes.relation("="),
                Recipes.cases(p, List.of(
                        List.of(Recipes.number("1"), Box.row(Recipes.variable("x"), Recipes.relation(">"),
                                Recipes.number("0"))),
                        List.of(Recipes.number("0"), Box.row(Recipes.variable("x"), Recipes.relation("="),
                                Recipes.number("0"))),
                        List.of(Box.row(Recipes.operator("-"), Recipes.number("1")),
                                Box.row(Recipes.variable("x"), Recipes.relation("<"), Recipes.number("0"))))));
    }

    /** A two-by-two matrix. */
    private static Box matrix(Profile p) {
        return Box.row(
                Recipes.variable("M"), Recipes.relation("="),
                Recipes.matrix(p, List.of(
                        List.of(Recipes.variable("a"), Recipes.variable("b")),
                        List.of(Recipes.variable("c"), Recipes.variable("d"))), "[", "]"));
    }
}
