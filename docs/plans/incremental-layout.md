# Incremental layout: lay out what changed, not the tree

Status: **in progress.** ~~proposed 2026-10-23, not started.~~ S6 (counters, cost tests, shadow layout), S1, S3,
and S2 with S4 landed 2026-11-20, S6 first; S5 not started. What the code does today, the invariant the design rests
on, six steps, what each must not break, and how each is verified.

## What happens today

Verified in the code on 2026-10-23.

- **One dirty bit for the whole tree.** `Reconciler.layoutDirty` is a single boolean. Any prop whose
  `PropKey.affectsLayout(before, after)` is true, any `setText`, and every structural edit (`create`, `insert`,
  `arrange`, `remove`) set it. `Gui.frameBody` then calls `FlexLayout.layout` from the root: one label's new text
  re-measures and re-places every node in the window.
- **Scrolling is a relayout.** A wheel glide calls `requestLayout` on every frame it is in flight
  (`InputDispatcher.dispatch`), and so do a scrollbar drag, a page scroll on the track, `Reconciler.scrollTo`,
  `scrollToEdge`, and the second pass a reveal pays for in `Gui.frameBody`. A scroll offset changes no size; it
  moves one container's children.
- **Departure is a relayout.** `Gui.frameBody` calls `markLayoutDirty` when a node finishes leaving, though only
  its parent's flow changed.
- **Measurement repeats itself.** `FlexLayout.measure` recurses through the subtree and keeps nothing. `layoutBox`
  can call `place` three times per container (the first measure, the re-measure at the width a scrollbar leaves,
  the re-place at the scroll offset), each of which measures every child, whose own `layoutBox` measures its
  children again. Nested auto-sized containers make the cost grow with depth even on a pass where nothing changed.
- **Text is broken into lines repeatedly.** `TextFaces` caches nothing. `measureLines` stores `lineSpans` on the
  node, but `textBlockHeight` computes them again, and both are reached more than once per pass.
- **Everything after layout walks the whole tree.** `ReadModels.resolve`, `Displacement.settle`, `Clip.resolve`,
  `ReadModels.publish` and `NestedScroll.report` each visit every node whenever geometry changed.

**What already works and stays:** a write of the value a prop already has is dropped (frame-loop.md §B); a purely
visual prop redraws without a layout; a caret move sets `geometryDirty` only (layout-read-model.md §2.3).

## The invariant

**A node's layout is a pure function of its own props, its subtree, the box its parent gives it, and the
`LayoutContext`.** Everything in this plan follows from that:

- When none of those inputs changed, the node's previous result is still right, and its subtree need not be
  visited.
- When a node's subtree changed but its own measured size did not, its parent's arrangement cannot have changed:
  the work stops at that node.
- A scroll offset is not an input to any size, only to positions, so it never needs measuring.

Correctness is checkable, not argued: an incremental pass must produce the same rects as a full pass over the
same tree (§S6).

## Steps

### S1. Scrolling becomes a shift, not a layout

Overflow, the scrollbar reservation and the content extent depend on content size, not on the offset. A change of
offset therefore moves the scroller's flow children, and everything under them, by the difference — no measure,
no place. Rects are absolute, so this is one walk of that subtree, not of the tree.

- `scrollTo`, the wheel glide, scrollbar drag, page scroll and the reveal second pass take this path instead of
  `markLayoutDirty`.
- Floating children are anchored to the parent's frame, not its content, so they do not move (as today).
- **Scroll-lock stays a layout.** While attached, the offset is pinned to an edge measured from content height,
  so growth under a locked container still needs the layout pass — which it gets anyway, because growth is an
  edit.
- The compute phase still runs (`geometryDirty`): caret metrics, clips and the published snapshot moved.

Self-contained, and the largest win while scrolling: a glide currently lays out the whole tree for every frame it
is in flight.

