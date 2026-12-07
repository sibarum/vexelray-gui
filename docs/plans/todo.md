# vexelray-gui — TODO

Deferred work, each with enough context to pick up cold — mostly work that was identified while doing something
else and correctly left alone at the time.

Ordered within each section by "would I regret not doing this", not by size.

---

## 0. Found by the framework's witnesses

Both were found by `vexelray-framework`'s long-running witness (W3), a generated application whose one component
ticks to itself about a hundred times a second, and are written up there in `docs/architecture.md`, *what the
long-running witness found* and *what the pacing measurements found*. **§0.1 is a mismatch between the
documented ceiling and shipped behaviour**, and after measuring it is a question about intent more than a defect.
§0.2 is documented behaviour that turns out to be a trap; this repo's half of it is done and the rest is the framework's.

### 0.1 `GuiApp.maxFrameRate`'s 60 Hz is not in force, and it is not clear it should be

**Resolved: the ceiling is kept, it holds against wakes, and it follows the display.** Read this first; everything below it
is the reasoning that led here and is kept because its diagnosis of the mechanism holds. What probing the stall at the
start of an animation found ([`vexelray-framework/docs/architecture.md`](../../../vexelray-framework/docs/architecture.md),
*what the stall probes found*): the loop with no ceiling in force ran four to six frames about 1 ms apart after a park,
all inside one refresh interval, until the present queue pushed back with a 14 to 20 ms wait. Each frame is stamped when
it is drawn and shown a refresh later than the one before, so the animation crawled and then lurched. So the question
this entry asked, *is a ceiling the intent*, has an answer: **a ceiling at the display's refresh interval is what makes
the frame rate and the animation's clock agree**, and it is not a power saver. Three changes, all committed:

- **The ceiling holds against wakes.** `postWake` sets a flag; if the only thing that ended the park was a wake, the loop
  sleeps out the rest of the gap with `LockSupport.parkNanos` and draws then. The flag is cleared at the start of a frame,
  so a wake posted *during* a frame, which is the usual case (the clock's tick wakes the loop from inside it), is kept.
  The gap is measured from the frame's **start**, not its end; from the end it came to frame time plus the interval,
  125 fps on a 144 Hz display.
- **It follows the display.** `maxFrameRateToDisplay(fallbackNanos)` reads `NativeWindow.refreshIntervalNanos()` from the
  main window about once a second and holds the loop to it; the fallback stands where the window cannot say. The
  framework uses it with 60 Hz as the fallback. `maxFrameRate(nanos)` is unchanged, for a ceiling below the display.
- **The earlier draft's premise was wrong, and this entry's own *Status* paragraph (below) says why**: a re-park that
  calls `waitEvents` again returns at once, because `MsgWaitForInput` returns while the wake's `WM_NULL` is unread.
  A timed sleep does not have that property, which is what makes it work, and it has a cost.
- **Later (2026-10-25): the ceiling holds against OS input too, and stops at 60 Hz.** Input ended the park and was let
  through, so a pointer sweeping a window on a ~240 Hz panel ran a frame (a hit-test and a `PointerMoved`) per mouse
  message, about 250 a second, focused or not. The loop now sleeps out the rest of the gap whatever ended the park; the
  messages wait in the queue and the next pump takes them, motion summed. `maxFrameRateToDisplay(fastestNanos)` follows
  the display only down: its argument is the shortest gap it will set, and the framework passes 60 Hz. A GUI has nothing
  to show faster.

**The cost, stated plainly: OS input that arrives during that sleep waits for it.** At most one refresh interval, 6.9 ms
at 144 Hz and 16.7 at 60, and only when a wake (not input) ended the park, so a click on an idle window is unaffected and
a click during an animation can be that late. The *Costs nothing in input latency* line in `maxFrameRate`'s javadoc is now
true of input that ends a park, and not of input that lands inside the remainder of a gap. The clean answer is the one the
*Status* paragraph names, a Win32 event waited on beside the queue so a wake never leaves a message behind and the
re-park can be `waitEvents` again. That is in `vexelray-os-windows`, and it would restore the promise.

- **Later still (2026-10-29): the ceiling caps draws, not passes, and the cost above is gone.** Input, logic and drawing
  run on their own clocks (vexelray-framework's ROADMAP, fork 7). OS input and another thread's wake end the park and
  run an update pass at once: pump, input snapshot, dispatch, drain, layout. The pass draws only if the ceiling's slot
  has come; otherwise its draw stays owed and the loop parks until the slot, still woken by input. The sleep-out is
  gone, so input inside a gap is no longer left unread, and the re-park is `waitEvents` again. A wake the loop posts
  to itself (motion, a relayout, a widget's write) is a draw request held to the slot and posts no OS message, which is
  what keeps the loop from spinning through a gap. The pointer sweep this entry was about now costs an update per
  batch of mouse messages (hit-test and hover), and still at most one draw a slot. Held by
  `LoopCountersTest.aWakeInsideTheCeilingsGapIsTakenAtOnceAndOnlyItsDrawWaitsForTheSlot`.

Still open: the compositor's rate is read, not the window's monitor (a per-monitor read is not written), and Linux and
macOS report no interval and keep the fallback. First animation after a cold start still has one late frame (4 to 6 ms
before the animation's first tick arrives, most likely cold code; the thread hand-off is measured at 50 to 100 us).

**Revised after measuring the pacing (read this first; the paragraphs below it are the first reading).** On a
machine whose display appears to run at 144 Hz: an ordinary 600 ms pulse ran **~143 frames a second**, and 35 million
node writes in 3 s, with a wake behind each, plateaued at **~145**. So the ceiling holds nothing that wakes the
loop, animations included (the krono clock's wake every tick ends the timed park just as a component's does),
and **the presenter is what throttles**, to the display's rate. That means:

- There is **no runaway.** The "busy loop at a kilohertz" below was inference and is wrong: the presenter blocks.
- *Animate at vsync speed* is **already true**, by the presenter and not by any timer.
- **Enforcing the ceiling would be a regression against that goal**: it would hold a 144 Hz display to 60.

So the decision is what `maxFrameRate` is for. Either it goes, since the presenter is already the pacing, or it
becomes an opt-in power saver below the display's rate, in which case it wants to be derived from the display
rather than a constant, and *then* the wake has to be made honourable, which is what the rest of this entry
works out. Nothing below is worth building until that is answered.

Also measured, and not a problem: a wake from a parked loop reaches the next frame's start in a median
**1.03 ms** (p95 1.6 ms), so the park does not cost latency on this path. The click path measures the same: a median
1.3 ms from the frame that takes a click to the frame that draws its result. (An earlier version of this entry
blamed Tactroller's 125 Hz polling thread for input latency; the framework never starts it and takes a `snapshot()`
per frame instead, so that was wrong.) **What the measurements did find is a hiccup at the start of an animation**:
one or two frame gaps of 20 to 30 ms, at about 30 ms and 60 ms in, every time, in a loop whose median gap is a steady
6.94 ms. See `vexelray-framework/docs/architecture.md`, *what the pacing measurements found*.

**The ceiling turns out to cost something, at one moment.** Probing that hiccup showed the loop's ceiling wait
delays the frame after a click by 16.6 ms whenever a `krono.ramp` posted from a handler is waiting for its first
tick: the post lands after the frame's CLOCK stage, nothing wakes the loop again, and `budget = max(0, minFrameNanos)`
parks it for the whole gap. So in the animation's first ~20 to 30 ms the ceiling is the *cause* of the late frame,
not the protection it is meant to be, which is a second argument for the "drop it" answer above. (On Windows 11 the
wait then also overshoots to ~28 ms for a process whose window is not in front; see `vexelray-os-windows` below.)

**The first reading, kept because its diagnosis of the mechanism still holds.** A component driving the loop by
wake, about 100 a second, ran **104 frames a second** against
`maxFrameRate(16_666_666)`, the 60 Hz the framework sets. Idle, the same loop ran about 7 a second and parked as
designed, and stopped, it went back to parking, so the wake path itself is sound. It is the ceiling that is not.

**Why:** the ceiling is a timed park. `budget = Math.max(budget, minFrameNanos)`, then
`main.window.waitEvents(budget)`, so it bounds how long the loop *waits* and not how soon it *draws*. A wake
posted by a worker (`GuiApp.postWake`, which is `main.window.postWake()`) is a message on that queue and ends the
park early, exactly as OS input does. `maxFrameRate`'s own Javadoc says so — *"the wait ends early on OS
input regardless"* — and a wake from a worker cannot be told apart from it. So the ceiling limits only frames the
loop draws of its own accord (an animation), and anything that wakes it draws at its own rate until the presenter
blocks.

**Why it matters:** *(withdrawn: this said a busy loop at a kilohertz, and the storm measurement shows the
presenter holds the loop at the refresh rate. The ceiling only matters if it is meant to lower that rate.)*

**The shape of a fix, if the ceiling is kept:** a wake earns a frame no sooner than the ceiling allows since the last present, and is
**remembered, not dropped**, since dropping a wake is the parked-loop failure this whole design exists to prevent.
OS input has to stay exempt (*"costs nothing in input latency"* is the promise), so the two have to be told apart:
either `postWake` sets a flag the loop reads before deciding how long to wait, or the loop re-parks for the
remainder of the gap when the only thing that woke it was a wake. It changes frame timing under an unchanged
signature, which is why it is a decision and not a slipped-in line.

**Status (superseded by the resolution at the top: the same flag now re-parks with a timed sleep and works). The draft as
first written, which does not work on Windows, measured.** It sets a
`wakePosted` flag in `postWake` and re-parks for the rest of the gap when the flag is what ended the wait. With
it installed, the witness still ran **99.8 frames a second**. The cause is one level down: `Win32Window.waitEvents`
is `MsgWaitForInput`, which returns while any message is pending, and `postWake` posts `WM_NULL`, which stays in
the queue until `pumpEvents` reads it. So the re-park's second `waitEvents(left)` returns at once with the wake
message still queued, the flag is already consumed, and the loop draws. (`NativeWindow.waitEvents` says as much:
*"peek drains whatever is there, this waits for there to be something"*.) The draft's logic is right and its
premise, that a wait can be repeated, is not true of this backend. Two ways out: give `postWake` a wake that
`waitEvents` consumes (a Win32 event object waited on beside the queue, so a wake never leaves a message
behind), which is the clean one and is in `vexelray-os-windows`; or drain the queue before the re-park, which
needs someone to say it is safe to call `pumpEvents` there, since it is also where input is read. The other
backends need the same look before they are assumed to behave.

**Guard:** the framework's `PacingMeasurementTest` prints the numbers (`PACING pulse #1 frames 88 in 610ms`,
`PACING storm frames 434 in 3000ms`) and asserts nothing. Whichever way the decision goes, a harness test in
`vexelray-gui-harness` is the right place for the assertion: frames counted across a pulse against the intended
rate.

### 0.2 `settle` answers `ok` for an application that never goes quiet

The witness's metronome ticks to itself and `Automation.settle` answered `ok`, in the gap between two ticks. That
is what its Javadoc says — *"exact about the frame loop and the clock, and blind to application work still in
flight"* — and a component ticking to itself is that work. It is the same blindness the `Gui.frameOwed` note
records from the other side.

**The trap:** there is no way for the socket to say *this application does not go quiet*. A script that calls
`settle` before `shot` on an animating window photographs it mid-change and is told `ok`, which is the flakiness
`settle` was written to remove.

**This repo's half is done (2026-11-16), and needed no new seam.** The busy flag is `Timeline`: it was always the
host's predicate, and the framework's driver has handed over its shell's debt beside the clock since phase 5 (jobs
not finished, logic-lane messages not delivered, `Shell.owesNothing`/`owed`). `Timeline`'s and `settle`'s javadoc now
say it is the host's whole declaration of "not quiet yet", and `docs/reference/automation.md` (*what `settle` does and
does not promise*) and the ottermate guide say loudly that `ok` is not "the window is still" and a photograph of an
application that does not go quiet waits on a landmark.

**Left, in `vexelray-framework`:** the metronome still reads as quiet between beats, because its beat is
`Timer.every`, and a live schedule is owed by nobody until it fires. The timer has to count: a live `every` (and a
pending `after`) owed while it stands, with a reason line naming the topic and period, folded into
`Shell.owesNothing()` and `owed()`. Then the witness's `settle` refuses by name after 10 s, as a repeating cue does,
instead of answering `ok`. Nothing here changes for it.

---

## 1. Dispatch conversions

**The rule** (see `vexelray-gui-typeset`, `DispatchGuardTest`): a sealed switch is not allowed, and neither is a
default case that throws. Both are the same failure — behaviour living somewhere other than the type it belongs
to. A switch over a type hierarchy is dispatch written by hand; a `default:` that throws says the type permits a
state the code cannot handle, which means the type is wrong.

The rule was adopted after `-typeset` was designed under it. Everything below predates it.

**The two halves are enforced at different widths.** *No throwing default* is checked on every module in
`Bytecode.INSPECTED` — no module has one, so there was nothing to convert. *No sealed type* is checked on
`DispatchGuardTest.RULED`, currently `[GUI_TYPESET, GUI_PLOT, GUI_DRAW, GUI_KEYMAP]`; **adding a module to that
list is the definition of done for converting it**. §1.5 was the last of the conversions listed here, but `-core`
still cannot join: `Trigger` (`permits Shortcut, Gesture`) is sealed, and was not on this list (see §1.5).

### 1.1 ~~`Length` — sealed, switches on itself twice~~ — **Done**

`resolve` is abstract on `Length` and each of the nine records implements it; `growFactor` defaults to 0 and is
overridden by the two lengths that have one, `Grow` and `FillT`. Both switches are gone with the seal, and so is
the `default -> 0f` that the second one needed. `MinSizeAndZoomTest` and `FlexLayoutTest` are unchanged and
green, which is what says the behaviour did not move.

The `-1f` the flex keywords returned is now `Length.FLEX`, named because a caller testing for it is asking "did
this defer to the layout?" rather than "is this negative?".

Nothing outside had to change. `FlexLayout` tests lengths with `instanceof`, which an open interface serves as
well as a sealed one, and `krono`'s `Lengths.LERP` already carried a `default` arm because it is a *pairwise*
blend and could never have been exhaustive on one operand anyway.

**Still sealed, and blocking `-core` from `RULED`:** `Trigger`, found closing §1.5; `InputEvent` is open now.

### 1.2 ~~`Mutation` — sealed, dispatched from outside~~ — **Done**, as a sink

The sink shape, as argued for here: `Mutation.emitTo(Mutation.Sink)`, with `Reconciler` the only implementation.
Each of the eight mutations calls the one sink method that means it, and `Reconciler.apply` is `m.emitTo(this)`.

**`STAGES` did not move, which was the point.** A mutation record never touches a `RetainedNode` field — it
names an operation, and the write stays in `Reconciler`, a class the model-writer guard already admits. The
direct shape (`applyTo(root)`) would have been the shorter change and would have widened that list to eight more
classes, dissolving the guarantee it exists to hold. `ModelWriterGuardTest` is untouched and green.

Named `Mutation.Sink` rather than `ModelWriter` as sketched above, to match `Picture.Mark`/`Picture.Sink` — the
pattern CLAUDE.md names, and the one a reader will already have met.

The set of *operations* is closed (seven methods, no defaults, so a new one cannot be added without every sink
answering for it) and the set of *mutations* is open. `Batch` needs no sink method: it emits its members in
turn, because a group is a fact about how edits were queued rather than something done to the tree.

Nothing outside `Reconciler` pattern-matched on `Mutation`, so the switch really was the only thing that knew
the kinds.

### 1.3 ~~`Edit` — sealed, dispatched from `Document`~~ — **Done**

`Edit.apply(Document) -> Document` per record; `Document.apply(Edit)` is one delegation. `TextEditTest` and
`SpanTest` unchanged and green.

**No sink needed, unlike §1.2.** A document is immutable and `apply` returns a new one, so resolving an edit
writes nothing and there is no single-writer guarantee to route around. The purity the Javadoc already required —
this is a `State` committer body and may run more than once on CAS retry — carries over unchanged, which is what
methods on immutable records are good at.

`Document.replace`, `previousBoundary`, `nextBoundary` and `clamp` went from private to package-private, because
the edits resolve themselves now and those are what they resolve *to*. `replace` is still the one
content-mutation path: an edit that changed content any other way would produce no `TextEdit`, so spans would not
remap and history would have nothing to record. That is worth watching if an edit is ever added outside this
package — the widening is to the package, not to the world.

### 1.4 ~~`GuiApp` — a throwing default on our own value~~ — **Done**, by deletion

`default -> throw new IllegalArgumentException("unsupported component count " + components)`, in
vertex-attribute setup. This and §6.7 were the same eight lines described twice, from opposite directions:
here as a throwing default worth converting, there as the fifth copy of a mapping upstream had just
deduplicated four times over. §6.7's answer settles both — the switch is gone rather than converted, because
`GraphicsPipeline.VertexAttribute.floats` already owns the mapping beside the type that carries a
`VK_FORMAT_*`.

**Worth keeping, because it is not what the note expected.** The note reached for "make it a type with the
mapping on it", and the throw is still there — one layer down, in the module whose value it is. That is the
same conclusion the rule reaches by a shorter route: behaviour belongs to the type it is about, and a
`VK_FORMAT_*` is Vulkan's, not ours. The cheapest fix for a throwing default is sometimes finding out that
somebody who owns the domain has already made the decision, and refusing 3 components is now theirs,
documented, rather than ours by accident.

### 1.5 ~~`InputEvent` — sealed, and the switch is the documented API~~ — **Done** (2026-11-20)

As specified, in both repos at once. tactroller (`b0ad8d7`): `InputSink` has one method per kind with the event's
fields, every one a no-op default, and `InputEvent` is unsealed with `emitTo(InputSink)` on each record. Its
Javadoc, `Tactroller`'s and the README now show a sink, and say why there is no switch. `InputSinkTest` pins that
each record calls its own method and that a sink overriding nothing hears nothing.

`InputDispatcher.handle` keeps everything it does for every edge where it was, ahead of dispatch: the hold behind
a chord that sent a message, the per-frame key budget, the touchpad recogniser, a latched drag and the drag
recogniser. Then it is `e.emitTo(routes)`, and each case body is an override on `routes`. The left and right
buttons, which were two guarded cases each, are one override each that asks which button it is.

**The scope note was wrong: there was more than one dispatch site.** tactroller itself had two more switches over
`InputEvent`, in `DragGesture.feed` and `TouchpadGesture.feed`, and both are sinks now. `InputDispatcher` had
three more type tests ahead of the switch, which are sinks too: the key budget (`KeyBudget`), `latchedPointer`
(`Latch`) and `feedDragGesture`'s filter (`DragFeed`). `CursorTest` switched over the stream to read
timestamps, and does it with a sink now. Siblings outside these two repos still test `InputEvent` kinds with
`instanceof` (one kind, or a short chain): `vexelray`'s `Fathom`, `vex-suite-common`'s `PictureViewer`,
`vexelray-codec`'s `ImageView`, `vexelray-designer`'s `Viewport`, `vexelray-sim-core`'s `OrbitControl` and
`vexelray-sim-fluid`'s `FluidView3`. They still compile against an open `InputEvent` and were left alone. Test
assertions that check a kind with `instanceof` (`InputPublisherTest`) were also left. The same dispatcher still
switches over two other sealed tactroller types, `DragEvent` (`onDragGesture`) and `GestureEvent` (`pinch`),
and `-core` has a sealed type of its own, `Trigger`. Those are what still keep `-core` out of `RULED`.

The original entry: `tactroller/tactroller-api/.../InputEvent.java:26` (sealed, 8 records),
`vexelray-gui-core/.../input/InputDispatcher.java:410` (the switch).

Cross-repo, and **we own both** — `sibarum.tactroller` is ours, not third-party. The `sibarum.*` groupId reads
external; it is not.

The type's own Javadoc tells consumers to switch over it ("Switch over the permitted subtypes to handle events",
with an eight-case example). So this is not a slip — the switch is the intended API, which makes the conversion a
real API change to Tactroller rather than an internal tidy.

