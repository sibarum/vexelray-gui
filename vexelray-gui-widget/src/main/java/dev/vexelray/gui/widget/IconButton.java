package dev.vexelray.gui.widget;

import dev.vexelray.gui.core.spi.Seams;
import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.IconSource;
import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.input.ClaimScope;
import dev.vexelray.gui.core.input.CursorShape;
import dev.vexelray.gui.core.input.ClickEvent;
import dev.vexelray.gui.core.input.InteractionState;
import dev.vexelray.gui.core.input.Menu;
import dev.vexelray.gui.core.input.Shortcut;
import dev.vexelray.gui.core.layout.LayoutEnums.AlignItems;
import dev.vexelray.gui.core.layout.LayoutEnums.Direction;
import dev.vexelray.gui.core.layout.LayoutEnums.Justify;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.style.IconEffects;
import dev.vexelray.gui.core.style.Role;
import dev.vexelray.gui.core.style.Type;
import dev.vexelray.gui.core.style.Shape;
import dev.vexelray.gui.icons.IconView;
import sibarum.tactroller.api.Key;

/**
 * A button that is one icon: a close box, a pop-out, a transport control, a toolbar's tools. {@link Button} with
 * the label taken off the screen and kept as the button's name.
 *
 * <p><b>The name is not optional.</b> An icon is the whole of what a sighted user sees, but a screen reader, an
 * automation agent and a tooltip all read the name, so it is given at construction, held as a hidden label (which
 * is what the semantic snapshot names a control by), and shown as a tooltip on hover when {@link #tip} asks.
 *
 * <p>Like {@code Button}: Enter and Space press it while it is focused, a disabled one leaves the focus order, and
 * nothing changes size in any state — the box is the same with any icon in it, so swapping play for pause moves
 * nothing beside it. Ghost by default: no fill until the pointer is on it. As a {@link #toggle}, on is drawn as
 * the icon in the accent with a glow, the field's own, so a live state (running, recording, pinned) is seen at a
 * glance without a second drawing.
 *
 * <p>A press is published on {@link Button#PRESSED}, carrying this button's {@link #address() address}, as a
 * {@link Button}'s is: a press is a press, whichever button drew it (vexelray-framework's {@code docs/threading.md},
 * T3.8).
 */
public final class IconButton {

    /**
     * An icon tile's corner: a shade rounder than a small control's and less than a row's, as {@code Rail}'s tiles'.
     * The tile's own, since no step of the theme's shape is it (docs/reference/theming.md, "what stays a literal").
     */
    private static final Length TILE_CORNER = Length.rem(0.35f);

    private static final Shortcut ENTER = Shortcut.of(Key.ENTER);
    private static final Shortcut SPACE = Shortcut.of(Key.SPACE);

    private final Gui gui;
    private final Node node;
    private final Node label;
    private final IconView glyph;
    private volatile boolean enabled = true;
    private volatile boolean toggle;
    private volatile boolean on;
    private volatile boolean tile;
    private volatile Role hover = Role.SELECTION;
    private volatile Role ink = Role.DIM;
    private volatile InteractionState state = InteractionState.NORMAL;
    private volatile Runnable onPress = () -> { };
    /** What a press drops, or {@link Menu#NONE} for a button that publishes {@link Button#PRESSED}. */
    private volatile Menu menu = Menu.NONE;
    private final WidgetName address;
    private Tooltip tooltip;
    private volatile String tipText;

    /** A button showing {@code icon}, named {@code name}: 1.75 rem square, the icon 1 rem. */
    public IconButton(Gui gui, IconSource icon, String name) {
        this.gui = gui;
        this.glyph = IconView.of(gui, icon).size(Length.rem(1f));
        glyph.node().hitInert(true);
        this.label = gui.text(name == null ? "" : name).hitInert(true).visible(false);
        this.node = gui.row().role("button")
                .size(Length.rem(1.75f), Length.rem(1.75f))
                .corner(TILE_CORNER)
                .justify(Justify.CENTER)
                .alignItems(AlignItems.CENTER)
                .scroll(false, false)
                .children(glyph.node(), label);
        this.address = new WidgetName(gui, "iconbutton", node);
        gui.focusable(node, true);
        gui.cursor(node, CursorShape.POINTER);
        Seams.of(gui).onClick(node, (ClickEvent e) -> activate(e));
        // A second quick press is a second press, and the double click it also makes is the button's own: left to
        // bubble, it reached whatever the button sits in (a viewer's stage, which a double click puts full screen).
        Seams.of(gui).onDoubleClick(node, () -> { });
        Seams.of(gui).onState(node, s -> {
            this.state = s;
            paint();
        });
        Seams.of(gui).claim(node, ENTER, ClaimScope.FOCUSED, () -> activate(null));
        Seams.of(gui).claim(node, SPACE, ClaimScope.FOCUSED, () -> activate(null));
        paint();
        saysWhatItIs();
    }

    /** As {@link Button}'s: an icon button that toggles publishes its press, and its application says what that makes it. */
    private void saysWhatItIs() {
        String drops = menu.isEmpty() ? null : "drops a menu, whose lines say their own messages";
        address.neverSays(drops == null
                ? java.util.Map.of(Button.Toggled.class, "is an icon button, which says Button.Pressed, as a toggle too")
                : java.util.Map.of(Button.Pressed.class, drops, Button.Toggled.class, drops));
    }

    /** The node to place in a layout. */
    public Node node() {
        return node;
    }

    /** Show {@code icon} instead: play for pause, pin for pinned. The box does not move. */
    public IconButton icon(IconSource icon) {
        glyph.icon(icon);
        return this;
    }

