package dev.vexelray.gui.core;

import dev.vexelray.canvas.Color;
import dev.vexelray.canvas.ImageFilter;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.layout.LayoutEnums;
import dev.vexelray.gui.core.layout.LayoutEnums.AlignItems;
import dev.vexelray.gui.core.layout.NodeLayout;
import dev.vexelray.gui.core.layout.LayoutEnums.Direction;
import dev.vexelray.gui.core.layout.LayoutEnums.Justify;
import dev.vexelray.gui.core.model.Mutation;
import dev.vexelray.gui.core.model.PropKey;
import dev.vexelray.gui.core.style.Finish;
import dev.vexelray.gui.core.style.Paint;
import dev.vexelray.gui.draw.Picture;
import dev.vexelray.text.TextLayout;
import dev.vexelray.vulkan.present.SampledImage;

/**
 * A write-only, identity-stable handle to a node — safe to hold and call from any thread. Every setter enqueues a
 * mutation on the shared {@link MutationSink}; the GUI thread applies them to the retained model. Editing a node
 * never mints a new identity, so state stays attached (architecture.md §3). Fluent: setters return {@code this}.
 */
public final class Node {

    private final long id;
    private final MutationSink sink;
    private final LayoutReader reads;

    Node(long id, MutationSink sink) {
        this(id, sink, null);
    }

    Node(long id, MutationSink sink, LayoutReader reads) {
        this.id = id;
        this.sink = sink;
        this.reads = reads;
    }

    public long id() {
        return id;
    }

    /**
     * This node's computed layout from the latest published snapshot (docs/reference/layout-read-model.md) — position,
     * size, scroll and overflow. Synchronous and lock-free, and <b>one frame stale</b> (the latency the framework
     * already accepts for input); returns {@link NodeLayout#ABSENT} before the node's first layout. This is a read
     * of a published snapshot, not a live poke into the model — the handle stays write-only for mutations.
     */
    public NodeLayout layout() {
        return reads == null ? NodeLayout.ABSENT : reads.snapshot().node(id);
    }

    // --- visual ---

    /** A colour the look does not decide — the same in every theme. For one it does, pass a {@link Paint}. */
    public Node background(Color c) {
        return background(Paint.of(c));
    }

    /**
     * Fill this node with {@code paint}, resolved against the tree's theme every frame — so
     * {@code background(Role.PANEL)} follows a theme swapped after the fact, and
     * {@code background(Role.ACTION.at(state))} is how a state handler says what the pointer did. Null removes it.
     */
    public Node background(Paint paint) {
        return prop(PropKey.BACKGROUND, paint);
    }

    /**
     * Draw {@code image} across this node's box — a picture, an icon, or a <b>viewport</b> showing a scene another
     * pipeline rendered into a target this frame. Pass null to clear it.
     *
     * <p>The node stays an ordinary box: it sizes by flex like any other, and its corner radius, border, clip and
     * subtree transforms apply to the image unchanged. That is the whole of what makes a viewport cheap here —
     * there is no viewport node, because a box that samples already is one. The image is drawn between the
     * background and the border, so a background shows through anything transparent and a border frames it.
     *
     * <p>Thread-safe like every setter: the handle is posted as a mutation and applied on the GUI thread. The
     * image itself must stay valid until a frame that no longer names it has been presented.
     */
    public Node image(SampledImage image) {
        prop(PropKey.IMAGE_REGION, null);
        return prop(PropKey.IMAGE, image);
    }

    /**
     * Draw the {@code region} of {@code image} across this node's box — one cell of a sheet, one frame of an
     * animation, one icon of a set. Everything {@link #image(SampledImage)} says still holds; only the part of the
     * texture sampled is narrowed.
     *
     * <p>This is what makes an animation cost nothing on the GPU. Bake the frames into <b>one</b> texture, hand it
     * here once, and advance the region on a clock: no per-frame upload, no second descriptor set, and no run
     * boundary in the vertex buffer, because the bound handle never changed. {@link ImageRegion#cell} is the
     * sprite-sheet form of that.
     *
     * <pre>{@code
     * node.image(sheet, ImageRegion.cell(frame, columns, rows));
     * }</pre>
     *
     * <p>Passing a null region is {@link #image(SampledImage)}: the whole texture. Passing a null image clears
     * both, so a node is never left sampling a region of a texture it no longer has.
     */
    public Node image(SampledImage image, ImageRegion region) {
        prop(PropKey.IMAGE_REGION, image == null ? null : region);
        return prop(PropKey.IMAGE, image);
    }

    /**
     * Draw whichever slot of {@code feed} is shown across this node's box: a picture handed in from off the GUI thread
     * (docs/plans/frame-contract.md D). No texture is needed in hand: each device that draws the node uploads the slot
     * shown when it changes, and a slot handed over later asks for its own frame. Everything {@link #image(SampledImage)}
     * says about the box still holds. Null clears it, as a null image does. Closing the feed is its owner's, once no node
     * should show it; a node still naming a closed feed draws nothing.
     */
    public Node image(Feed feed) {
        return image(feed, null);
    }

    /**
     * Draw the {@code region} of whichever slot of {@code feed} is shown across this node's box: one cell of a sheet
     * held in a still feed, a crop, or the picture read the other way (a region with its corners swapped mirrors it).
     * Everything {@link #image(Feed)} says still holds, and the region is the same for every slot, as it is for every
     * frame of {@link #image(SampledImage, ImageRegion)}'s animation: moving it uploads nothing and lands nothing.
     *
     * <p>Passing a null region is {@link #image(Feed)}: the whole picture. Passing a null feed clears both.
     */
    public Node image(Feed feed, ImageRegion region) {
        if (feed != null && feed.deviceWritten()) {
            throw new IllegalArgumentException("a feed written on the device holds buffers a technique binds "
                    + "(TechniqueView.bind), not pictures a node shows: " + feed);
        }
        prop(PropKey.IMAGE_REGION, feed == null ? null : region);
        return prop(PropKey.IMAGE, feed);
    }

