# The Layout Read-Model — computed GUI state, published on the bus

Status: **landed** — steps 1-4 and the label draw path are all in (§10, §11). This is the framework's standing
pattern for the question "how does a widget (or a test, a devtools overlay, a remote client) learn a node's
computed layout — its position, size, scroll, and text metrics — that only core knows after it lays the tree
out?" It generalizes the pattern already used for the window size (`Gui.viewport()` is a computed value
published as a coalesced bus `State`).

Whenever a future scenario needs computed state to flow *from* core *to* a widget/observer, it uses this
pattern. Do not add ad-hoc per-feature callbacks for it.

---

## 1. The problem it solves

Worker threads build and mutate the retained tree through **write-only** `Node` handles: every setter posts a
`Mutation` onto the bus, drained on the GUI thread and applied to the single-writer `RetainedNode` model
(architecture.md §3–5). That handle deliberately exposes **no reads** of computed layout — so a widget on a
worker thread cannot see its own laid-out `x/y/w/h`, scroll offset, or (for text) caret geometry.

That gap forced ad-hoc seams: click-to-caret had to be computed inside the `InputDispatcher` (which *does* have
the tree + the measurer) and pushed to the widget as a bare offset; arrow-key caret motion would have needed a
second such seam; every future geometry-aware widget (scrollbars, resizers, popovers, drag handles, virtualized
lists) would need yet another. The friction is real and it multiplies.

The write-only rule was never "widgets can't read." It was **"widgets can't do *unordered* writes"** — the
single-writer guarantee that keeps the model from corrupting. Reads of computed geometry are an orthogonal
concern and can be served without touching that guarantee.

---

## 2. The pattern: Retained CQRS on the Atchung bus

Two flows, one fabric, separated by direction:

- **Command flow (writes) — exists, unchanged.** `Node` setter → `Mutation` on the bus → GUI thread applies to
  `RetainedNode` (single writer, lossless, ordered).
- **Read-model flow (computed) — new.** After reconcile + layout each frame, core publishes an **immutable,
  versioned `LayoutSnapshot` of the whole tree** onto the bus as a coalesced `State<LayoutSnapshot>` — the same
  mechanism as `viewport()`. Latest-wins, versioned, observable, lock-free.

```
 worker →  Node.set(...)  ─mutation▶  bus  ─drain▶  RetainedNode (single writer)  ─layout▶  geometry
                                                                                                │
 worker ◀── Node.layout() ◀─snapshot─  bus  ◀─commit─  LayoutSnapshot  ◀──────────────publish──┘
```

This is command/query separation: commands go up, a computed read-model comes down, both as bus traffic.

### 2.1 Four tiers, one writer each

Command/query separation answers *who may write the model*. It does not by itself say *who **computes** derived
values* — and that gap is where every ad-hoc seam has appeared: caret-follow scroll wrote from the renderer, and
the first draft of §11.3 merely moved that write into publish. Naming the missing tier closes the gap:

| Tier | Contents | Written by | Phase |
|---|---|---|---|
| **Authored props** | text, caret, selection, editable, **scroll intent** | worker → `Mutation` → `pump.drain()` | command |
| **Derived geometry** | `rect`, `content`, `contentW/H`, `overflow`, **effective scroll**, **text metrics**, gutter width | the layout pass | compute |
| **Drawn position** | `x/y` and `viewX/viewY` again — the settled values, moved by however far a node is still short of them | `Displacement`, from a `LayoutMotion` | motion |
| **Drawn presence** | `presence`, `presenceRise` — how much of an arriving or leaving node is drawn | `Displacement.present`, from an `EnterMotion` / `ExitMotion` | motion |
| **Reachability** | `clipX/Y/W/H` — the box less every ancestor's clip | `Clip.resolve`, after motion | compute |
| **Read-model** | `LayoutSnapshot` | `publishLayout` — a pure copy | publish |

**Compute in the layout phase, displace in the motion phase, copy in the publish phase, read everywhere else.**
Renderers and widgets never write; `publishLayout` never computes.

The motion tier is the one addition that writes a field an earlier tier already wrote, so it is worth saying
exactly what keeps that honest. It runs **after** the compute phase, so everything computed from geometry —
caret-follow scroll, text metrics — reads the settled position and does not chase an animation already on its
way to the answer. It runs **before** publish, so the read-model, the renderer and the next frame's hit-testing
all agree on where a node is *drawn*. That second half is load-bearing: a tree whose rows are visibly mid-flight
but which hit-tests where they will land is a UI where the user has to aim ahead of the picture, and it is
invisible in a screenshot because it only appears under a pointer moving faster than the animation.

