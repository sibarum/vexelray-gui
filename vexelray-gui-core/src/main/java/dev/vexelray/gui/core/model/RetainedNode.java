package dev.vexelray.gui.core.model;

import dev.vexelray.canvas.Color;
import dev.vexelray.gui.core.ImageRegion;
import dev.vexelray.gui.core.layout.LayoutContext;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.layout.LayoutEnums.AlignItems;
import dev.vexelray.gui.core.layout.LayoutEnums.Direction;
import dev.vexelray.gui.core.layout.LayoutEnums.Justify;
import dev.vexelray.gui.core.layout.LayoutEnums.ScrollLock;
import dev.vexelray.gui.core.style.Finish;
import dev.vexelray.gui.core.style.Paint;
import dev.vexelray.gui.core.style.Theme;
import dev.vexelray.gui.draw.Picture;
import dev.vexelray.target.ImageHandle;
import dev.vexelray.text.TextLayout;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * The live model node — GUI-thread-only, mutated exclusively by the {@link Reconciler}. Identity is the stable
 * {@code id} (the {@code Node} handle shares it). Props live in an untyped map keyed by {@link PropKey} and are
 * read through the typed accessors below; {@link #x}/{@link #y}/{@link #w}/{@link #h} are the layout-computed
 * rect (layout px, root space), filled by the flex layout each dirty frame.
 */
public final class RetainedNode {

    /** Default text size when none is set: one root em (≈16px at the default context). */
    private static final Length DEFAULT_TEXT_SIZE = Length.rem(1f);

    public final long id;
    private final Map<PropKey, Object> props = new EnumMap<>(PropKey.class);
    public final List<RetainedNode> children = new ArrayList<>();
    public RetainedNode parent;

    // Layout-computed border-box rect, absolute layout px from the window's drawable top-left (Y-down) —
    // the space input events are in, not desktop screen coordinates. w/h include border + padding (border-box).
    public float x;
    public float y;
    public float w;
    public float h;

    // Where the last layout pass put this node, kept so a LayoutMotion displacement can be re-derived from the
    // settled position every frame instead of accumulated onto the live rect. Accumulation is what makes a
    // transition drift: a frame that lays out and a frame that does not would translate a different number of
    // times, and the error would never be corrected because nothing would remember what the truth had been.
    // Absolute, and covering both the border box and the content viewport, since those are the only two absolute
    // coordinate pairs a node carries — everything else is a size, which a displacement never touches.
    public float layoutX;
    public float layoutY;
    public float layoutViewX;
    public float layoutViewY;
    /** Whether the four above have been filled. False for a node laid out for the first time, which is what
     * distinguishes "appeared here" from "moved here from the origin". */
    public boolean layoutRectKnown;
    // What this node's scroll offset was when the four above were recorded. A scroller's offset is baked into
    // the absolute position of everything under it (FlexLayout places its children at baseX - scrollX), so
    // without this a scroll of ten pixels is indistinguishable from every descendant having moved ten pixels —
    // and a motion source told that would animate the whole subtree lagging behind the scroll it is inside of.
    public float layoutScrollX;
    public float layoutScrollY;
    // And the size the last layout pass gave it, border box and content viewport, which a LayoutMotion's size
    // displacement is drawn from the same way the position is.
    public float layoutW;
    public float layoutH;
    public float layoutViewW;
    public float layoutViewH;
    // The last frame layout moved this node, and on how many frames running it has. A node moved on every frame is
    // being moved continuously, by a pointer drag or by a ramp driving a size, and a LayoutMotion must follow it
    // rather than chase it (Displacement.settle).
    public long movedFrame = Long.MIN_VALUE;
    public int moveStreak;
    // The offset an asked half set on this node through Drawn (frame-contract.md), px, added to its displacement and
    // inherited by its subtree as one is. It stays until the part sets it again.
    public float drawnX;
    public float drawnY;
    // The stretch an asked half set on this node's picture through Drawn: along x by drawnStretch about drawnStretchX,
    // in the node's own pixels. The picture only, not the subtree; 1 is none. It stays until the part sets it again.
    public float drawnStretch = 1f;
    public float drawnStretchX;
    // The scale an asked half set on this node and its subtree through Drawn, about the centre of its box, multiplied
    // with its own (PropKey.SCALE). 1 is none. It stays until the part sets it again.
    public float drawnScale = 1f;
    // The opacity an asked half set on this node and its subtree through Drawn, multiplied with its own
    // (PropKey.OPACITY). 1 is none; at 0 the subtree is drawn as nothing and is not hit. It stays until set again.
    public float drawnOpacity = 1f;

    // Arrival and departure (EnterMotion, ExitMotion). `leaving` is the reconciler's: set when a remove was taken by
    // the exit motion, so the node stays where it is, drawn going, until its presence reaches zero. The other two
    // are the motion stage's, rewritten from the motion sources each frame anything is arriving or leaving, the way
    // a displacement is: how much of the node is drawn (multiplying its own opacity, never replacing it), and how
    // far below its laid-out place it is drawn on the way in, px.
    public boolean leaving;
    // A leaving node whose parent gained an arrival in the same edit: what was there is being replaced, so it lets go
    // of its place in the flow and fades out where it stood, over what replaces it (Reconciler.liftReplaced). Laid out
    // as a float at the rectangle it last had, as offsets from its parent's border box.
    public boolean lifted;
    // A leaving node that was hidden rather than removed (visible(false)): when it has faded it is hidden for real and
    // stays in the tree, where a removed one would be detached (Reconciler.hide, Reconciler.depart).
    public boolean hiding;
    // The drain in which this node's shape (PropKey.reshapes, its words, its children) last changed. A node leaving in
    // a drain that reshaped it, or anything in it, goes at once rather than fading out as something never drawn
    // (Reconciler.goesAtOnce).
    public long reshapedDrain = Long.MIN_VALUE;
    // The opacity this node had before the drain that last wrote it, and which drain that was: what it was last drawn
    // at, for a drain that hides it and puts its opacity back in one edit (Reconciler.ownMotion).
    public float opacityBefore = 1f;
    public long opacityDrain = Long.MIN_VALUE;

    // What this node showed before its words or its image were last replaced, so the renderer can fade it out under
    // what it shows now (Reconciler.replacing, PaintMotion.Channel.REPLACED); let go of once that is all the way up
    // (Reconciler.settleReplaced). The words with the metrics they were laid out with and where the box was then; the
    // image with the part of it sampled. `replacing` is whether anything is being crossfaded.
    public boolean replacing;
    public boolean imageReplaced;
    public dev.vexelray.target.ImageHandle imageBefore;
    public dev.vexelray.gui.core.ImageRegion regionBefore;
    public dev.vexelray.gui.core.ImageScaling scalingBefore;
    // The region written last, and the image it was written for: Node.image writes the region first, so an image
    // replaced finds here the region its old image was drawn with.
    public dev.vexelray.gui.core.ImageRegion regionOfImage;
    public dev.vexelray.target.ImageHandle regionOfImageFor;
    public String wordsBefore;
    public dev.vexelray.gui.core.text.TextMetrics metricsBefore;
    public float wordsBeforeX;
    public float wordsBeforeY;
    public float liftedX;
    public float liftedY;
    public float liftedW;
    public float liftedH;
    public float presence = 1f;
    public float presenceRise;

    // Layout-computed, resolved-to-px render inputs (filled each layout pass so the renderer needs no units/ctx).
    public float borderPx;
    public float cornerPx;
    public float cornerBottomPx;
    public float elevationPx;
    public float textSizePx = 16f;
    // Text insets and the em basis, resolved by the layout pass. The insets are the full box-model ones —
    // border + declared padding + (editable-only) PAD_X/PAD_Y caret gutter (TextMetrics.resolveInsetX/Y).
    // Stored here for the same reason border and corner are: every later stage — the compute phase, the renderer,
    // input dispatch — needs the identical number and none of them has a LayoutContext to resolve it from.
    public float textPadXPx;
    public float textPadYPx;
    public float gutterPadPx;
    /**
     * One root em in px at this node's layout ({@code rootEmPx · zoom · dpi}) — lets a later stage size relatively.
     * A {@code Length.rem}, so the same on every node of a frame whatever its text size. This node's own em, what a
     * {@code Length.em} on it resolves to, is {@link #textSizePx}.
     */
    public float emPx = 16f;
    /**
     * The context this node's own lengths resolved in at the last layout: the root's, with one em being this node's
     * text size. Kept so the layout reuses it while nothing changed, and so the renderer can resolve a length on this
     * node (a focus ring's width) the way layout did. Null before the first layout.
     */
    public LayoutContext layoutCtx;

    // Scroll state: scrollX/Y persist across frames. A staged pipeline value (docs/reference/layout-read-model.md §2.2) —
    // the dispatch stage proposes an offset (wheel, scrollbar drag), the compute stage narrows it (caret-follow,
    // clamp to content, scroll-lock), and everything downstream only reads. The rest is layout-computed: whether
    // each axis overflows, the clipped content viewport, and the full content size.
    public float scrollX;
    public float scrollY;
    public boolean overflowX;
    public boolean overflowY;
    public float viewX;
    public float viewY;
    public float viewW;
    public float viewH;
    public float contentW;
    public float contentH;
    public float scrollbarPx;
    // The offset this node's flow children are placed at now: written by the layout that placed them and by each
    // scroll shift since (docs/plans/incremental-layout.md §S1). A scroll offset that moved is shifted by the
    // difference, without a layout, since nothing about a size depends on it.
    public float placedScrollX;
    public float placedScrollY;
    // What layout measured of this node, kept on it (docs/plans/incremental-layout.md §S3): its measurements, good for the
    // pass that took them, and its text broken into lines, good until any prop of the node is written (set, below).
    public dev.vexelray.gui.core.layout.Measures measures;
    public dev.vexelray.gui.core.layout.TextCache textCache;
    // Incremental layout (docs/plans/incremental-layout.md §S2, §S4). An edit marks the node it changed (needsLayout) and
    // every ancestor (childNeedsLayout); a layout clears them as it visits. A new node needs laying out.
    public boolean needsLayout = true;
    public boolean childNeedsLayout;
    // The box this node was last laid out in, with the floor and the context: given the same again, with nothing marked
    // in it, its subtree is as it was and the pass does not visit it.
    public boolean laidKnown;
    public float laidX;
    public float laidY;
    public float laidW;
    public float laidH;
    public float laidFloorW;
    public float laidFloorH;
    public LayoutContext laidCtx;
    // Whether something under this node may grow past its slot (PropKey.OVERHANG): how far is clamped to the room its
    // ancestors leave, which nothing under this node records, so such a subtree is always laid out.
    public boolean overhangBelow;

    // Where this node actually is: its box intersected with every clip its ancestors impose, resolved once per
    // changed frame by Clip.resolve after displacement has had its say (docs/reference/layout-read-model.md §2.1). Zero
    // width or height means the node is laid out somewhere nothing of it can be seen — the ordinary state of a
    // virtualised row that has been scrolled past, and the difference between a rect a reader may aim at and
    // one it may not.
    public float clipX;
    public float clipY;
    public float clipW;
    public float clipH;
    // Scroll-lock (§8.5) runtime state: whether the offset is currently pinned to the locked edge. Starts
    // attached so a freshly-built locked scroller opens at its edge; the dispatcher detaches/re-attaches it
    // as the user scrolls away from and back onto the edge.
    public boolean scrollAttached = true;

    // Overhang (PropKey.OVERHANG): whether this layout grew the node past its slot, and — on the root only — every node
    // it grew, in paint order, so the renderer can draw them over everything and HitTest can try them first.
    public boolean overhung;
    private java.util.List<RetainedNode> overhangs;

    // Derived geometry for a text node: the caret/line metrics the compute phase bakes each changed frame, which
    // publish then copies into the read-model verbatim (docs/reference/layout-read-model.md §2.1). Null for a non-text node,
    // for empty text, or when the measurer has no glyph metrics. Never serialized from here — it is model-side
    // scratch, and the snapshot's copy is the transport-visible one.
    public dev.vexelray.gui.core.text.TextMetrics textMetrics;

    // Where this node's text breaks into visual lines, at the width the layout settled on. Computed once, by the
    // layout pass, and read by everything downstream — the compute phase bakes caret geometry from it and never
    // re-breaks the text. Beyond halving the work, it removes the possibility of two stages disagreeing about the
    // wrap width, which is a bug this codebase has now shipped twice. Safe to hold across a geometry-only frame:
    // line breaks depend only on text, width and text size, none of which can change without a relayout.
    public java.util.List<dev.vexelray.text.TextLayout.LineSpan> lineSpans;

    // The text cut to the width the layout settled on, an ellipsis in it, when the node asks for one and its text
    // does not fit; null when it is drawn whole. Set by the same pass as lineSpans, which then break this string.
    public String cutText;

    // Width of the line-number gutter, resolved by the layout pass (0 when there is none). It narrows the text
    // area, so it feeds the wrap width as well as the draw position — one value, computed once, read by all three.
    public float gutterPx;

    // The caret offset the view last scrolled to follow. Caret-follow runs only when the caret has *moved*, so a
    // user who scrolls the field away from the caret (wheel, dragging the scrollbar) keeps their position instead
    // of being snapped back every frame. Clamping still runs unconditionally.
    public int caretFollowed = Integer.MIN_VALUE;

    public RetainedNode(long id) {
        this.id = id;
    }

    /**
     * Whether this node carries text — which is the <b>whole</b> of what makes it a text node.
     *
     * <h2>Why kind is derived and not stored</h2>
     *
     * It used to be stored, chosen once at {@code Gui.box()} or {@code Gui.text()} and never revisited, and that
     * made it a <em>second</em> declaration of a fact the prop map already held. The two could disagree, and when
     * they did the disagreement was silent and one-directional: layout and the renderer believed the kind, so a
     * box with text laid out at zero height and drew nothing, while {@code accessibleName} believed the property,
     * so the same label was still announced to automation and to a screen reader. A label present in every
     * listing and absent from the screen is the hardest kind of bug to find, and it was reachable from one
     * perfectly ordinary line: {@code gui.box().text("Volume")}.
     *
     * <p>So the axis that could disagree is gone. There is one fact — is there a string in the map — and kind is
     * a <em>reading</em> of it. {@code gui.text(s)} is now sugar for a box with the text prop set, and
     * {@code box().text(s)} is not a mistake to be rejected but the same thing spelled differently.
     *
     * <p><b>The test is presence, not emptiness.</b> {@code gui.text("")} is a label whose string has not arrived
     * yet — a value column waiting for a number, a panel title waiting for a selection — and it must hold its
     * line's height so the row does not jump when the text lands. So an empty string is still text; only a node
     * that was never given the property at all is not.
     */
    public boolean hasText() {
        return props.get(PropKey.TEXT) instanceof String;
    }

    /**
     * How this node is drawn, as the read-model reports it. Derived from {@link #hasText()} — see its note. Kept
     * as a {@link NodeKind} because it is part of the published semantic contract that automation reads, and what
     * changed is where the answer comes from, not what the answer is.
     */
    public NodeKind kind() {
        return hasText() ? NodeKind.TEXT : NodeKind.BOX;
    }

    public void set(PropKey key, Object value) {
        textCache = null;   // the text, its face or its spans may be what changed: broken again when next asked
        if (value == null) {
            props.remove(key);
        } else {
            props.put(key, value);
        }
        if (key == PropKey.THEME) {
            scopedFrom = null;
            scopedTo = null;
            scopedFromToo = null;
            scopedToToo = null;
        }
    }

    // --- the theme this subtree is in (PropKey.THEME) ---

    /**
     * The context this node's children resolve in at the last layout: the enclosing one, in this node's theme. Kept,
     * as {@link #layoutCtx} is, so a layout that changes nothing allocates nothing here. Null for a node that scopes
     * no theme, or before the first layout.
     */
    public LayoutContext innerCtx;

    /**
     * The two themes this node's scope was last derived from, and what each derived to. Two, because a frame can ask
     * for two enclosing themes — the one drawn and, while a swap fades, the one before it — and a cache of one would
     * derive afresh, and allocate, on every ask of the frame. Cleared when the scope is replaced. GUI thread only: the
     * layout, the renderer and the reconciler that read it all run there.
     */
    private Theme scopedFrom;
    private Theme scopedTo;
    private Theme scopedFromToo;
    private Theme scopedToToo;


    /** Whether this node puts its subtree in a theme of its own ({@code Node.theme}). */
    public boolean scopesTheme() {
        return props.get(PropKey.THEME) != null;
    }

    /**
     * The theme this node and its subtree are in, when the theme around it is {@code enclosing}: {@code enclosing}
     * itself for a node that scopes none, else its scope applied to it. Derived once per enclosing theme and kept, so a
     * frame that asks again allocates nothing.
     */
    @SuppressWarnings("unchecked")
    public Theme themeIn(Theme enclosing) {
        Object scope = props.get(PropKey.THEME);
        if (scope == null) {
            return enclosing;
        }
        if (enclosing == scopedFrom) {
            return scopedTo;
        }
        if (enclosing == scopedFromToo) {
            return scopedToToo;
        }
        Theme derived = ((java.util.function.UnaryOperator<Theme>) scope).apply(enclosing);
        if (derived == null) {
            derived = enclosing;
        }
        scopedFromToo = scopedFrom;
        scopedToToo = scopedTo;
        scopedFrom = enclosing;
        scopedTo = derived;
        return derived;
    }

    /**
     * The theme this node is in when the tree's is {@code tree}: every scope from the root down to it, itself
     * included, applied in turn. Walks the parent chain, so it is for a question asked of one node (a write being
     * reported, a ring); a walk down the tree carries the theme with it instead.
     */
    public Theme theme(Theme tree) {
        return themeIn(parent == null ? tree : parent.theme(tree));
    }

    public Object raw(PropKey key) {
        return props.get(key);
    }

    // --- typed accessors with defaults ---

    /**
     * The fill as this node holds it — a {@link Paint}, not a colour, because what colour it is depends on the theme
     * the tree is drawn in. Null when it has none.
     */
    public Paint background() {
        return (Paint) props.get(PropKey.BACKGROUND);
    }

    /** The fill in {@code theme}, or null when it has none. */
    public Color background(Theme theme) {
        return resolve(background(), theme);
    }

    /**
     * {@code paint} in {@code theme}, at the pointer's state when the framework shades this node
     * ({@link PropKey#POINTER_STATE}) and the paint is a role: a role is what the theme can shade.
     */
    private Color resolve(Paint paint, Theme theme) {
        if (paint == null) {
            return null;
        }
        if (paint instanceof dev.vexelray.gui.core.style.Role role
                && props.get(PropKey.POINTER_STATE) instanceof dev.vexelray.gui.core.input.InteractionState s
                && s != dev.vexelray.gui.core.input.InteractionState.NORMAL) {
            return theme.color(role, s);
        }
        return paint.in(theme);
    }

    public Length corner() {
        return len(PropKey.CORNER, Length.ZERO);
    }

    /** The bottom corner radius; defaults to {@link #corner()} so a uniform rounding stays one prop. */
    public Length cornerBottom() {
        return len(PropKey.CORNER_BOTTOM, corner());
    }

    public Length borderWidth() {
        return len(PropKey.BORDER_WIDTH, Length.ZERO);
    }

    public Length elevation() {
        return len(PropKey.ELEVATION, Length.ZERO);
    }

    /** Whether the background fill is drawn lit (SDF edge light + vertical luminance gradient) in {@code theme}. */
    public boolean lit(Theme theme) {
        return props.get(PropKey.LIT) instanceof Finish f && f.in(theme);
    }

    /**
     * This node's own opacity in [0,1], 1 when it never declared one. The renderer multiplies it into the alpha
     * it inherited, so the effective value is the product down the path from the root.
     */
    public float opacity() {
        Object o = props.get(PropKey.OPACITY);
        return o instanceof Float f ? f : 1f;
    }

    /** Horizontal draw offset in multiples of this node's em; 0 when it never declared one. */
    public float translateX() {
        Object o = props.get(PropKey.TRANSLATE_X);
        return o instanceof Float f ? f : 0f;
    }

    /** Vertical draw offset in multiples of this node's em; 0 when it never declared one. */
    public float translateY() {
        Object o = props.get(PropKey.TRANSLATE_Y);
        return o instanceof Float f ? f : 0f;
    }

    /** How far this node is turned, in degrees clockwise about its centre; 0 when it never declared one. */
    public float rotation() {
        Object o = props.get(PropKey.ROTATE);
        return o instanceof Float f ? f : 0f;
    }

    /** How much larger this node is drawn, about its centre; 1 when it never declared a scale. */
    public float scale() {
        Object o = props.get(PropKey.SCALE);
        return o instanceof Float f ? f : 1f;
    }

    /** Whether this node masks its children to its border box (see {@link PropKey#CLIP}). */
    public boolean clip() {
        return Boolean.TRUE.equals(props.get(PropKey.CLIP));
    }

    /** How far this node is drawn out from under its ancestors' clips, in [0,1] (see {@link PropKey#UNCLIP}). */
    public float unclip() {
        Object o = props.get(PropKey.UNCLIP);
        return o instanceof Float f ? f : 0f;
    }

    /** Whether this node's text is drawn sunken: soft under-shadow + sharp black outline (letterpress). */
    public boolean textSunken(Theme theme) {
        return props.get(PropKey.TEXT_SUNKEN) instanceof Finish f && f.in(theme);
    }

    /**
     * The image or viewport drawn across this node's box, or null (see {@link PropKey#IMAGE}).
     *
     * <p>An {@link ImageHandle} and not the concrete texture: the model describes a tree, not a GPU, and
     * the renderer is what knows how to bind one. The marker declares nothing at all — it says only that
     * this value came from a binding layer that can bind it, which is the one fact the model can carry
     * honestly. It was {@code Object} here until {@code vexelray-core} published the marker; {@code Object}
     * accepted a {@code String} just as readily, and the first thing to notice was a texture reading as
     * garbage several layers away.
     */
    public ImageHandle image() {
        return (ImageHandle) props.get(PropKey.IMAGE);
    }

    /**
     * Which part of {@link #image()}'s texture this node samples, or null for the whole of it (see
     * {@link PropKey#IMAGE_REGION}). Typed, unlike the handle: a region is normalised coordinates the model can
     * hold and a test can read, whereas the texture behind it is a GPU object only the renderer understands.
     */
    public ImageRegion imageRegion() {
        return (ImageRegion) props.get(PropKey.IMAGE_REGION);
    }

    /** The distance-field shape this node draws, or null (see {@link PropKey#FIELD}). */
    public dev.vexelray.gui.core.ImageField field() {
        return (dev.vexelray.gui.core.ImageField) props.get(PropKey.FIELD);
    }

    /** The SDG drawing this node draws, or null (see {@link PropKey#SDG}). */
    public dev.vexelray.gui.core.ImageSdg sdg() {
        return (dev.vexelray.gui.core.ImageSdg) props.get(PropKey.SDG);
    }

    /** How the image is scaled, or null for the sampler's own bilinear (see {@link PropKey#IMAGE_SCALING}). */
    public dev.vexelray.gui.core.ImageScaling imageScaling() {
        return (dev.vexelray.gui.core.ImageScaling) props.get(PropKey.IMAGE_SCALING);
    }

    /**
     * The drawing painted inside this node's box, or null (see {@link PropKey#PICTURE}). Typed, unlike
     * {@link #image()}: an image is a handle only the renderer can interpret, whereas a picture is a value the
     * model can hold and anything can read — which is what lets the same drawing be exported without a GPU.
     */
    public Picture picture() {
        return (Picture) props.get(PropKey.PICTURE);
    }

    /**
     * The drawing painted over this node and its subtree, or null (see {@link PropKey#OVERLAY}) — the decoration
     * slot, read the same way and by the same consumers as {@link #picture()}, only emitted last.
     */
    public Picture overlay() {
        return (Picture) props.get(PropKey.OVERLAY);
    }

    /** This node's own focus ring, or null for the theme's (see {@link PropKey#FOCUS_RING}). */
    public dev.vexelray.gui.core.style.FocusRing focusRing() {
        return (dev.vexelray.gui.core.style.FocusRing) props.get(PropKey.FOCUS_RING);
    }

    /** The border's paint as this node holds it, or null. */
    public Paint borderColor() {
        return (Paint) props.get(PropKey.BORDER_COLOR);
    }

    /** The border's colour in {@code theme}, or null. */
    public Color borderColor(Theme theme) {
        return resolve(borderColor(), theme);
    }

    public String textString() {
        return (String) props.get(PropKey.TEXT);
    }

    /** How this node gives way when its parent is short of room ({@code Node.yields}), or null for not at all. */
    public dev.vexelray.gui.core.layout.Yield yields() {
        return (dev.vexelray.gui.core.layout.Yield) props.get(PropKey.YIELDS);
    }

    /** Where this label is cut when it does not fit ({@code Node.ellipsis}), or null for at its edge. */
    public dev.vexelray.gui.core.text.Ellipsis ellipsis() {
        return (dev.vexelray.gui.core.text.Ellipsis) props.get(PropKey.ELLIPSIS);
    }

    /**
     * The text as drawn: {@link #cutText} where the layout cut it to fit, else the text. What the compute phase bakes
     * geometry for and the renderer draws; everything that reads the text as data reads {@link #textString}.
     */
    public String drawnText() {
        return cutText != null ? cutText : textString();
    }

    public Length textSize() {
        return len(PropKey.TEXT_SIZE, DEFAULT_TEXT_SIZE);
    }

    /** The text's paint as this node holds it, or null when it never stated one (and is drawn in the theme's ink). */
    public Paint textColor() {
        return (Paint) props.get(PropKey.TEXT_COLOR);
    }

    /** The declared text colour in {@code theme}, or null when the node never stated one. */
    public Color textColor(Theme theme) {
        Paint ink = textColor();   // not shaded: the framework lifts a surface under the pointer, not the words on it
        return ink == null ? null : ink.in(theme);
    }

    public TextLayout.HAlign hAlign() {
        Object a = props.get(PropKey.H_ALIGN);
        return a != null ? (TextLayout.HAlign) a : TextLayout.HAlign.LEFT;
    }

    public TextLayout.VAlign vAlign() {
        Object a = props.get(PropKey.V_ALIGN);
        return a != null ? (TextLayout.VAlign) a : TextLayout.VAlign.MIDDLE;
    }

    /** Whether this text node is an editable text field. */
    public boolean editable() {
        return Boolean.TRUE.equals(props.get(PropKey.EDITABLE));
    }

    /**
     * The font family this node's text is in, as it was set: a family key ({@code String}), a family index
     * ({@code Integer}), or null for the font set's first family. Resolved against the application's set by
     * {@code TextFaces}, not here — the model knows the request, not what fonts were baked.
     */
    public Object font() {
        return props.get(PropKey.FONT);
    }

    /** This node's text weight, 100–1000; 400 when unset. */
    public int fontWeight() {
        Object v = props.get(PropKey.FONT_WEIGHT);
        return v instanceof Integer i ? i : 400;
    }

    /** This node's text slope; upright when unset. */
    public dev.vexelray.text.FontSet.Slope fontSlope() {
        Object v = props.get(PropKey.FONT_SLOPE);
        return v instanceof dev.vexelray.text.FontSet.Slope s ? s : dev.vexelray.text.FontSet.Slope.NORMAL;
    }

    /** Whether this text node holds multiple lines (Enter inserts '\n'; the node scrolls vertically). */
    public boolean multiline() {
        return Boolean.TRUE.equals(props.get(PropKey.MULTILINE));
    }

    /** Whether long lines wrap at the content width instead of scrolling horizontally. */
    public boolean wordWrap() {
        return Boolean.TRUE.equals(props.get(PropKey.WORD_WRAP));
    }

    /** Whether this text node shows a gutter of hard-line numbers down its left edge. */
    public boolean lineNumbers() {
        return Boolean.TRUE.equals(props.get(PropKey.LINE_NUMBERS));
    }

    /** Hard lines in this node's text — {@code '\n'} count plus one. Wrapping does not add hard lines. */
    public int hardLineCount() {
        String s = textString();
        if (s == null || s.isEmpty()) {
            return 1;
        }
        int lines = 1;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) == '\n') {
                lines++;
            }
        }
        return lines;
    }

    /**
     * Whether this text node's lines wrap to its content width. A label does unless told otherwise — wrapping is
     * how a caption behaves — and an explicit {@code wordWrap(false)} (a button face, a status cell, a fixed-height
     * row) keeps it to one line, cut off at its edge. An editable field wraps only when asked, and only when
     * multiline, because the alternative (scrolling horizontally) is what a single-line field is for. So the
     * prop's <em>absence</em> reads oppositely on the two: a label takes "not set" as wrap, a field as don't.
     *
     * <p>Both the layout (which needs the wrapped line count to size the node) and the compute phase (which
     * breaks the lines) ask this, so the rule has one home.
     */
    public boolean wrapsText() {
        if (!editable()) {
            return !Boolean.FALSE.equals(props.get(PropKey.WORD_WRAP));
        }
        return multiline() && wordWrap();
    }

    /** Caret offset into the text, or {@code -1} for no caret. */
    public int caret() {
        Object c = props.get(PropKey.CARET);
        return c instanceof Integer i ? i : -1;
    }

    /** Whether the caret is shown this blink phase (only meaningful when {@link #caret()} >= 0). */
    public boolean caretOn() {
        return Boolean.TRUE.equals(props.get(PropKey.CARET_ON));
    }

    /** Selection start offset (character index), or {@code -1} for no selection. */
    public int selectStart() {
        Object v = props.get(PropKey.SELECT_START);
        return v instanceof Integer i ? i : -1;
    }

    /** Selection end offset (character index), or {@code -1} for no selection. */
    public int selectEnd() {
        Object v = props.get(PropKey.SELECT_END);
        return v instanceof Integer i ? i : -1;
    }

    /** Which whitespace this text node marks with a dot. */
    public dev.vexelray.gui.core.text.Whitespace whitespace() {
        Object v = props.get(PropKey.WHITESPACE);
        return v instanceof dev.vexelray.gui.core.text.Whitespace w ? w : dev.vexelray.gui.core.text.Whitespace.NONE;
    }

    /** Whether this text node marks where its newlines are. */
    public boolean lineEnds() {
        return Boolean.TRUE.equals(props.get(PropKey.LINE_ENDS));
    }

    /** The formatting spans on this text node (empty if none). */
    @SuppressWarnings("unchecked")
    public java.util.List<dev.vexelray.gui.core.text.Span> spans() {
        Object v = props.get(PropKey.SPANS);
        return v instanceof java.util.List<?> list ? (java.util.List<dev.vexelray.gui.core.text.Span>) list
                : java.util.List.of();
    }

    /** The effects this node's spans name, by key (empty if none): docs/plans/rich-text.md §1. */
    @SuppressWarnings("unchecked")
    public java.util.Map<String, dev.vexelray.gui.core.text.Effect> effects() {
        Object v = props.get(PropKey.EFFECTS);
        return v instanceof java.util.Map<?, ?> map ? (java.util.Map<String, dev.vexelray.gui.core.text.Effect>) map
                : java.util.Map.of();
    }

    /** The per-instance values of this node's effects, by key (empty if none): docs/plans/rich-text.md §2. */
    @SuppressWarnings("unchecked")
    public java.util.Map<String, float[]> effectValues() {
        Object v = props.get(PropKey.EFFECT_VALUES);
        return v instanceof java.util.Map<?, ?> map ? (java.util.Map<String, float[]>) map : java.util.Map.of();
    }

    public Direction direction() {
        Object d = props.get(PropKey.DIRECTION);
        return d != null ? (Direction) d : Direction.ROW;
    }

    public Justify justify() {
        Object j = props.get(PropKey.JUSTIFY);
        return j != null ? (Justify) j : Justify.START;
    }

    public AlignItems alignItems() {
        Object a = props.get(PropKey.ALIGN_ITEMS);
        return a != null ? (AlignItems) a : AlignItems.STRETCH;
    }

    public Length width() {
        return len(PropKey.WIDTH, Length.AUTO);
    }

    public Length height() {
        return len(PropKey.HEIGHT, Length.AUTO);
    }

    public Length padding() {
        return len(PropKey.PADDING, Length.ZERO);
    }

    /** Horizontal padding (left = right): {@code PADDING_X} if set, else the uniform {@code PADDING}, else zero. */
    public Length paddingX() {
        Object v = props.get(PropKey.PADDING_X);
        return v instanceof Length l ? l : padding();
    }

    /** Vertical padding (top = bottom): {@code PADDING_Y} if set, else the uniform {@code PADDING}, else zero. */
    public Length paddingY() {
        Object v = props.get(PropKey.PADDING_Y);
        return v instanceof Length l ? l : padding();
    }

    public Length margin() {
        return len(PropKey.MARGIN, Length.ZERO);
    }

    /** What this node means, or {@code ""} when the widget that built it declared nothing (see {@link PropKey#ROLE}). */
    public String role() {
        Object v = props.get(PropKey.ROLE);
        return v instanceof String s ? s : "";
    }

    /** What this node was explicitly called, or {@code ""} when its name is derived (see {@link PropKey#NAME}). */
    public String name() {
        Object v = props.get(PropKey.NAME);
        return v instanceof String s ? s : "";
    }

    /** How many items the collection this node is holds, or {@code -1} when it is not one (see {@link PropKey#ITEM_COUNT}). */
    public int itemCount() {
        return count(PropKey.ITEM_COUNT);
    }

    /** This item's 0-based position in its collection, or {@code -1} when it is not one (see {@link PropKey#ITEM_INDEX}). */
    public int itemIndex() {
        return count(PropKey.ITEM_INDEX);
    }

    /** This item's depth in its hierarchy, 0 at the top, or {@code -1} when undeclared (see {@link PropKey#ITEM_LEVEL}). */
    public int itemLevel() {
        return count(PropKey.ITEM_LEVEL);
    }

    private int count(PropKey key) {
        Object v = props.get(key);
        return v instanceof Integer i ? i : -1;
    }

    /** Whether this node itself is disabled (see {@link PropKey#DISABLED}); {@link #disabledInTree()} is the rule. */
    public boolean disabled() {
        return Boolean.TRUE.equals(props.get(PropKey.DISABLED));
    }

    /**
     * Whether this node and every ancestor are {@link #visible()}: whether the person can see it at all, which a node's
     * own {@code visible()} does not say once something above it is hidden. Ancestors are walked on each call.
     */
    public boolean shownInTree() {
        for (RetainedNode n = this; n != null; n = n.parent) {
            if (!n.visible()) {
                return false;
            }
        }
        return true;
    }

    /** Whether this node or any ancestor is disabled — which is what decides whether the user can act on it. */
    public boolean disabledInTree() {
        for (RetainedNode n = this; n != null; n = n.parent) {
            if (n.disabled()) {
                return true;
            }
        }
        return false;
    }

    /**
     * The part of the chain from {@code hit} up that is open to the user: {@code hit} itself when nothing on the
     * way up is disabled, else the parent of the outermost disabled node — the nearest ancestor outside the
     * disabled subtree. Null for null, or when the root itself is disabled.
     */
    public static RetainedNode enabledPart(RetainedNode hit) {
        RetainedNode open = hit;
        for (RetainedNode n = hit; n != null; n = n.parent) {
            if (n.disabled()) {
                open = n.parent;
            }
        }
        return open;
    }

    /**
     * Whether this node (and its subtree) is pointer-transparent (see {@link PropKey#HIT_INERT}) — declared so, or
     * {@link #leaving}: a node on its way out is never the thing a click acts on.
     */
    public boolean hitInert() {
        return leaving || Boolean.TRUE.equals(props.get(PropKey.HIT_INERT));
    }

    /** Whether no motion source hears of this node's children, whose motion it owns ({@link PropKey#OWN_CHILD_MOTION}). */
    public boolean ownsChildMotion() {
        return Boolean.TRUE.equals(props.get(PropKey.OWN_CHILD_MOTION));
    }

    /** Whether a colour written to this node is drawn at once (see {@link PropKey#PAINT_CUTS}). */
    public boolean paintCuts() {
        return Boolean.TRUE.equals(props.get(PropKey.PAINT_CUTS));
    }

    /** Whether this node floats out of its parent's flow (see {@link PropKey#FLOAT_X}). */
    public boolean floating() {
        return lifted
                || props.get(PropKey.FLOAT_X) instanceof Length && props.get(PropKey.FLOAT_Y) instanceof Length;
    }

    /** Whether this node floats and keeps its parent's viewport out from under it (see {@link PropKey#DOCK}). */
    public boolean docked() {
        return floating() && props.get(PropKey.DOCK) instanceof dev.vexelray.gui.core.layout.Dock;
    }

    /** The edge this docked float keeps its parent's content away from; {@code TOP} when it is not docked. */
    public dev.vexelray.gui.core.layout.Dock dockEdge() {
        return props.get(PropKey.DOCK) instanceof dev.vexelray.gui.core.layout.Dock d
                ? d : dev.vexelray.gui.core.layout.Dock.TOP;
    }

    /** The rectangle this float must not cover (see {@link PropKey#KEEP_CLEAR}), or null for none. */
    public dev.vexelray.gui.core.layout.KeepClear keepClear() {
        return props.get(PropKey.KEEP_CLEAR) instanceof dev.vexelray.gui.core.layout.KeepClear k ? k : null;
    }

    /** The floating x offset from the parent's border-box origin (only meaningful when {@link #floating()}). */
    public Length floatX() {
        return len(PropKey.FLOAT_X, Length.ZERO);
    }

    /** The floating y offset from the parent's border-box origin (only meaningful when {@link #floating()}). */
    public Length floatY() {
        return len(PropKey.FLOAT_Y, Length.ZERO);
    }

    public Length gap() {
        return len(PropKey.GAP, Length.ZERO);
    }

    /** Whether horizontal overflow may scroll (default true = auto scrollbar). */
    public boolean scrollXAllowed() {
        // Wrapped text never scrolls horizontally: there is nothing to the right of a wrapped line to reach, so
        // an h-scrollbar there would be chrome for an axis that cannot move. Not overridable.
        if (hasText() && wrapsText()) {
            return false;
        }
        Object v = props.get(PropKey.SCROLL_X);
        if (v instanceof Boolean b) {
            return b;   // an explicit choice always wins
        }
        // A single-line input masks its overflow at the edge and scrolls with the caret; a scrollbar under a
        // one-line box is chrome nobody asked for. A label told not to wrap is cut off at its edge the same way: it
        // has no caret to follow, and before wordWrap(false) reached labels none ever had an h-bar. Multi-line
        // editors and containers still default to scrolling.
        return !(hasText() && !(editable() && multiline()));
    }

    /** Whether vertical overflow may scroll (default true = auto scrollbar). */
    public boolean scrollYAllowed() {
        Object v = props.get(PropKey.SCROLL_Y);
        return !(v instanceof Boolean b) || b;
    }

    /**
     * Whether this node said whether it scrolls horizontally ({@code Node.scroll}), rather than taking the default.
     * The layout gives an undeclared container a scrollbar only where it is long enough to hold a usable one.
     */
    public boolean scrollXDeclared() {
        return props.get(PropKey.SCROLL_X) instanceof Boolean;
    }

    /** As {@link #scrollXDeclared}, vertically. */
    public boolean scrollYDeclared() {
        return props.get(PropKey.SCROLL_Y) instanceof Boolean;
    }

    /** Whether this node takes part in layout, drawing and hit-testing (default true). See {@link PropKey#VISIBLE}. */
    public boolean visible() {
        return !Boolean.FALSE.equals(props.get(PropKey.VISIBLE));
    }

    /**
     * What this node is to the window manager ({@link PropKey#WINDOW_REGION}), or {@code null} for ordinary UI —
     * read off the laid-out tree by the host each frame in a window with application-drawn chrome.
     */
    public dev.vexelray.gui.core.WindowRegion windowRegion() {
        Object v = props.get(PropKey.WINDOW_REGION);
        return v instanceof dev.vexelray.gui.core.WindowRegion r ? r
                : v instanceof dev.vexelray.gui.core.WindowEdge ? dev.vexelray.gui.core.WindowRegion.RESIZE : null;
    }

    /** The edge this node sizes the window from when it is a {@link #windowRegion() RESIZE} grip, else {@code null}. */
    public dev.vexelray.gui.core.WindowEdge windowEdge() {
        return props.get(PropKey.WINDOW_REGION) instanceof dev.vexelray.gui.core.WindowEdge e ? e : null;
    }

    /** Whether this node grows past its slot to fit its content ({@link PropKey#OVERHANG}). */
    public boolean overhang() {
        return Boolean.TRUE.equals(props.get(PropKey.OVERHANG));
    }

    /**
     * The nodes the last layout grew past their slots, in paint order. Kept on the root, which is the one node it is
     * read from; empty, and allocated only when asked, everywhere else.
     */
    public java.util.List<RetainedNode> overhangs() {
        if (overhangs == null) {
            overhangs = new java.util.ArrayList<>(2);
        }
        return overhangs;
    }

    /** Whether this node is a {@code Scroller} ({@link PropKey#SCROLLER}). */
    public boolean scroller() {
        return Boolean.TRUE.equals(props.get(PropKey.SCROLLER));
    }

    /** The scroll-edge lock for this container (default {@link ScrollLock#NONE}). */
    public ScrollLock scrollLock() {
        Object v = props.get(PropKey.SCROLL_LOCK);
        return v instanceof ScrollLock s ? s : ScrollLock.NONE;
    }

    private Length len(PropKey key, Length dflt) {
        Object v = props.get(key);
        return v instanceof Length l ? l : dflt;
    }

    // --- scrollbar thumb geometry (shared by the renderer and input dispatch so grab-testing matches drawing) ---

    /**
     * Inset of the thumb from the ends of its rail, matching the 0.2·scrollbar side inset — so the pill sits
     * inside the track's border at the extremes instead of overlapping it. Shared by the rects below and the
     * dispatcher's drag math, which must agree on the travel range.
     */
    public float thumbInsetPx() {
        return scrollbarPx * 0.2f;
    }

    /** Vertical thumb length in px (proportional to the visible fraction, floored so it stays grabbable). */
    public float vThumbLen() {
        if (contentH <= 0f) {
            return 0f;
        }
        float available = Math.max(0f, viewH - 2f * thumbInsetPx());
        return Math.min(available, Math.max(scrollbarPx * 2f, viewH * (viewH / contentH)));
    }

    /** Horizontal thumb length in px. */
    public float hThumbLen() {
        if (contentW <= 0f) {
            return 0f;
        }
        float available = Math.max(0f, viewW - 2f * thumbInsetPx());
        return Math.min(available, Math.max(scrollbarPx * 2f, viewW * (viewW / contentW)));
    }

    /** Vertical thumb travel in px — the y range the thumb's top moves through as scrollY spans its range. */
    public float vThumbTravel() {
        return Math.max(0f, viewH - 2f * thumbInsetPx() - vThumbLen());
    }

    /** Horizontal thumb travel in px. */
    public float hThumbTravel() {
        return Math.max(0f, viewW - 2f * thumbInsetPx() - hThumbLen());
    }

    /** Vertical thumb rect {x, y, w, h} in the right-hand reserved strip. */
    public float[] vThumbRect() {
        float max = Math.max(0f, contentH - viewH);
        float frac = max > 0f ? scrollY / max : 0f;
        float y = viewY + thumbInsetPx() + frac * vThumbTravel();
        return new float[]{viewX + viewW + scrollbarPx * 0.2f, y, scrollbarPx * 0.6f, vThumbLen()};
    }

    /** Horizontal thumb rect {x, y, w, h} in the bottom reserved strip. */
    public float[] hThumbRect() {
        float max = Math.max(0f, contentW - viewW);
        float frac = max > 0f ? scrollX / max : 0f;
        float x = viewX + thumbInsetPx() + frac * hThumbTravel();
        return new float[]{x, viewY + viewH + scrollbarPx * 0.2f, hThumbLen(), scrollbarPx * 0.6f};
    }
}