    /**
     * Draw what {@code view}'s techniques record across this node's box (docs/plans/device-feed.md C): the host records
     * them into each frame that draws the node, at the size the view was given. Everything {@link #image(SampledImage)}
     * says about the box holds. Null clears it. Closing the view is its owner's, once no node should show it.
     */
    public Node image(TechniqueView view) {
        prop(PropKey.IMAGE_REGION, null);
        return prop(PropKey.IMAGE, view);
    }

    /**
     * Scale this node's image with {@code filter} rather than the sampler's own bilinear: for a picture, where how
     * it is scaled is a choice — square pixels to look at them, a smooth bell to hide them. The filter needs the
     * texture's size in texels, which its handle does not give, so say it here: whoever sets the image knows it.
     * Pass a null filter for bilinear again. Survives a change of image, so set it again with a texture of
     * another size. See {@link ImageFilter} for the filters and what each costs.
     */
    public Node imageFilter(ImageFilter filter, int textureWidth, int textureHeight) {
        return prop(PropKey.IMAGE_SCALING, filter == null || filter == ImageFilter.BILINEAR
                || textureWidth <= 0 || textureHeight <= 0
                ? null : new ImageScaling(filter, textureWidth, textureHeight));
    }

    /**
     * Draw a shape from a signed distance field across this node's box, in its tint and with its look's effects: an
     * icon, sharp at any size and in any colour from one small texture. The field's margin round the shape's square is
     * drawn out past the box, for its effects. Drawn over the node's own image, under its border. Null clears it.
     */
    public Node field(ImageField field) {
        return prop(PropKey.FIELD, field);
    }

    /**
     * Draw a drawing in signed distance graphics across this node's box: full colour, every edge sharp at any size,
     * fitted with its aspect kept and centred. A paint that names a role takes the theme's colour of that name, so one
     * drawing follows the light and the dark theme. Drawn over the node's own image and field, under its border. Null
     * clears it.
     */
    public Node sdg(ImageSdg drawing) {
        return prop(PropKey.SDG, drawing);
    }

    /**
     * {@link #field(ImageField)} from its parts: {@code side} is the texture's size in texels and {@code spread} the
     * margin round the shape's square. A null texture clears it.
     */
    public Node field(SampledImage texture, int side, int spread, dev.vexelray.canvas.Color tint) {
        return field(texture == null ? null : new ImageField(texture, side, spread, tint));
    }

    /** As above, the tint a paint: a {@code Role} follows the theme, fading with the tree when it is swapped. */
    public Node field(SampledImage texture, int side, int spread, Paint tint) {
        return field(texture == null ? null : new ImageField(texture, side, spread, tint));
    }

    /**
     * Draw {@code picture} inside this node's box — a plot, a diagram, a sparkline. Marks are in pixels with
     * {@code (0, 0)} at the box's top-left corner, so a drawing is authored against the box's own size and knows
     * nothing about where on screen the box ended up. Pass null to clear it.
     *
     * <p>The node stays an ordinary box, exactly as with {@link #image}: it sizes by flex, and its border, clip
     * and subtree transforms apply to the drawing unchanged. Nothing here is laid out or hit-tested mark by mark
     * — a picture is one value, and replacing it is one prop write rather than a subtree of reconciled nodes.
     * That is what makes a picture the right size of thing for a plot: hundreds of marks, none of which wants
     * layout, all of which change together whenever the window does.
     *
     * <p>The drawing is <b>clipped to the box</b>, and it is in pixels rather than {@code Length}s — see
     * {@link PropKey#PICTURE} for why both of those are so.
     */
    public Node picture(Picture picture) {
        return prop(PropKey.PICTURE, picture);
    }

    /**
     * Draw {@code picture} <b>over</b> this node and everything under it — over its border, its text and its
     * children. The same value {@link #picture} takes and the same pixel frame, painted at the other end of the
     * node. Pass null to clear it.
     *
     * <p>{@link #picture} is content, so it goes inside the frame the node draws around it; this is a
     * <em>decoration</em>, so it goes on top. That is the whole distinction, and it is why they are two slots:
     * a sweep across a field that just took a command has to be visible over the command, and it must not evict
     * the plot a node was already drawing.
     *
     * <p><b>Third of the visual transforms</b> (architecture.md §7), with {@link #opacity} and
     * {@link #translate}: nothing reflows, nothing is measured, nothing is hit-tested — and its identity value
     * is null, so a framework that put one on can take it off again without knowing what was there before. That
     * is what makes it the surface a one-shot cue can be played on (see {@code Cue} in {@code -widget}).
     *
     * <p>Clipped to the border box, and it travels with the node's own {@link #translate}. The box's corner radii
     * are on {@link NodeLayout}, so an overlay can hug the shape it is decorating.
     */
    public Node overlay(Picture picture) {
        return prop(PropKey.OVERLAY, picture);
    }

    /**
     * The ring this node shows while it holds keyboard focus, in place of the theme's. Pass
     * {@code FocusRing.NONE} for a node that marks focus as part of something larger (a list painting its lead
     * row), one axis changed from {@code gui.theme().focusRing()} for a control that needs a different ring, or
     * null to go back to the theme's.
     *
     * <p>Not inherited: it applies to this node when it is the focused one, and says nothing about its children.
     */
    public Node focusRing(dev.vexelray.gui.core.style.FocusRing ring) {
        return prop(PropKey.FOCUS_RING, ring);
    }

    /**
     * Put this node and its subtree in a theme of their own: {@code scope} applied to the theme around them. Every
     * paint below is drawn in it and every length the theme decides ({@code Shape}, {@code Density}, {@code Type}) is
     * laid out in it, while the rest of the tree keeps its own — so a role mapped for one part of a window reaches only
     * that part:
     *
     * {@snippet :
     * cards.theme(t -> t.map(Role.LINE, QUIET));   // the cards' edges are quiet; a dialog's are not
     * sidebar.theme(t -> Theme.LIGHT);             // a light panel in a dark window
     * }
     *
     * <p>Derived from the theme around it rather than fixed, so a swap of the tree's theme ({@code Gui.theme}) reaches
     * the subtree too, still with its own decisions on top; and scopes nest, each applied to what the one above it
     * made. {@code scope} is called once per theme it is applied to, not per frame, and its answer is kept. Null puts
     * the subtree back in the theme around it.
     */
    public Node theme(java.util.function.UnaryOperator<dev.vexelray.gui.core.style.Theme> scope) {
        return prop(PropKey.THEME, scope);
    }

