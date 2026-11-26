# The documents

Three kinds of document live here, and the folder they are in is the claim they make:

- **`reference/`** — how the framework works, as built. If one of these describes something that is not
  there, that is a defect in the document.
- **`guides/`** — how to *use* a thing, written for someone who has not read the design.
- **`plans/`** — work that is decided but not done. A plan says so in its own first screen, with the
  measurement that makes the claim checkable.

[README.md](../README.md) at the repo root is the tour and the fastest way in.
[CLAUDE.md](../CLAUDE.md) is the map of the sibling checkouts this repo sits on top of.

## Section numbers are an API

Javadoc throughout the source cites these documents **by section** — `docs/reference/automation.md §3`,
`docs/reference/layout-read-model.md §2.1` — 128 times, across 45 distinct sections. So renumbering a section
silently breaks references that no build will catch. Add sections; do not renumber them, and do not fuse two
documents that are cited this way. See [plans/reference-rewrite.md](plans/reference-rewrite.md).

---

## reference/

### The spine

| | |
| --- | --- |
| [architecture.md](reference/architecture.md) | The full design: the one rule, the substrate contracts, the retained model, threading, layout, dispatch, the frame loop, and the twenty-three modules. Start here after the root README |
| [stability.md](reference/stability.md) | **Landed.** What an application may hold on to: `@Stability` on every public member of `Gui`, `TitleBar`, `Keymap` and `Settings`, frozen where an application calls it and experimental otherwise, the census each mark was taken from (held to the class files by a test in each owning module), and what moved to `Seams` because only this repo's host and widgets used it |
| [seams.md](reference/seams.md) | **Landed.** `Seams`, the one place the GUI takes code to run in the frame: which seam is a widget library's and which a host's (a widget library in any repo), what an application uses instead, how the boundary is held and what is owed, and how a widget that moves writes and tests its asked half. Read it before asking for a new way onto the GUI thread |

### The read-models — one pattern, two instances

Computed state that only core knows after it lays the tree out, published on the bus as a versioned snapshot
rather than handed back through per-feature callbacks. Same node ids, same version, same frame — they are two
halves of one mechanism and are best read together.

| | |
| --- | --- |
| [layout-read-model.md](reference/layout-read-model.md) | **Landed.** Where a node *is* — rect, content, scroll, overflow, and text metrics rich enough that `TextField` does its own caret arithmetic without ever seeing a measurer |
| [semantic-read-model.md](reference/semantic-read-model.md) | **Landed.** What a node *is* — role, name, structure, interaction state. The half that readers which are not the renderer actually want |

### Layout

| | |
| --- | --- |
| [scrolling.md](reference/scrolling.md) | **Landed.** Where a scrollbar comes from (overflow, never a widget), why the whole window scrolls (the canvas is the window or `Gui.minSize`, whichever is larger), and two scrollbars side by side: the case the layout reports, and how to see it with `ottermate tree` |

### Input, and what the user does with it

| | |
| --- | --- |
| [keyboard-focus-text.md](reference/keyboard-focus-text.md) | **Landed.** Keys, focus, claims declared in advance, and the text-editing widget that depends on all of it — including real bold and italic, chosen per character (§5) |
| [keymap.md](reference/keymap.md) | **Landed.** Rebindable key bindings: actions by name with chords the user owns, one chord per action per place, stored as deltas — and the claim on every chord that lets an editor record Ctrl+S instead of saving |
| [navigation.md](reference/navigation.md) | **Landed.** Landmarks, addresses and reveals: naming a node rather than a route, and arriving by the widgets' own commands rather than synthesised input |
| [transfer.md](reference/transfer.md) | **Landed.** Drag and drop and cut and paste as one mechanism with two ways in — one resolution, several sources, and why what is shown is always what will happen |

### Putting marks on the screen