It also never accumulates. Each frame rebuilds `x/y` from the settled position recorded by `Displacement.settle`
plus the displacement a `LayoutMotion` reports, so a frame that lays out and a frame that does not produce the
same tree. Translating the live rect instead would drift by a little on every frame that skipped layout, with
nothing remembering what the truth had been to correct it.

`Displacement` is therefore a declared stage in `ModelWriterGuardTest`, for the reason `TreeRenderer` was not: it
runs inside `Gui.frame`, in every host, so a transition behaves identically headless and on screen. A
`LayoutMotion` implementation — `Transitions` in `gui-krono`, or an application's own — writes nothing at all; it
reports two floats per node and the framework does the arithmetic. The guard covers every motion source that
will ever exist without naming one.

`Clip` is a declared stage on the same terms, and the rule above is why it is a stage at all: the clipped
rectangle was first worked out inside `publishLayout`, which is a projection and computes nothing. It runs last
in the compute phase — after motion, because a node that is mid-flight is clipped where it is drawn, not where
it will land — and writes only derived geometry.

#### Arrival and departure: `EnterMotion`, `ExitMotion`

`LayoutMotion` says nothing about a node's first appearance or its removal, because neither has a "from". The two
companions beside it in `layout/` do: an `EnterMotion` is told `entered(node)` when a node joins a parent that has
already been laid out (a new row, a subtree built off-screen and attached — only its top — or a leaving node put
back), and an `ExitMotion` is offered every `Node.remove()` first. One it takes is marked `leaving`: it stays in
the tree and the flow where it was, pointer-transparent, until its presence reads 0, and is then detached by the
frame — before publish, so the snapshot never names a node the tree no longer holds — and released one frame
later, so an edit decided from the previous snapshot can still put it back. Put back while leaving (or in that
frame), it is the same node with its handlers and widget state, reported to `entered` at the presence it is drawn
at, so the arrival continues from there. A second `remove()` of a leaving node is "now".

The motion stage (`Displacement.present`) rewrites `presence` and `presenceRise` from the sources only while
something is arriving or leaving; the renderer multiplies `presence` into the node's own `opacity` (never
overwriting it) and draws `presenceRise` like a translate. Nothing in the first frame's tree arrives, and a move
between parents is not an arrival. `Presence` in `gui-krono` implements both, enrolled exactly as `Transitions`
is (`follow`, `followChildren`, `followSubtree`; nearest wins; `Dur.ZERO` is reduced motion):

```java
Presence presence = Presence.on(krono).rise(0.35f);
presence.followSubtree(page, Dur.ms(140), Ease.OUT_CUBIC);
gui.enterMotion(presence).exitMotion(presence);
row.remove();        // fades out in place, then leaves; list.append(row) before then brings it back up
```

#### What is not motion, so a whole window can be enrolled

`vexelray-framework` enrols every window's root in both, so the frame keeps out what must never animate:

- **A resize, a zoom or a density change.** On a frame whose `Metrics` moved, `Displacement.settle` records every node
  and reports none. A genuine move landing on the same frame jumps; that is the cost.
- **A node moved on every frame**, by a pointer dragging a split or by a ramp growing a sibling's height. Its first
  `Displacement.CHASED_FRAMES` (2) frames of a run are reported, and after that it is followed: drawn where layout puts
  it, less whatever lag it already carried. A frame with no move ends the run, and so does the loop having been
  parked for longer than a frame could take (the frame number skips), so two clicks a moment apart each animate.
  Its going is followed too: hidden or removed while it is being moved like this, it goes at once, because the end
  of the application's motion is the application's (below).
