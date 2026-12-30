package dev.vexelray.gui.core.model;

/**
 * The typed-by-convention property keys a node carries. Values are stored untyped in a {@code RetainedNode}'s
 * prop map and read back through {@link RetainedNode}'s typed accessors. {@code layoutAffecting} marks the props
 * whose change must retrigger layout (as opposed to purely visual props like colour).
 */
public enum PropKey {
    // Visual
    BACKGROUND(false),
    CORNER(false),
    // Bottom corner radius, when it differs from CORNER (which then serves as the top): a tab is (r, 0).
    // Absent means "same as CORNER" — the uniform rounded rect stays the one-prop case.
    CORNER_BOTTOM(false),
    BORDER_COLOR(false),
    TEXT_COLOR(false),
    // Depth & light (renderer-only; neither moves a rect). ELEVATION is a Length — a drop shadow of that blur
    // radius under the node's background. LIT modulates the background fill with an SDF edge light + vertical
    // luminance gradient in the engine's uber-shader; the node's colour props are unchanged.
    ELEVATION(false),
    LIT(false),
    // Sunken ("letterpress") text: glyphs drop a soft shadow below themselves and carry a sharp black outline,
    // reading as set into the surface. Renderer-only — the glyph rects are unchanged, so nothing reflows.
    TEXT_SUNKEN(false),
    /**
     * A sampled image drawn across this node's border-box: a decoded picture, an icon, or a <b>viewport</b> — a
     * scene another pipeline marched into a render target this frame. The value is the opaque handle the renderer
     * hands to {@code Canvas.image}; in practice a {@code SampledImage}, and anything else draws as a blank box
     * rather than failing the frame.
     *
     * <p><b>Not a node kind, and not layout-affecting.</b> A viewport is a box that samples, so it takes its size
     * from the ordinary box it already is — width, height, flex, corner radius, border, clip and the subtree
     * transforms all apply unchanged, and putting a scene on a node moves nothing. It draws between the
     * background and the border, so a background shows through anything transparent in it and a border frames it.
     */
    IMAGE(false),
    /**
     * Which part of {@link #IMAGE}'s texture this node samples — an {@code ImageRegion} in normalised texture
     * coordinates, or absent for the whole of it.
     *
     * <p>Separate from {@link #IMAGE} because it changes on a different clock. A sheet is uploaded once and lives
     * for the session; the region moves every frame of an animation, and moving it is four floats rather than a
     * texture. That is the whole of what an animated image costs here: no per-frame upload, no second descriptor
     * set, and no run boundary, since the bound handle never changed.
     *
     * <p>Meaningless without an image, and cleared by setting one with no region — so a node cannot be left
     * sampling last frame's cell of a texture it no longer has.
     */
    IMAGE_REGION(false),
    /**
     * How the image is scaled ({@code ImageScaling}: a filter and the texture's size), or absent for the sampler's
     * own bilinear. Not layout-affecting: it changes which texels make a pixel and nothing about where the pixel is.
     */
    IMAGE_SCALING(false),
    /**
     * A shape drawn from a signed distance field ({@code ImageField}): the texture, its margin, and its colour, glow
     * and shadow. Not layout-affecting: drawn over the box, and out past it over the margin, without moving anything.
     */
    FIELD(false),
    /**
     * A drawing in signed distance graphics ({@code ImageSdg}): full-colour layers, each a distance field and a paint,
     * fitted into the box with its aspect kept, sharp at any size; an icon's tint and effects with it. Not
     * layout-affecting, as an image is not: a box that paints takes its size from the box.
     */
    SDG(false),
    /**
     * A {@code Picture} drawn inside this node's box: an ordered list of marks in the box's own pixel frame, with
     * {@code (0, 0)} at its top-left corner. A plot, a diagram, a sparkline — anything an application wants to put
     * marks on the screen for, without one laid-out node per mark.
     *
     * <p><b>Not a node kind, and not layout-affecting</b>, for the same reason {@link #IMAGE} is neither: a
     * drawing is a box that paints, so it takes its size from the box it already is, and putting one on a node
     * moves nothing. It draws over the image and under the border, <b>clipped to the box</b> — an application
     * authors geometry in whatever numbers it computed, and there is no measure pass to catch a mark that
     * overshoots, so here the clip is the guarantee rather than an assertion about it.
     *
     * <p><b>In pixels, and so rebuilt on a zoom.</b> The renderer resolves no units of its own — every length a
     * node carries was resolved by the layout pass — and a picture cannot be scaled here without this class
     * becoming the one place that does. A picture is authored for the box that was measured, exactly as a typeset
     * block re-projects when its basis changes.
     */
    PICTURE(false),
    /**
     * A {@code Picture} drawn <b>over</b> this node and its whole subtree — the same value {@link #PICTURE} is,
     * emitted at the other end of the node's paint. The decoration slot: a sweep across a field that just took a
     * command, a wash over a panel that was written to from somewhere else, a ring around one that rejected what
     * it was given.
     *
     * <p><b>Why a second slot rather than reusing {@link #PICTURE}.</b> The two are different in kind, and the
     * difference is exactly where they paint. A picture is <em>content</em>: it goes under the border, because
     * an application's own marks belong inside the frame the node draws around them, and it is the application's
     * — a plot lives there. An overlay is <em>about</em> the node: it goes over the border, the text and the
     * children, because a thing that says "this just happened to this box" that a label can cover has failed at
     * the one job it has. Writing a decoration into {@link #PICTURE} would both mispaint it and evict the plot.
     *
     * <p><b>The third visual transform</b> (architecture.md §7), alongside {@link #OPACITY} and
     * {@link #TRANSLATE_X}. Same bargain as those two: not layout-affecting, so nothing reflows and nothing is
     * measured; never hit-tested, because a picture is not a node and there is nothing there to hit; and — the
     * property that makes it a member of that layer rather than merely a prop — <b>its identity value is
     * {@code null}</b>, so whatever put one on can be taken off again without anyone being told what was there
     * before. That is what lets a one-shot cue be played on a node the framework does not own.
     *
     * <p>Clipped to the border box and travelling with the node's own displacement, exactly as {@link #PICTURE}
     * is, and in the same pixel frame: {@code (0, 0)} is the box's top-left corner. The box's corner radii are
     * published on {@link dev.vexelray.gui.core.layout.NodeLayout}, so an overlay can hug the shape it decorates.
     */
    OVERLAY(false),
    /**
     * Subtree opacity: this node and everything under it draw at {@code own x inherited}, multiplied into every
     * colour the renderer emits. The first of the visual-transform properties of architecture.md §7, and
     * deliberately not layout-affecting — fading a page moves nothing, so nothing reflows and no measurement
     * runs. Absent (or 1) is fully opaque; 0 draws nothing and the subtree is skipped, but it still lays out, so
     * the box it fades back into is already the right shape.
     *
     * <p><b>Per-primitive alpha, not group opacity.</b> Siblings that overlap inside a half-faded subtree
     * composite against each other rather than against what lies behind the group. The exact version needs an
     * offscreen layer and a second composite — a render target this GUI does not have and does not want for a
     * 160ms crossfade, where the two states that must be right are the endpoints and both are exact.
     */
    OPACITY(false),
    /**
     * Subtree displacement, in multiples of the root em (under zoom and density; not the node's text size) — the second visual transform of architecture.md
     * §7, and like {@link #OPACITY} not a layout input: the node is <em>drawn</em> somewhere else and reflows
     * nothing, so a page can travel without a single measurement running.
     *
     * <p>In em rather than a {@link dev.vexelray.gui.core.layout.Length} because of <em>when</em> it has to
     * resolve. Lengths are resolved to px by the layout pass, and layout deliberately does not re-run for a
     * purely visual prop — so a {@code Length} here would animate against a px value baked whenever layout last
     * happened to run, which is to say never, in a UI that is otherwise still. An em multiple needs only the
     * node's own baked {@code emPx}, which the renderer already has and already scales by (the lit bevel and the
     * caret width are both fractions of it), so it honours zoom and density with no context to thread and no
     * layout to trigger.
     *
     * <p>Hit-testing does <b>not</b> follow: the tree still reports, and is still hit at, the box layout gave it.
     * That is the honest reading of a transform layer, and it means anything moving something the pointer could
     * be over should pair this with {@link #HIT_INERT} rather than let the two disagree.
     */
    TRANSLATE_X(false),
    TRANSLATE_Y(false),
    /**
     * Subtree turn, in degrees clockwise about the centre of the node's own box (Float, absent for upright): a
     * visual transform with the same bargain as {@link #TRANSLATE_X}. The node and everything under it are drawn
     * turned, after its own displacement, so a node both moved and turned turns about where it is drawn. Nothing
     * reflows, and hit-testing does not follow: the tree is still hit at the upright box layout gave it.
     *
     * <p>Exact for every primitive (the canvas turns the corners of quads whose coverage is evaluated in their own
     * frame), with one thing that does not turn: a clip. Clips are upright boxes on the screen, so a turned node is
     * clipped where it lands by the clips around it, and a clip inside it — a scroll viewport, an explicit
     * {@link #CLIP} — stays upright. Turn content that does not clip within itself: a picture, a shape, a label.
     */
    ROTATE(false),
    /**
     * Subtree scale, a factor about the centre of the node's own box (Float, absent for 1): the {@link #ROTATE}
     * bargain again. Drawn larger or smaller, not magnified: each primitive's own frame scales with it, so edges
     * stay one screen pixel soft and text stays sharp at any size. Nothing reflows, the node is hit at the box
     * layout gave it, and clips do not scale.
     */
    SCALE(false),
    /**
     * Clip this node's children to its own border box. Overflow scrolling already clips its viewport; this is the
     * same masking asked for outright, by a container that does not scroll and has no overflow to detect —
     * because what escapes it is a {@link #TRANSLATE_X translated} child, which by design adds no overflow and so
     * can never trigger the scrolling kind. A container that pages slide through needs to say where it ends.
     *
     * <p>Drawn, and also measured: a clipped box gives way to nothing when its parent is short of room (its least size
     * is its inset, FlexLayout.least), so a change reflows. Found by the shadow layout (incremental-layout.md §S6).
     */
    CLIP(false) {
        @Override
        public boolean affectsLayout(Object before, Object after) {
            return true;
        }
    },
    /**
     * How far this node is drawn out from under its ancestors' clips (Float in (0, 1], absent for not at all): the
     * fourth visual transform of architecture.md §7. At any value above zero the renderer paints the node a second
     * time after the whole tree, in the window's clip rather than its ancestors', on a plate of the surface it was
     * sitting on, at this value's opacity — so a name cut off by its column is shown whole, in the place it already
     * was, over whatever had been covering the rest of it.
     *
     * <p><b>Pixels only, never a pointer target.</b> Hit-testing still descends through every ancestor's box, so
     * the part drawn past the clip belongs to whatever is beneath it, exactly as before. That is what makes it
     * admissible on hover: what the pointer is on does not change, and leaving the node's own box is leaving it.
     *
     * <p>Not layout-affecting, and its identity value is null, as for {@link #OVERLAY}: whatever put it on can take
     * it off without knowing what was there before.
     */
    UNCLIP(false),
    /**
     * This node's own focus ring ({@code FocusRing}), drawn instead of the theme's while it holds keyboard focus.
     * Read from the focused node only and not inherited: a container's setting says nothing about its children.
     *
     * <p>Not layout-affecting, and its identity value is null, meaning "the theme's", as for {@link #OVERLAY}.
     */
    FOCUS_RING(false),
    /**
     * The theme this node and its subtree are in ({@code Node.theme}): a {@code UnaryOperator<Theme>} applied to the
     * theme around it, or absent for that theme itself. Read wherever a paint or a length the theme decides is
     * resolved — the renderer, the layout and the reconciler's fades — through {@code RetainedNode.themeIn}.
     *
     * <p>Layout-affecting, because a theme decides lengths as well as colours (its shape, density and type), and a
     * subtree put in one that sizes them otherwise is laid out again.
     */
    THEME(true),
    // Text (size affects layout via intrinsic measure)
    TEXT(true),
    TEXT_SIZE(true),
    H_ALIGN(false),
    V_ALIGN(false),
    // Text editing (visual/state only — caret position and blink don't reflow the line):
    // Editable text measures a caret gutter beside its glyphs (FlexLayout.natural, TextMetrics' insets), so a change
    // reflows the node, though nothing else about editing does.
    EDITABLE(false) {
        @Override
        public boolean affectsLayout(Object before, Object after) {
            return true;
        }
    },
    CARET(false),        // caret offset into the text (Integer), or absent/-1 for no caret
    CARET_ON(false),     // caret blink phase: true = currently shown
    SELECT_START(false), // selection range start (Integer char offset); == SELECT_END means no selection
    SELECT_END(false),   // selection range end (Integer char offset)
    /**
     * Formatting spans ({@code List<Span>}) over character ranges. Colour, background and underline are drawn and
     * nothing else; weight and slope choose a face with its own advances, so a list that has, or had, a styled span
     * reflows ({@link #affectsLayout}). Recolouring a span stays a draw.
     */
    SPANS(false) {
        @Override
        public boolean affectsLayout(Object before, Object after) {
            return dev.vexelray.gui.core.text.Span.styles(before) || dev.vexelray.gui.core.text.Span.styles(after);
        }
    },
    /**
     * What the effect keys this node's spans name draw with ({@code Map<String, Effect>}; docs/plans/rich-text.md §1).
     * Never layout-affecting: an effect is a draw, whatever it does to the pixels, and hit-testing does not see it.
     */
    EFFECTS(false),
    /**
     * The values each effect's span quads are drawn with this frame ({@code Map<String, float[]>}, by effect key): its
     * look's per-instance floats, in look order. Not in the document, so an animation is not a document version, a
     * span remap and a candidate for history; a draw-only write, which costs what an image's per-frame instance does
     * (docs/plans/rich-text.md §2).
     */
    EFFECT_VALUES(false),
    // Multiline (§11): both change how the text breaks into visual lines, so both reflow.
    MULTILINE(true),     // Enter inserts '\n' instead of submitting; the field scrolls vertically
    /**
     * The font family this node's text is in: a family key of the application's {@code FontSet} ({@code String},
     * e.g. {@code "mono"}), or an {@code Integer} index into its families in manifest order — the older form, where
     * 0 was the UI face and 1 the monospace one, which the standard set's order keeps meaning the same. Absent: the
     * set's first family.
     */
    FONT(true),
    /** The weight of this node's text (Integer, 100–1000; absent is 400). Chooses a face, so it reflows. */
    FONT_WEIGHT(true),
    /** The slope of this node's text ({@code FontSet.Slope}; absent is upright). Chooses a face, so it reflows. */
    FONT_SLOPE(true),
    WORD_WRAP(true),     // wrap long lines at the content width instead of scrolling horizontally
    LINE_NUMBERS(true),  // a gutter of hard-line numbers, which narrows the text area and so reflows the wrap
    /**
     * Which whitespace is drawn as a faint dot ({@code Whitespace}; absent is none). Drawn over the text in the
     * cell each blank already has, so it moves nothing.
     */
    WHITESPACE(false),
    /** A faint mark after each line's last character where a newline ends it (Boolean). Drawn past the text. */
    LINE_ENDS(false),
    /**
     * Where a one-line label that does not fit is cut ({@code Ellipsis}; absent is at the box's edge, through a
     * glyph). Reflows: the cut is made by the layout, at the width it settles on.
     */
    ELLIPSIS(true),
    /**
     * That this child gives up room when its parent is short of it, in what order and down to what size
     * ({@code Yield}; absent is not at all). Read by the parent as it shares its room out, so it marks the parent.
     */
    YIELDS(true),
    // Layout (border-box: border + padding inset the content, so border width is layout-affecting)
    DIRECTION(true),
    JUSTIFY(true),
    ALIGN_ITEMS(true),
    WIDTH(true),
    HEIGHT(true),
    PADDING(true),
    PADDING_X(true),
    PADDING_Y(true),
    MARGIN(true),
    BORDER_WIDTH(true),
    GAP(true),
    // Per-axis overflow scrolling: enabled by default (auto scrollbars on overflow); set false to disable an axis.
    SCROLL_X(true),
    SCROLL_Y(true),
    // Scroll-edge lock (LayoutEnums.ScrollLock): pins the offset to top/bottom while attached (log tailing).
    SCROLL_LOCK(true),
    /**
     * This node is a {@code dev.vexelray.gui.core.scroll.Scroller} (Boolean, absent for not): a box that masks and
     * scrolls its one child, reserves no scrollbar strip, and gives way to the room its parent has
     * (docs/plans/scrolling.md §2). Set once, at creation, by {@code Trees.scroller}; nothing else writes it.
     */
    SCROLLER(true),
    /**
     * Grow past the slot the layout gives this node to what its content needs, as far as the room it is in, drawn
     * over its neighbours and hit first (Boolean, absent for not). The slot is unchanged, so nothing around it moves.
     * {@code TextField} sets it while focused: Unclip's focused-field phase (docs/plans/scrolling.md §7.3).
     */
    OVERHANG(true),
    /**
     * Out-of-flow placement (both Lengths, or absent for a normal in-flow child). A floating node does not take
     * part in its parent's flex distribution, measurement or overflow — it is sized to its own props/content and
     * placed at these offsets from the parent's border-box origin, clamped so it stays inside the parent. It is
     * still an ordinary child for painting and hit-testing, and children paint in order, so a floating node
     * appended last draws on top of and is hit before its siblings: that is the framework's overlay primitive
     * (context menus, tooltips, toasts), with no second tree and no z-order bookkeeping.
     */
    FLOAT_X(true),
    FLOAT_Y(true),
    /**
     * A rectangle a floating node must not cover ({@code layout.KeepClear}, absent for none): when keeping it inside
     * its parent would slide it over this rectangle, it goes to the rectangle's other side instead. What keeps a
     * tooltip off the control it describes. Meaningless on an in-flow node.
     */
    KEEP_CLEAR(true),
    /**
     * Which edge a floating node keeps its parent's content away from ({@code layout.Dock}, absent for none): the
     * parent's viewport stops short of the band between the docked node and that edge. Meaningless on an in-flow
     * node, which already takes its own space. What a find bar over a field is (the top), and a field's scrollbar
     * (the right): chrome that floats, so it needs no wrapper, but that does not cover the text either.
     */
    DOCK(true),
    /**
     * Pointer transparency: a hit-inert node (and its whole subtree) is never a pointer target — hit-testing
     * passes straight through it to whatever lies beneath. This is what lets an overlay be informational rather
     * than interactive: a tooltip floats over a button without ever becoming the thing under the pointer, so
     * hovering it changes nothing (the rule that chrome must never alter the pointer target on hover). Purely a
     * dispatch fact — the node still lays out and draws exactly as before.
     */
    HIT_INERT(false),
    /**
     * A container that the window's motion leaves alone ({@code Node.childMotion(false)}): no motion source hears of its
     * children, so a child added here does not arrive ({@link dev.vexelray.gui.core.layout.EnterMotion}), one removed
     * does not leave ({@link dev.vexelray.gui.core.layout.ExitMotion}), and one laid out somewhere new does not slide
     * ({@link dev.vexelray.gui.core.layout.LayoutMotion}), and an opacity written to one is drawn at once, not faded
     * ({@code PaintMotion.Channel.OPACITY}: it is the container's transition, as Tabs' dissolve is). For children
     * that are a <b>view over data</b> (a virtualised list's rows, added and dropped as the user scrolls), children the container <b>animates itself</b> ({@code Board}'s
     * cards, {@code TreeView}'s rows as a subtree grows), and children that <b>track something drawn</b> (click regions
     * over a picture). It is what lets a whole window be enrolled in motion without each of those fighting it. Direct
     * children only; their own subtrees move as usual.
     */
    OWN_CHILD_MOTION(false),
    /**
     * The node's colours are <b>data</b>, not state: a bead coloured by the thread that sent it, a cell coloured by its
     * value. A colour written to it is drawn at once rather than handed to the
     * {@link dev.vexelray.gui.core.style.PaintMotion}, which would show a pooled node passing through its previous
     * owner's colour. A theme change still fades it, because that is the window changing, not the datum.
     */
    PAINT_CUTS(false),
    /**
     * Closed to the user: the node and its whole subtree take no focus, no press, no click, no drag and no drop,
     * drop out of the Tab order, and lose focus if they held it. Claims held by a node in the subtree stop
     * applying. Unlike {@link #HIT_INERT} it is <b>opaque</b>, not transparent: a press on a disabled button does
     * nothing, rather than reaching whatever lies beneath it. The pointer still hovers the enabled ancestors
     * around it, so a row does not lose its highlight as the pointer crosses a disabled control inside it, and
     * the wheel and scrollbars still scroll — looking is not editing.
     *
     * <p><b>Nothing drawn changes.</b> How a disabled control looks is its widget's to say, in its theme's roles
     * (a {@code Button}'s faint ink, no fill), because the right disabled look is a design decision and not an
     * alpha — and a renderer-wide fade would dim every themed widget twice, in one frame, outside any ramp.
     *
     * <p>Distinct from read-only ({@link #EDITABLE} false), which still focuses, selects and copies. Undo reads
     * it: an entry whose target is disabled is revealed and refused, never applied (docs/plans/undo.md §2).
     */
    DISABLED(false),
    /**
     * Whether the node and its subtree take part at all. A hidden node is skipped by layout, by the renderer and
     * by hit-testing, but keeps its identity and everything attached to it -- handlers, claims, focusability,
     * widget state. That is the difference from removing it: removal releases those (they are keyed by node id
     * and the node is gone), so a page rebuilt by remove/insert would come back inert. Anything that shows one
     * of several children at a time needs this rather than structural churn.
     */
    VISIBLE(true),
    /**
     * The pointer's state on a node that answers clicks and does not shade itself (it hears no {@code NodeEvent.STATE}):
     * written by the framework, never by an application, and drawn as its {@code Role} background and border at that
     * state ({@code Role.at}). So anything clickable lifts under the pointer and shows a press, with no code of its
     * own. Absent is {@code NORMAL}.
     */
    POINTER_STATE(false),
    /**
     * What this node is to the <b>window manager</b> ({@link dev.vexelray.gui.core.WindowRegion}) — a title bar
     * to drag the window by, a hole in one for a control drawn on it, or the maximize button. Only meaningful in
     * a window whose chrome the application draws; the host reads these off the laid-out tree each frame and
     * publishes the rectangles to the OS. Changes nothing about layout, drawing or hit-testing: the node is
     * ordinary UI, and this is a fact stated about it.
     */
    WINDOW_REGION(false),
    /**
     * What this node <b>means</b>: {@code "button"}, {@code "textfield"}, {@code "tab"}, {@code "treeitem"}.
     * A free-form lower-case string, declared by whichever widget built the node, absent on a plain box.
     *
     * <p>Affects nothing that is drawn or laid out — it is published into
     * {@link dev.vexelray.gui.core.layout.SemanticSnapshot} and read by consumers that must address a node by
     * what it is rather than by where it is (docs/reference/automation.md §3). {@link NodeKind} cannot serve: it is
     * {@code BOX} or {@code TEXT}, which is everything rendering needs and nothing a reader outside the
     * renderer needs.
     *
     * <p><b>A string, not an enum</b>, because the set is open by construction: an application composes
     * widgets this module has never heard of, and it must be able to say what they are without editing a core
     * enum. Nothing in core branches on the value, so an unrecognised role costs nothing.
     */
    ROLE(false),
    /**
     * How many items the collection this node <b>is</b> holds — all of them, not how many have a node. An
     * {@code Integer}, absent on anything that is not such a collection. Declared by a container that realizes only a
     * window of its items ({@code ListView}), because there the count is the one fact a reader cannot get by counting
     * children: the rows that are off screen do not exist (docs/reference/semantic-read-model.md §8).
     *
     * <p>Like {@link #ROLE}, affects nothing drawn, laid out or hit-tested, and core branches on nothing about it.
     */
    ITEM_COUNT(false),
    /**
     * Where in its collection the item this node is stands: its 0-based position among <em>all</em> the collection's
     * items, not among the ones that have nodes. An {@code Integer}, absent on anything that is not such an item.
     * Declared on the node that carries the item's role, by the container that knows the position, and only on an
     * item that exists: a position is never published for a row that has no node (semantic-read-model.md §8).
     */
    ITEM_INDEX(false),
    /**
     * How deep in a hierarchy the item this node is sits: 0 at the top level. An {@code Integer}, absent on anything
     * that is not such an item. {@code TreeView} declares it on each row, because its rows are nested in the tree but
     * not at the depth they mean (each row is inside an entry inside its parent's children box), so counting ancestors
     * would give the wrong answer (semantic-read-model.md §8).
     */
    ITEM_LEVEL(false),
    /**
     * What this node is <b>called</b>, when that is not what it shows: a {@code String}, absent on a node whose name
     * is derived. The semantic read-model's name is this when it is set, and otherwise the node's own text, else the
     * text below it (the derivation in {@code ReadModels.accessibleName}).
     *
     * <p>For the node whose visible content is not its name: an icon tile shows a glyph and is called what the
     * application called it, so {@code find Layers} reaches a rail's tile without the glyph standing in for the word.
     * Like {@link #ROLE}, affects nothing drawn, laid out or hit-tested.
     */
    NAME(false);

