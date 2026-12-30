package dev.vexelray.gui.widget;

import sibarum.atchung.Topic;
import dev.vexelray.gui.core.Addressed;
import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.layout.LayoutEnums.AlignItems;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.layout.SemanticSnapshot;
import dev.vexelray.gui.core.model.SemanticNode;
import dev.vexelray.gui.core.nav.Address;
import dev.vexelray.gui.core.spi.Seams;
import dev.vexelray.gui.core.style.Role;
import dev.vexelray.gui.core.style.Type;
import dev.vexelray.gui.core.style.Density;
import dev.vexelray.gui.core.text.Ellipsis;
import dev.vexelray.gui.core.text.TextMetrics;
import dev.vexelray.gui.icons.Icon;
import dev.vexelray.gui.icons.IconView;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Where you are, as a chain you can step back along: {@code This PC > Users > james > Downloads}.
 *
 * <h2>A projection, not a state</h2>
 * The breadcrumb owns nothing. It is handed the chain from the root to the current place — {@link #path} — and
 * draws it; the application owns which place that is, so a breadcrumb cannot disagree with the tree or the list
 * beside it. Every ancestor is a {@linkplain Button.Kind#GHOST ghost button}, which is what makes each one
 * reachable from the keyboard for free; the last is plain text, because the place you are already in is not an
 * action. Where a press means <em>choose from here</em> rather than <em>go there</em>, it is one:
 * {@link #currentPressable}.
 *
 * <h2>Long paths collapse from the left</h2>
 * Past {@link #maxSegments} the oldest ancestors are replaced by one ellipsis that navigates to the nearest of
 * them. The rule is a count and not a measurement, on purpose: a bar that measured its own width would re-decide
 * what it shows as the window moved, and a path whose leading segments come and go under a resizing pointer is
 * the movement the standing rule forbids. The item type is the caller's — a {@code Path}, a record, a string — and
 * comes back untouched in {@link #NAVIGATED}, which carries the bar's {@link #address() address}
 * (vexelray-framework's {@code docs/threading.md}, T3.8).
 *
 * <p>A bar whose owner offers another way to the hidden ancestors (a field to type the path in, say) can drop them
 * with no ellipsis at all: {@link #ellipsis(boolean) ellipsis(false)}.
 *
 * <h2>A narrow bar cuts names, the furthest first</h2>
 * Given less room than its names need, the bar shortens them rather than losing its end, the place you are: the
 * ancestor furthest away first, down to a few letters, then the next, and the current place last. No segment comes or
 * goes for it, so nothing jumps under a resize. Where a name is cut is {@link #cut}'s to say, its end unless told, and
 * a name that was cut is whole in a tooltip. The bar has to be told its room to be short of it: put it in a row that
 * is, or give it a width.
 *
 * <h2>Each segment has the menu its item has anywhere</h2>
 * The {@link #action actions} declared on the bar are offered on every segment's menu, the current place's too, each
 * about that segment's item, and {@link #hides} leaves out those that do not apply to one. Choosing one publishes
 * {@link Chosen} on {@link #CHOSEN}, as a tree's or a list's row menu does, so an application that offers a folder's
 * menu on its rows offers the same one here.
 */
public final class Breadcrumb<T> {

    /** A click on an ancestor, or Enter on a focused one: where to go. Every one, in order. */
    public static final Topic<Navigated> NAVIGATED = Addressed.edge(Navigated.class);

    /** The bar at {@code breadcrumb} asked to go to {@code item}. */
    public record Navigated(String breadcrumb, Object item) implements Addressed {
        @Override
        public Object address() {
            return breadcrumb;
        }
    }

    /** One of the bar's {@link #action actions} chosen from a segment's menu, with that segment's item. */
    public static final Topic<Chosen> CHOSEN = Addressed.edge(Chosen.class);

    /**
     * The user chose the {@link MenuAction} {@code action} from the menu of the segment for {@code item} on the bar at
     * {@code at}: what {@link #CHOSEN} carries, addressed to the bar.
     */
    public record Chosen(String at, String action, Object item) implements Addressed {
        public Chosen {
            java.util.Objects.requireNonNull(at, "at");
            java.util.Objects.requireNonNull(action, "action");
            java.util.Objects.requireNonNull(item, "item");
        }

        @Override
        public Object address() {
            return at;
        }
    }

    private final Gui gui;
    private final Function<T, String> label;
    private final MenuActions actions = new MenuActions();
    /** The actions a segment's item leaves off its menu, asked at each right click. */
    private volatile Function<? super T, Set<String>> hides = item -> Set.of();
    /** Whether hidden ancestors are stood for by an ellipsis, or dropped. */
    private volatile boolean ellipsis = true;
    /** The least an ancestor is cut to: its sides, a few letters and the ellipsis. */
    private static final Length LEAST = Length.rem(3f);
    /** The least the current place is cut to: more, since it is the one that matters. */
    private static final Length LEAST_CURRENT = Length.rem(5f);

    /** Where a name too long for its room is cut. */
    private volatile Ellipsis cut = Ellipsis.END;
    /** Whether the current place is a button too. */
    private volatile boolean currentPressable;
    /** Says a cut name whole. */
    private final Tooltip whole;
    private final Node bar;
    private final List<Node> built = new ArrayList<>();
    private final List<Button> buttons = new ArrayList<>();
    private IconButton overflow;
    private final WidgetName name;
    private volatile int maxSegments = 6;
    private List<T> chain = List.of();
    /** What a press goes on to do after publishing: nothing, unless this is a {@link #following} projection. */
    private volatile Consumer<T> go = item -> { };

    /** An empty breadcrumb; {@code label} says how an item reads. */
    public Breadcrumb(Gui gui, Function<T, String> label) {
        this.gui = gui;
        this.label = label;
        this.bar = gui.row().role("navigation")
                .alignItems(AlignItems.CENTER)
                .gap(Length.rem(0.15f))
                .scroll(false, false);
        this.name = new WidgetName(gui, "breadcrumb", bar);
        this.whole = new Tooltip(gui);
    }

    /** The node to place in a layout. */
    public Node node() {
        return bar;
    }

    /** How many segments show before the oldest collapse into an ellipsis. At least two. */
    public synchronized Breadcrumb<T> maxSegments(int max) {
        this.maxSegments = Math.max(2, max);
        rebuild();
        return this;
    }

    /**
     * Whether the ancestors past {@link #maxSegments} are stood for by an ellipsis that goes to the nearest of them
     * (the default), or dropped, for a bar beside which there is another way to them.
     */
    public synchronized Breadcrumb<T> ellipsis(boolean shown) {
        this.ellipsis = shown;
        rebuild();
        return this;
    }

    /**
     * Where a name is cut when the bar is short of room, every segment's alike: {@link Ellipsis#END} (the default) keeps
     * its start, {@link Ellipsis#START} its end, and {@link Ellipsis#MIDDLE} both.
     */
    public synchronized Breadcrumb<T> cut(Ellipsis where) {
        this.cut = java.util.Objects.requireNonNull(where, "where");
        rebuild();
        return this;
    }

    /**
     * Whether the current place is a button as its ancestors are, publishing {@link Navigated} with its item: for a bar
     * whose press opens something at a place, where opening it here means something. Off by default.
     */
    public synchronized Breadcrumb<T> currentPressable(boolean pressable) {
        if (pressable != currentPressable) {
            this.currentPressable = pressable;
            rebuild();
        }
        return this;
    }

    /**
     * Offer {@code action} on every segment's menu, about that segment's item. Choosing it publishes {@link Chosen}
     * on {@link #CHOSEN}; nothing else happens.
     *
     * @throws IllegalArgumentException when another action already has its id
     */
    public Breadcrumb<T> action(MenuAction action) {
        actions.add(action);
        ContextMenu.presentOn(gui);   // installs a presenter on the tree if there is none, so the menu is shown
        return this;
    }

    /** Which actions' ids the segment for an item leaves off its menu: asked at each right click, so it may change. */
    public Breadcrumb<T> hides(Function<? super T, Set<String>> hidden) {
        this.hides = java.util.Objects.requireNonNull(hidden, "hidden");
        return this;
    }

    /** Call this bar {@code name} in its tree ("path"): its {@link #address()} is the tree's name and this. */
    public Breadcrumb<T> name(String name) {
        this.name.name(name);
        return this;
    }

    /** Where this bar is on the bus: what its {@link Navigated} carries. */
    public String address() {
        return name.address();
    }

    private void navigated(T item) {
        gui.bus().publish(NAVIGATED, new Navigated(name.address(), item));
        go.accept(item);
    }

    // --- a projection of the read model ----------------------------------------------------------------------------

    /**
     * A breadcrumb that follows the keyboard: the {@linkplain Gui#landmark landmarks} the focused node is inside, from
     * the root down, read from the semantic read model and nothing else. Each is an {@link Address}, labelled with its
     * node's derived name, or with the landmark itself where the node has none; pressing one publishes
     * {@link #NAVIGATED} and goes there ({@link Gui#navigate(Address)}), which reveals it and gives it the keyboard.
     *
     * <p><b>Built to answer whether the read model is enough for this</b> (todo.md §4.6), and it is, with three things
     * the model left to the projection:
     *
     * <ul>
     *   <li><b>Focus inside the bar is not a place.</b> Tabbing to one of its own buttons would make the chain the
     *       bar's own ancestors and rebuild it under the key that is on it; focus that is in the bar, or nowhere (a
     *       click on the page's background), leaves the chain where it was.</li>
     *   <li><b>The snapshot names no focused node.</b> It is a field on each node, so finding it is a scan; the node
     *       focused last time is asked first, which makes the common snapshot (focus unchanged) one lookup and a walk
     *       up its ancestors.</li>
     *   <li><b>A landmark is an identifier, not a label, and a container has no name of its own.</b> A landmarked
     *       container's derived name is the run-on text of what it holds, to two levels (semantic-read-model.md §4):
     *       the demo's settings panel reads <i>Account Journal</i>, its two captions joined. Where that is empty
     *       the segment reads as the landmark string the application wrote ({@code status.settings.journal}).
     *       Neither is the label a person would give the place; the model has no field for one.</li>
     * </ul>
     *
     * The chain is rebuilt only when it changes, so a frame that moves nothing costs the walk and no node.
     */
    public static Breadcrumb<Address> following(Gui gui) {
        Map<Address, String> labels = new ConcurrentHashMap<>();
        Breadcrumb<Address> crumbs = new Breadcrumb<>(gui, a -> labels.getOrDefault(a, a.landmark()));
        crumbs.go = gui::navigate;
        Seams.of(gui).semantics().onCommit(v -> crumbs.follow(v.value(), labels));
        return crumbs;
    }

    /** The node focused when the chain was last read, asked first next time; -1 for none. Guarded by this. */
    private long focusedLast = -1L;
    /** What each segment read as when the chain was last built, so a renamed one rebuilds. Guarded by this. */
    private List<String> labelsShown = List.of();

    private synchronized void follow(SemanticSnapshot snapshot, Map<Address, String> labels) {
        long focused = focusedIn(snapshot, focusedLast);
        if (focused < 0L) {
            return;   // focus is nowhere: where you were is still the best answer
        }
        focusedLast = focused;
        String window = gui.windowKey();
        List<Address> places = new ArrayList<>();
        List<String> said = new ArrayList<>();
        for (long id = focused; id >= 0L; ) {
            if (id == bar.id()) {
                return;   // the bar's own buttons: not a place
            }
            SemanticNode n = snapshot.node(id);
            if (n == SemanticNode.ABSENT) {
                break;
            }
            if (!n.landmark().isEmpty()) {
                places.add(0, window.isBlank() ? Address.of(n.landmark()) : Address.of(window, n.landmark()));
                said.add(0, n.name().isBlank() ? n.landmark() : n.name());
            }
            id = n.parentId();
        }
        @SuppressWarnings("unchecked")
        List<Address> shown = (List<Address>) (List<?>) chain;
        if (places.equals(shown) && said.equals(labelsShown)) {
            return;
        }
        for (int i = 0; i < places.size(); i++) {
            labels.put(places.get(i), said.get(i));
        }
        labelsShown = List.copyOf(said);
        @SuppressWarnings("unchecked")
        List<T> next = (List<T>) (List<?>) places;
        path(next);
    }

    /** The focused node's id, asking {@code last} first; -1 if nothing holds focus. */
    private static long focusedIn(SemanticSnapshot snapshot, long last) {
        if (last >= 0L && snapshot.node(last).focused()) {
            return last;
        }
        for (SemanticNode n : snapshot.nodes().values()) {
            if (n.focused()) {
                return n.id();
            }
        }
        return -1L;
    }

    /** Show the chain from the root to the current place. The last item is the current place. */
    public synchronized Breadcrumb<T> path(List<T> items) {
        this.chain = List.copyOf(items);
        rebuild();
        return this;
    }

    /** The chain being shown, root first. */
    public synchronized List<T> path() {
        return chain;
    }

    /** The ancestor buttons currently on show, left to right — for a test or an agent to address. */
    public synchronized List<Button> ancestors() {
        return List.copyOf(buttons);
    }

    /** The current place's segment, the last, or null for an empty path: for a test or an agent to address. */
    public synchronized Node current() {
        return built.isEmpty() ? null : built.getLast();
    }

    /** The overflow button standing for the hidden ancestors, or null while the whole path fits. */
    public synchronized IconButton overflow() {
        return overflow;
    }

    private void rebuild() {
        for (Node n : built) {
            n.remove();
        }
        built.clear();
        buttons.clear();
        overflow = null;
        int n = chain.size();
        if (n == 0) {
            return;
        }
        int hidden = Math.max(0, n - maxSegments);
        if (hidden > 0 && ellipsis) {
            // The ellipsis stands for the hidden ancestors and goes to the nearest of them: the one whose
            // children are the first segment still on show.
            T nearest = chain.get(hidden - 1);
            overflow = new IconButton(gui, Icon.MORE, "Up to " + label.apply(nearest)).ink(Role.FAINT)
                    .onPress(() -> navigated(nearest));
            add(overflow.node());
            add(separator());
        }
        for (int i = hidden; i < n; i++) {
            T item = chain.get(i);
            String text = label.apply(item);
            boolean last = i == n - 1;
            Node segment;
            Node words;
            if (last && !currentPressable) {
                segment = gui.text(text)
                        .textSize(Type.BODY.times(0.875f))
                        .textColor(Role.INK)
                        .padding(Density.MEDIUM, Density.LARGE)
                        .wordWrap(false).ellipsis(cut).role("current");
                words = segment;
            } else {
                Button b = new Button(gui, text).kind(Button.Kind.GHOST).ellipsis(cut).onPress(() -> navigated(item));
                if (last) {
                    b.restInk(Role.INK).node().role("current");
                } else {
                    buttons.add(b);
                }
                segment = b.node();
                if (currentPressable) {
                    // Every segment a button: each takes the sides the current place has as text, so making it one
                    // does not cost its name room.
                    segment.padding(Density.MEDIUM, Density.LARGE);
                }
                words = b.words();
            }
            segment.yields(i, last ? LEAST_CURRENT : LEAST);
            whole.attach(segment, () -> isCut(words, text) ? text : null);
            Seams.of(gui).onContextMenu(segment, menu -> actions.offer(menu, gui, CHOSEN, Chosen::new, name.address(),
                    item, hides.apply(item), Set.of(), () -> { }));
            add(segment);
            if (i < n - 1) {
                add(separator());
            }
        }
    }

    /** Whether the layout drew {@code words} shorter than {@code text}, which is what they say. */
    private static boolean isCut(Node words, String text) {
        TextMetrics drawn = words.layout().text();
        return drawn != null && !drawn.lines().isEmpty() && drawn.lines().getLast().end() != text.length();
    }

    private Node separator() {
        return IconView.of(gui, Icon.CHEVRON_RIGHT).size(Length.rem(0.75f)).tint(Role.FAINT).node().role("separator");
    }

    private void add(Node node) {
        built.add(node);
        bar.append(node);
    }
}
