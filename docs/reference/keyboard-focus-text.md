# Keyboard, Focus, Shortcuts, and Text Input — design

The last major slice of the input system, and the widget that depends on all of it. This is the target
and the record of decisions; it builds on the input dispatch already in place (`InputDispatcher`,
`onClick`/`onState`/`onDrag`, wheel + scroll) and consumes tactroller over Atchung like everything else
(architecture.md §8).

Status: **largely shipped.** Keyboard routing, focus, claims (§3), and the text field through multiline —
wrap, vertical navigation, line numbers, spans, undo/redo, clipboard — are all in. What remains is called
out per-section below; the short list is hyperlink/tooltip spans (needs an overlay layer), the text field's
disabled look, and hard tabs.

Three sections were **superseded by implementation** rather than merely completed, and are rewritten in
place: §3 (shortcuts became claims), §4.2 (the Tab question is resolved) and §5 (bold and italic are real
faces, chosen per character, never faux). Where this doc and
docs/reference/layout-read-model.md overlap on text geometry, that one is authoritative.

---

## 0. Substrate: what tactroller gives us, and the one gap

Tactroller publishes discrete input on the `"tactroller.input"` topic. For keyboard it emits
`KeyPressed(Key)` / `KeyReleased(Key)` with a **rich `Key` enum** (A–Z, 0–9, punctuation, F1–F12,
arrows, Home/End/PageUp/Down, Insert/Delete/Backspace, Tab/Enter/Escape, numpad, and the modifier keys
LEFT/RIGHT × SHIFT/CONTROL/ALT/SUPER). Modifiers are derivable from held modifier keys (`Modifier` =
SHIFT/CONTROL/ALT/SUPER).

**The gap: no character event.** Tactroller has no `WM_CHAR`/IME path — it reports key *codes*, not the
*characters* a keystroke produces under the OS keyboard layout, dead keys, or IME composition. Two ways
forward, in order of correctness:

1. **Proper (target): add a character event to tactroller.** A `CharTyped(int codepoint)` event fed by
   Win32 `WM_CHAR` (and the equivalent elsewhere), plus IME composition events later. Locale- and
   layout-correct; the only real answer for international text. This is an engine-side addition to
   tactroller/`tactroller-atchung`, mirroring how E1/E2/E3 landed in VexelRay.
2. **Interim: US-layout translation in the GUI.** Map `Key` + Shift → a character for the US layout
   (`A`→`a`/`A`, `DIGIT_1`→`1`/`!`, …). Serviceable for a first editable field and for ASCII, but wrong
   for other layouts and no IME. Ship it behind the same `CharTyped` abstraction so swapping in tactroller's
   real event later is a no-op for the widget.

The widget consumes an abstract **`CharTyped`**; where it originates (tactroller `WM_CHAR` vs. interim
translation) is hidden behind that seam.

---

## 1. Keyboard events

Framework-level, delivered off the raw tactroller key stream:

- The dispatcher tracks **held modifiers** (updates a `Set<Modifier>` from modifier-key press/release).
- `KeyPressed`/`KeyReleased` carry `Key` + the current modifier set to handlers.
- `CharTyped(codepoint)` (see §0) is the separate text-entry channel; **shortcuts and edit commands are
  keyed off `KeyPressed`, text content off `CharTyped`** — never conflate the two (the classic bug where
  Ctrl+C also inserts a character).

Dispatch order per `KeyPressed`, on the GUI thread during the frame drain:
1. **Claims** (§3) — the applicable claim with the most specific scope runs, and the key reaches nothing
   else. Framework defaults (Tab traversal) are themselves claims, so a focused element can outrank them.
2. If nothing claimed the chord, route to the focused node's key handler (caret movement, backspace,
   selection, …). Core takes nothing for itself here.
3. `CharTyped` (if any) goes only to the focused, editable node.

Whatever 1–3 decide, the raw press stays on the tree's input topic for any other subscriber. Observation only (§3).

Note that a newline cannot be *typed*: `'\n'` is a control character, so it rides the key channel and is
filtered out of `CharTyped`. Multi-line text is built through Enter, which is the only path a real
keyboard has.

---

## 2. Focus

- Exactly one **focused node** at a time (or none). Focus is GUI-thread state on the tree.
- **Acquire:** click focuses the clicked focusable node (or nearest focusable ancestor); `Gui.focus(node)`
  sets it programmatically.