    public Node corner(Length radius) {
        return prop(PropKey.CORNER, radius);
    }

    /** Independent top and bottom corner radii — a tab is {@code corner(r, Length.ZERO)}. */
    public Node corner(Length top, Length bottom) {
        prop(PropKey.CORNER, top);
        return prop(PropKey.CORNER_BOTTOM, bottom);
    }

    /**
     * Select the font family this node's text measures and renders in, by its index among the application's
     * families in {@code fonts.json} order. In the standard set 0 is {@code sans}, the UI face, and 1 is
     * {@code mono} — what these indices always meant. An index past the last family degrades to the last.
     *
     * @see #font(String) to name the family instead, which is the form that survives a reordered manifest
     */
    public Node font(int family) {
        return prop(PropKey.FONT, family);
    }

    /**
     * Select the font family this node's text measures and renders in, by its key in the application's
     * {@code FontSet} — {@code "sans"}, {@code "mono"}, or whatever the application's build named its families.
     * A key the set does not have is a programming error, reported when the node is first measured.
     */
    public Node font(String family) {
        return prop(PropKey.FONT, family);
    }

    /**
     * The weight of this node's text, 100–1000: 700 is bold. Drawn and measured in the family's face nearest it
     * (docs/plans/font-families.md §3.2), so a weight the family was not built with still gets a face. A span can
     * set its own range differently.
     */
    public Node fontWeight(int weight) {
        if (weight < 1 || weight > 1000) {
            throw new IllegalArgumentException("a weight is 1-1000: " + weight);
        }
        return prop(PropKey.FONT_WEIGHT, weight);
    }

    /** Bold text — weight 700. */
    public Node bold() {
        return fontWeight(700);
    }

    /** The slope of this node's text: upright, italic or oblique. A span can set its own range differently. */
    public Node fontSlope(dev.vexelray.text.FontSet.Slope slope) {
        return prop(PropKey.FONT_SLOPE, java.util.Objects.requireNonNull(slope, "slope"));
    }

    /** Italic text. */
    public Node italic() {
        return fontSlope(dev.vexelray.text.FontSet.Slope.ITALIC);
    }

    public Node border(Length width, Color color) {
        return border(width, Paint.of(color));
    }

    /** A border of {@code width} in {@code paint}, resolved against the tree's theme every frame. */
    public Node border(Length width, Paint paint) {
        prop(PropKey.BORDER_WIDTH, width);
        return prop(PropKey.BORDER_COLOR, paint);
    }

    /**
     * Float this node above its surroundings: a soft drop shadow of this blur radius under its background.
     * Purely visual — the shadow reserves no space and moves no layout. {@code Length.ZERO} removes it.
     */
    public Node elevation(Length blur) {
        return prop(PropKey.ELEVATION, blur);
    }

    /**
     * Light this node's background: an embossed edge highlight from a fixed top-left light plus a subtle vertical
     * luminance gradient, both analytic functions of the background's own SDF. The colour props are untouched —
     * the light modulates whatever {@link #background} is set to, so hover/press restyles keep working.
     */
    public Node lit(boolean lit) {
        return lit(Finish.of(lit));
    }

    /** As {@link #lit(boolean)}, decided by the tree's theme every frame: {@link Finish#LIT} is "as the look says". */
    public Node lit(Finish lit) {
        return prop(PropKey.LIT, lit);
    }

    /**
     * Fade this node and its whole subtree: every colour the renderer emits for it is multiplied by
     * {@code opacity}, and a nested opacity multiplies again. 1 is opaque (the default), 0 draws nothing.
     *
     * <p><b>A visual transform, not a layout input</b> (architecture.md §7): fading a node moves nothing and
     * measures nothing, so it never reflows — that is what makes it cheap enough to drive every frame. It is also
     * why it is <em>only</em> visual: a fully faded node still occupies its box and, unless it is also
     * {@link #hitInert}, is still the thing under the pointer. Anything that fades something out from under the
     * user should say both.
     *
     * <p>The alpha applies per primitive rather than to the subtree as a composited group; see
     * {@link PropKey#OPACITY} for what that costs and why it is the right trade here.
     */
    public Node opacity(float opacity) {
        return prop(PropKey.OPACITY, Math.max(0f, Math.min(1f, opacity)));
    }

    /**
     * Draw this node and its subtree offset by {@code (emX, emY)} multiples of the em, without moving it.
     * That is the root em under zoom and density, the basis every {@link Length#em} resolves against: the same
     * number on every node, and <b>not</b> this node's text size.
     *
     * <p>The other half of the visual-transform layer (architecture.md §7), and the same bargain as
     * {@link #opacity}: nothing reflows, nothing is measured, so it is cheap enough to drive every frame. In em
     * so that it scales with zoom and density like every other relative measure here — and because a
     * {@link Length} would have to be resolved by the layout pass, which does not re-run for a visual prop and so
     * would leave the animation working against a stale px value. Multiples of the em need only what the renderer
     * already has.
     *
     * <p><b>The node still lays out, reports, and is hit where it was.</b> Displacement is a fact about drawing,
     * so a translated node's {@link #layout()} rect and its pointer target stay where the layout put them. Pair
     * this with {@link #hitInert}(true) on anything the pointer could be over while it moves, and give the parent
     * {@link #clip}(true) unless it is meant to escape.
     */
    public Node translate(float emX, float emY) {
        prop(PropKey.TRANSLATE_X, emX == 0f ? null : emX);
        return prop(PropKey.TRANSLATE_Y, emY == 0f ? null : emY);
    }