**Putting the method on the type does not work here.** `InputEvent.KeyPressed` cannot own hit-testing and focus
logic; Tactroller must not depend on the GUI. The sink is the right shape, defined in `tactroller-api`:

```java
public interface InputSink {                       // one method per event kind, all no-op by default
    default void keyPressed(Key key, long t) {}
    default void pointerMoved(int x, int y, int dx, int dy, long t) {}
    default void charTyped(int codepoint, long t) {}
    ...
}
```

with `InputEvent.emitTo(InputSink)` implemented per record, and `InputEvent` unsealed.

**Note the deliberate difference from `Placed.Sink`** (typeset), which has *no* defaults. Same inversion, tuned
oppositely, for a reason worth keeping straight:

| | Defaults | Why |
|---|---|---|
| `InputSink` — a producer-owned event stream | **no-op defaults** | Most consumers legitimately ignore most events. A new event kind must not break them, and a consumer declares its interest by what it overrides. |
| `Placed.Sink` — an alphabet a consumer must render | **no defaults** | A renderer that silently drops a draw kind is a bug. The compiler should catch it. |

Copying the wrong variant is the easy mistake here.

**Scope, verified:** exactly one dispatch site exists — `InputDispatcher.handle`. Nothing in `vexelray`,
`dasum-gui-shi`, or the demo repos switches on `InputEvent`. So the blast radius is one method, plus the
Tactroller API change and its Javadoc.

**Sequencing:** Tactroller must be built and installed to the local `.m2` before vexelray-gui will compile against
the new API. Do it as one change across both repos, not two.

**Risk:** `InputDispatcher` is the largest class in `-core` (977 lines) and carries the most behavioural tests.
The conversion itself is mechanical — each `case` body becomes an override — but `handle` also does work for
*every* edge ahead of the switch (the per-frame key budget, the touchpad recogniser), and that must stay ahead
of it. Easy to lose when the switch becomes eight methods. `KeyClaimTest`, `WheelScrollTest`, `DragCaptureTest`, `KeyboardFocusTest` and `TextInputTest` are the ones that
would notice.

### 1.6 ~~Mechanise the second half of the rule~~ — **Done**

`ThrowingDefaults` walks from each `tableswitch`/`lookupswitch` default label to the first instruction that ends
the block, and reports the ones ending at `athrow`. Enforced by `DispatchGuardTest.noThrowingDefaults` on every
module in `Bytecode.INSPECTED`, not just `RULED` — the survey that preceded it found no throwing default
anywhere, so unlike the sealed half there was no conversion to stage.

**The thing that made it more than a walk.** An exhaustive switch *expression* has no `default:` in its source
and javac emits one regardless: `MatchException` when the patterns were exhaustive at compile time,
`IncompatibleClassChangeError` when an enum has gained a constant since. Reporting those would have made the rule
unsatisfiable — every exhaustive switch would violate it, which would push authors back toward the hand-written
dispatch the rule exists to remove. So the thrown type decides, and `COMPILER_FALLBACKS` is the compiler's
vocabulary. This was settled against real javac output rather than assumed: a fixture of five switch shapes
compiled and scanned, where the exhaustive one does emit `new MatchException; athrow` on its default target.

The walk stops at the first branch or return after the default's label, so a default that tests something and
returns is not reported even when a `throw` appears further down the method. The cost is that a default throwing
only after a branch is missed — that shape is not a case-is-impossible claim, which is what the rule is about.

---

## 2. Typeset — obligations already decided

Not open questions; decisions taken in P0 that later phases must honour. Listed so they are not rediscovered.

- ~~No switching on `Extent`, `Align`, `Anchor.Kind` or `Slot` at P2.~~ **Done.** Each carries its own function:
  `Align.offset(content, column)`, `Extent.resolve(natural, available)`, `Anchor.Kind.baseline(...)`, and `Slot`
  answers `leading()` / `above()` / `stacked()` / `sideShift(metrics)`. No switch reads any of them.

  A side effect worth knowing: an enum with constant-specific bodies compiles to a *sealed* class permitting its
  anonymous constant subclasses, so `DispatchGuardTest` flagged the cure. `Sealing` now excludes enums, with a
  test saying so on purpose — penalising a constant body would push authors back to the switch it replaced.
- ~~`Layouts` must not survive P2.~~ **Done** — deleted. Each built-in arranges itself inline, which also makes
  the seven look like what an application would write rather than like something with a framework helper.
- ~~Containment must become an assertion at P2.~~ **Done** — `GeometryTest.everyConstructStaysInsideItsOwnBox`
  checks every draw of every construct on both axes, measured with the atlas the engine used.
- ~~A style context must exist by P3 to carry cramped and display style.~~ **Done, by finding there is no
  context.** Display/inline is a choice of recipe (`Recipes.limits`); cramped is `Arrangement.headroom()` /
  `footroom()`, derived from the gaps a container already reserves. docs/typeset.md §5 is rewritten around it.
- **A nested attach can exceed its allowance by up to twice the reserved gap.** Known, bounded, and left alone.
  `Attach` clamps a side satellite against its *core's measured* ascent, and passes its room down to the nucleus
  — so in `a / b²ᶜ`, where the denominator's nucleus is itself an attach, the inner script may consume the room
  and the outer clamp then allows the same room again above the result. Satellites do not have this problem: the
  clamp reads their measured ascent, so anything they raised internally is already counted. An exact fix needs
  the nucleus's *unclamped* ascent as well as its actual one — two lays, or a second field on `Placed` — and
  neither is worth it for the growth of one gap in a construct this rare. Revisit only if a real document shows it.