- **A departure that would fade something never drawn.** A node fades out only as it was last drawn. Hidden or
  removed in the same edit that reshapes it, or anything in it (`PropKey.reshapes`: size, place, clip, opacity,
  transform, picture, words, children), it goes at once, whatever order the writes came in. The case that found it:
  `TreeView`'s subtree shrinks to nothing on its own ramp, and its last step gives the box back its natural height
  and hides it; the fade held it there, fully open, so a closed folder showed its rows again for a frame or two. A
  colour, a role, or what focus and the pointer wrote and take back as the node goes (a focused field's `overhang`, a
  hovered label's `unclip`) does not count (the paint motion crossfades a colour from the one drawn), and a hide or
  removal with nothing else changed fades as ever. Nor does a step of a container's own motion of its children
  (`Node.childMotion(false)`: an opacity, a transform, or hiding one it has faded to nothing), so a tab panel hidden
  while its pages are still trading places fades. `Reconciler.goesAtOnce` has the rule. The `Cuts` watch agrees with
  it: a node followed to its end is no cut, and one reshaped as it left is reported as "gone in one frame: it was
  reshaped in the edit that hid or removed it", with what to do instead (hide it alone; change it once it has gone).
- **A recycling container's children** (`Node.recycles`, `PropKey.OWN_CHILD_MOTION`): a virtualised list's rows are realized,
  dropped and shifted as the user scrolls. None of them arrives, leaves or slides. `ListView` says it of itself.

And per node, for paint: `Node.paintCuts` (`PropKey.PAINT_CUTS`) keeps a colour that is data, not state, out of the
`PaintMotion`. A theme change still fades it.

#### Keyed children: `Node.arrange`, `Node.keyed`

Motion is keyed on node identity, so "rebuild the list from state" — new nodes every time — defeats all of it:
nothing moved, everything vanished and arrived. `Node.arrange(children)` is one structural edit (`Mutation.Arrange`)
that makes a parent's child list exactly the given nodes in order: each is *moved* there (so `LayoutMotion` sees a
reordered row travel), every other child is removed (so it leaves, under an `ExitMotion`), a leaving child not named
keeps its place right after its old predecessor while it fades, and a leaving child that is named comes back. An
unchanged order is a no-op and owes no frame. `Node.keyed(key, build)` returns a `Keyed<T>` that does the diff by
key on top of it: `reconcile(items, update)` keeps the node of every key still present (changed in place by `update`),
builds one for a new key, and arranges. A key reconciled again while its node is still leaving — still in the
snapshot — gets that node back, turned round where it is drawn; the one-frame-late release above is what makes
that safe against the snapshot being a frame old.

```java
Keyed<Task> rows = list.keyed(Task::id, task -> gui.text(""));
rows.reconcile(tasks, (task, row) -> row.text(task.title()));   // after every change: keep, move, exit, enter
```

#### Scrolling only where a scrollbar fits

Not motion, but the same complaint: a scrollbar arrives in one frame and narrows what it scrolls, so a pill
popping into a chip or a fixed-height row whenever its content grew by a pixel is a jump nothing can animate. A
container that never declared `scroll(...)` now scrolls along an axis (overflow, scrollbar, gutter) only where its
content box is at least `FlexLayout.SENSIBLE_SCROLL` (4) scrollbar thicknesses long — about 3.4 em, a
minimum-length thumb plus as much again to travel. Shorter, it overflows unscrolled and unclipped, exactly as with
`scroll(false, false)`, which applications had been writing on every such box. A declaration either way wins, so
a short box that must scroll says so; text leaves keep their own rules. An overlay scrollbar that fades in and
takes no gutter was the alternative, and is the bigger change: it breaks "reserve the space, show a scrollbar on
overflow" and reworks the renderer, hit-testing and every viewport width, where this is one condition in the layout.

```java
gui.row().height(Length.rem(2))            // a chip: overflows, never grows a pill
gui.column().height(Length.rem(2)).scroll(false, true)   // short, but asked: scrolls
```

This adds no new concept. `FlexLayout.layout()` already writes `x/y/w/h`, `viewX/viewY`, `contentW/H` and
`overflow` into `RetainedNode` — on the GUI thread, in the write phase, and nobody calls that a violation.
"Derived geometry" is simply that category, named. Anything that is a pure function of (authored props +
viewport + measurer) belongs to it, so "where does this new computed value go?" has a mechanical answer instead
of a judgement call.

### 2.2 Scroll is a staged pipeline value, not a second model

Scroll looks like it has two owners — the user (wheel, scrollbar drag) and the caret (follow-to-keep-in-view) —
which is what made it feel homeless. It doesn't. Both writers run **on the GUI thread, in a fixed phase order**,
and the model already works this way:

```
 dispatch ─proposes─▶ scrollX ─constrains─▶ scrollX ─copies─▶ snapshot ─reads─▶ renderer
 (InputDispatcher)              (layout/compute)              (publish)
```

`InputDispatcher` writes the offset on a wheel or scrollbar drag; `FlexLayout` then clamps it to the content and
applies scroll-lock. One field, written by successive stages, each narrowing the last — no concurrency, no
ambiguity. Caret-follow is simply another constraint belonging to the compute stage, and the renderer's only
error was acting as a stage at all.

