package dev.vexelray.gui.widget;

import dev.vexelray.gui.core.Addressed;
import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.input.InteractionState;
import dev.vexelray.gui.core.layout.LayoutEnums.AlignItems;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.spi.Clock;
import dev.vexelray.gui.core.spi.Seams;
import dev.vexelray.gui.core.style.Relief;
import dev.vexelray.gui.core.style.Role;
import dev.vexelray.gui.core.style.Density;
import dev.vexelray.gui.core.style.Shape;
import dev.vexelray.gui.core.style.Type;
import dev.vexelray.gui.icons.Icon;
import sibarum.atchung.Topic;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Short notices that come and go on their own, stacked in the window's bottom-right corner: <i>Saved</i>, <i>Copied 3
 * files</i>, <i>Deleted "draft.txt"</i> with an <i>Undo</i>. Non-modal: no scrim, nothing blocked, and the page under
 * the stack is the page as it was.
 *
 * <pre>{@code
 * Toasts toasts = new Toasts(gui).name("notices");
 * toasts.show(Toasts.Toast.of("saved", "Saved"));
 * toasts.show(Toasts.Toast.of("deleted", "Deleted draft.txt").action("Undo"));
 * gui.hear(..., Toasts.ACTED, ...)                 // the Undo pressed: Acted(address, "deleted")
 * }</pre>
 *
 * <h2>Ordering is {@link ModalQueue}'s problem with room for more</h2>
 *
 * At most {@link #room} on show (three unless told), first asked first shown, the rest waiting in order; one that goes
 * makes room for the next ({@link ToastQueue}). A toast shown under a key already on show or waiting replaces that one's
 * words where it is, rather than stacking a second <i>Saved</i> under the first, and starts its time again.
 *
 * <h2>Nothing moves because of the pointer</h2>
 *
 * The newest toast goes on <em>top</em>, and the stack is anchored by its bottom edge, so an arrival moves no toast
 * already on show. While the pointer is over the stack it is <b>held</b>: every toast's time stops where it is, and
 * nothing new goes on show, so nothing under the pointer leaves, slides or appears while it rests there. The pointer
 * leaving gives each toast back what it had left, never less than {@link #RESUME_FLOOR}, so the stack does not empty
 * the instant a reader looks away. A press (the action, the close) is the user's own act and does change the stack.
 * Nothing on a toast grows or appears on hover: its buttons are always there.
 *
 * <h2>Time is the tree's clock's</h2>
 *
 * A timeout is a {@link Clock#after} on the tree's clock, named {@code "toast: <key>"}, never a timer or a thread of
 * this widget's. So a toast waiting to go is what the clock is busy with, under that name, and an automation
 * {@code settle} either waits it out or says it refused for {@code toast: saved}; it cannot be held forever, since a
 * held toast has no wait on the clock at all and a timed one's is bounded. With no clock, or one that keeps no
 * schedule, a timed toast stays until it is dismissed, which is the honest fallback: a notice that vanished at once
 * would never have been read.
 *
 * <h2>Arriving and leaving are the window's motion</h2>
 *
 * A toast is appended and removed; how it fades in and out is the {@code EnterMotion}/{@code ExitMotion} the host put
 * on the window, which is also where reduced motion is honoured. This widget times no fade of its own.
 *
 * <p>Every toast is a {@code status}: advisory, and read without being focused, as the semantic read model's word for a
 * live region says. The stack is {@code toasts}. Safe from any thread.
 */
public final class Toasts {

    /** A toast's action pressed: every press, in order. Carries the stack's {@link #address()} and the toast's key. */
    public static final Topic<Acted> ACTED = Addressed.edge(Acted.class);

    /** The stack at {@code toasts} had the action on the toast called {@code key} pressed. */
    public record Acted(String toasts, String key) implements Addressed {
        @Override
        public Object address() {
            return toasts;
        }
    }

    /** How long a toast stays when it says nothing about it. */
    public static final Duration TIMEOUT = Duration.ofSeconds(5);

    /** The least a toast is given back when the pointer leaves the stack. */
    public static final Duration RESUME_FLOOR = Duration.ofMillis(1500);

    /**
     * What one toast says: a {@code key} the application knows it by (what {@link Acted} carries and
     * {@link #dismiss} takes), the {@code message}, at most one {@code action} (null for none), and how long it stays
     * on show ({@code null}: until it is dismissed).
     */
    public record Toast(String key, String message, String action, Duration timeout) {

        public Toast {
            Objects.requireNonNull(key, "key");
            Objects.requireNonNull(message, "message");
            if (timeout != null && (timeout.isZero() || timeout.isNegative())) {
                throw new IllegalArgumentException("a toast stays for some time: " + timeout);
            }
        }

        /** {@code message} under {@code key}, with no action, for {@link #TIMEOUT}. */
        public static Toast of(String key, String message) {
            return new Toast(key, message, null, TIMEOUT);
        }

        /** This toast with one action, labelled {@code label} (<i>Undo</i>); its press is {@link #ACTED}. */
        public Toast action(String label) {
            return new Toast(key, message, label, timeout);
        }

        /** This toast, staying for {@code stays}. */
        public Toast timeout(Duration stays) {
            return new Toast(key, message, action, Objects.requireNonNull(stays, "stays"));
        }

        /** This toast, staying until it is dismissed. */
        public Toast sticky() {
            return new Toast(key, message, action, null);
        }
    }

    /**
     * The stack's own (docs/reference/theming.md, "what stays a literal"): room from the window's edges, which holds its
     * size under zoom as chrome does, and is wider than any padding step.
     */
    private static final Length MARGIN = Length.dp(16);
    private static final Length WIDTH = Length.rem(22f);

    private final Gui gui;
    private final Node stack;
    private final WidgetName name;
    private final ToastQueue<Card> queue = new ToastQueue<>(3);
    /** Every toast on show or waiting, in the order asked. Guarded by this. */
    private final List<Card> cards = new ArrayList<>();
    /** Whether the stack has been put in the tree. Guarded by this. */
    private boolean attached;

    /** An empty stack on {@code gui}; it puts itself in the tree the first time it has something to show. */
    public Toasts(Gui gui) {
        this.gui = Objects.requireNonNull(gui, "gui");
        // Anchored bottom-right: a float asked at the far corner is kept inside its parent, so it sits in the corner
        // whatever its size, and grows upward. The margin is the stack's own padding, so it is part of what the pointer
        // holds, and hit-inert while the stack is empty, so an empty stack takes no click from the page under it.
        this.stack = gui.column().role("toasts")
                .floatAt(Length.percent(100f), Length.percent(100f))
                .width(WIDTH)
                .padding(MARGIN)
                .gap(Length.rem(0.5f))
                .scroll(false, false)
                .hitInert(true);
        this.name = new WidgetName(gui, "toasts", stack);
        Seams.of(gui).onState(stack, this::pointer);
    }

    /** The stack, for a test or an agent to address. It places itself; an application does not put it anywhere. */
    public Node node() {
        return stack;
    }

    /** Call this stack {@code name} in its tree: its {@link #address()} is the tree's name and this. */
    public Toasts name(String name) {
        this.name.name(name);
        return this;
    }

    /** Where this stack is on the bus: what its {@link Acted} carries. */
    public String address() {
        return name.address();
    }

    /** How many toasts may be on show at once, at least one. More wait their turn. */
    public synchronized Toasts room(int room) {
        queue.room(room).forEach(this::present);
        return this;
    }

    /** Show {@code toast}, or queue it behind those already on show, or say it again in place of its key's last. */
    public synchronized Toasts show(Toast toast) {
        Objects.requireNonNull(toast, "toast");
        Card same = card(toast.key());
        if (same != null) {
            same.say(toast);
            long stays = toast.timeout() == null ? -1L : toast.timeout().toNanos();
            if (same.onShow && !queue.held()) {
                same.arm(stays);
            } else {
                same.left = stays;   // held, or waiting: its time starts again when it next runs
            }
            return this;
        }
        Card card = new Card(toast);
        cards.add(card);
        if (queue.offer(card)) {
            present(card);
        }
        return this;
    }

    /** Take the toast called {@code key} away, on show or waiting. Nothing if there is none. */
    public synchronized Toasts dismiss(String key) {
        Card card = card(key);
        if (card != null) {
            leave(card);
        }
        return this;
    }

    /** The keys of the toasts on show, oldest first. */
    public synchronized List<String> showing() {
        List<String> keys = new ArrayList<>();
        for (Card c : queue.showing()) {
            keys.add(c.toast.key());
        }
        return keys;
    }

    /** How many toasts wait for room. */
    public int waiting() {
        return queue.waiting();
    }

    /** Whether the pointer is holding the stack still. */
    public boolean held() {
        return queue.held();
    }

    // --- the stack -------------------------------------------------------------------------------------------------

    private Card card(String key) {
        for (Card c : cards) {
            if (c.toast.key().equals(key)) {
                return c;
            }
        }
        return null;
    }

    /** Put {@code card} on show, on top, and start its time. Under this. */
    private void present(Card card) {
        if (!attached) {
            attached = true;
            gui.root().append(stack);
        }
        card.onShow = true;
        stack.hitInert(false);
        stack.insert(card.node, 0);
        Duration t = card.toast.timeout();
        card.arm(t == null ? -1L : t.toNanos());
    }

    /** {@code card} goes, from the stack or the queue; whatever was waiting for its room goes on show. Under this. */
    private void leave(Card card) {
        cards.remove(card);
        card.disarm();
        if (card.onShow) {
            card.onShow = false;
            card.node.remove();
        }
        for (Card next : queue.gone(card)) {
            present(next);
        }
        if (queue.showing().isEmpty()) {
            // Nothing left to rest on: an empty stack takes no pointer, and so holds nothing either. Its hover may
            // never be told it ended, since the pointer now reaches what is under it.
            stack.hitInert(true);
            for (Card next : queue.release()) {
                present(next);
            }
        }
    }

    /** The pointer over the stack holds it; leaving lets it go. GUI thread. */
    private synchronized void pointer(InteractionState state) {
        if (state == InteractionState.NORMAL) {
            if (!queue.held()) {
                return;
            }
            List<Card> now = queue.release();
            long floor = RESUME_FLOOR.toNanos();
            for (Card c : queue.showing()) {
                if (!now.contains(c) && c.toast.timeout() != null) {
                    c.arm(Math.max(floor, c.left));
                }
            }
            now.forEach(this::present);
        } else if (!queue.held()) {
            queue.hold();
            for (Card c : queue.showing()) {
                c.pause();
            }
        }
    }

    private synchronized void expired(Card card, int armed) {
        if (card.armed == armed && cards.contains(card)) {
            leave(card);
        }
    }

    private void acted(Card card) {
        String key;
        synchronized (this) {
            if (!cards.contains(card)) {
                return;
            }
            key = card.toast.key();
            leave(card);
        }
        gui.bus().publish(ACTED, new Acted(name.address(), key));
    }

    /** One toast's nodes and time. Every field is guarded by the {@link Toasts}. */
    private final class Card {

        Toast toast;
        final Node node;
        final Node text;
        final Button action;
        boolean onShow;
        /** Which wait is the live one; a cancelled wait that runs anyway finds another number and does nothing. */
        int armed;
        /** What cancels the wait on the clock, or null while there is none. */
        Runnable cancel;
        /** The clock's time the wait ends at, and what was left when the stack was last held, in ns. */
        long due;
        long left;

        Card(Toast toast) {
            this.toast = toast;
            this.text = gui.text(toast.message())
                    .textSize(Type.BODY.times(0.875f))
                    .textColor(Role.INK)
                    .width(Length.grow(1f));
            this.action = new Button(gui, toast.action() == null ? "" : toast.action())
                    .kind(Button.Kind.GHOST)
                    .onPress(() -> acted(this));
            action.node().visible(toast.action() != null);
            Node close = new IconButton(gui, Icon.CLOSE, "Dismiss")
                    .size(Length.rem(1.5f), Length.rem(0.875f))
                    .ink(Role.FAINT)
                    .onPress(() -> dismiss(this.toast.key()))
                    .node();
            this.node = gui.row().role("status")
                    .width(Length.percent(100f))
                    .alignItems(AlignItems.CENTER)
                    .gap(Length.rem(0.5f))
                    .padding(Density.LARGE, Density.LARGE)
                    .scroll(false, false)
                    .background(Role.RAISED)
                    .corner(Shape.LARGE)
                    .border(Shape.HAIRLINE, Role.EDGE)
                    .elevation(gui.theme().elevation(Relief.FLOATING))
                    .children(text, action.node(), close);
        }

        /** Say {@code next} in place of what this card said. */
        void say(Toast next) {
            this.toast = next;
            text.text(next.message());
            action.label(next.action() == null ? "" : next.action());
            action.node().visible(next.action() != null);
        }

        /** Start this card's wait over {@code nanos}, replacing any; negative is none (until dismissed). */
        void arm(long nanos) {
            disarm();
            if (nanos < 0L) {
                return;
            }
            Clock clock = Seams.of(gui).clock();
            if (clock == null) {
                return;   // no clock: the toast stays until it is dismissed (see the class)
            }
            int mine = ++armed;
            left = nanos;
            due = clock.nanos() + nanos;
            cancel = clock.after("toast: " + toast.key(), Duration.ofNanos(nanos), () -> expired(this, mine));
        }

        /** Stop the wait and keep what was left of it. */
        void pause() {
            if (cancel == null) {
                return;
            }
            Clock clock = Seams.of(gui).clock();
            left = clock == null ? left : Math.max(0L, due - clock.nanos());
            disarm();
        }

        void disarm() {
            armed++;
            Runnable c = cancel;
            cancel = null;
            if (c != null) {
                c.run();
            }
        }
    }
}