- ~~**Hysteresis policy for the tone map's slope, before P6.**~~ **Closed — the policy is that there is none,
  because the solve is already stable.** Four properties, each a test in `ToneMapTest`, written up in
  docs/typeset.md §4.3.1: the slope does not depend on the pixel basis at all (so zoom cannot make it shimmer,
  and P6's gate was watching an axis where jitter is not expressible); it is already a five-valued staircase over
  thirteen depths, so there is nothing left to quantise; while it is compressing the block sits exactly at the
  ceiling, so added nesting redistributes the interior and does not move the block; and it is Lipschitz in the
  block's range with the legible window as the bound, which covers content the shipped profile does not author.

  A 1/8 slope grid was built and measured before the staircase was noticed. It moved the ceiling crossover from
  seven levels to four and bought nothing, and it is not in the tree. What is left is a real visible change when
  a whole nesting level is added — the compressor responding to its input, which no policy should suppress and
  no threshold could have caught anyway. Hysteresis would also have been *state*, so the same document would
  render two ways depending on how it was reached: a headless snapshot, a remote client and any cold re-render
  would all disagree. `solve` stays a pure function of `(Stats, bounds, basePx)`.

  Also wrong in the old note: "ugly to retrofit". The quantising version was one line in `solve` and one field on
  `ToneBounds` — which is a small argument for having looked at the numbers five phases earlier.
- ~~**A one-line `Gui.rootEmPx()` accessor.**~~ **Done in P4**, exactly as scoped: a plain `float` accessor, not
  the whole `LayoutContext` (viewport-dependent, would couple a widget to a layout type) and not a `State`,
  because nothing can change it. `TypesetBlock` subscribes to `zoom()` and `dpi()` for the rebuild trigger and
  reads this for the basis.
- **Decide whether the engine memoises `lay`.** It does not today. `arrange` is contractually pure, so the option
  stays open, but a box that iterates — a relaxation pass, a shrink-to-fit — will re-lay the same child many
  times and pay for it every time. Worth measuring before P6 rather than assuming either way.
  (P6 landed 2026-11-20 without it: the demo's trees are small. Still open.)
- ~~**The node projection must emit `Length.dp`, not `Length.em`.**~~ **Done in P4** — and the conclusion was
  right while the premise was not, which is worth keeping. The note said the solved basis "already includes zoom
  and DPI". It includes zoom and must *not* include DPI: `dp` resolves as `v · dpi`, so a basis carrying density
  would apply it twice, and a legibility floor expressed in device pixels shrinks physically on exactly the
  displays where legibility is at stake. The block solves at `rootEmPx · zoom` and lets `dp` supply the one
  remaining factor. `ProjectionTest.densityIsAPureScaleAndZoomIsNot` pins both halves.
- **The projection rebuilds every node on each basis change — measure it before P6.** This is what replaced
  hysteresis as the live-behaviour concern, and unlike hysteresis it is real: `TypesetBlock.rebuild` removes and
  re-creates the whole subtree on every zoom or DPI commit, so a zoom drag is a remove-plus-create per glyph per
  commit. The tone map's slope cannot change with the basis (§4.3.1), so the draw list keeps its exact shape and
  only its numbers move — which means node reuse needs no diffing: same content plus same draw count implies the
  nodes are positionally interchangeable, and the rebuild becomes a prop update. Cheap to do, but measure first;
  the whole-subtree rebuild was a deliberate P4 choice and a draw list is small.
  (P6 landed 2026-11-20 without this measurement; the Typeset chapter's zoom buttons and depth control are
  where to take it. Still open.)

---

## 3. Deferred capabilities

Wanted eventually, deliberately not now.

- ~~**`ottermate` attaches to a session with no port.**~~ **Done** (`48b0260`), as *discovery*: every automation
  server writes `~/.vexelray/automation/<app>-<pid>.auto` and holds a lock beside it, `ottermate list` shows them,
  `--app`/`--pid` choose, no target drives the one live application, and none falls back to 7654. The file is
  written by `AutomationServer` rather than the framework's `Driver`, so applications not on the framework are
  found too. **Left:** the guide's §1 still has the `PATH` edited by hand; it says to source `~/.mainframe/env.sh`
  once mainframe's `docs/stack-env.md` plan has shipped that file, which it has not.
- **Headless running** (out of v1 of that plan): landed as background runs, which are cloaked, unreachable windows
  with input only from the socket, chosen by the agent's environment. See [background-runs.md](background-runs.md).
  A truly windowless run is still open, and nothing presently needs it.

- **A diagonal draw.** `Placed.Sink` has `glyphs` and `bar`; `bar` is axis-aligned and a `Node` in the projection
  is too, so a diagonal line cannot be drawn at all. A commutative-diagram arrow is the first real thing an open
  box set will ask for. Widening `Sink` is the decision, and it reaches the node projection (which would have to
  bypass `Node` for `Canvas`) and any remote consumer.

  **The target now exists.** `vexelray-gui-draw` is a `Picture` of marks with a `line` at any angle, drawn on a
  node as one prop and exportable as SVG — which is exactly the "bypass `Node` for `Canvas`" the note was
  describing, already built and already clipped to its box (docs/drawing.md). So what is left is the narrow
  decision this note always was: widen `Placed.Sink` by one operation, and project a typeset block onto a
  `Picture` rather than onto floating nodes. The two sinks are close enough — `glyphs` and a box fill — that it is
  a projection rather than a redesign, and the remote consumer's half of the question is unchanged.
- **Selection.** Insured, not built: every `Box.Run` carries an app-supplied `sourceRef` and reading order is a
  published guarantee. Adding selection later should be purely additive.
- **Wrapping structured text.** A typeset block is a fixed-aspect atom in v1 — right for equations, wrong for
  prose. Wrapping makes measure two-pass.
- **Prose with inline math.** Flat styled prose belongs on `Span`s (one text node); structured content belongs on
  the box IR (one node per run). A paragraph containing one inline fraction is the awkward case neither path
  serves well. Known, unsolved, deliberately postponed.
- **Soft-knee tone curve.** Slope 1 near the root, compressing harder at the extremes — a photographic S-curve.
  Buys a few more levels of nesting before the size ceiling yields. The linear solve ships first.
- **Global constraint solve across the tree.** Tree-local layout is free under the current SPI (multi-pass within
  a box, fixed-point over a subtree — a force-directed graph is one box). A constraint between a node in one box
  and a node in another needs collect-then-solve-then-place: a different engine shape, not an extension.
- ~~**A context menu the keyboard can reach.**~~ **Done** (2026-11-18). The walking half had landed already
  (`afd2dbb`), as this entry said it should. `ContextMenu` claims Up, Down, Home, End, Enter, Right and Left at
  `VISIBLE` beside Escape. It has one marked line, and the pointer resting on a line moves the mark there. The
  opening half is now a dispatch path next to `onContextMenu`. Shift+F10 is the dispatcher's third default
  claim, after Tab and Shift+Tab. It walks up from the focused node exactly as a right click walks up from the
  node it hit, and hangs the menu from the lower left of that node's box as the layout last placed it. The
  presenter needed one more word for this, `MenuPresenter.presentFromKey` (a default that shows the menu as a
  click would), so that `ContextMenu` starts with its first line marked. Nothing is published on `clicks()`,
  because no click happened.

  **Building it found a gap in what "the focused node" means.** `ListView` and `TreeView` hold focus on the
  container, but their menus are on the rows (`ListView.java` and `TreeView.java`, `onContextMenu(row, ...)`).
  So Shift+F10 on a focused list finds no menu on the way up. The lead row is the node the keys are on, and
  nothing tells the dispatcher so. The fix probably belongs on `Seams`, as a way for a widget to say which of
  its nodes stands for it when the keyboard asks. That is a new door, so it was not added.

  ~~**Left:** the Menu key.~~ **Done** (2026-11-20). tactroller appends `Key.MENU`, mapped to VK_APPS on Windows,
  the `Menu` keysym on X11 and `kVK_ContextualMenu` on macOS. The dispatcher claims it beside Shift+F10, to the
  same `openFocusedMenu`, so it does exactly what Shift+F10 does (`FocusedMenuTest`).
- ~~**Checkable and nested items.**~~ **Done**, mostly before this entry was closed, and not in the shape it
  asked for. Ticks and radio dots (`7dd75f3b`, `MenuItem.Choice`) and chord hints (`014c9a5b`) are fields on
  the record and rows in the presenter, as the entry said. A chord hint names a command when it can
  (`MenuItem.command`, `073cde9d`), so the keymap's current binding is what the menu shows, through the
  `Commands` the `Keymap` installs. A hint that names no command is typed in by the caller. The demo's View
  menu shows the difference: three lines name `view.zoom-*`, and none of those chords appears anywhere in the
  chapter's source.

  **The submenu went the way this entry warned against, and it has held up.** `MenuSink.submenu(label, sink ->
  ...)` lets the sink say "these items, under that one", the same vocabulary at any depth. But what it builds
  is a `MenuItem` with `children` (`860b8fa6`). The list survived anyway, because the presenter never walks a
  tree. Each panel is the list of one line's children, kept per depth, and the keyboard's mark is a (depth,
  index) pair. The risk this entry named, a row widget recursing over items, has not appeared. Taking
  `children` back off the record would break every declared `Menu.Builder.submenu` downstream for no
  behaviour gained, so it stays. The author should decide whether it stays for good.

  **The hover-open delay is gone (2026-11-19, the author's call).** A submenu used to open once the pointer had
  rested on its line for 250 ms (`8ccd580c`), and pointing at a command closed one after the same rest. Both were
  the one place in the framework where something appeared or went because the hand passed by. Now a submenu opens
  on a click, Right or Enter, and closes on a click elsewhere, Left or Escape; pointing only moves the mark.
- ~~**A theme swapped at runtime.**~~ **Done (2026-11-20): node paints (2026-10-19), then the paint table and a theme's own shader code, swapped live** — see
  [runtime-themes.md](runtime-themes.md). A node holds a `Paint` and a `Finish`, resolved per frame, which is the
  "right one" below; where interaction state is applied was answered by `Role.at(state)`, so the handler still says
  which state and the theme says what it looks like. The original note: `Gui.theme(Theme)` is read when a widget writes a prop, so a swap after the tree
  is built reaches the renderer's chrome (scrollbars, gutter, selection, shadow) and everything that restyles on
  interaction, but not the props already written — a live dark/light toggle would leave stale colours behind. The
  cheap fix is a restyle notification (a per-node observer shaped like `onState`, released with the node); the
  right one is for a node to *hold* the `Role` and for `TreeRenderer` to resolve it per frame, exactly as `Length`
  resolves against zoom. `Role` is already the declaration and `Color` only the result, so the second is additive:
  `PropKey.BACKGROUND` would carry a `Role` (a literal colour being the constant function), the renderer would ask
  the theme, and re-theming would cost one repaint and zero prop writes. What it needs is invalidation on theme
  change plus a decision about where interaction state is applied, since the renderer does not know it.
- ~~**Interaction depth from the theme.**~~ **Done** — see §4.1, which is where the shape was decided. The
  signature is not the `Theme.elevation(base, state)` this note guessed: a base *length* cannot be stepped without
  arithmetic on `Length`, and adding a scale operator would have meant a third switch over the sealed type §1.1
  exists to remove. Depth is a ladder of rungs instead, so the response is a move rather than a sum.
- **An MTSDF option for the icon atlases.** Every field `DistanceField` makes is a true SDF: one distance in R, G and
  B alike, alpha opaque, with a generous spread (64 + 16 and 48 + 12 for the suite's set, 12 for the file families),
  so glows and soft shadows already work. What it cannot hold is a sharp corner: one interpolated distance rounds
  every corner once an icon is drawn well above its cell size. MTSDF puts a multi-channel field in RGB, whose median
  gives the corner back, and keeps today's true distance in alpha. Alpha is opaque padding now, so it costs no VRAM;
  `Canvas#field` would cut at `median(rgb)` and take effects from alpha, and an atlas would have to say which kind it
  is (in `SetManifest` and the generated enum) so one pipeline draws both.

  The obstacle is the input. MSDF assigns *edges* to channels, so it needs outlines, and `DistanceField` works from
  rasterised pixels on purpose (the rasteriser's knockouts, clips and strokes come out as it means them, and nothing
  here parses a shape). The likely shape: SVG art goes through msdf-atlas-gen with `-type mtsdf`, as `vexelray`'s
  msdf plugin already runs it for fonts, and raster art keeps the true SDF in all four channels. Worth checking
  first that msdfgen's handling of strokes and clips matches imagelib's on the suite's actual drawings.

  The layout is in use already (2026-10-24), for the About window's art pairs (the icon plugin's `pair` goal, read by
  `Condense.MTSDF` in vexelray-shadelets): alpha the true distance across a wide margin, red, green and blue the same
  distance over an eighth of that range. The near channels are one true distance for now, not a multi-channel field,
  so the corners round as today's do; MSDF from outlines would drop in there without a reader changing.

  Considered for the font atlases and left out (2026-10-24): body text is never drawn past its edge, the font
  atlases' range (`pxRange = 4`) is too narrow for effects anyway, and widening it pays padding round 3,000-odd
  glyphs a face, where an icon set pays it round a few dozen.

- **The gaps loudness.md D6 ranked, still open after a recheck (2026-11-20).** The calculator's retrospective listed
  eight things that did not exist; four have since been built or answered (D6 in the plan says which and by what).
  These four are left, in the plan's order of evidence:
  1. **Per-edge border.** `Node.border(width, colour)` is one width all round. A rule under a heading, a divider on
     one side of a pane and a tab's open bottom edge are each a sibling box standing in for an edge today. Wants a
     per-edge width (and the canvas's rounded-rect border taking four widths), not four boxes.
  2. **A pointer-anchored readout.** `Tooltip` is anchored to its control's box on purpose (it never moves under the
     pointer), which is right for help and wrong for a probe that reports the value under the pointer as it moves,
     the calculator's plot readout. The parts exist (`NodeEvent.POINTER`, `Node.floatAt`), so the question is
     whether a widget earns its place by §4's test: an invariant an application would get wrong, which edge-flipping
     at the window's sides and staying `hitInert` may be.
  3. **A published headless fixture.** Every widget test here drives a `Gui` through `HeadlessGui`, which lives in
     `vexelray-gui-widget`'s test tree and is not published; core's test jar carries `StabilityMarks` only. An
     application testing its own views writes its own. Publishing it means deciding what its
     contract is, since today it is free to change with the tests that use it.
  4. **Per-surface material in a march** (engine-side, `vexelray`): a `Surface` can carry colour, and shading is
     scene-wide. Listed for completeness; it belongs with §5.
  5. **`gpu since <mark>` outlives its mark by about two seconds in a simulation** (found 2026-12-07, profiling the
     coupled demo in vexelray-sim-physics). The flight recorder's ring holds 262,144 rows. With every lane on, the demo
     writes about 57,000 rows a second, and about 94,000 with `gpu on`, so the ring covers 4.5 s, then 2.8 s, and a
     mark older than that is gone (`err no mark containing 'toss' is in the ring`). A three-second `gpu on`, `mark`,
     action, `gpu since` sequence worked; a five-second one did not. Possible fixes: a larger ring while passes are
     timed; or `gpu` folding the `pass`/`draw` spans into running tallies as they arrive (a follower, as `stream`
     uses), reset by `mark`, so the table covers any stretch and doesn't depend on the ring's length.

---

## 4. Widget vocabulary — the components still missing

`-widget` holds **interaction protocols**, not painted controls: `Tabs`, `TreeView`, `TextField`, `ContextMenu`,
`Modal`, `Reorder`, `Popout`, `ListView`, `Table`, `Rail`, `Inspector`, `ColorPicker`, `Select`. A button, a card and a
heading are application code — `Ui` in the demo is the honest demonstration of that, and the reason it works is
that a `Role` already knows its own hover and pressed shades, so nobody there writes a colour down. Promoting
those would make the framework opinionated about appearance and buy no invariant. So a component earns a place
here only when it carries an invariant application code cannot be trusted to re-derive: a selection anchor, a
commit-or-revert, a virtualised row window, a claim on a chord.

**A toggle was on that list and is not any more**, and the correction is worth keeping because it was not a
change of mind about appearance. `Property.flag` needs a switch: a declared property builds its own editor
(§4.4), so every built-in row's control has to exist in the module that declares the row, or the vocabulary the
inspector ships with is not closed. Building one then turned up the invariant that was hiding — a knob placed by
a hand-computed inset is correct at exactly one rem size, and placing it by two grow-weighted spacers in the
ratio `on : (1-on)` is correct at all of them. That is the same trick `Slider` uses, and "a switch is a slider
that holds two values" is worth being literally true rather than nearly true. `Toggle` is therefore here;
`Ui`'s painted one in the demo is not obsolete, it is still the demonstration that a control *can* be
application code.

Two standing constraints shape almost every entry below. **Nothing appears, moves or expands on hover** — a
popup opens on click, and space a control might need is reserved before it needs it. And **every device event
arrives through Tactroller on the bus**; a component that wants a key reads a claim, it does not read a device.

**Sequenced.** §4.1 and §4.2 are done, and so are the entries struck through in §4.3–§4.5. What is left is no
longer a queue. `Select` (§4.3) was the first of the two things named by more than one remaining entry and is
now done, so §4.8's date picker has the half it was waiting on. The other is the **resize `CursorShape`** §4.2
defers, which `Table`'s grip has already settled for `GRAB` and `SplitPane` (§4.5) will want the same one — they
are one native binding, done together. §4.7 is scheduled against the C1 proof in
`architecture-proof-plan.md` rather than against this list, and §4.9 is a gap in what the built widgets
*publish* rather than a widget to build.

### 4.1 ~~Prerequisite: `Theme.elevation(base, state)`~~ — **Done**, as a ladder

`Relief` is the depth half of what `Shading` is for colour, and `Theme.elevation(rung)` /
`elevation(rung, state)` are how a widget asks for it. The seven hand-picked depths and the three copies of the
`switch (state)` are gone; `ReliefGuardTest` is what stops an eighth.

**The signature changed, and the reason is worth keeping.** `elevation(base, state)` would have to scale a
`Length` — which needs an operator on `Length`, which is a third switch over the sealed type §1.1 exists to
delete. So depth is a **ladder of rungs**, exactly as a `Palette` is a ladder of surfaces: hover is one rung up
and press one rung down *whatever rung the control rests on*, the ladder is geometric (base × ratio per rung), and
nothing adds or multiplies a `Length` anywhere. The quantisation is the ladder. A control names `Relief.CONTROL`,
not a shadow size, and a flatter look is a different `Relief` on the theme rather than an edit per widget.

Rungs: `FLUSH`, `CONTROL` (button, toggle, slider knob, selected tab), `RAISED` (a strip over a document, a
popover), `FLOATING` (menu, tooltip, drag ghost), `OVERLAY` (card, dialog). Stepping clamps at both ends, so a
widget cannot walk off the ladder, and the step table has `Shading`'s property: a state it says nothing about does
not move, so a new `InteractionState` needs no case added.

Existing depths were remapped onto the nearest rung, which moves a few of them by a fraction of a rem — the point
of doing this first was that fifteen components should not each remember their own number.

### 4.2 ~~Selection, and the things that need it~~ — **Done**

- ~~**`SelectionModel`.**~~ **Done.** The invariant was stated correctly — *anchor + extent + a set*, with
  Shift-click, Ctrl-click, Shift+Arrow and rubber-band as the same three operations (`at`, `toggle`, `extendTo`)
  over it. Two things about the note were wrong, and writing it is what found them:

  **Not over `nav.Address`.** An address is a window plus a landmark, so keying a selection on one would require
  every row to be a landmark — impossible for the virtualised list this exists to serve, and wrong for `TreeView`,
  which selects items. What selection actually needs of its domain is equality *and an order to range along*, and
  those are separable: `SelectionModel<T>` holds items and takes an `Order<T>` **per call** rather than holding
  one. An `Address` is then just a `T` some consumer might use.

  **Identity, not index.** A stored index silently comes to mean a different row after an expand, a sort, an
  insert or a filter — the same four events a selection has to survive. Asking for the order only while a range is
  being computed is what makes "the selection survives the rows moving underneath it" a test rather than a hope,
  and it is also what lets a virtualised list select an item whose row does not exist yet.

  `Mode` is a capability pair (`allowsMultiple`, `allowsRange`), not a case: an operation a mode does not permit
  degrades to the nearest one it does, in one place, so a single-select list cannot be talked into holding two by
  a widget that forgot to check.

  **`TreeView` has not adopted it yet.** It is single-select with its own row-keyed state, so it would gain
  sharing rather than behaviour, and it carries the most behavioural tests in `-widget`. Convert it once
  `ListView` has proved the model against a second consumer — that is the point at which the two would otherwise
  start to disagree.
- ~~**`ListView`.**~~ **Done.** Virtualised rows over an item list and a row builder, holding viewport-many nodes
  at a hundred thousand items. Three children — a top spacer, the window, a bottom spacer — so the scroller's
  content is the whole list's height from the first frame and the scrollbar is honest before anything is built.
  The window is recomputed from `Gui.layout()`, which already publishes the node's own `scrollY` and `viewH` per
  frame, so virtualisation needed no frame callback of its own. Rows that stay in the window are kept, not
  rebuilt: a scroll of one row builds one row, pinned by `scrollingByOneRowKeepsTheRowsThatStayed` asserting
  node identity.

  **Row height is uniform and stated in rem**, for the reason `Relief` is a ladder: the spacers need *n* times a
  row, and nothing here multiplies a `Length`. Variable heights need a prefix-sum index and are not v1.

  **The `Reveal` half of the note was wrong, and the invariant behind it was right.** `Reveal`'s own scope
  excludes this case in as many words — "a container whose hidden children have no nodes at all" declares
  nothing — so registering a `Reveal` on the list would never be consulted: `Gui.navigate` cannot resolve a
  landmark that does not exist to begin with. What the invariant actually requires is that *the list* can address
  an item with no row, which is `ListView.reveal(item)`: realize the window around the index first (geometrically
  consistent at any scroll offset, because the spacers put a row where its index says), then let the row scroll
  itself in. Everything else that addresses a row — Home/End, Shift+Arrow past the fold — goes through it.

  **It needed one core change**, and the note for it was already written in `ClickEvent`'s javadoc: modifiers are
  part of a click, but `Gui.onClick` handed the handler a bare `Runnable`, so Ctrl-click and Shift-click were
  undeliverable. There is now an overload taking `Consumer<ClickEvent>`, exactly as `onContextClick` already did.
  The alternative — reading `gui.modifiers()` inside a pointer handler — is a second channel alongside the event,
  and is already wrong if the key came up while the handler was queued.
- ~~**`Table`.**~~ **Done.** Sticky header, column resize by drag, sort by column, rows selected through
  `SelectionModel`, body virtualised by `ListView`. The note was right that the hard part is the width
  negotiation, and right about where it lives — with one correction and one consequence.

  **It does not reach `FlexLayout` after all.** Two cells of a column are in different rows, so making them agree
  is a constraint between siblings' *children* — precisely the cross-tree solve §3 defers, and extending flex to
  express it would be that engine change. It does not need one: the widget does the collect-solve-place that §3
  names, from the layout read-model, once per published layout. What it must not do is write unconditionally —
  a width write invalidates the layout that produced it, so an unchanged solve writes nothing, and there is a
  test that the widths are a fixed point rather than a drift.

  **The negotiation needed no new type.** A column's width *is* a `Length`, read through the published contract
  rather than by case: `resolve` answers negative for the keywords, `growFactor` separates fill from auto. So
  fixed is `rem(8)`, a share is `grow(2)`, and to-content is `AUTO` — the vocabulary flex already has, which is
  why there is no `ColumnWidth`. The minimum is a floor applied *after* the share, never a basis added before it:
  as a basis it makes every declared ratio wrong by the same constant, which is what the first version did.

  **`AUTO` had to be decided, not implemented.** A virtualised body has no nodes for the rows off screen and a
  widget cannot measure text that is not in the tree, so "as wide as its content" can only be measured from the
  content that exists. Following the window would resize columns *while the user scrolls* — the standing rule's
  exact prohibition. So it is measured once, from the header and the rows realized at the time, and latched until
  the items change or the user drags. A wider row later is clipped, as it would be in a fixed column.

  **The header is sticky by not being in the scroller** — a sibling above the body, so there is nothing to pin
  and nothing to keep in sync. The same fact is why the body does not scroll horizontally in v1: the columns are
  solved to the width there is.

  Two things worth keeping. A resize grip belongs *outside* the header cell's padding, or the user has to aim
  8px off the divider they can see. And `alignItems(CENTER)` on a header row gives an empty grip or indicator
  slot zero height — nothing to press and nothing to draw in, while reading as perfectly correct code; cells
  stretch and the centring happens one level further in.

  **Not yet: `CursorShape` has no resize shape.** The grip takes `GRAB`, which fits its own documentation
  ("something that can be grabbed and dragged"). A proper double-arrow is a native binding rather than a widget
  change, and `SplitPane` (§4.5) will want the same one — do them together.

### 4.3 Choosers

- ~~**`Segment<T>`.**~~ **Done**, and it was not on this list — it arrived because `Property.choice` needed a
  control for "one of a handful", and a `Select` that hides the alternatives is the wrong shape for three words.
  The entry it should have had: a menu costs a click and a guess to find out what the options *are*, and three
  switches say the wrong thing in the other direction, since nothing in their shape forbids turning two on, so
  the exclusivity lives in a handler and the user meets it by being corrected. A segment says *one of these*
  before it is touched. Options are `(label, value)` compared by `equals`, so an enum constant, a record or a
  string all work and none has to become a string first — and nothing is keyed by an index that silently means a
  different option after an insert.
- ~~**`ColorPicker` / `ColorHistory`.**~~ **Done.** §4.8 said a colour picker was `Select` plus a bespoke panel
  and added no invariant of its own. Both halves were wrong, and building it is what showed why:

  **It never needed `Select`.** The panel is an ordinary node; where it appears — inline, in a `Popout`, floated
  with `Node.floatAt` — is the application's decision. A widget that drew a picker *and* decided it was a
  drop-down would be two things.

  **It holds `Hsv`, not `Color`, and that is the invariant.** Grey has no hue and black has neither hue nor
  saturation, so a picker that stored the resulting colour and re-derived its coordinates loses the user's place
  every time they drag into a corner. That is the bug every hand-rolled picker has, it is invisible until
  somebody drags to an edge, and it is exactly what "an invariant application code cannot be trusted to
  re-derive" was written for.

  **Two more fell out.** `onChange` (a drag moving — the live preview) and `onCommit` (a choice *made* — the undo
  entry) are different events, and collapsing them makes either every pixel of a drag an undo step or the picker
  impossible to watch; `color(...)` fires neither, because nobody chose anything. And a recents strip is only
  useful because it is the *same* strip everywhere, so `ColorHistory` is handed to the pickers rather than owned
  by one: a picker per property with a history each gives the user as many separate pasts as the panel has rows.

  A date picker stays on §4.8 untouched by this — nothing about a calendar has a coordinate a value can fail to
  recover.

- ~~**`Select`.**~~ **Done**, and the sketch was right about all three parts: the overlay primitive, a list, and
  a claim on Up/Down/Enter/Escape at `ClaimScope.VISIBLE`, taken on opening and given back on closing because a
  hidden node keeps its claims. The no-hover rule was the specification and remains so — the popup opens on a
  click or a key, and the chevron slot is reserved whether or not there is a value.

  **The list is a `ListView`, and that is the whole implementation.** Rows are not built here. Composing brings
  virtualisation (ten thousand options cost a popup's worth of nodes), `SelectionModel`, and `reveal` — which is
  what makes opening scroll to the current value rather than to the top. A drop-down that grew its own rows
  would be a second, worse list whose Shift+Down drifted from every other one.

  **Multi-select turned out to be the mode, not a second entry on this list**, which is why there is no
  `MultiSelect` above. `Mode` already makes "several" a capability, so the widget asks the model what it permits
  and everything falls out of that: choosing shuts a single-choice popup and leaves a set-building one up, and
  the strip reads out one label or several.

  **What it cost was a fourth operation on `SelectionModel`, and finding it is the reason this entry is worth
  keeping.** The three operations all answer *what is chosen*. A multi-select keyboard needs to answer *where am
  I* first: with only `at`, `toggle` and `extendTo`, the sole way to reach the fourth option is to select it, and
  reaching it is exactly what must not select it. So `lead(T)` moves the cursor and leaves the selection alone —
  and, being one more operation over the same invariant, it degrades like the rest, to `at` where only one item
  may be held. That degradation is what lets `Select` drive both modes with one call and no branch. Two smaller
  things came with it: `onLeadChange`, because a cursor that moves without changing the selection announces
  nothing on `onChange` and a row that drew it would draw it in the wrong place; and `ListView.clickToggles`,
  the difference between an explorer pane (a plain click replaces) and a tick list (a plain click flips) —
  unconditional in the popup, since `toggle` degrades to `at` too.

  **The demo chapter closed the `Segment` gap with it.** `ChooserChapter` puts all three shapes of the one
  question side by side — a segment with every option on show, a select over six, a select over ten thousand —
  so the choice between them is made visible as what it is: a fact about how many options there are. It also
  turned up the last thing wrong with the popup, which no test had asked for and no reader would have guessed:
  a shut drop-down was holding a screenful of rows. A `ListView` that has never been laid out cannot tell
  "hidden" from "waiting for its first frame", and the first-frame fallback guesses in favour of the second, so
  it sized its window to the whole application and built rows behind a closed panel. `ListView.showing(boolean)`
  is the owner saying which it is; the counter on the page reads `0 rows exist` while shut, and that number is
  the demonstration.
- ~~**`MenuBar`, submenus, checkable items.**~~ **Done** (2026-11-18). §3 has the submenus, ticks and opening
  by key. `MenuBar` is the new part: a row of declared `Menu`s, each one dropped by the same
  `ContextMenu.drop` the title bar's menus use. Every line works as it does in a context menu, and one press
  goes from one open menu to the next. F10 is claimed at `VISIBLE` while the bar is in the tree. It drops the
  first menu that has anything on it, with its first line marked, and F10 again closes it. An empty menu stays
  in place, greyed. The targets are not focusable, so Tab never stops on them.

  **The bar needed one thing from the menu, and it was smaller than expected:** a say in what Right and Left
  do past the menu's edges. In a menu the bar dropped, Right on a line that opens nothing and Left on the
  menu's own panel move to the neighbouring menu, wrapping and skipping empty ones. Right on a chevron and Left
  in a submenu keep their meaning. The bar lends this to the menu for one opening (`ContextMenu.across`), and
  any later opening or the menu closing clears it. A context menu's Left and Right are therefore unchanged,
  and no second menu was built.

  **Left:** **Alt on its own.** The dispatcher routes a modifier pressed alone nowhere, and keymap.md §2 states
  this as a rule. An Alt tap needs a trigger the dispatcher does not have ("pressed and released with nothing
  between"), and adding one is a decision about the dispatcher, not about the bar. The bar also does not slide
  from one open menu to the next under the pointer, as desktop bars do; it waits for a click. The demo's
  `MenuChapter` shows the bar, a declared context menu that Shift+F10 reaches, nested submenus, ticks, radio
  dots, and chord hints read from the keymap.
- ~~**`CommandPalette`.**~~ **Done** (2026-11-18), in `vexelray-gui-keymap` beside the editor rather than in
  `-widget`, because the registry it reads is the keymap and nothing else. `FindBar` was the right precedent and
  `ListView` made it small: a query, a list, a reserved status line, Up/Down/Enter/Escape claimed at `VISIBLE` on
  opening and released on closing, as `Select` does. It opens on `palette.open`, an action like any other
  (Ctrl+Shift+P until rebound), and choosing is `Action.run()` — the call the chord makes, so the history records
  the same entry. Ranking is five tiers a person can learn (prefix, word start, substring, letters in order, id),
  ties in declared order.

  **There was no second registry to find, and none was made.** `Seams.commands()` answers "which chord does this
  name have", which a menu needs and a palette does not; the list of what exists is `Keymap.actions()`. What a
  palette offers is narrower than that list, and the narrowing is the dispatcher's own rule rather than a filter
  of the palette's: an action nothing handles is not offered (its chord is not claimed either), and one narrowed by
  `within` is offered only where its chord would reach it from where the keyboard was — so Indent is in the
  palette from the editor and not from the search field.

  **Building it found one missing seam and one missing word.** A transient strip that takes the keyboard has to
  give it back, and `FocusState` names what had it by id while `Gui.focus` takes a handle a widget that did not
  make the node does not have; `FindBar` never met this because it only ever gives the keyboard back to its owner.
  `Seams.focus(long)` is that hand-back. And a face cannot draw a chord, because `ChordView` wants the `Gui` a face
  is denied: `Nodes.chord` draws one the way a menu line does. The query keeps a `History` of its own, so the
  letters typed to find a command are never what the window's Ctrl+Z reaches after running it.

  Not done: one palette per keymap, opening in the `Gui` it was built for, so a keymap `attach`ed to a second
  window opens the first window's palette from there. Shortcuts claimed outside the keymap (the demo's Ctrl+1..9)
  are not actions and are not offered; that is the argument for declaring them as actions, not for the palette
  reading claims.

### 4.4 Commit protocol

- ~~**`Field<T>`.**~~ **Done** (2026-11-18). Parse, validate, clamp, and commit-or-revert: Enter commits, Escape
  restores, focus loss commits, an invalid value never reaches the application. `TextField` owns text; nothing
  owned "this text means a number between 0 and 1". `NumberField`, and a `Slider` with a typed entry beside it,
  are both instances of it rather than separate widgets.

  `NumberField` is now a `Field<BigDecimal>` with a `double` face, and its tests passed unchanged. The second
  instance is a hex colour (`Field<Color>` over `Hex.parse` / `Hex.format`, which already answered with an
  `Optional` for the same reason a field needs one), and the slider's typed entry turned out to need no widget at
  all: a `Field<Integer>` beside a `Slider`, each `show`ing what the other agreed. A third widget there would have
  been a wrapper whose only content was the rule that the two must sync, not notify — and `show` already is that
  rule. Four things building it settled:

  **The order is parse, validate, clamp, and the two last are different verbs.** Validation *refuses* — a colour
  with alpha in an opaque-only field is put back — and a clamp *moves* — 250% becomes 100%, and the user sees
  where it went. Every route in takes the last two, so a bound holds for typing, stepping and `value(T)` alike.

  **Equality is a third question beside the two types the `NumberField` entry separated.** `canonical` says which
  values are one value (`3` and `3.0`), and both "did anything change" and "does this undo step still apply" ask
  it. Without it the conflict `ValueUndo` was already guarding against comes back for every `T`.

  **One commit is one undo step, and steps are a run.** `NumberField` folded typed commits into the arrow keys'
  run, so two numbers typed and entered were one Ctrl+Z. A commit is now recorded alone (barriers either side), a
  run of arrows still folds, and a commit that changes nothing is neither a message nor a step — it only tidies the
  text to what was agreed all along.

  **Escape is heard, not claimed.** The field reverts on an Escape that reaches it, after the text field has let
  go of any selection. Claiming it at `FOCUSED` would have outranked a dialog's `VISIBLE` Escape, so a dialog with a
  field in it could no longer be dismissed from the keyboard. The cost: inside a dialog Escape closes the dialog
  rather than reverting first. That is the conservative half; a two-stage Escape wants a claim taken only while the
  text differs from what was agreed.

  ~~**`NumberField`.**~~ **Done** — as the concrete case, not yet as `Field<T>`. The generic type is still worth
  extracting and this is the evidence for what its contract has to be, because writing it turned up the rule the
  note above states too weakly. It is not that an invalid value never reaches the application; it is that **what
  is on screen and what has been agreed are two different things, and validating per keystroke conflates them**.
  Half of `-1.5` is `-1.`, and `-` alone is half of every negative number there is: a field that parsed each
  keystroke would refuse both and make those numbers unreachable *by typing them*. So the text is left alone
  while it is being edited and read only on commit, and `value()` answers the last agreed number until then. The
  same fact settles the failure case — an unparseable commit puts the last agreed number back rather than
  clearing, so the field always shows a number and the user always sees which one they are now holding.

  Stepping is `BigDecimal`, because `0.1` ten times is not `1.0` and a field stepped up and down ten times should
  read what it read before. The value handed out is a `double` because that is what the callers plot with; the
  arithmetic getting there is not obliged to lose the same digits. `Field<T>` will need that distinction — the
  agreed value's type and the arithmetic's type are not the same question.
- ~~**`RadioGroup`, and a tri-state `Check`.**~~ **Done** (2026-11-18). Trivial to draw, which is why they look
  like application code and are not: exclusivity across siblings, arrow keys traversing *within* the group while
  Tab leaves it entirely, and indeterminate resolving to checked — never to unchecked — on click.

  **One tab stop is a roving focusable.** Only the chosen option is focusable, so Tab and Shift+Tab land on it
  and the next Tab leaves; each row keeps its key handler, so the arrows walk (wrapping) and choose as they go, and
  the keyboard is moved with the choice. A choice made any other way — a click, a sync, an undo — moves the keyboard
  too if it was on the old option, or it would be left on a stop Tab cannot come back to. Options are
  `(label, value)` by `equals`, as `Segment`'s are. A click is an undo step alone and a walk is one run, for the
  slider's reason: walking is how the keyboard reaches the option it wants.

  **The rule lives on the state.** `Check.State.toggled()` is the one place a click reads, `MIXED` and `OFF` both
  go to `ON`, and a click can make only two of the three: mixed is something the application says, because it is
  a fact about other boxes only it can see. Undoing the click that resolved a mixed box puts it back to mixed.
  `TreeView.Check` is the same three words with the same rule; the two enums should become one, and that is a
  change to `TreeView`'s public API, so it is left for whoever next touches the tree.

  **The read model has no field for a state**, so the stable word is on the control (`radio`, `checkbox`) and the
  state on the part that shows it (`radio.checked`, `checkbox.mixed`) — a stopgap, recorded in
  `semantic-read-model.md` §5. Publishing it found a core gap: a role written after the first frame was not
  republished until something unrelated relaid out. The semantic-counts work (§4.9) found the same gap the same
  day and closed it as `PropKey.describes`, which republishes without a compute pass; that is the fix kept. **Still
  open:** a change in focusability alone is not republished either, for the same reason, and is not in `describes`.

  Demo: the last card of the Choosers chapter, with a select-all over three subtitles whose mixed state the
  application computes.

### 4.5 Space and structure

- ~~**`Rail`.**~~ **Done**, and the reason it is not `Tabs` with an orientation flag is a state, not a look. A
  tab bar answers *which of these documents am I looking at*, so one is always selected and the bar is part of
  the content beneath it. A rail answers *which tool am I holding*, so **none** is a legitimate answer: clicking
  the selected icon puts the panel away and leaves the rail. That is the whole reason a rail is worth having —
  the work is the canvas and the panel is on loan from it — and it is a state the tab bar does not have and
  should not grow.

  Pages are builders, built the first time they are shown and kept thereafter — the same choice `Tabs` makes for
  pages and `Popout` for its two hosts, for the same reason: registrations are keyed by node id inside the tree
  that minted them and released when a node leaves, so a rebuilt page comes back drawing correctly and unable to
  take a keystroke. Building lazily is the affordable half — six panels cost one panel's nodes until the others
  are asked for. The icons keep their places whether the panel is open or shut and the panel takes its space
  from the content, so the icon under the pointer when the panel opens is the icon under it afterwards.

  Motion arrived after the rest of it, and the *none* state is what made it a different problem from `Tabs`.
  Hiding the panel was the first thing a close did, which left nothing to animate — not through a seam, because
  there wasn't one, and not from outside either, because `onSelect` was told afterwards and so could only ever
  have been looking at a panel already gone. So the order is inverted: the selection changes and the handler is
  told, then the motion runs, and the panel is put away by `settle()` when it reports done. `PanelTransition`
  gets the three changes apart — open, close, swap — which is what decides *what* moves: the panel when it
  appears or goes, the pages when they trade places, never both at once. There is no paint order in `Rail.Change`
  and that is not an omission — a rail's icons are tools rather than a sequence, so a swap has no direction; the
  direction that exists is which edge the rail is against, and only the application knows it.
- ~~**`Inspector` / `Property`.**~~ **Done**, and it is the entry that most needed the "carries an invariant"
  test applied honestly, because a settings panel looks like the most application-shaped thing there is. What
  makes it not: a panel hand-built out of rows *is* the schema, so what is settable can only be read off the
  layout code, and a second view of the same model — a search, a preset dump, a transcript of what the user
  changed — has nothing to read. Declaring the properties puts the schema where a program can look at it and
  makes the layout a consequence.

  **There is no `Kind` enum and no switch**, which is the whole of what keeps the editor vocabulary open: a
  `Property` builds its own editor and the inspector places the node it gets back, so a sixth kind is an
  application class handed over rather than a change to the widget that displays it. Same shape as
  `dev.vexelray.gui.plot.Expr`, same reason, and it is also what §1's dispatch rule requires. It costs
  something and the cost is right: an inspector *cannot* special-case a kind, and a row that needs to look
  different is a different `Property`.

  Two decisions worth keeping. The **value column belongs to the inspector**, not to the row — reserved for
  every row and written through a `Readout`, because a column that appeared only where there was something to
  put in it would move the controls beside it as values came and went, which is the standing no-movement rule.
  And factories take a **supplier and a consumer**, not an initial value and a callback: the model is the truth
  and a property is a view onto it, so `refresh()` re-reads after a preset, a keystroke or a fit changed
  something elsewhere. Sections are declared, never sorted — the order on screen is the order in the source, and
  no comparator quietly decides that `Look` comes before `Sampling`.

- ~~**`SplitPane`.**~~ **Done, without the collapse threshold.** Found by Vexplore (see `vexplore/docs/components.md`). One pane holds the size and the other takes the rest, per-pane minimums, displacement-read drag, `onResize` in dp for `WindowMemory`. **Still open:** a collapse threshold, and the resize `CursorShape` (it takes `GRAB` like `Table`). Original note: a draggable divider with a per-pane minimum and a collapse threshold, persisted through
  `WindowMemory` beside the window bounds that already live there. `Popout` covers the docking half; the divider
  does not exist.
- **`Toolbar` with overflow.** A real component precisely because of the no-movement rule: measure what fits,
  move the remainder into a chevron menu, and keep the chevron's slot reserved so the bar never reflows as its
  contents change.
- **`Disclosure`.** One animated height over `LayoutMotion`, with the invariant that a collapsed section's
  content is not merely clipped but out of the focus order.

### 4.6 Status

- ~~**`Progress`,**~~ **Done (2026-11-12), for Rasterware's conversions and the installer.** Determinate (`show(f)`,
  `show(done, total)`) and indeterminate (`indeterminate()`, or a total of zero). Shown, never chosen: it publishes
  nothing and records no undo. The fill is translated, so a value lays nothing out, and a value under half a pixel
  from the last drawn is held, so a job reporting thousands of times costs frames by track width, not by report count.
  The sweep is an asked half paced at ~60 fps that asks nothing out of the tree or out of sight; reduced motion is a
  still wash. **The Cancel stays the application's** (a `Button` beside it), because what cancelling means is the
  job's. Demo: the Progress chapter. Original note: determinate and indeterminate. Deliberately distinct from `Cue`,
  which is one-shot by design; a long operation has a value that changes and usually a cancel beside it.
- ~~**`Toasts`.**~~ **Done (2026-11-18).** `ToastQueue` is `ModalQueue` with room for three and a hold: first asked
  first shown, the rest waiting, and while the pointer rests on the stack nothing goes on show and every toast's time
  stops where it is; leaving gives each back what it had, never under 1.5 s. The newest goes on *top* of a stack
  anchored by its bottom edge, which is what makes an arrival move nothing already on show; holding is what makes a
  departure move nothing under the pointer. A toast is a key, a message, at most one action (`ACTED`, addressed, then
  it goes) and a timeout or none; the same key says it again in place rather than stacking a second *Saved*. Arrival
  and departure are the window's `EnterMotion`/`ExitMotion` (the demo enrols the stack in a `Presence`), so reduced
  motion is the clock's, and the widget times no fade. Role `toasts`, each toast `status`.
  **Building it found a missing door, and it went on the clock rather than beside it.** A timeout is a wait, not a
  motion, and the tree's `Clock` could only run a `Timing`: a ramp that asks for every frame of five seconds, to do
  nothing. `Clock.after(name, delay, body)` is the door (a default answering null for a clock that keeps no schedule),
  and `KronoGui` answers it with a named `after`, so a pending toast is the timeline's reason under `toast: <key>` and
  `settle` waits it out or names it. It cannot be held forever: a held toast has no wait on the clock at all, and a
  timed one's is bounded. With no clock a timed toast stays until dismissed, since one that went at once would never
  be read. Driven in the demo's Status chapter: Save then Delete, and `settle` answered `ok` eight seconds later, when
  the Undo toast had gone; five at once with the pointer on the stack, and `settle` answered at once with three on show
  and two waiting. Not yet in `LookGateTest`, which compares against baselines recorded before a change, and a new
  widget has no before. Original note: a non-modal transient stack — the same ordering problem `ModalQueue` already
  solves, with a timeout and no scrim.
- ~~**`StatusBar` and `Breadcrumb`.**~~ **Done, and the open question is answered by building it (2026-11-18): enough
  for where the keyboard is, not for what a status bar is usually for.** `Breadcrumb.following(gui)` is the landmarks
  the focused node is inside, read from `SemanticSnapshot` alone, each an `Address` that a press publishes and then
  navigates to; `StatusBar.following(gui)` says what has the keyboard (role and name) and where its caret is
  (`Ln 3, Col 14 (5 selected)`). Both work, and building them named what the model lacks:
  - **No focused node.** Focus is a field on every node, so finding it is a scan; the breadcrumb asks last time's node
    first, which makes an unchanged focus one lookup.
  - **No label for a place.** A landmark is an identifier, and a landmarked container's derived name is the run-on text
    of what it holds: the demo's settings panel reads *Account Journal*, its two captions joined. A breadcrumb shows
    one or the other, and neither is what a person would call the place.
  - **No values.** Nothing says a row is selected, a switch is on, a chip pressed, or where a slider is; and a
    virtualised list has nodes only for the rows on screen (§4.9). Counts, selection and values — most of what a
    status bar says — stay the application's to write into slots, which is what the widget already did.
  - **Two things the model cannot know and the projection has to:** focus inside the breadcrumb's own buttons is not
    a place (otherwise tabbing to one rebuilds the bar under the key), and focus nowhere leaves the chain where it was.
  Original note: both are projections of state that already exists (`SemanticSnapshot`, `nav.Address`) rather than new
  state, which is the reason to build them: they are a cheap check that the read model is sufficient.

### 4.7 `Scrollbar` as a widget

Scrollbars are renderer chrome today. That is the same fact as `CaretScrollTest` proving behaviour lives in the
renderer, and it is why **C1 is not yet provable** (`architecture-proof-plan.md` §1). Promoting the scrollbar is
architecture work with a component-shaped output, so it is scheduled there rather than here.

### 4.8 Not on this list

Buttons, cards, headings, labels, paragraphs — application code, see above.

~~Toggles.~~ ~~Date and colour pickers likewise: each is `Select` plus a bespoke panel once `Select` exists, and
neither adds an invariant of its own.~~ **Two of those three were wrong** — see §4.3 for the colour picker and
the §4 preamble for the toggle. The prediction failed the same way both times: it was made from what the control
*looks like* rather than from what its state has to be, and the invariant only showed up once something was
built. Worth remembering the next time this section is used to decline something.

A **date picker** stays here, and now on a narrower claim than the one it was grouped under: a calendar is a
grid of buttons over a value that survives every round trip through what is displayed, so there is no coordinate
to lose and nothing an application would re-derive wrongly. If that turns out to be false, it will be false for
a reason, and the reason goes here.

### 4.9 Semantic roles the widgets do not declare

~~`ListView` and `Table` publish no `role` at all~~ — **the naming half is done.** `ListView` declares
`list` / `listitem`, `Table` declares `table`, `row`, `columnheader`, `columngrip`, and gives its body the words
`rowgroup` / `row` through `ListView.roles(container, item)`; the row role goes on what the row builder built,
because a name is derived from the text below a node and the wrapper `ListView` puts around it is one level too
far up. Found by driving a real table: without a role, the only handle an agent had on a hundred-thousand-row
table was the header's derived name, and a stale ref for a scrolled-past row clicked that header instead.

The objection recorded here — that a bare `list` role would publish a number that is quietly the window's — did
not survive contact: no role publishes a count, and a reader counting `row` nodes gets the window with or
without one. Declaring nothing did not withhold the count, it withheld the structure.

~~**The hard half stands.**~~ **Done** (2026-11-18). A virtualised body has no node for a row that is off screen,
so the honest description of a hundred-thousand-row list is not the thirty rows that happen to exist. It now says a
count and a place: `itemCount` on the collection, `itemIndex` on each item that has a node, `itemLevel` on a tree's
rows — props on the node, published as `SemanticNode` fields, ARIA's `setsize` / `posinset` / `level` as the model
(`semantic-read-model.md` §8). `ListView` writes both, so a `Table`'s body and a `Select`'s popup do too, and
`ottermate tree` says `count=100000 realized=40..72`. Building it found three things. The realized range is not a
field: it is the indices that exist, and a field stating it would be a second copy kept true by nobody. An index
written once at build stays true without upkeep, because nothing in `ListView` keeps a row across a reorder — a sort
or an insert is `items()`, which rebuilds the window. And a `role` written on its own had never republished the
snapshot, since nothing about it moves a box; a count written alone would have been told stale until something
else moved, so `PropKey.describes()` now republishes a description by itself.

~~Second, smaller: the demo's `Ui` declares `toggle` for a painted text node while `Toggle` declares `switch`, so
one word covers two different things in a reader's view of the same tree. One of them should move.~~ **Done
(2026-11-18): the demo's moved, to `button`.** Looked at, it was not a switch: it is a button whose label names the
value it flips to (*Row* / *Column*), which is a chip, and the framework's chip (`Button.toggle`) already declares
`button`. `switch` stays the on/off track, and `toggle` is no role. Neither word says whether the chip is pressed or the
switch on; that is a value, which the read model does not carry (§4.6).

Both are `semantic-read-model.md` §5's table, which is where the current state is written down.

---

## 5. Engine-side (lands in `vexelray`, not here)

- ~~**A `Canvas` that can be uploaded without being copied.** Stated with its measurement, and with the GUI-side
  allocation it is paired with, in §6.6.~~ — **Done** (2026-11-20), in §6.6.
- **A math face in the primary atlas.** Fully specified in `vexelray/docs/math-face.md`: the `<extraFont>` entry,
  the charset to take and in what priority, the atlas budget, and how to verify. It is a quality upgrade on a
  working feature, not a prerequisite — `-typeset` degrades to upright variables where the U+1D400 block is
  absent, and everything else already renders on today's atlas.
  (2026-11-20: the primary atlas is retired, so this now means a `math` family in `<families>`; see the status line
  of `math-face.md`.)
- **Looks on glyphs, and the rest of `vexelray/docs/canvas-looks.md`.** Not started, and what the open half of
  [rich-text.md](rich-text.md) waits on (2026-11-21): a look per glyph with its glyph context (§1), inflated glyph
  quads (§2), deformers (§3), the span-text source for a bloom across a word (§5), and `GLYPH_MORPH` with a family
  baked into one atlas (§6). The span quads of a box, the values, the clipboard and the WYSIWYG field landed without
  it.

---

## 6. What the siblings moved under us

Both repos below this one have just been through a refactor, and each ended somewhere that changes what the right
answer is *here*. Nothing in this section was wrong when it was written; every item is something that became
worth doing when a sibling landed.

- **`vexelray`** replaced its sealed `Pass` enumeration with the open `RenderTechnique` SPI and grew a
  `vexelray-engine` that owns instance, device, surface, swapchain, render pass, depth and the frame loop. It
  ships `vexelray-technique-canvas`, and its own TODO gives the reason that module exists: *"six demos each carry
  a copy of eighty lines of instance/device/swapchain/presenter wiring."*
- **`vexelray-framework`** is absorbing the application edge — the ~350 lines every application on this stack
  wrote for itself. Three are ported. Its `docs/TODO.md` has an **Upstream** section, and the single entry in it
  is ours (§6.2).

Ordered by leverage, as everywhere else on this page.

**One of them had already stopped the build, and is fixed.** `Canvas.image` and `Canvas.Run.image` took
`Object` until `vexelray` published `dev.vexelray.target.ImageHandle` — a marker whose whole content is
*which side of the binding seam a value came from*, and whose own Javadoc names the GUI as the reason it
exists. `RetainedNode.image()` was the last `Object` on that path and is now an `ImageHandle`; the model still
names no GPU type, because the marker declares nothing. Nothing in this repo compiled against the current
engine until that changed, so it is worth knowing that a sibling can move under us hard enough to break the
build and not only to make an item on this page worth doing.

### 6.1 `GuiApp` is the stack's seventh composition root

`vexelray-engine` exists to end exactly the wiring `GuiApp` and `GuiWindow` do by hand, and the framework's TODO
already names us: *"`vexelray-engine` is a second composition root, and `GuiApp` is the first."*

The duplication is measurable. Across two files there are five `new GraphicsPipeline` sites and three
`new VulkanRenderPass` sites — the windowed path, the per-window capture path and the headless one — and
`CanvasTechnique` (224 lines, in `vexelray`) is our renderer written a second time: same fat-vertex format, same
uber-shader, same one-bind-plus-N-rebinds run list. `vexelray-gui-core/pom.xml` names `vexelray-vulkan` and does
not know that `vexelray-engine`, `vexelray-engine-api` or `vexelray-technique-canvas` exist.

**This is not a straight swap, and the difference is the interesting part.** The engine drives *one* target;
`GuiApp` drives N windows on one device, and `GuiWindow.frame` is not only a present — it pumps that window's
input, republishes `WindowRegion`s to the OS for client-drawn chrome, and services the frames Windows demands
mid-drag. The engine has no notion of a second window, so adopting it means either N engines on one device (which
`EngineConfig` does not describe) or a multi-target engine (which is an upstream design, not a port).

**And there is a reason to be slow.** `VexelEngine.create` resolves an `EngineProvider` through `ServiceLoader`.
`GuiApp` says `new VulkanInstance` and reflects nowhere — which is precisely the property the framework's
native-image story rests on, and it does not yet aggregate reachability metadata. Adopting the engine would hand
every application metadata that nothing on the stack currently has a place for.

**Done looks like:** the decision written down, either way. Today the duplication reads as an oversight; it
should read as a choice, with the multi-window requirement and the `ServiceLoader` cost as its stated reasons. If
the answer is eventually yes, the first movable piece is the *headless* path (§6.8), which is single-target and
has none of the multi-window problem.

### 6.2 ~~`Modals` draws in the wrong theme~~ — **Done**

`Modals.install(GuiApp, Atchung, String, Consumer<Gui>)` exists (the bus and the name since 2026-11-15) and is applied to the dialogs' `Gui` before their tree is
built, which is the load-bearing order: a role resolves at the moment a widget writes a colour, so a theme
installed after the fact reaches nothing already in the tree. A `Consumer` and not a `Theme`, for the reason
the note gave and the framework's `Appearance.applyTo` already embodies — how far a window zooms and what
colours it resolves are one decision, and a dialog matching an application's colours but not its zoom is the
same defect one step smaller.

**Two things the note did not anticipate.**

- **The one-argument `install` stayed** at first, delegating with a null appearance as the library default look.
  Gone in the v1 sweep (2026-11-15), with the null: an application with no look to pass says `dialog -> { }`, and
  a null appearance is refused at install, because a forgotten argument read exactly like the choice.
- **The look is re-derived per dialog, not only at install.** The shared tree writes the page background and
  the message colour once at construction; the buttons are rebuilt per dialog and pick the theme up as they
  go, so those two were the only parts that would still be wearing whatever the application looked like when
  the dialogs were installed. `open` now rewrites them. An application that changes its theme at runtime gets
  a correct next dialog rather than a stale one.

`vexelray-gui-demo` passes its own look through, which is what makes this observable here at all: the demo
already reads `theme=light` from its settings, and its frames-capped run puts a dialog up. Its theme and zoom
range now come from one `look(Gui, Theme)` — the demo's own miniature of `Appearance.applyTo` — with the main
window and the dialogs as its two callers, which is the whole point of the seam.

**Guarded, by way of §6.11.** `DialogsWearTheApplicationsLookTest` (in `-harness`, which now takes
`-widget` at test scope for this one purpose) installs the dialogs with a `LIGHT` appearance, puts a dialog
up, and asserts the seam was handed *the tree the dialogs are built on* rather than merely a `Gui` — which
is the half a plausible-looking regression would get wrong. It also re-asserts the theme after the dialog is
built, and that the dialog window was never mapped. Writing it is what found §6.11; it could not pass until
that was fixed.

**Taken.** `VexelApplication` calls `Modals.install` with `appearance::applyTo`, so the framework's dialogs wear the
application's look, and the matching entry in `vexelray-framework/docs/TODO.md` is closed.

### 6.3 ~~The zoom range default is the one range nobody chose~~ — **Done**, taken as 0.5–3

`DEFAULT_MIN_ZOOM`/`DEFAULT_MAX_ZOOM` are `0.5f`/`3f`, which is what all five callers who had an opinion
wrote. The wider bounds were not deliberate, and the decisive argument is that they were never a *limit* in
the first place: `zoomRange` accepts anything down to 0.01, so tightening the default costs an application
that wants to go further nothing but a line saying so. A default is for the caller who has no opinion, and
every caller who had one agreed.

The reason is now in the constant's Javadoc rather than nowhere, which was the actual complaint. Two tests
pin it — `MinSizeAndZoomTest.narrowingTheRangeReclampsTheCurrentFactor` and `ZoomTest.zoomIsClamped` — so the
library default and its consumers' ranges cannot drift apart quietly again.

**Found while doing it, and fixed:** `Gui.zoom(float)`'s Javadoc said *clamped to `{@value #MIN_ZOOM}`,
`{@value #MAX_ZOOM}`* against two constants that do not exist — a dangling `{@value}` and, worse, a
description of a fixed clamp when the clamp has been configurable for some time. It now names the configured
range and inlines the default.

### 6.4 Three types are packed and waiting, and one artificial edge holds them

Step 3 of the framework's absorption sweep moves `Settings`, `AppHome` and `WindowMemory` out of this repo. It is
sequenced last and described as *"a single coordinated change or it is a broken build"* — Java has no type
aliases, so no deprecation window is available.

The good news is real: `GuiApp`'s only two mentions of `Settings` are prose (`:145` and `:337`, `{@code}`, not
even `{@link}`), so the frame loop has **zero** compile coupling to the settings store. The three types reference
each other, the demo, and their own tests.

**~~And the single remaining edge into this repo is artificial.~~ — Done.** `WindowMemory.java`'s
`Desktop PLATFORM` was `GuiApp::workArea`, and `GuiApp.workArea` is a one-line static delegate to
`NativePlatform.current().workArea(x, y)` that touches no `GuiApp` state. It now calls `NativePlatform`
directly, written as a lambda rather than a method reference so the platform is still resolved per call. The
remaining mention of `GuiApp` in that file is `{@code}` prose saying what it used to point at, which is the
same shape `GuiApp`'s own two mentions of `Settings` have.

**The note overstated the result, and the correction matters for sequencing.** This did *not* leave the three
types with no reference outside their own package: `WindowMemory` imports `dev.vexelray.gui.core.Gui`, and
genuinely needs to — it remembers a window's *zoom*, and zoom is a `Gui` property (`watch` restores it,
`poll` reads it back). That edge is not artificial and will not go away; the sweep moves a type that names
`Gui`, which is fine because `Gui` is not moving. What has gone is the one reference that had no reason to be
there, which was the point.

### 6.5 ~~Six capability drops go to the console; one goes to `Diagnostics`~~ — **Done** (2026-11-18)

**By the time this was taken, none of the six printed any more** — they had gone to named `sibarum.probe.Log`
loggers in the logging sweep, which reached the log file but was still six decisions taken one at a time: each its
own level, its own repetition, and none of them assertable. All six now go through `Diagnostics.dropped`, keyed by
call site:

| Was | Key |
| --- | --- |
| `GuiApp` screenshot write | `GuiApp.controls/captureWrite` |
| `GuiWindow` truncated frame | `GuiWindow.emit/overCapacity` |
| `WindowMemory` placement save | `WindowMemory.save` |
| `Gui` `onWork` listener threw (two sites) | `Gui.wake/onWorkThrew`, `Gui.onWork/replayThrew` |
| `AutomationServer` connection ended mid-session | `AutomationServer.converse/ended` |
| the no-op capture sink | `WindowControls.of/noCaptureSink`, `WindowControls.NONE/capture` |

The last was prose in `Automation.shot`; the sinks it described now say so themselves, and the prose says where.
Warn-once is per process and per call site, which is coarser than two of the old ones (per window, per tree), so
every occurrence is still at DEBUG on the old logger, with its stack trace — `Diagnostics` takes strings, and the
trace was the one thing the move would otherwise have lost. `CapabilityDropsTest` watches the two that need no
device fire.

**The guard is `ConsoleGuardTest`**, in `-architecture`: a `GETSTATIC` of `System.out`/`System.err` — or of
`FileDescriptor.out`/`.err`, the same console by another name, which is exactly how `ottermate`'s `main` was passing
unseen — in any main class goes red, with a proof-of-life test beside it in `LayeringGuardTest`'s shape. It reads
the framework modules and the demo, harness, format bench, link, NFD, scroll, krono and icon modules, because an
allow-list is only honest about places that are looked at. Five entries, each with its reason in the test:
`Ottermate.main` and `CaptureDiff.main` and `Publish.main` (command lines), the `Sockets` constructor (the
`automation: localhost:<port>` line is protocol, read by `ottermate --launch`), and the demo's `Demo` class (an
application's console is its own). An entry that stops matching fails the test too, so the list cannot go stale
into a hole.

**Found doing it:** `-architecture` listed `vexelray-gui-automation-cli` in `Bytecode.INSPECTED` and never depended
on it, so `mvn -pl vexelray-gui-architecture -am test` in a fresh checkout failed every guard on a missing
`target/classes`. It is declared now.

The entry as it was:

`vexelray-diagnostics` is a one-class module that depends on nothing, exists so a seam can say it silently
dropped something a consumer asked for, and is reachable from every module here. The framework's `-shell` routes
six reports through it. We route one — `GuiApp:1201`, the foreign-device capture case, and it is the newest code
of the seven.

The other six say it to the console instead:

| Site | What is dropped |
| --- | --- |
| `GuiApp.java:627` | a screenshot that could not be written |
| `GuiWindow.java:322` | a frame truncated because it needed more vertices than the buffer holds |
| `WindowMemory.java:356` | window placement that could not be saved |
| `Gui.java:1504` | an `onWork` listener that threw, so frames may stop arriving |
| `AutomationServer.java:78` | a driver command that failed |
| `Automation.java:574` (prose) | a capture sink that does nothing |

`WindowMemory:356` uses `System.out`; the rest use `System.err`. That inconsistency is the tell — six
independent decisions about where a dropped capability goes, taken one at a time, which is the state
`Diagnostics` was written to end.

**Done looks like:** the six route through `Diagnostics.dropped`, and a guard in `vexelray-gui-architecture` goes
red on the seventh. That module already has the pattern — `LayeringGuardTest` scans the compiled constant pool
and carries its own proof-of-life test, so a scan that had stopped matching could not pass for a clean codebase —
and `System.err`/`System.out` in a main source is a simpler thing to look for than a forbidden package.

### 6.6 ~~Two allocations per window per frame~~ — **Done** (2026-11-20)

`Canvas` (vexelray) hands a frame over without copying: `vertexArray()` is its own storage, of which the first
`vertexFloats()` floats are the frame's (good until it draws again or begins), and `runsView()` is a read-only list
it owns and refills in place (good until it is asked again; `begin` and drawing leave it alone). A run equal to the
last frame's in the same place is that frame's record again, so a still frame allocates no `Run` either; and the
clip and transform stacks, which allocated a `float[]` per push, are flat arrays grown in place. `toVertexArray()`
and `runs()` stay, as the copies, for callers that keep what they are given (every test here). `GuiWindow.draw` and
its offscreen capture, and `GuiApp`'s static `offscreen`, take the views; so do `CanvasTechnique` and
`PanelTechnique` upstream (the panel copies only on its draw-before-realise path, which keeps the array).

Measured with the thread's allocation counter after warm-up, bytes per frame: `CanvasStillFrameTest` (vexelray, five
runs, 7128 floats, a clip and a move) **28,656 handed over by copy, 0 by view**, the draw included;
`StillFrameTest` (here, a 41-box tree, one run, 7290 floats) **29,256 for the hand-over by copy, 0 by view**
(29,272 in the full suite's JVM). Both fail if the hand-over allocates again. **Still open, and found by
measuring:** `TreeRenderer.emit` itself allocates about **11 KB a frame** for that tree run alone (some 270 bytes a
node), and 32 KB in the full suite's JVM, where less of it is optimised away; so "a still window allocates nothing"
now holds for the hand-over and the bind but not for the emit. `StillFrameTest` prints that number on every build;
it does not assert it, and says so.

The entry as it was:

`vexelray` has just been through this: *"No per-frame allocation in `SdfRaymarchTechnique.record`"* is a shipped
item, and the fix was to write into caller-owned storage. The rule has not reached the GUI's frame path, which is
the busiest one on the stack.

- **`Canvas.toVertexArray()`** (`vexelray`, `Canvas.java:445`) is `new float[count]` plus an `arraycopy` of the
  whole batch. `GuiWindow` calls it every frame, per window (`:303`, and again at `:237` on the capture path).
  `CAPACITY_FLOATS` is 16 MB, so that is the ceiling on the garbage one window can produce per frame for no
  reason other than that the accessor returns a copy.

  **The fix is upstream, and we are the loudest consumer.** `CanvasTechnique:122` does the identical thing, so
  this is a `Canvas` API gap rather than a GUI mistake — the shape is an accessor for the backing array beside
  the existing `vertexCount()`, or a `VertexBuffer.update(Canvas)`, since `VertexBuffer.update(float[], int)`
  already takes a length and never needed the array to be tight.

- ~~**`GuiApp.bind`** (`:1159`) allocates an `ArrayList` and a `WindowedPresenter.Run` per run, every frame, per
  window. Unlike the above this one is entirely ours, and the run list is short — but it is called from inside
  the frame budget and the storage could be owned by the `GuiWindow` that asks for it.~~ — **Done** (2026-11-18).
  Each `GuiWindow` binds into a `BoundRuns` of its own, which keeps the last answer and hands it back, by
  identity, while every run in it is the same; when one changes, only that run is new and the list is one
  immutable copy. Immutable is half the point: `WindowedPresenter.setRuns` and `DxgiPresenter.setRuns` both
  `List.copyOf` what they are given, and `List.copyOf` of an immutable list is that list, so the presenter's copy
  went with ours. `GuiApp.bind` stays as the one-shot form for captures and delegates. Measured by
  `BoundRunsTest` with the thread's allocation counter, a twelve-run frame against the bind as it was, after
  warm-up: **568 bytes a bind before, 0 after** (600 before in the second surefire execution's JVM). The test
  fails if a still window's bind allocates again. Also taken: `GuiWindow.draw` asked `canvas.runs()` twice a
  frame, and that accessor is a fresh `ArrayList` per call, so it is asked once.

**Done looks like:** a still window allocates nothing per frame. Worth measuring before doing: `Probe` already
counts vertices and runs on the DRAW lane every frame (`GuiWindow:301`), so the number that would justify this is
one the instrument can already produce.

**Still open, and upstream:** the first bullet. A frame that draws still pays `Canvas.toVertexArray()` and one
`Canvas.runs()` copy, both `vexelray`'s; nothing here changed `Canvas`. Until that lands "a still window allocates
nothing" holds for the bind and not for the frame.

### 6.7 ~~A fifth copy of `vkFormat`, and it is a throwing default~~ — **Done**

`GuiApp`'s private `vkFormat(int components)` is gone; `canvasConfig` builds its attributes with
`GraphicsPipeline.VertexAttribute.floats(location, components, offset)`. One import fewer to write, one
`default -> throw` on our own value retired — §1's rule collected rather than converted — and the refusal of
3 components is now upstream's documented decision instead of a copy that looked like an oversight.

Upstream has just deleted this function four times over. `GraphicsPipeline.VertexAttribute.floats(location,
components, offset)` and `GraphicsPipeline.floatFormat(int)` exist now, with the same three cases, the same
throw, and a Javadoc explaining that 3 components is refused deliberately rather than forgotten
(`R32G32B32_SFLOAT` is not guaranteed as a vertex format). That dedup counted the copies *inside* `vexelray`;
ours is in another repo and was out of its reach.


### 6.8 ~~The capture builds its own device, and that is why viewports come out blank~~ — **Done** (2026-11-18)

`GuiApp.capture(Gui, int, int, String)` and `capture(Gui, int, int, Color, String)` are instance methods that settle
and lay the tree out as the static form does and draw it on the application's own device, atlases and canvas
shader, on the page colour or a given one. The static and instance forms share one private `offscreen(...)` — the
render pass, tables, vertex buffer, pipeline and group passes made for the frame and closed after it — and differ
only in whose device, fonts and images they hand it. Main thread only: called off the loop's thread (or, before
`run`, off the thread that made the application) it throws rather than touch the device. Not a `Gui` member, so no
`@Stability` row; `GuiApp` is not one of the four marked types.

`CaptureOnDeviceTest` (harness) proves it: a 32×32 target from `app.viewport`, cleared to magenta, shown by a node
in a tree no window shows, comes out magenta in the instance capture with no `foreignDevice` report; the same tree
through the static capture comes out blue there and reports it; and an off-thread call is refused.

**Routing the callers turned out to need nothing, and that is worth saying plainly.** None of the three the entry
named was on the static path while an application runs. The automation `shot`, the title bar's screenshot and
`SaveScreenshot` all go through a window's controls to `GuiWindow.capture`, which reads back the frame the window
presented — on the application's device already, offscreen fallback included. The recorder taps presented frames
(`WindowControls.tap`), same device. The demo's `--capture` and `--capture-zoom` run with **no** application — they
return before `new GuiApp` — so they are the genuinely device-less case the static overload stays for, and their
chapters register no viewports in that mode. The remaining static callers are the format bench and tests, all
device-less. So the instance form's users are new ones: an application photographing a tree at a size of its
choosing, or one no window shows.

Not done: the static form is still `OffscreenDraw` on a device of its own, so §6.1's engine-backed headless path
is no nearer than it was; what changed is that both captures now go through one `offscreen(...)`, which is the
piece that would move.

The entry as it was:

`GuiApp.capture` (`:996`) is static and constructs a whole second world: its own `VulkanInstance`, its own
`VulkanDevice`, its own render pass, atlas and pipeline. That is the direct cause of the one `Diagnostics` report
we do route — a descriptor set means nothing to a device other than the one that allocated it, so a capture of a
tree holding a marched viewport comes out correct about every panel and border and blank exactly where the
content was.

`bindable()`'s Javadoc calls the substitution *"right, and it stays"*, and for a genuinely device-less capture it
is. But most captures are taken by an application that is *already running* and already has a device — and for
those the whole problem is self-inflicted.

**Done looks like:** an instance `capture(...)` on `GuiApp` that renders on this application's device and atlas.
The foreign-device case then disappears for every application photographing its own tree, and the static overload
stays for the one case that needs it. Two further reasons to want it:

- It is the piece of §6.1 with no multi-window problem — single target, no swapchain — so it is where an
  engine-backed path would start.
- It goes through `OffscreenDraw`, one of the three private copies of the Vulkan struct layouts `vexelray`'s own
  P2 wants to consolidate, and which its planned `Target.Kind.OFFSCREEN` / `OffscreenPresenter` work would
  supersede. Fewer callers is strictly better for that migration. Note the upstream half is **not** available
  yet: `OFFSCREEN` is authorable and throws.

### 6.9 ~~`Automation` is bound to one `Gui`, and the tree already knows how to name a window~~ — **Done**

**Most of it was already there, and the entry was written against the wrong class.** `Automation` is bound to one
`Gui`, but nothing serves one any more: the framework's `Driver.open` puts a `Windows` on the socket, over
`GuiApp.windows()`, and `Windows` already asks for the open windows on every command, makes one `Automation` per
tree, and lets a connection choose among them with `window <name>`. So one socket already drove every window,
the designer's viewport included — `window viewport`, then `tree` and `shot`. The designer's second socket predates
that, or never noticed it.

What was still missing, and is now done:

- **A target could not name its window.** `click viewport/view.canvas` failed (`no landmark
  'viewport/view.canvas'`), and `go viewport/x` from the main window came back
  `forwarded to window 'viewport'` instead of arriving. Now a target written as an `Address` sends that one
  command to the window it names — `move`, `click`, `rightclick`, `down`, `up`, `scroll`, `touch`, `tap`, `drag`
  (both ends in one window, or refused), `go` and `await` — and leaves the session's choice where it was. A
  driver handed an address for its own window strips the window part; one for another window is refused rather
  than looked up locally, where the same landmark name may be a different node. The verbs with no target
  (`tree`, `shot`, `size`) still take the chosen window: there is nothing in the line to route by.
- **Late and replaced controls were half solved.** `Windows` dropped a driver whose tree had closed, so a window
  closed *between* two commands got fresh controls; but one closed and reopened under the same tree between two
  commands — the designer's viewport, the calculator's settings — kept the dead set, and `shot` photographed a
  window that was gone. `Automation.following(gui, supplier, timeline)` now looks its controls up on each use, and
  `Windows` hands every driver a lookup into the current `windows()` list. Nothing is captured at construction.

Pinned by `WindowsTest` (an addressed click reaches the named window and not the chosen one's landmark of the same
name; `tree` and `shot` reach the chosen one; a reopened window is photographed through its new controls; a drag
across windows is refused). Verified with `ottermate` against `calculator-vexel-demo` on one socket: `click
button.settings`, then `go settings/setting.number_type` arrived, `click settings/setting.form` opened that
dropdown in the settings window while `window` still answered `main`, and `window settings` / `tree` / `shot`
listed and photographed it.

**For removal, not removed:** `vexelray-designer`'s `DesignerWiring.drivers` and `delegatingViewControls` — the
second `AutomationServer` at `Driver.port() + 1` and the controls that read `viewControls` per command. Both are
what `Windows` now does on the first socket (`window viewport`, or `click viewport/view`). Left in place because
the designer is not kept compiling, so the removal cannot be checked; delete both with it when it next builds.
The framework's sketched `Driver.open(shell, gui, controls, offset)` is not needed.

The entry as it was:

`Automation.java:71` takes one `Gui` and one `WindowControls` at construction. A multi-window application
therefore needs one `Automation` and one socket per window: `vexelray-designer` binds its second itself at
`Driver.port() + 1`, because `tree` on the first does not list the viewport and `shot` on it photographs the
wrong window.

The framework has recorded its half and declined to act — *"one application is not a census"* — and it also
recorded the two things that make the designer's second driver awkward: a named window's controls arrive *after*
the driver starts, and are replaced when the window is reopened.

**Both of those are already solved here, for a different caller.** `GuiApp` keeps `named` windows and routes an
`Address` that names one, and `Automation:365` already parses an `Address` for its own `go` command. So the
addressing vocabulary exists and the driver simply does not use it — and resolving the window per command is
exactly what makes late-and-replaceable controls a non-problem, since nothing is captured at construction.

**Done looks like:** an `Automation` over a `GuiApp` that resolves its target window per command, so one socket
drives an application rather than a window. Recorded here as the GUI half so the two halves are not proposed
independently — the framework's sketched `Driver.open(shell, gui, controls, offset)` is the shape this would make
unnecessary.

### 6.10 ~~Two smaller things, from reading the same files~~ — **Done** (2026-11-18)

- **The buffer grows.** `CAPACITY_FLOATS` (5M floats, unchanged so nothing that fitted pays a grow) is where a
  window starts; a frame that needs more doubles it, up to `MAX_CAPACITY_FLOATS`, eight times that (160 MB, about
  a quarter of a million quads). Past the ceiling, or when the device refuses the bigger buffer, the frame
  truncates as before and says so through `Diagnostics` (`GuiWindow.emit/overCapacity`, `.../growFailed`). One
  `fit(vertexCount)` decides for both the frame and the offscreen capture. A grow makes the new buffer first,
  waits the device idle, closes the old one and re-points the presenter (`configureDraw`; both presenters re-read
  the binding every frame): a hitch on the frame that needed it, logarithmically rarely. On §6.6: the upload is
  still `VertexBuffer.update(float[], int)` with the length from `fit`, so the upstream change that stops copying
  out of `Canvas` changes where the floats come from and nothing here about size. `WindowSurfaceAndBufferTest`
  pins the arithmetic. **Not exercised end to end:** no test draws 32 thousand quads into a real window, so the
  grow itself has run in no test.
- **Present support is asked per surface.** Every window on the swapchain path asks
  `vkGetPhysicalDeviceSurfaceSupportKHR` for the device's queue family as its surface is made, before a
  swapchain; one that cannot present is refused through `Diagnostics` (`GuiWindow/surfaceUnsupported`) and then
  thrown, with the surface destroyed and the window closed, because a swapchain on it is undefined behaviour. ~~The
  call is made by hand (`SurfaceSupport`, through `VkLoader.instanceCommand`) because supirvast's
  `VulkanInstance.surfaceSupported` is private: **upstream should make it public and this should call it.**~~ —
  **Done** (2026-11-20): supirvast's `VulkanInstance.surfaceSupported(physicalDevice, family, surface)` is public, and
  `SurfaceSupport.presents` calls it; the hand-made call is gone, and a query that fails (`NativeException`) still
  answers no, as the hand-made one's non-success `VkResult` did. The decision half and its test are unchanged. A
  window a `PresenterProvider` presents (DXGI, so every window on Windows) has no Vulkan surface and is not asked,
  which also means the native half has not run on this machine; the decision half is in the same test.

The entry as it was:

- **The vertex buffer does not grow.** `GuiWindow.java:77`, `CAPACITY_FLOATS`, 16 MB — and its own comment says
  *"the real fix is a buffer that grows; until it does, `draw` degrades rather than throws."* Truncation is the
  right failure and should stay as the backstop, but a plot dense enough to hit it is a plot drawn wrong, and the
  arithmetic in that comment shows how reachable the ceiling is. Related to §6.6: an upload path that stopped
  copying is the same code that would have to handle a resize.
- **The device is selected against the first window's surface.** `GuiWindow`'s class Javadoc records this as a
  scaffold caveat and calls a per-surface support check at creation a correctness follow-up. It was safe when it
  was written, because there was one window. There are now two shipped multi-window applications on this stack
  (the editor's three, the designer's two), so the follow-up has real users even though no platform has yet
  produced the failure.

### 6.11 ~~The harness cannot host a test of anything modal~~ — **Done**

Found trying to write §6.2's guard, and it was why there was not one. `HarnessApp` created its **main window
on the calling thread** — `new GuiApp(config, this::create)` ran in the constructor, and `GuiApp` calls the
factory synchronously for the first window — and every window opened afterwards on the **loop thread**,
because `requestWindow` posts. `close()` then joined the loop and called `app.close()` from the calling
thread, destroying the loop thread's windows: on Windows, `DestroyWindow` refuses a window created by another
thread with `ERROR_ACCESS_DENIED`.

**It was latent rather than visible, which is why it went unnoticed.** `PopupsAreNeverMappedTest` opens a
second window, leaves it open, and tore down green. Bisected against that test, the trigger was
`GuiApp.modalWindow(w)`: a satellite window was fine, `Decorations.CLIENT` was fine, both together were
fine, and adding the one `modalWindow` call a dialog makes in its `onCreated` failed every time — still
failing when modality was released with `modalWindow(null)` and settled before teardown. Disabling the main
window is evidently enough to move activation onto the loop thread's queue for good, and the cross-thread
teardown stopped being survivable. So the test that passed was passing on luck about activation, and the one
that failed was the same defect with the luck removed.

**Fixed as described.** `HarnessApp.live()` is the loop thread's whole life — build the `GuiApp`, run it,
release it in a `finally` — and `start` waits on a latch for the application to exist before it returns.
`close()` now only asks the loop to stop, joins, and reports; it closes nothing itself, which is the whole of
the fix. Every window belongs to one thread and is destroyed by it, which is also what the rest of the stack
means by *"Vulkan, the window and present stay on the main thread"*: the harness's loop thread **is** its
main thread, and building the device on a different one was always the odd part.

**Three things worth keeping from doing it.**

- **A failed start is now loud and early.** `start` throws rather than returning a harness whose `app` is
  null, and the latch is released from a `finally` so a build that threw does not make every caller wait out
  the timeout to find out. `rethrow` distinguishes *never came up* from *the frame loop died*, because with
  construction on the loop thread those became two different failures reported through one field.
- **A start that got halfway used to leak a device.** If the `GuiApp` was built and reading its first window
  then failed, nothing would ever hold that reference again. `release(GuiApp)` covers both exits.
- **The dialog test runs in under a second**, against the ten-plus of the capture tests. It was never slow;
  it was failing in teardown, and a five-second join was most of what the earlier attempts were measuring.

### 6.12 `Popout` has no live user, and is kept on purpose

Built for a prototype UI and used by nothing now except `PopoutTest`. **Keep it** — it is the docking half of a
layout an application will want again (§4.5 counts on it for that half beside `SplitPane`). Two things to settle the next time
something adopts it, both found while chasing message storms (2026-10-04), neither yet measured in a live app:

- **The second tree's mailbox may fill unread.** `Popout.java:227` builds the popped-out `Gui` on the *host's*
  bus, eagerly, and that tree's mutations are drained only while its window is framing. Once the content has been
  built there (first pop-out), every change the application's model makes to it while docked queues for a window
  that is not running. Check the depth across a dock/undock cycle before relying on it.
- **Its probe name is the host's.** Pumped-mailbox counters are keyed by topic alone (`atchung`'s `PumpedReg`),
  so the two trees report as one `vexelray.gui.mutations` and a backlog in the hidden one is indistinguishable
  from the live one. Per-owner mailbox names are on the storm-troubleshooting list and would settle this.

