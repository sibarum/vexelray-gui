package dev.vexelray.gui.widget;

import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.input.ClaimScope;
import dev.vexelray.gui.core.input.ClickEvent;
import dev.vexelray.gui.core.input.InteractionState;
import dev.vexelray.gui.core.input.Menu;
import dev.vexelray.gui.core.input.Shortcut;
import dev.vexelray.gui.core.layout.LayoutEnums.AlignItems;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.spi.Seams;
import dev.vexelray.gui.core.style.Density;
import dev.vexelray.gui.core.style.Paint;
import dev.vexelray.gui.core.style.Role;
import dev.vexelray.gui.core.style.Shape;
import dev.vexelray.gui.core.style.Type;
import dev.vexelray.text.TextLayout;
import sibarum.tactroller.api.Key;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * A row of top-level menus, File Edit View, each a target that drops its menu from its lower left: the menu bar a
 * desktop application has under its title. A node; put it wherever the application keeps it.
 *
 * <p><b>No menu of its own.</b> Each menu is a declared {@link Menu}, data whose lines send messages, and it is drawn
 * by the tree's {@link ContextMenu} through the same {@code MenuSink} a right click fills, so a line here is the line
 * a context menu has: a tick, a radio dot, a chord at its right (said from the keymap when it names a command), a
 * submenu, a heading. What the bar adds is only what makes several menus one bar:
 *
 * <ul>
 *   <li><b>One open at a time, and one press goes from one to the next.</b> A click on another menu's target while one
 *       is open opens it in its place; a click on the open one's target closes it. As the title bar's menus do, since
 *       this is the same {@code ContextMenu.drop}.</li>
 *   <li><b>F10 reaches it from the keyboard</b>: claimed at {@link ClaimScope#VISIBLE} for as long as the bar is in
 *       the tree, it drops the first menu that has anything on it, with its first line under the keyboard; pressed
 *       again with a bar menu open, it closes it. Escape closes too, as for every menu.</li>
 *   <li><b>Left and Right go across it.</b> In a menu the bar dropped, Right on a line that opens nothing goes to the
 *       next menu, and Left on the menu's own panel to the one before, round the ends; Right on a submenu's line still
 *       opens it, and Left in a submenu still steps back out. Lent by the menu ({@code ContextMenu.across}) only while
 *       it is the bar's, so a context menu's Left and Right are unchanged.</li>
 * </ul>
 *
 * <p><b>Nothing opens on hover.</b> A desktop bar slides from one open menu to the next under the pointer; this one
 * waits for the click, since a menu that appears because the hand passed by is a pointer target moving under it. A
 * target lifts under the pointer as any target does, and stays lit while its menu is open.
 *
 * <p><b>Not focusable.</b> Tab does not stop on the targets: a bar is how a person finds a command, not a field
 * they fill in, and F10 is the keyboard's door to it. An empty menu ({@link Menu#NONE}) stays where it is, greyed and
 * inert, as a title-bar menu does: a menu that comes and goes teaches nothing about where it is.
 *
 * <p><b>Its look is the theme's</b> (docs/reference/theming.md): a target is a row high ({@code Density.ROW}), padded
 * as a label's sides are ({@code Density.LARGE}), rounded {@code Shape.MEDIUM}, outlined {@code Shape.HAIRLINE}, in
 * fifteen sixteenths of the body text. Only the gap between targets is a literal, as gaps are everywhere.
 *
 * <p>Reached by a script as {@link #landmark}{@code (name)}; the bar's role is {@code menubar}, each target's
 * {@code menubar-item}.
 */
public final class MenuBar {

    private static final Shortcut F10 = Shortcut.of(Key.F10);

    private final Gui gui;
    private final Node bar;

    /** The menus by name, in the order first declared, which is their order in the bar. Guarded by {@code this}. */
    private final Map<String, Entry> menus = new LinkedHashMap<>();

    /** Make an empty bar on {@code gui}, and make sure the tree has a presenter to draw its menus with. */
    public MenuBar(Gui gui) {
        this.gui = Objects.requireNonNull(gui, "gui");
        ContextMenu.presentOn(gui);
        this.bar = gui.row()
                .role("menubar")
                .width(Length.FILL)
                .height(Length.AUTO)
                .gap(Length.dp(2))
                .padding(Density.SMALL)
                .alignItems(AlignItems.CENTER)
                .scroll(false, false);
        Seams.of(gui).claim(bar, F10, ClaimScope.VISIBLE, this::activate);
    }

    /** The bar's node: a full-width row of the targets. */
    public Node node() {
        return bar;
    }

    /** The landmark of the menu named {@code name}'s target: {@code menubar.<name>}. */
    public static String landmark(String name) {
        return "menubar." + name;
    }

    /**
     * Declare the menu {@code name}: a target labelled {@code label} that drops {@code menu}. The first declaration of
     * a name places it, after the menus declared before it; a later one replaces its label and what it holds, in place,
     * which is how a tick or a greyed line follows the application's state. Any thread.
     */
    public synchronized MenuBar menu(String name, String label, Menu menu) {
        Objects.requireNonNull(name, "name");
        Entry e = menus.get(name);
        if (e == null) {
            e = new Entry(name);
            menus.put(name, e);
            bar.append(e.target);
        }
        e.declare(label, menu);
        return this;
    }

    /**
     * Drop the menu {@code name} as a key would, with its first line under the keyboard, or close it if it is the one
     * open. Nothing for a name not declared, an empty menu, or a bar not laid out yet. Called where the GUI's own
     * handlers run, as a claim's command is.
     */
    public void open(String name) {
        Entry e;
        synchronized (this) {
            e = menus.get(name);
        }
        if (e != null) {
            e.show(null);
        }
    }

    /**
     * F10: close the bar's menu if one is open, and otherwise drop the first menu with anything on it, as a key would.
     */
    public void activate() {
        Entry open = openEntry();
        if (open != null) {
            open.show(null);   // its own target: drop closes it
            return;
        }
        for (Entry e : entries()) {
            if (!e.menu.isEmpty()) {
                e.show(null);
                return;
            }
        }
    }

    /** The name of the bar's menu open now, or null for none: for tests and for an application's status line. */
    public String openMenu() {
        Entry e = openEntry();
        return e == null ? null : e.name;
    }

    private Entry openEntry() {
        for (Entry e : entries()) {
            if (e.open) {
                return e;
            }
        }
        return null;
    }

    private synchronized List<Entry> entries() {
        return new ArrayList<>(menus.values());
    }

    /**
     * Go {@code dir} menus along the bar from {@code from}, round the ends and past empty ones, and drop that one as a
     * key would: Right and Left in a menu this bar dropped.
     */
    private void step(Entry from, int dir) {
        List<Entry> all = entries();
        int at = all.indexOf(from);
        int n = all.size();
        if (at < 0) {
            return;
        }
        for (int k = 1; k < n; k++) {
            Entry next = all.get(Math.floorMod(at + dir * k, n));
            if (!next.menu.isEmpty()) {
                next.show(null);
                return;
            }
        }
    }

    /** One menu of the bar: its target, its label and what it holds now. */
    private final class Entry {
        final String name;
        final Node target;
        volatile Menu menu = Menu.NONE;
        volatile InteractionState state = InteractionState.NORMAL;
        /** Whether the menu this target dropped is open now: it stays lit until it closes. */
        volatile boolean open;

        Entry(String name) {
            this.name = name;
            this.target = gui.text("")
                    .role("menubar-item")
                    .height(Density.ROW)
                    .padding(Length.ZERO, Density.LARGE)
                    .corner(Shape.MEDIUM)
                    .textSize(Type.BODY.times(0.9375f))
                    .wordWrap(false)
                    .align(TextLayout.HAlign.CENTER, TextLayout.VAlign.MIDDLE)
                    .border(Shape.HAIRLINE, Role.NONE)
                    .background(Role.NONE)
                    .scroll(false, false);
            Seams.of(gui).onClick(target, (ClickEvent c) -> show(c));
            Seams.of(gui).onState(target, s -> {
                state = s;
                paint();
            });
            gui.landmark(landmark(name), target);
        }

        void declare(String label, Menu next) {
            menu = next == null ? Menu.NONE : next;
            target.text(label == null ? name : label);
            paint();
        }

        /**
         * Bare at rest, so the bar reads as words; lifted under the pointer as a menu line is; and while its menu is
         * open, raised and edged, as the line a submenu was opened from stays lit. Colour only, in a box that was
         * always the target's, so nothing moves under the pointer.
         */
        void paint() {
            boolean live = !menu.isEmpty();
            InteractionState s = live ? state : InteractionState.NORMAL;
            boolean lit = live && (open || s != InteractionState.NORMAL);
            target.background(!lit ? Role.NONE : open ? Role.RAISED : Paint.of(Role.RAISED, s))
                    .border(Shape.HAIRLINE, live && open ? Role.EDGE.alpha(0.5f) : Role.NONE)
                    .textColor(!live ? Role.FAINT : lit ? Role.INK : Role.DIM);
        }

        /** Drop the menu, or close it if it is the one open; {@code at} is the click, or null for a key. */
        void show(ClickEvent at) {
            if (menu.isEmpty()) {
                return;
            }
            ContextMenu.drop(gui, target, at, menu, now -> {
                open = now;
                paint();
            });
            if (open && Seams.of(gui).menus() instanceof ContextMenu cm && cm.openedFrom(target.id())) {
                cm.across(dir -> step(this, dir));
            }
        }
    }
}
