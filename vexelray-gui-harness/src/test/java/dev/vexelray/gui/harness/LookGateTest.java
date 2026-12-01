package dev.vexelray.gui.harness;

import dev.vexelray.canvas.Color;
import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.WindowControls;
import dev.vexelray.gui.core.app.GuiApp;
import dev.vexelray.gui.core.input.ClickEvent;
import dev.vexelray.gui.core.input.MenuItem;
import dev.vexelray.gui.core.input.Trigger;
import dev.vexelray.gui.core.layout.LayoutEnums.Direction;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.layout.Rect;
import dev.vexelray.gui.core.model.RetainedNode;
import dev.vexelray.gui.core.spi.Seams;
import dev.vexelray.gui.core.style.Role;
import dev.vexelray.gui.core.style.Theme;
import dev.vexelray.gui.core.text.TextFaces;
import dev.vexelray.gui.icons.Icon;
import dev.vexelray.gui.widget.Breadcrumb;
import dev.vexelray.gui.widget.Button;
import dev.vexelray.gui.widget.ChordView;
import dev.vexelray.gui.widget.ColorPicker;
import dev.vexelray.gui.widget.ContextMenu;
import dev.vexelray.gui.widget.IconButton;
import dev.vexelray.gui.widget.Inspector;
import dev.vexelray.gui.widget.ListView;
import dev.vexelray.gui.widget.NumberField;
import dev.vexelray.gui.widget.Progress;
import dev.vexelray.gui.widget.Property;
import dev.vexelray.gui.widget.Rail;
import dev.vexelray.gui.widget.Segment;
import dev.vexelray.gui.widget.Select;
import dev.vexelray.gui.widget.Slider;
import dev.vexelray.gui.widget.StatusBar;
import dev.vexelray.gui.widget.Table;
import dev.vexelray.gui.widget.Tabs;
import dev.vexelray.gui.widget.TextField;
import dev.vexelray.gui.widget.TitleBar;
import dev.vexelray.gui.widget.Toggle;
import dev.vexelray.gui.widget.TreeView;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import sibarum.atchung.Atchung;
import sibarum.tactroller.api.InputEvent;
import sibarum.tactroller.api.MouseButton;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Every widget, drawn, against what it drew before: the gate a change to how widgets are styled has to pass when it
 * promises that no pixel moves (the look tokens of {@code docs/reference/theming.md} were the first).
 *
 * <p>Each scene is a gallery of widgets in one state — at rest, focused, hovered, open — built in {@link Theme#DARK}
 * and in {@link Theme#LIGHT}, captured headless at density 1 and compared at tolerance zero with a baseline under
 * {@code src/test/resources/look-gate}. Beside each picture is the laid-out tree written as numbers (every node's box,
 * border, corners, text size and text insets, which is what a shape, density or type token resolves to), so a change
 * that moves a length by less than a pixel is caught too, and a failing picture says which node moved.
 *
 * <p>Hover and press are states a widget repaints into (an {@code onState} handler writing its border or fill), which is
 * exactly where a literal used to hide from a theme; so a scene can park the pointer over a node before it is
 * captured, and the pointer's state is drawn.
 *
 * <p><b>Recording.</b> {@code -Dlook.gate.record=true} writes the baselines instead of comparing. Record only from a
 * commit whose pictures are the ones to keep, and commit the files with it: a baseline recorded after the change it
 * guards proves nothing. The pictures are this machine's GPU's; on a device that rasterizes differently the numbers
 * still hold, and the pictures may need re-recording from the same commit there.
 *
 * <p>Needs a Vulkan device; this is an integration test, not a unit test.
 */
class LookGateTest {

    private static final int W = 960;
    private static final int H = 720;

    private static final Path BASELINE = Path.of("src", "test", "resources", "look-gate");
    private static final Path OUT = Path.of(System.getProperty("build.dir", "target"), "look-gate");
    private static final boolean RECORD = Boolean.getBoolean("look.gate.record");

    /** One scene: its name, and what it builds. */
    private record Scene(String name, Function<Gui, Node> build) {
    }

    /** What a builder hands back beside its tree: the node to hover or focus, or a point to rest the pointer on. */
    private static final class Built {
        Node hover;
        Node focus;
        float[] hoverAt;
    }

    private static final ThreadLocal<Built> BUILT = ThreadLocal.withInitial(Built::new);

    @TestFactory
    List<DynamicTest> everyWidgetDrawsWhatItDrewBefore() {
        List<Scene> scenes = List.of(
                new Scene("controls", LookGateTest::controls),
                new Scene("collections", LookGateTest::collections),
                new Scene("panels", LookGateTest::panels),
                new Scene("focused-field", g -> focused(g, true)),
                new Scene("focused-tree", g -> focused(g, false)),
                new Scene("hover-button", LookGateTest::hoverButton),
                new Scene("hover-toggle", LookGateTest::hoverToggle),
                new Scene("hover-segment", LookGateTest::hoverSegment),
                new Scene("hover-icon", LookGateTest::hoverIcon),
                new Scene("hover-list-row", LookGateTest::hoverList),
                new Scene("hover-tree-row", LookGateTest::hoverTree),
                new Scene("hover-swatch", LookGateTest::hoverSwatch),
                new Scene("menu", g -> menu(g, false)),
                new Scene("menu-hover", g -> menu(g, true)),
                new Scene("tree-checkable", LookGateTest::checkable),
                new Scene("select-open", LookGateTest::selectOpen));
        List<DynamicTest> tests = new ArrayList<>();
        for (Scene scene : scenes) {
            for (Theme theme : List.of(Theme.DARK, Theme.LIGHT)) {
                String name = scene.name() + "-" + (theme == Theme.DARK ? "dark" : "light");
                tests.add(DynamicTest.dynamicTest(name, () -> gate(name, theme, scene)));
            }
        }
        return tests;
    }

    private static void gate(String name, Theme theme, Scene scene) throws Exception {
        Files.createDirectories(OUT);
        BUILT.set(new Built());
        Atchung bus = Atchung.create();
        Gui gui = new Gui(bus).theme(theme);
        Node tree = scene.build().apply(gui);
        gui.root().children(tree);
        Built built = BUILT.get();
        TextFaces faces = TextFaces.standard();

        // Laid out once so the pointer has somewhere to rest, then the pointer, then the picture.
        Seams.of(gui).frame(W, H, faces);
        Seams.of(gui).frame(W, H, faces);
        if (built.focus != null) {
            gui.focus(built.focus);
        }
        if (built.hoverAt != null) {
            bus.publish(gui.input(), new InputEvent.PointerMoved((int) built.hoverAt[0], (int) built.hoverAt[1], 0, 0, 0));
        } else if (built.hover != null) {
            Rect r = built.hover.layout().rect();
            bus.publish(gui.input(), new InputEvent.PointerMoved(
                    (int) (r.x() + Math.min(12f, r.w() / 2f)), (int) (r.y() + r.h() / 2f), 0, 0, 0));
        }
        Color page = theme.color(Role.PAGE);
        Path png = OUT.resolve(name + ".png");
        GuiApp.capture(gui, W, H, page.r(), page.g(), page.b(), png.toString());
        String numbers = numbers(Seams.of(gui).frame(W, H, faces));
        Files.writeString(OUT.resolve(name + ".txt"), numbers, StandardCharsets.UTF_8);

        Path wantPng = BASELINE.resolve(name + ".png");
        Path wantTxt = BASELINE.resolve(name + ".txt");
        if (RECORD) {
            Files.createDirectories(BASELINE);
            Files.copy(png, wantPng, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            Files.writeString(wantTxt, numbers, StandardCharsets.UTF_8);
            return;
        }
        assertTrue(Files.isRegularFile(wantPng), "no baseline for " + name + "; record one from the commit before");
        String moved = firstDifference(Files.readAllLines(wantTxt, StandardCharsets.UTF_8), numbers.lines().toList());
        assertTrue(moved == null, name + ": a laid-out length moved, " + moved + " (target/look-gate/" + name
                + ".txt against the baseline)");
        BufferedImage want = ImageIO.read(wantPng.toFile());
        BufferedImage got = ImageIO.read(png.toFile());
        CaptureDiff.Result r = CaptureDiff.compare(want, got, 0);
        if (!r.same() && r.sizeMismatch() == null) {
            ImageIO.write(CaptureDiff.diffImage(want, got, 0), "png", OUT.resolve(name + ".diff.png").toFile());
        }
        assertTrue(r.same(), name + ": " + r.describe() + " (diff in target/look-gate)");
    }

    /** The first line where the baseline {@code a} and this run {@code b} part, from 1, both shown; null when none. */
    private static String firstDifference(List<String> a, List<String> b) {
        for (int i = 0; i < Math.max(a.size(), b.size()); i++) {
            String x = i < a.size() ? a.get(i) : "(nothing)";
            String y = i < b.size() ? b.get(i) : "(nothing)";
            if (!x.equals(y)) {
                return "line " + (i + 1) + ": was [" + x.strip() + "], is [" + y.strip() + "]";
            }
        }
        return null;
    }

    /** The laid-out tree as numbers, one node a line, indented by depth: what every look token resolves to. */
    private static String numbers(RetainedNode root) {
        StringBuilder out = new StringBuilder();
        write(root, 0, out);
        return out.toString();
    }

    private static void write(RetainedNode n, int depth, StringBuilder out) {
        out.append("  ".repeat(depth))
                .append(String.format(Locale.ROOT,
                        "box %.3f %.3f %.3f %.3f border %.3f corner %.3f/%.3f text %.3f inset %.3f %.3f\n",
                        n.x, n.y, n.w, n.h, n.borderPx, n.cornerPx, n.cornerBottomPx, n.textSizePx,
                        n.textPadXPx, n.textPadYPx));
        for (RetainedNode c : n.children) {
            write(c, depth + 1, out);
        }
    }

    // --- the scenes ---------------------------------------------------------------------------------------------

    private static Node column(Gui gui, Node... parts) {
        return gui.box().direction(Direction.COLUMN).width(Length.FILL).height(Length.FILL)
                .gap(Length.dp(10)).padding(Length.dp(12)).background(Role.PAGE).children(parts);
    }

    private static Node row(Gui gui, Node... parts) {
        return gui.row().gap(Length.dp(12)).children(parts);
    }

    /** One of each small control, at rest. */
    private static Node controls(Gui gui) {
        Built b = BUILT.get();
        Button button = new Button(gui, "Apply");
        IconButton icon = new IconButton(gui, Icon.CLOSE, "Close");
        Toggle on = new Toggle(gui, true);
        Toggle off = new Toggle(gui, false);
        Segment<String> segment = new Segment<String>(gui).option("Left", "l").option("Middle", "m")
                .option("Right", "r").select("m");
        Select<String> select = new Select<String>(gui).options(List.of("Alpha", "Beta", "Gamma")).show("Beta");
        Slider slider = new Slider(gui, 0.4f);
        slider.node().width(Length.dp(240));
        Progress progress = new Progress(gui).show(0.6);
        progress.node().width(Length.dp(240));
        NumberField number = new NumberField(gui, 12.5, 0.5);
        TextField field = new TextField(gui, "A line of text in a field");
        field.node().width(Length.dp(320));
        Breadcrumb<String> crumbs = new Breadcrumb<String>(gui, s -> s).path(List.of("home", "projects", "look"));
        Node chord = ChordView.of(gui, Trigger.parse("Ctrl+Shift+K"), 0.8f, Role.DIM);
        StatusBar status = new StatusBar(gui).slot("where", StatusBar.Side.LEFT, "Ln 4, Col 12")
                .slot("mode", StatusBar.Side.RIGHT, "UTF-8");
        status.node().width(Length.dp(600));
        TitleBar title = new TitleBar(gui, WindowControls.NONE, "Look gate");
        title.node().width(Length.dp(700));
        Tabs tabs = new Tabs(gui).add("One", gui.text("first page")).add("Two", gui.text("second page"))
                .add("Three", gui.text("third page"));
        tabs.node().width(Length.dp(420)).height(Length.dp(90));
        b.hover = null;
        return column(gui, title.node(),
                row(gui, button.node(), icon.node(), on.node(), off.node(), segment.node(), select.node()),
                row(gui, slider.node(), progress.node(), number.node()),
                row(gui, field.node(), chord),
                crumbs.node(), tabs.node(), status.node());
    }

    /** A list, a tree and a table, each with a selection. */
    private static Node collections(Gui gui) {
        ListView<String> list = new ListView<>(gui, 1.6f, (g, item) -> g.text(item));
        list.items(List.of("first", "second", "third", "fourth"));
        list.selection().at("second");
        list.node().width(Length.dp(220)).height(Length.dp(180));

        TreeView<String> tree = tree(gui);
        tree.node().width(Length.dp(260)).height(Length.dp(220));

        Table<String> table = new Table<>(gui, 1.6f, List.of(
                new Table.Column<>("Name", Length.dp(140), (g, s) -> g.text(s), String::compareTo),
                new Table.Column<>("Length", Length.dp(90), (g, s) -> g.text(Integer.toString(s.length())), null)));
        table.items(List.of("alpha", "beta", "gamma"));
        table.node().width(Length.dp(300)).height(Length.dp(160));
        return column(gui, row(gui, list.node(), tree.node(), table.node()));
    }

    /** An inspector with a card, a rail and a colour picker. */
    private static Node panels(Gui gui) {
        Inspector inspector = new Inspector(gui);
        inspector.add(
                Property.range("opacity", "Look", "Opacity", 0, 100, 1),
                Property.number("width", "Look", "Width", 1, 0, 9),
                Property.flag("wireframe", "Look", "Wireframe"),
                Property.choice("material", "Look", "Material", List.of(
                        new Property.Option<>("Solid", "solid"), new Property.Option<>("SSS", "sss"))),
                Property.swatches("ramp", "Look", "Ramp", List.of(
                        new Property.Swatch<>("Warm", "warm", List.of(Color.rgba(1f, 0.4f, 0.1f, 1f),
                                Color.rgba(1f, 0.9f, 0.3f, 1f))),
                        new Property.Swatch<>("Cool", "cool", List.of(Color.rgba(0.1f, 0.3f, 1f, 1f),
                                Color.rgba(0.3f, 0.9f, 1f, 1f))))));
        inspector.card("line", "Line", "3").open(true).add(Property.flag("drop", "", "Drop lines"));
        inspector.node().width(Length.dp(320));

        Rail rail = new Rail(gui)
                .item("files", gui.text("F"), "Files")
                .item("search", gui.text("S"), "Search");
        rail.select("files");

        ColorPicker picker = new ColorPicker(gui, Color.rgba(0.2f, 0.6f, 0.9f, 1f));
        return column(gui, row(gui, inspector.node(), rail.node(), picker.node()));
    }

    /** A field or a tree holding focus: the border each repaints when focus arrives. */
    private static Node focused(Gui gui, boolean field) {
        Built b = BUILT.get();
        if (field) {
            TextField text = new TextField(gui, "focused");
            text.node().width(Length.dp(320));
            b.focus = text.node();
            return column(gui, text.node());
        }
        TreeView<String> tree = tree(gui);
        tree.node().width(Length.dp(260)).height(Length.dp(220));
        b.focus = tree.node();
        return column(gui, tree.node());
    }

    /** The pointer resting on {@code node}, which is all the scene has. */
    private static Node hovered(Gui gui, Node node) {
        BUILT.get().hover = node;
        return column(gui, node);
    }

    private static Node hoverButton(Gui gui) {
        return hovered(gui, new Button(gui, "Hovered").node());
    }

    private static Node hoverToggle(Gui gui) {
        return hovered(gui, new Toggle(gui, false).node());
    }

    private static Node hoverSegment(Gui gui) {
        return hovered(gui, new Segment<String>(gui).option("Left", "l").option("Right", "r").select("l").node());
    }

    private static Node hoverIcon(Gui gui) {
        return hovered(gui, new IconButton(gui, Icon.CLOSE, "Close").node());
    }

    private static Node hoverList(Gui gui) {
        ListView<String> list = new ListView<>(gui, 1.6f, (g, item) -> g.text(item));
        list.items(List.of("first", "second", "third"));
        return hovered(gui, list.node().width(Length.dp(220)).height(Length.dp(140)));
    }

    private static Node hoverTree(Gui gui) {
        return hovered(gui, tree(gui).node().width(Length.dp(260)).height(Length.dp(220)));
    }

    private static Node hoverSwatch(Gui gui) {
        Inspector inspector = new Inspector(gui);
        inspector.add(Property.swatches("ramp", "Look", "Ramp", List.of(
                new Property.Swatch<>("Warm", "warm", List.of(Color.rgba(1f, 0.4f, 0.1f, 1f),
                        Color.rgba(1f, 0.9f, 0.3f, 1f))))));
        return hovered(gui, inspector.node().width(Length.dp(320)));
    }

    /** A context menu, open, with a check, a submenu and a shortcut. */
    private static Node menu(Gui gui, boolean hoverCopy) {
        Node anchor = gui.box().width(Length.dp(300)).height(Length.dp(200)).background(Role.PANEL);
        Node page = column(gui, anchor);
        ContextMenu menu = new ContextMenu(gui);
        // Presented once the anchor has an id in the tree: the menu floats from the click.
        BUILT.get().hoverAt = hoverCopy ? new float[] {70f, 131f} : null;   // the Copy row
        gui.root().children(page);
        Seams.of(gui).frame(W, H, TextFaces.standard());
        menu.present(new ClickEvent(anchor.id(), MouseButton.RIGHT, 40f, 40f, 1, Set.of()), List.of(
                MenuItem.heading("Edit"),
                MenuItem.of("Cut", () -> { }),
                MenuItem.of("Copy", () -> { }),
                MenuItem.disabled("Paste"),
                MenuItem.submenu("More", true, List.of(MenuItem.of("Again", () -> { })))));
        return page;
    }

    /** A tree whose rows carry check boxes: the box border each repaints on its state. */
    private static Node checkable(Gui gui) {
        TreeView<String> tree = tree(gui).checkable();
        tree.node().width(Length.dp(260)).height(Length.dp(220));
        return column(gui, tree.node());
    }

    /** A drop-down, opened. */
    private static Node selectOpen(Gui gui) {
        Select<String> select = new Select<String>(gui).options(List.of("Alpha", "Beta", "Gamma")).show("Beta");
        Node page = column(gui, select.node());
        gui.root().children(page);
        Seams.of(gui).frame(W, H, TextFaces.standard());
        select.open();
        return page;
    }

    /** A tree of a few levels, answered inline as the tree tests answer theirs, with a row selected. */
    private static TreeView<String> tree(Gui gui) {
        Map<String, List<String>> kids = new LinkedHashMap<>();
        kids.put("", List.of("src", "docs", "README.md"));
        kids.put("src", List.of("main", "test"));
        kids.put("docs", List.of("guide.md"));
        String name = "gate-tree";
        gui.bus().subscribe(TreeView.CHILDREN_WANTED, wanted -> {
            if (!wanted.tree().equals(gui.address(name))) {
                return;
            }
            String parent = wanted.parent() == null ? "" : (String) wanted.parent();
            List<TreeView.Entry> level = new ArrayList<>();
            for (String item : kids.getOrDefault(parent, List.of())) {
                boolean folder = kids.containsKey(item);
                level.add(new TreeView.Entry(item, item, null, folder, folder));
            }
            gui.bus().publish(TreeView.CHILDREN, new TreeView.Children(wanted.tree(), wanted.parent(), level));
        });
        TreeView<String> tree = new TreeView<>(gui, name);
        Seams.of(gui).frame(W, H, TextFaces.standard());
        Seams.of(gui).frame(W, H, TextFaces.standard());
        tree.expand("src");
        tree.select("docs");
        return tree;
    }

}