---

## 7. Found reviewing whitespace marks and stopped lanes

Both landed in one commit (2026-10-08): `Whitespace` with `Node.whitespace`/`lineEnds` drawn by
`TreeRenderer.drawMarks`, and `Gui.dropIfStopped` absorbing a stopped lane's rejection. A review of that commit
found the following. §7.1's first item is the one that matters: it is the feature failing at its own job.

### 7.1 Whitespace marks

- **Blanks at a soft wrap are never dotted.** `TextLayout.breakLineSpans` (engine, `vexelray-text`) drops the
  spaces and tabs at a wrap point out of *both* rows — its own javadoc says consecutive spans leave a gap — and
  `drawMarks` only walks `[line.start, line.end)`. So with word wrap on, trailing blanks and runs that cross the
  wrap width get no marks, which are exactly the blanks the feature exists to show. `WhitespaceTest
  .aWrappedRowIsJudgedAgainstItsHardLine` passes only because it hand-picks contiguous ranges the breaker never
  produces. Either the gap is drawn (attribute it to the preceding row, as the javadoc already says to treat
  it, and give the dots a place past that row's last caret) or the breaker stops dropping it; decide which owns it.
- ~~**`trails` is not bounded by the row.**~~ **Done (2026-10-18):** each hard line's last ink is found once, as the
  loop starts the line or crosses its `'\n'`, searching only `[start, to)`.
- ~~**No-break spaces are not whitespace to it.**~~ **Done (2026-10-18):** `blank` also takes `Character.isSpaceChar`.
- ~~**`switch (this)` with a `default` that means `BOUNDARY`.**~~ **Done (2026-10-18):** each constant implements
  `shows`.
- **Nothing turns it on.** The `TextGeometry`-backed test with wrap on landed (2026-10-18,
  `WhitespaceTest.wrappedRowsAreJudgedAgainstTheirHardLine`), with `blanksAtASoftWrapAreMarked` written and
  `@Disabled` until the first item is decided. The demo toggle is still to do.

### 7.2 ~~Stopped lanes~~ — **Done** (2026-10-18)

A closed `Gui` counts as stopped whatever the lane, so a lane that only forwards to a pool no longer throws in the
teardown race, and each drop is reported through `Diagnostics.dropped`, once per lane (`Gui.handlers/stopped`,
`Gui.async/stopped`), saying whether the `Gui` closed or the lane shut down. A lane that refuses while running
still throws. `LanesTest` covers both, and the text editor's late publication into a closed `Gui` (its FN-13).

## 8. Bugs in shipped widgets

### 8.1 Left/Right walks onto tab headers nobody can see

**Fixed (2026-10-10)**, as step 1 of [tab-overflow.md](tab-overflow.md) describes. Two defects, not one: besides the
missing reveal, Left/Right left focus on the header they were pressed on, so a walk never got past the next tab.
The arrow claims now move focus with the selection. The original entry follows.

The tab bar is a fixed-height row with scrolling off (`Tabs.java:245`), and `FlexLayout` has no wrap. When there
are more headers than width, the extras lay out past the bar's right edge and are clipped. They are still
focusable and still claim Left/Right, so walking the bar with the arrow keys moves focus onto a tab that is off
screen. The selection changes and the page switches, but the header that says which tab you are on can't be seen.
No pointer gesture reaches the clipped tabs either, and nothing tells you they exist.

**The fix for the walk-off is one line:** `select` calls `scrollIntoView()` on the newly selected header, with the
header row made a horizontal scroller. That's step 1 of [tab-overflow.md](tab-overflow.md), and it stands alone:
it doesn't need the `Overflow` seam, wrap or the menu. A test walks Right past the edge and checks the selected
header's rect lies inside the bar. Reaching the clipped tabs by pointer is the rest of that plan, which is paused.

### 8.2 A holding button does not look held while a key holds it

Found driving vexelray-sim-physics' coupled demo (2026-11-23), whose shoves are each a `Keymap.hold` given to a
`Button.holds`. With `keydown UP` holding `physics.toss`, `get shove.toss` says `held yes`, but `shot` shows the Toss
button exactly as its neighbours: hold.md §6.2 says it "shows held while the hold is `down()` from **any** holder". Held
by the pointer (`down @shove.dunk`), the button shows its focus ring and little else, so the held look may be too faint
to read rather than missing. To check: the held look's paint in a shot of the gallery's Hold chapter with F7 held and
with the pointer down on Back, side by side.

## 9. Found building `Board` / `Deck`

### 9.1 ~~`padding(Length)` does not undo `padding(vertical, horizontal)`~~ — **Done** (2026-10-18): the one-argument form clears the axis pair, so the last call wins

They write different props — `PADDING`, and `PADDING_Y`/`PADDING_X` — and the per-axis pair wins. So a node padded
by the two-argument form and later "reset" with `padding(Length.ZERO)` keeps its padding, silently, and everything
inside it stands off by the amount nobody can see being set. `Board` hit it the first time a gap's pad (inset by
the axis form) became a card's resting slot: the landed card sat 5px low, and every card below it with it. Fixed
there by resetting with the same form. The trap is general: either the one-argument form clears the axis pair, or
it is the axis pair, written twice.