    private final boolean layoutAffecting;

    PropKey(boolean layoutAffecting) {
        this.layoutAffecting = layoutAffecting;
    }

    public boolean layoutAffecting() {
        return layoutAffecting;
    }

    /**
     * Whether changing this prop from {@code before} to {@code after} must retrigger layout. For most keys that is a
     * fact of the key ({@link #layoutAffecting()}); a key whose values range from purely visual to reflowing — spans,
     * which may or may not choose a face — answers from the values themselves.
     */
    public boolean affectsLayout(Object before, Object after) {
        return layoutAffecting;
    }

    /**
     * Whether a change to this prop invalidates <b>derived geometry</b> (docs/reference/layout-read-model.md §2.1–2.3) — so
     * the compute phase must re-run and the read-model republish, even when the flex layout itself is unchanged.
     * Every layout-affecting prop qualifies. {@link #CARET} additionally does, because caret-follow scroll (and
     * therefore the baked caret x positions) is a function of it: moving the caret with an arrow key reflows
     * nothing, but it does move the view. {@link #H_ALIGN} and {@link #V_ALIGN} do too: the box keeps its size, but
     * the alignment indent is baked into each visual line's x positions, so the old indent would go on being drawn.
     * {@link #ROLE} does not: it is in the semantic snapshot and nowhere in the geometry, so it republishes through
     * {@link #describes()} without asking for a compute pass.
     */
    public boolean geometryAffecting() {
        return layoutAffecting || this == CARET || this == H_ALIGN || this == V_ALIGN;
    }