**Landed 2026-11-20.** Every writer of an offset says which container it moved: the dispatcher (wheel, glide step,
thumb drag, page on the track) through `InputDispatcher.scrollSink`, `scrollTo` itself, and a reveal through
`Scrolling.reveal(target, moved)`; each goes to `Reconciler.scrolled`, which asks for a compute pass and a draw, not a
layout. The frame then calls `FlexLayout.shift` on each: the offset is clamped exactly as a layout clamps it
(`clampScroll`, shared, which also pins an attached scroll lock), and the flow children and everything shown under them
move by the difference from `placedScrollX/Y`, the offset they were last placed at — boxes, viewports, and the positions
motion last recorded, so a displacement is drawn from the shifted place. Floats and docked children stay. The pass is a
`scroll shift` zone, which `why` lists as a pass with its `shifted=` count. Two deviations from the text above:

- *An overhang is still a layout.* A node that may grow past its slot is clamped to the room its scrolling ancestors
  leave, and that room moves against it as it scrolls, so a scroller with one shown under it is laid out instead
  (`flex layout (scroll)` or `flex layout (reveal)`, named apart).
- *A layout and a shift in one frame:* the layout places everything at the offsets it finds, so the shifts after it
  are nothing. A reveal after either is shifted at once, innermost first.

Cost tests: a wheel step, `scrollTo`, a thumb drag and a reveal each lay out 0 nodes and shift the 20 rows of the list
once (`LayoutCostTest`); the shadow layout holds across the suite.

*Measured in the gui demo*, chapter 21 (Scrolling), four wheel notches over its 40-line Scroller page, each settled,
read with `meter` (background run, 1400×900): before S1, `layout_passes=139 laid_out=279529 measured=911091` over 90
drawn frames — about 2,000 nodes laid out and 6,500 measurements a pass, one or two passes per glide frame; after,
`layout_passes=0 laid_out=0 measured=0 shifted=6355` over 103 drawn frames.

### S2. A dirty bit per node

Replace the reconciler's global flag with two bits on `RetainedNode`: `needsLayout` on the node an edit touched,
and `childNeedsLayout` set on each of its ancestors up to the root. The global question "does this frame lay out"
becomes "is the root's either bit set".

- **An edit marks the node it changed and nothing else.** `setProp` and `setText` mark the node; `insert`,
  `arrange` and `remove` mark the parent (and, for a move, the old parent); departure marks the parent.
- `PropKey.affectsLayout(before, after)` stays the one place a prop says whether it affects size.
- **Inputs that are not a prop on the node**, each of which has to be covered:
  - `VISIBLE` changes the parent's flow, so it marks the parent as well as the node.
  - `FLOAT_X`/`FLOAT_Y`/`DOCK`: a floating node is placed against its parent's box, and a docked one moves the
    parent's viewport, so they mark the parent.
  - Percent, `FILL` and grow sizes depend on the parent's extent; they are handled by the box the parent passes
    down (§S4), not by marking.
  - Zoom, density and window size (`Metrics.Frame.moved()`) stay a full relayout.

S2 alone changes no costs; it is what S3 and S4 key off.

**Landed 2026-11-20, with S4.** `RetainedNode.needsLayout` and `childNeedsLayout`, set by `Reconciler.relayout(n)`,
which marks `n` and walks to the root every time (not stopping at a marked ancestor, since a layout leaves the bits of a
hidden subtree it does not visit). The reconciler's `layoutDirty` stays, meaning "a layout is owed"; the bits say what.
How each input is covered:

- `setProp` marks the node, and its parent unless the key reaches the parent only through the node's measured size
  (`PropKey.layoutOwn`: text and type, padding, border, gap, flow, scrolling — a whitelist, so a key added later marks
  the parent by default). `SCROLLER` also marks every child (`PropKey.layoutOfChildren`): a child's own layout reads
  whether its parent is one. `setText` marks the node.
- `insert` marks the old parent, the new one and the node moved (its own layout reads its parent); `arrange` the parent,
  and each moved node and its old parent; `remove`, a departure, a lift, a hide or show at the end of a fade, and an
  un-lift mark the parent (and the node where it is placed differently). `scrollToEdge` marks the node.
- *Whole*, with every node laid out afresh: `markLayoutDirty` (now meaning that), which `Seams.ask` uses; a theme swap
  (`retheme`); a new window size, zoom or density (`Metrics.Frame.moved()`). A shift that falls back to a layout is
  whole too.