So there is **no intent/effective split and no feedback `Mutation`**: an earlier draft of this section proposed
both, before it was clear that `FlexLayout` already clamps in place. A second field and a convergence argument
would buy nothing over the pipeline the code already has. The rule is just: *scroll is written by the dispatch
and compute stages, in that order, and by nobody else.*

### 2.3 `layoutDirty` splits in two

Scroll, caret and selection changes must re-run compute + publish **without** re-running flex; text, size and
structure changes must re-run both. The reconciler therefore carries two flags: `geometryDirty` (recompute
derived geometry, republish) and `layoutDirty` (relayout, which implies `geometryDirty`). This makes "static
frames allocate nothing" finer-grained rather than coarser — a caret move republishes geometry without a
relayout, and a genuinely static frame still does neither.

---

## 3. What a widget sees

```java
NodeLayout L = node.layout();    // synchronous, lock-free: this node's entry in the latest snapshot
L.present();                     // false until the node has been laid out at least once
L.rect();                        // x,y,w,h in root space — where it was *put*
L.content();                     // the inner viewport (border/padding/scrollbar inset)
L.visibleRect();                 // ...less every clip its ancestors impose — where it *is*
L.clipped(); L.clippedAway();    // whether anything, or everything, was taken off it
L.scroll(); L.overflow(); L.contentSize();
```

**`rect` and `visibleRect` were the same question until virtualisation.** A list of a hundred thousand rows
realizes a screenful, lays each out where its index says, and relies on the clip to show the window. A row
scrolled past the top is in the tree, has a rect, and every pixel of that rect belongs to whatever is drawn
there instead — so a reader that treats "has a rect" as "can be pointed at" aims at a sticky header and reports
success. `visibleRect` is that node's box intersected with the clip of every ancestor, by the rule `HitTest`
descends by: inside each ancestor's box, inside the viewport of each that scrolls, and never the viewport for a
floating child, which was not scrolled. Empty means laid out and nowhere on screen. Resolved by `Clip.resolve`
in the compute phase (§2.1) — after displacement, so it describes the frame that is drawn.