    /**
     * Whether a layout change to this prop reaches the node's parent only through the node's measured size, so that
     * marking the node alone is enough (docs/plans/incremental-layout.md §S2): the parent re-places its children only if
     * a measurement it took of the node comes out different. True for what is inside the node — its text and type, its
     * padding, border, gap and flow, whether it scrolls. False for what the parent reads off the node itself while
     * placing it — its size, margin, visibility, float, dock, overhang, text size (its em) and theme — which mark the
     * parent too. A key not named here marks the parent: the safe answer for one added later.
     */
    public boolean layoutOwn() {
        return this == TEXT || this == SPANS || this == FONT || this == FONT_WEIGHT || this == FONT_SLOPE
                || this == WORD_WRAP || this == LINE_NUMBERS || this == ELLIPSIS || this == MULTILINE
                || this == DIRECTION || this == JUSTIFY || this == ALIGN_ITEMS || this == PADDING || this == PADDING_X
                || this == PADDING_Y || this == BORDER_WIDTH || this == GAP || this == SCROLL_X || this == SCROLL_Y
                || this == SCROLL_LOCK || this == SCROLLER || this == CLIP || this == EDITABLE;
    }

    /**
     * Whether each of the node's children reads this prop in its own layout, so a change marks them as well (§S2):
     * {@link #SCROLLER}, which decides whether a child's own content may scroll without having said so.
     */
    public boolean layoutOfChildren() {
        return this == SCROLLER;
    }

