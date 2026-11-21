# The frame contract: one way for code to run on the GUI thread

Status: **Proposed 2026-10-29; steps 1 to 5 done** (5 on 2026-11-10) (4 on 2026-10-31, built device-free rather than in the engine:
see step 4); **step 0 measured 2026-11-21** (*Step 0, measured*, below; the offset from sound is not). Supersedes *pacers.md* (committed as `06f27c2` the same day), which
proposed a third exception to T7.1 for video; the author pointed out that pacing is drawing, and that drawing,
presentation and pacing should be one API. The ask first, then what the code does today, then the design, how each
guarantee is held, what moves onto it, the questions it leaves open, and the order of work. It answers the second
ruling in Rasterware's port inventory (`Pix/docs/framework-notes.md`, *vexelray-codec: playback has no message form yet*):
how a video is paced in 0.2. It builds on [tree-thread.md](tree-thread.md), [frame-loop.md](frame-loop.md) and
vexelray-framework's `threading.md` (T7.1 to T7.4, and the declared-step exception under T7.2).

## The ask

The author's, 2026-10-29: a general way to extend what the render thread does each frame, **as safe as it can be
made without costing performance**, of the same family as `RenderTechnique` (an SPI the engine drives, under a
written thread contract) and `Look` (an appearance stated as data, naming parts composed ahead of time). And then:
**drawing, presentation and video are one thing, and follow one API.**

Ruled with it: **the codec's views (`ImageView`, `VideoView`, `Playback`) and vex-suite-common's `suite.view` are
widget libraries.**

## What happens today

- **T7.1 named two exceptions** to "no application code on the main thread": drawing and presentation (T7.4).
  (Restated 2026-10-29 as one, T7.6, by this plan's step 1.)
- **Presentation is "told".** A `@View`'s `@Subscribe` methods are drained in the widget tick; it hears a message
  and writes its widgets and nodes.
- **Drawing is "told" too.** A node holds a `Picture` (`Node.picture`), a value a view builds with `Sketch` when it
  hears that something changed; `TreeRenderer.emit` turns it into canvas vertices. No application code runs at emit.
- **Code that is "asked" at draw time exists, but only inside the framework.** `PaintMotion` is told a colour
  changed (`repainted`) and asked what to draw now (`drawn`, called by the renderer), and says whether it is still
  `moving`. `LayoutMotion` is the same for position. The `Clock` behind `Timing` and `Tween` runs a function per
  step. This is the shape every moving thing needs, and no library or application can reach it.
- **So a moving picture has nowhere to go.** The codec's players are `krono.spork` loops (`Playback:466`,
  `VideoView:216`, `ImageView:620`) that poll every `POLL_MS` and meet input and the decoder in one locked object;
  gui step 18 took `KronoGui` away and gave nothing for *which of these frames is due now*. `Tween` covers a value
  from 0 to 1, at the cost of a bus message per step.
- **The GPU half is already right.** `StreamTexture` is a ring of slots written on any thread, submitted and shown
  on the frame's thread, and a node names `live()`, never a slot.

## The design

### A. One part shape, two halves

Everything that runs on the GUI thread is a **part**: a `@View`, a widget, or the framework's own motion. A part
has one immutable state and two declared halves, and nothing else of it runs on the GUI thread:

| Half | When it runs | Signature | Does | Today's name for it |
| --- | --- | --- | --- | --- |
| **told** | a message arrives, in the widget tick | a declared step, `(state, message, out) → state` | changes the part's state; builds what is costly (a `Picture`, a node, a feed request); sends | presentation (T7.4), drawing (T7.1) |
| **asked** | at emit, sampled for the frame's present time | a declared function, `(state, frame, drawn) → next due` | chooses and parameterises what its nodes show *now*: which picture, which slot, an offset, an alpha, a colour | `PaintMotion.drawn`, `LayoutMotion`, the `Clock`, `krono.spork` |

**Told builds, asked chooses.** That one line is the whole division of labour, and it is what makes the asked half
cheap enough to run every frame: anything that allocates (a picture, a node, a string) is built when something
changed, and the asked half only picks among what the told half built and sets numbers on it. A still part has no
asked half at all and costs what it costs today.

