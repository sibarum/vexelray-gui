# The device feed: pictures made on the GPU, shown without a copy

Status: **Proposed 2026-11-12.** Step 0 measured; step 1 argued; every open question but 6 settled (B revised
2026-11-14; 5 decided and built 2026-11-23, decoding on the GPU in the decoder worker, Windows run, Linux written);
steps 2 and 3 built, and 4a to 4d. **Scoped 2026-11-15:** v0.2 ends at 4c; device-written slots (4d, built early on the author's word), the
simulations (5, 6) and decoding on the GPU (open question 5) come after it (Decided). It takes up [frame-contract.md](frame-contract.md)'s step 6 (the fluid
simulator through a feed) and widens it: no 0.2 application draws anything it made on the GPU yet, and two are waiting
on it. The ask first, then what the code does today, the design, how each guarantee is held, what moves onto it, the
questions it leaves open, and the order of work.

## The ask

The author's, 2026-11-12: the simulations (`vexelray-sim-physics`) are ported to 0.2 next, and Rasterware's video
needs the same thing they do. Both make a picture's material off the GUI thread, on the GPU or bound for it, and want
it shown without a round trip through the heap.

- **The simulations.** A step is computed on the window's own device, kept by a GPU copy into one of three slots, and
  drawn by the application's ray march from the slot it is in. Nothing is read back. Under 0.2 the code that does it
  does not compile: the drawing is a `@MainThread` part on `@BeforeFrame` holding the `GuiApp`, and the physics lane
  shares mutable state with it (`ShownRing`, the `Dilated` clock, `PhysicsNews`).
- **Video.** FFmpeg decodes on the CPU into RGBA8, the player writes it into a `Feed`'s heap slot, and `DeviceImages`
  copies the slot through staging on the GUI thread when it is shown: about 250 MB a second at 1080p and 30 fps
  (vexelray-codec's README), on the thread that must not be held.

## What happens today

- **The feed is device-free** (frame-contract.md step 4, decided in the building). Its slots are heap memory, the
  producer writes them on any thread, and each device that draws one uploads the slot it shows. That was right for
  its first users: a still is uploaded once, a GIF is small, a producer may start before any window, and a headless
  capture draws a feed as a window does. It is the copy step 4 named as the cost, and video pays it every frame.
- **A viewport exists, and an application cannot reach it.** `GuiApp.viewport(w, h)` makes a `SampledColorTarget` on
  the application's device, `Node.image(target)` shows it, and `renderInto` draws into it. All three are the main
  thread's, and T7.1 and T2.2 keep application code off it and away from the `GuiApp`. So 0.2 has no way for an
  application to put anything it renders in front of the user. vexelray-framework's TODO has the same gap from the other
  side (*one `Viewport3D` component*, with "decide which repo owns the contract" as its open question).
- **The engine's extension point is the technique** (vexelray's `techniques.md`): `realize`, then `record` every
  frame into a pass already begun, then `close`, all on one thread, making nothing in `record`. `SampledTechniqueHost`
  runs a list of them into a `SampledColorTarget` someone else made. A technique cannot yet declare the buffers it
  binds (`SdfRaymarchTechnique` builds its pipeline with no descriptor layouts), which is why the simulations' views and
  `vexelray-designer`'s `Viewport` drop below the seam and call `renderInto` themselves.
- **The simulations already have a feed of their own, in the wrong place.** `ShownRing` (vexelray-sim-core) is a ring
  of three slots with a front, a ready and a free; `KeptSlots` copies a step into a slot on the GPU and signals a
  timeline value; the view waits for that value inside the GPU, which the step reached before it was published, so the
  frame never waits on the physics. It is a feed with device slots and a timeline for a stamp, held together by a lock
  and a rule that `renderInto` returns only once its draw has finished. That rule is a main-thread fence wait per frame.

## The design

### A. A feed whose slots are on the device

**`Feed`'s contract, kept whole, with the slots on the window's device instead of in the heap.** One producer, one
consumer, fixed slots, `take` answering `-1` when none is free, `handOver(slot, stamp)`, the producer's time and
`due(frame)`, `stale`, `close` from any thread. An asked half chooses with `Drawn.show` as it does now and cannot tell
the two apart. The device-free feed stays for everything it is right for: stills, pictures decoded on the CPU anyway,
and anything made before there is a device.

What changes is what a slot is and how it lands:

- **A slot is device memory**: an image (RGBA8, or a picture's planes, B) or a buffer (a simulation's step, C). Made
  with the feed, on the device, all slots alike, and freed with it.
- **The producer writes it one of two ways** (revised 2026-11-14). *Staged*: a producer on the CPU writes the slot's
  mapped staging on its own thread, and the frame that first shows the slot lands it on the GPU (B). *Device-written*:
  a producer on the GPU writes the slot on a queue of its own (D), as a simulation records the copy `KeptSlots` makes
  now. Either way the GUI thread copies no byte for it.
- **A device-written hand-over carries a timeline value** as well as the stamp: the value the producer's submission
  signals when the slot's writes are done. The producer hands over at submission, not at completion, so it never waits
  on its own GPU work. *As built (4d):* the timeline is the feed's, and so is the value: the producer asks
  `signal(slot)` just before submitting, signals `timeline()` at it, and hands over with `handOver(slot, stamp)` as any
  producer does.
- **Landed means the value is reached.** The renderer reads the timeline's counter, which does not wait, and an asked
  half may choose only a landed slot; `due` answers among those. A slot that is not landed is a frame not shown yet,
  exactly as a frame the producer is late with is now. The draw also waits for the value inside the GPU, which then
  costs nothing and makes the producer's writes visible to it.
- **A slot comes free when the frame that last sampled it has finished on the GPU**, known from a `QueueMark` taken
  behind that frame as `GuiApp`'s retiring already does, not when a call returns. That is what lets the draw stop
  waiting (E). A fence, not a timeline: a semaphore signal covers only its own batch, so an empty batch signalling a
  timeline after the frames would not be behind them, and a fence is. `take` reads the mark's status, which any thread
  may; the GUI thread alone destroys it.