    /**
     * Whether this prop is a length the layout resolves to px on the node for the renderer, without its moving or
     * sizing anything: {@link #CORNER}, {@link #CORNER_BOTTOM}, {@link #ELEVATION}. A change to one is not a layout, but
     * its px must follow it, or the renderer goes on drawing the old corner or shadow until something else lays the tree
     * out (a card dropped on a {@code Board} kept the shadow it was lifted with). The frame re-resolves the node's own
     * scalars ({@code FlexLayout.rescale}); the shadow layout found it (incremental-layout.md §S6).
     */
    public boolean resolvedOnNode() {
        return this == CORNER || this == CORNER_BOTTOM || this == ELEVATION;
    }

    /**
     * Whether a change to this prop changes what the <b>semantic</b> read-model says about the node, and nothing
     * else: what it is ({@link #ROLE}), what it is called ({@link #NAME}) and where it stands in its collection
     * ({@link #ITEM_COUNT}, {@link #ITEM_INDEX},
     * {@link #ITEM_LEVEL}). None of them moves a box, so without this a write of one alone would wait for some
     * unrelated change to be published, and a reader would be told the old count until then.
     */
    public boolean describes() {
        return this == ROLE || this == NAME || this == ITEM_COUNT || this == ITEM_INDEX || this == ITEM_LEVEL;
    }

