package dev.vexelray.gui.demo.chapter;

import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.input.Menu;
import dev.vexelray.gui.core.input.Shortcut;
import dev.vexelray.gui.core.layout.LayoutEnums.AlignItems;
import dev.vexelray.gui.core.layout.LayoutEnums.Justify;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.style.Role;
import dev.vexelray.gui.demo.Chapter;
import dev.vexelray.gui.demo.Console;
import dev.vexelray.gui.demo.Stage;
import dev.vexelray.gui.demo.Ui;
import dev.vexelray.gui.widget.MenuBar;
import dev.vexelray.text.TextLayout;
import sibarum.atchung.Sender;
import sibarum.atchung.Topic;
import sibarum.tactroller.api.Key;
import sibarum.tactroller.api.Modifier;

/**
 * Menus: a bar of them, a context menu on a node, and both reached as well from the keyboard as from the pointer.
 *
 * <p>Every menu on the page is <b>declared</b>: a {@link Menu} of lines, each sending a message when chosen, and the
 * chapter hears the messages as an application's view would. Nothing on a menu is code. So a tick is not something a
 * line keeps; it is what the application last said, and the chapter says it again when the setting changes — which is
 * all {@code bar.menu("view", ...)} under the {@code wrap} message does.
 *
 * <p>What the page has to show is that the menu bar and the context menu are <b>one menu</b>. The bar is a row of
 * targets over the same presenter a right click opens, so a tick, a radio dot, a submenu, a heading and a chord said
 * at a line's right are the same lines in either. Two of the chords on View are not written anywhere in this file:
 * those lines name the keymap's commands ({@code view.zoom-in}), and the menu says whatever the keymap has them on
 * now. Rebind Zoom in from the title bar's key bindings and open View again.
 */
public final class MenuChapter implements Chapter {

    /** What a line says when chosen: the whole of a declared menu's vocabulary on this page. */
    public record Said(String what) { }

    private static final Topic<Said> SAID = Topic.edge("demo.menus.said", Said.class);

    /** The settings the View menu shows. Read and written by the mailbox, one message at a time. */
    private volatile boolean wrap = true;
    private volatile boolean numbers;
    private volatile String sort = "name";

    private MenuBar bar;
    private Sender<Said> to;

    @Override
    public String title() {
        return "Menus";
    }

    @Override
    public String blurb() {
        return "A menu bar and a context menu are one menu: ticks, radio dots, submenus and chords said from the "
                + "keymap, chosen with the pointer or walked from the keyboard — F10 for the bar, Shift+F10 for "
                + "whatever has focus.";
    }

    @Override
    public Node build(Stage stage) {
        Gui gui = stage.gui();
        Console console = stage.console();
        to = gui.bus().tick(() -> { }).inbox("menu-chapter").sender(SAID);

        bar = new MenuBar(gui)
                .menu("file", "File", file())
                .menu("edit", "Edit", edit())
                .menu("view", "View", view())
                .menu("window", "Window", Menu.NONE)
                .menu("help", "Help", Menu.builder().item("About menus", to, new Said("about")).build());

        gui.mailbox(SAID, said -> heard(said.what(), console), 64);

        // ---- a context menu on a node, reachable from the keyboard -----------------------------------------------

        Node document = gui.text("A document. Right-click it — or click it (or Tab to it) and press Shift+F10.")
                .role("document")
                .width(Length.FILL)
                .height(Length.rem(7))
                .padding(Length.rem(1))
                .corner(Length.rem(0.5f))
                .border(Length.dp(1), Role.LINE)
                .background(Role.RAISED)
                .textSize(Length.rem(0.9375f))
                .textColor(Role.INK)
                .align(TextLayout.HAlign.CENTER, TextLayout.VAlign.MIDDLE);
        gui.focusable(document, true);
        gui.landmark("menus.document", document);
        gui.menu(document, Menu.builder()
                .item("Cut", to, new Said("cut")).shortcut(Shortcut.of(Key.X, Modifier.CONTROL))
                .item("Copy", to, new Said("copy")).shortcut(Shortcut.of(Key.C, Modifier.CONTROL))
                .item("Paste", false, to, new Said("paste")).shortcut(Shortcut.of(Key.V, Modifier.CONTROL))
                .separator()
                .submenu("Transform", Menu.builder()
                        .item("Upper case", to, new Said("upper"))
                        .item("Lower case", to, new Said("lower"))
                        .submenu("More", Menu.builder()
                                .item("Title case", to, new Said("title"))
                                .item("Reverse", to, new Said("reverse"))
                                .build())
                        .build())
                .separator()
                .item("Properties", to, new Said("properties"))
                .build());

        Node notes = Ui.strip(gui,
                Ui.heading(gui, "From the keyboard"),
                Ui.prose(gui, "F10 drops the bar's first menu with its first line marked. Up and Down walk it, "
                        + "past rules, headings and greyed lines; Home and End go to the ends; Enter chooses. Right on "
                        + "a line with a chevron opens its submenu and Left comes back out; Right anywhere else, or "
                        + "Left on the menu itself, goes on to the menu beside it in the bar, past Window, which is "
                        + "empty and greyed rather than gone. Escape closes. Shift+F10 does for the focused node what "
                        + "a right click does for the one under the pointer, and hangs the menu from the node's box, "
                        + "not from wherever the pointer happens to be."),
                Ui.heading(gui, "One highlighted line"),
                Ui.prose(gui, "The pointer resting on a line moves the keyboard there, and a key moves the mark the "
                        + "pointer left, so the two hands never disagree about which line Enter would choose. Nothing "
                        + "opens because the pointer passed by: the bar waits for a click, as every popup here does."));

        Node page = gui.column().width(Length.FILL).height(Length.AUTO).gap(Ui.GAP)
                .justify(Justify.START).alignItems(AlignItems.START).scroll(false, false)
                .children(document);

        return gui.column().width(Length.FILL).height(Length.FILL).gap(Ui.GAP)
                .children(
                        Ui.strip(gui, Ui.heading(gui, "A menu bar"), bar.node(),
                                Ui.prose(gui, "Click a menu, or press F10. Choose Word wrap or a sort order and open "
                                        + "View again: the tick and the dot are where the application last said.")),
                        Ui.strip(gui, Ui.heading(gui, "A context menu"), page),
                        notes);
    }