| | |
| --- | --- |
| [drawing.md](reference/drawing.md) | **Landed**, §8 still ahead. `Picture`, the four-mark alphabet and what bounds it, and the two sinks that make one drawing honest on screen and in a file. §7 is the decision of when it should be a marched surface instead |
| [typeset.md](reference/typeset.md) | **P0–P6 landed (2026-11-20): P5's gate passed on Noto Sans Italic, and P6 is the demo's Typeset chapter.** Structured non-editable rich text over an open set of composable boxes, sized as ratios and tone-mapped in log space into a legible pixel range |
| [reliable-plotting.md](reference/reliable-plotting.md) | **Four of five units landed; drawing is the fifth and belongs to the consumer.** Why point sampling cannot be made honest, and the interval substrate that replaces it |

### Looks

| | |
| --- | --- |
| [theming.md](reference/theming.md) | **Landed.** What a `Theme` decides — colour, depth, the focus ring, and shape, density and type as steps every widget reads where it is laid out — the steps as built and what stays a widget's own, a theme put on part of a tree, the standard font set's math and arrows, and the pixel gate that held it all to no pixel moved |

### Time

| | |
| --- | --- |
| [reactive-timing.md](reference/reactive-timing.md) | **Integration landed as `-krono`; the residue has not.** How this GUI meets Kronometer, and the parts neither repo covers — most load-bearingly that tactroller still derives key edges by polling |

### Driving the app from outside

The server, its client, and the guide to the client. Three documents because they have three audiences, not
because the feature is in three pieces.

| | |
| --- | --- |
| [automation.md](reference/automation.md) | **A0–A6 landed.** The instrument: an out-of-process agent running the real window, real Vulkan and real frame loop, with a pointer that never teleports and one correlation log that explains what happened |
| [automation-cli.md](reference/automation-cli.md) | **Landed** (§10). The design behind the socket client, and the retirement of per-application `--capture` that shipping it unblocked |
| [../guides/ottermate.md](guides/ottermate.md) | The user guide for that client → |

---

## guides/

| | |
| --- | --- |
| [ottermate.md](guides/ottermate.md) | **`ottermate`** — driving a running application from a shell. Worked examples captured against a real app, the exit statuses, and the three things that will bite you |
| [no-native-vulkan.md](guides/no-native-vulkan.md) | **A machine with no native Vulkan driver**, reproduced on this one: taking Vulkan away with loader variables, running on dzn (Vulkan over D3D12) and WARP, capping the CPU to imitate older hardware, and reading the D3D12 debug layer. The scripts are beside it |

---

## plans/

A plan marked **Done** has fully landed. It stays here as the record of what was decided and why, rather than
moving; what was built is described by the reference documents.