    /**
     * Whether writing this prop changes the <b>shape</b> of what the node shows: its size or place, its clip, its
     * opacity or transform, its picture. Not a colour, which the paint motion crossfades from the one drawn, and not a
     * state (pointer, focus, selection, role), which says what is happening to the node rather than what it is.
     * {@link #VISIBLE} is not one either: a show or a hide reshapes the parent's content, not the node.
     *
     * <p>It is what {@code Reconciler} asks of a node that leaves: a node reshaped in the edit that hides or removes it
     * would fade out as something never drawn (a subtree given back its full height as its shutting ends, a dialog
     * cleared as it closes), so it goes at once instead. The words are {@code setText}'s, and count as well.
     *
     * <p>Two keys that move what is drawn are state all the same, written by the framework for focus and the pointer:
     * {@link #OVERHANG}, a focused field grown past its slot, which focus leaving a field as it is hidden clears; and
     * {@link #UNCLIP}, a cut-off label shown whole under the pointer, which a click that closes its panel ends. Counted,
     * every field hidden while focused and every button that closes its own panel would lose its fade.
     *
     * <p>{@link #SDG} and {@link #FIELD} written where there was none are not counted either: that is an icon's first
     * drawing, which {@code IconView} writes once layout has sized it, a drain after it was built ({@code Reconciler}'s
     * {@code firstIcon}). Counted, a panel with an icon in it, hidden the frame after it was built, would go at once.
     *
     * <p>Nor is an opacity or a transform of a child whose container moves its own ({@link #OWN_CHILD_MOTION}): that is
     * the container's motion under way ({@code Reconciler}'s {@code ownMotion}), not part of the edit that hides it.
     */
    public boolean reshapes() {
        if (this == VISIBLE || this == OVERHANG || this == UNCLIP) {
            return false;
        }
        return layoutAffecting || this == CLIP || this == OPACITY || this == TRANSLATE_X
                || this == TRANSLATE_Y || this == ROTATE || this == SCALE || this == IMAGE || this == IMAGE_REGION
                || this == IMAGE_SCALING || this == FIELD || this == SDG || this == PICTURE || this == OVERLAY;
    }
}