### 9.2 ~~The gallery never goes quiet, so `settle` always times out there~~ — **Done**

**Resolved, and the refusal now says what it is refusing for.** The cause was the Images chapter's sprite-sheet
loop running behind every other page; `ImageChapter.shown` now runs it only while the page is on show. Walking all
seventeen chapters with `click` + `settle` answers `ok` on sixteen, and on Images, where a loop is the point,
refuses with `timeline: next entry at @15.506s (images: sprite sheet)`. Getting there needed the reasons to reach
the socket: `Timeline.whyBusy()` (a default, empty), `KronoGui.whyBusyAtLastTick()` (taken at the end of a tick, and
only when asked, since the walk costs one step per effect), and Kron's `whyBusy` naming the shreds due at the next
deadline rather than giving the moment alone. `every(name, period, body)` is how a loop gets a name worth reading.
One trap found on the way: a reason read at the end of the wait has to have been *asked for* on every poll. Asking
once at the start read back the tab crossfade still in flight from the click, named as the reason ten seconds later.

The original report, kept for the record: driving the demo over its new automation socket, every `settle` answers `err the timeline did not go quiet within
10000ms`, on every chapter, before and after any input. Something registers repeating work on the clock for the
whole run; which one was not established (a caret blink on a page not on show is the first suspect). It is §0.2's
other half — there, `settle` says `ok` too early; here it can never say it — and it makes a script against the
gallery wait ten seconds per `settle` and then proceed anyway. A chapter that is not on show should have nothing
on the timeline.

