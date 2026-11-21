# Frame loop: draw on change, not on wake

Status: **approved 2026-10-05; steps 1 and 2 done; steps 3 and 4 done 2026-11-20 (one open question in step 4); step 5 built 2026-11-20, not yet seen with a real mouse, and not wired into the framework shell.** Owner's rules first, then what the code did before, then the
design, then the order of work and what was decided.

**Measured after steps 1–2** (calculator, automation driver, probe): 400 pointer moves over empty space presented
5 frames — the caret's blinks — against ~307 before; 200 programmatic resizes presented 434 frames against 872,
still one rebuild per resize. The modal-loop frame sink goes through the same update-then-maybe-draw path, which is
step 2.

## The rules

1. **We choose which OS messages wake the loop.** Not every message is a reason to do work now.
2. **Some events earn as-soon-as-possible handling, but nothing forces more than one redraw between frames.**
3. **Redraw only if something changed, and the change itself is what says so** (a `setDirty`, not a wake on
   activity).
4. **Coalescing is the application's choice.** A configurable message *secretary* per kind of message: deliver
   every one, keep the latest, accumulate, or a custom rule. Easy to set, with sensible defaults.
5. **A frame is not redrawn while the one before it is still being drawn** (already done: one frame in flight,
   vexelray `WindowedPresenter.FRAMES_IN_FLIGHT`).

## What happens today

Verified in the code on 2026-10-04; the event-storm survey of the same day measured it.

- **Any OS message ends the park.** `Win32Window.waitEvents` is `MsgWaitForMultipleObjectsEx(QS_ALLINPUT)`.
- **Every pass of the loop draws.** `GuiApp.run` calls `main.frame(...)`, which pumps, then
  `presenter.render(0, this::draw)`; `draw` updates the tree and presents, whether or not anything changed.
  400 scripted pointer moves over a static window gave ~307 full frames in 2 s.
- **The "frame owed" flag exists and nothing asks it.** `Gui.wake(why)` already coalesces wakes to one owed
  frame and `Gui.frameOwed()` reports it — only the automation driver's `settle` reads it.