    /**
     * Draw this node and its subtree turned {@code degrees} clockwise about the centre of its box, without turning
     * its box. The third member of the visual-transform layer (architecture.md §7), with {@link #opacity} and
     * {@link #translate}, and the same bargain: nothing reflows and nothing is measured, so it is cheap enough to
     * drive every frame. A node that is translated too turns about where it is drawn.
     *
     * <p><b>The node is still laid out, reported and hit upright</b>, where the layout put it: pair this with
     * {@link #hitInert}(true) where the pointer could be over it. <b>Clips do not turn</b>: the clips around it
     * cut it where it lands, which is what a parent's {@link #clip}(true) is for, and a clip inside it stays
     * upright, so turn content that does not clip within itself — a picture, a shape, a label. See
     * {@link PropKey#ROTATE}.
     */
    public Node rotate(float degrees) {
        float d = degrees % 360f;
        return prop(PropKey.ROTATE, d == 0f ? null : d);
    }

    /**
     * Draw this node and its subtree {@code factor} times as large about the centre of its box, without growing its
     * box: a visual transform with {@link #rotate}'s bargain. Not a magnified picture: edges stay one screen pixel
     * soft and text stays sharp at any factor, since every primitive's own frame scales with it. Hit and laid out
     * where layout put it; clips do not scale. Applied with a turn, both are about the same centre. See
     * {@link PropKey#SCALE}.
     */
    public Node scale(float factor) {
        if (!(factor > 0f)) {
            throw new IllegalArgumentException("a node is drawn at some size: " + factor);
        }
        return prop(PropKey.SCALE, factor == 1f ? null : factor);
    }

    /**
     * Mask this node's children to its border box. A scrolling container already clips its viewport; say this
     * when a container that does not scroll still has an edge — most obviously one that something
     * {@link #translate}s through, since a translated child adds no overflow and so never triggers the automatic
     * kind.
     */
    public Node clip(boolean clip) {
        return prop(PropKey.CLIP, clip ? Boolean.TRUE : null);
    }

    /**
     * Draw this node out from under its ancestors' clips: at {@code amount} above zero it is painted again over
     * the whole window, whole, where it already is, on a plate of the surface it sits on, faded by {@code amount}.
     * 0 (the default) does nothing. A name cut off by its column is shown in full without anything moving.
     *
     * <p>A visual transform like {@link #opacity}: nothing reflows, and — the property that makes it usable on
     * hover — <b>nothing is hit there</b>. The pointer still reaches this node only inside its clipped box, so what
     * it is on never changes, and the drawn-out part belongs to whatever lies beneath it. {@code Unclip} in
     * {@code -widget} drives it from hover, for nodes that are actually cut off.
     */
    public Node unclip(float amount) {
        float a = Math.max(0f, Math.min(1f, amount));
        return prop(PropKey.UNCLIP, a == 0f ? null : a);
    }

    // --- text ---

    public Node text(String s) {
        sink.post(new Mutation.SetText(id, s));
        return this;
    }

    public Node textSize(Length size) {
        return prop(PropKey.TEXT_SIZE, size);
    }

    public Node textColor(Color c) {
        return textColor(Paint.of(c));
    }

    /** Text in {@code paint}, resolved against the tree's theme every frame. Null is the theme's ink. */
    public Node textColor(Paint paint) {
        return prop(PropKey.TEXT_COLOR, paint);
    }

    /**
     * Draw this node's text sunken into the surface (letterpress): a soft shadow dropped below the glyphs and a
     * sharp black outline around them, for contrast on strong backgrounds (white on accent). Renderer-only —
     * glyph geometry is unchanged, so nothing reflows.
     */
    public Node textSunken(boolean sunken) {
        return textSunken(Finish.of(sunken));
    }

    /** As {@link #textSunken(boolean)}, decided by the tree's theme: {@link Finish#LETTERPRESS} is "as the look says". */
    public Node textSunken(Finish sunken) {
        return prop(PropKey.TEXT_SUNKEN, sunken);
    }

    public Node align(TextLayout.HAlign h, TextLayout.VAlign v) {
        prop(PropKey.H_ALIGN, h);
        return prop(PropKey.V_ALIGN, v);
    }

    /** Mark this text node editable (a text field). Editing state (caret) is carried by {@link #caret}. */
    public Node editable(boolean editable) {
        return prop(PropKey.EDITABLE, editable);
    }

    /**
     * Let this text node hold multiple lines: Enter inserts a newline instead of submitting, and the node scrolls
     * vertically to keep the caret in view rather than horizontally.
     */
    public Node multiline(boolean multiline) {
        return prop(PropKey.MULTILINE, multiline);
    }

    /**
     * Wrap long lines at the content width instead of scrolling horizontally. On an editable field it is only
     * meaningful with {@link #multiline}, and the field does not wrap until asked. A label wraps by default, and
     * {@code wordWrap(false)} keeps it to one line, cut off at its edge. A wrapped node never scrolls horizontally.
     */
    public Node wordWrap(boolean wrap) {
        return prop(PropKey.WORD_WRAP, wrap);
    }

    /**
     * Cut this label, when it is kept to one line and does not fit, between characters at {@code where}, an ellipsis
     * standing for what was taken out, rather than at its box's edge through a glyph. Only what is drawn is cut: the
     * text read back, and the accessible name, stay whole. No effect on a label that wraps, or on an editable field.
     */
    public Node ellipsis(dev.vexelray.gui.core.text.Ellipsis where) {
        return prop(PropKey.ELLIPSIS, where);
    }

    /**
     * Give up room when the children of this node's row (or column) ask for more than it has: down to {@code least},
     * before anything is cut off at the row's edge. The lowest {@code order} gives first, all it can, and then the next;
     * those of one order share. With an {@link #ellipsis} a label given less than its words draws them cut.
     *
     * {@snippet :
     * gui.row().children(
     *         gui.text(folder).wordWrap(false).ellipsis(Ellipsis.END).yields(0, Length.rem(3)),    // first
     *         gui.text(name).wordWrap(false).ellipsis(Ellipsis.END).yields(1, Length.rem(5)));     // then this
     * }
     *
     * <p>For a node sized to its content. One with a declared size said what it wants, and one that grows already has only
     * what is left over; neither yields. Settled in the layout that finds the row short, so nothing is a frame late, and
     * a row with room is laid out as if nobody had said this.
     */
    public Node yields(int order, Length least) {
        return prop(PropKey.YIELDS, new dev.vexelray.gui.core.layout.Yield(order, least));
    }