### 9.3 A deck's cards cast shadows its scroll box clips

A deck scrolls, and a scroller clips to its own box, so a card's elevation is cut off at the deck's edges unless the
deck is padded wider than the shadow. `CardsChapter` pads its decks by `dp(8)` horizontally and says why. The deck
could pad itself by the carried rung's depth, but that is a layout decision made on the application's behalf;
recorded until a second application has to remember it too.

### 9.4 ~~Two docs describe a pointer lock the code does not take~~ — **Done** (2026-11-20)

The code now does what the docs promise (tactroller `aa95270`). While a `RAW` lock is held and the window is in
front, every poll clips the hidden cursor to the client rect in screen coordinates with `ClipCursor`, measured afresh
each time, so a window that moves or resizes is followed and a clip the system dropped is put back. The clip is let
go while another window is in front (and taken again when this one is back), and freed with `ClipCursor(NULL)` on
unlock, detach and close. The position the lock reports is pinned: the pointer's, the button edges', and the point
the pointer-target question is asked about are all the client point the pointer was at when the lock was taken,
kept inside the client rect and carried along when the window moves. A pinned pointer is never on a resize band.
`PointerPin` holds that arithmetic and `PointerPinTest` pins it. **The native half is unrun**: a test cannot take
the desk's cursor, and an agent-started app is a background run that never touches it, so the clip itself has not
been seen working on a real window. macOS and Linux take no lock at all (`supportsPointerLock()` is false), and
`PointerLockMode` now says so instead of naming their raw-input paths.