A declared step is already ruled safe under T7.2 (*a declared step sent to the state that runs it is not a
callback*), with its four rules and atchung's `Ledger`. The asked half is the same kind of thing: a static function
the part declares on its own state, capturing nothing, checked at compile time. So **T7.1 is restated with one
exception, not three: the GUI thread runs a part's declared steps and its declared draw, and nothing else.**

### B. The asked half

```java
@Draw
static long draw(Player.State s, Frame frame, Drawn out) {
    int slot = s.feed().dueAt(frame.presentNanos(), s.timebase());
    out.slot(s.screen(), slot);
    return s.playing() ? s.feed().nextStampAfter(slot) : Frame.NEVER;
}
```

- **`Frame`** carries the present time, the presenter's predicted `NextPresent` (tree-thread.md B), not the moment
  emit began; the window's scale; and the reduced-motion flag. A part picks for the moment its picture is seen.
- **`Drawn`** is a sink the framework preallocates per part: it addresses the part's own nodes, by the handles the
  told half made, and sets what can change per frame (picture choice, stream slot, offset, scale, alpha, paint).
  It cannot add, remove or restructure nodes: that is the told half's, in the tick, where layout follows.
- **The return is when the part next needs asking**, or `Frame.NEVER`. It replaces `PaintMotion.moving()`, `Tween`'s
  per-step messages and the codec's `POLL_MS`. The main thread parks until the earliest due time of any part on
  screen or an OS message, so draw-on-change (frame-loop.md rule 2) holds: a paused video, a settled fade or a
  hidden part costs no frame.
- **It may not send.** What it would report (a video's position, that it ended) the told half derives instead: the
  framework publishes a part's due-time crossings as a state topic it can hear (C), at a rate the part declares.

### C. Time as a told input

A part that must *act* on time passing (a seek bar's position, a video that ended and should say so, a fade that
should then remove its node) does that in its told half, from a message: the framework's `Timer` (built,
`TimerTest`), or the part's own **clock topic**, which the framework publishes for a part with an asked half at the
rate it declares (10 Hz for a seek bar), carrying the present time it last drew for. So reporting is a message like
any other, sent from a step, and the asked half stays pure.

### D. The feed: how a producer hands frames in

The one new piece of shared memory, and the only thing left of *pacers.md* in its own form. A **feed** is
`StreamTexture` with a presentation stamp on each slot, stored with a release write when the producer hands the slot
over: single producer, single consumer, fixed slots, no lock in the read. It is the kind of seam T7.3 already allows
("where a foreign thread hands something in").

- **A producer** is anything off the GUI thread: the codec's decoder threads (infrastructure), a component on a
  declared lane (the fluid simulator), a job. It never waits on the frame; `take` returns null when the ring is full,
  which is the backpressure.
- **Landing is ahead of showing.** The host submits a handed-over slot's copy on the next frame; an asked half may
  choose only a landed slot, so choosing costs no transfer.
- **Pixels never cross the bus.** The told half asks for a feed (a request to the host, like any GPU resource in
  tree-thread.md D) and keeps its handle in its state.

