package dev.vexelray.gui.widget;

import dev.vexelray.gui.core.spi.Seams;
import sibarum.atchung.Sender;
import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.WindowControls;
import dev.vexelray.gui.core.app.GuiApp;
import dev.vexelray.gui.core.app.Standing;
import dev.vexelray.gui.core.app.WindowSpec;
import dev.vexelray.gui.core.layout.LayoutEnums.AlignItems;
import dev.vexelray.gui.core.layout.LayoutEnums.Justify;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.style.Finish;
import dev.vexelray.gui.core.style.Relief;
import dev.vexelray.gui.core.style.Role;
import dev.vexelray.gui.core.style.Density;
import dev.vexelray.gui.core.style.Type;
import dev.vexelray.gui.core.style.Shape;
import dev.vexelray.gui.core.style.Theme;
import dev.vexelray.os.Decorations;
import dev.vexelray.os.NativeWindow;
import dev.vexelray.os.WindowConfig;
import dev.vexelray.text.TextLayout;
import sibarum.atchung.Atchung;
import sibarum.tactroller.api.Key;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * The application's dialogs: one entity, asked from anywhere, showing one dialog at a time.
 *
 * {@snippet :
 * Modals.install(app, bus, "dialogs", appearance::applyTo);   // once, at the application edge
 * ...
 * Modals.show(Modal.of("Delete file", "This cannot be undone.")
 *         .defaultButton("Delete", this::delete)
 *         .cancelButton("Cancel", () -> { }));            // from any thread, at the point the question arises
 * }
 *
 * <p><b>A real window, because a dialog is a real thing.</b> Each dialog is an OS window owned by the main
 * window, drawn with the same chrome as the rest of the application ({@code Decorations.CLIENT} + {@link
 * TitleBar}), so it looks and behaves identically no matter which window put it up. While it is up, every other
 * window of the application is <b>disabled by the window manager</b> and dimmed
 * ({@link GuiApp#modalWindow}): clicking a blocked window flashes the dialog rather than doing nothing quietly,
 * and the dimming says why. Modality is not the application remembering to ignore events.
 *
 * <p><b>On the application's bus, as a tree of its own.</b> The dialogs own a {@link Gui}, named by the caller,
 * on the bus every other window of the application shares. A tree's topics are named by the tree, so the
 * dialogs' tree neither applies another window's edits nor leaks its own into one. The one topic it hears that is
 * not its own, navigation, is judged where it is published and kept only by a tree with the landmark, and the
 * dialogs hear no widget topic at all; so between two questions, when no dialog is up and its tree runs no frames,
 * nothing collects for it ({@code ModalsSharedBusTest}).
 *
 * <p><b>The application's look reaches it, because it is asked for.</b> A fresh {@code Gui} is
 * {@link Theme#DARK} — so the look has to be handed in or the sentence above is a promise this class cannot keep.
 * {@link #install} takes the application's own appearance seam rather than a {@link Theme}, because how far a
 * window zooms and what colours it resolves are one decision about how it looks: a dialog matching the
 * application's colours but not its zoom is the same defect one step smaller. The framework passes
 * {@code shell.appearance()::applyTo}.
 *
 * <p><b>One at a time, in order.</b> Two worker threads that both decide to ask something do not produce two
 * dialogs fighting over the screen: the second waits ({@link ModalQueue}) and is presented when the first
 * closes. Nothing is dropped and nothing is stacked.
 *
 * <p><b>No class per question.</b> A dialog is a {@link Modal} value — title, message, buttons with actions —
 * so asking costs an expression, not a type. Actions run after its window
 * has been asked to close, so an action may put up the next dialog immediately.
 *
 * <p>The dialog needs input to be clickable, which means the application must have supplied
 * {@link GuiApp#input} — the seam that attaches a device backend to windows the framework opens. Without it the
 * dialog still draws, and its title-bar close button still works (that is the window manager's), but its own
 * buttons hear nothing.
 */
public final class Modals implements AutoCloseable {

    /** Dialog metrics, in the logical pixels {@link WindowConfig} takes. */
    private static final int WIDTH = 460;
    private static final int TITLE_BAR = 32;
    private static final int PADDING = 36;         // the body's padding, top and bottom
    private static final int LINE_HEIGHT = 22;
    private static final int BUTTON_ROW = 60;
    private static final int CHAR_WIDTH = 8;       // rough advance, for guessing where the message wraps
    private static final int BODY_PADDING = 18;    // the body's padding, left and right
    private static final int BUTTON_PADDING = 18;  // a button's padding, left and right
    private static final int BUTTON_GAP = 8;       // between two buttons
    /**
     * A button's height and side padding as the button draws them, zooming with its label: the height the theme gives a
     * one-line control ({@link Density#CONTROL}), and a padding of the dialog's own, wider than any step.
     */
    static final Length BUTTON_H = Density.CONTROL;
    static final Length BUTTON_PAD = Length.rem(BUTTON_PADDING / 16f);

    private static final AtomicReference<Modals> INSTANCE = new AtomicReference<>();

    private final GuiApp app;
    private final ModalQueue queue = new ModalQueue();
    private final AtomicReference<Live> live = new AtomicReference<>();

    // One tree, reused by every dialog. Only one is ever on screen, so a second tree would only ever be a second
    // handler executor and a second set of viewport observers — leaked once per question asked.
    // What changes per dialog is the title, the message and the buttons; the window around them is new each time,
    // because a window cannot be resized to fit a message it has not been given yet.
    private final Gui gui;
    private final TitleBar bar;
    private final Node message;
    /** The severity's icon beside the message: out of the layout for a dialog that names none. */
    private final dev.vexelray.gui.icons.IconView severity;
    private final Node buttonRow;
    /** The buttons of the dialog on screen, released when the next one takes their place. */
    private final List<Node> buttons = new ArrayList<>();

    /** One dialog while it is on screen: its spec, its window once it exists, and whether it is already going. */
    private record Live(Modal modal, AtomicReference<NativeWindow> window, AtomicBoolean dismissed) {
    }

    /**
     * The dialogs' tree, built and themed, and not yet installed or shown. {@code app} may be null for a test that
     * only looks at the tree; nothing here reads it until a dialog is opened.
     */
    Modals(GuiApp app, Atchung bus, String name, Consumer<Gui> appearance) {
        java.util.Objects.requireNonNull(appearance, "appearance: pass dialog -> { } for the library's own look");
        this.app = app;
        this.gui = new Gui(bus, name);
        // The look first, before a single prop is written. Colours no longer need the order — a node holds a
        // role, and the renderer resolves it against whatever theme the tree has when it draws — but what is still
        // read from the theme as the tree is built, an elevation, does.
        appearance.accept(gui);
        this.bar = new TitleBar(gui, WindowControls.NONE, "");
        this.message = gui.text("")
                .width(Length.FILL).height(Length.grow(1))
                .textSize(Type.BODY).textColor(Role.INK)
                .align(TextLayout.HAlign.LEFT, TextLayout.VAlign.TOP);
        this.buttonRow = gui.row()
                .width(Length.FILL).height(Length.AUTO)
                .justify(Justify.END).alignItems(AlignItems.CENTER)
                .gap(Length.dp(BUTTON_GAP))
                .scroll(false, false);
        this.severity = dev.vexelray.gui.icons.IconView.of(gui, null).size(Length.rem(2f));
        severity.node().visible(false);
        // The icon at the top of the message, beside it rather than above: the kind of thing is read first, and
        // the message still has the dialog's whole height.
        Node said = gui.row()
                .width(Length.FILL).height(Length.grow(1))
                .gap(Length.dp(14))
                .alignItems(AlignItems.START)
                .scroll(false, false)
                .children(severity.node(), message);
        Node body = gui.column()
                .width(Length.FILL).height(Length.grow(1))
                .padding(Length.dp(BODY_PADDING)).gap(Length.dp(16))
                .scroll(false, false)
                .children(said, buttonRow);
        gui.root().background(Role.PAGE).children(bar.node(), body);

        // Registered once, not per dialog: a global claim has no node to release it with, so a dialog that
        // claimed Escape on the way up would leave that claim behind on the way down. These read the dialog that
        // is up when the key arrives, which is the same thing and stays one registration.
        Seams.of(gui).shortcut(Key.ESCAPE, () -> {
            Live current = live.get();
            dismiss(current == null ? null : current.modal().cancelButton());
        });
        Seams.of(gui).shortcut(Key.ENTER, () -> {
            Live current = live.get();
            dismiss(current == null ? null : current.modal().defaultButton());
        });
    }

    /**
     * Install the application's dialogs on {@code app}, wearing the application's own look, and make them
     * reachable from the static methods here. Called once, at the application edge; installing again replaces
     * the instance (the previous one's dialogs are left to close on their own; see below for the name).
     *
     * <p>{@code appearance} is handed the dialogs' own {@link Gui} before their tree is built, so whatever it
     * sets is what every dialog resolves its colours and its lengths against. It is the same seam every other
     * window the framework opens goes through, and a dialog is exactly the window that seam was written for:
     * one the framework opens, holding a tree the application never built and its look would otherwise never
     * reach.
     *
     * <p>{@code appearance} is required. An application that has made no decision about how it looks passes
     * {@code dialog -> { }} and gets the library's own look, said in its own code; a null here was that same
     * choice made invisibly, and a forgotten argument read as it — a dark dialog inside a light application, found
     * by looking at one. Refused at install instead.
     *
     * <p>The tree is called {@code name} on {@code bus}, and a name is one open tree's: install again only after
     * {@link #close closing} the instance before, which gives the name back, or under another name.
     *
     * @param bus        the application's bus, which every other window of it shares
     * @param name       the dialogs' tree's name on {@code bus}, as {@link Gui#Gui(Atchung, String)} takes it
     * @param appearance applied to the dialogs' tree before it is built, typically
     *                   {@code shell.appearance()::applyTo}; {@code dialog -> { }} for the library's own look
     * @throws IllegalStateException when another open tree on {@code bus} is already called {@code name}
     */
    public static Modals install(GuiApp app, Atchung bus, String name, Consumer<Gui> appearance) {
        java.util.Objects.requireNonNull(app, "app");
        Modals modals = new Modals(app, bus, name, appearance);
        INSTANCE.set(modals);
        return modals;
    }

    /** The installed instance, or null if {@link #install} has not been called. */
    public static Modals instance() {
        return INSTANCE.get();
    }

    /** Show {@code modal}, or queue it behind the dialog that is up. Callable from any thread. */
    public static void show(Modal modal) {
        Modals modals = INSTANCE.get();
        if (modals == null) {
            throw new IllegalStateException("Modals.install(app, bus, name, appearance) before showing a dialog");
        }
        modals.present(modal);
    }

    /** A message with one "OK" button — the "your export finished" dialog. */
    public static void info(String title, String message) {
        show(Modal.of(title, message).severity(Modal.Severity.INFO).defaultButton("OK"));
    }

    /** Something went wrong, with one "OK" button — the "could not save the file" dialog. */
    public static void error(String title, String message) {
        show(Modal.of(title, message).severity(Modal.Severity.ERROR).defaultButton("OK"));
    }

    /**
     * A yes/no question answered by message: {@code yes} is sent through {@code to} if the user takes the affirmative
     * button, {@code no} if they take Cancel, press Escape, or close the dialog, so "the user did not answer" is
     * answered too, which is the case an application that only handles the yes leaves hanging.
     */
    public static <T> void confirm(String title, String message, String confirmLabel, Sender<T> to, T yes, T no) {
        show(Modal.of(title, message)
                .severity(Modal.Severity.QUESTION)
                .defaultButton(confirmLabel, to, yes)
                .cancelButton("Cancel", to, no));
    }

    /** Show {@code modal} on this instance, or queue it. Callable from any thread. */
    public void present(Modal modal) {
        if (modal == null) {
            throw new IllegalArgumentException("modal must not be null");
        }
        Modal now = queue.offer(modal);
        if (now != null) {
            open(now);
        }
    }

    /** Whether a dialog is on screen right now. */
    public boolean showing() {
        return queue.showing() != null;
    }

    /** How many dialogs are waiting behind the one on screen. */
    public int queued() {
        return queue.queued();
    }

    /**
     * Drop every queued dialog and dismiss the one showing (running nothing), and close the dialogs' tree, which
     * gives its name on the bus back. For shutdown: an application that is closing should not be held up by a
     * question nobody is left to answer.
     */
    @Override
    public void close() {
        queue.clear();
        dismiss(null);
        INSTANCE.compareAndSet(this, null);
        gui.close();
    }

    /** The dialogs' tree, for a test that looks at it without a window. */
    Gui tree() {
        return gui;
    }

    // --- one dialog ---

    /** Put {@code modal}'s content into the shared tree and ask the host for a window to show it in. Any thread. */
    private void open(Modal modal) {
        Live current = new Live(modal, new AtomicReference<>(), new AtomicBoolean());
        live.set(current);

        // Nothing to repaint before the next dialog: the page and the message hold roles, not the colours they
        // resolved to, so a theme given to this tree after it was built reaches them without being written again.
        bar.title(modal.title());
        // What it is, named by its title, so a script says dialog "Unsaved changes" rather than knowing which window
        // the question opened in (docs/plans/otter.md §3.7 rule 3); a screen reader is told the same.
        gui.root().role("dialog").name(modal.title());
        message.text(modal.message());
        Modal.Severity kind = modal.severity();
        severity.icon(kind.icon()).tint(kind.tone());
        severity.node().visible(kind.icon() != null);
        for (Node old : buttons) {
            gui.releaseNode(old);   // the previous dialog's handlers go with its buttons
            old.remove();
        }
        buttons.clear();
        for (Modal.Button b : modal.buttons()) {
            Node node = button(b);
            buttons.add(node);
            buttonRow.append(node);
        }

        WindowConfig config = WindowConfig.of(modal.title(), width(modal), height(modal))
                .decorations(Decorations.CLIENT);
        app.requestWindow(WindowSpec.of(config, gui)
                // Above every window of the application, always: a modal the user can click behind the window it
                // is blocking is a trap — the application stops responding and the reason for it is out of sight.
                .standing(Standing.SATELLITE)
                .onCreated(window -> {
                    current.window().set(window);
                    bar.controls(WindowControls.of(window));   // the chrome commands *this* window
                    app.modalWindow(window);                   // and everything else stops taking input
                })
                // The window closing is the one place every route converges: a button, Escape, the title bar's
                // close, Alt+F4, the owner going away. Two things have to happen here or an application can be
                // left stuck: the queue advances (so a question asked behind this one is still asked), and a
                // dialog that went away without a button being chosen answers as Cancel — otherwise closing a
                // "save before quitting?" dialog from its title bar would leave the close request unanswered
                // and the application unable to quit at all.
                .onClosed(() -> {
                    live.compareAndSet(current, null);
                    if (current.dismissed().compareAndSet(false, true)) {
                        run(modal.cancelButton());
                    }
                    Modal next = queue.next();
                    if (next != null) {
                        open(next);
                    }
                }));
    }

    /**
     * Dismiss the dialog that is up, running {@code chosen}'s action if there is one. Idempotent per dialog: the
     * user can press Escape while a button click is already in flight, and only the first answer counts.
     */
    private void dismiss(Modal.Button chosen) {
        Live current = live.get();
        if (current == null || !current.dismissed().compareAndSet(false, true)) {
            return;
        }
        NativeWindow window = current.window().get();
        if (window != null) {
            window.requestClose();   // the ordinary route: the loop tears it down and onClosed advances the queue
        }
        run(chosen);
    }

    /**
     * Send a chosen button's message, after the dialog's close has been asked for, so whoever puts up the next dialog
     * on hearing it does not race this window's teardown.
     */
    private void run(Modal.Button chosen) {
        if (chosen != null) {
            chosen.press();
        }
    }

    /** One dialog button: the default one accented, the rest quiet, all of them dismissing the dialog. */
    private Node button(Modal.Button spec) {
        Node b = buttonNode(gui, spec);
        Seams.of(gui).onClick(b, () -> dismiss(spec));
        return b;
    }

    /** How a dialog button looks and responds to the pointer, without the dialog it dismisses: what a test can build. */
    static Node buttonNode(Gui gui, Modal.Button spec) {
        // One role for the whole button, whatever the pointer is doing: the default button is a filled control, the
        // rest are panels, and hover/press are the theme shading each of those -- not six more colours to pick.
        Role fill = spec.isDefault() ? Role.ACTION : Role.PANEL;
        Role label = spec.isDefault() ? Role.ON_ACTION : Role.INK;
        // Its height and its side padding are its label's, so rem with it: they were dp around a rem label, and two
        // steps of zoom put the label's lower half outside the button. 32 and BUTTON_PADDING at 100%, as before.
        // A button to whoever reads the tree, named by its label as every button is: without the role it was a bare
        // text, which find button and a screen reader passed over.
        Node b = gui.text(spec.label())
                .role("button")
                .height(BUTTON_H)
                .padding(Length.ZERO, BUTTON_PAD)
                .background(fill)
                .corner(Shape.LARGE)
                .border(Shape.STROKE, Role.LINE)
                .textSize(Type.BODY.times(0.95f)).textColor(label)
                .align(TextLayout.HAlign.CENTER, TextLayout.VAlign.MIDDLE)
                .lit(Finish.LIT).elevation(gui.theme().elevation(Relief.CONTROL));
        Seams.of(gui).onState(b, state -> {
            b.background(fill.at(state));
            b.elevation(gui.theme().elevation(Relief.CONTROL, state));
        });
        return b;
    }

    /**
     * The dialog's width: what it asked for; or one that reads comfortably for a sentence or two, widened to its
     * buttons when they need more. A button row wider than its window runs off the edge, and the button that falls
     * off is usually the cancel, which is the one the user may most want.
     */
    static int width(Modal modal) {
        return modal.width() > 0 ? modal.width() : Math.max(WIDTH, buttonsWidth(modal));
    }

    /**
     * A guess at the width the buttons need, made the way {@link #height} guesses the message, and for the same reason:
     * nothing is measured before the window exists. Each label at the average advance plus its padding and border, the
     * gaps between them, and the body's padding either side.
     */
    static int buttonsWidth(Modal modal) {
        java.util.List<Modal.Button> buttons = modal.buttons();
        int w = 2 * BODY_PADDING + Math.max(0, buttons.size() - 1) * BUTTON_GAP;
        for (Modal.Button b : buttons) {
            w += b.label().length() * CHAR_WIDTH + 2 * BUTTON_PADDING + 2;
        }
        return w;
    }

    /**
     * The dialog's height: what it asked for, or enough for the message it carries. A guess — the text is not
     * measured until the window exists, and a window cannot be created after it is drawn — so it counts explicit
     * line breaks and estimates wrapping from an average advance. Wrong by a line either way is a little empty
     * space or a little scrolling, and {@link Modal#size} is there for the dialog that cannot tolerate either.
     */
    private static int height(Modal modal) {
        if (modal.height() > 0) {
            return modal.height();
        }
        int perLine = Math.max(1, (width(modal) - 2 * BODY_PADDING) / CHAR_WIDTH);
        int lines = 0;
        for (String paragraph : modal.message().split("\n", -1)) {
            lines += Math.max(1, (paragraph.length() + perLine - 1) / perLine);
        }
        return TITLE_BAR + PADDING + Math.max(1, lines) * LINE_HEIGHT + BUTTON_ROW;
    }
}