`node.layout()` reads a `volatile` reference to an immutable snapshot — **no lock, no poll into the live model**.
It is **one frame stale**, which is exactly the latency the input dispatcher already embraces on purpose
(hit-testing uses the previous frame's rects; "invisible in practice", InputDispatcher). The widget library may also
subscribe to `Seams.of(gui).layout()`, the snapshot as a bus `State`, to react to layout changes instead of reading on
demand; it is on `Seams` because its listener runs in the frame (vexelray-framework's threading.md, T7.2).

**Discipline:** `Node` stays write-only *for mutations*. `layout()` is a read of a *published snapshot*, never a
live reach into `RetainedNode`. The single-writer model is untouched.

---

## 4. Text is not a special case — it is a richer `NodeLayout`

For text nodes the snapshot entry additionally carries **text metrics as data** and answers caret queries as
**pure functions of that data**:

```java
TextMetrics T = node.layout().text();     // present only for text nodes
T.offsetAt(localX, localY);               // point → caret offset   (what click needs)
T.caretPoint(offset);                     // offset → (x,y)         (drawing / desired-column)
T.offsetAbove(offset, desiredX);          // vertical navigation
T.offsetBelow(offset, desiredX);
```

Crucially, the metrics (visual line spans, line boxes, and the per-line advance data needed to map x ↔ offset)
are **computed once at publish time on the core side**, using the application-supplied measurer/atlas, and
shipped in the snapshot as plain data. The query methods above are pure lookups over that data. Therefore:

- The widget does its **own** caret math and owns its **own** sticky desired-column — but never sees the atlas
  or the measurer.
- The same code path works for a **remote** consumer that has no atlas at all (see §6).

For very large documents, metrics are computed for the visible range only; the data model already supports a
partial snapshot.

---

## 5. What this deletes

- The click-to-caret seam (`onCaretHit` / `onCaretDrag` / the dispatcher's `placeCaret`) — gone. The dispatcher
  returns to delivering **raw** events (pointer down/move/up, keys, chars) to the hit/focused node; the widget
  maps points itself via `node.layout().text().offsetAt(...)`.
- The arrow-key offset seam — never built. Up/Down/Home/End become ordinary widget code over the text metrics.

One pattern replaces both ad-hoc workarounds, and it is the pattern for every future geometry-aware widget.

---

## 6. Transport extensibility (a first-class requirement)

Because both flows are bus traffic and Atchung makes a subscriber on another thread, process, or machine
indistinguishable from a local one (architecture.md §5), the read-model must be **transport-agnostic**:

- `LayoutSnapshot` / `NodeLayout` / `TextMetrics` are **pure immutable data** — no references to `RetainedNode`,
  no captured measurer, no behavior that needs the atlas at read time. They serialize over any codec (in-process
  hand-off, shared memory, JSON/CBOR/protobuf over a socket).
- All measurement happens **once, at publish, on the sender (core) side**; results travel as data. A receiver —
  local widget *or* remote thin client — does pure lookups.
- The `version` field gives transports a natural basis for **delta encoding** and for detecting dropped/coalesced
  frames later.

With commands already bus-native and the read-model now bus-native and serializable, a **remote GUI** (thin client
renders snapshots, sends input as bus events) is a transport away — no change to widget or core code.

---

## 7. Versioning & consistency

Snapshots carry a monotonically increasing frame `version`. Mutations are ordered at write time; a widget can
tell whether its edit is reflected yet (the snapshot whose `version` corresponds to the frame that applied it),
and in the rare case it matters, wait for it rather than guessing. Coalescing is safe: only the latest snapshot
matters for reads, so dropping intermediate ones (a slow/remote consumer) never corrupts state.

---

## 8. Concrete shape

```
record Rect(float x, float y, float w, float h)
record NodeLayout(boolean present, Rect rect, Rect content, Rect visibleRect,
                  float cornerTopPx, float cornerBottomPx, float scrollX, float scrollY,
                  float contentW, float contentH, boolean overflowX, boolean overflowY,
                  float textSizePx, TextMetrics text /* nullable */)
record LayoutSnapshot(long version, Map<Long,NodeLayout> nodes) { NodeLayout node(long id); }

Gui.layout()   -> State<LayoutSnapshot>   // the bus read-model (mirrors viewport())
Node.layout()  -> NodeLayout              // convenience: latest snapshot .node(this.id)
```

Core publishes right after `FlexLayout.layout(...)` in `Gui.frame`, **only when layout actually ran** (dirty or
viewport change), so the coalesced `State` commits on change and static frames produce no garbage. Text metrics
share what `TreeRenderer` already computes for drawing.

---

## 9. Costs & rules

- **Allocation:** one immutable snapshot per *changed* frame; reuse unchanged node entries (structural sharing)
  if profiling demands it.
- **Text metrics:** lazy / visible-range for large documents.
- **Staleness is a contract, not a bug:** `layout()` is explicitly last-frame; the `version` lets a widget detect
  it.
- **Never** leak a live `RetainedNode` or a measurer into the snapshot — that breaks both the single-writer model
  and transport.
- **Never** compute in `publishLayout`, and never write the model from a renderer or a widget (§2.1). If a value
  needs computing it belongs to the compute phase; arithmetic appearing in publish is arithmetic in the wrong
  phase. This is the rule that would have caught the caret-follow scroll seam before it was written twice.

---

## 10. Migration

1. **Boxes.** Publish `rect`/`content`/`scroll`/`overflow`/`textSizePx` as `State<LayoutSnapshot>` + `Node.layout()`.
   Unblocks position/size for all widgets immediately. *(this step first)*
2. **Text metrics.** Add `NodeLayout.text()` (line spans + advances as data), computed at publish via the measurer.
3. **Refactor click** onto `node.layout().text().offsetAt(...)`; delete `onCaretHit`/`onCaretDrag`.
4. **Multiline + wrap + Up/Down** as pure widget code on the read-model — the original goal, *landed*, with no
   ad-hoc seams: the only thing added to core was `TextMeasurer.lineSpans`, and `TextField` does its own caret
   arithmetic over `node.layout().text()` without ever seeing a measurer. Preceded by **4·0, the compute phase**
   (§2.1–2.3): `Gui.resolveGeometry` owns all derived geometry, `publishLayout` is a pure copy,
   `TreeRenderer.updateHScroll` is gone, and `geometryDirty` lets a caret move republish without a reflow.
   See §11 for the build spec and what remains (4b line numbers, the label draw path).

---

## 11. Step 4 build spec — multiline + word wrap + line numbers

Status: **step 4 complete, and §11 is closed.** Steps 1–3 (read-model boxes, text metrics, click via `onDrag`),
**4·0** (the compute phase, §2.1–2.3), **4a** (multiline + word wrap + vertical navigation), **4b** (line
numbers) and the **label draw path** (§11.4) have all landed, and the `--capture` visual check (§11.7) is done.
`TreeRenderer` now measures nothing: every glyph, rect, caret and line number comes from the read-model.

This is the execution plan so a fresh session needs no re-derivation. Build order was **4·0 → 4a → 4b**: 4·0 came
first because it was separately provable — `CaretScrollTest` was red before it and green after, with no multiline
code involved. Font selection has since landed (keyboard-focus-text.md §5). It changed none of this: the face of
each character is decided by the measurer, so the advances the compute phase bakes into `TextMetrics` already
count it, and the read-model stays the only thing the renderer and widgets consult.

### 11.1 Model (core)
- New props (all layout-affecting): `MULTILINE`, `WORD_WRAP`. (`LINE_NUMBERS` in 4b.) Add `Node` setters +
  `RetainedNode` accessors, mirroring the existing text props.
- Single-line stays the default; a `TextField` opts into multiline.

### 11.2 The one new seam: line breaking as a measurer query
`TreeRenderer` and the read-model must agree on line breaks, so both go through the measurer (which already owns
the atlas). Add to `TextMeasurer`:
```java
default java.util.List<dev.vexelray.text.TextLayout.LineSpan> lineSpans(String text, float wrapWidth, float px) {
    return List.of(new TextLayout.LineSpan(0, text == null ? 0 : text.length(), true)); // one line by default
}
```
- `GuiApp` implements it via `textLayout.breakLineSpans(text, px, wrapWidth, WrapMode.WORD_CHAR)` (built in the
  `393b276` commit). `wrapWidth <= 0` ⇒ no wrap (split on `\n` only).
- `HeadlessGui` stub implements a monospace version (split on `\n`, wrap by `floor(width / CELL)`), so multiline
  is testable headless.

### 11.3 Multi-line `TextMetrics` in the compute phase (core) — the crux
Derived geometry gets its own pass: `resolveGeometry(root, tm)`, run immediately after `FlexLayout.layout(...)`
in `Gui.frame`, writing effective scroll and `n.textMetrics` onto the retained tree (§2.1). `collectLayout` then
becomes a pure copy — it reads `n.textMetrics` instead of calling `Gui.textMetrics(n, tm)`.

Within that pass, rewrite the metrics builder (currently single-line) to emit one `VisualLine` per `lineSpans`
entry. Sequence per text node:
1. `pad = min(TextMetrics.PAD_X, w*0.25)`; `gutter = 0` (4a) or line-number width (4b); `contentLeft = x + pad +
   gutter`; `viewW = w - 2*pad - gutter`; `viewH = h - 2*pad_v` (top-aligned for multiline).
2. `wrapWidth = wordWrap ? viewW : 0`; `lines = tm.lineSpans(text, wrapWidth, px)`; `adv = tm.caretAdvances(text, px)`
   (whole-string cumulative); `lineH = tm.intrinsic(n, VERTICAL, px)`.
3. Find the caret's visual line (`last line with start ≤ caret`) and its x (`contentLeft + adv[caret] -
   adv[line.start]`).
4. **Constrain scroll** (§2.2) — narrow whatever the dispatch stage left on the node, then clamp:
   - vertical (multiline): keep caret line in `[0, viewH)` → clamps so `caretLineIndex*lineH` is visible.
   - horizontal: only when **not** wrapping → keep caret x in `[0, viewW)`; when wrapping, `scrollX = 0`.
   - Once multiline makes a text node genuinely wheel-scrollable, follow must run **on caret change only**
     (`geometryDirty`, §2.3), or the view snaps back to the caret the instant the user wheels away from it,
     which no editor does. Clamping runs always. This is deferred to 4a rather than built in 4·0: a single-line
     field has no other scroll source, so unconditional follow and follow-on-caret-change are observationally
     identical today, and the refinement would ship untestable.
5. Bake absolute geometry: for line *i*, `top = contentTop + i*lineH - scrollY`; `xs[j] = contentLeft +
   (adv[start+j] - adv[start]) - scrollX`. Single-line keeps its centered `top` (unchanged behavior).
6. Emit `TextMetrics(lines)` onto `RetainedNode.textMetrics` (new transient field); publish then *copies* it into
   the snapshot (§2.1). The multi-line query methods (`offsetAt`, `offsetAbove/Below`, `lineStart/End`) already
   exist on `TextMetrics`.

### 11.4 Renderer unification (core) — one source of truth
**Done.** `TreeRenderer.drawText` is the only text path and it measures nothing: every glyph run, selection
rect, underline, caret and line number is placed from `n.textMetrics`, so the renderer cannot disagree with the
widget about what sits under the pointer, and multi-line needs no separate drawing path at all.
- Each `VisualLine`'s runs draw at their baked `caretX`, `WrapMode.NONE`, `HAlign.LEFT`/`VAlign.TOP`, in a box
  exactly `line.height()` tall — the canvas does no alignment or wrapping of its own.
- Spans / selection / caret use the line `xs` (already absolute), clipped per line by `fillLineRange`.

Landed in two steps: editable fields first (4a), then labels. The `canvas.text` label branch is gone, along
with the eight measure-at-draw-time helpers that supported it (`runX`, `lineTop`, `lineHeight`,
`fillRangeRect`, `drawUnderline`, `drawSpannedText`, `drawSelection`, `drawCaret`).

The compute phase bakes alignment, so the metrics describe what is drawn:
- **horizontal, per line** — each row is indented by its own slack (`viewW − lineWidth`, floored at 0, so an
  overflowing line pins left and scrolls). `JUSTIFY` deliberately resolves to left: real justification stretches
  gaps *within* a line, which would have to be baked into `xs` per word, and reporting it as an indent would be
  geometry that lies.
- **vertical, per block** — `vAlign` places the whole block, not the first row.

Only an editable node clips; clipping a label would newly hide text that a too-short fixed height has always been
allowed to spill.

This was a **compliance failure, not a missing feature** (§2.1): a centred label's published `xs` described a
left-aligned line while the renderer drew a centred one, so the read-model was true only for the one consumer
that ignored it. Provable today with no second consumer present, which is what made it a condition rather than a
someday-feature — `LabelGeometryTest` pins it, and three of its five cases were verified red beforehand.
- ~~**Delete `updateHScroll` from the renderer**~~ — **done in 4·0.** Scroll is resolved in the compute phase
  (`Gui.resolveTextGeometry`), so the renderer is a pure consumer and no longer mutates model state.

  This was not a tidiness change. `TreeRenderer.emit` is called only from `GuiApp`, so caret-follow scroll had
  existed *only when a Vulkan renderer was attached* — a headless host or a remote client ran a field that never
  scrolled. `CaretScrollTest` pinned two consequences, both red before the move and green after:
  - a field with 20 chars in an 80px box reported its caret at x=210, outside its own box;
  - clicking at x=40 in that field returned offset **3** where the pointer was over offset **17** — the published
    `xs` were baked with scroll S₀ while the renderer drew at S₁, and with layout clean it never republished.

  The second was a live click-to-caret bug in any horizontally scrolled field, not just a headless artifact.
  Both are the C1 claim of `architecture-proof-plan.md` ("widget code unchanged across hosts") made concrete, so
  they must stay green through M4.
- Keep the content-box `pushClip`; add the vertical clip for multiline.

### 11.5 Widget (TextField)
- `multiline(boolean)`: when true, `Enter` inserts `\n` (via `applyEdit`) instead of `onSubmit`.
- Vertical nav via the read-model + a **widget-owned sticky desired-column**:
  - On Up/Down: `m = node.layout().text()`; `caret = m.offsetAbove/Below(caret, desiredX)`; set `desiredX` from
    `m.caretX(caret)` only on horizontal moves (typing, Left/Right, click), not on Up/Down, so it stays sticky.
  - Home/End become **visual**-line start/end via `m.lineStart/lineEnd(caret)` (falls back to string ends when
    metrics absent).
  - PageUp/PageDown: move by `floor(viewH / lineH)` lines (viewH from `node.layout().content()`).
- Click/drag already works unchanged (2D `offsetAt` is multi-line-ready).
- Selection rendering across lines is handled by 11.4.

### 11.6 Line numbers (4b) — **landed**
- `LINE_NUMBERS` prop. Gutter width = `digits(hardLineCount) * digitWidth + 2 * GUTTER_PAD`, with
  `digitWidth = caretAdvances("0", px)[1]` so it is right at any text size. `hardLineCount` counts `\n`.
- Resolved by `FlexLayout.layoutTextLeaf` *before* anything measures, onto `RetainedNode.gutterPx`: the gutter
  narrows the text area, which decides the wrap, which decides the row count. Sized from the **hard** line count,
  which wrapping cannot change — so gutter→wrap is a dependency, not a cycle. `viewX` includes it, so
  `contentLeft` follows with no separate bookkeeping.
- `VisualLine.number` carries the 1-based hard line a row *begins*, or 0 for a wrapped continuation. Baked at
  publish rather than derived at draw time, so a remote client with no line-break data can still draw a gutter.
- `TreeRenderer.drawGutter` draws right-aligned numbers under their own clip, outside the text viewport — so
  they scroll vertically with the lines but never horizontally with them.

### 11.7 Tests (headless harness — deterministic)
- **4·0 (landed, green):** `CaretScrollTest` — the caret stays inside an overflowing field; a click in a scrolled
  field hits the character under the pointer; a caret move republishes geometry with no reflow. Plus
  `LayoutReadModelTest.resizingACleanTreeRepublishesTheSnapshot` / `staticFramePublishesNothing`, which pin the
  two edges of the `geometryDirty` condition — a resize has no dirty mutation to ride on, and a static frame must
  still publish nothing.
- **4a:** wheel-scrolling away from the caret is *not* undone on the next frame, but *is* on the next caret move
  (the follow-on-caret-change rule, 11.3 step 4) — writable once multiline gives a text node a second scroll
  source.
- **4a (landed, green):** `MultilineTest` — 10 cases covering Enter (inserts in multiline, still submits in
  single-line), Up/Down between lines, the sticky desired column across a short line *and* its reset on a
  horizontal move, wrap producing >1 `VisualLine` with offset↔point round-trips across the boundary, visual
  Home/End under wrap, click landing on the pointed-at line, selection spanning lines, and vertical
  caret-follow scroll in a document taller than its field.
- **Note for future multiline tests:** a newline cannot be *typed*. `'\n'` is a control character, so it rides
  the key channel and `TextField.onCodePoint` filters it out of `CharTyped` — build multi-line text with
  `Enter`, as a real keyboard does (`MultilineTest.typeLines`).
- **Visual check (done).** `mvn -o -pl vexelray-gui-demo -am compile exec:exec "-Ddemo.args=--capture"` renders
  the demo offscreen to `vexelray-gui-demo/gui.png` (gitignored) — no window, so it runs anywhere with a Vulkan
  device. Confirmed the parts no headless test reaches:
  - the gutter numbers hard lines only, leaving wrapped continuations blank, and the empty line from `\n\n` is
    still numbered;
  - labels through the unified path are unregressed — centred footer, centred button captions, card titles, the
    `Field:` caption;
  - a single-line field still masks at its edge with no bar, and its spans (fg / bg / underline) survive;
  - **vertical centring held**, which was the specific risk: the editable path positions each line itself now
    instead of letting the canvas centre it, so it only matches if `intrinsic(VERTICAL)` equals the block height
    the canvas would have used. It does.

  Re-run it after any change to text positioning; it is the only check that sees what the reader sees.

### 11.8 Open decisions (resolve in implementation)
- ~~**Tab in multiline**~~ — **resolved: soft tabs inside a multiline field, focus traversal everywhere else.**
  No modifier distinction: the focused node decides. Not yet implemented, and note it is *not* purely a widget
  change — `InputDispatcher` consumes Tab for focus traversal before `onKey` ever sees it, so traversal has to
  skip a focused multiline node. That is a core change, so it belongs with 4b rather than with the widget.
- ~~**Auto-grow vs. fixed height + scroll**~~ — **resolved: both, and the coupling was not optional.** An
  *editable* field keeps an app-set height and scrolls (unchanged). A *label* auto-grows, because it always
  wrapped and a wrapped label that reserves one line overlaps its neighbours and truncates its container's scroll
  range — which is exactly what the demo showed.

  The resolution: **text height is height-for-width, not an intrinsic.** `TextMeasurer.intrinsic(VERTICAL)` can
  only ever answer "one line", so `FlexLayout.textBlockHeight` asks `lineSpans` — the same seam that decides
  where the lines actually break — for the count. No new seam; the deferred "coupling" turned out to be a
  dependency-*order* problem, not a new dependency:
  - in a **column**, a child's width is settled by the container before its height matters, so `place` resolves
    the cross axis first and feeds each width into the height measure;
  - in a **row**, the dependency runs the other way and the existing cross pass already has the resolved width;
    and a row's own height, measured by its parent column, shares the width out the way `place` will
    (`FlexLayout.mainSizes`) and measures each child at its share.

  `TextMetrics.contentWidth(nodeW)` and `RetainedNode.wrapsText()` exist so the layout, the compute phase and the
  renderer share one formula and one wrap rule rather than three copies.
- **Large documents:** `caretAdvances`/`lineSpans` over the whole string is O(n) per changed frame; fine for
  fields/small editors. Visible-range windowing is a later optimization (note in §9 already).