- **Wakes come from activity, not change.** Every handler wakes on return ("costs one frame per input event
  that finds nothing left to do", `Gui.java` handler executor). `Node.prop` posts every write;
  `Reconciler.setProp` applies it without comparing, so writing the value a prop already has still dirties.
- **What is already bounded:** tactroller samples pointer and wheel once per frame (at most one `PointerMoved`
  and one `Scrolled` per frame); `SetProp`/`SetText` fold per (node, key) in the mutation mailbox; the frame
  ceiling (`maxFrameRateToDisplay`) caps draws at the display rate or 60 Hz, whichever is slower; the 200 ms idle
  floor bounds a missed wake. *Since 2026-10-29 the ceiling caps draws and nothing else: OS input and another
  thread's wake run an update pass when they arrive (pump, input, drain, layout), and that pass's draw waits for the
  next slot. Pointer and wheel are sampled once per pass, so at most once per batch of messages. Since fork 8 (the
  same day) only a pass that drew spends the slot, and a draw does not wait for the GPU either: `GuiWindow` asks the
  presenter `ready()` first, holds the draw when it is not, and the presenter wakes the loop when the GPU is done
  (`whenReady`), so a slow GPU no longer keeps the thread from taking input and messages.*
- **During a drag**, the Win32 modal loop's 8 ms timer pulls a full frame through the frame sink on every tick,
  changed or not.

The waste is not mostly in the messages. It is that **every wake is a full draw and present.**

## The design

### A. Split *update* from *draw*, and draw only on change

Each pass of the loop does two things that are separate today only by name:

- **update** — pump, dispatch input, drain mutations, reconcile, lay out. Cheap, and must run whenever the loop
  wakes: a mutation that arrived without a wake still has to land.
- **draw** — emit the canvas, acquire, record, submit, present. Expensive, and needs a reason.

The loop runs *update* on every wake and *draw* only when one of these is true:

| reason | who says so |
|---|---|
| the tree changed | the reconciler: a mutation that actually changed something (see B) |
| layout moved something | the flex layout, when a computed rect differs from last frame's |
| the window's size or scale changed | the window; `GuiWindow` compares against what it last drew |
| something outside the tree changed | the application, through `gui.requestFrame()` (below) |
| an animation is running | kronometer: its tick writes props, so this is the first row in practice |
| first frame, capture, expose | the loop itself |

`gui.requestFrame()` is the explicit `setDirty` for content the tree cannot see: a viewport whose pixels a GPU
pass rewrote (`SampledColorTarget`), a texture swapped under an unchanged node. Everything that goes through a
`Node` needs nothing from the application.

Consequences:
- A pointer move over a static window costs an update (hit test, hover), and a draw only if hover changed a prop.
- The idle floor stays as a safety net, but it becomes an *update* tick: a missed wake still drains, and draws only
  if what drained changed something.
- The modal-loop timer pulls an update; it draws on the same rules. A move with no resize draws nothing.
- Rule 2 holds by construction: draws happen at most once per pass, and draws are held to one per display refresh by
  the ceiling. (Passes were held too until 2026-10-29; now input and messages run an update when they arrive.)
  Passes nothing posted (pacing that wants a frame, the loop asking itself for one, a draw held for the GPU) are kept
  to the ceiling's rate from the last pass, so they cannot spin.

### B. The change itself marks dirty

- `Reconciler.setProp` / `setText` compare with the current value and **do nothing** when equal — no dirty flag,
  no layout invalidation. (The comparison is on the GUI thread, where the values live; `Node` is a handle used
  from any thread and has nothing to compare against.)
- The reconciler keeps one `changedSinceDraw` bit, set by any mutation that changed something and by layout
  invalidation, cleared when a frame is drawn. That bit is rule 3.
- Handler wakes stay, but now only buy an *update*. Removing them outright is riskier (a handler that posts with
  no wake would stall until the idle floor) and no longer worth anything.

### C. Which OS messages wake the loop

With A in place a wake costs an update, not a frame, so the wake mask matters less than it looks — but rule 1 asks
for control, and the modal loop needs it. Each window classifies what it receives:

| class | examples | effect |
|---|---|---|
| **now** | key, button, char, close, focus, size, DPI, expose | ends the park at once |
| **at frame** | pointer move, wheel | ends the park no sooner than the next frame boundary (last frame start + the display interval) |
| **ignore** | messages the window answers itself (hit-test, set-cursor, the modal timer's own tick) | never ends the park |

Implemented in `Win32Window.waitEvents`: on return, peek the queue; if everything pending is *at frame* and the
boundary is not due, keep waiting for the remainder. The table is a default the application can override per
class. `WM_DPICHANGED` and `WM_DISPLAYCHANGE` become *now* events, replacing the per-frame `GetDpiForWindow`
poll and the once-a-second refresh poll (macOS: `windowDidChangeBackingProperties:`; Wayland: the surface's
preferred scale; X11: XSETTINGS / RandR change notifications).

### D. The secretary

One per `Gui`, standing where input enters the tree today (`InputDispatcher`'s drain), and the only door for
input: the OS path, automation and the harness all come through it, so a test sees what a user's hand produces.

```java
gui.secretary()
   .every(PointerMoved.class)                      // a drawing app: no point dropped
   .latest(WindowResized.class)
   .accumulate(Scrolled.class)
   .filter(KeyPressed.class, k -> !k.repeat());    // or any rule of the app's own
```

Defaults: discrete events (key, button, char, focus, close) are always delivered in order and cannot be set to
drop; a pending continuous event is flushed before a discrete one, so a click lands where the pointer was. Moves
keep the latest position and add up deltas, scrolls accumulate, sizes keep the latest. The discrete queue is
bounded and counts overflow loudly through the probe instead of halting the process.

**`every(PointerMoved)` needs tactroller.** Tactroller adds pointer deltas into a counter and samples once per
frame, so the intermediate points are gone before the GUI sees them. Delivering every one means tactroller keeping
a short history between samples (and the Win32 side reading `GetMouseMovePointsEx` or raw input packets). That
is a tactroller change, and the last step below.

## Order of work

Each step lands, is measured with the probe against today's numbers, and is committed on its own.

1. **B, then A.** Equality in the reconciler, the `changedSinceDraw` bit, the update/draw split in `GuiWindow`,
   the loop consulting it, `gui.requestFrame()`. The largest win and the riskiest; measured against the 400-move
   run (target: frames ≈ moves that changed hover, not ≈ moves).
2. **The modal timer** on the same rules — update every tick, draw on change.
3. ~~**C**: wake classes in `Win32Window`, DPI and display changes as events.~~ — **Done** (2026-11-20): vexelray
   `5b1f58e`. `NativeWindow.waitEvents(timeout, frameBoundary)` sorts by a `WakePolicy` (`WakeKind` → `WakeClass`,
   each kind carrying its default); `Win32Window` peeks the queue by message range (`WakeTable`) without removing
   anything; `GuiApp.wakes(kind, class)` overrides; `onDisplayChange` replaces the once-a-second refresh poll. See
   *Measured after step 3* below for the numbers and the judgement calls.
4. ~~**D**: the secretary, with automation and the harness moved onto it and tactroller's unbounded char buffer
   capped.~~ — **Done** (2026-11-20): `dev.vexelray.gui.core.input.Secretary`, `gui.secretary()` (experimental),
   standing between the input topic's mailbox and `InputDispatcher.handle`; tactroller `a3cde71` caps the Windows and
   X11 char buffers at `InputBackend.CHAR_BUFFER_LIMIT` and counts what went (`charsDropped()`). Automation and the
   harness needed no move: both already publish on `gui.input()`, so the secretary at the drain is their door too.
   See *Measured after step 4* below, and the open question there.
5. **Tactroller pointer history**, for `every(PointerMoved)`. — **Built** (2026-11-20), **not yet seen working
   with a hand on a mouse**: tactroller `a3cde71` (`Tactroller.pointerHistory(on)`, `InputBackend.drainPointerPath()`,
   `InputFrame.pointerPath()`, `PointerSample`; Windows reads `GetMouseMovePointsEx`; `InputPublisher` and the event
   loop send each point as its own `PointerMoved`, placed among the edges by time). The secretary answers
   `deliversEvery(PointerMoved)` and the gui demo's input feed turns history on from it each frame. See *Step 5:
   what is not done* below.

Storm troubleshooting on the probe (per-second rollups, per-mailbox names, a storm detector, cause attribution)
is the separate step after this.

## Measured after step 3 (2026-11-20)

**How, so the next step can repeat it.** The gui demo (`mvn -pl vexelray-gui-demo -am compile exec:exec
-Dautomation=0`, a background run, the Text chapter, nothing focused), not the calculator: the calculator builds
against the installed vexelray-gui, and these steps were measured before installing. Each run is bracketed by two
`ottermate mark`s, and the count is of the probe CSV's `frame.update` rows (a pass that did not draw) and
`frame.present` rows (one that did) between them (`target/logs/vexelray-probe.csv`). Four runs:

- **injected**: 400 `move`s through the automation socket, alternating between two points 10 px apart in the empty
  Activity column — the plan's original 400-move run, on this app;
- **OS motion**: 400 `WM_MOUSEMOVE` posted to the window from another process (`PostMessageW`, one every ~2 ms, so
  about 0.8 s of a fast mouse), which is OS traffic the way a real hand's is and which a background run's driver
  cannot otherwise produce;
- **OS wheel**: the same with `WM_MOUSEWHEEL`;
- **control**: 100 `WM_APP` posted 5 ms apart, a `NOW` message, which should still cost a pass each.

| run | before step 3 | after step 3 |
|---|---|---|
| injected 400 moves | 799 passes, 0 presented | 800 passes, 0 presented |
| OS motion, 400 messages in 0.8 s | 403 passes, 2 presented | 55 passes, 2 presented |
| OS wheel, 400 messages in 0.8 s | — | 53 passes, 2 presented |
| control, 100 `NOW` messages in 0.6 s | — | 104 passes, 2 presented |

(The two presented frames in each OS run are the `mark`s' own: a mark is a write the next frame shows.) Motion and
the wheel now cost a pass a display frame instead of a pass a message, and a message that is a reason to act still
gets its pass at once. Injected input is unchanged, as it should be: the automation socket wakes the loop through
`postWake`, which is a `NOW` message (it is another thread with work), and it is step 4's secretary, not the wake
mask, that decides what injected motion costs.

**Judgement calls, for the author to overrule:**

- **The boundary is the last *pass's* start plus the ceiling's gap,** not the last *drawn* frame's. The design was
  written when every pass drew; since the update/draw split a still window draws nothing, so "last frame start" would
  lie in the past and motion would wake at once, every message. With no ceiling (`maxFrameRate` 0) there is no
  boundary and `AT_FRAME` wakes at once.
- **The race is bounded, not closed.** Peeking marks what is in the queue as seen, so the wait after the peeks asks
  for new input only; a `NOW` message posted between two of the `NOW` range peeks is taken at the frame boundary
  instead, one frame late at most. Closing it fully needs a removing peek, which would reorder the queue.
- **No per-frame `GetDpiForWindow` poll was on the GUI's path to replace.** It is tactroller's, in
  `WindowsInputBackend.contentScale()`, and only runs in `CoordinateSpace.FRAMEBUFFER`; every host here uses `CLIENT`.
  `WM_DPICHANGED` is a `NOW` message and reaches `onDisplayChange`, so the hook a tactroller cache would need is
  there; caching it in tactroller is left for when something uses that space.
- **Windows only.** X11, Wayland and macOS keep the default `waitEvents(timeout, boundary)`, which ends on anything,
  and `onDisplayChange` answers `false`, so `GuiApp` keeps polling the refresh there once a second.

## Measured after step 4 (2026-11-20)

The same four runs as step 3, and a fifth, **sweep**: ten `move`s across the whole window and back (30,450 ↔
1370,450), which crosses the chapter rail's buttons and so changes hover. `published` is moves put on the tree's input
topic, `merged` is the probe's `input coalesced` count (moves that went out inside another), so the tree heard
`published − merged`.

| run | passes | presented | published | merged |
|---|---|---|---|---|
| injected 400 moves | 800 | 0 | 800 | 0 |
| OS motion, 400 messages | 51 | 2 | — | — |
| OS wheel, 400 messages | 51 | 2 | — | — |
| control, 100 `NOW` messages | 103 | 2 | — | — |
| sweep, 10 crossings | 647 | 72 | 640 | 55 |

Nothing that step 3 bought moved, and nothing new is drawn: the secretary changes what the tree *hears*, not how
often the loop runs. A paced driver's steps mostly land a pass apart, so the 400 short moves merge nowhere; on the
sweep 55 of 640 steps (54 drains) arrived two to a drain and went out as one, which before this step were two hover
tests each. The OS path is unchanged by construction: tactroller samples the pointer once a pass, so it never
publishes two moves into one drain.

**What changed for tests, and the judgement call in it.** Four tests published several moves and dispatched once,
asking about each move (`DragCaptureTest`, `InteractionStateTest`, `PointerTest`, and automation's
`CursorTest.aPathProvokesHoverOnWhatItCrosses`). Each now says `secretary().every(PointerMoved)`, with the reason
beside it. That is the plan's "a test sees what a user's hand produces" taken at its word: a hand that crosses a box
inside one frame does not hover it, and now neither does a script that publishes a whole path into one frame. The
automation socket's guarantee that a path provokes hover on what it crosses still holds in a real run, because its
steps are paced 8 ms apart and each wakes a pass of its own; a driver that needs it under load sets `every`.

**Open question for the author — overflow.** §D says the discrete queue is bounded and *counts overflow loudly
through the probe instead of halting the process*. That queue is the atchung mailbox in front of the dispatcher
(`InputDispatcher.MAILBOX`, 4096, `Backpressure.FAIL`), and it still halts: atchung's policies are fail, block or a
silent drop, none of them counts, and Decided 3 says the framework never drops discrete input. Counting instead of
halting means either a lossy policy that counts (an atchung change) or an unbounded queue with a loud high-water mark.
Left as it was until the author picks. Tactroller's char buffer, by contrast, is capped with the oldest dropped and
counted (`charsDropped()`): it guards a backend nobody drains from holding the whole desktop's typing, the same rule
its edge queue already had, and a drained backend reaches the cap only after its loop stopped through 4096 typed units.

## Step 5: what is not done (2026-11-20)

- **Not measured.** A background run's window is deaf to the real mouse by design, and its tactroller backend drains
  nothing (`unattended`), so an agent cannot produce the history this reads. What is pinned is the logic around it:
  `PointerHistoryTest` (a snapshot carries the path only with history on), `InputPublisherTest.aPathGoesOutPointByPoint…`
  (points around a press in time order, deltas adding up to the frame's motion), `SecretaryTest` (the question the
  feed asks). The measurement to take at the desk: the gui demo with `gui.secretary().every(PointerMoved)` and a
  quick stroke, counting `PointerMoved` heard against frames; expect several a frame, where without it there is one.
- **Windows only.** X11 (XI2 motion events) and macOS (coalesced `NSEvent`s) keep no history yet and answer an empty
  path, so `every(PointerMoved)` there still hears one move a sample.
- **The framework's shell is not wired.** `vexelray-framework`'s `TactrollerInputBackend` pumps tactroller for every
  application on it and has to make the same one-line call the demo's `WindowFeed` makes
  (`tactroller.pointerHistory(gui.secretary().deliversEvery(PointerMoved.class))`). That repo had uncommitted work in
  it during this step and was left alone; until it is wired, `every(PointerMoved)` in a framework application merges
  nothing but still hears one move a sample.
- **Under a `RAW` pointer lock** there is no path (the pointer is pinned; the relative deltas are the motion).

## Decided (2026-10-05)

1. **Viewports request their own frames.** A target from `GuiApp.viewport(...)` requests a frame whenever it is
   rendered into, so the common case needs no `requestFrame()` call.
2. **The idle floor stays**, as an update-only tick: a missed wake still drains, and draws only on change.
3. **The framework never drops discrete input** (key, button, char, focus, close). An application's own filter
   may — that is its decision; a drop under load is not.