    /**
     * Show a gutter of hard-line numbers down the left edge. Numbers count {@code '\n'}s, not wrapped rows, so a
     * line that wraps onto three rows is numbered once. The gutter narrows the text area, and therefore the wrap.
     */
    public Node lineNumbers(boolean show) {
        return prop(PropKey.LINE_NUMBERS, show);
    }

    /**
     * Mark whitespace with a faint dot, in the cell each blank already occupies — which blanks is {@code mode}'s
     * call ({@link dev.vexelray.gui.core.text.Whitespace}). Drawn over the text, so nothing moves or reflows.
     */
    public Node whitespace(dev.vexelray.gui.core.text.Whitespace mode) {
        return prop(PropKey.WHITESPACE, mode == null ? dev.vexelray.gui.core.text.Whitespace.NONE : mode);
    }

    /**
     * Draw a faint mark just past the last character of every line a newline ends. The node cannot say what the
     * newline was — by the time text reaches it, every line end is one {@code '\n'} — so whether line ends are worth
     * marking is the application's call: typically, when its file uses a convention the platform does not.
     */
    public Node lineEnds(boolean show) {
        return prop(PropKey.LINE_ENDS, show);
    }

    /** Set the caret offset into the text (character index), or {@code -1} to hide the caret. */
    public Node caret(int offset) {
        return prop(PropKey.CARET, offset);
    }

    /** Set the caret blink phase — {@code true} shows the caret this instant, {@code false} hides it. */
    public Node caretOn(boolean on) {
        return prop(PropKey.CARET_ON, on);
    }

    /** Set the selection range (character offsets); {@code start == end} clears the selection. */
    public Node selection(int start, int end) {
        prop(PropKey.SELECT_START, start);
        return prop(PropKey.SELECT_END, end);
    }

    /**
     * Set the formatting spans (fg/bg/underline over character ranges) drawn on this text node. Replaces the whole
     * set; pass an empty list to clear. The list is copied defensively. See {@link dev.vexelray.gui.core.text.Span}.
     */
    public Node spans(java.util.List<dev.vexelray.gui.core.text.Span> spans) {
        return prop(PropKey.SPANS, spans == null ? java.util.List.of() : java.util.List.copyOf(spans));
    }

    /**
     * Say what draws each effect this node's spans name ({@link dev.vexelray.gui.core.text.Span#effect}): a key to an
     * {@link dev.vexelray.gui.core.text.Effect}. Replaces the whole map; null or empty clears it. A draw only: nothing
     * relays out (docs/plans/rich-text.md §1).
     */
    public Node effects(java.util.Map<String, dev.vexelray.gui.core.text.Effect> effects) {
        return prop(PropKey.EFFECTS, effects == null || effects.isEmpty() ? null : java.util.Map.copyOf(effects));
    }

    /**
     * The values this node's effects are drawn with, by key: each effect's look's per-instance floats, in look order,
     * written over a frame as often as an animation needs (docs/plans/rich-text.md §2). Replaces the whole map; null or
     * empty clears it, and an effect with none is drawn with zeros. A draw only. The arrays are copied.
     */
    public Node effectValues(java.util.Map<String, float[]> values) {
        if (values == null || values.isEmpty()) {
            return prop(PropKey.EFFECT_VALUES, null);
        }
        java.util.Map<String, float[]> copy = new java.util.HashMap<>();
        values.forEach((k, v) -> copy.put(k, v.clone()));
        return prop(PropKey.EFFECT_VALUES, java.util.Collections.unmodifiableMap(copy));
    }

    // --- layout ---

    public Node direction(Direction d) {
        return prop(PropKey.DIRECTION, d);
    }

    public Node justify(Justify j) {
        return prop(PropKey.JUSTIFY, j);
    }

    public Node alignItems(AlignItems a) {
        return prop(PropKey.ALIGN_ITEMS, a);
    }

    public Node width(Length w) {
        return prop(PropKey.WIDTH, w);
    }

    public Node height(Length h) {
        return prop(PropKey.HEIGHT, h);
    }

    public Node size(Length w, Length h) {
        width(w);
        return height(h);
    }

    /**
     * Uniform padding on all four sides. It replaces any earlier {@link #padding(Length, Length) per-axis} padding
     * rather than sitting under it: the per-axis pair would otherwise win, so a later {@code padding(Length.ZERO)}
     * would leave the node padded where nobody can see it set. The last call wins, whichever form.
     */
    public Node padding(Length p) {
        prop(PropKey.PADDING_X, null);
        prop(PropKey.PADDING_Y, null);
        return prop(PropKey.PADDING, p);
    }

    /** CSS-style shorthand: {@code vertical} padding top+bottom, {@code horizontal} padding left+right. */
    public Node padding(Length vertical, Length horizontal) {
        prop(PropKey.PADDING_Y, vertical);
        return prop(PropKey.PADDING_X, horizontal);
    }

    public Node margin(Length m) {
        return prop(PropKey.MARGIN, m);
    }

    /**
     * Float this node out of its parent's flow, at {@code (x, y)} from the parent's border-box origin. A floating
     * node takes no space from its siblings and adds nothing to its parent's overflow; it is sized to its own
     * width/height (or its content), clamped to stay inside the parent, and — being an ordinary child for painting
     * and hit-testing — draws on top of and is hit before every sibling that precedes it. This is the overlay
     * primitive: a context menu, a tooltip, a toast is a floating last child of the root.
     */
    public Node floatAt(Length x, Length y) {
        prop(PropKey.FLOAT_X, x);
        return prop(PropKey.FLOAT_Y, y);
    }

    /**
     * Keep the parent's content out from under this floating node: the parent's viewport — its content and its
     * scrollbars — starts below this node's bottom edge while the node is visible. The node still floats, so
     * showing it narrows nothing and re-wraps nothing; the parent's content moves down by the band it covers.
     * A hidden docked node reserves nothing. Only meaningful together with {@link #floatAt}.
     */
    public Node dock(boolean dock) {
        return dock(dock ? dev.vexelray.gui.core.layout.Dock.TOP : null);
    }