- *Drawn rects.* A frame after one that displaced something, or with an asked part's offset registered (the demo always
  has one: `Progress`), holds drawn positions, which a skipped subtree would keep and `Displacement.settle` would record
  as laid out. Rather than lay such a frame out whole, `Displacement.undisplace` first puts every node back where settle
  recorded layout left it — a walk, no measuring — and the pass is incremental as usual; the shadow checks those frames
  too.
- *Two inputs that were not layout props and are now*, found by the shadow and by reading `natural`: `CLIP` (a clipped
  box gives way to nothing when its parent is short of room) and `EDITABLE` (an editable text measures a caret gutter).
  Before, a change to either waited for some other edit to reflow it.
- A departure's marks are set after the frame's layout; the bits survive the frame's `clearDirty`, and the frame owes
  the next one a layout (`Reconciler.layoutOwed`, which replaced the old `markLayoutDirty` there).

### S3. Measurements cached on the node

Store `measure(n, axis, knownWidth)` results on the node, keyed by axis, known width and the node's em, and clear
them when the node has either dirty bit. Because S2 marks every ancestor of a changed node, a cached measurement
that survives is correct by construction.

Text gets the same: line breaks and caret advances keyed by (text, `Styling`, wrap width, px), held on the node, so
`measureLines` and `textBlockHeight` share one result.

This makes **full** layouts cheaper too — the repeated measuring across `place`'s up-to-three passes becomes a
lookup — so it pays even before S4.

**Landed 2026-11-20, scoped to the pass.** Until S2 marks nodes, a cached measurement is good for the pass that took it
and no other (`Measures`, on the node: up to eight entries keyed by axis, least-or-not and known width, with the pass and
the context they were taken in), which is the "superset of today's invalidation" the order of work asks for. Text is
cached across passes (`TextCache`, on the node: intrinsic width and line height, caret advances, and the lines at up to
four wrap widths, keyed by measurer and px), because everything else it depends on is a prop of the node, and
`RetainedNode.set` drops it on any prop written — so a cache that survives is right by construction. `measureLines`,
`textBlockHeight`, `cut` and the text measure all go through it (`Pass.nodeLines`, `nodeAdvances`, `nodeIntrinsic`); a
string that is not the node's text (the ellipsis mark, a cut, the gutter's digit) is not cached. The shadow pass caches
nothing, in either direction. *With S2 (same day)*, an entry is also believed by a later incremental pass while the
node has neither bit, and the entries from before are dropped when a pass clears its bits (`Measures`). Cost test: eight levels of auto-sized row-in-column around a wrapping label compute at
most four measurements per node laid out (`LayoutCostTest.aFullPassMeasuresEachNodeOncePerQuestion`: 197 asked, 105
answered from the node).

*Measured in the gui demo*: type "hello world" into chapter 1's log field, then switch to chapter 21 and back, read with
`meter`. Before S3, `layout_passes=7 laid_out=8366 measured=26283`; after, the same passes and nodes with
`measured=7115 measure_hits=2892` (4,223 computed, a sixth of before) and `text_hits=21424` measurer calls saved.

### S4. Stop where the size did not change

The layout walk carries, for each node, the box it was given last time. At a node:

- **Clean, with no dirty descendant, and given the same box and context:** return. Nothing below it is visited.
- **Same box and context, dirty below:** lay out its own subtree inside the box it already has; its siblings and
  parent are untouched.
- **Dirty itself:** re-measure; when the measured size along both axes equals the cached one, lay out its subtree
  in place and stop. When it differs, the parent's arrangement is dirty, and the walk re-places the parent's
  children — which is the case S2's marking of the ancestors already sent the walk to.

Fixed-size nodes, and nodes sized by their parent (`FILL`, grow, stretch), are natural stopping points: their size
does not depend on their content at all. A label's new text inside a fixed-width cell lays out that one leaf.

S2 and S4 belong together, and §S6's shadow comparison lands before them.

**Landed 2026-11-20.** `FlexLayout.layoutBox` records the box each node was laid out in (`laidX/Y/W/H`, the floor, the
context by value), and in an incremental pass:

- *Clean, same box and context*: returns. If only its position moved, its subtree is carried by the difference
  (`carry`: boxes, views, records), which the counters report as `shifted`, not laid out.