The original note: found surveying the stack for the pointer ride (transfer.md §13.4). tactroller's README (the scope table) and
`WindowsInputBackend`'s javadoc say the lock "manipulates `ClipCursor`"; `ClipCursor` is bound and never called.
And `DragEvent`'s javadoc, with this repo's README, says that under a `RAW` lock the absolute position is pinned;
on Windows nothing pins the hidden cursor under `RAW` — the OS cursor keeps moving, so `PointerMoved.x/y` keep
changing and can leave the window, and only the restore on unlock hides it. Either the docs say what the code does,
or `RAW` clips to the client rect while locked, which is what the docs promise and what a mouselook wants.

### 9.5 ~~A pointer ride moves the real cursor under an automated run~~ — **Done**

As proposed. The first line that drives installs `Cursor::carry` as the `Gui`'s `PointerWarp`, keeping the host's,
and `letGo` (the hand released, or the connection closed) puts it back. A ride step is one published move a frame
apart, so the cursor still never teleports. `AutomationTest.aPointerRideCarriesTheDriversPointerAndLeavesTheRealOneAlone`
pins all three: the host warp is never called, `where` reports the ride's position, and the host gets its warp back.
Needed a `Gui.pointerWarp()` getter, for the giving back.

The original note: `ottermate`'s pointer is a virtual one on the bus; a cancelled card's `PointerRide` moves the OS cursor through
tactroller. In a scripted run that cancels a drag, the real cursor jumps into the window for the length of the
flight, and the next poll reports it as motion. Harmless, and the ride still behaves — it is the hand that wins,
and the automation's pointer agrees with the ride's steps — but a run on a desk somebody is using moves their
mouse. Automation could install a `PointerWarp` that moves its own `Cursor` instead.