    /**
     * Keep the parent's content out from under this floating node, along {@code edge}: the parent's viewport stops
     * short of the band between this node and that edge while it is visible — below a find bar at the top, left of a
     * scrollbar at the right of a field. {@code null} stops reserving. Only meaningful together with {@link #floatAt}.
     */
    public Node dock(dev.vexelray.gui.core.layout.Dock edge) {
        return prop(PropKey.DOCK, edge);
    }

    /**
     * Keep this floating node off a rectangle — {@code x, y, w, h} from the parent's border-box origin, as
     * {@link #floatAt}'s offsets are. Placed where {@link #floatAt} says and kept inside its parent as ever, it goes to
     * the rectangle's other side, at the same distance, when the parent's edge would otherwise push it over it: a
     * tooltip asked below a button in a bottom bar shows above it. {@code layout.KeepClear} has the rule. Null for
     * none.
     */
    public Node keepClear(Length x, Length y, Length w, Length h) {
        return prop(PropKey.KEEP_CLEAR, x == null ? null : new dev.vexelray.gui.core.layout.KeepClear(x, y, w, h));
    }

    /** Return this node to normal flow. */
    public Node unfloat() {
        prop(PropKey.FLOAT_X, null);
        prop(PropKey.KEEP_CLEAR, null);
        return prop(PropKey.FLOAT_Y, null);
    }

    /**
     * Make this node (and its subtree) pointer-transparent: it still lays out and draws, but hit-testing passes
     * straight through it, so it is never the pointer target and never steals a hover, click or wheel from what
     * lies beneath. An informational overlay — a tooltip, a drag ghost, a toast — is hit-inert; a menu is not.
     */
    public Node hitInert(boolean inert) {
        return prop(PropKey.HIT_INERT, inert ? Boolean.TRUE : null);
    }

    /**
     * Whether the window's motion animates this container's children: on by default. {@code childMotion(false)} says
     * their arrivals, departures and moves are not changes to animate, and they are drawn at once. Three containers say it:
     * one whose children are a view over data it recycles as the user scrolls (a virtualised list's rows), one that
     * animates its own children ({@code Board}'s cards, a tab strip with its own slide), and one whose children track
     * something drawn (click regions over a {@code Picture}). Their own subtrees move as usual. See
     * {@link PropKey#OWN_CHILD_MOTION}.
     */
    public Node childMotion(boolean motion) {
        return prop(PropKey.OWN_CHILD_MOTION, motion ? null : Boolean.TRUE);
    }

    /**
     * Say that this node's look is data rather than state (a cell coloured by its value, a pooled marker coloured by
     * what it now stands for), or is timed by the application itself (a picture it throws and crossfades on its own, a
     * thumbnail that slides along with a step), so a colour, an opacity, words or an image written to it is drawn at
     * once, and it is shown or hidden at once, instead of fading. A theme change still fades it. See
     * {@link PropKey#PAINT_CUTS}.
     */
    public Node paintCuts(boolean cuts) {
        return prop(PropKey.PAINT_CUTS, cuts ? Boolean.TRUE : null);
    }

    /**
     * Close this node and its subtree to the user, or open it again: no focus, no press, no click, no drag or
     * drop, out of the Tab order, and focus taken away if it was held inside — while it still lays out, draws
     * and scrolls exactly as before. How it <em>looks</em> disabled is the widget's to draw; see
     * {@link PropKey#DISABLED}. Not the same as read-only, which a text field still focuses and selects in.
     */
    public Node disabled(boolean disabled) {
        return prop(PropKey.DISABLED, disabled ? Boolean.TRUE : null);
    }

    /**
     * Declare what this node <b>is</b> — {@code "button"}, {@code "textfield"}, {@code "tab"} — for readers that
     * address a node by meaning rather than by position: an automation agent, a thin client, a screen reader
     * (docs/reference/automation.md §3). Pass {@code null} to clear.
     *
     * <p>Affects nothing drawn, laid out or hit-tested. It is published into
     * {@link dev.vexelray.gui.core.layout.SemanticSnapshot} and read from there; core itself never branches on
     * the value, so an application is free to invent roles for widgets this framework has never heard of.
     *
     * <p>Declared by the widget that owns the composition, on the node a user would say they were pointing at —
     * a {@code Button}'s outer box, not the label inside it. The label is then that button's <em>name</em>,
     * which the snapshot derives; it is not a second role.
     */
    public Node role(String role) {
        return prop(PropKey.ROLE, role == null || role.isEmpty() ? null : role);
    }

    /**
     * Say what this node is <b>called</b>, overriding the name the semantic read-model would derive — its own text,
     * else the text below it. Pass {@code null} or {@code ""} to go back to the derivation.
     *
     * <p>For a node whose visible content is not its name. An icon tile is named after its glyph by the derivation,
     * which is a name no reader would search for; given the word the application already used for it (a rail item's
     * title, a button's tooltip), {@code find} reaches it by that word. Affects nothing drawn, laid out or
     * hit-tested, and is published into {@link dev.vexelray.gui.core.layout.SemanticSnapshot} as the node's name.
     *
     * <p>A widget that composes an interactive element names it from what the application called it (the widget
     * package's checklist); an application names its own icon-only controls the same way.
     */
    public Node name(String name) {
        return prop(PropKey.NAME, name == null || name.isEmpty() ? null : name);
    }

    /**
     * Declare that this node is a collection of {@code count} items — all of them, whether or not each has a node.
     * Negative clears it. Published as {@code SemanticNode.itemCount}; affects nothing drawn, laid out or hit-tested.
     *
     * <p>For a container that realizes a window of its items, where counting its children answers a different
     * question: a {@code ListView} of a hundred thousand holds thirty rows, and says {@code 100000} here. Declared on
     * the node that carries the collection's role. See docs/reference/semantic-read-model.md §8.
     */
    public Node itemCount(int count) {
        return prop(PropKey.ITEM_COUNT, count < 0 ? null : count);
    }