- *Dirty below only, same box and position*: `descend` asks of each marked child whether it **held** — every
  measurement taken of it before this pass, re-taken now, comes out the same (`Measures.old`, which keeps the value an
  entry had before this pass even when something re-measured the node earlier in the same pass, as an ancestor's own
  measure does). If all held, the parent's arrangement cannot have changed (anything it reads off a child directly
  marks the parent, §S2), and only the marked children are laid out, in the boxes they have. If one did not, the parent
  places its children again, and each of them skips, is carried or is laid out by the same rules.
- *Dirty itself, or a new box*: laid out as before.

Two things the text above does not say, both found by the cost tests:

- **A child is laid out once per pass, in its final placement.** `place` ran up to three times per container (measure,
  re-measure at the reserved width, re-place at the offset) and laid each child out in every one, so a subtree was laid
  out again at each level above it — and a skipped subtree was laid out anyway, since the first two placements are not
  the box it ends in. The first two now only answer how much room the children need (`place(..., lay=false)`); the last
  is the one each child is laid out in. Full passes gain the most: eight nested rows in columns went from 72 nodes laid
  out to 26.
- **A subtree that may overhang is always laid out** (`overhangBelow`, kept by the layout): how far a node grows past
  its slot is clamped to the room its scrolling ancestors leave, which nothing under the node records. So the chain from
  the root down to any node with `overhang` set is placed again on every pass, though everything beside the chain is
  still skipped.

The shadow layout holds across the suite, and `IncrementalLayoutFuzzTest` drives it with random edit sequences (twelve
seeds, 400 edits each: text, sizes, padding, margin, gap, visibility, alignment, direction, scroll offsets, wrapping,
text size, overhang, floats, clipping, adding, removing and moving nodes) over rows, columns, scrollers and wrapping
labels; and again with an asked part offsetting a random node on every frame, so every layout starts from drawn rects.
Made to mark the parent too seldom (`WIDTH` treated as the node's own), it fails at step 98 of the first seed. It found
the `CLIP` input above, and an ancestor that descended into a child which took on an overhang without recording that
something below it may now overhang (`overhangBelow` is kept on the descend path too). Run locally over 300 and 300
seeds, it holds.
Cost tests (`LayoutCostTest`): a label's text in a fixed-width cell lays out 1 node; a label that grows in a fixed row
lays out the row and the label and carries the label after it; a row added to a scrolling list lays out the list and the
new row.

*Measured in the gui demo*, the same workload as §S3's (type "hello world" into chapter 1's log field, then switch to
chapter 21 and back): `laid_out` 8366 before S2+S4 (and 8366 after S3) → **548**, `measured` 26283 → 7115 → **1591**,
`text_hits` 5356. The typing alone: 180 nodes laid out over its two passes → 18. `why` on a keystroke's frame now says
what it cost and what asked for it:

```
layout  1 pass: flex layout 704us (laid_out=10 measured=12 measure_hits=10 text_hits=2 shifted=0), first dirtied by SetText node=54 chars=70 (main), cause de1b5.c03.5 (command, automation.command)
```

Ten, not one, because the field and its log sit on chains that hold an `overhang` node, which are always placed again
(above). Four wheel notches over chapter 21's Scroller still lay out nothing (`shifted=6519`).

### S5. Narrow the passes after layout

Once layout is incremental, the whole-tree walks after it are the cost. The layout records the set of nodes whose
rect actually changed, and:

- `ReadModels.resolve` and `Clip.resolve` visit that set and its descendants.
- `Displacement.settle` reports moves from that set.
- `ReadModels.publish` reuses the previous snapshot's entries for nodes outside it.
- `NestedScroll.report` runs only for scrollers in the set.

Last, because until S1–S4 land, layout is the larger cost and these walks are not worth complicating.