- **Tab order:** `Tab` / `Shift+Tab` move focus to the next/previous focusable node in tree (DFS) order.
  A node opts into focusability (text fields, buttons, inputs); plain boxes/text don't.
- **Tab reveals what it lands on.** A node that Tab or Shift+Tab focuses is scrolled into view by the least
  scrolling, exactly as `Node.scrollIntoView()` would, in the same frame — so the focus ring is never clipped
  away inside a scroller. The dispatcher hands the node id to a reveal sink (`InputDispatcher.revealSink`) and
  `Gui` answers with a `Mutation.Reveal`; neither the dispatcher nor the renderer knows about the other. Focus
  taken by a **click does not scroll**: the pointer is already on the node, and moving it would pull the target
  out from under the pointer. `Gui.focus(node)` does not scroll either — a program that wants both calls
  `scrollIntoView()` as well. Tested in `TabRevealTest`.
- **Focus events** publish on the bus (`FocusEvent(nodeId, gained, cause)` per node) so workers can react.
  `cause` is `POINTER`, `KEYBOARD` (Tab, Shift+Tab) or `PROGRAM` (`Gui.focus`), stamped where the dispatcher
  moves focus. Honors the pointer-target rule: focus changes appearance, never geometry or hit-targets.
- **A node hears its own focus, or focus inside it, without filtering that topic.** `NodeEvent.FOCUS` (a view,
  `gui.hear`) and `Seams.onFocus` (a widget, in the dispatch) tell one node it took the keyboard or gave it up.
  `NodeEvent.FOCUS_WITHIN` and `Seams.onFocusWithin` tell a region the keyboard came onto it or anything under it,
  or left all of them; a move between two nodes inside says nothing, so a lit panel or a bar put away on leaving
  needs no list of what it holds. Both are state: observers accumulate, a watch registered while focus is already
  there is told at the next dispatch, and each is released with its node. The regions focus left are the ones last
  told it was within them, not the old node's ancestors walked again, since removing that node may already have cut
  its parents; a region removed with focus inside is told nothing. `gui.focusEvents()` stays for what follows the
  keyboard everywhere. Tested in `FocusWatchTest`.
- **The focus ring is the renderer's**, not a widget's. `TreeRenderer` draws one ring around whichever node
  holds focus, from `Theme.focusRing()` (a `FocusRing`: a `Role` colour, a width, a signed offset and a
  `Visibility` rule; `STANDARD` is accent, 0.125rem, 0.125rem clear, `ALWAYS`). A node overrides it with
  `Node.focusRing(...)` — `FocusRing.NONE` for one that marks focus itself. The ring is drawn by the focused
  node's nearest clipping ancestor (or the root) after its flow children and before its floats, so later
  siblings don't cover it and popups do; if the outset ring doesn't fit inside that clip it is drawn just
  inside the edge. **The ring follows the node's own shape**: it is the node's silhouette (its box, or the
  distance field it draws when it shows no box) drawn again by the engine's core `ring` painter, the band from
  `offset` to `offset + width` outside the edge as a function of the distance alone. So a pill's ring is a pill,
  a glyph's follows the glyph, a turned node's turns with it, and a new shape needs no ring code: it needs to be
  a silhouette (`TreeRenderer.silhouetteOf`). A field whose margin is too narrow for the ring is outlined as its
  box instead, since past its margin its distance is not true. It dims to half while the window is in the background. No widget draws its own focus:
  `TextField` and `TreeView`, which used to recolour their border, no longer do. The semantic read-model
  publishes `focusCause` and `ringShown`, and `ottermate tree` prints `ring` after `focused` when it is up.
  [plans/focus-ring.md](../plans/focus-ring.md) has the reasoning; the demo's Focus chapter shows each case.
- A **disabled** node is never focusable and drops out of the Tab order.
- **Release:** `Gui.blur()` gives the keyboard to nothing. A node **hidden while it has the keyboard** hands it
  on by itself, at the start of the next frame's dispatch and before its input: to the next shown, enabled
  focusable node in Tab order after the hidden one's place (wrapping), or to nothing if there is none. Hidden
  means it or any ancestor (`RetainedNode.shownInTree`). A node *given* the keyboard while hidden keeps it until it
  has been seen shown, so a view may call `focus` and `visible(true)` in either order. Tested in `FocusHandOnTest`.