    /**
     * Declare this node's 0-based position among <em>all</em> the items of the collection it belongs to, on the node
     * that carries the item's role. Negative clears it. Published as {@code SemanticNode.itemIndex}; affects nothing
     * drawn, laid out or hit-tested.
     *
     * <p>Whoever writes it owns keeping it true: a node whose item moves (a sort, an insert above it) either has its
     * index rewritten or is rebuilt. See docs/reference/semantic-read-model.md §8.
     */
    public Node itemIndex(int index) {
        return prop(PropKey.ITEM_INDEX, index < 0 ? null : index);
    }

    /**
     * Declare how deep in a hierarchy the item this node is sits, 0 at the top level, on the node that carries the
     * item's role. Negative clears it. Published as {@code SemanticNode.itemLevel}. For a hierarchy whose node nesting
     * is not its depth, as a {@code TreeView}'s is not. See docs/reference/semantic-read-model.md §8.
     */
    public Node itemLevel(int level) {
        return prop(PropKey.ITEM_LEVEL, level < 0 ? null : level);
    }


    /**
     * Declare what this node is to the window manager — the one thing a GUI drawing its own window chrome has to
     * say. {@link WindowRegion#DRAG} makes the node a title bar (drag to move, double-click to maximize,
     * right-click for the system menu); a control drawn on top of one must declare
     * {@link WindowRegion#INTERACTIVE} or the window manager takes its clicks. Pass {@code null} to clear.
     *
     * <p>Affects nothing else: the node lays out, draws and hit-tests exactly as it did. Only a window created
     * with client decorations consults these at all.
     *
     * <p>{@link WindowRegion#RESIZE} is declared by its edge, {@link #windowRegion(WindowEdge)}: a grip with no edge
     * would be a resize control that sizes nothing, so it is refused here.
     */
    public Node windowRegion(WindowRegion region) {
        if (region == WindowRegion.RESIZE) {
            throw new IllegalArgumentException("a resize grip is declared by its edge: windowRegion(WindowEdge)");
        }
        return prop(PropKey.WINDOW_REGION, region);
    }

    /**
     * Declare this node a {@link WindowRegion#RESIZE resize grip}: dragging it sizes the window from {@code edge}.
     * The edge is the declaration: one prop says both that the node is a grip and which way it drags, so the two can
     * never disagree. Pass {@code null} to clear, as {@link #windowRegion(WindowRegion)} does.
     *
     * <p>Like the other regions, it changes nothing about how the node lays out, draws or hit-tests. Its look and its
     * cursor ({@link WindowEdge#cursor}) are the widget's to set.
     */
    public Node windowRegion(WindowEdge edge) {
        return prop(PropKey.WINDOW_REGION, edge);
    }

    public Node gap(Length g) {
        return prop(PropKey.GAP, g);
    }

    /**
     * Show or hide this node and its subtree. A hidden node is skipped by layout, drawing and hit-testing while
     * keeping its identity and everything attached to it -- handlers, focus registrations, widget state -- so it
     * comes back exactly as it was. Removing it instead would release those, since they are keyed by node id.
     */
    public Node visible(boolean visible) {
        return prop(PropKey.VISIBLE, visible);
    }

    /**
     * Enable/disable overflow scrolling per axis. Undeclared, a container scrolls along an axis — a scrollbar appearing
     * on overflow — only where its content box is at least four scrollbar thicknesses long (about 3.4 em), enough
     * for a thumb with somewhere to travel; a shorter one (a chip, a button, a fixed-height row) lets its content
     * overflow instead, unscrolled and unclipped, as {@code scroll(false, false)} does. Declaring an axis either way
     * overrides that, so a short box that should scroll says {@code scroll(false, true)}. Text leaves keep their own
     * rules (a single-line field scrolls with its caret, a multi-line one vertically).
     */
    public Node scroll(boolean allowX, boolean allowY) {
        prop(PropKey.SCROLL_X, allowX);
        return prop(PropKey.SCROLL_Y, allowY);
    }

    /**
     * Lock the vertical scroll to an edge (§8.5): {@link LayoutEnums.ScrollLock#BOTTOM} tails the content (stays
     * pinned to the bottom as it grows, e.g. a log) and {@code TOP} pins to the top; {@code NONE} scrolls freely.
     * While locked the container detaches when the user scrolls away from the edge and re-attaches on return.
     */
    public Node scrollLock(LayoutEnums.ScrollLock lock) {
        return prop(PropKey.SCROLL_LOCK, lock);
    }

    /**
     * Send a {@link #scrollLock}ed container back to its locked edge and re-attach it, so it resumes following
     * the content as it grows.
     *
     * <p>{@link #scrollLock} already detaches when the user scrolls away from the edge and re-attaches when they
     * scroll back onto it — that much needs no help, and taking it away from them would be the wrong fix. This is
     * for the other way a reader signals they are done looking at history: by doing something. A shell where
     * pressing Enter does not bring you back to the prompt is a shell that hides its own output, so the command
     * that appends says so here, and the scroller catches up in the same frame the output lands.
     *
     * <p>A no-op on a container with no scroll lock: there is no edge to be at.
     */
    public Node scrollToEdge() {
        sink.post(new Mutation.ScrollToEdge(id));
        return this;
    }

    /**
     * Look at this scrolling container's content from {@code (x, y)}, in layout px — the space
     * {@link dev.vexelray.gui.core.layout.NodeLayout#scrollX()} reports it in — clamped by the layout to what the
     * content allows.
     *
     * <p><b>At once, not glided.</b> This is for something animating where a view looks alongside other things it
     * is moving, a step per frame: a lane scrolling back to where it was while the card that left it flies home.
     * Written in the same batch as the card's position, the two land on the same frame and cannot drift apart. A
     * glide here would be a second clock, and two clocks are how a card ends up arriving in a slot that is still
     * moving. The wheel glides on its own; this is the instrument it glides with.
     *
     * <p>A container with a scroll lock is detached by this, as by the user's own scroll; brought back to the edge,
     * it re-attaches the same way.
     *
     * <p>{@link Float#NaN} for an axis leaves that axis where it is.
     */
    public Node scrollTo(float x, float y) {
        sink.post(new Mutation.ScrollTo(id, x, y));
        return this;
    }