**Not started (2026-11-20): its condition is not shown yet.** Measured after S2 and S4, a keystroke in the gui demo's
log field: the `flex layout` zone 200–350µs for 8–10 nodes laid out, `resolve` 60–90µs (six keystrokes, `why`). So the
post-layout walks do not dominate. What is left inside the layout zone is likely (not yet profiled) its own walks: the
`NestedScroll` and `UnaskedScroll` reports after every pass, and the chain to the root of each `overhang` node, which is
always placed again. Before the zone, `Displacement.undisplace` walks the tree for every pass in an application with an
asked part (the demo's `Progress`). `Clip.resolve` and `publish` have no zones of their own, so their share is not yet
a number. Two questions for the author before S5: whether the two reports may run on whole passes only (they say each
finding once per process), and whether `Clip.resolve` and `ReadModels.publish` should get zones, so the condition can
be read.

### S6. Measured first, and the invariant tested

**Counters**, alongside the existing `flex layout` probe zone: nodes laid out per pass, `measure` calls, measure
cache hits, and text-cache hits. These go into `LoopCounters` so `ottermate` can read them
(flight-recorder.md) and the before and after of each step is a number, not a claim.

**Cost tests**, in the style of `DrawOnChangeTest`, stating the bound each step promises:

| change | nodes laid out |
|---|---|
| a wheel step, a scrollbar drag, `scrollTo` | 0 (S1) |
| a label's text in a fixed-width cell | 1 (S4) |
| a colour | 0 (today) |
| a row added to a list | the list and the new row (S4) |

**Shadow layout**, a test-only mode: after every incremental pass, run a full pass on a copy of the tree and
compare every node's rect, viewport, content extent and overflow. Driven over the demo chapters with random
sequences of edits, it catches any input S2's marking missed. It runs before S2 and S4 merge, and stays in the
test suite after.

**Landed 2026-11-20, first, so every later step is checked by it across the whole suite.**

- *Counters*: `LayoutCount` (passes, nodes laid out, `measure` calls, measure cache hits, text cache hits, nodes
  shifted), counted per pass by `FlexLayout`'s `Pass` (which every private method takes in place of the measurer and
  delegates to), added once per pass to the process's `LayoutCounters`, and read through `LoopCounters.layout()`:
  `meter` prints `layout_passes laid_out measured measure_hits text_hits shifted` for its window. Each pass also writes
  a `layout count` row after its zone, which `why` prints beside the pass: `layout 1 pass: flex layout 412us
  (laid_out=88 measured=301 ...)`.
- *Shadow*: `LayoutShadow`, on in every surefire run (`-Dvexelray.layout.shadow=true`, the root pom's surefire
  configuration). It runs on **every frame**, laid out or not — an edit whose marking was missed is a frame that does
  not lay out at all, so checking only after a pass would never see it — except a frame whose rects are drawn ones
  (one after a frame that displaced something, or with an asked part's offset registered). It records everything a
  pass writes, runs a full pass on the same tree rather than a copy, fails on any difference (rect, view, content,
  overflow, scroll, the resolved scalars, line spans, the cut, the root's overhangs; positions within 0.01px, since an
  offset added is not bit for bit a position placed), and puts the record back, so it never repairs what it checks.
  The existing suite drives it, and since S4 so does `IncrementalLayoutFuzzTest` with random edit sequences over a
  generated tree; not yet over the demo chapters themselves.
- *What it found on day one*: `CORNER`, `CORNER_BOTTOM` and `ELEVATION` are not layout props but are resolved to px
  only by a layout, so a card dropped on a `Board` kept the shadow it was lifted with until something else laid the
  tree out. They now re-resolve on the node alone (`PropKey.resolvedOnNode`, `FlexLayout.rescale`). And
  `ScrollLockTest` wrote a scroll offset straight onto a node behind the frame's back; it now scrolls as a user would.
- *Cost tests*: `LayoutCostTest` (core), one test per bound in the table as each step lands it; today's: a colour lays
  out nothing, a still frame lays out nothing, a first frame lays out each node once.

## Order of work

1. **S6 counters and cost tests** — the baseline the rest is measured against.
2. **S1** — isolated, low risk, and the biggest win while scrolling.
3. **S3** — cheaper full layouts, and no new failure mode, because its invalidation is a superset of today's.
4. **S6 shadow layout**, then **S2 + S4** together.
5. **S5**, once the counters show the post-layout walks dominate.

## Not in scope

- Moving layout off the main thread. Vulkan, the window and present stay on main, and layout feeds them in the
  same frame.
- Positions relative to the parent instead of absolute. That would make S1 free rather than one subtree walk, but
  it changes what every reader of a rect sees. Worth revisiting only if S1's walk shows up in the counters.