- **Keys after a chord's message wait a frame.** A chord declared with a sender (`Gui.shortcut(chord, to, msg)`,
  `Gui.claim(..., to, msg)`) is heard after this frame's input is dispatched, so a view that moves the keyboard on
  it does so after the keys typed straight behind it were routed. The dispatcher therefore holds back the rest of
  that frame's input (`InputDispatcher.holdRest`) and delivers it first thing next frame, in order, where the
  message has put the keyboard. A chord run as a command (Tab, a claim's `Runnable`) holds nothing. One frame
  covers a message heard on the GUI thread; one answered from another lane before the view moves focus is not
  covered.

---

## 3. Claims — preemption declared in advance

*Supersedes the original "shortcuts get first refusal" design. Kept as a heading because the shortcut API
survives; it is now one scope of a more general thing.*

**Core does not eat input events.** A chord reaches the focused element unless something has *declared*,
ahead of time, that it takes that chord:

```java
gui.claim(node, Shortcut.of(Key.TAB), ClaimScope.FOCUSED, editor::indent);
Seams.of(gui).shortcut(Shortcut.of(Key.S, Modifier.CONTROL), app::save);   // == a GLOBAL claim owned by no node
```

- **Scopes, most specific first:** `FOCUSED` (only while the claiming node holds focus) → `VISIBLE` (while
  it is in the tree — a dialog taking Esc while it is up) → `GLOBAL` (always). When a claim applies its
  command runs and nothing else sees the key.
- **Framework defaults are claims, not interception.** Tab/Shift+Tab traversal is registered as a `GLOBAL`
  claim by the dispatcher, so a focused multiline editor overrides it simply by claiming Tab at `FOCUSED`
  scope — no property, no special case, and core needs no knowledge of what a text field is.
- **Shift+F10 opens the focused node's context menu**, the third framework default and the same kind of claim.
  It asks the menu sources by the walk a right click uses, from the focused node up, and the presenter hangs the
  menu from the lower left of that node's box as the layout last placed it. The pointer's position plays no part.
  The presenter hears `MenuPresenter.presentFromKey`, so `ContextMenu` starts with its first line marked. It is not
  a click: nothing is published on `clicks()` and no `onContextClick` hears it. A focused node that claims
  Shift+F10 outranks it, as with Tab. The **Menu key** (`Key.MENU`: VK_APPS on Windows, `Menu` on X11,
  `kVK_ContextualMenu` on macOS) is a fourth claim beside it and does exactly the same.
  §3.1 covers walking a menu once it is open.
- Commands run on the worker executor like other handlers. The framework's own claims run inline on the
  GUI thread because they mutate dispatch state (focus); that variant is internal, not offered to apps.
- Claims do **not** arm auto-repeat (§8.4), so a held Tab inserts one soft tab rather than a stream.
- **A claim on every chord** — `Seams.of(gui).claimAny(node, scope, chord -> ...)` — is the same mechanism with a
  wildcard match, for a control whose subject is the chord: a key-binding recorder holds one at `FOCUSED`
  and so records Ctrl+S and Tab instead of performing them. At one scope a named claim outranks the
  wildcard. See [keymap.md](keymap.md) §3.

**Why declared rather than cancelled.** `preventDefault` requires a handler to answer *synchronously* that
it consumed the event. Handlers here run on worker threads through the bus — by the time one could answer,
the frame is over. Bubbling and cancellation are quietly paid for by an isolated GUI thread, which this
framework gave up on purpose (architecture.md §5). Declaring preemption up front buys the same power back:
the dispatcher reads claims on the GUI thread and decides immediately, while the command runs wherever.

**Observation is separate and cannot veto.** The raw stream is never consumed — a tree's input is a plain
topic and the dispatcher is one subscriber among any number — so whatever wants to watch keys subscribes
beside it. If observing could cancel, this would be `preventDefault` again with the synchronous assumption
in tow. Authority lives in claims. (A resolved report of each press, `gui.keyRoutes()`, was removed in the v1
sweep: nothing read it.)

### 3.1 Menus from the keyboard

A menu's keys are claims as well, taken while it is open and released when it closes, since a hidden node keeps
its claims. `ContextMenu` claims Escape, Up, Down, Home, End, Enter, Numpad Enter, Right and Left at `VISIBLE`.
`Select` uses the same pattern.

- **One highlighted line.** Up and Down move the mark, skipping rules, headings and greyed lines, and wrap at
  the ends. When the pointer rests on a line, the mark moves there too. So Enter always chooses the line that
  looks chosen, whichever hand moved last.
- **Where the mark starts.** A menu the pointer opened starts with nothing marked, and the first Down or Up
  marks a line. A menu a key opened starts on its first line: Shift+F10 (§3), `TitleBar.open`, or a
  `MenuBar`'s F10.
- **Submenus.** Right or Enter on a line with a chevron opens its submenu and marks the submenu's first line.
  Left closes the submenu and puts the mark back on the line that opened it.
- **Across a `MenuBar`.** In a menu the bar dropped, two keys cross to the neighbouring menu, wrapping and
  skipping empty ones. Right does so on a line that opens nothing. Left does so on the menu's own panel. The
  bar lends this behaviour to the menu (`ContextMenu.across`), and the menu clears it on every opening and on
  closing. A context menu's Left and Right are unchanged.
- **The bar itself.** `MenuBar` claims F10 at `VISIBLE` for as long as it is in the tree. F10 drops its first
  menu that has anything on it, and F10 again closes it. The bar's targets are not focusable, so Tab never
  stops on them. **A lone Alt is not wired.** The dispatcher routes a modifier pressed alone nowhere, by design
  (§2 of [keymap.md](keymap.md)). Making an Alt tap a trigger is a dispatcher decision, and nobody has made it.
- **Nothing opens on hover.** A bar does not slide from one open menu to the next under the pointer; it waits
  for a click. Within an open menu a submenu opens on a click, Right or Enter, never because the pointer rested
  on its line, and an open submenu does not close because the pointer moved on. Pointing only moves the mark.

---

## 4. Text input widget — requirements

The user-facing spec, covering everything from a single-line field to a code editor. Shipped as
`TextField` in `vexelray-gui-widget` — notably a *pure widget*: every geometric question (where a click
landed, where the line above is, how far a page scrolls) is a lookup on the published read-model, so it
never sees a measurer or a glyph atlas, and the same code drives a field on screen, headless in a test,
or on a remote client with no fonts of its own.

### 4.1 Properties
- **Selectable** — text can be selected (drag / shift+arrows) and copied, even when not editable.
  *[shipped: `TextField.readOnly(true)` refuses the user's edits and keeps caret, selection, Ctrl+C and motion]*
- **Editable** — content can be modified. When false, the widget is read-only (still selectable if
  Selectable). *[shipped]*
- **Disabled** — no focus, no interaction, dimmed. Distinct from read-only (a disabled field is inert).
  *[behaviour shipped as `Node.disabled` (`PropKey.DISABLED`), for every node and its subtree: no press, click,
  drag or drop, out of the Tab order, focus dropped before the next key, claims silenced, hover still reaching
  the enabled ancestors. The dimming is each widget's to draw from its theme — `Button` does; the text field
  does not yet.]*
- **Multiline** — single-line (Enter submits / is ignored) vs. multi-line (Enter inserts a newline).
  *[shipped: `TextField.multiline`, with vertical caret-follow scroll and Up/Down over the read-model]*
- **Font** — the family, weight and slope to render with. *[shipped]* The parts:
  - **The family** is `Node.font("mono")`, a key of the application's `FontSet`. The older index form
    `Node.font(1)` still works: it counts the manifest's families, so 0 is `sans` and 1 is `mono`.
  - **The style** is `Node.fontWeight(int)`/`bold()` and `Node.fontSlope(...)`/`italic()`.
  - **Style spans** override it per character range (§4.4).
  - **Every face is a real one**, baked by the build with its own atlas, so a style the family was not built
    with gets the nearest face (§5).
  - **The widget is unaffected.** `TextField` still never sees a font. The face of each character is decided
    in the compute phase, so the caret, selection and line metrics it reads already account for it.
- **Size** — text size in **em/rem** (no px, per the layout rule); scales with root em/zoom/DPI. *[shipped]*
- **Display Line Numbers** — a gutter with line numbers (multi-line/code use). *[shipped: numbers count
  hard lines, so a wrapped line is numbered once and its continuations are blank]*
- **Word Wrap** — wrap long lines to the width (reusing `TextLayout` wrapping) vs. horizontal scroll.
  *[shipped, and they are exclusive: a wrapped node never scrolls horizontally]*

### 4.2 Tab key — **resolved and shipped**
- **Soft tabs inside a multiline field, focus traversal everywhere else.** Four spaces; the document holds
  no tab characters, so nothing downstream has to agree about tab width. Hard tabs and elastic tab stops
  stay deferred.
- **No modifier distinction — the focused node decides.** A multiline `TextField` registers a `FOCUSED`
  claim on Tab (§3); a single-line field claims nothing, so Tab traverses as always. This is why the
  resolution needed the claim model rather than a widget-level flag: `InputDispatcher` used to consume Tab
  before `onKey` ever saw it.
- **Shift+Tab is deliberately left unclaimed**, so there is always a keyboard way out of the field.
  (Shift+Tab as outdent is a later option, and would be a second claim.)

### 4.3 Text model, editing, undo/redo
- Content storage: the rope/piece-table is **deferred**, and shipped as a plain `StringBuilder` +
  `List<Span>` (architecture.md §9). The load-bearing idea was the diff, not the storage; a rope is a
  large-document optimization to add when there is a large document.
- **Undo/redo** is built on a **diff** between snapshots. **The same diff drives auto-diff spans (§4.4)** —
  one edit-diff mechanism, reused: an edit produces a diff (inserted/removed ranges); undo/redo replay it,
  and every span remaps its offsets through it.
- The **stacks themselves are not the text field's**. `core.edit.History` is the framework's general
  undo/redo — two stacks of `Change`, where a `Change.apply()` returns its own reverse, so a do and an undo
  cannot drift apart. Coalescing (what continues a typing run) is asked of the change, not decided by the
  history; "saved" is a marked **position** in the stack, so undoing away from a save is dirty and redoing
  back to it is clean again. `TextField` keeps only the part that is about text — replaying one `TextEdit`
  absolutely, when two of them are the same run, and whether the text still reads what an entry expects
  (a diff replayed over other text is a conflict, not an undo). **It does not own the history it records
  into**: that is `Seams.historyFor(node)`, the one bound nearest above it — the window's, in a framework
  application — so typing undoes with everything else the user did, and Ctrl+Z (claimed at `FOCUSED`, because
  the window's claim would otherwise take it) goes through `Gui.undo`. A field that is a **document** — an
  editor buffer, an inline editor whose commit is recorded elsewhere as one step — is given its own with
  `history(new History())`, and its save mark is then its own. `history()` reads whichever is in force.
  See [plans/undo.md](../plans/undo.md) §5.
- **Two doors for setting the whole content, and the choice is about the past rather than the pixels.**
  `TextField.replace(String)` (`Edit.ReplaceAll`) is an **edit**: one undo entry, spans remapped through its
  diff, caret at the end. `TextField.text(String)` (`Edit.SetText`) is a **reset**: no diff, spans dropped,
  history cleared. Take `replace` whenever the new content is something the user just made happen — a
  completion, a template, a command that rewrites the line, a keypad key — and `text` only for content the
  field has no past with, a file loaded over the top. Reaching for `text` by default is how an application
  ends up with an undo that covers typing and stops at every command, which is hard to see because the stack
  is not broken, it is empty. `ReplaceAll` is the **relative** form of `Replace` over the whole document —
  no length parameter, because measuring one first is the stale read intents exist to avoid (§`Edit`) — and
  replacing the content with what it already says is not an edit at all: no entry, and the caret stays put,
  so a command that is a fixed point on its input costs no Ctrl+Z that appears to do nothing.

### 4.4 Spans
A span is a `[start, end)` range over the content carrying attributes. Kinds:

- **Formatting spans** — **background color, text color, underline, weight, slope**
  (`Span.bold`/`italic`/`weight`/`slope`).
  - Colour, background and underline are visual only.
  - Weight and slope choose a different face, with its own advances (§5). So a span carrying either is part
    of **measurement**: caret positions, line breaks and the alignment indent all move with it.
  - Which is why `SPANS` relays out only when the old or new span list has a styled span in it. Recolouring a
    span is still just a draw.
- **Effect spans** — `Span.effect(start, end, key)` names an effect by key, and the node maps the key to an
  `Effect` (`Node.effects`, `TextField.effect`): a look drawn on one quad per span per visual line, under or over
  the glyphs, in a paint. A draw and never measurement, and invisible to hit-testing
  ([plans/rich-text.md](../plans/rich-text.md) §1).
- **Hyperlink spans** — emit **hover and click events** for the spanned text.
  - If the input is **not editable**: events fire **whenever** the pointer hovers/clicks the span (while
    the span is active).
  - If the input **is editable**: events fire **only while Control is held** (so links don't hijack normal
    text editing — Ctrl+click / Ctrl+hover to activate, matching editors like VS Code).
- **Tooltip spans** — a hyperlink span that additionally **spawns a tooltip** (needs the overlay layer,
  §6). Same editable/Control gating as hyperlink spans.
- **Auto-diff spans** — **all spans automatically update when the content changes**, remapping their
  offsets through the edit diff (§4.3). An insert before a span shifts it; an edit inside it grows/shrinks
  or splits it per well-defined rules.
- **Span management** — spans can be updated **one at a time** (add/remove/replace a single span) **or
  cleared and refreshed all at once** (replace the whole span set — e.g. re-running a syntax highlighter).

### 4.5 Selection, caret, clipboard
- Caret (blink), selection highlight (a formatting-like background over the selected range), standard
  caret motion (arrows, word-jump with Ctrl, Home/End, PageUp/Down), selection via Shift+motion and
  pointer drag (reuses `onDrag` capture).
- Clipboard cut/copy/paste via `tactroller-clipboard` (already available, standalone).

---

## 5. Bold / italics — real faces, chosen per character — **superseded by implementation**

The original plan was faux bold (MSDF edge-shift) and faux italic (shear) first, real faces later. Real faces
came first, and faux is not needed (docs/plans/font-families.md).

**Faces come from the build.** vexelray-msdf-maven-plugin's `<families>` bakes every face of a named font
family, one atlas each, with every glyph the font maps. A face is static or a variable-font instance, named by
style key: `regular`, `bold-italic`, `condensed-light`. The runtime does not add or evict anything: every face
is uploaded when the `GuiApp` is constructed.

**A face is chosen per character.** `TextFaces` (core.text) decides it from the node's family, weight and slope
plus its styled spans. A weight or slope the family lacks gets the nearest face by CSS font matching: stretch,
then slope, then weight. `TextFaces` is also the measurer, so measurement, the compute phase and the renderer
make that choice in one place and cannot disagree:
- **Advances:** each code point is measured at its own face's advance.
- **Line breaking:** runs on those same widths.
- **Rendering:** each run is drawn in its face.
- **Vertical metrics:** are the node's own face's, so a bold word sits on the line's baseline.

**Glyphs a face lacks are borrowed.** A face's chain is the rest of its own family, nearest style first, then
the families named in `FontSet.withFallback(...)`. A character comes from the first face in the chain that has
it. In the standard set, `sans` and `mono` fall back to each other: sans text draws mono's arrows and box
drawing rather than the missing-glyph box.

**What is baked today:** vexelray-text bakes `sans` and `mono` from the Noto TTFs in `vexelray-text/fonts/`,
and only their Regular files are there. Until the Bold and Italic files are added, a bold or italic request
resolves to regular, the nearest face there is. Adding the files to that directory is all it takes.

---

## 6. Dependencies / prerequisites

| Need | For | Where |
|------|-----|-------|
| **`CharTyped` event** (WM_CHAR/IME) | typing real text | tactroller (proper) or interim US-layout map in GUI (§0) |
| **Overlay / popup layer** | tooltip spans, and menus/dialogs generally | new GUI layer (z-above the tree; consumes E3 clip) |
| **Multi-atlas + font fallback** | `Font` property, real bold/italic, icon glyphs | **landed**: `FontSet` in vexelray-text, per-run atlases in the canvas, `TextFaces` in the GUI (§5). Icon glyphs need only a family that has them, named as a fallback |
| **Focus + shortcuts** | everything editing | this doc, foundation first |

---

## 7. Build sequence

1. **Keyboard routing + modifiers + focus + claims** — the foundation (§1–3). **[done]**
2. **`CharTyped` seam** — interim US-layout translation now; swap to tactroller `WM_CHAR` when it lands.
   **[done, interim]**
3. **Text render** — formatting spans (fg/bg/underline), word wrap, line numbers, clipboard copy.
   **[done; bold/italic as real faces, §5]**
4. **Editing** — caret, insert/delete, the edit-diff, undo/redo. **[done]**
5. **Auto-diff spans** — remap all spans through the edit-diff; single + bulk span updates. **[done]**
6. **Multiline** — Enter, wrap, Up/Down with a sticky desired column, visual Home/End, PageUp/Down,
   vertical scroll, soft tabs, line numbers. **[done — docs/reference/layout-read-model.md §11]**
7. **Hyperlink / tooltip spans** — hover/click emission with the editable/Control gating; tooltip needs
   the overlay layer (§6). **[not started — the overlay layer is the blocker]**
8. **Remaining polish** — the text field's disabled look, hard tabs, Shift+Tab outdent. (Non-editable selection
   shipped as `TextField.readOnly`; formatting, effect spans and a formatted clipboard are
   [plans/rich-text.md](../plans/rich-text.md).)

---

## 8. Refinements (post-slice requirements)

Landed on top of the single-line editable field + selection/clipboard slices:

8.1 **`Ctrl+Backspace` / `Ctrl+Delete` = word delete.** Ctrl+Backspace deletes to the previous word
   boundary and Ctrl+Delete to the next — the same boundaries `Ctrl+←/→` navigate (§8.2). Widget-level.

8.2 **Word motion is boundary-stopping, not greedy.** A *word char* is a letter, digit, `-`, or `_`;
   everything else (whitespace, punctuation) is a separator. `Ctrl+←/→` moves to the nearest boundary:
   it skips leading whitespace, then consumes a single run of *either* word chars *or* non-space
   separators — so it stops at punctuation clusters instead of leaping over them. `-` and `_` are kept
   inside words on purpose (identifiers like `foo_bar-baz` are one word).

8.3 **I-beam cursor over selectable/editable text.** While the pointer is over a selectable or editable
   text node, the OS cursor becomes the text-placement I-beam; elsewhere it is the default arrow. The GUI
   computes the desired shape from the hovered node and drives it through a cursor seam (`CursorShape` +
   an app-installed setter over the window); honors the pointer-target rule (appearance only).

8.4 **Held-key auto-repeat.** Holding a command key (arrows, Backspace, Delete, Home/End, …) fires once,
   waits an initial delay, then auto-repeats at a fixed interval until release — synthesized by the
   dispatcher off its held-key state and the per-frame `dispatch()` clock (tactroller reports the OS key
   *edge*, not repeats, since it polls state). Repeats replay only the focused-node key route, never
   one-shot shortcuts or Tab traversal.

8.5 **Scroll-lock (log tailing) on non-editable scrollers.** A scroll container can be locked to TOP or
   BOTTOM. While *attached*, it stays pinned to that edge as content grows (the tail-the-log case). If the
   user scrolls away from the edge it *detaches*; scrolling back onto the edge re-attaches. Purely a
   scroll-offset behavior over the existing overflow/scroll model — no geometry change (pointer-target
   rule).

8.6 **Multi-click and Shift+click.** `DragEvent` carries `clicks()` — which press of a sequence started the
   gesture — and the held modifiers. The dispatcher counts from the capture times on the press edges (500ms
   and ¼em, Windows' defaults), and a press stamped no later than the one before it has no time to compare, so
   synthetic presses stamped zero stay single clicks. In `TextField`: two clicks select the word under the
   pointer (`Document.wordAt`, the same three runs as word motion, §8.2, taken from the *character* the
   pointer is on rather than the nearest caret offset), three the hard line with its newline; dragging after
   either extends by that unit away from what the press picked. Shift+press extends from the anchor.

8.7 **Editor keys.** Plain Left/Right over a selection land on its edge. In a multiline field Home goes to
   the end of the line's indentation, then to the margin; Tab over a selection spanning lines indents them as
   one undo; `autoIndent(true)` makes Enter carry the indentation left of the caret. Escape drops a selection,
   keypad Enter is Enter, and Ctrl+Insert / Shift+Insert / Shift+Delete copy, paste and cut.