    /**
     * Ask every scrolling ancestor to bring this node inside its viewport, by the least scrolling that does it.
     *
     * <p><b>Least, and leading-edge first.</b> A node just past the bottom edge comes up by exactly the shortfall
     * rather than jumping to the middle: the rows around it stay where the eye left them, which is what makes a
     * selection walked with the arrow keys readable. A node taller than the viewport aligns its top, because the
     * top of something too big to see is the part that says what it is. A node already in view moves nothing.
     *
     * <p><b>Answered this frame, not the next.</b> The request queues with the edits around it and is resolved
     * after the layout that places this node — so revealing a row that the same handler just expanded a subtree to
     * produce works, and there is no frame in which the selection is somewhere the scroller is not.
     *
     * <p>A no-op on a node no ancestor can scroll to (nothing overflows), on a hidden one, and on one that has
     * left the tree by the time the frame answers.
     */
    public Node scrollIntoView() {
        sink.post(new Mutation.Reveal(id));
        return this;
    }

    /**
     * Grow past the slot the layout gives this node, to what its content needs, as far as the room it is in — the
     * window, narrowed by any scroller it is inside. Nothing around it moves: its siblings are placed against the
     * slot, and the grown node is drawn over them and is the pointer's target wherever it is drawn. Text that wraps
     * grows down; anything else grows across, then down. A node whose content fits its slot does not change at all,
     * and one larger than the room stops at its edge and scrolls the rest as it would have.
     *
     * <p>For something cut off that is being worked in: {@code TextField} turns it on while it holds focus and off
     * when it loses it, so a field shows the whole of what is being typed and gives the room back afterwards. On
     * hover, use {@code Unclip} instead, which draws without taking the pointer.
     */
    public Node overhang(boolean overhang) {
        return prop(PropKey.OVERHANG, overhang ? Boolean.TRUE : null);
    }

    // --- structure ---

    /**
     * Make {@code child} this node's last child, wherever it was before.
     *
     * <p>Appending a node that already has a parent <b>moves</b> it: a node is in exactly one place, and an
     * insert says where it is now. The handle, its registrations and any widget state hanging off it all
     * survive, which is what distinguishes moving a row from destroying it and building another that looks
     * like it.
     */
    public Node append(Node child) {
        sink.post(new Mutation.Insert(id, child.id, Mutation.Insert.END));
        return this;
    }

    /**
     * Put {@code child} at {@code index} among this node's children, moving it if it is already somewhere.
     *
     * <p>An index at or past the end appends, so a caller walking a list into place never has to special-case
     * its last element. Negative is treated the same way, because the alternative — throwing — turns an
     * off-by-one in a reorder into a crash on the handler thread rather than a row in the wrong place.
     *
     * <p><b>The index is where it lands, counted after the detach.</b> Moving a child from index 0 to index 2 of
     * the same parent leaves it third of three, not fourth of a list it is still in twice.
     */
    public Node insert(Node child, int index) {
        sink.post(new Mutation.Insert(id, child.id, Math.max(Mutation.Insert.END, index)));
        return this;
    }

    /** Append {@code kids}, in order: {@link #append(Node)} for each. */
    public Node append(Node... kids) {
        for (Node k : kids) {
            append(k);
        }
        return this;
    }

    /**
     * <b>Append</b> {@code kids}, in order, for building a node that has none yet:
     * {@code gui.column().children(title, body)}.
     *
     * <p>It does not replace. On a node that already has children it adds these after them, so a row "rebuilt" with it
     * holds the old children and the new, and the tree says so once in the log. To replace them, {@link #arrange}
     * (by node) or {@link #keyed} (a list drawn from data, by key); to add to them on purpose, {@link #append}.
     */
    public Node children(Node... kids) {
        long[] ids = new long[kids.length];
        for (int i = 0; i < ids.length; i++) {
            ids[i] = kids[i].id;
        }
        sink.post(new Mutation.Children(id, ids));
        return this;
    }

    /**
     * Make {@code children} exactly this node's children, in this order: each is moved here from wherever it is (so a
     * row whose place changed slides, under a {@code LayoutMotion}), and every other child is removed (so it leaves,
     * under an {@code ExitMotion}). A child already leaving that is not named keeps its place while it goes; one that
     * is named comes back. One edit, applied whole, so no frame ever sees the list half-reordered.
     *
     * <p>The primitive under {@link #keyed}, which is usually what you want: this matches by node, that by key.
     */
    public Node arrange(java.util.List<Node> children) {
        long[] ids = new long[children.size()];
        for (int i = 0; i < ids.length; i++) {
            ids[i] = children.get(i).id;
        }
        sink.post(new Mutation.Arrange(id, ids));
        return this;
    }

    /** {@link #arrange(java.util.List)}, spelled out. */
    public Node arrange(Node... children) {
        return arrange(java.util.List.of(children));
    }

    /**
     * Keep this node's children in step with a list of items by key — see {@link Keyed}. {@code key} names an item's
     * identity ({@code Task::id}); {@code build} makes the node for a key not seen before. Then
     * {@link Keyed#reconcile} after every change to the list: a key still present keeps its node, which is changed in
     * place, moved if its position changed, the rest leave and new ones arrive.
     *
     * <pre>{@code
     * Keyed<Task> rows = list.keyed(Task::id, task -> gui.text(""));
     * rows.reconcile(tasks, (task, row) -> row.text(task.title()));
     * }</pre>
     */
    public <T> Keyed<T> keyed(java.util.function.Function<? super T, ?> key,
                              java.util.function.Function<? super T, Node> build) {
        return new Keyed<>(this, key, build);
    }

    public void remove() {
        sink.post(new Mutation.Remove(id));
    }

    private Node prop(PropKey key, Object value) {
        sink.post(new Mutation.SetProp(id, key, value));
        return this;
    }
}