**The device is the application's one device** ("one GPU bring-up serves every window"). A feed is made on it and
drawn by every window, and a headless capture draws on the same one. Several devices are an open question, not a
case to design for.

**A device feed is made from the device**, so it cannot be made before there is one, as a device-free feed can. The
framework provides a `Feeds` from `WINDOW`'s phase, as it provides the compute queue now: a job or a source that makes
pictures asks for it in its constructor, and no job runs before `ATTACH`, so the device is always there by the time
one does. A test or a headless capture makes one from its own device.

### B. Pictures: planes, landed by the frame that first shows them

*Revised 2026-11-14 (Decided, below); the first draft converted in the canvas shader and had video write on a transfer
queue of its own.*

For video the producer writes the frame as the decoder has it, **Y and CbCr planes** (at 4:2:0 a half of RGBA8's
bytes, a quarter of RGBA8 with mips), into the slot's **staging**: host-visible memory of the application's device,
mapped for the feed's life, written on the producer's thread with no queue and no call into Vulkan. That is the whole
of the producer's side, and it is a copy the decoder makes anyway.

The slot **lands** in the first frame that shows it: the renderer records, into that frame's command buffer and
before the canvas pass (where `GroupPasses` records SDG groups now), the copy from staging into the slot's plane
images, a small graphics pass that converts them into the slot's RGBA8 sRGB image (matrix, range and bit depth fixed
for the feed's life, so one pipeline per feed), and, for a picture, a blit chain for its mips (open question 7). The
canvas then samples an ordinary picture: its shader learns nothing, and every node, filter and capture that draws an
image draws a video. The GUI thread records a handful of commands and copies no byte; the GPU's share is well under a
millisecond at 2160p.

So a picture made on the CPU needs **no queue of its own, no timeline and no ownership transfer**: the frame's own
queue orders the landing before the draw. That is A's *staged* hand-over. A's *device-written* hand-over, a timeline
value and a queue of the producer's, is for what is made on the GPU (C), and both are one `Feed` contract to the asked
half. A node shows either with `Node.image(feed)`, as now; no application code draws it.

This needs **ffmpeg-wrapper to hand out planes**, which it does not: every frame leaves it as straight RGBA8, already
converted ("the caller never learns a codec"). A planes output beside the RGBA one keeps that promise for everyone who
wants RGBA and is the codec's own README's suggestion. Decoding on the GPU and handing its image over without a copy is
the step after (open question 5): the feed's shape does not change for it, only who writes the slot.

### C. Rendered pictures: a technique, run by the host, reading a slot

For a simulation the slot is not a picture but what a picture is made from, and the application's technique makes it.
**A technique view** is a node whose pixels a technique records:

- **The host owns the target and its resize.** It makes the `SampledColorTarget` at the node's laid-out size, on the
  device, makes a new one when the box changes by more than a threshold (the designer's 1.35x), and retires the old one
  after the frames that sample it. The node is a `Node.image` of the host's target, so it rounds, clips and fades like
  any other.
- **The technique is declared, not called.** An application or a library names a technique for the node; the host
  `realize`s it against the target, calls `record` once per frame the node is drawn, and `close`s it. Its thread
  contract is the engine's (`techniques.md` §5): one thread, makes nothing in `record`, never blocks. Where the frame
  contract's asked half chooses, the technique draws.
- **What it reads is declared.** The technique names its bindings, and the feed is one: the host binds the slot the
  view's asked half chose. This is the seam growth vexelray-framework's TODO asked for, a technique declaring the
  buffers it binds, and it belongs in vexelray's `RenderTechnique` (open question 1).
- **Per-frame numbers come from the asked half.** The camera, the blend between two steps, a squash: numbers the
  view's `@Draw` sets through `Drawn` for the technique, which reads them in `record`. The technique holds no clock and
  hears no message. The simulations' blend needs the slot due and the one before it, so `Drawn` can name two slots of
  a feed and a weight (open question 4).

### D. Who may write: a lent queue

*Ruled 2026-11-14, below.* A producer on the device needs a queue on it, and 0.2 gives application code no `GuiApp`
to take one from. **The framework lends one as a declared service**: a part asks for a `DeviceQueue` (compute, or transfer) in its constructor,
the wiring hands it one when the device exists, and takes it back at shutdown, before the device goes. It is what
vexelray-sim-core's `AppCompute.lend(GuiApp)` does by hand today, made a declaration. A part that takes one is built
after the device, so a recipe that holds one is in `WINDOW`'s phase or later, as anything on the device is.

The queue carries the device, so the producer makes its feed on it; a `Feed` on a device is still a handle and crosses
in a payload as a feed does now (`Shareable.FEED`).

The simulations' physics becomes a **`@Source`** that takes a `DeviceQueue`: a run per `Start`, stepping for as long as
it runs, keeping steps into its feed and sending its readings through declared senders; a newer `Start` stops it and
begins again, which is the demos' rule already ("only the newest start is worth making"). Video's producer, the
codec's `Player` thread, takes no queue: it writes staging (B).

What exists already: `Shell.computeQueue()`, a root from `WINDOW` that the processor lets one component take,
backed by `GuiApp.lendComputeQueue()`, with `DrawingQueue` where the device has no compute-only family. `DeviceQueue` is
that, grown: given back in the shutdown order (T6.6), and one queue per part that asks, the device made with as many as
the wiring declares, since a queue is one thread's.

### E. Where it runs, and what nothing waits for

- **Producers**: their own threads, their own queues. They wait for nothing on the GUI side: a full ring is `-1`.
- **The GUI thread** reads timeline counters, runs asked halves, and records techniques into the frame's command
  buffer, before the canvas pass that samples their targets, as `GroupPasses` records SDG groups now. **It waits for no
  fence.** Today's `renderInto` submits and waits per call; a technique view does not use it.
- **The GPU** waits, inside the frame's submission, for the timeline values of the slots it reads: already reached,
  so free.

## How each guarantee is held

| Guarantee | Held by |
| --- | --- |
| An asked half chooses only a landed slot | `due` and `newest` answer among landed slots; a device feed test with a timeline held back |
| A slot is never written while a frame may read it | it comes free on the reading frame's fence; a test that holds a frame in flight and asks `take` |
| No application code runs on the GUI thread, a technique's `record` aside | the processor: a technique is declared and never called; `record` is the engine's contract, held by the technique's own tests (open question 2, ruled) |
| The GUI thread waits for no fence | the host records into the frame; an architecture test that the technique host calls no `renderInto` and no fence wait |
| The device feed is the only new shared memory | T7.3's allowlist names it beside the feed |
| A lent queue does not outlive the device | the wiring takes it back in the shutdown order before the device is closed; a test of the order |

## What moves onto it

| Today | Then |
| --- | --- |
| `ShownRing` and `KeptSlots` (vexelray-sim-core) | a device feed of buffers; `KeptSlots`' copy is the producer's write. `ShownRing` is deleted |
| `AppCompute.lend(GuiApp)` | a `DeviceQueue` asked for in a constructor |
| the simulations' `Session` (`@MainThread`, `@BeforeFrame`) | a `@View` whose `@Draw` chooses the step and sets the blend and camera; the panel's diffing becomes messages from the controls |
| `RigidView`, `FluidView3` (call `renderInto`) | techniques, declaring the slot they bind |
| the simulations' physics lane | a `@Source` with a `DeviceQueue` |
| the codec's `Player` writing RGBA8 into heap slots | writing planes into a device feed's staging, on its own thread |
| `DeviceImages` uploading a playing feed's slot on the GUI thread | nothing: the slot is already there |
| `vexelray-designer`'s `Viewport` | a technique view, when the designer moves to 0.2 |

## Open questions

1. ~~**Where a technique's bindings are declared.**~~ **Ruled 2026-11-13: `RenderTechnique` grows**, so a technique
   says what it binds, and the four built-in techniques declare nothing. Over a host-side wrapper that binds and then
   calls `record`, which would have kept the SPI and put the knowledge of what a technique reads outside it. It
   changes the SPI every technique implements, so the work is before the freeze (vexelray-framework's TODO, *one
   `Viewport3D` component*, moves to Blocks v1 by its own rule).
2. ~~**Is a technique checked?**~~ **Ruled 2026-11-13: a technique is library code**, as a widget's asked half is. It
   is the engine's contract, not the frame contract's, and is held to `techniques.md` by its own tests, an
   application's own technique included. The processor checks only that a technique is declared and never called
   directly; it does not read `record`'s body, which is Vulkan calls through Panama the step check could not read
   usefully.
3. ~~**Queue family ownership.**~~ **Settled 2026-11-14: concurrent sharing**, for a device-written slot only (a staged
   one never leaves the frame's queue, B). An ownership transfer would make the frame record an acquire once per
   hand-over per device, matched to the producer's release, which is state shared across the two threads for a gain
   that is image compression on some GPUs, and a slot of a simulation is a buffer, which has none. Revisited if a
   witness measures a cost; the exclusive form is the same feed with a barrier added.
4. ~~**Two slots and a weight.**~~ **Settled 2026-11-14: `Drawn` names them**, `Drawn.blend(feed, from, to, weight)`
   beside `show`, and the feed holds both as shown, so a blending feed needs four slots. The asked half already knows
   both stamps and the frame's time, so the weight is its to compute; a technique that found the previous slot itself
   would need the feed's history and a clock, which is what a technique must not hold. Built with step 5, its first
   user, but named now because it is `Drawn`'s API and `Drawn` freezes at v1.
5. ~~**Decoding on the GPU.**~~ **Decided 2026-11-23 and built for Windows and Linux** (Linux written, not run):
   Vulkan Video's fixed-function decoders, through FFmpeg 8.1.3's Vulkan hwaccels, for H.264, HEVC, AV1 and VP9, in
   the decoder worker, each frame the decoder's own image handed over by reference with no copy on the CPU or the GPU.
   *First drafted (2026-11-15):* Vulkan Video, or FFmpeg's hardware decoders handing over an image that is then copied on
   the device; wanted after v0.2, Windows, Linux and macOS alike or none, and the CPU whenever the GPU path fails.
   - **Where it runs: still in the worker**, for crash containment. The worker opens a Vulkan device of its own on the
     application's GPU, which the application names in the playback's open message by its device and driver UUIDs
     (`Feed.deviceUuids`), and offers only where its device can import (`Feed.importsImages`) and lend memory too.
   - **No copy.** The decoder's pictures are made exportable (ffmpeg-wrapper's `vulkan-decode-export.patch`); the
     application imports each image once (`Feed.importImage`: the same creation parameters on the same GPU, its memory
     and timeline semaphore as handles taken out of the worker: `VK_KHR_external_memory_win32` / opaque fd), and each
     frame is handed over as the image's key and the value its decode signals (`Feed.handOver(slot, stamp, token, key,
     value)`). This is A's device-written hand-over for images: the slot is landed once the host has seen the value
     reached (`Feed.poll`), and the frame that lands it waits for the value inside the GPU as well (`FrameWaits`). The
     conversion to RGB and the mips stay in B's landing pass, which samples the image's two planes where they are.
   - **Every picture in `VK_IMAGE_LAYOUT_GENERAL`.** NVIDIA's decoder writes its output into its DPB (decode and output
     coincide, its only mode), so a frame handed out is a reference picture the decoder goes on reading. Its layout
     cannot be changed under the decoder by a process that does not share FFmpeg's state, so the worker's device keeps
     every picture in `GENERAL` (`VK_KHR_unified_image_layouts`, `unifiedImageLayoutsVideo`) and the application samples
     it there, changing nothing. A GPU without unified layouts for video decodes on the CPU.
   - **Every number from the worker checked** before anything is made (`FeedSlots.importImage`): format (NV12 or P010),
     size against the feed's, usage and creation flags, queue families (the family that draws among them), memory size
     and type against this device's own requirements, codec operation, and the handles taken from the worker's own
     process. A refusal is answered, and the worker decodes on the CPU instead.
   - **The CPU whenever the GPU path fails, automatically and per video**: no GPU offered, no video queue, a codec or
     profile its decoder does not take, a failed open, an image refused, an error mid-stream. The CPU starts at once
     (opening on the GPU takes most of a second: Vulkan device creation), and the decoder moves to the GPU at its next
     frame once the GPU has decoded its first, so a refusal at the first frame never reaches the feed. Afterwards an
     error goes back to the CPU from the frame it was at. The application sees no error, the log says why once, and the
     asked half never learns which decoder ran: the feed is a lent feed that also lands images.
   - **"CPU only" is the application's call**, through the codec: `Player.gpuDecoding(false)`, read when a video is
     opened, so the next video follows a change and one playing goes on as it began.
   - **macOS, decided, not built**: VideoToolbox (H.264, HEVC, ProRes, VP9, MPEG-1/2/4, H.263, and AV1 on M3 and later),
     its frames' IOSurfaces sent to the application over a Mach port and imported with MoltenVK's
     `VK_EXT_metal_objects`, without a copy. Built when there is a macOS build.
   - **Rejected: a decoder process that presents its own window where the host says.** It would bypass the canvas, so
     no transform, fade, overlay or filter would touch the video; it would drift from the interface during a zoom or a
     resize; it cannot be embedded on Wayland, nor publicly on macOS; it would take input apart from tactroller; and
     ottermate's `shot` would read it blank. Posters and thumbnails need frames shared with the application anyway.
   - **Not in this step**: D3D11VA (Vulkan Video covers Windows), FFmpeg's compute-shader decoders (ProRes, FFV1, DPX),
     and 4:2:2 or 4:4:4 profiles, MPEG-2, MPEG-4 Part 2, VC-1, VP8 and Theora, which stay on the CPU.
6. **Several devices.** Not designed for. A feed is on the application's one device; a second device would need the
   feed to say which, and a copy between them.
7. ~~**A device feed's mips.**~~ **Settled 2026-11-14: the GPU makes them**, a blit chain recorded with the landing
   (B), on the frame's own queue, which can blit as a compute or transfer queue cannot. A picture drawn below its size
   needs them, and they cost the GPU a third of one copy. A feed made without `picture` has none. *The first draft:*
   Step 0 found the producer's mip chain, built on the CPU, is three quarters of a video
   frame's cost. Planes (B) carry no mips; a picture drawn well below its size needs them. Either the GPU makes them
   after the hand-over (a blit chain on the producer's queue, before the timeline value), or the feed says it has none
   and the canvas samples it as it is. Decided with B, by step 0's numbers repeated.
8. ~~**The budget that freezes a slow asked half**~~ (frame-contract.md) now has a second customer: a slow technique holds
   the frame the same way, and wants the same freeze and report. **Settled 2026-11-14: one budget, two measures.** A
   technique view over budget for a run of frames stops being recorded and shows its last target, reported once by
   name, as a frozen asked half shows its last drawing. Its cost is its GPU time, read from a timestamp pair around
   its `record` (`GpuTimer`) a frame late, since `record`'s own CPU time is microseconds whatever the GPU does. Built
   with the asked half's budget, which is still owed.

## Order of work

Each step lands on its own and leaves the suites green.

0. ~~**Measure today.**~~ **Done 2026-11-13**, below. Video: the codec's video-player demo at 1080p and 2160p, 30 and
   60 fps, with the GUI thread's time per upload and the process's CPU; its meter is frame-contract step 5's
   instrument. The simulations: their 0.1 numbers in vexelray-sim-rigid's `physics-timing.md` (frame time at the
   display's rate, `a step every N ms`, world speed), taken again so the port has a before.

   *How:* the laptop (RTX 5070 Ti Laptop, Core Ultra 7 255HX, one 1920 × 1200 display at 144 Hz), each application a
   background run driven by ottermate, with a JFR recording (`settings=profile`). A window of 20 s between two
   `mark`s, after warm-up; the probe's rows in it give the frames (`frame`, `frame.present` and the spans of a drawn
   frame), JFR's samples in it give the threads and `jdk.CPULoad`. Other sessions were building on the machine at the
   same time (machine load 6 to 42%), so a CPU figure is good to a few percent. The clips are synthetic, `testsrc2`
   encoded by SVT-AV1 (preset 10, 9 at 2160p; CRF 35; its default GOP of about 5.3 s), 40 s, no sound; the demo opens
   every clip at a side of 1920 (`Player.SIDE`), so a 2160p clip is decoded at 2160p and scaled down, and what is
   uploaded is 1920 × 1080 whatever the clip.

   | Clip | Shown | Process CPU | GUI thread, a drawn frame (median / p95) | Upload, GUI thread | Decoder thread |
   | --- | --- | --- | --- | --- | --- |
   | 1080p30 | 30.0 fps | 1.27 cores | 2.35 / 4.60 ms, 46 drawn a second | 1.3 ms a frame, 30% of its samples | about 9.6 ms a frame |
   | 2160p30 | 30.0 fps | 1.66 cores | 2.23 / 4.23 ms, 47 drawn a second | 1.1 ms a frame, 25% | about 9.7 ms a frame |
   | 1080p60 | **0.0 fps** | 1.39 cores | (nothing to draw) | none | decoding, never handing over |
   | 2160p60 | **0.0 fps** | 2.18 cores | (nothing to draw) | none | decoding, never handing over |

   What it says:
   - **The upload is what the plan said it is**: `StreamTexture.Slot.write` under `DeviceImages.fed`, on the GUI
     thread, about 1.2 ms for each 1080p frame with its mips, a quarter to a third of that thread's work while a video
     plays. B and A remove all of it.
   - **The bigger cost is the producer's, and it is mips.** Three quarters of the decoder thread's samples are
     `MipChain.half`, building each frame's mip chain on the CPU; FFmpeg's decode and conversion are about an eighth.
     About 10 ms a 1080p frame, so a 60 fps clip at this size has 6.7 ms left in each frame's 16.7 for everything else.
     B's planes would not take mips with them: a video drawn near its own size needs none, or the GPU can make them.
     The device feed has to say which (open question 7).
   - **60 fps at 1080p does not play.** `shown 0.0 fps` while the clock runs, at both sizes: the player hands over
     its first frame and none after. Read from the code, not proven: the decoder thread falls behind, and once the
     wanted frame is more than `Footage.RUN_SECONDS` (2 s) ahead it is sought; `Video.seek` is exact, so it decodes
     from the keyframe, up to 5.3 s of frames here, while the wanted frame moves on again, and it never lands. Step 5's
     60 fps clips were 960 × 540 and played. A codec bug in its own right (a seek that cannot catch up should give up
     on exactness), and a cost the device feed would hide but not fix.

   | Demo, on 0.1 | Scenario | Physics | Frames presented (gap p50 / p99 / max) | GUI thread, a frame (median) |
   | --- | --- | --- | --- | --- |
   | Rigid | 1000 spheres, 10 × 1 a step | step 7.47 ms (GPU 3.91), picture 3.84; world at 100%, a step every 17.4 ms | 57.1 a second (17.40 / 21.24 / 23.58 ms) | 5.76 ms, of which the draw (`before frame`, `renderInto` and its fence) 4.21 |
   | Fluid | 3D dam break, 40³, 41,600 particles | 58 steps a world step, 14.29 ms; world at 100%, a step every 17.3 ms | 57.1 a second (17.50 / 21.12 / 22.19 ms) | 5.54 ms: draw 1.47, the panel's layout 2.57 |

   What it says:
   - **The frame follows the steps, not the display.** Both demos present one frame per step, 57 a second, where
     `physics-timing.md` recorded 140 to 144 for the rigid demo in stage 4 and 5. The blend between steps (by
     `Dilated.phase`) is computed every frame and never seen between two steps. Not yet known whether that is the loop
     drawing only on change (frame-loop.md) since then, or a background run's cloaked window; it is noted in
     vexelray-sim-rigid's TODO. The port's E keeps the frame off the step either way, and is measured against this.
   - **The draw holds the GUI thread for its fence**: 4.2 ms of the rigid demo's 5.8 ms frame is `renderInto`, most of
     it waiting. E is the change that removes it.
1. ~~**Argue it in vexelray-framework's `threading.md`.**~~ **Done 2026-11-14.** T7.3 names the device feed; T7.6 says
   where a technique's `record` stands (open question 2); T6.6 is the lent queue as a declared service, and its place
   in the shutdown order. All three are owed until steps 2 and 4 build what they describe.
2. **Built 2026-11-14**, staged RGBA8: vexelray's `FeedSlots` (staging, slot images, `land` with mips by blit; GPU
   tests in `FeedSlotsTest`), vexelray-gui's `Feeds`, `Retirement` and `Feed`'s device mode (`DeviceFeedTest`), the
   landing in each frame's pre-pass (`DeviceImages.takeLandings`, before the SDG groups), and `Shell.feeds()` as a root
   from `WINDOW`. A device feed drawn on another device (the headless capture's own) is uploaded from its staging.
   *Not yet seen:* a device feed drawn in a running window; its first witness is step 3. *What it was:* **The device
   feed in vexelray-gui**, staged RGBA8 pictures first: a slot's staging mapped for the producer, landed
   by the frame that first shows it (copy and mips), freed behind a `QueueMark`, chosen by the asked half as now; made
   from `Feeds`. Its tests run on the GPU, after `FeedTest`'s pattern. The device-written hand-over (timeline values,
   buffers) comes with step 4, its first user.
3. **First half built 2026-11-14: RGBA through the device feed.** `VideoView` and `ImageView` make their feed from the
   tree's device (`Seams.feeds`, which `GuiApp` installs on every tree it shows; a tree no window has shown gets a
   device-free feed), four slots (`Player.DEVICE_SLOTS`). The `Player` copies a frame's level 0 into staging and tells
   its source no mips are wanted (`Playable.mips`), so `Footage` converts into level 0 and skips `OpaqueMips`.

   *Measured* on the video-player demo, the laptop of step 0, background runs driven by ottermate with JFR
   (`settings=profile`, the first 36 s: warm-up included), against the heap feed on the same build and clips. The
   clips are synthetic, a moving pattern encoded by the codec's own `Recorder` (SVT-AV1), 1920 × 1080, 40 s:

   | Clip | Feed | Shown | Process CPU | GUI thread samples (upload / landing) | Decoder thread (mips) | Player thread |
   | --- | --- | --- | --- | --- | --- | --- |
   | 1080p30 | heap | 30.0 fps | 1.24 cores | 221 (105 / 0) | 162 (133) | 106 |
   | 1080p30 | device | 30.0 fps | 1.09 cores | 133 (0 / 4) | 54 (0) | 26 |
   | 1080p60 | heap | 60.0 fps | 1.82 cores | 291 (164 / 0) | 264 (220) | 185 |
   | 1080p60 | device | 60.0 fps | 1.55 cores | 180 (0 / 10) | 136 (0) | 51 |
   | 1080p30 | device, planes | 30.0 fps | 1.05 cores | 190 (0 / 14) | 32 (0; no conversion) | 34 |
   | 1080p60 | device, planes | 59.9 fps | 1.50 cores | 176 (0 / 8) | 45 (0; no conversion) | 35 |

   The upload is gone from the GUI thread (its samples down about 40%), the mips from the decoder's, and three
   quarters of the player's copy. What is left on the decoder thread is swscale's conversion to RGBA (49 of 54
   samples at 30 fps, 126 of 136 at 60), which the second half moves to the GPU. Process CPU falls less, since
   FFmpeg's own decoding threads are native and dominate. *Seen:* 1080p frames drawn right, and below their size with
   the GPU's mips. *Not seen:* the 1080p Big Buck Bunny AVI on disk, which the demo reports as "a folder"
   (`Videos.open`'s `Files.isDirectory`, for a regular file with two hard links; noted in the codec's TODO).

   **Second half built 2026-11-14:** planes (the last two rows above; the decoder thread's samples are now its copy of the planes, `Footage.pack`, and the GUI thread's total moves with startup work inside the window, not with the landing). *Left:* a source scaled to fit (a 2160p clip opened at a side of 1920) is still converted by swscale into RGBA, since its planes are not the feed's size; making its feed at the coded size and letting the GPU's mips scale it is the next gain. Rasterware has not been run on it. What was planned: Per slot, staging holds the decoder's planes as `Video.planes()` gives them
   (`yuv420p`, `nv12`, `p010`, `yuv420p10le`; anything else falls back to the first half), copied into plane images
   (R8 or R16, and R8G8 or R16G16 for interleaved chroma); the landing then runs a render pass per slot whose
   attachment is the slot's level 0, a full-screen triangle sampling the planes (IR, as `HelloTechnique` writes its
   fragment), with the matrix, range and bit scale in push constants fixed for the feed, writing linear light into
   the sRGB image; then the blit chain as now. `Footage` keeps planes in its cache instead of RGBA (a quarter of the
   bytes with mips, three eighths without), the `Player` copies them, and the feed is made at the coded size, so a
   2160p source is scaled by the GPU's mips rather than swscale. A device feed drawn on another device converts on
   the CPU. *What it was:* **Video on it.** Planes from the codec's `Video.planes()` into staging, converted by the landing pass (B); the
   `Player` writing staging on its own thread; `DeviceImages` no longer uploading a playing feed. Rasterware and the
   codec's demo are the witnesses, measured against step 0.

   **Lent, built 2026-11-15: no CPU copy of a frame.** The second half still copied each frame twice on the CPU: the
   decoder thread packed the planes into a heap array (`Footage.pack`), and the `Player` copied that into staging. Now
   the feed lends the decoder its staging (`Feed.stageLent`, `Feed.lend`: chunks of host-visible memory, host-cached
   where the device has it, as a decoder reads its reference frames back), and ffmpeg-wrapper's shim decodes straight
   into it: its `get_buffer2` hands each frame a block of a chunk, laid out as the decoder wants. A frame kept is a
   reference to its block (`Kept`); the `Player` hands a slot over with a new reference as its token and where the
   planes are, at the decoder's own strides, and `FeedSlots.land` copies them from there into the plane images
   (`bufferRowLength`). The token comes back through `Feed.reclaim` once no frame can read the block, and the block
   is the decoder's again once nothing refers to it. The chunks are freed once the feed is closed and the producer has
   let go (`Feed.letGo`, from the decoder's thread after its close), so nothing is unmapped under a decoder still
   writing. A decoder that cannot decode into memory it is given, or one that asks while no block is free, decodes
   into its own, and a kept frame is copied into a block once, in C. dav1d's AV1 was one until ffmpeg-wrapper built
   its Windows FFmpeg from source with a patch that has dav1d's picture allocator ask `get_buffer2`
   (`native/patches/libdav1d-get-buffer.patch`); Linux's build script does the same
   on AlmaLinux 8 (glibc 2.28), written and not yet run. Rasterware makes a video's feed at
   its own size, so a 2160p source is not scaled by swscale and the GPU's mips do the shrinking. *Seen:* a 2160p and
   an AV1 1080p clip playing in Rasterware at their rate, with no frame copy in a profile, and the AV1 one with no
   copy in C either (`0 frames kept by a copy`); a 4:4:4 clip, which the GPU
   does not convert, on the RGBA fallback. *Not seen:* the shim built on Linux or macOS.

   **Shared, built 2026-11-21: the memory a producer writes can be another process's too** (Rasterware's FN-47, a
   decoder in a worker process of its own, so a native crash costs one file and not the application). On a device made
   with `VK_EXT_external_memory_host` (`GuiApp` enables it where `FeedSlots.importsHostMemory` holds: the driver has it,
   the system makes sections, and its import alignment is no more than a section's 64 KiB granule), every host page a
   producer writes, the lent chunks and a staged feed's staging alike, is a `Section` (vexelray-os-api: a
   pagefile-backed file mapping on Windows, a `memfd` on Linux) imported as the buffer's device memory. So `Feed.shared()`,
   and `Feed.section(chunk)` / `Feed.stagingSection()` are the pages a producer in another process maps: it writes
   them as a producer here would, the GPU copies from the same physical pages, one write and one GPU copy as before.
   Only coherent memory types are taken, since nothing in the other process can flush. And since that producer is
   trusted with nothing, a lent hand-over's planes are now checked against their chunk and the staged layout
   (`Feed.checkPlanes`: inside the chunk, a stride no shorter than a row and a whole number of samples, starting on a
   sample) before the slot is handed over, in this process too. *Seen:* `SharedFeedTest` and `FeedSlotsTest` on the
   laptop's RTX 5070 Ti: planes and RGBA written through a second mapping of a section land texel for texel as the
   producer's own do, and planes outside their chunk are refused. *Not seen:* a second process writing them (that is
   vexelray-codec's worker, its witness); Linux (a section is made and mapped there, and handing one to another
   process, a descriptor over a Unix socket, is not built); macOS (no sections, and whether MoltenVK imports host
   memory is not known; such a device keeps unshared feeds).
4. **Technique views.** The host in vexelray-gui (C, E), bindings in vexelray's `RenderTechnique` (open question 1),
   the declaration and `DeviceQueue` in vexelray-framework (D). This closes vexelray-framework's `Viewport3D` item.
   Settled 2026-11-14, in four parts, each landing on its own:
   - **4a, the binding SPI** (vexelray). *Built 2026-11-14* (`TechniqueBindingsTest`: a technique draws the picture the
     host bound, texel for texel, and another binding with nothing rebuilt). A technique declares `bindings()`, a list of `TechniqueBinding(name, kind)`
     (a storage buffer or a sampled image) at its `bindingSet()`; the four built-in techniques declare none. The host
     makes the set's layout from it and hands it over at realise (`TechniqueContext.bindingLayout()`), so the
     technique builds its pipeline with it, and each frame hands the set it wrote (`FrameContext.bindings()`), which
     the technique binds. The writing is one class in vexelray-vulkan, `TechniqueBindings`: the layout, a ring of sets
     as deep as the frames in flight, and the writes of what each name is bound to this frame, so every host binds
     alike. `SampledTechniqueHost` takes values by name (`bind`).
   - **4b, the technique view** (vexelray-gui). *Built 2026-11-14:* `TechniqueView`, `Node.image(view)`, the host in
     `DeviceImages` and `SampledTechniqueHost.record` (`TechniqueViewTest`, captured; `TechniqueViewBindingTest`, a
     feed bound; `TechniqueWindowTest`, a running window, with `TechniquePane` sizing the view from its box; `TechniqueViewDepthTest`, depth). Settled in
     the building: targets are remade at the exact size, one ring slot a frame, rather than past
     a 1.35x change, so a resized view is never drawn stretched; numbers are a `TechniqueView.Params` made before the
     view and handed to each technique, so a technique is made with what it reads. *Not yet:* a
     presented frame read back (the window witness reads the window's own capture, since the harness's cloaked window
     delivers no tapped frame). *As planned:* a node whose pixels a technique records, its target the host's,
     made at the laid-out size and again past a 1.35x change, the old one retired behind the frames that sampled
     it; recorded into the frame's pre-pass (after the feed landings, before the SDG groups); a binding filled from
     the feed slot the asked half chose (`Drawn`), and the technique's numbers set there too.
   - **4c, the framework.** *Built 2026-11-14:* `TechniqueCalls` (a technique called outside its host is a compile
     error, a composite technique calling its parts is not), a `TechniqueView` accepted in a view's state, and the compute
     queue taken back before the device closes (T6.6). Settled in the building: the name `DeviceQueue`, a transfer kind
     and one queue per asker wait for their first users (none needs a transfer queue since video was staged; step 6 is
     the first with two producers), so `ComputeQueue` keeps its name for now. *As planned:* a view declares its technique; the processor refuses a call to one; `DeviceQueue`
     grows from `ComputeQueue` (T6.6).
   - **4d, device-written slots** (A). *Built 2026-11-15, ahead of its scope (v0.2 ends at 4c; the author asked for it to land now):* `Feeds.buffers(slots, bytes, writer)` makes a feed whose
     slots are storage buffers (vexelray's `FeedBuffers`), shared between the family that draws and the lent queue's;
     the producer writes `buffer(slot)` in its own commands, signals the feed's `timeline()` at `signal(slot)` and hands
     over at submission. `GuiApp` polls the timelines at the top of each iteration (`Feeds.poll`), lands what is
     reached and wakes the window; `due`, `newest` and an asked half's choice see landed slots only. A technique binds
     the slot as a storage buffer (`TechniqueView.bind`), and the frame that reads it waits for its value inside the
     GPU: a pre-pass names its waits (`Recorder.waits`, vexelray's `FrameWaits`) and every submitter, the DXGI and
     swapchain presenters and `OffscreenDraw`, adds them. A closed feed's buffers are freed once its timeline reaches
     the last value given out. Held by `DeviceWrittenFeedTest` (a slot held back behind a gate is not shown, the frame
     that reads it waits for its value, a closed feed keeps its buffers while its producer's last submission runs) and
     `DeviceWrittenWindowTest` (a running window shows what a producer on the lent queue wrote, then its next step).
     *Not yet:* the run under the validation layer (the laptop has no Vulkan SDK); vastir-tools writing a buffer it did
     not allocate and signalling a timeline it did not make, which the simulations' port needs (step 5); `Drawn.blend`
     (open question 4), built with step 5 as planned.
   - **4e, a decoder's images** (open question 5). *Built 2026-11-23:* a lent feed may also be staged for images
     (`Feed.stageImages`), import a decoder's image once by key (`Feed.importImage`, over vexelray's
     `FeedSlots.importImage`, which checks every number and makes an `ImportedImage`: the same image bound to the same
     memory, its planes viewed apart, its timeline semaphore imported) and be handed a frame in it by reference
     (`handOver(slot, stamp, token, key, value)`). `Feeds.poll` reads each image's semaphore as it reads a device-written
     feed's timeline; `DeviceImages` lands the slot from the image's planes where they are and names the frame's wait;
     the token goes back through `reclaim` as a lent block's does, and images the producer forgets
     (`Feed.forgetImages`) are freed by `Feeds.sweep` once no slot holds a frame of them. A lent feed may be staged
     again in another layout (`stageLent`), since a video whose decoding moves from the GPU to the CPU lands both.
     `GuiApp` enables the import's extensions (`ImportedImage.extensions`: sharing by handle, the video decode
     extensions an image's creation names) with timeline semaphores. The landing pass's shader samples only the part
     of a plane the frame shows (`PlaneShader`'s two more constants), as a decoder's image is its coded size. Held by
     vexelray-codec's `GpuDecodeWitnessTest` on the RTX 5070 Ti (each of H.264, HEVC 8 and 10-bit, AV1 and VP9 landed
     from the decoder's image identical to the CPU's frame, and every fallback). *Not yet:* run on Linux (written:
     opaque fds taken with `pidfd_getfd`); the validation layer (no Vulkan SDK here); a headless capture on a device not
     the feed's of a slot in a decoder's image, which it refuses.
5. *After v0.2, with 6.* **The rigid demo on it**, its physics a `@Source`, its view a technique; then the fluid's. They port to 0.2 here,
   and vexelray-sim-core loses `ShownRing`, `KeptSlots` and `AppCompute`. Measured against step 0: the frame stays at
   the display's rate whatever the physics costs, as it does now.
6. **Then the coupled demo** (vexelray-sim-physics), which is both simulations into one technique view: the first
   application with two producers on one device.

## Decided

- 2026-11-12, by the author: the simulations' 0.2 port and Rasterware's video wait on the same thing, and it is built
  once for both (this document).
- 2026-11-13, by the author: `RenderTechnique` grows to declare its bindings (open question 1), and a technique is
  library code the processor does not read (open question 2).
- 2026-11-14, by the author: **a producer's queue is a declared service** (D). A part asks for a `DeviceQueue` in its
  constructor; the wiring hands it one once the device exists, in `WINDOW`'s phase or later, and takes it back in the
  shutdown order before the device is closed. *Why:* no application code holds the `GuiApp` (T7.1, T2.2), and the
  alternative is `AppCompute.lend(GuiApp)` by hand; declared, a queue asked for too early or never given back is a
  compile or startup error, not a runtime one. *The cost accepted:* the processor learns an injectable that depends
  on the device, and a part holding one is never built before a window. The codec's `Player`, which is
  infrastructure, takes its queue from the view that made it rather than by injection.
- 2026-11-14, the author's standing principle: technical questions are settled by engineering it the best way, and a
  major refactor is in order when the framework is better for it. Settled under it, each with its case above:
  - **Video lands in the frame, not on a queue of its own** (B, A). The first draft gave video a transfer queue, a
    timeline and an ownership transfer to save the frame a copy it records in microseconds. Staged, a CPU producer
    needs no queue (so none has to be lent to library code, and a device with one queue family, llvmpipe among them,
    plays video without routing a submission through the main thread), and the canvas samples an ordinary picture, so
    its shader and every path that draws an image stay as they are. The cost: the GPU's landing runs in the frame's
    queue, not beside it, which is a fraction of a millisecond at 2160p.
  - **Queue family ownership: concurrent sharing** (open question 3), **two slots and a weight through `Drawn`**
    (4), **mips by blit in the landing** (7), **one budget for asked halves and techniques, techniques measured by
    GPU time** (8).
  - **4d, settled in the building (2026-11-15):**
    - **The feed owns its timeline and gives out the values.** A frame in flight waits on the timeline, and only the
      side that draws knows when no frame does, so a timeline the producer made and closed when it stopped could be
      destroyed under a waiting frame. Giving out the values (`signal`) also means a producer cannot hand over a value
      that does not rise. *Cost:* vastir-tools signals only timelines it made, and learns to signal one it is given
      in step 5.
    - **The frame waits for the value inside the GPU, every frame that reads the slot**, though the host has seen it
      reached. Reading the counter makes nothing visible; a semaphore wait on the reading queue is what makes another
      queue's writes visible to it. *How:* a pre-pass names its waits (`Recorder.waits`), so whatever records the
      reading names the wait, and no submitter can forget one: every path that takes a pre-pass adds them.
    - **Landed is seen by polling at the top of the loop, at the frame gap, not by an event or a waiting thread.** A
      slot in flight keeps the loop from parking for longer than a frame's gap (and never shorter than 1 ms), so it is
      drawn in the first frame after it lands. As an event it would spin the loop for a whole step's GPU time; a thread
      blocked in `vkWaitSemaphores` would wake it exactly, at the cost of a thread whose set of semaphores changes
      under it. *Where to doubt it:* an application that wants to park long between steps pays a pass per frame gap
      while a step is on the GPU.
    - **A closed feed's buffers wait for its last value given out, not only for the frames.** A producer may close the
      feed while its last submission still writes it. *Cost:* a value asked and never submitted holds the buffers until
      the device closes.
  - **Video first** (step 3 before step 4). It proves the device feed with the simpler producer and an application
    already on 0.2, and step 4's `RenderTechnique` change is not made easier by waiting: it lands before the freeze
    either way.
- 2026-11-15, by the author: **v0.2 ends at step 4c.** The physics simulations (4d, 5, 6) and decoding on the GPU (open
  question 5) are out of its scope. Decoding on the GPU is wanted after it, on Windows, Linux and macOS alike, falling
  back to the CPU decoder whenever the GPU path fails (open question 5 has the conditions).
- 2026-11-23, by the author: **decoding on the GPU, scoped** (open question 5 has the whole of it). Vulkan Video through
  FFmpeg's hwaccels for H.264, HEVC, AV1 and VP9, still in the worker, with no copy, the CPU automatically and per video
  whenever the GPU fails, and "CPU only" an explicit codec API the application calls. The rule of 2026-11-15, all three
  platforms or none, is replaced: macOS is VideoToolbox, decided and built when there is a macOS build. A decoder that
  presents its own window is rejected. Settled in the building:
  - **Pictures in `GENERAL`, not handed between layouts.** The plan handed a frame over in the decoder's output layout
    for the application to move it; NVIDIA decodes into its DPB only, so the frame is still the decoder's reference,
    and FFmpeg is patched to keep every picture in `GENERAL` where the device has unified image layouts for video.
    *Cost:* a GPU without them decodes on the CPU.
  - **The CPU first, the GPU from its first frame.** Opening on the GPU takes most of a second (a Vulkan device of the
    worker's own); the CPU plays meanwhile, into lent memory, and the GPU takes over at the next frame. A refusal at the
    GPU's first frame (a profile its decoder does not take) never reaches the feed. *Cost:* the first frames are the
    CPU's, and the feed lends memory as well as landing images, always, so the CPU can take over again.
  - **A worker started after one died decodes on the CPU**: the GPU's decoder may be what killed it.