    /**
     * A line was chosen. A setting changes and the View menu is declared again saying where it now stands; anything
     * else is only said.
     */
    private void heard(String what, Console console) {
        if (what.equals("wrap")) {
            wrap = !wrap;
            console.good("word wrap " + (wrap ? "on" : "off") + " — the menu is declared again, ticked or not");
        } else if (what.equals("numbers")) {
            numbers = !numbers;
            console.good("line numbers " + (numbers ? "on" : "off"));
        } else if (what.equals("name") || what.equals("date") || what.equals("size")) {
            sort = what;
            console.good("sorted by " + what + " — one dot in the group, moved by declaring it again");
        } else {
            console.note("chose: " + what);
            return;
        }
        bar.menu("view", "View", view());
    }

    private Menu file() {
        return Menu.builder()
                .item("New", to, new Said("new")).shortcut(Shortcut.of(Key.N, Modifier.CONTROL))
                .item("Open…", to, new Said("open")).shortcut(Shortcut.of(Key.O, Modifier.CONTROL))
                .submenu("Open recent", Menu.builder()
                        .item("notes.txt", to, new Said("notes.txt"))
                        .item("plan.md", to, new Said("plan.md"))
                        .item("lattice.csv", to, new Said("lattice.csv"))
                        .build())
                .separator()
                .item("Save", to, new Said("save")).shortcut(Shortcut.of(Key.S, Modifier.CONTROL))
                .item("Save as…", false, to, new Said("save-as"))
                .build();
    }

    private Menu edit() {
        return Menu.builder()
                .item("Undo", to, new Said("undo")).shortcut(Shortcut.of(Key.Z, Modifier.CONTROL))
                .item("Redo", to, new Said("redo")).shortcut(Shortcut.of(Key.Y, Modifier.CONTROL))
                .separator()
                .item("Cut", to, new Said("cut")).shortcut(Shortcut.of(Key.X, Modifier.CONTROL))
                .item("Copy", to, new Said("copy")).shortcut(Shortcut.of(Key.C, Modifier.CONTROL))
                .item("Paste", false, to, new Said("paste")).shortcut(Shortcut.of(Key.V, Modifier.CONTROL))
                .build();
    }

    private Menu view() {
        return Menu.builder()
                .heading("Text")
                .item("Word wrap", to, new Said("wrap")).toggle(wrap)
                .item("Line numbers", to, new Said("numbers")).toggle(numbers)
                .separator()
                .heading("Sort by")
                .item("Name", to, new Said("name")).radio("sort", sort.equals("name"))
                .item("Date", to, new Said("date")).radio("sort", sort.equals("date"))
                .item("Size", to, new Said("size")).radio("sort", sort.equals("size"))
                .separator()
                // Named, not written: the chord is whatever the keymap has the command on now.
                .item("Zoom in", to, new Said("zoom in")).command("view.zoom-in")
                .item("Zoom out", to, new Said("zoom out")).command("view.zoom-out")
                .item("Actual size", to, new Said("actual size")).command("view.zoom-reset")
                .build();
    }
}