## 10. Found reviewing enter and exit motion

Both are costs of `3844bff` (EnterMotion, ExitMotion, Presence), found reading it after it landed. Neither changes
what is drawn; both are frame-loop work the rules say should not be there.

### 10.1 ~~The presence walk allocates a list every frame something arrives or leaves~~ — **Done** (2026-10-23): one `gone` list on the `Gui`, cleared per walk

`Gui`'s frame builds `new ArrayList<>()` for `Displacement.present` to collect finished departures into, on every
frame the walk runs, which is every frame of an arrival or a departure. The frame loop is not to allocate. Keep one
list on the `Gui` and clear it per walk, as `Reconciler.departed` already is.

### 10.2 ~~An arrival with no enter motion still costs a whole-tree walk~~ — **Done** (2026-10-23): `attached` sets the flag only for a motion other than `NONE` or a node coming back; `EnterExitTest` counts the walks

`Reconciler.attached` sets `presenceDirty` for every node that joins a laid-out parent, whatever `enters` is, so
with `EnterMotion.NONE` attached (the default) each frame that adds a node walks the whole tree once to write
presence 1 and rise 0, which it already was. Large trees that add often (the editor's rows, a log) pay it on every
edit. Set the flag only when the motion is not `NONE`, or when it is a leaving node coming back.

## 11. Left over from frame-loop steps 3 to 5

Found landing [frame-loop.md](frame-loop.md) steps 3 to 5 (2026-11-20). Each is written up in the plan; these are the
pointers.

### 11.1 The input mailbox's overflow still halts the process

§D says the discrete queue counts overflow loudly instead of halting; `InputDispatcher.MAILBOX` is still
`Backpressure.FAIL`, because atchung's other policies drop silently and Decided 3 forbids the framework dropping
discrete input. A decision for the author: a counting policy in atchung, or an unbounded queue with a loud high-water
mark. frame-loop.md, *Measured after step 4*.

### 11.2 Pointer history is not wired into the framework's shell

`vexelray-framework`'s `TactrollerInputBackend` needs the one call the gui demo's `WindowFeed` makes each frame,
`tactroller.pointerHistory(gui.secretary().deliversEvery(PointerMoved.class))`, or `every(PointerMoved)` in a
framework application hears one move a sample. frame-loop.md, *Step 5: what is not done*.

### 11.3 Pointer history has not been seen with a real mouse

Background runs cannot produce it. At the desk: the gui demo with `every(PointerMoved)` and a quick stroke, counting
moves heard against frames. X11 and macOS keep no history yet. frame-loop.md, *Step 5: what is not done*.