*As built (step 4, 2026-10-31):* the feed is vexelray-gui's `Feed`, not `StreamTexture`: device-free, its slots in the
heap, made by whoever produces (a job's reply carries the feed it wrote, as a handle), and uploaded by each device
that draws it. `take` answers `-1`, not null, when the ring is full. Step 4 says what changed and why.

### E. Where it runs

At emit, where `PaintMotion.drawn` already runs: on the main thread now, and on the tree thread if tree-thread.md
goes ahead, which already samples the present time for its emit. One consequence to measure: a playing video then
re-emits the canvas once per video frame. If that costs, the renderer can resolve a slot choice at record instead of
at emit, as `StreamTexture.live()` already does for the descriptor. That is an implementation detail behind the same
contract, decided by step 0's numbers, not a second API.

## How each guarantee is held, earliest first

| Guarantee | Held by |
| --- | --- |
| Only declared halves run on the GUI thread | the processor: a part's told steps and `@Draw` function are found from declarations, and the generated wiring calls nothing else (compile time) |
| A told step is a step | the existing step check (`StepCheckTest`) |
| An asked half is pure and cheap | the same check, plus: static, reads only its parameters, and no `new`, no array or string building, no locks, I/O, logging, `Thread` or bus (`DrawCheckTest`). After the step check's principle: it never refuses safe code, only what is certainly unsafe |
| No application code holds a frame hook | the SPI's host side is in `spi`, reached from no `Gui` method (`GuiSurfaceTest`); a `@View` importing `spi` is refused (owed with `@View`) |
| A slow draw cannot hold a window | the framework times every asked half against a budget; over it for a run of frames, the part is frozen on what it last drew and reported through `Diagnostics`. A stuck picture, loudly, never a stuck window |
| The feed is the only shared memory | T7.3's allowlist names it; the architecture test reads the sources |
| Single-thread mode changes nothing | the halves run in the same places in both modes; one witness run in both, identical told logs |

The same checks now cover drawing and presentation, which today are held by convention and the T7.2 walk alone.

## What moves onto it

| Today | In 0.2 |
| --- | --- |
| a `@View`'s `@Subscribe` methods | its told half, unchanged in form; they become checked steps when phase 4's `@View` checks land |
| a view writing a `Picture` on a message | told, unchanged |
| `PaintMotion`, `LayoutMotion` | framework parts with an asked half: `repainted` and `moved` are told, `drawn` and the displacement are asked, `moving()` is the due time. Their behaviour does not change; they become the first users of the contract, which proves it carries real motion |
| `Tween`, `Timing` run by the `Clock` | `Timing` stays the data a widget is given; a view that draws its own motion holds a target and a start time in its state and is asked, rather than hearing a bus message per step. `Tween.VALUE` stays for a view that wants the value as a message |
| `krono.spork`, a video (`Playback:466`, `VideoView:216`) | a codec widget whose state holds the feed, the transport (playing, rate, loop, sought to) and the timebase; asked picks the due slot; `Play`, `Pause`, `Seek` are told; `Position` and `Ended` come from its clock topic. `Playback`'s loop, `POLL_MS` and its locks are deleted |
| `krono.spork`, an animated image (`ImageView:620`) | the same, with per-frame durations on wall time |
| `krono.spork`, the viewer's inertia (`PictureViewer:1020`) | an asked half: a velocity and a decay in state, the offset computed for the present time |
| `krono.ramp`, fades (`ImageView:463`, `PictureViewer:1281, 1570`) | `Timing` on a widget, or an asked alpha |
| `krono.after`, settle and idle (`PictureViewer:1033, 1541`) | `Timer.after`, told |

The decoder threads, `Sound` and `Track` stay: they are producers behind the feed, and the inventory already lists
them as no offence.

## Performance

- **A still window costs nothing new.** No asked halves due, no frame.
- **Per frame, per part asked:** a static call with no allocation, timed. For a video, a search over a handful of
  stamps and at most one slot shown.
- **Per moving thing, against today:** one bus message per animation step (`Tween`) or a timeline loop polling every
  `POLL_MS` (`krono.spork`) becomes one call at emit, sampled for the present time rather than whenever a thread
  woke. Frame-to-photon jitter for video should fall; step 0 says by how much.
- **What it costs:** asked halves run in the frame, so a heavy one is the frame's cost. The check and the budget keep
  that to microseconds, and say so when it is not.

## Open questions

1. ~~**Several windows on one feed.**~~ *Answered by step 4's shape:* a feed is device-free, so every device that
   draws it keeps its own texture and uploads the slot shown. Which slot is shown is still the feed's, one for every
   node naming it; a second view showing another frame of the same movie is a second feed.
2. **The timebase.** Sound's played-sample counter as a read-only monotonic value the asked half reads; who corrects
   it for the audio device's latency is the codec's to say.
3. **What `Drawn` may set.** Picture choice, slot, offset, scale, alpha and paint cover every site above. Anything
   more (a `Picture` parameter, a shadelet's shared value) is added when a witness needs it, not ahead. The
   Inspector's live timeline needed an offset, then (2026-10-30, approved by the author) a **stretch**: its zoom
   glides, and a uniform scale was not it (a lane must not grow taller as it zooms), so `Drawn.stretch(node, factor,
   originX)` stretches the node's own picture along x through `Picture.stretchX`, positions and box widths only, so a
   picture says what stretches by what it is made of (a fill for a span of time, a line for a pixel-wide tick). A
   true non-uniform scale of a node and its subtree would need the canvas to scale a primitive's frame along one axis,
   which it cannot yet. *2026-10-31:* Rasterware's picture, looked at closely, needed the uniform **scale** B already named:
   `Drawn.scale(node, factor)` draws a node and its subtree larger about its box's centre, as the told
   `Node.scale` does and multiplied with it, so a zoom about any point is a scale and an offset, and nothing is laid
   out again. A turn is the next one owed (Rasterware's R), and a mirror after it, which is a non-uniform scale.
4. **The budget.** 50 µs per asked half is a guess; step 0 measures the codec's pick inside its loop today.
5. **Order within emit.** Asked halves before `PaintMotion`'s own, or the framework's motion parts are just parts in
   tree order. Leaning tree order, so there is no special case.
6. **Re-emit per video frame** (E), decided by step 0.

## Order of work

Each step lands on its own and leaves the suite green. **Steps 2 and 3 come first, with the Inspector as their
application** (ruled 2026-10-30, below): it needs no feed, so it does not wait for steps 0, 4 or 5.

0. **Measure today.** The codec's demo player on a 60 s clip at 24, 30 and 60 fps on a 144 Hz display: intervals
   between shown frames, duplicated and dropped frames, the offset from sound, and the cost of an emit. The number to
   beat, repeated at step 5. *Measured 2026-11-21 on the player as step 5 left it (no "before" exists): Step 0,
   measured, below. The offset from sound is still not measured.*
1. ~~**Argue it in vexelray-framework's `threading.md`.**~~ **Done 2026-10-29:** T7.1 restated with one exception;
   T7.6 states the told and asked halves, with T7.4 and the drawing exception folded into it; T7.3 names the feed;
   the reasons are in vexelray-framework's `architecture.md`, *the message model*.
2. ~~**The contract in vexelray-gui's host, with the framework as its first user.**~~ **Done 2026-10-30.**
   `dev.vexelray.gui.core.Frame` (the present time and reduced motion; scale waits for a witness), `Drawn` (an
   offset, which is all the Inspector needs), and `spi.Asked`, registered by the host with `Seams.ask`. Every frame
   the tree runs, its motion stage asks `LayoutMotion.draw(frame)`, then each registered part, then walks the
   displacement; `PaintMotion.draw(frame)` is asked before emit. Each answers when it is next due, `Frame.NEVER` at
   rest, replacing `moving()` and `active()`; one due now wakes the loop, one due later bounds `GuiApp`'s park
   (`Gui.nanosUntilDue`), and capture steps the clock while anything is due. `Fades` and `Transitions` keep a start
   time instead of a ramp on the timeline, and set themselves for the frame's present time when asked. Held by their
   existing tests, which now ask a frame after each tick, and by `AskedTest`. Three things decided in the building:
   - **The present time is the tree's clock** (`spi.Clock.nanos`, `KronoGui`'s logical time), sampled once per frame,
     not yet the presenter's prediction (tree-thread.md B), which replaces it when it exists. One clock for told and
     asked means a change starts on the frame that first shows it, and a test or a capture steps both together.
     *Added the same day, ruled by the author:* `Frame.monoNanos`, the same moment on `System.nanoTime()`'s clock
     (`spi.Clock.monoNanos`), for a part that lines up with another process's stamps; the Inspector's live timeline
     needed it, since the tree clock is logical and shares nothing outside the process. Due times stay on the tree clock.
   - **The layout half is asked in the motion stage, not at emit** (E): a displacement or an offset is hit-tested
     where it is drawn ("the one rect", `LayoutMotion`), so it has to be in place before publish. Paint is asked
     before emit, as E says. Both are once per frame, for the same present time.
   - **An offset stays set until the part sets it again**, and while any part is registered the displacement walk
     runs on every frame the tree runs, to put offsets back after a layout. A frame runs only when woken, so a still
     window still costs nothing.
   Not done here: the budget that freezes a slow asked half (it belongs with the processor's timing, step 3).
3. ~~**The processor's check and `@Draw` on a part, in vexelray-framework.**~~ **Done 2026-10-30.** A `@View` declares
   `@Draw public static long draw(S state, Frame frame, Drawn out)`; the processor checks the shape (`Declarations.draw`),
   and the generated wiring registers it with `Views.draw`, which is `Seams.ask` on the view's tree, as
   `(frame, out) -> View.draw(view.state, frame, out)`. The step check reads its body, and helpers it reaches, with a
   step's refusals and the frame's besides: `new`, an array, a string that is not a constant, a varargs call, a logger,
   `Thread`, anything of `sibarum.atchung`, and any call on a `Node`. Held by `DrawCheckTest` and
   `VexelProcessorTest.aViewsDrawIsAskedWithTheStateItsFieldHoldsOnEachFrame`. Decided in the building:
   - **The view's state is one field** (ruled 2026-10-30, over views on a ledger): a deeply immutable value its
     `@Subscribe` methods replace and never change in place, held in exactly one instance field of its type, which the
     wiring reads on every frame. So a state replaced in a frame's widget tick is drawn in that frame. A view's told
     half as declared steps stays with `@View`'s checks in phase 4.
   - **The annotation is `@Draw`, not `@Drawn`**: a draw takes a `Drawn`, and an annotation of the same simple name
     would collide with it in every file that declares one.
   - **A `Node` in the state is a handle**, accepted by the state's immutability check (`Shareable.drawnState`) and only
     there; calling anything on one in the asked half is refused, so all the half can do with it is name it to the
     `Drawn`.
   Not done: the budget that freezes a slow asked half. The host has nothing to report one through yet, and its number
   is step 0's (open question 4).
4. ~~**Stamps on `StreamTexture`** (vexelray-vulkan), feeds requested by message, landing a frame ahead.~~ **Done
   2026-10-31, in a different shape, with Rasterware's still pictures as its first application.** `dev.vexelray.gui.core.Feed`
   is the ring, and it holds no texture: `Feed.of(width, height, slots, picture)` can be made anywhere, a job included,
   and its slots are heap memory the producer writes (`take`, `level`, `handOver(slot, stamp)`, `drop`; `write` and
   `Feed.still` for a picture in hand). A node shows it with `Node.image(Feed)`. Each device's `DeviceImages` uploads
   the slot shown when it changes (a still into one `AtlasTexture`, once; a feed of several slots into a two-slot
   `StreamTexture`), the copy queued before the frame that draws it; a hand-over wakes the window through
   `GuiApp.post`; `close` hands the texture to `GuiApp`'s retiring once no frame in flight samples it. An asked half
   chooses with `Drawn.show(feed, slot)`, finding the slot with `due(stamp)`; with no choice the newest is shown, so a
   still needs no asked half. A slot comes free when a newer one is shown in its place. The processor accepts a
   `Feed` as a handle in a payload and in a view's drawn state (`Shareable.FEED`), so a job answers with the feed it
   wrote. Held by `FeedTest` and the processor's `aFeedMayCrossInAPayloadThoughItIsMutable` and
   `aViewsDrawnStateMayHoldAFeed`, and driven in Rasterware (`Spike/Pix`, `v0.2`): a folder stepped through, every picture a
   feed a job decoded into. Decided in the building:
   - **Device-free, not requested by message.** A request and an answer would have cost a round trip per picture, and
     the size is known only to the producer, after it decodes: a feed requested ahead would have had to be sized for the
     largest picture, or the picture decoded twice. Device-free also means a producer may start before any window,
     a headless capture draws a feed as a window does, and open question 1 answers itself. **What it costs:** a slot
     lives in the heap and is copied to the GPU's staging on the GUI thread when shown, where a `StreamTexture` slot
     was written in place. For a still that is the copy `GuiApp.picture` made anyway; for video it is a copy per frame,
     which step 0's numbers weigh.
   - **No engine change.** `StreamTexture` stays as it was (it refuses fewer than two slots, so a still is an
     `AtlasTexture`), and the stamps live on the feed, so the engine needed no `v0.2` branch.
   - **A choice stays chosen** until the next, as everything a `Drawn` sets does, so a feed drawn by two runs or two
     devices in one frame shows the same slot.
   - Not done: freeing slots on a seek back (a producer that refills with earlier stamps must `drop` what it holds,
     or the newer slots wait); that is step 5's, with the codec.
5. ~~**The codec on it.**~~ The video and animated-image widgets as parts; `Playback`'s loop deleted. Measure against
   step 0. **Begun 2026-11-10, with Rasterware's animated pictures as its first application.** Built so far:
   - **The feed keeps the producer's time** (open question 2, answered): `Feed.time(monoNanos, stamp, running)` says
     what the feed's time is at a moment on the machine's clock and whether it runs on from there, and an asked half
     asks `feed.due(frame)` for the slot due and `feed.next(frame)` for when the next one is, on the tree's clock. So the
     part's drawn state is the feed and nothing else, a pause is a time that stops, and a video that follows its sound
     re-times the feed from the sound as it goes: the GUI thread never reads a mutable clock. Before a time is said the
     newest slot is due, so a still and a picture not yet playing need nothing. A wake on each, so the change is drawn.
   - **Seeking back** (step 4's leftover): `Feed.stale(stamp)` makes every slot stamped below it never due again;
     `select` frees them on the GUI thread, all but the one on screen, which stays until a newer one is due. A producer
     keeps its stamps increasing for the feed's life, round a loop and across a seek, so stale is a floor.
   - **`Player`** (vexelray-codec-image, `codec.image.gui`): the producer. It owns the `Playable` (a `Movie`, or a
     video's `Footage`) and one thread that writes frames ahead into a feed of three slots, stamps them, and says the
     feed's time; play, pause, hold, seek, step, loop and volume from any thread, none waiting on the decoder or on a
     copy (the copy into a slot is outside its lock). No krono, no `POLL_MS` on the GUI side, no `StreamTexture`. A late
     frame of an animation holds the time until it is made; a video's is dropped for the one due. It starts from a feed
     `Player.feed` made where the first frame was decoded (a job), the first frame handed over at stamp 0, so the
     picture is shown before anything plays and no node is swapped when it starts. Held by `PlayerTest` (a stepped clock
     and frames by hand, and a real `Movie` of each animated sample) and `FeedTest`; driven in Rasterware, where an
     animated GIF plays at its own pace, looping, its frames chosen by `View.draw`.
   - **Decided in the building:** the producer's thread waits on a slot coming free by sleeping until the next stamp it
     handed over is due, which is when the renderer frees the one before; it is told nothing by the feed. After a seek,
     whose stale slots come free at the window's next frame, it looks again every 4 ms until they have. A
     notification from `select` would remove both; not needed yet.
   **Done 2026-11-10**, the rest of it:
   - **A widget's asked half goes through `Seams.ask`**, the widget library's seam as well as the host's, as its input
     handlers do (ruled by the author; `Asked`, `Seams.ask` and threading.md T7.6 say so). No new door: `spi` was
     already the widget library's, and no `@View` may import it. A widget's asked half is library code, held by the
     library's tests; the processor checks an application's `@Draw` only. [seams.md](../reference/seams.md) is the map.
   - **`ImageView` and `VideoView` are on `Player`**, each registering one asked half when it is made. `ImageView` shows
     a picture that plays on a node of its own over the poster, which its asked half hides once a frame is due;
     `VideoView` plays a `Clip` handed in (pictures only) or a `VideoFile` (with its sound). **`Playback` is deleted**,
     with its krono loop, `POLL_MS`, locks and `StreamTexture`; nothing in the codec paces a picture any more.
   - **The clock topic (C) is not built, and is struck** (ruled by the author): the seek bar's place is drawn by the
     asked half from the feed's time (`Player.positionOf`, exact because every pass, a seek's included, starts on a
     whole number of passes), and an end is the player's to notice. A part that must act on an end hears it as a
     `Timer` message, as C already allowed; none has needed to yet, since Rasterware loops.
   - **A video crosses the bus as values**: `Videos.probe` opens, measures and closes a file and answers a `Probed`
     with a `VideoFile` (its stamp, size, length, rate, sound), which a player opens again on its own thread. An open
     `Clip` never could cross.
   - **Witnesses**: Rasterware plays animated GIF, WebP and APNG and videos with their sound, Space to pause and a seek
     track clicked to seek, its `View.draw` choosing the frame and placing the playhead; the codec's video-player demo
     is a 0.2 application again (a `@Job` probes, a `@View` plays), and its meter is step 0's instrument.
   - **Step 0's numbers, taken after rather than before** (the author chose to skip it first; 0.1's player is deleted
     now, so there is no "before" to measure). The demo playing 10 s AV1 clips at 960 x 540, distinct frames reaching
     the screen per second, seconds 2 to 8, twelve runs: 24 fps 23.0 to 25.0; 30 fps 29.9 to 31.0; 60 fps 58.9 to 60.9.
     One run of the 30 fps clip froze for about 2 s mid-clip (13, 0, 21 fps) and did not repeat in eleven runs after;
     its cause was not found, and the demo's log said nothing. Not measured: the offset from sound, and an emit's cost.
   - **Decided in the building:** a feed's node is drawn at nothing until its first frame is due (an empty feed draws
     a white placeholder), and a node drawn at nothing may never be drawn, so never hear the hand-over that would
     wake it; so while a first frame is coming an asked half looks again a frame on (16 ms). A feed that woke its part
     on its first hand-over without being drawn would remove that. And `Node.image(Feed)` takes no region, so a
     picture that plays is not mirrored by `ImageView`'s pose, where 0.1's stream was.
   Left: `ImageView`'s own slide and its packed-sheet animation are still krono's (the fades row below, not a player's);
   vex-suite-common's `PictureViewer` is not ported (its view package does not compile on 0.2 for other reasons
   already); the budget that freezes a slow asked half.
6. **A third witness, not a player:** the fluid simulator's field through a feed, its producer on a declared lane,
   so the contract is shown to be general rather than shaped round video. **Taken up 2026-11-12 by
   [device-feed.md](device-feed.md)**, widened: the simulations' pictures are made on the GPU and video's should be, so
   both need a feed whose slots are on the device, and the simulations a technique to draw from one.

## Step 0, measured (2026-11-21)

Numbers, not a verdict. Taken on the player as step 5 left it, since 0.1's is deleted.

**Where.** The development machine (Windows 11, a 144 Hz display), `vexelray-codec`'s video-player demo copied into the
session's scratchpad and built there against `~/.m2` (vexelray-gui installed from `04e1b372`; the codec's jars in `~/.m2`
were installed 2026-11-20, after the uncommitted change to `Player.java` in the codec's checkout, so they may carry it:
the codec's checkout was only read). A background run, driven by ottermate, 1280 x 760, sound to nowhere
(`-Dvexelray.sound=nowhere`), the probe at `-Dprobe=all -Dprobe.format=csv`. The framework shell's ceiling is 60 Hz
(`VexelApplication`, `maxFrameRateToDisplay`), so the 144 Hz display does not enter into it. Three 60 s clips made with
the ffmpeg in `ffmpeg-wrapper-windows/native` (`testsrc2`, 1920 x 1080, SVT-AV1 preset 10, CRF 35, a keyframe every
2 s, a beeping 440 Hz tone in Opus) at 24, 30 and 60 fps, each played twice, seconds 5 to 55 read.

**Method.** Scripts in the scratchpad (`fc/`), not kept in the repo: `measure.sh <fps> <run>` launches the demo on a
clip, waits for `playing`, marks the probe at 0:05 and 0:55 and reads `@player.stats` every 5 s; `video.awk` takes the
main thread's rows between the marks: each `present frame` (a drawn frame) and the intervals between them, each `emit
canvas`, each pass (`frame`), its park, and `draw held for the ceiling`. The probe's `wake` rows say who woke the loop.

**What the window did** (seconds 5 to 55; µs unless named):

| Clip | Run | Presents a second | Interval p50 | p95 | Max | Over 1.5 periods | Under half a period | Emit p50 | p95 | Draw p50 | Passes a second |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 24 fps | 1 | 46.0 | 17,777 | 34,417 | 46,739 | 0 | 1,472 | 186 | 278 | 1,110 | 338 |
| 24 fps | 2 | 46.0 | 17,760 | 34,694 | 45,777 | 0 | 1,465 | 186 | 306 | 1,130 | 366 |
| 30 fps | 1 | 49.6 | 17,767 | 32,856 | 43,842 | 0 | 380 | 178 | 271 | 1,090 | 464 |
| 30 fps | 2 | 49.1 | 17,910 | 33,200 | 38,930 | 0 | 376 | 188 | 282 | 1,130 | 465 |
| 60 fps | 1 | 57.8 | 17,170 | 18,609 | 30,021 | 3 | 0 | 183 | 259 | 1,160 | 909 |
| 60 fps | 2 | 57.8 | 17,219 | 18,704 | 27,451 | 2 | 0 | 205 | 285 | 1,270 | 931 |

*Draw* is the presenter's `present frame`, emit included. The meter (`VideoView.framesShown` over each 1 s beat) read
24.0 to 28.9 (24 fps), 29.0 to 33.9 (30 fps) and 63.9 to 79.9 (60 fps).

**What that says, against the plan's list.**

- **Intervals between shown frames.** At 24 and 30 fps no interval reached 1.5 periods: nothing was held over a
  frame. At 60 fps the window presented 57.8 frames a second against 60 due, intervals a median of 17.2 ms, three
  and two over 25 ms in the two runs: on a 60 Hz ceiling held from frame start to frame start, a 60 fps clip loses
  about 2 frames a second (3,004 and 3,003 due over the 50 s, 2,894 and 2,892 presented).
- **Duplicated frames.** At 24 and 30 fps the window presents about 46 and 49 times a second, 22 and 19 more than the
  clip has frames, at intervals of about one ceiling (median 17.8 ms). The player's thread posts a wake about twice per
  frame (2,248 in 50 s at 24 fps, 2,636 at 30), against `frame requested` wakes at the clip's rate (1,224 and 1,461),
  so a present for a slot landing as well as for a slot due is the likely reading; no row says which slot a present
  showed, so the repeats are counted, not confirmed.
- **Dropped frames.** None at 24 and 30 fps (no long intervals); about 2 a second at 60 fps, as above.
- **The meter is not frames reaching the screen.** `VideoView.draw` counts a stamp change each time it is asked, and
  it is asked on every pass the tree runs (step 2), held ones included, so at 60 fps it read 63.9 to 79.9 while 57.8
  frames a second were presented. Step 5's 58.9 to 60.9 at 60 fps came from the same meter.
- **The cost of an emit.** 180 to 205 µs at the median and under 310 µs at p95, for a window of one video plate, a
  title bar and a line of text; the whole draw 1.1 to 1.3 ms. That is what a re-emit per video frame costs here (E,
  open question 6); whether it is worth resolving a slot at record instead is the author's to decide.
- **The asked half's budget** (open question 4) was not timed on its own: no row spans it. It runs inside `tree update`,
  which was 15 to 75 µs a pass in the rows read, so a half's cost is under that.
- **The offset from sound: not measured.** The runs played to nowhere, so that nobody at the desk heard them, and
  nothing reads what the speaker played against what was shown: `Player.heard` is there for a meter, but neither the
  demo nor any probe row reads it. Measuring it needs a readout or a row of `heard` beside the shown stamp, and a run
  with a real audio device.

**Seen on the way.** While a draw is held for the ceiling and the player's part is due, the loop does not park: it
spins on `loop.park 0ms`. In seconds 5 to 55, 13,922 (24 fps), 19,887 (30 fps) and 40,599 (60 fps) passes parked
zero in the first runs (41,609 at 60 fps in the second), against 9,148 to 17,268 `draw held for the ceiling`, so the
main thread ran 338 to 931 passes a second and was busy 7.6 to 13.8 s of the 50 (probe on). A park until the
ceiling's slot would remove most of them. Recorded, not changed.

## Decided

- 2026-10-29: the codec's views and vex-suite-common's `suite.view` are widget libraries.
- 2026-10-29: drawing, presentation and pacing are one contract, not three exceptions (this document).
- 2026-10-30, by the author: what moves in the Inspector (ROADMAP phase 7½) goes onto this contract, with nothing
  told-only in the meantime. It is the contract's first application and its first witness that is not a video, and
  it needs steps 2 and 3 only. The same day the Inspector dropped its clockwork for plain panels, so what moves is
  its live timeline's scroll: told builds the marks, asked sets the offset for the present time.
  `vexelray-inspector/docs/design.md` §8, §9.1 and §9.4.
- 2026-10-31, by the author: build the feed (step 4) now, with Rasterware's still viewer as its first application, ahead
  of step 0, which only video needs. Built device-free in vexelray-gui (step 4 says why).
