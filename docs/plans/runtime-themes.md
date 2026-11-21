# Runtime themes: a theme is part of the ubershader

**Status: done 2026-11-20.** R0 and R1 landed 2026-10-19 (measurements and node paints); R2–R6 on 2026-11-20:
the paint table, every stale site gone, a theme's code lowered on a worker and swapped in with a cross-fade, and
the gate empty for a values swap and a code swap alike. Open, for the author: whose code wins with several trees or
under a scope, and a precompiled path for themes' compositions (R4). §0 records what changed under this plan
between its writing and R2. The measurement that makes this checkable is a capture diff:
build a tree in `Theme.DARK`, swap to `Theme.LIGHT`, settle and capture;
build it fresh in `Theme.LIGHT` and capture; diff the two. The plan is done when that diff is empty, and stays empty
under a guard. Today it is not: **1539 stale pixels** in `RethemeCaptureTest` (harness), all from §5 sites — tabs
indicator 238, slider ticks 170, text spans 1131; the R1 control panel and the button swap clean. The test asserts
1539 as a ceiling that may only go down. *(2026-11-20: 0 in every region, values-only; the ceiling is 0. R6 adds the
swap between two themes whose code differs.)*

A theme whose composition differs costs, on this machine, **~0.1 s to lower** (first lowering in the process; ~10 ms
once warm) and **~0.5 s to build its pipeline** on the main thread (core set alone: ~0.17 s). §3 R0 has the detail.

The decision this plan rests on, from the owner: **a theme can change anything about the ubershader.** Not a table of
colours the shader reads, but a contribution to the composition, the way an effect is. A swap is therefore allowed to
take seconds, as long as the UX says so. Everything below follows from taking that literally, and from the rule the
engine already lives by (`SdfRaymarchTechnique`): **a value is a write, a shape is a new pipeline.**

---

## 0. Drift: what changed under this plan before R2 (recorded 2026-11-20)

Three things landed between R1 and R2 that this plan did not foresee. Each moves a phase; the phases are kept as
written, with what moved said where it applies.

- **Composite values already carry names (2026-11-12, `7fb04de0`).** `vexelray-gui-draw` gained `Ink`, which `Paint`
  now is, so a picture's marks, a span's colours, an icon's tint, a cue and a drop indicator take a `Role` beside a
  `Color`, resolved by `TreeRenderer.resolve` every frame in the tree's theme and faded on `PaintMotion.Channel.THEME`.
  That is R3's API, done on the CPU route R1 took, before R2's table existed. What it moved: R0's tabs indicator and
  slider ticks swap clean (0 and 0, down from 238 and 170). The remaining 1131 are the gate's own spans, which it
  still writes as `theme.color(...)` "as the demo's text chapter does" — and the chapter has since moved to roles.
  R2 then changes the *route*, not the API: a named ink reaches the canvas as a slot (R2 below).
- **Shape, density and type are theme tokens (2026-11-16, `c6715488`, [theming.md](../reference/theming.md)).** A
  theme now decides corner radii, outline widths, padding, row heights and text sizes, as `Token` lengths resolved by
  the layout in the theme in force. These are values, but not colours: they are resolved where a node is laid out, and
  a swap re-lays the tree (`Reconciler.retheme` marks it). They belong with §4 (a CPU decision), not in the paint
  table: a length moves geometry, which the CPU decides before a vertex exists. Nothing here changes for them.
- **A theme can be put on part of a tree (same commit, `Node.theme(UnaryOperator<Theme>)`).** Two consequences:
  the paint table cannot hold one colour per paint, since one paint is two colours in a window with a light panel in a
  dark tree, so R2 keys a slot by paint *and theme*; and a theme's code (R4) cannot be per subtree, since a window has
  one pipeline and a device one canvas shader. R4 records that as a question for the author.

## 1. What a theme decides, in two layers

- **Values**: what colour a role is, in a state; whether a surface is lit. Today's `Theme` (a `Palette`, a
  `Shading`, a `Relief`, two flags) is all values. A swap between two themes that differ only in values is a write to
  a table and costs one frame.
