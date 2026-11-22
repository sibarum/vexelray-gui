package dev.vexelray.gui.keymap;

import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.input.ClaimScope;
import dev.vexelray.gui.core.input.Shortcut;
import dev.vexelray.gui.core.input.Trigger;
import dev.vexelray.gui.core.spi.Seams;

import java.util.List;

/**
 * One thing the application can do from the keyboard, by name: {@code file.save}, "Save". Declared on a
 * {@link Keymap} with its default chords, handled with {@link #on}, and from then on reached by whatever chords
 * the user has given it — the handler never learns which, and never has to be told when they change.
 *
 * <p>The id is the stable part: it is what a settings file stores, so renaming the label is free and renaming
 * the id forgets the user's choice. Ids are dotted words — {@code [A-Za-z0-9._-]}.
 *
 * <p><b>Where it applies.</b> An action applies application-wide unless {@link #within} says otherwise, which is
 * how a chord is rebindable while still meaning one thing in an editor and another outside it: the claim is made
 * on the node at the scope given, so it outranks and is outranked exactly as the node's own claims are. Two
 * actions in one place never share a chord ({@link Keymap#bind}); in different places they may, and the narrower
 * one wins while it applies, as every claim does.
 *
 * <p><b>A hold is an action of its own kind</b> ({@link Keymap#hold}): its chords hold a hold from their press to their
 * own release, and it sends nothing; its state is on {@code Hold.HELD} (docs/plans/hold.md §6.1). It shares places,
 * the invariant and the stored file with every other action; only keys reach it, and the palette does not offer it.
 */
public final class Action {

    private final Keymap keymap;
    private final String id;
    private final String label;
    private final List<Trigger> defaults;
    /** Whether this is a hold: its chords hold a hold rather than run a command. */
    private final boolean hold;
    private volatile Runnable handler;
    private volatile Keymap.Context context = Keymap.Context.APPLICATION;

    Action(Keymap keymap, String id, String label, List<Trigger> defaults, boolean hold) {
        this.keymap = keymap;
        this.id = id;
        this.label = label;
        this.defaults = defaults;
        this.hold = hold;
    }

    /** The stable name, the one a settings file stores. */
    public String id() {
        return id;
    }

    /** What a person calls it. */
    public String label() {
        return label;
    }

    /** The chords the application gave it. */
    public List<Trigger> defaults() {
        return defaults;
    }

    /** The chords that reach it now — the user's, where they changed them, otherwise the defaults. */
    public List<Trigger> chords() {
        return keymap.chords(this);
    }

    /** Whether the user has changed this action's chords, so there is something for a reset to undo. */
    public boolean customized() {
        return keymap.overrides().value().has(id);
    }

    /**
     * Whether this is a hold ({@link Keymap#hold}): its chords are meant to be kept down, and it sends nothing. An editor
     * marks its row so; the palette, which has no release, leaves it out.
     */
    public boolean holds() {
        return hold;
    }

    /**
     * What it does, as a message: pressing one of its chords sends {@code message} through {@code to}. The form for an
     * application's actions (vexelray-framework's {@code docs/threading.md}, T7.5): the chords are declared, the
     * dispatcher decides who a chord reaches, and what leaves is the message. Until an action says what it does its
     * chords are not claimed at all, so a declared but unimplemented action never swallows a key.
     *
     * @throws IllegalStateException on a hold, which sends nothing: its state is on {@code Hold.HELD}
     */
    public <T> Action sends(sibarum.atchung.Sender<T> to, T message) {
        java.util.Objects.requireNonNull(to, "to");
        java.util.Objects.requireNonNull(message, "message");
        return on(() -> to.send(message));
    }

    /**
     * What it does, in code: the keymap's own form, which {@link #sends} is built on. Runs during the frame, like every
     * claim, so it is not an application's (vexelray-framework's threading.md, T7.2). Until an action has a handler its
     * chords are not claimed at all, so a declared but unimplemented action never swallows a key.
     */
    Action on(Runnable handler) {
        if (hold) {
            throw new IllegalStateException("'" + id + "' is a hold: it sends nothing, and its state is heard on "
                    + "Hold.HELD at gui.address(\"" + id + "\")");
        }
        this.handler = handler;
        keymap.sync();
        return this;
    }

    /**
     * Apply only where {@code node} is — while it holds focus ({@link ClaimScope#FOCUSED}), while it is in the
     * tree ({@link ClaimScope#VISIBLE}) — rather than application-wide. The claim is the node's, in {@code gui},
     * so it ranks exactly as that node's own claims do; and rebinding releases the node's claim on the old chord.
     *
     * @throws IllegalStateException if another action already defaults to one of this one's chords there
     */
    public Action within(Gui gui, Node node, ClaimScope scope) {
        Keymap.Context next = new Keymap.Context(gui, node, scope);
        keymap.relocate(this, next);
        return this;
    }

    /**
     * Run the handler now, as its chord would — for the menu item or button that does the same thing. A hold has none,
     * and this does nothing for one: a hold is held, and a button holds it with {@code Button.holds}.
     */
    public void run() {
        Runnable h = handler;
        if (h != null) {
            h.run();
        }
    }

    /** Whether its chords are claimed: a command once it has a handler, a hold from the start, as it needs none. */
    boolean handled() {
        return hold || handler != null;
    }

    /**
     * Whether {@code chord} can reach this action: any trigger reaches a command, and only a key reaches a hold. A
     * touchpad gesture is over the moment it is recognised, so it has no release to end a hold with.
     */
    boolean reachedBy(Trigger chord) {
        return !hold || chord instanceof Shortcut;
    }

    /** Claim {@code chord} for this action on {@code node} in {@code gui}: a command, or a holder of its hold. */
    void claim(Gui gui, Node node, ClaimScope scope, Trigger chord) {
        if (hold) {
            Seams.of(gui).claimHold(node, (Shortcut) chord, scope, gui.address(id));   // reachedBy kept it a key
        } else {
            Seams.of(gui).claim(node, chord, scope, this::run);
        }
    }

    /** End this hold for the person in {@code gui}, wherever it is held there: the keymap was paused. */
    void cancel(Gui gui) {
        if (hold) {
            Seams.of(gui).cancelHold(gui.address(id));
        }
    }

    Keymap.Context context() {
        return context;
    }

    void context(Keymap.Context context) {
        this.context = context;
    }

    @Override
    public String toString() {
        return id;
    }
}
