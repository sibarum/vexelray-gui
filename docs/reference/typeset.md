# vexelray-gui — Typeset

**`vexelray-gui-typeset`** — a structured-text renderer built on an open set of composable boxes, where type size is
a ratio and the renderer tone-maps the whole block into a legible range.

| | |
|---|---|
| Module | `vexelray-gui-typeset` |
| Depends on | `vexelray-gui-core` (only) |
| Entry | application edge, optional |
| Status | **P0–P6 complete (2026-11-20)** — vocabulary, SPI, tone map, engine, recipes, style and projection; P5's gate passed on Noto Sans Italic; P6, the demo panel, is `TypesetChapter` with a profile switcher, a depth control and zoom. ~~**P5's mechanism has landed** (faces are a family, weight and slope out of the GUI's own `TextFaces`), but its gate waits on an italic or math font being baked. **P6 (demo) remains**~~ |

---

## 1. What this is

An optional module that renders structured, non-editable rich text — math notation first, but the primitive set
is general. It *complements* the flex layout engine rather than extending it: a typeset block is an **atom** in
flex layout with an intrinsic size, and its interior is its own composition world.

Internally the layout is still flex-shaped — rows, stacks, grow and shrink. What the block adds is
parent-relative sizing and precise attachment: the semantics of `inline-block` and `position: relative`, packaged
for composition rather than for document flow.

## 2. Non-goals

Decisions, not omissions.

- **No parser, no format.** The app builds the IR. The framework holds no opinion about markup and never will —
  that seam is what lets new formats be pioneered without touching the GUI. It also means the app can stamp each
  run with its own source range, so selection later returns offsets the app already understands rather than a
  reconstruction.
- **No editing, no WYSIWYG.** Read-only.
- **Never inside a text field.** A typeset block is a separate component. `TextField` is fast precisely because
  its layout is one-dimensional and deterministic; admitting arbitrary 2D composition into it forfeits that. No
  inline math in prose, no interaction with `Span`.
- **No wrapping in v1.** A block is a fixed-aspect atom — correct for equations, and the deliberate later step
  for prose.
- **No evaluator, no SVG export, no AST bridge.**

---

## 3. The IR: an open set, seven built in

`Box` is an **interface**, not a sealed hierarchy. Seven implementations ship; an application adds an eighth by
implementing it, from its own package, with no framework change and no privileged access.

**The one rule is containment: do not draw outside the box you declare.** `arrange` returns a `Placed` carrying a
width, an ascent and a descent, and every draw must fit inside them. That is the whole of what a parent needs in
order to place a child it knows nothing about, and the whole of what the framework enforces. Everything else —
how children are sized, where they physically land, whether marks are drawn that correspond to no child at all —
belongs to the implementation. **Physical and logical structure are free to diverge:** a slash struck through a
relation, a combining mark, an arrow derived from two other boxes' positions have no logical child position, and
the SPI does not pretend otherwise.

An earlier draft of this section constrained a custom box to *position* pre-arranged children but never to size
them, to keep §4's guarantee airtight. That was the wrong trade — it would have made an overlay, a negation and a
graph primitive all inexpressible, and it was propping up an overclaim (see §4.4).

**What this buys is not "extensibility" but blast radius and uniformity.** A new kind of composition is a change
to *one file*: purely additive, so it cannot break an existing kind, and there is no switch to update, no
registration, no renderer case. And it cannot behave inconsistently with the rest of the application, because it
does not own any of the decisions that would let it — the tone map is one solve for the whole block, spacing is
one table, containment is one rule. A new kind inherits every invariant by construction rather than by its
author remembering them.

That is also why the containment rule is the *enabling* condition rather than a limitation that survived. Open
with decentralized invariants is a plugin free-for-all; open with centralized invariants is the property above.
The second decision is what licenses the first — and it is the precise thing CSS's display modes lack, which is
why margin collapsing works in `block` and not `flex`, and why `align-items` does not mean quite the same thing
twice. Each mode re-derived the invariants instead of inheriting them.

The honest caveat: the property holds only while the invariants really are enforced. As of P2 all three are —
one tone solve, one spacing table, and containment asserted for every construct in `GeometryTest` against the
real atlas. That was the weakest leg of the design for two phases; it is not any more.

| Built-in | What it is |
|---|---|
| `Run` | Glyphs plus a face key and a source ref |
| `Row` | Horizontal sequence; inter-item gap decided by adjacent spacing classes |
| `Stack` | Vertical sequence with explicit gaps and a named anchor — the baseline of child *n*, one child on the axis, the whole composite on the axis, or its own centre |
| `Attach` | A nucleus with satellites at named corners: NE, SE, NW, SW, N, S |
| `Rule` | A filled bar sized from its context |
| `Stretch` | A glyph scaled — later, assembled — to a target extent, with its own kerns |
| `Grid` | Cells with per-column alignment and explicit gaps |

**Three properties are universal, carried by all seven** rather than by `Run` alone:

- `size` — the ratio relative to the parent, because a whole superscripted *subtree* scales as a unit, so the
  ratio has to attach to any node.
- `spacingClass` — the index a `Row` looks up, because a fraction sitting in a row spaces as one atom. A
  composite needs a class just as much as a glyph run does. Recipes set theirs to `INNER`.
- `fillsCrossExtent` — whether this box grows to its container's cross extent. Added in P2, and it exists so a
  container can run the two-pass growable content needs *without asking what kind of box it holds*.

Both were `Run`-only in the first sketch, and both had to be lifted for the same reason a custom box gets them
too: a composite is a first-class box, not a second-class container.

Two smaller shapes settled while building it. **Gaps are explicit on `Stack` but table-driven on `Row`**, because
there is no adjacency table for the vertical axis — the space above a fraction bar and the space below it are
different profile numbers, not a function of what happens to sit there. And **construct-specific kerns live on
`Stretch`** (`padBefore` / `padAfter` — the tuck under a surd's hook, the pad inside a delimiter pair) rather than
as row gaps, so `Row` keeps exactly one spacing mechanism.

### 3.1 The SPI

A box declares four things the framework reads, and writes one method that does the work.

```java
public interface Box {
    double size();                              // relative to the parent
    int spacingClass();                         // index into the profile's table
    List<Box> children();                       // reading order — a mark with no logical position is absent
    Box with(double size, int spacingClass);
    default boolean fillsCrossExtent() { return false; }

    Placed arrange(Arrangement a);              // the only method an implementation writes
}
```

`Arrangement` is a layout **service**, not a bag of pre-arranged children — the box drives:

```java
public interface Arrangement {
    Placed lay(Box child);                      // at its declared size
    Placed lay(Box child, double size);         // or at one you pick
    Placed layFilling(Box child, double cross); // ...or with a cross extent to grow into
    Placed layWithin(Box child, double head, double foot);   // ...or with room to reach into
    double sizePx();                            // this box's resolved size
    double crossExtent();                       // what the container offered, or 0
    double headroom();                          // how far past its content it may reach, or +∞
    double footroom();                          // the same below the baseline
    double toneMapped(double authored);         // the block's solved transfer — available, not mandatory
    Profile profile();
    double axis();
    Glyph glyph(String faceKey, int codepoint);
}
```

`lay` being re-callable is what makes measure-then-place work, so shrink-to-fit and optical sizing are
expressible. `toneMapped` is offered rather than imposed: a box choosing its own size can route it through the
same transfer as the rest of the block, or ignore it.

`crossExtent` and `headroom`/`footroom` are the two things a container tells a child about the space around it,
and they are the same shape twice: a number the child may use, ignorable by anything that has no use for it, so
neither one makes a container ask what kind of box it is holding. Room is §5.1; `+∞` is the default and means
unconstrained.

**`lay` and `arrange` are pure** — functions of their inputs, with no side effects and no reliance on call count.
The engine may memoise, call twice in a frame, or call repeatedly while an enclosing box iterates. Iterating
internally is expected and supported; accumulating state between calls is not. The engine bounds recursion depth,
so a box that lays itself out fails loudly rather than hanging the GUI thread.

**Enforcement.** Containment is asserted in tests at P2, where glyph metrics exist. At runtime the block already
clips for scroll, so an overflow is visual overlap — findable, not corrupting. No per-box clip push/pop, which
would be real overhead for a rule that is a bug when violated.

**No sealed switch, and no default case that throws.** Both are the same failure — behaviour living somewhere
other than the type it belongs to. A switch over a type hierarchy is dispatch written by hand; a `default:` that
throws says the type permits a state the code cannot handle, which means the type is wrong. Enforced on this
module by `DispatchGuardTest`. This rule is *why* `Box` is an interface: the sealed switch was not a detail of
the old design, it **was** the design error — it is what made the vocabulary closed.

**Where a consumer must stay closed, invert to a sink.** A renderer, the node projection, and a remote client
holding no atlas all need a closed set of operations they can implement completely. The obvious way to get that is
a sealed `Draw` they switch over — banned, and unnecessary. Instead `Placed.Draw` is **open** and knows how to
express itself as calls on `Placed.Sink`, which is **closed**:

```java
interface Draw { Draw shifted(double dx, double dy); void emitTo(Sink sink); }
interface Sink { void glyphs(String text, String face, double x, double y, double size, Object ref);
                 void bar(double x, double y, double width, double height); }
```

A consumer implements two methods and is done, including for draw kinds written after it. Neither side switches.
Widening `Sink` stays a real, visible decision with consequences in every consumer — which is what it should be.

`Sink` deliberately has **no default methods**: a renderer that silently drops a draw kind is a bug, and the
compiler should catch it. Contrast a producer-owned event stream (`InputSink`, docs/plans/todo.md §1.5), where the same
inversion wants no-op defaults because consumers legitimately ignore most events. Same shape, opposite tuning.


### 3.2 Closure over the reference constructs

The ten-record math IR this replaces collapses as follows. Three of its records are one built-in.

| Construct | Composition |
|---|---|
| Fraction | `Stack(num, Rule, den)` anchored on axis |
| Script | `Attach(base, NE, SE)` |
| Prescript | `Attach(base, NW, SW)` |
| UnderOver | `Attach(base, N, S)` |
| Radical | `Row(Stretch(√), Stack(Rule, radicand))` + index at NW |
| Fenced | `Row(Stretch(open), content, Stretch(close))` |
| Matrix | `Row(Stretch, Grid, Stretch)` |
| Cases | `Row(Stretch({), Grid)` |
| Row · Run | primitives already |

The same seven cover prose structure: a heading is a `Run` with a profile style, a footnote marker is
`Attach(NE)`, underline and strikethrough are `Rule`, a blockquote is `Row(Rule, Stack)`, ruby is `Attach(N)`, a
table is `Grid`. That the two domains land on the same set is the evidence the abstraction is real rather than
convenient.

> **Discipline, relocated.** The earlier version of this rule counted subclasses. That was a proxy; the real
> intent was "no escape hatch that lets you skip the design work", and it is now carried by the *invariants*
> instead — a box must declare a truthful container and must be pure, and those hold for a kind nobody has
> written yet. What remains as judgement: **the built-ins stay at seven** until a real construct forces an
> eighth. Extensibility is for applications; the framework does not sprawl just because it now can.

### 3.3 What this reaches, and what it does not

Because a box drives its own layout and only owes a truthful container, more is expressible than notation:

- **Multi-pass within a box** — measure, then place. `lay` is re-callable.
- **Fixed-point over a subtree** — a force-directed graph is *one box*: its children are the nodes, `arrange`
  runs the relaxation, and it returns a bounding box. Nothing in the SPI forbids it.
- **Not: a global solve across the tree.** A constraint between a node in one box and a node in another needs
  collect-then-solve-then-place, a different engine shape. Everything tree-local is free; anything cross-subtree
  is a rewrite.

This is also the factoring CSS got backwards. It closed the *display mode* into an enum and left the *properties*
open, so every unmet layout need became a new mode with its own vocabulary, mostly non-composable — `block`,
`inline-block`, `flex`, `grid`, `table`, `ruby`, `flow-root` is a changelog of missing extension points. Here flex
would be a box kind, and so would grid, ruby, and the ones nobody standardised. (CSS had one real excuse:
closed algorithms are what let every browser agree pixel-for-pixel. That does not apply to one implementation.)

**Known limit:** `Bar` is an axis-aligned rect, and a `Node` in the projection is an axis-aligned box — so a
diagonal line is not drawable. A commutative-diagram arrow is the first real thing an open set will want and
cannot have without widening the draw alphabet and reaching past the node projection to `Canvas`.

---

## 4. Sizes are ratios; the renderer tone-maps

The same operation as an HDR transfer curve or an audio compressor, applied to type size.

Every node declares its size **relative to its parent**. Absolute values carry no meaning; only ratios do. The
renderer fits the block's authored range into the display's legible range.

### 4.1 The solve

Work in log space. Ratios become differences, and a bound on permissible ratio distortion becomes a bound on the
*slope* of the transfer function.

```
A_i = Σ log r_k        authored log-size of leaf i — path sum, root to leaf
S_i = exp(s·A_i + t)   rendered size — two scalars for the entire block
```

One tree walk gathers four numbers, a closed-form solve gives `s` and `t`, one walk applies them. O(n), no
iteration, deterministic.

```
gathered   minLog, maxLog       extremes of A across the block
           minStep, maxStep     tightest / loosest adjacent authored ratio

bounds     sizeFloor, sizeCeil  legible pixel range
           ratioFloor           contrast corridor

slope      sFit = (sizeCeil − sizeFloor) / (maxLog − minLog)
           sMin = ratioFloor / minStep
           s    = clamp(min(sFit, 1), sMin, 1)

gain       t    = max(baseLog, sizeFloor − s·minLog)
```

**Slope is capped at 1 by default.** Never expand authored contrast — rendering an authored 1.05:1 as 4:1 invents
information the author did not supply. A `ratioCeil` bound exists to make expansion safe for a profile that opts
in; without opt-in it never binds.

**Anchor, do not normalize.** `t` places the root at the block's declared base size and pushes up only as far as
the floor demands. Always stretching to fill the window would blow a flat `x + 1` up to the ceiling and shrink
nothing.

### 4.2 When the constraints conflict

Past some depth, fit and contrast are not simultaneously satisfiable. The yield order is pre-declared, which is
what makes the system total — always feasible, always legible.

| Constraint | Hardness | Rationale |
|---|---|---|
| size floor | **hard** | Legibility. The entire point of the mechanism. |
| contrast floor | **hard** | Two nesting levels rendering at the same size is worse than one being oversized. |
| size ceiling | **yields** | Aesthetic. A deeply nested expression *is* large if every part of it must be readable; it overflows and scrolls. |

**Where it breaks, concretely.** With the shipped profile — 9–32px, script `0.7`, contrast floor `1.2:1`, base
16px — this is what the solver actually produces (`ToneMapTest`, measured rather than estimated):

| levels | slope | root px | min px | |
|---|---|---|---|---|
| 0 | 1.000 | 16.00 | 16.00 | |
| 2 | 1.000 | 18.37 | 9.00 | |
| 4 | 0.889 | 32.00 | 9.00 | |
| 6 | 0.593 | 32.00 | 9.00 | |
| 7 | 0.511 | 32.25 | 9.00 | ceiling yields |
| 12 | 0.511 | 80.24 | 9.00 | ceiling yields |

This table is now `ToneMapTest.theDepthSweepInTheDocsIsWhatTheSolverActuallyProduces`, so it is the solver's own
output rather than a transcription of it. Which is how the `34.9` that stood in the seven-level row was found to
be wrong — the real figure is `32.25`, and a table in prose drifts.

The crossover is `ln(32/9) / (ln(1.2)/|ln 0.7|) / |ln 0.7|` = **6.96 levels**. Note what never moves: the smallest
glyph is 9.00px at every depth. The floor is hard, and the block grows instead.

An earlier draft of this section had `1.5:1` and "≈6 levels", both wrong, and P1 is what caught it. The `0.585`
was `log₂(1.5)` — the slope for an authored *2:1* step, not for this profile's `1/0.7 = 1.43:1` one. Worse, a
`1.5:1` floor is **wider than the tightest ratio the profile authors**, so it asked to preserve contrast that was
never declared; the shipped value is now `1.2`. Building the solver before the engine is exactly what surfaced
this — a golden coordinate is equally golden whether the slope behind it was right or not.

**A tuning note that falls out of the numbers.** At a 16px base, `16 × 0.7² = 7.84px`, so a superscript carrying
its own superscript already trips the floor and the block starts growing at *two* levels. That is the mechanism
working as specified rather than a fault — but the interaction of base, floor and script scale decides how often
a block grows, and with 16/9/0.7 the answer is "usually". Lower the floor, raise the base, or soften the script
scale if that is not wanted.

The soft-knee variant — slope 1 near the root, compressing harder toward the extremes, exactly a photographic
S-curve — is the natural v2 and buys a few more levels. Not first.

### 4.3 Three consequences to accept

- **The map runs at layout time, against resolved pixels.** The floor is physical, so the solve needs
  `rootEmPx · zoom · dpi`. The block re-solves and re-projects when that basis changes — the same rebuild path as
  a content change, not a per-frame cost.
- **Resolve every length after the map, never before.** Gaps declared relative to their context scale with that
  context's post-map size for free. Anything resolved to pixels ahead of the map silently detaches — invisible at
  slope 1.0, wrong the moment compression engages.
- **Scope is the block, never the document.** A global solve would let a heading elsewhere on the page compress
  your equation. Each typeset block is its own scene.

### 4.3.1 Stability: no policy, and why none is needed

This section used to end with an obligation: *"Because `s` depends on the block's extremes, adding a deeply
nested subterm resizes every glyph in the block. Apply hysteresis to the solve, or quantize `s` to steps. Cheap
now, ugly to retrofit."* It was carried as an open item through five phases. Discharged, by looking at what the
solve actually does rather than at what a range-fitting compressor is assumed to do. **There is no policy, and
four properties say why** — each one a test in `ToneMapTest`, not an observation.

**The slope does not depend on the pixel basis at all.** `fit = window / range`, `lower = ln(ratioFloor)/minStep`
and the cap at 1 are functions of the tree and the profile; the basis enters the solve nowhere but the gain. So
zoom scales a block and cannot change its shape. This is the one that reframes the question, because P6's gate —
*"if the zoom control shows jitter, the hysteresis policy was skipped"* — was watching an axis where jitter is not
expressible. That gate is now discharged as a property instead of left to the eye.

**The slope is already a staircase, so there is nothing to quantize.** Across thirteen nesting depths the shipped
profile produces *five* distinct slopes. Below four levels there is no range to compress and it is exactly 1;
from seven up the contrast floor pins it at 0.511. Only depths four, five and six move at all. Quantizing a
five-valued function is not a stabilisation, it is a rounding error with a ceiling cost — a 1/8 grid was built
and measured before this was noticed, and it moved the crossover from seven levels to four to buy nothing.

**While it is compressing, the block does not change size at all.** In exactly the band where the slope moves,
the fit is what binds — and "the fit binds" *means* the block is as large as the window allows, so `root` sits at
`ceilPx` for depths four through six. Adding a nesting level redistributes the interior and leaves the block's
own footprint untouched. That is the strongest form of the stability that was wanted, and it was already there,
falling out of the fit rather than imposed on it.

**A small change can only make a small change.** The remaining worry was content the shipped profile does not
author: a box may declare any size, so a block's range can move continuously. The solve is Lipschitz in it, with
the legible window itself as the bound — `|Δs| ≤ Δrange / window` — because in the only region where the fit
binds, `range ≥ window`. Nothing responds disproportionately to a small edit. The other partial is bounded too,
and by something already present for a different reason: the contrast-floor filter guarantees `minStep ≥
ln(ratioFloor)`, which is what keeps `∂s/∂minStep` finite.

**What remains is not jitter.** Adding a whole nesting level at depth four does move the interior — around 6% for
the glyphs one level down. That is a real, visible change, and no policy should suppress it: the content genuinely
gained a level, and the compressor responding is the mechanism working. Hysteresis would not have fixed it either;
the jump is far larger than any sane threshold. What hysteresis *would* have cost is severe: it is state, so the
same document would render two ways depending on how it was reached, breaking a headless snapshot, a remote
client, and any re-render from cold. `solve` is a pure function of `(Stats, bounds, basePx)` and that is worth
more than stickiness nobody needed.

One honest correction to the old note: "ugly to retrofit" was wrong too. The quantizing version was one line in
`solve` and one field on `ToneBounds`. It could have been added at any time, which is a small argument for having
looked at the numbers five phases earlier.

**Left over.** The tone map is stable; the *projection* still tears down and rebuilds every node on each zoom
commit, and that is now the live-behaviour cost worth measuring (docs/plans/todo.md §2).

### 4.4 What the map actually guarantees

It fits **declared** sizes into the legible range. Not every glyph — declared sizes. A box that chooses a size
itself (§3.1) has opted out for that content and owns its legibility. That is a scope boundary, not a hole, and
stating it accurately is better than constraining the SPI to make a stronger claim true.

The risk this leaves is already absorbed: the one thing an unpredictable box can do is make the block **larger**
than the declared ratios predict — which is exactly the constraint §4.2 already designated as the one that
yields. The soft ceiling was the right call for reasons that turned out to include this one.

---

## 5. The style context is empty

Because size is handled globally by the map, the context flowing down the tree carries no size at all — the
classical per-style size table is subsumed. An earlier version of this section listed what was left, expecting a
thin non-dimensional context to survive. P3 went looking for where to put it and found that each item already had
a home, so **there is no style context**. Worth recording item by item, because "we removed it" is a weaker claim
than "each piece turned out to be something else":

- **Slot identity** — never was context. It is a `Slot`, passed to the `Attach` that uses it, and each constant
  carries its own geometry.
- **Display / inline** — a choice of *recipe*, made once where the tree is built. `Recipes.limits(…, display)` is
  three lines and picks `underOver` or `script`; nothing downstream knows the distinction exists.
- **Cramped / uncramped** — a *measurement*, `Arrangement.headroom()` / `footroom()`. See below.

### 5.1 Cramped, measured instead of declared

TeX cramps a denominator and a radicand so their superscripts are raised less. The flag is a proxy: what it is
really saying is that those two boxes have little room above them. This engine can measure that, so it does.

`headroom()` is how far a box may extend its ascent past its natural content before its container has to grow
around it, in pixels, `+∞` when nothing constrains it. **It is derived from the gaps a container already
reserves**, which is the whole point — no second piece of state to thread down the walk, and nothing that can
disagree with the geometry. `Attach` clamps a side satellite's shift against it; a stacked satellite is not
clamped, since it already sits at the minimum that clears the nucleus.

Two rules produce it, and both are uniform over their box kind rather than special to a construct:

- A `Row` passes its own room straight through — a row adds no vertical structure of its own.
- A `Stack` (and a `Grid`, over its rows) gives each interior child the gap on that side, and each edge child
  whatever the stack was itself given.

The classical behaviour falls out. A denominator and a radicand are exactly the two boxes that sit under a rule
in a stack, so they get a gap; a numerator is a stack's topmost child, so it inherits rather than reserves, which
is why TeX does not cramp it either. And the mirror case TeX needs separate machinery for — a numerator's
*subscript* approaching the bar from above — is `footroom()` with no extra rule at all.

Asserted as a relationship, not a number: `GeometryTest` pairs each construct with a `Row` holding the identical
subtree, which declares the same ratios and so solves to the same tone map, and the difference between them is
the room and nothing else. The superscript in `a/b²` reaches exactly `fractionGapBelow` past its nucleus.

## 6. Spacing is a pairwise table

Not "space contributed by this run's role", which cannot express that a relation beside an open delimiter differs
from a relation beside a number. A `class × class → gap` table, indexed by adjacency.

**Classes are profile-defined indices, not a framework enum.** The engine only ever evaluates `table[i][j]`. A
math profile uses Ord / Op / Bin / Rel / Open / Close / Punct / Inner; a prose profile uses whatever it needs.
Same engine, different vocabulary — this is what lets one engine serve both vocabularies while letting profiles own their
semantics.

## 7. Profiles

Compile-time records. No config format, no runtime parsing. A profile carries face keys, size-ratio constants,
the spacing table, per-recipe anchoring constants, and the tone-map bounds.

**Faces by key, not by font.** A profile names a face by its *role* — `text`, `math`, `mathItalic` — and the app
supplies `FaceKeys` at construction, binding each key to a family, weight and slope of its `FontSet`:
`bind("mathItalic", "sans", 400, ITALIC)`. Which fonts an application bakes is its own business, decided in its
build; the profile stays portable across all of them. An unbound key is the set's first family, regular. The
older `bind(key, int)` names a family by its manifest index, as `Node.font(int)` does.

**Recipes are built in; profiles are data over them.** "The numerator is anchored so its bottom clears the bar by
`gapNum`" is an algorithm, not a number. Ship built-in recipes and let profiles supply their constants.
Recipes-as-data is a later, deliberate step, taken only if a real app needs a construct the built-ins cannot
compose — building it now would be a layout DSL authored on speculation.

---

## 8. Projection to the node tree

The engine's output is a flat draw list. Each draw becomes one floating node. `TypesetBlock` is the whole of it,
and the only file in the module that knows what a `Gui` is.

```
Glyphs(text, x, y, size, face)
    → Node.text(text).font(family).fontWeight(w).fontSlope(s).textSize(dp(size)).textColor(ink)
          .size(dp(advance·size), dp((ascender − descender)·size))
          .floatAt(dp(x), dp(y − ascender·size − top)).hitInert(true)

Bar(x, y, w, h)
    → Node.background(ink).size(dp(w), dp(h))
          .floatAt(dp(x), dp(y − top)).hitInert(true)
```

The `− ascender·size` term converts baseline-relative y to the node's top-left: a text node draws `VAlign.TOP`
and the renderer places the first baseline at `box.y + ascender·size`. `ascender` is a per-face constant of the
face the key resolves to, and it lives in one named helper (`Typeset.ascenderOf`) — the moment a second backend
exists it must use the identical conversion. `top` is the container's own top edge, below.

**`dp`, not `em`.** The tone map solves in pixels because the legibility floor is physical, so by the time there
are coordinates the basis has been applied and applying it again would be a second multiplication. The block
solves at `rootEmPx · zoom` and emits `dp`, which resolves as `v · dpi` — density and nothing else. Zoom is
already inside the number; density is the one factor left, and it is exactly the one `dp` supplies. Emitting `em`
would apply the root em, zoom *and* density a second time.

**Sizes are set, never measured.** Every node carries an explicit width and height computed from the same glyph
metrics the engine laid out with, so the block does not depend on the layout's measurer agreeing with it — and
the container's box is arithmetically guaranteed to fit its children rather than merely expected to.

**And the metrics are the GUI's own.** `Typeset` takes the `TextFaces` the application draws with
(`GuiApp.faces()`, or `TextFaces.standard()`), and `glyphOf` resolves a code point exactly as drawing does: the
face, then its fallback chain, then the missing-glyph box. A code point that draws nothing (whitespace, a control)
is nothing here too — no advance, no ink. Measured against a different set of fonts than it is drawn in, a block
whose sizes are set rather than measured would simply be the wrong size, with nothing to correct it.

### 8.1 The container's box, which is not what this section first said

An earlier version of this section sized the container `width × (ascent + descent)` — the draw list's **ink** —
and called that box exact. It is not a legal container, and P4 is where it showed.

A text node's box is a **line** box. The renderer draws it `VAlign.TOP` and puts the baseline at
`box.y + ascender·size`, so the box top sits a full ascender above the baseline while the ink reaches only as
high as the tallest glyph actually is. Size the container to the ink and every glyph's box begins *above* it —
where core clamps a floating child back inside (`FlexLayout.placeFloating`), sliding the whole block down by the
difference. Silently: a clamp is a correction, not an error.

So the two axes are bounded by different things, and each is the tight bound for what that axis means.

**Vertically: the union of the projected boxes.** It contains the ink, and it is the better box on its own
merits — it is what every other text box in this framework is, and it keeps a block's height from changing when
its content gains or loses a descender. `a/b` and `a/c` are the same height; hugging ink they would not be.

**Horizontally: exactly `0 .. width`, the block's advance** — which may be *wider* than anything drawn. A box may
reserve advance it puts no mark in: `x²` carries `scriptGapAfter` past its exponent, so its drawn union stops
0.8px short of its width at a 16px base. That trailing space is the block's advance, exactly as a trailing space
is part of a text run's, and clipping to the drawn union would delete it and let a neighbour sit too close.
Nothing clamps here either, and for a reason worth noticing: **containment already guarantees every draw lies
inside `[0, width]`** (§3), so the one invariant the framework enforces on a box turns out to be precisely the
precondition the projection needs.

The other way out was widening core's float contract so a child may overhang its parent. Rejected — the clamp is
right for the overlay case it was written for, this is not that case, and there was no need to make the two argue
when the block's own box was the thing that was wrong. The ink box stays available through `TypesetBlock.placed()`
for anything that wants to align to it.

> **Nothing in core changes.** The module builds nodes through the public `Node` API, so it posts mutations like
> any widget and never writes `RetainedNode`. The model-writer guard stays green by construction rather than by
> discipline.

**Selection insurance.** Not built now, but kept possible for one field's cost: every `Run` carries an opaque
`sourceRef` the app supplies, and the layout guarantees leaf emission order matches reading order. Selection then
becomes purely additive later.

---

## 9. Module shape

```
vexelray-gui-typeset        →  vexelray-gui-core   (only)

  Box            the open SPI + the seven built-ins, plus Extent / Align / Anchor   [P0 ✓ P2 ✓]
  Slot           the six attach corners                                             [P0 ✓]
  Profile        face keys, ratios, spacing table, recipe constants, tone bounds     [P0 ✓]
  Recipes        built-in compositions + the math profile's atom helpers             [P0 ✓ P3 ✓]
  FaceKeys       key → family, weight, slope; supplied by the app                    [P0 ✓ P5 ✓]
  Placed         draw list + metrics; the closed alphabet Glyphs | Bar               [P0 ✓]
  Arrangement    the layout service a box drives                                     [P0 ✓ P2 ✓ P3 ✓]
  ToneMap        the solve — pure numbers, zero dependencies                         [P1 ✓]
  Typeset        the engine: walks the tree, implements Arrangement                  [P2 ✓]
  TypesetBlock   the component: Placed → a subtree of floating nodes               [P4 ✓]
```

Depends on `-core` alone — the projection needs `Gui`, `Node`, `Length` and `Color`, and nothing else. It sits
beside `-krono` and `-nfd` as a module the application edge opts into.

A `Layouts` file was planned here and is absent on purpose: P2 deleted it, and each built-in arranges itself
inline over exactly the public SPI an application would use. No framework helper that inspects box kinds exists,
which is what makes the seven look like something an application could have written.

`Extent`, `Align` and `Anchor` are nested in `Box` rather than given their own files: they are IR vocabulary, only
meaningful against a primitive, and nesting keeps that visible. `Slot` is separate because it is the more
prominent concept and it is what three former records collapsed into.

---

## 10. Phases

Ordered so the two gates that can invalidate the design come first, and both are cheap.

### P0 — Close the vocabulary ✓

Write the `Box`, `Slot`, `Profile`, `Recipes` and `FaceKeys` shapes, then express every target construct as a
composition.

**Gate:** all ten reference math constructs compose from the seven primitives. If one does not, that is the
finding, and it is resolved before anything else exists.

**Result: passed, no eighth built-in needed.** `VocabularyTest` (16 assertions) holds the line:

- **The framework has no privileged box kinds.** Every member of `Box` is asserted public and the interface
  asserted unsealed — were either false, only a class inside the module could be a box and the extension point
  would be decorative. This replaced counting subclasses, and it is the stronger claim: a count says the
  vocabulary did not grow, this says the SPI is sufficient to write a box kind with.
- **An application-defined box is a first-class citizen.** `Superimposed` lives in a *different package*, uses
  only public API, and does something no built-in can — draws a mark that is not a child, positioned from the
  nucleus's measured box (a negated relation). It composes into a `Row`, a recipe resizes it without knowing what
  it is, it carries a spacing class, and the generic walk sees its nucleus and not its mark.
- All ten constructs build, and every node in every one of them is one of the seven.
- The claimed collapses are asserted, not just described: `script` / `prescript` / `underOver` produce the same
  `Attach` differing only in occupied slots; `matrix` and `cases` produce the same `Grid` differing only in
  `columnAlign`, with identical gaps and anchor; a fraction bar and a radical vinculum are both `Rule` + `FILL`;
  a surd and a growable delimiter are both `Stretch` + `FILL`.
- `authoredRatiosCompoundWithoutClamping` pins the §4 claim concretely: an exponent's exponent comes out at
  `0.49` with nothing in the IR clamping it. That is the special case the previous implementation hand-wrote
  into its fraction layout, now absent by construction.
- Reading order is asserted end to end, including that a pre-script is read before its nucleus — the guarantee
  the future selection depends on.

One thing the recipes settled: an `Attach` with no satellites returns its nucleus rather than an empty wrapper,
so `script(base, null, null)` is `base`. A construct with nothing attached is not a construct.

### P1 — ToneMap, standalone ✓

Pure numbers, zero dependencies, fully testable before a tree exists.

**Gate:** degenerate cases — single run, zero range, identical siblings. `s ≤ 1` holds. Yield order under
infeasibility. The depth sweep matches the hand calculation.

**Result: passed, and it earned its position in the order.** `ToneMapTest`, 15 assertions, green — and it caught a
real defect in the shipped profile before any geometry existed to hide it (§4.2).

- **Every leaf clears the floor at every depth 0–12**, asserted as a sweep rather than a spot check. The measured
  minimum is 9.00px throughout, at every depth, including the ones where the ceiling has given way.
- **Ordering is never inverted or collapsed** — a larger authored ratio always renders larger, so relative size
  still means "what is nested in what" after compression. This is the property that makes the whole mechanism
  safe, and it holds for any non-negative slope.
- The yield order is asserted in both directions: past the crossover the slope sits *exactly* on the contrast
  floor, and the largest glyph exceeds the ceiling.
- The filter rule has its own test. A `1.05:1` step does not pin the slope, because a step already tighter than
  the contrast floor was never distinguishable and must not forbid compressing everything else — otherwise one
  near-unit ratio anywhere in a block forbids compression everywhere.
- `Stats.of` walks `children()`, so an application-defined box participates in the tone map with no special
  handling. The same property `VocabularyTest` asserts structurally, re-checked here in the solver.

One thing settled while building it: the map returns **pixels** (`px`), because a legibility floor is physical and
nothing else in the module is, with `relative` giving the same number as a multiple of `rootPx()` for a layout
working in em of the block root. Which of the two P2 lays out in is still open — both are exact, and one is a
division of the other.

### P2 — The engine ✓

Primitives to `Placed`, against `dev.vexelray.text.AtlasData` — which is already shaped identically to the
reference implementation's metrics API, so this is the least risky phase.

**Gate:** golden geometry over hand-built trees, run against the real shipped atlas rather than a fixture.

**Result: passed.** `GeometryTest`, 18 assertions, green against `primary.json` with no face bindings — which is
exactly how the module behaves on today's atlas, before P5.

*Since P5:* the engine measures through `TextFaces`, and `GeometryTest` runs on `TextFaces.standard()`. Its
`sans` face advances every code point of `primary.json` identically (vexelray-text `FontSetTest`), so the same 18
assertions hold unchanged.

Assertions are **relationships** wherever one exists: the bar centres on the axis, the numerator clears it by
`fractionGapAbove`, the vinculum runs to the end of its radicand, a grown delimiter covers its content and
straddles the axis evenly, row spacing equals two ORD/BIN table entries exactly. A relationship survives a
profile being retuned; a golden number does not. Exact goldens are kept only where nothing else captures the
intent — a lone run is exactly its atlas advance, an empty run occupies nothing.

**Containment is now asserted**, for every construct, every draw, both axes, measured with the same atlas the
engine laid it out from. That closes the design's weakest leg (§3).

#### Two real bugs the gate caught

**`Anchor.AXIS` conflated two meanings.** Centring the whole composite on the axis is what a matrix wants; a
fraction needs its *bar* on the axis, and the two agree only when the numerator and denominator happen to be the
same height. `a/b` was enough to separate them — the bar came out at −5.75px against an axis at −4.00px. Added
`Anchor.axisOn(int)`, and `Recipes.fraction` now anchors on the bar.

**A grown delimiter did not cover asymmetric content.** A row was offering `ascent + descent` as the cross
extent, but a grower centres on the axis and content rarely sits symmetrically about it, so a paren merely as
tall as its content poked out above and fell short below. A row now offers the axis-symmetric height —
`2 · max(ascent − axis, descent + axis)` — which is what actually covers it.

#### What the SPI was missing

P0 locked the SPI's *shape* — a box declares, a box arranges, the container drives — and that held. Its accessor
set did not: five things had to be added once real geometry needed them.

- `Arrangement.sizePx()` — any box that draws needs its own resolved size.
- `Arrangement.crossExtent()` and `layFilling(Box, double)` — how a container offers a grower its target, and how
  a grower hears about it.
- `Box.fillsCrossExtent()` — so a container knows which children to lay twice without inspecting their type.
- `Anchor.axisOn(int)`, and `Anchor.Children` (baseline *and* centre) in place of the baseline-only callback.

None of it changed the shape, and finding it in P2 rather than P4 is the ordering working. But "P0 locked the
SPI" was too strong a claim at the time, and it is worth recording as such.

### P3 — Recipes, the spacing table, and the style context ✓

Wire the built-in compositions and the pairwise adjacency table.

**Gate:** assert relationships rather than raw numbers wherever a relationship will do — bar centred on the axis,
numerator bottom clearing the bar by `gapNum`. Keep exact goldens for a few canonical trees as regression
tripwires.

**Result: passed, but the phase as scoped was already finished before it started.** `Recipes` covers all ten
reference constructs, all sixteen `Metrics` fields are consumed by a recipe or a box, `Row` reads
`spacing().gap(left, right)` and `GeometryTest.rowSpacingComesFromThePairwiseTable` asserts the table against the
real atlas. That is P2's doing, not a scheduling error: the engine could not be tested at all without the
compositions to test it on, so P2 pulled P3 forward wholesale. **The ordering claim in §10's preamble is worth
re-reading with that in mind** — putting the two invalidating gates first was right, but the boundary between an
engine and the compositions that exercise it was never real.

So the phase became what it should have been: the last unbuilt thing that changes geometry, §5's **style
context**. Neither cramped/uncramped nor display/inline existed anywhere in the module, and both had to be settled
before the projection freezes coordinates.

**The finding is that there is no context.** Display/inline is a choice of recipe; cramped is
`Arrangement.headroom()`, derived from the gaps a container already reserves. §5 is rewritten around it. Three
methods went onto the SPI — `headroom()`, `footroom()`, `layWithin` — and no state onto the walk.

What makes it more than a renaming: the two boxes TeX cramps come out of a rule that says nothing about
fractions or radicals, the mirror case TeX handles separately comes out of the same rule for free, and the whole
thing is checkable against measured geometry rather than against TeX's output. A boolean would have been correct
by fiat; this one can be wrong, and the tests are what say it is not.

**Six assertions added** (`GeometryTest`, 18 → 24), and the technique is worth keeping: each cramped construct is
compared against a `Row` holding the *identical subtree*. A fraction sizes both its parts at 1.00, so the two
trees declare the same ratio set and solve to the same tone map — which means the difference between them is the
room and nothing else. Without that pairing the comparison would have measured the tone map re-solving for a
deeper tree and called it a clamp.

The gate's second half was thin and is now real: `twoCanonicalTreesAreNailedDownDrawByDraw` pins `x²` and `a/b`
draw by draw, read out through `Placed.Sink` so even the tripwire goes through the closed interface a consumer
sees. Relationships are still the default — a relationship only catches what someone thought to relate, and this
is the backstop for a change that moves everything consistently.

### P4 — Projection and component ✓

The draw list becomes a subtree of floating nodes, rebuilt on content or basis change.

**Gate:** the container box exactly bounds the draw list; node counts are within budget; a headless snapshot
renders.

**Result: passed, with the gate's first clause rewritten because it was wrong.** `ProjectionTest`, 8 assertions,
green against a real headless `Gui` — no window, no Vulkan, the geometry read back off the retained tree rather
than taken on the projection's word.

The budget is one node per draw and nothing else: no wrappers, no spacers, no grouping boxes, every child a leaf.
`Gui.rootEmPx()` landed as the one-liner it was predicted to be (on `Seams` since 2026-11-16, [stability.md](stability.md)).

#### The container box is not the ink box

"Exactly bounds the draw list" assumed the container could be the ink, and it cannot — a text node's box is a
*line* box, so a glyph's box top sits above an ink-sized container and core clamps a floating child back inside.
Silently, since a clamp is a correction rather than an error. §8.1 has the full account; the shape of the answer
is that the two axes are bounded by different things: **vertically the union of the projected boxes, horizontally
the block's advance.**

Two things fell out that were better than the fix.

The vertical union is the right box on its own merits, clamp or no clamp: a block's height no longer changes when
its content gains or loses a descender, so `a/b` and `a/c` are the same height. And the horizontal bound needs no
clamp precisely because **containment already guarantees every draw lies inside `[0, width]`** — the one
invariant the framework enforces on a box turned out to be exactly the precondition the projection needs. That is
the containment rule paying for itself a second time, in a phase that had no reason to expect it.

The width is the block's *advance*, not the extent of its marks, and the two genuinely differ: `x²` reserves
`scriptGapAfter` past its exponent and draws nothing in it. Tightening to the drawn union would have deleted
that trailing advance and let a neighbour sit too close — a bug that would have looked like kerning.

#### What the tests pin

`densityIsAPureScaleAndZoomIsNot` is the §4.3 story end to end, and it is the assertion the whole `dp`-versus-`em`
question reduces to. Density never reaches the solve, so doubling it doubles every coordinate exactly; zoom is
inside the basis the map solves against, so doubling it re-solves against a floor that has not moved and a
compressed block does *not* simply double. `aFlatBlockScalesTheSameWayUnderBoth` is the control: with no nesting
there is no range to compress, the map is the identity, and the two agree. If they ever disagreed there, one of
them would be applied twice — which is exactly what emitting `em` would do.

The harness supplies a `TextMeasurer` that returns 9999 for everything, on purpose. The projection sets an
explicit size on every node, so nothing should ever consult it; if something starts to, the geometry assertions
fail loudly rather than the block quietly acquiring a dependency on the application's measurer agreeing with the
atlas.

### P5 — Atlas face ✓ (gate passed 2026-11-20)

**Planned as** one `<extraFont>` beside the mono face in `vexelray-text/pom.xml`, sharing the single atlas
image. **Superseded** by font families (docs/plans/font-families.md): the plugin now bakes whole families, one
atlas per face, and the GUI draws several atlases in one frame. There are two ways a math face can now arrive,
and neither touches this module:
- **An italic face.** Bake one into a family, and `FaceKeys.bind("mathItalic", "sans", 400, ITALIC)` draws
  variables in it.
- **A math family.** Bake one (Noto Sans Math, say) and name it in `FontSet.withFallback(...)`. Then U+1D44E and
  the rest of the Mathematical Alphanumeric block draw from it wherever the text font lacks them, and measure at
  its advances.

**Landed:**
- `FaceKeys` binds keys to family, weight and slope.
- `Typeset` takes `TextFaces` and resolves glyphs through the GUI's own chain.
- `TypesetBlock` projects family, weight and slope onto each text node.

**Gate: passed (2026-11-20), by the first route.** ~~**Gate, still open:** italic-math renders, which needs an italic
or math font baked; vexelray-text ships Regular only.~~ vexelray-text now ships Noto Sans Italic
([font-families.md](../plans/font-families.md) step 4), and binding `mathItalic` to `("sans", 400, ITALIC)` draws
variables in it. Measured: `ItalicMathTest`, where every letter of a variable advances at the italic face's own
advance and a run sets to a different width from upright. Drawn: the demo's Typeset chapter binds the key that way,
and its capture shows italic variables beside upright digits and operators. The second route, a math family for the
U+1D400 block, is still open as `vexelray/docs/math-face.md` and is a quality upgrade, not this gate.

The degradation path needs no probe any more. With no italic face, an italic request resolves to the
nearest face, regular, and variables pass through upright at regular's advances, measured and drawn alike.

### P6 — Demo panel ✓

Hand-built trees, a profile switcher, and a zoom control.

**Gate:** ~~the tone map's response to a changing pixel basis is the thing worth demonstrating — if the zoom
control shows jitter, the hysteresis policy was skipped.~~ **Rewritten (§4.3.1).** The slope does not depend on
the pixel basis, so a zoom control *cannot* show that kind of jitter and the gate could never have fired. What is
worth demonstrating is the axis that does move: a **depth control** that adds and removes nesting levels, showing
the block pinned at the ceiling through depths four to six while its interior redistributes, and then growing
once the contrast floor takes over. That is the mechanism, and it is invisible on a zoom slider.

Keep the zoom control anyway — not for the tone map, but for the projection. Every glyph is rebuilt on each zoom
commit, so a zoom drag is where node churn will show if it is going to.

**Done (2026-11-20)**, in `vexelray-gui-demo`'s `TypesetChapter`, checked by eye from ottermate captures:
- **Hand-built trees:** the four specimens (fenced fraction, continued fraction, cases, matrix), built from
  `Recipes` in the chapter; no parser.
- **Profile switcher:** a `Segment` over three records, `Math` (`Profile.math()`), `Narrow` (the same with a 20 px
  ceiling) and `Unmapped` (no window to fit), each made from the shipped one in a line, since a profile is data.
  A switch builds a new `Typeset` and new blocks; the four specimens are shallow enough that only the tower shows
  the difference.
- **Depth control:** a `Segment` of 1 to 9 over a superscript tower `a^{b^{c^…}}`, with a one-line readout from
  `Typeset.toneMapFor`: slope, root px, deepest level px, node count. Under `Math` at 100%, depth 3 is slope 1.000
  with the root lifted to 26.2 px so the deepest level meets the 9 px floor; depth 6 is slope 0.593, compressing,
  root pinned at the 32 px ceiling, deepest at 9 px. Under `Unmapped`, depth 9's deepest level is 1.0 px, which is
  what the map is for. The tower's holder has a fixed height, so a depth change never moves the readout or the
  controls below it.
- **Zoom:** Smaller, 100% and Larger call the window's `zoomOut`/`zoom(1)`/`zoomIn`; the blocks re-project on the
  zoom commit and the readout follows it. At 150% the slope is unchanged (§4.3.1). Node churn on a zoom drag is
  still unmeasured (docs/plans/todo.md §2).

---

**Done in P0:** `DispatchGuardTest` fails the build on any sealed type in `-typeset`, verified against a real
re-seal rather than only a synthesized one. Its scope list is `RULED = [GUI_TYPESET]`; `-core` still has three
sealed types predating the rule — `Length`, `Mutation`, `Edit`, dispatched from `Length` itself, `Reconciler`,
`Document` and `InputDispatcher` — and widening `RULED` to cover them is the conversion.s definition of done.

Every refactor this session surfaced in existing code — `Length`, `Mutation`, `Edit`, and one throwing default in
`GuiApp` — is written up in docs/plans/todo.md §1 with the shape of each conversion. `-core` is deliberately untouched.

The throwing-default half of the rule is not yet mechanised: detecting a `default:` arm that reaches an `athrow`
means walking switch targets in the bytecode, which is real work rather than an attribute read. Reviewed by hand
for now.

**Done in P0:** `-typeset` is in the modules the architecture guard inspects. Both guards now iterate
`Bytecode.INSPECTED` rather than an inline pair, so the next module is one constant away from being covered —
a guard that does not look at a module cannot fail for it.

## 11. Open items

Tracked in docs/plans/todo.md; repeated here only where a phase blocks on them.

- ~~Add a one-line `Gui.rootEmPx()` before P4.~~ **Done in P4**, and it stayed a one-liner. Not a `State` like
  `zoom()` and `dpi()`, because nothing can change it; if it ever becomes settable it becomes one, and a caller
  already subscribing to those two has somewhere obvious to add it.
- ~~Choose the hysteresis policy for `s` before P6.~~ **Closed: there is no policy, because the solve is already
  stable** (§4.3.1). Four properties, all tested. The one that reframed it: the slope does not depend on the pixel
  basis, so zoom cannot make it shimmer.
- Atlas budget: a math face is now a family of its own, with its own atlas, so it no longer competes for room in
  the primary one. The build prints every face's texture size and the total, and `msdf.fontBudgetMegabytes` can
  hold a ceiling. A family's `<charset>` narrows it to italic and bold-italic if the whole U+1D400 block costs too
  much; skip fraktur, script and double-struck first.
- The projection rebuilds every node on each basis change. The tone map is stable; this is not yet measured, and
  it is the live-behaviour cost that replaced hysteresis as the thing to watch (docs/plans/todo.md §2).
- No reference front-end ships. Test input is hand-built IR trees, which prove the primitives rather than a
  format — and leave the format question entirely open.