- **Code**: how a surface is lit, what a hover does to a fill per pixel, a texture under the page, a painter no other
  theme has. A theme contributes shadelets to the composition. A swap between two themes whose contributions differ
  is a new manifest, a new SPIR-V, a new pipeline, and that is the swap that takes seconds.

One API serves both. `Gui.theme(t)` says what is wanted. The framework works out which layer changed: a values-only
swap lands in the next frame, and a code swap lands when its pipeline does. The caller never has to know which kind
of theme it handed over.

## 2. R1 — node paints (landed)

A node holds a `Paint` (`Role`, `Role.at(state)`, `.alpha`, `.mix`, `Paint.of(Color)` for colours no theme decides)
and a `Finish` (`Finish.LIT`, `Finish.LETTERPRESS`). The renderer resolves them against the tree's theme every frame.
`Gui.theme(t)` posts `Mutation.Retheme`, applied with the frame's other edits. `Reconciler.retheme` reports every
colour the swap changes to the `PaintMotion` (including text in the theme's ink that never stated a colour), so
`Fades` cross-fades the whole tree. `Gui.drawnTheme()` is the renderer's theme, so a swap is drawn in the frame its
fades start. `RethemeTest` in core pins this. `RethemeGuardTest` fails the build on any framework call to
`Node.background(Color)`, `textColor(Color)`, `border(Length, Color)`, `Theme.lit()`, `Theme.letterpress()`, or
`Paint.of(theme.color(..))`. About thirty widget, keymap, automation, typeset and demo classes were converted to pass
it.

R1 resolves on the CPU, per node, per frame. R2 moves the same resolution behind an id, so composite values can
carry it.

## 3. The phases

### R0 — measure

- The capture diff above, as a harness test that fails today, with its pixel count written into this file's first
  screen.
- The two numbers no document has: lowering the canvas composition in-process (`CoreToSpirv`, on a worker), and
  `vkCreateGraphicsPipelines` for it on the main thread. The only measured pipeline is a surface-compiled SDF shader
  at five seconds, which is not this one. These numbers decide how much UX §4 has to cover.

**Landed 2026-10-19.**

*The gate.* `vexelray-gui-harness/.../RethemeCaptureTest` builds one tree of the §5 widgets that
`vexelray-gui-widget` can build without input — `Tabs` with an indicator, a `Slider` on an 8-interval lattice, a
read-only `TextField` with a background and a foreground `Span` resolved from the theme as the demo's text chapter does,
a `Button` — plus a panel of R1 node paints as the control, in a 640×360 harness window. It diffs swapped against
born-light at tolerance 2 and attributes the diff to each widget's laid-out rect. It writes `swapped.png`,
`born-light.png` and `diff.png` to `vexelray-gui-harness/target/retheme/`. Today, identical on every run:

| Region | Stale pixels |
| --- | --- |
| panel (R1 node paints, the control) | 0 |
| `Tabs` indicator (`Picture.Fill`) | 238 |
| `Slider` tick sketch | 170 |
| `TextField` spans (background wash + accent) | 1131 |
| `Button` | 0 |
| elsewhere | 0 |
| **total** (max channel delta 163) | **1539** |

The test is a ratchet rather than `@Disabled`: it asserts the control panel is clean and the total is at most 1539, so it
keeps measuring, fails on a new early-resolution site, and its `CEILING` drops with each R3 site until it is zero (R6).
It is not the whole demo: the harness cannot depend on the demo module. `IconView`, `TitleBar`, `Board`, the drop
indicators, the automation lamps, `FileIconView`, cues and `Popout` are §5 sites it does not yet draw; each R3 change
should add its widget to the tree as it moves it.

*The costs.* `vexelray-gui-harness/.../CanvasShaderCostTest`, opt-in (`-Dmeasure=true`). RTX 5070 Ti Laptop GPU,
NVIDIA driver, three processes, five runs each; "first" is the first lowering in the process, the one a swap pays,
because an application with a precompiled shader has never run the lowerer.

| Step | Core + `Effects.ALL` (the demo's) | Core set alone |
| --- | --- | --- |
| compose + `CoreToSpirv`, first in process | 106–161 ms | — |
| compose + `CoreToSpirv`, warm (median) | ~10 ms | ~4 ms |
| `GraphicsPipeline` (shader modules, layout, `vkCreateGraphicsPipelines`), SPIR-V new to the driver (median) | **~490 ms** (first 500–740) | ~170 ms |
| the same, SPIR-V the driver has seen | ~1.3 ms | ~1 ms |

Each pipeline build is given SPIR-V with a nonce in an `OpModuleProcessed`, so the driver's shader cache cannot answer
for it; without that, a rebuild of a known shader costs about a millisecond. So:

- **Lowering is not the cost.** 0.1–0.16 s cold, on a worker, where it stalls nothing.
- **The pipeline is, and it is on the main thread.** Half a second for the demo's composition, a stall of every
  window, scaling with the effects composed in (×3 over the core set). R5's pending state and cross-fade have to cover
  about 0.5–0.75 s on a fast GPU — and more on a slow one.
- **A theme seen before is nearly free** once the driver has its SPIR-V: R4's structural `ShaderCache` hit plus the
  driver's cache makes a return swap ~1 ms of pipeline. A `VkPipelineCache` the framework keeps would make that true
  across drivers rather than by NVIDIA's courtesy.

### R2 — paints as ids: the paint table

Composite values (marks, icon tints, effect styles, spans) cannot hold a `Paint`. `vexelray-gui-draw` and
`vexelray-canvas` know nothing of themes, and must not. They can hold an **index**.

- `vexelray-canvas` gains a colour that is either literal RGBA or a **slot**: an index into a paint region of the
  shadelet tables buffer (set 2, binding 0), beside the look and style tables. Painters read every colour through one
  generated `paint(...)` accessor, so whether a colour is a literal or a slot is invisible to a shadelet, as whether a
  style field is shared or per instance already is. The encoding (a flag bit in the vertex colour, or a record field)
  is settled by building it.
- Core interns each distinct `Paint` it is asked to draw into a slot (`Paint` equality is already by value) and
  resolves every live slot against the drawn theme into the region: on a swap, and when a slot is first used. A
  values-only theme swap is one write of `4 × slots` floats and zero new looks.
- `Role` stays open. A role an application writes at runtime is interned like any other paint. Nothing is registered
  and no shader changes, because the role is resolved on the CPU, in Java, as today.
- A fade between two themes is a per-instance `t` between two slots, which `shadelets.md` already anticipated ("a
  colour animating between two themes").

**Landed 2026-11-20.** In vexelray (`d46e22d`) and here.

- *The encoding* is in the colour: `Color.slot(now, before, t, alpha)` is four floats — red `-8 - now`, green
  `before`, blue `t`, alpha a multiplier on the slot's own. So every type that carries a `Color` carries a slot with
  no new type: a vertex, a style field, a mark. Alpha stays a multiplier so the CPU's one operation on a colour it was
  handed, `withAlpha(c, c.a() * k)`, still thins it; `Color.lerp` of a slot returns the nearer end rather than mixing
  indices.
- *The region* is not a fixed range: a slot is four floats among the looks (`LookTable.paint`, `paint(slot, c)`,
  `release`), handed out and reused there, so every host that uploads the look table uploads the slots with it, and
  none changed.
- *The accessor* is `Composition.PAINT`, `vec4 paint(vec4)`, generated once into every composed shader. The vertex
  colour is read through it once at the top of the fragment, and `StyleView.paint(name)` reads a style's colour field
  through it; the core painters, the effects (`outline`, `glow`, `ring`, `ripple`, the gradients) and `Condense` read
  theirs that way. A settled slot is read with no arithmetic, so it draws to the bit what its literal drew:
  `LookGateTest` passes at tolerance zero with every picture mark and span in a role drawn from slots.
  `Composition.CODE_REVISION` joins the manifest hash, so SPIR-V a jar lowered before this is not loaded for it.
- *The interning* is `PaintSlots` (core, `app`), one per look table: a slot per **(paint, theme)**, not per paint
  rewritten on a swap — the drift in §0 (a scoped subtree, or two windows, draw one paint in two themes at once). A
  values-only swap therefore draws in the new theme's slots, written as each is first drawn: one write of four floats
  per paint in use, as the plan asked, but into new slots rather than over the old. A slot is resolved once a frame
  (a hundred spans in one role cost one `paint.in(theme)`, where the CPU route paid a hundred), written only when its
  colour changed, and given back after `PaintSlots.IDLE_FRAMES` frames undrawn.
- *What reaches it*: `TreeRenderer.resolve`, which a picture's sink and a span ask. An image field's and an SDG's
  tint stay on the CPU (`resolveColour`), because a node's `PaintMotion` mixes them as colours on their way; they
  were already per frame. Mid-fade, a slot pair mixes linearly premultiplied where `Paint.blend` mixed in Oklab, so a
  mark and a node fill take slightly different paths through the middle of a swap's fade and land in the same place.
- *Unchanged*: the gate. R2 is a route, not a fix; `RethemeCaptureTest` reads 1131, all of it the gate's own spans
  (§0). `PaintSlotsTest` (core) and vexelray's `PaintSlotTest` pin the slot, the encoding and the reuse.

### R3 — composite values carry slots

- `Picture` marks (`Fill`, `Outline`, `Line`, `Text`) take the canvas's slot-or-literal colour. Core hands a picture
  a slot by asking for `paint.slot()`-shaped values through a small seam, so a widget writes `Role.LINE` into a sketch
  as it writes it into a node. `SvgSink` resolves slots through a resolver passed in (the theme it is exporting in),
  because a file has no table.
- `ImageField.tint` and colour fields in effect styles (`OutlineStyle.colour`, `GlowStyle`, …) become the same type.
  This also removes a leak: today every distinct outline colour appends a look that `LookTable` never evicts, so each
  theme swap would mint looks until `put` throws at 65,536 floats.
- `Span` foreground and background.
- `Cue` colours. A cue is short enough that a swap mid-cue may finish in the old colour. With slots it does not have
  to.

**Landed 2026-11-20**, most of it before R2 (§0). What was left, and what was done:

- *Marks, spans, tints, cues* took an `Ink` on 2026-11-12, resolved per frame on the CPU; since R2 a picture's marks
  and a span's colours reach the canvas as slots. Nothing of the type change above was needed: a slot *is* a `Color`
  (R2's encoding), so `Picture` marks, `ImageField.tint` and every effect style's colour field carry one as they are.
  `SvgSink` resolves an ink through the resolver it is given (`Paint.resolver(theme)`), as this phase asked.
- *Effect styles*: every colour field an effect reads is read through `paint` (R2), so a style may hold a slot. The
  one framework style built from the theme is `IconView`'s outline band; it rebuilds its look on `Seams.onTheme`, so
  it swaps clean, and a look per distinct band colour is what it mints — two for `DARK` and `LIGHT`, a cache hit on
  every return, not a leak per swap. A look holding a slot instead needs a slot the widget can name outside the
  renderer's frame (a paint the device keeps resolved in the tree's theme); that seam is not built.
- *The last stale sites*: the gate's own spans (1131 pixels), now written as roles as the text chapter's are; and the
  showcase's sketches that still resolved early — `Chart` (`Chart.of(w, h)`, no theme), `PlotChapter`,
  `ScrollChapter`'s hills — now write roles (`Role.DANGER.alpha(0.55f)` for the spill).
- *The gate*: `RethemeCaptureTest` reads **0** in every region, and its `CEILING` is 0. Checked by eye on
  `target/retheme/swapped.png`: the light tree, its wash and accent in the light theme's colours.

### R4 — a theme's code: contributions and a live recompose

- `Theme` gains its composition contribution: the shadelets it adds or replaces (a lit painter, a shading curve, a
  page texture). `Theme.DARK` and `Theme.LIGHT` contribute nothing beyond the core set, so they swap by R2 alone.
- `GuiApp` holds its `Composed` as a value that can change. A theme whose contribution changes the manifest is
  composed and lowered on a worker (`CoreToSpirv` is pure Java; `ShaderCache` keys it structurally, so returning to a
  theme seen before is a cache hit). The pipeline is built on the main thread, because Vulkan stays there. It is then
  swapped into each window's presenter between frames: the presenter's `final` pipeline becomes a field it replaces,
  and the offscreen capture pipeline follows.
- A new manifest renumbers shadelets, so the `LookTable` is rebuilt for it and every window re-uploads. Looks are
  keyed by value, so the rebuild is a replay, not a migration.
- The precompiled path stays first: an application that ships its themes names their compositions, the maven plugin
  lowers each into the jar, and a swap between shipped themes is a resource read plus a pipeline build. Lowering at
  runtime is the fallback for a theme the jar did not know, said once through `Diagnostics`, as a stale canvas shader
  already is.

**Landed 2026-11-20**, in vexelray (`d0e3474`, `WindowPresenter.pipeline(next)`) and here.

- *The contribution* is `ThemeCode` (core, `style`): a final class with value equality, like `Shape`, holding the
  shadelets a theme adds or replaces by name. `Theme.code()` is a default (`ThemeCode.NONE`, which `DARK` and `LIGHT`
  have), `Theme.code(c)` derives (`CodedTheme`, kept through every later `map`, `shape`, `focusRing`, … since
  `DerivedTheme` forwards it). `ThemeCode.over(composition)` puts a replacement in the replaced one's place, so its id
  — what every look names — is unchanged, and appends the rest; a replacement of another role is refused.
- *The gate*: `Seams.themeGate(ready)`, `heldTheme()`, `admitTheme()` (seams.md). The reconciler applies a swap only
  if the gate says its theme can be drawn; otherwise it holds it, and a later ask replaces the held one. `GuiApp`
  installs `ThemeCompositions.drawable` as every tree's gate: a theme whose code is the shader's in force passes (so
  a values-only swap is untouched), and any other starts its lowering and waits.
- *The lowering*: `ThemeCompositions` composes and lowers on one daemon thread (`CanvasShader.fragment`, pure Java),
  cancels or drops a lowering a later ask overtook, and keeps every lowered code by `ThemeCode`, so a return is a hit.
  Each pass of the loop (`stepThemes`) takes a finished lowering, waits the device idle, recomposes `DeviceImages`
  (new fragment, new `LookTable`, and so a new `PaintSlots`), and has every window build its pipeline from it on the
  main thread (`GuiWindow.recompose`: `presenter.pipeline(next)`, the capture's and the group passes' pipelines let go
  and built again when next asked for, the canvas pointed at the new table, `ShadeletTables` uploading a new table
  whole). Then it admits the held swap in every tree. A lowering that fails is said once and lets the swap in without
  its code.
- *A tree born in a coded theme* is drawn with its code from the first frame: `GuiApp.run` lowers it there, with
  nothing on screen yet to cover.
- *Found by building it*: a manifest names shadelets and layouts, not their code, so a theme replacing `nodeFill`
  with its own of the same style has the application's manifest — and `CanvasShader.fragment` loaded the
  application's pre-compiled SPIR-V under that name. A theme's shader is named by its manifest and its contribution
  (each shadelet's name and class). The same blind spot holds for any pre-compiled shader whose shadelet code changed
  without its layout; `Composition.CODE_REVISION` (R2) covers only the code the composition generates around them.
- *Proved* by `RethemeCaptureTest.aSwapToAThemeWithItsOwnCodeDrawsWhatATreeBornInItDraws`: `DARK` swapped to
  `LIGHT.code(ThemeCode.of(HALF_FILL))` (the node fill at half its alpha) diffs empty against a tree born in it, and
  that tree differs from plain `LIGHT` by thousands of pixels, so the code is what is on screen. Looked at:
  `target/retheme/code-swapped.png` shows every filled box, the page included, at half alpha over the clear colour.
  `ThemeCodeTest` (core) pins the composition, the derivations and the gate.
- **Not done: the precompiled path.** A theme's composition is always lowered at runtime and said once through
  `Diagnostics` as a stale canvas shader is; there is no way yet for an application to name its themes'
  compositions for the maven plugin. The name it would have to match is `ThemeCompositions.Themed.name()`.
- **Question for the author: whose code, with several trees.** The device has one canvas shader, so a theme's code
  is the whole application's. As built, the last swap that changed code wins for every window, and a scoped theme's
  (`Node.theme`) code is ignored — a subtree cannot have a pipeline of its own. Two windows asking for different
  code, or a scope with code, needs a rule: the union of every contribution in force (which works for additions and
  conflicts for replacements), the main window's alone, or code refused on a scope. Not decided here.

### R5 — the UX of a swap that takes time

- The swap is taken at once and shown as **pending**: the request is acknowledged where it was made (the toggle moves
  and says it is applying), and nothing else changes yet. A values-only swap never shows this state.
- When the pipeline lands, the window cross-fades from its last frame to its first frame in the new theme: the old
  frame is kept as an image and drawn over the new one, fading out, as one cue on the root. Values and code arrive
  together, so there is never a frame of new colours over old lighting.
- A swap requested while another is pending replaces it. Only the last one asked for is lowered to completion.
- Vulkan, the window and present stay on the main thread throughout. The wait is covered cosmetically, never by
  moving them.

**Landed 2026-11-20**, but for the control that says it.

- *Pending*: `Gui.themePending()` (EXPERIMENTAL; `GuiSizeGuardTest`'s cap raised from 84 to 85 for it, since the
  application that asked is who shows it and has no `Seams`): true while a swap whose code differs is held, or asked
  and not yet applied; never for a values-only swap. Nothing on screen changes while it is true (R4's gate).
- *The cross-fade*: before the recompose, each window keeps what is on its screen (`GuiWindow.holdLastFrame`: the
  presenter's own frame read back, or the tree drawn offscreen where it cannot), and draws it over its next frames at
  a falling alpha for `GuiWindow.FADE_NANOS` (300 ms), then lets its texture go (`DeviceImages.forget`, freed once no
  frame in flight samples it). The held swap is admitted in the same pass, so the first frame under the fading one is
  in the new shader *and* the new colours. Drawn by the window over its canvas rather than as a cue on the root
  (the plan's words): core cannot reach `Cue`, which is the widget module's, and the frame has to be drawn on top of
  every overlay a tree may have, which a node in the tree is not. Looked at: `target/retheme/code-swapped-mid.png`,
  captured 150 ms after the swap lands, shows the dark frame thinning over the light half-alpha one, its colours as
  they were (the read-back's encoding round-trips).
- *The last ask wins*: R4's (`ThemeCompositions` cancels or drops the lowering it overtook; the gate's held theme is
  replaced).
- **Not done: the acknowledgement where the swap was asked.** No control in this repo asks for a theme with code: the
  showcase has no theme toggle, and the framework's appearance control is `vexelray-framework`'s shell, outside this
  work. `themePending()` is what it reads; making it say "applying…" is that control's change.

### R6 — the guard and the gate

- `RethemeGuardTest` grows to the R3 surfaces: no framework class hands a theme-resolved `Color` to a mark, a tint,
  a style, a span or a cue.
- The capture-diff test from R0 passes, for a values-only swap and for a swap between two themes with different
  contributions. That is the done criterion.

**Landed 2026-11-20. The done criterion holds.**

- *The guard*: `RethemeGuardTest.noFrameworkClassHandsAThemeColourToACompositeValue`, through
  `ThemeSources.handedDownOutside`: no class in the inspected modules calls a `Color`-taking member of `Sketch`,
  `Span`, `ImageSdg`, `ImageField`, `Cue`, `DropIndicator` or an effect library's style record, unless it is the
  sink itself or the calling method takes a colour of its own (an overload handing on its caller's, as
  `Node.field(texture, side, spread, Color)` does). `PaletteGuardTest` already forbids minting a colour, so a colour
  that reaches one of those came out of a theme. Allowed: `ColorPicker` (its swatches). It found nothing beyond that
  overload, since R3 had moved the last site. A synthesized widget is reported for `Sketch.line(..., Color)` and not
  for `Sketch.line(..., Ink)`. *Not inspected*: `vexelray-gui-icons` and `vexelray-gui-file-icons` are not in
  `Bytecode.INSPECTED`, so `IconView`'s band (R3) is outside the guard as it is outside the other guards.
- *The gate*: `RethemeCaptureTest` passes both ways at tolerance 2 and ceiling 0 — values (`DARK` to `LIGHT`) and
  code (`DARK` to `LIGHT.code(ThemeCode.of(HALF_FILL))`), each diffed empty against a tree born in the target theme
  in every region, the code case also shown to differ from plain `LIGHT`.
- *What it does not cover*: the swap is within one window, in the harness (a hidden, background run on this
  machine's GPU); two windows, scoped code and a precompiled theme are R4's open items.

## 4. What stays a CPU decision

- **`Relief`** (elevation rungs) resolves to a `Length` when a widget writes it. `Theme.DARK` and `Theme.LIGHT`
  share `Relief.STANDARD`, so no stale pixel exists today. A theme with its own relief needs the same treatment as
  `Finish`: a node holds the rung, and the renderer resolves it.
- **`IconEffects`** (`Theme.icons()`) is read by `IconButton` when it repaints. The same applies.
- **The Vulkan clear colour** is read once at startup (`Demo.java`, `Color page = gui.theme().color(Role.PAGE)`). The
  root paints `PAGE` over all of it, so it shows only where nothing is drawn. It should follow `drawnTheme()` per
  frame.

## 5. What R1 left resolving early

Each of these is a region of R0's diff, and each moves with the phase named:

| Site | What | Phase |
| --- | --- | --- |
| `Tabs.java` (indicator, `Picture.Fill`) | the selected tab's underline | R3 |
| `Slider.java` (tick `Sketch`) | tick dots | R3 |
| `TitleBar.java` `Caption.paint` | caption-button glyph pictures, plate colours, a `Color.lerp` | R3 |
| `Board.java` (rim `Picture.Outline`) | the rim round a carried card | R3 |
| `ListView.java`, `TreeView.java` (`DropIndicator.of`) | drop ring and line; TreeView builds its default once | R3 |
| `AutomationButton.java` `lamps()` | the title-bar instrument's lamp pictures | R3 |
| `IconView.java` `paint()`, `look()` | icon tint and outline band | R3 |
| `FileIconView.java` `dark(theme)` | picks the dark or light icon family once | R3 (or a role per family) |
| `TextField.java` find highlight (`Span.background`) | search-match wash | R3 |
| `Button.java` ripple, demo Motion/Text/Undo cues | one-shot cue colours | R3 |
| `Popout.java` `away.theme(host.theme())` | a popped-out window copies the host's theme once | R1 follow-up: forward the host's swaps |
| demo `Chart.java`, `PlotChapter.java` | sketch colours | R3 |
| demo `TextChapter.java` spans | accent and line spans | R3 |

*2026-11-20:* every site above is gone. Most went with `7fb04de0` (roles for marks, spans, cues, drop
indicators, lamps and caption glyphs, 2026-11-12) and `fa343356` (`Popout` follows the host's swaps, 2026-11-13);
`IconView` and `FileIconView` work out their look and their icon family again on `Seams.onTheme`; and `Chart`,
`PlotChapter` (with `ScrollChapter`'s hills, which this table missed) moved to roles in R3.