| | |
| --- | --- |
| [todo.md](plans/todo.md) | The register of deferred work, each item with enough context to pick up cold |
| [rich-text.md](plans/rich-text.md) | **Partly landed 2026-11-21** (proposed 2026-10-30): effect spans as span quads of a box, their values and ramps, the HTML clipboard (with tactroller) and the WYSIWYG field (`TextField.formatting`) are in; per-glyph effects, bloom across a word, the beat demo and glyph morphs wait on vexelray's `docs/canvas-looks.md`, not started. The plan: One build, several features out of `TextField`, drawn by vexelray's `docs/canvas-looks.md`: spans that name an effect, drawn per glyph (inflated, deformed), per span quad (decorations, bloom across a word) or both, animated from a `Ramp` or a song's beat; a tactroller clipboard carrying HTML beside plain text; formatting as undoable edits with typing attributes, which makes the field WYSIWYG at one size per field; and glyphs morphing between faces |
| [frame-contract.md](plans/frame-contract.md) | **Proposed 2026-10-29; steps 1 to 5 done (5 on 2026-11-10); step 0 measured 2026-11-21 on the codec's player (the plan's *Step 0, measured*), offset from sound still unmeasured; step 6 taken up by device-feed.md.** One way for code to run on the GUI thread: a part's declared steps when it is told something (presentation, building pictures) and its declared, checked, allocation-free draw when it is asked what to show at the present time (motion, video). Folds T7.1's two exceptions into one, puts `PaintMotion` and `LayoutMotion` on it, and feeds a video's frames in through stamped `StreamTexture` slots. Replaces every `KronoGui` loop in the codec and the suite's viewer. Supersedes the same day's *pacers.md* |
| [tree-thread.md](plans/tree-thread.md) | **Proposed 2026-10-28, not started; step 0 measured on the development machine 2026-11-21 (the plan's *Step 0, measured*: drawing is about 1 ms of a frame, and no slow frame was slow in drawing); the slow machine is unmeasured, and whether it goes ahead is the author's decision.** The tree leaves the main thread: a tree thread dispatches input from the bus, owns widget state, lays out and emits the canvas as an immutable snapshot, while the main thread keeps Vulkan, the window and present, keeps a frame on idle and draws the latest snapshot on demand. Saves up to the drawing share of a frame between an input and its response. Also records the logic side: ticks on arrival under a rate budget |
| [window-grips.md](plans/window-grips.md) | **Proposed 2026-10-25; steps 1 (the floor), 2 (grips in the hit regions), 3 (hover over grips) and 4 (which edge is resizing) landed 2026-11-10.** Resize controls you can see: grips are nodes declared as resize regions, lit like `SplitPane`'s divider, with `CORNER` and `FRAME` styles to compare in the demo before choosing a default. The window's OS minimum is derived from what its chrome needs, so a title bar cannot overflow |
| [frame-loop.md](plans/frame-loop.md) | **Approved 2026-10-05; steps 1 to 4 of five done, step 5 built but unmeasured (needs a real mouse) and not wired into the framework shell; one open question (mailbox overflow).** Draw on change, not on wake: the application chooses which OS messages wake the loop, a frame is redrawn only when a change says so, and coalescing is a per-message-kind choice. After steps 1–2, 400 pointer moves over empty space presented 5 frames against ~307; after step 3, 400 OS mouse moves cost 55 passes against 403; step 4 added the per-kind message secretary (`gui.secretary()`) |
| [export.md](plans/export.md) | **Proposed 2026-10-23; steps 1 (the mutation lane), 2 (causes), 3 (the layout cause in `why`) 4 (the capture; the framework's chord is not wired) and 5 (`export` and the zip), all 2026-11-20, done.** Ctrl+Shift+E in a debug run captures the last stretch of time (probe rows, the tree as it was, optionally a video joined by frame number), and *Export* writes it as one zip a person or an agent can read cold. Adds a mutation lane recording what each write did, sampled origins for writes, and why each layout ran. Faithful because time slows instead of frames skipping; what cannot slow is counted |
| [incremental-layout.md](plans/incremental-layout.md) | **In progress: S6 (counters, cost tests, shadow layout), S1 (a scroll is a shift), S3 (measurements cached) and S2 with S4 (dirty bits on nodes; a pass stops where the size held) landed 2026-11-20; S5 not started.** Lay out what changed, not the tree: scrolling becomes a shift instead of a layout, dirty bits move onto nodes, measurements are cached, and a pass stops at any node whose size did not change. Verified by cost tests and a shadow full layout that must match |
| [undo.md](plans/undo.md) | **Done: all eight steps built 2026-10-14.** One history per window, bound to Ctrl+Z and Ctrl+Y: an undo first reveals and focuses what it is about to change, value controls and `TextField` record into the nearest history, and a command records as a `Change` a view performs when it hears the press (`Button.perform` until 0.2), or through `MenuSink.edit`. `docs/scenes/undo.txt` drives it |
| [otter.md](plans/otter.md) | **Phase 1 mostly landed 2026-11-20** (protocol 1.9 to 1.13): selectors by role and name in every target slot, `get`, `expect`, `await <selector> exists\|absent`, `look`, `ottermate start`/`stop`, modality honoured, selectors across windows. The runner module (5b) waits on a question for the author. ~~Proposed 2026-10-10, not started.~~ The line protocol `ottermate` speaks, grown into a language: naming a node by what it is, reading a node and asserting on it, and looking at the screen as text. Every command that works today is already valid Otter |
| [font-families.md](plans/font-families.md) | **Approved; steps 1–5 done (plugin, `FontSet`, multi-atlas draw, Noto Sans in four styles with `primary` retired, styled spans in measurement); Noto Sans Mono Bold not yet supplied; step 6 (demo chapter) unblocked.** Font families baked at build time — every face, every glyph, one atlas each — and all loaded at startup, because VRAM that varies with what is opened is instability. Spans gain weight and slope, and so become part of measurement |
| [focus-ring.md](plans/focus-ring.md) | **F1–F7 done; F8 (default to keyboard-only) waits on a look at the demo chapter.** Two of twelve focusable widgets show that they have focus. One ring drawn by the renderer, configured on the `Theme` and overridable per node, replaces per-widget border recolouring, plus a demo chapter that tabs through every control |
| [hold.md](plans/hold.md) | **Landed 2026-11-23** (proposed 2026-11-21, steps 0 to 7): a tactroller key release says whether it was lifted or unwound by focus loss; `Hold` on `HELD`, heard by key; key holders (`Seams.claimHold`) and pointer holders (`Seams.holdOnPress`) with every cancellation; `Button.holds`; `Keymap.hold`, a hold as an action of its own kind; `held` in the semantic snapshot and `ottermate`; the demo's Hold chapter. Open: the stepped count across releases, and `Ref.tap()`. A command that lasts while something is held: one hold reached by a button and by rebindable chords, published as a state that is a monotone clock of time held (starts, closed time, open press), so taps inside a frame survive and continuous, discrete and stepped consumers are pure functions of it. Holders latch at their press and release by their own release; focus loss, Escape and disabling cancel. Momentary by design, unlike a drag's carry: holding is the input |
| [hidden-pointer.md](plans/hidden-pointer.md) | **Proposed 2026-11-25, not started; `WHILE_FOCUSED` on a whole window deferred.** Found by Pix (FN-49). The pointer hidden over a node, and never forever: every hide names how it ends — `UNTIL_NUDGED` (any pointer input or focus loss) or `WHILE_FOCUSED` (shown while the node or its window lacks focus, hidden again when it returns) — the application can always show it by hand, and hears every change as a message. Hidden is deliberately not a `CursorShape`, since a declaration can be forgotten. Also makes every cursor change take effect at once on Windows rather than at the next pointer move |
| [scrolling.md](plans/scrolling.md) | **Proposed 2026-10-26; steps 0–3 and 6 done (`Scroller` in core, `vexelray-gui-scroll`, the framework widgets and demo moved), and text fields that grow while focused and scroll past their room with a docked bar (§7.3); names settled.** Scrolling becomes three things a developer places: a `Scroller` masks and scrolls one child and publishes its `ScrollRange`s, a `Scrollbar` is an ordinary element bound to any `ScrollSource` (a `Scroller`, a 3D viewport, a terminal's scrollback), and unplanned overflow is drawn unclipped and reported. One sizing rule (a `Scroller` gives way to the room it has) makes the bar push or shrink through plain flex. Deletes implicit scrolling and the 167 `scroll(false, false)` opt-outs; scrollbar-room.md step 1 is reverted |
| [scrollbar-room.md](plans/scrollbar-room.md) | **Superseded 2026-10-26 by scrolling.md; its step 1 was reverted the same day.** A scrollbar takes its strip from its own content today: 38% of MainFrame's tab bar, half of each tab's line, and dead to the pointer. A bar in the margin lands on the neighbour instead, or is clipped, wherever nothing left a clearance. One rule (the layout grows a content-sized box by the strip) fixes every `AUTO` scroller. A parent-sized box is already right. A declared cross size on a scroller is reported, and `Tabs` moves off it |
| [tab-overflow.md](plans/tab-overflow.md) | **Step 1 done (reveal on select); the rest paused.** `Tabs` has no answer to more headers than bar: the extras clip off the edge and Left/Right walks onto tabs nobody can see. One `Crowding` seam with three policies — `CLIP` (today, plus reveal-on-select), `wrap()` (needs flex-wrap in `FlexLayout`, the plan's only core change) and `menu()` (a scrolling row and an always-present button over `Select`'s list) |
| [runtime-themes.md](plans/runtime-themes.md) | **Done 2026-11-20** (R0–R1 2026-10-19; R2–R6: the paint table, a theme's code lowered on a worker and swapped in with a cross-fade, the gate empty for values and code swaps; open for the author: whose code wins across trees and scopes, a precompiled path for themes). A theme is part of the ubershader: values are a write to a paint table any mark, tint or span can index, and code is a composition contribution lowered on a worker and swapped in with a cross-fade. Done when a swapped capture diffs empty against a fresh build in the same theme |
| [gui-decomposition.md](plans/gui-decomposition.md) | **Done 2026-09-14: all seven steps of §3.** Seven components hold what were `Gui`'s concerns, each tested with no `Gui` in the room; fields went from about 68 to 22. The 400-line target was not met, and the plan says why |
| [loudness.md](plans/loudness.md) | **Stage A done; B1–B4 and B6 done, B5 held deliberately; C done (C3 has no call site); D done but exposing the components, held for the author, and D3, superseded; E1 superseded and held by a test, E2 answered by `TechniqueView` with `renderIntoAsync` an open question.** The framework explains itself well to a reader and does not yet complain to a consumer who asked for something it cannot do |
| [flight-recorder.md](plans/flight-recorder.md) | **In progress: §9 steps 1–5 landed 2026-10-17 (live sink, `LoopCounters`, the recorder and its verbs, many observers and one hand, both forms of the stream); step 6 (`meter`, `wake`, `focus loop`, CPU by native thread) 2026-11-20 but for retiring the witness; of step 7, `ledger` and `threads` (the other domains wait for their hooks); step 8 (`diagnose`); step 9 (`help --schema`; the MCP adapter waits on §7's condition).** The automation socket as an instrument panel: a ring of probe rows inside the application, query verbs an agent can read (`frames`, `why`, `diagnose`, and one per domain: `bus`, `kron`, `gpu`, …), many observers but one hand, and a live stream for the Inspector. Folds in meter.md |
| [background-runs.md](plans/background-runs.md) | **Done: landed 2026-10-18 on Windows** (Linux and macOS have no background window yet). An application an agent starts is a background run: its windows are real and drawn, cloaked, never activated and unreachable by the desk's devices, decided from `CLAUDECODE`/`AI_AGENT` in its environment rather than a flag. `VEXELRAY_FOREGROUND=1` is the person's way out |
| [check-in.md](plans/check-in.md) | **Protocol side landed 2026-11-20 (protocol 1.14); the tray click and the window turning are unrun, with a desk check in the plan.** ~~Proposed 2026-10-18, not started.~~ The person as a holder of the hand: Check-in on a background run's tray icon uncloaks it and pauses the agent at its next command boundary (instantly during a `settle`), and Check-out hands it back. An agent's `hand give` offers the hand without taking the foreground. One rule: whoever holds the hand is the only input, and the window's presence follows the hand |
| [discovery.md](plans/discovery.md) | **Done: landed 2026-10-17.** Finding running applications: one `key=value` file per process in `~/.vexelray/automation/`, kept honest by an OS lock, and a `hello` verb that reports the protocol version (`major.minor`) and which domains this build and run offer. `ottermate list`, `--app` and `--pid`, and the Inspector's attach picker read it |
| [meter.md](plans/meter.md) | **Steps 1–5 landed (counters 2026-10-17; `ProcessCpu`, `meter`, `focus loop`, `wake` 2026-11-20); step 6, retiring the witness in vexelray-framework, is not done. Folded into flight-recorder.md**, which owns the order of work. `meter`, `wake` and `focus loop` on the automation socket: frames, parks by kind, what a wake earns and CPU by native thread, read from the loop's own always-on counters, so a render-on-demand claim is checked by an ottermate script instead of code in the application |
| [architecture-proof.md](plans/architecture-proof.md) | **Plan, not started.** It rests on Elektro-Q for the wire, which lives in the atchung checkout under `elektroq/` (installed as `sibarum.elektro.queue:*`) and already carries the Inspector link |
| [reference-rewrite.md](plans/reference-rewrite.md) | **Done** &mdash; the record of the 2026-09-14 restructure: every rename and move, with the inbound-reference count for each. All 99 source references were rewritten against it, and every `§N` citation still resolves |
