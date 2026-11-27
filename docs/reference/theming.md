# Theming: what a look decides

**Landed 2026-11-16** (look tokens and scoped themes, branch `look-tokens`). A `Theme` decides colour, depth, the
focus ring, icon effects — and since this document, **shape, density and type**: the corner radii and outline widths,
the padding and row heights, and the text sizes every widget in this repo is drawn with. Every one of those that
was a literal in a widget is now a read of the theme, or a named constant that says why it is not. A theme can be put
on a subtree, so a decision made for one part of a window stays in that part.

The rule this enforces was the ruling of 2026-11-16 in `vexelray-framework/docs/TODO.md` (*A look is colour; shape,
density and type are each widget's*), from VexelRay IDE's retheme to a design mockup (its `docs/framework-notes.md`,
FN-14 to FN-17 of the October retheme): every colour landed through the palette, and nothing else did.

---

## 1. What a theme holds

| Decision | Read as | Where it is resolved |
| --- | --- | --- |
| Colour | `Role`, `Paint` (`Role.ACCENT.at(state)`) | by the renderer, every frame |
| Lit, letterpress | `Finish` | by the renderer, every frame |
| Depth | `Relief` rungs (`theme.elevation(Relief.CONTROL)`) | when the widget asks; written as a length |
| Focus ring | `FocusRing` | by the renderer, for the focused node |
| Icon effects | `IconEffects` | when the icon is drawn |
| **Shape** | `Shape.SMALL`, `Shape.HAIRLINE`, … | **by the layout, where the node is laid out** |
| **Density** | `Density.MEDIUM`, `Density.ROW`, … | **by the layout** |
| **Type** | `Type.BODY`, `Type.BODY.times(0.875f)`, … | **by the layout** |
| Code | `ThemeCode` (`theme.code(ThemeCode.of(shadelet))`): shadelets added to or replacing the canvas shader's | by the device: lowered on a worker, built and swapped in before the swap lands ([runtime-themes.md](../plans/runtime-themes.md) R4) |

A theme that says nothing about shape, density or type has `Shape.STANDARD`, `Density.STANDARD` and `Type.STANDARD`
— `Theme`'s default methods — and those are the literals the widgets had, so it draws exactly what it drew.

```java
Theme square = Theme.DARK.shape(Shape.STANDARD.withSmall(Length.ZERO).withMedium(Length.ZERO).withLarge(Length.ZERO));
Theme compact = Theme.DARK.density(Density.STANDARD.withRow(Length.rem(1.5f)).withControl(Length.rem(1.75f)));
Theme large = Theme.DARK.type(Type.STANDARD.withBody(Length.rem(1.125f)));
gui.theme(square);   // at any time: the tree is laid out again in the new steps, and drawn in them
```

Each of the three is one more derivation in `DerivedTheme`, as a focus ring and a role mapping are, so they compose
in any order: `Theme.LIGHT.shape(s).map(Role.LINE, QUIET).density(d)` keeps all three.

**Classes, not records.** `Shape`, `Density` and `Type` are final classes with no public constructor: a theme starts
from `STANDARD` and changes the steps it means to with a wither per field (`withMedium`, `withRow`, `withBody`), and
they have value equality. That is what makes a step added later additive. A record's canonical constructor and its
deconstruction pattern name every component, so a field added after v1 — a heading size, a fourth radius — would
break every application that built or matched one, which is the reason `Span` (a record) is not additive either;
a theme written as `STANDARD.withX(...)` keeps compiling and gets the new step's default.

## 2. Tokens: a length the theme decides

A **token** (`dev.vexelray.gui.core.style.Token`) is a `Length` that stands for one step of the theme's shape,
density or type. A widget writes it where it wrote the literal; the layout reads the step out of the theme in force
where the node is laid out:

```java
gui.text("Save").corner(Shape.MEDIUM).border(Shape.HAIRLINE, Role.LINE).padding(Density.MEDIUM, Density.LARGE);
```

It is to a length what a role is to a colour: the node holds the name and the theme holds the answer. That is what
makes a swap reach a widget built before it, **including what a widget repaints on a state change** — a text field
rewriting its border on focus, a tree rewriting its check box on hover — because what is rewritten is the token, and
the token is resolved again at the next layout, in whatever theme is in force then.

How it gets there:

- `LayoutContext` carries the theme (`LayoutContext.theme()`). `Gui` builds the frame's context in the tree's drawn
  theme (`Metrics.measure(w, h, theme)`), and `FlexLayout` hands a subtree in a theme of its own a context in that
  theme (§5).
- `Token.resolve(ctx, basis)` is `read.apply(ctx.theme()).resolve(ctx, basis)`: the step the theme holds, resolved as
  it would have been written out. **It allocates nothing** (`LookTokensTest.resolvingATokenAllocatesNothing`
  measures 700,000 reads at under a kilobyte, which is the JIT and the bean, once: a read that allocated would
  allocate 700,000 times).
- A swap marks the tree for layout (`Reconciler.retheme`), once, so every token is read again. A swap that changes no
  step lays out to the same places.
- `Length.basisFree(ctx)` replaced `FlexLayout`'s `instanceof` list of fixed units, so a row declared
  `height(Density.ROW)` is a fixed height exactly as `height(rem(1.75f))` was — the question is asked of the length,
  and a token answers for its step.

### A fraction of a step

A size that is no step but belongs with one is a fraction of it: `Type.BODY.times(0.875f)` is a breadcrumb's text,
seven eighths of whatever the theme's body text is (`Length.Scaled`). Against a step whose value is one unit it is
**the literal to the bit**: `rem(1).times(k)` resolves to `k · (1 · remPx)`, which is `k · remPx`, which is what
`rem(k)` resolves to (`LookTokensTest.aFractionOfTheBodyIsTheLiteralItReplaced`, every fraction the widgets write,
at six zooms and six densities). That is why every text size in the widgets is either a step or a fraction of the
body, and why no radius or padding is written as a fraction of a step: none of those steps is one unit, so a fraction
of one would be within a rounding of the literal and not equal to it.

## 3. The steps, as built

These names are API. They came from what the widgets actually used, clustered: a step is a value two or more widgets
already shared, exactly.

### `Shape` — how rounded, how outlined

| Field | Default | What uses it |
| --- | --- | --- |
| `small` | `rem(0.3)` | `Select`'s strip and popup, `Segment`'s frame, `Property` swatch cards, `ColorPicker`'s history slots, `KeymapEditor`'s chips |
| `medium` | `rem(0.4)` | `Button`, `ListView` and `TreeView` rows (and the row a drag carries), `Tooltip`, `ColorPicker`'s preview, `MenuBar` targets |
| `large` | `rem(0.5)` | `TextField`, `TreeView`'s frame, `Tabs`' header shoulders and page, `Rail`'s bar and panel, `ContextMenu` rows, `ColorPicker`, dialog buttons (`Modals`) |
| `hairline` | `dp(1)` | every outline one device-independent pixel at any zoom: `Button`, `ContextMenu` panel and rows, `IconButton` badge, `Inspector` cards and badge, `ListView` lead row, `Property` cards, `Rail`, `Segment`, `Select`, `Toggle`'s track, `Board`'s pad, `MenuBar` targets |
| `stroke` | `rem(0.1)` | every outline that grows with its text: `TextField`, `TreeView`'s frame and check boxes, dialog buttons, `ColorPicker`, `KeymapEditor`'s chips |

### `Density` — how much room

| Field | Default | What uses it |
| --- | --- | --- |
| `small` | `rem(0.2)` | `Select`'s top and bottom, `MenuBar`'s edge, `Inspector` rows and badge, `Property` swatch cards, `KeymapEditor` rows |
| `medium` | `rem(0.35)` | `Button`'s and `Breadcrumb`'s top and bottom, `Rail`'s panel edge |
| `large` | `rem(0.5)` | a label's sides: `Select` and its rows, `Breadcrumb`, `Inspector` badge, `TitleBar` labels, `MenuBar` targets, `KeymapEditor` chips; `ColorPicker`'s edge |
| `inset` | `dp(6)` | chrome that holds its size under zoom: `ContextMenu`'s edge (and the submenu placement that follows it), its rows' and headings' top and bottom, `Tabs` headers' top and bottom, `Popout`'s header sides |
| `rowInset` | `rem(0.625)` | a row's sides: `ListView` and `TreeView` rows |
| `row` | `rem(1.75)` | a `TreeView` row's height and a `MenuBar` target's, and the arithmetic of its open/close animation, which now counts rows rather than ems |
| `control` | `rem(2)` | a one-line control's height: dialog buttons (`Modals.BUTTON_H`), the title bar's floor (`TitleBar.BAR_H`) |

### `Type` — how large

| Field | Default | What uses it |
| --- | --- | --- |
| `small` | `rem(0.75)` | `StatusBar`, `ContextMenu` headings, `KeymapEditor`'s status |
| `body` | `rem(1)` | `ContextMenu` items, `Select`, `Tabs` headers, `TreeView` rows, the dialogs' message |

And every other text size a widget sets, as a fraction of `body`: `Button` 0.8125 and its badge 0.6875,
`Breadcrumb` 0.875, `FindBar` 0.85, `IconButton`'s badge 0.6875, `Inspector` 0.72 / 0.66 / 0.6 / 0.78 / 0.58,
`ListView` and `TreeView` carried rows 0.9375, the dialogs' buttons 0.95, `Popout`'s title 0.8, `Rail` 0.62 and 0.6,
`Segment` 0.62, `MenuBar` 0.9375, `TitleBar` 0.85, `Tooltip` 0.9375, `KeymapEditor` 0.8125.

There is no heading or display size: no widget sets one, so neither had a size to reproduce, and inventing one would
be a decision with nothing behind it. An application's own headings are its own; if two applications turn out to
want the same one, that is the evidence for a field — and adding it then is additive, since `Type` is a class with
withers rather than a record, so nothing is lost by waiting for the evidence.

## 4. What stays a literal, and why

The ruling's rule: where a widget's value fits no step it stays the widget's own, **named, and said why**, rather than
being bent onto a step (which would have moved its pixels). Each is a `private static final` in the widget with a
comment; this is the list.

| Widget | Constant | Value | Why it is not a step |
| --- | --- | --- | --- |
| `Button` | `PAD_X` | `rem(0.8)` | a button's sides, wider than any padding step |
| `Button` | `BADGE_PAD_Y`, `BADGE_PAD_X`, `BADGE_ROUND` | `rem(0.1)`, `rem(0.45)`, `rem(0.6)` | the count badge: a pill (radius half its height — geometry) padded tighter than any step |
| `ContextMenu` | `PANEL_CORNER` | `rem(0.75)` | a floating panel's corner, rounder than any step; the only one |
| `ContextMenu` | `ROW_PAD_X`, `HEADING_PAD_X` | `dp(10)`, `dp(11)` | a row's and a heading's sides (the heading optically aligned) |
| `ContextMenu` | `RADIO_DOT_CORNER` | `rem(0.2)` | half the dot: a circle |
| `FindBar` | `PAD` | `dp(3)` | tight, so the bar covers as little of the first line as it can |
| `IconButton`, `Rail` | `TILE_CORNER` | `rem(0.35)` | an icon tile's corner, between `small` and `medium` |
| `IconButton` | badge corner | `rem(0.8)` | a pill |
| `Inspector` | `BODY_PAD_Y/X`, `SECTION_PAD_Y`, `CARD_HEAD_PAD_Y/X`, `CARD_CORNER` | 0.4, 0.6, 0.45, 0.3, 0.4, 0.35 rem | the panel's own spacing |
| `Modals` | `BUTTON_PAD`, body padding and gap | `rem(1.125)`, `dp(18)`, `dp(16)` | the dialogs' own; their width estimate is arithmetic on the same numbers |
| `Progress` | `ROUND` | half the thickness | a pill |
| `Property` | `STRIP_CORNER` | `rem(0.2)` | a colour strip inside its card |
| `Rail` | `HEAD_PAD_Y/X` | `rem(0.4)`, `rem(0.55)` | the panel head's air |
| `Segment` | `SEAM`, `CELL_PAD_Y/X`, `CELL_CORNER` | `dp(1)`, 0.18, 0.36, 0.2 rem | the ground showing between cells is a gap, not an outline; cells tighter than any step |
| `Slider` | `ROUND`, the thumb's `textSize(rem(1))` | half the thickness | a pill and a disc; the thumb's em is pinned to the rem so its translate has a unit, not a text size |
| `StatusBar` | `SIDES` | `rem(1.25)` | clears a window's rounded corners |
| `Tabs` | `HEADER_HEIGHT`, `HEADER_PAD_X` | `rem(2.25)`, `dp(14)` | the bar's own |
| `TitleBar` | `LABEL_H`, `LABEL_CORNER`, `LEADING_PAD`, `PLATE_CORNER`, caption metrics | 1.5, 0.3125, 0.25 rem; `dp(5)`; `dp(46)`×`dp(32)` | the bar's own; the caption buttons are the platform's metric |
| `Toggle` | `KNOB_INSET`, knob and track corners | `rem(0.1)`; half each box | a circle and a pill |
| `Toasts` | `MARGIN` | `dp(16)` | the stack's room from the window's edges: chrome that holds under zoom, wider than any step |
| `Tooltip` | `EDGE`, `PAD_Y`, `PAD_X` | `rem(0.08)`, `dp(4)`, `dp(10)` | finer and tighter than the steps |
| `TreeView` | `ROW_INSET`, `FRAME_PAD`, `CHECK_CORNER` | `dp(4)`, `dp(4)`, `rem(0.2)` | the tree's own geometry |
| `ChordView` | every size | multiples of the key's side | a key cap is a drawing: its proportions are geometry |
| `KeymapEditor` | `EDGE`, `ROW_PAD_X`, `CHIP_PAD_Y` | 0.75, 0.3, 0.15 rem | the editor's own |

Gaps (`.gap(...)`), icon sizes and fixed widths are outside the ruling (radius, border width, padding, row height, text
size) and are untouched. `ListView` and `Table` take their row height from the application (`rowRem`), so they have no
literal to replace; `Select`'s popup rows (`rem(1.6)`) are no step.

### Inner corners are derived, not a step

**Ruled 2026-11-16:** a corner inside another is the outer radius less the inset between them, floored at zero
(`Length.less`: `Shape.LARGE.less(inset)`), rather than a fourth step. Reason: a concentric corner is a relation,
not a value — the two curves run parallel only while the inner one follows the outer — so a square theme squares
it too, with nothing to configure.

Applied where it reproduces today's pixels exactly, which is the one truly concentric site: **`TextField`'s find
bar**, `FIND_CORNER = Shape.LARGE.less(FIND_INSET)`, 0.5rem less 0.25rem, which is 0.25rem to the bit at every
zoom and density (halves and quarters of a float are exact, and so is their difference;
`LookTokensTest.anInnerCornerIsTheOuterLessTheInset`).

The three `rem(0.2)` corners that looked like inner corners are not concentric, so derivation would move them, and
they stay named constants:

| Site | Outer corner, inset between | Derived at 100% | Drawn today |
| --- | --- | --- | --- |
| `Segment` cells | frame `Shape.small` 0.3rem; hairline + 1dp seam = 2dp | 2.8px | 3.2px |
| `Property` swatch strips | card `Shape.small` 0.3rem; hairline + `Density.small` = 1dp + 0.2rem | 0.6px | 3.2px |
| `TreeView` check boxes | none: the box is centred in its row, not inside a corner | — | 3.2px |

Each was chosen by eye rather than as a parallel curve. Making them follow a theme means first deciding they should
be concentric (which moves them), and that is a design change, not a token.

The other near-cluster, **`rem(0.35)`** (`IconButton`, `Rail`'s two tiles, `Inspector` cards — four sites), stays a
named constant (`TILE_CORNER`, `CARD_CORNER`): it is a value, not a relation, and between `small` and `medium`. A
square theme leaves those rounded; a fourth radius is the decision if a design wants them to follow, and adding it
is additive.

## 5. A theme on part of a tree

```java
cards.theme(t -> t.map(Role.LINE, QUIET));   // the cards' edges are quiet; a dialog's are not
sidebar.theme(t -> Theme.LIGHT);             // a light panel in a dark window
```

`Node.theme(UnaryOperator<Theme>)` (`PropKey.THEME`) puts a node and its subtree in the theme the operator makes of
the one around it. It is the fix for FN-14's other half: a role override was global, so a quiet `LINE` for the IDE's
cards quietened its dialogs too.

**Derived, not fixed.** The scope is applied to the theme around it, so a swap of the tree's theme reaches the
subtree, still with its own decision on top, and scopes nest — each applied to what the one above it made. Null puts
the subtree back.

**Resolved where a prop is resolved.** Everything that resolves a paint or a token resolves it in the node's theme:

- **Layout.** `FlexLayout.inner(n, ctx)` is the context `n`'s children are laid out in: `ctx` itself for a node with
  no scope, else `ctx.withTheme(n.themeIn(ctx.theme()))`, cached on the node (`RetainedNode.innerCtx`) and rebuilt only
  when the root or the theme changes. `own(n, ctx)` resolves the node's own lengths in it.
- **Drawing.** `TreeRenderer` carries the theme down its walk: entering a scoped node switches `theme` (and `before`,
  the theme a swap fades from) and the furniture — the colours it paints that no node declares: scrollbars, the
  selection wash, the ink of undeclared text, a lifted node's plate — and leaving puts them back. A node drawn out of
  order (an unclipped lift) is dressed in the theme around it first.
- **Fades.** `Reconciler` reports a colour write in the node's theme, a swap per node in each node's before and
  after, and a scope put on or changed as the colours it changes in the subtree — so a window that fades its colours
  fades a part of it that changes look.

**What it costs.** Nothing for a tree without a scope beyond one map lookup per node in the layout and the walk
(`RetainedNode.scopesTheme`). With scopes, the derived theme is kept on the node per enclosing theme — two slots,
for the theme drawn and the one before it while a swap fades — so asking for it again allocates nothing
(`ThemeScopeTest.findingTheThemeInForceAllocatesNothing`, 200,000 asks on a three-deep nesting, under a kilobyte all
told); the layout's scoped context is kept on the node the same way, made once per derivation; and the renderer's
furniture is kept per theme, in a weak map the renderer owns (a renderer may not write the model,
`ModelWriterGuardTest`), made the first frame a theme is drawn in. That cache also took the tree's own furniture off
the frame path: the renderer used to resolve its ten chrome colours every frame. The operator runs once per theme it
is applied to, never per frame.

**What it does not reach.** A value a widget worked out from `gui.theme()` when it was built — a `Relief` rung written
as a length, a `ColorPicker` swatch's chrome — is the tree's, as it was before scopes; those are the early-resolved
values `RethemeGuardTest` and `ReliefGuardTest` already name. `Select` and `ContextMenu` compute a popup's placement
in pixels from the tree's theme, not the scope's.

## 6. Text in the standard set: math and arrows

The standard `FontSet` (`TextFaces.standard()`, and what the framework gives an application that provides none) is
`sans` with `mono` as its fallback. Noto Sans maps one code point of the math-operator block (U+2200–22FF) and none
of the arrows (U+2190–21FF); Noto Sans Mono maps 104 and 23. Fallback is per code point (`FontSet.chain`), so `≤`,
`≥`, `≠`, `∞`, `→`, `←` and `⇒` in a sans label are drawn from the mono face rather than as the missing-glyph box —
`calculator-vexel-demo`'s FN-3 (`≤` spelled `<=`) no longer needs its workaround. `MathGlyphsDrawTest` in the
harness captures them.

What neither face has comes from three symbol families vexelray-text ships for the purpose (2026-11-27), named
after `mono` in that order: `symbols2` (Noto Sans Symbols 2: Dingbats such as the check marks and `❯`, Misc
Symbols such as `⚠`, all of Braille, the media keys `⏵ ⏸ ⏺`), `symbols` (Noto Sans Symbols: more of Misc Technical,
such as `⎿`) and `math` (Noto Sans Math: the rest of the arrows and operators, `⌫`'s neighbours, Letterlike,
Mathematical Alphanumerics). So the standard chain for `sans` is sans → mono → symbols2 → symbols → math, and for
`mono` mono → sans → symbols2 → symbols → math; only a code point none of the five maps draws the box. That closes
the ruling's "math and arrow ranges" and MainFrame's FN-33 (Claude Code's bullets, spinners, prompt and mode line).

The symbol faces are proportional. A terminal cell that draws one centres it in the cell's advance rather than
starting it at the cell's left edge; a label simply gives it the symbol face's own advance.

## 7. The gate

`vexelray-gui-harness`'s `LookGateTest` draws every widget in fourteen scenes — at rest, focused, hovered, open —
in the dark and light themes, headless at density 1, and compares each picture with a baseline at tolerance zero,
and each laid-out tree written as numbers (every node's box, border, corners, text size and insets) line for line.
The baselines under `src/test/resources/look-gate` were recorded from the commit before the tokens; the tokens pass
it with no pixel and no number moved. A step changed by 0.05rem fails fourteen of the thirty-two cases. Beside
it, every chapter of the showcase (`mvn -pl vexelray-gui-demo -am compile exec:exec -Ddemo.args="--capture <png> <n>"`,
nineteen of them) was captured before and after and compared with `CaptureDiff` at tolerance zero: all nineteen the
same.

```bash
mvn test -pl vexelray-gui-harness -am -Dtest=LookGateTest -Dsurefire.failIfNoSpecifiedTests=false
mvn test -pl vexelray-gui-harness -am -Dtest=LookGateTest -Dsurefire.failIfNoSpecifiedTests=false -Dlook.gate.record=true
```

Re-record only from a commit whose pictures are the ones to keep. The pictures are this machine's GPU's; the numbers
are not, so on a device that rasterizes differently the numbers still gate.