    /** Relabel it: the accessible name, as a {@link Button}'s label is. A tooltip keeps its own words ({@link #tip}). */
    public IconButton label(String name) {
        label.text(name == null ? "" : name);
        return this;
    }

    /** The box's side and the icon's, for a button bigger or smaller than the default. */
    public IconButton size(Length side, Length icon) {
        node.size(side, side);
        glyph.size(icon);
        return this;
    }

    /**
     * Make it a tile: {@code side} square, the icon {@code icon} across with its name shown under it, on a raised
     * fill with a hairline edge, so a row of them reads as a set of equal choices rather than a toolbar. For a few
     * actions a window is about, where a word is worth its room. The name is still the accessible name.
     */
    public IconButton tile(Length side, Length icon) {
        this.tile = true;
        node.direction(Direction.COLUMN).size(side, side).gap(Length.rem(0.45f))
                .corner(Length.rem(0.8f)).border(Shape.HAIRLINE, Role.LINE);
        glyph.size(icon);
        label.visible(true).textSize(Type.BODY.times(0.6875f)).wordWrap(false);
        paint();
        return this;
    }

    /** Show {@code text} in a tooltip when the pointer rests on the button: the name, often, with its shortcut. */
    public synchronized IconButton tip(String text) {
        this.tipText = text;
        if (tooltip == null) {
            tooltip = new Tooltip(gui);
            tooltip.attach(node, () -> tipText);
        }
        return this;
    }

    /** The fill under the pointer: {@link Role#SELECTION} by default, {@link Role#DANGER} for a window's close. */
    public IconButton hover(Role role) {
        this.hover = role == null ? Role.SELECTION : role;
        paint();
        return this;
    }

    /** The icon's colour at rest: {@link Role#DIM} by default. */
    public IconButton ink(Role role) {
        this.ink = role == null ? Role.DIM : role;
        paint();
        return this;
    }

    /**
     * Call this button {@code name} on the bus ("play"): its {@link #address()} is the tree's name and this. Not
     * {@link #label(String)}, which is what it is called to the user.
     */
    public IconButton name(String name) {
        this.address.name(name);
        return this;
    }

    /** Where this button is on the bus: what its {@link Button.Pressed} carries. */
    public String address() {
        return address.address();
    }

    /**
     * The widget library's hook on a press, for a widget built from icon buttons: run in the dispatch, and as well as
     * {@link Button#PRESSED} rather than instead. Package-private, because an application hears a button by its
     * message.
     */
    IconButton onPress(Runnable handler) {
        this.onPress = handler == null ? () -> { } : handler;
        return this;
    }

    /**
     * Make this a toggle: it holds on or off, announced as such, and on glows. Pressing it still only publishes the press,
     * {@link Button#PRESSED}, where a {@link Button} that toggles publishes {@link Button#TOGGLED} instead.
     */
    public IconButton toggle(boolean toggle) {
        this.toggle = toggle;
        node.role(toggle ? "togglebutton" : "button");
        paint();
        return this;
    }

    /** Show it on or off. Silent: whoever hears the press decides what it means and calls this. */
    public IconButton on(boolean on) {
        this.on = on;
        paint();
        return this;
    }

    /** Whether it is shown on. */
    public boolean on() {
        return on;
    }

    /** Enable or disable. A disabled button ignores clicks and keys, and leaves the focus order. */
    public IconButton enabled(boolean enabled) {
        this.enabled = enabled;
        gui.focusable(node, enabled);
        gui.cursor(node, enabled ? CursorShape.POINTER : CursorShape.DEFAULT);
        paint();
        return this;
    }

    /**
     * Make this a menu button, as {@link Button#menu} does: a click, Enter or Space drops {@code menu} from the button,
     * each line sends its own message, and a press publishes no {@link Button#PRESSED}. {@link Menu#NONE} undoes it.
     */
    public IconButton menu(Menu menu) {
        this.menu = java.util.Objects.requireNonNull(menu, "menu");
        saysWhatItIs();
        return this;
    }

    /** A press: {@code at} is the click, or null for a key. */
    private void activate(ClickEvent at) {
        Menu drops = menu;
        if (enabled && !drops.isEmpty()) {
            ContextMenu.drop(gui, node, at, drops);
        } else if (enabled) {
            onPress.run();
            gui.bus().publish(Button.PRESSED, new Button.Pressed(address()));
        }
    }

    private void paint() {
        InteractionState s = enabled ? state : InteractionState.NORMAL;
        boolean lit = toggle && on;
        // What the icon does under the pointer and when on is the theme's, as the hover fill is.
        IconEffects icons = gui.theme().icons();
        // A press shows at once, as a step past the hover: pressed and hovered alike, a click had no feedback of its own.
        node.background(s == InteractionState.NORMAL ? (tile ? Role.RAISED : null)
                : s == InteractionState.PRESSED ? hover.at(s) : hover);
        if (tile) {
            label.textColor(!enabled ? Role.FAINT : s == InteractionState.NORMAL ? Role.DIM : Role.INK);
        }
        if (!enabled) {
            glyph.tint(Role.FAINT).glow(0f).weight(0f);
        } else if (lit) {
            glyph.tint(Role.ACCENT).glow(icons.onGlow())
                    .weight(s == InteractionState.NORMAL ? 0f : icons.hoverWeight());
        } else {
            glyph.tint(s == InteractionState.NORMAL ? ink : Role.INK).glow(0f)
                    .weight(s == InteractionState.NORMAL ? 0f : icons.hoverWeight());
        }
    }
}
