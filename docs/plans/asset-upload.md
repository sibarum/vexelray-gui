# Asset upload: loaded meshes and textures into the GPU's own memory, while frames go on

Status: **Proposed 2026-12-30; step 0 measured the same day** (*Step 0, measured*), which settled the budget and the queue.
**Steps 1 and 2 built 2026-12-30** in vexelray-vulkan (`Uploads`, `DeviceBuffer`); no application uses them yet. It touches vexelray (most of it), vexelray-gui, vexelray-framework and vexelray-game-engine, and leans on
[device-feed.md](device-feed.md). The ask first, then what the code does today, the design, how each guarantee is held, what is
left out, the order of work and the measurements.

## The ask

vexelray-game-engine loads asset packages while a game runs (its `docs/architecture.md`, *Asset packages*). A job reads a
`.vxa`; `Packages`, on the world's lane, then gives an order for each asset the GPU is to have, `Upload(address, asset)`, and
waits to be told `landed` or `notLanded`; later it gives `Free(address)`. A test answers those orders today. This is what
answers them in a game:

- **No frame is held**: not by the copy into memory, not by a wait for the GPU, not by a large asset.
- **Landed means it may be drawn**, from the next frame on.
- **Freed means no frame reads it**, however many are in flight.
- **It works with nothing drawn**: a loading screen that is at rest, or a minimised window, does not stop a load.

## What happens today

- **There is no static device-local buffer.** `VertexBuffer` and `StorageBuffer` are host-visible and mapped, right for what
  is rewritten each frame. `FeedBuffers` is device-local, and is a ring for a producer with a queue. `VertexBuffer`'s own
  comment calls a staged variant "a later optimisation".
- **`AtlasTexture` already does the hard part.** Its constructor submits a copy to the drawing queue and does not wait: every
  frame that samples it is submitted after it, its last barrier orders the write before their reads, and a `QueueMark` frees
  the staging. But it writes the staging and submits in one call, on the GUI thread, however large it is.
- **`MeshTechnique` refuses a new mesh after `realize`**, and says why: growing a buffer mid-run is a stall or a second buffer.
- **Every resource has a `vkAllocateMemory` of its own.** A device need not allow more than 4096 at once, and each is slow. A
  few atlases never notice. A game's assets would.
- **Frames in flight are already accounted for.** `Retirement` says when every frame submitted so far has finished, and any
  thread may read it.

## The design

### A. Three steps, and only one is the GUI thread's

1. **Staged, by a job.** The job that has the asset takes a place in mapped staging memory, makes the buffer or image in
   device-local memory, and copies the bytes into the staging. No queue, no wait. This is the only copy a CPU makes, and it is
   the slow part.
2. **Copied, by the loop.** At the top of a pass, beside `retirement.top()` and `feeds.poll()`, the host records what is staged
   into one command buffer, up to a budget of bytes, and submits it to the drawing queue with a fence. The GUI thread
   records a few commands and touches no byte of an asset.
3. **Landed, at once.** Every frame recorded from then on is submitted after the copy, on the same queue, and the batch's last
   barrier orders its writes before their reads. So an asset has landed when the batch holding its last byte is submitted,
   and nobody waits for the fence. The fence only gives the staging back.

### B. A submission of its own, not a frame's pre-pass

A staged feed lands in the pre-pass of the frame that first shows it. That is right for a video frame, which nobody needs
until it is shown. An asset is different on each count:

- It must land though nothing draws it yet, or no window draws at all.
- A frame may be recorded twice over one pre-pass (`DeviceImages.takeLandings` guards for it). A batch submitted once has no
  such case.
- "Landed" is then true when `submit` returns, and not once some frame has gone out.

It costs one more `vkQueueSubmit` a pass, only while something is being uploaded.

**Not a transfer queue.** One would copy beside the drawing and not within its time. It also needs a queue lent to it, a
timeline, buffers shared between families or handed from one to the other, and a second way for devices with one family. What it
would save is small: 0.32 ms of the GPU a frame for 8 MB (step 0). Should a slower machine show otherwise, the copy moves to a
transfer queue behind the same API: landed then means its timeline value was reached, and no caller changes.

### C. A budget a pass, and large assets in pieces

- **A pass copies at most 8 MB**, unless the host says otherwise. That is 0.32 ms of the GPU where it was measured, and should
  stay near a millisecond on a bus a quarter as fast. It is 480 MB a second at 60 frames, and over 1 GB at 144. A buffer larger than that goes in ranges and an image in
  rows, over several passes, and lands with the last.
- **While anything is staged the loop comes round once a frame gap**, as `feeds.pending()` already makes it, and parks after.
- **Nobody waits for a place in the staging.** `Packages` already limits the bytes under way (`Budget.uploadBytes`), so staging
  twice that size has room, the second half for batches whose fence has not passed. When it has none, or an asset is larger than
  it, the job makes staging for that asset alone, freed with its batch. *As built:* the staging is handed out first fit, by the
  same bookkeeping as the blocks below (`Ranges`), and not as a ring.

### D. Memory in blocks

`DeviceMemory` in vexelray hands out ranges of 64 MB blocks, first fit, and gives an empty block back. Buffers and images take
from different blocks, which keeps the device's rule about the two lying side by side (`bufferImageGranularity`) without
arithmetic. What is larger than half a block has an allocation of its own. It is called from any thread, under one lock, held
for the bookkeeping and never for a copy.

When the device has no more, that is an answer and not a crash: the job says so, the package fails with the reason, and the game
goes on.

### E. Who does what

| Where | What | Why there |
| --- | --- | --- |
| vexelray-vulkan | `DeviceMemory`, `DeviceBuffer`, `DeviceTexture`, and `Uploads`: `stage(...)` from any thread; `top()`, `pending()` and `close()` the host's | Both hosts and a test need it, and game-render may not know vexelray-gui |
| vexelray-gui | `GuiApp` makes one `Uploads`, calls `top()` each pass, counts `pending()` in its park, and closes it after the device is idle | It owns the loop and the device, as with `Feeds` |
| vexelray-framework | `Uploads` as a root from `WINDOW` (`GuiProfile`, beside `Feeds`), and the message `UploadLanded(long ticket)`, which the shell publishes as it publishes `WindowOpened` | No callback reaches an application (T7.2) |
| game-render | `GpuAssets`: from an `Address` to its buffers, answering only what has landed | The passes that draw look there |
| game-assets | `UploadAsset`, a job: stages a mesh's streams and corners as buffers, and replies with a ticket or a reason | Copying megabytes is a job's work |

`stage` takes `MemorySegment`s, so vexelray learns nothing of a `Bulk`, and `Bulk.segment()` is read with no copy between.

**A buffer is made for every way it may be read**: vertex, index and storage. A mesh drawn by the rasteriser today can be pulled
from by a shader, or marched near, without another upload.

### F. The game's orders gain a number

`Order`'s contract says they are carried out in order, so that freeing an asset comes before uploading it anew. Jobs run in a
pool and promise no order. So `Packages` numbers each upload: `Upload(copy, address, asset)`, `Free(copy, address)`, answered by
`landed(copy)`. Each number is another buffer, and `Free` of one only ever follows its own `landed`, since `Packages` waits for
that already. So the order between copies stops mattering, and the promise is dropped rather than kept by care.

`Free` is a call and not a job: it puts the buffers on a queue. The next `top()` takes them out, asks `Retirement` for a serial, and
gives the memory back once it is reached.

## How each guarantee is held

| Guarantee | Held by |
| --- | --- |
| No GUI-thread copy, no fence wait | `top()` takes no bytes; an architecture test that it calls no `await` and no `MemorySegment.copy` |
| What has landed reads right | an offscreen test: upload, draw in the very next submission, read the pixels; and a storage buffer read back byte for byte |
| A pass stays in its budget, and pieces join up | a test with an asset many times the budget, counting passes and comparing every byte |
| Nothing is freed under a frame | a test that holds a frame in flight, frees, and asks whether the range was given out again |
| Memory is given back | the block allocator against a plain model, over random sizes and orders: no overlap, right alignment, no block left |
| It works with nothing drawn | a run with a minimised window whose package becomes ready |
| No frame is late | step 5's witness, below |

**Every step is run under the Vulkan validation layer** before it counts as done, since barriers and lifetimes are what this is
made of, and a wrong one often draws right. SupirVast caches an SDK that has it: `VK_LAYER_PATH` at its `Bin`, and
`-Dvexelray.vulkan.validation`. A test that asserts silence asks `VulkanInstance.validationLayerActive()` first, or it passes where
there is no layer to speak.

## Left out, on purpose

- **Writing straight into device memory** where it is host-visible as well (integrated GPUs, resizable BAR). It would save the
  GPU's copy, behind the same API. Step 0 found that copy cheap, on a GPU with memory of its own; an integrated one was not
  measured.
- **Decoding into staging.** The reader unpacks into an array, then a `Bulk`, then staging: two copies more than needed, both on
  jobs. It wants `Packed` to unpack into a segment (vexelray-codec).
- **Mips made here.** A package's texture brings its levels.
- **Moving memory to close gaps**, and a budget of GPU memory. A full device refuses, and says so.
- **More than one device.** An asset is on the application's own, as a feed is.

## Order of work

Each step lands on its own and leaves the suites green.

0. ~~**Measure.**~~ **Done 2026-12-30**, below: 8 MB a pass, on the drawing queue.
1. ~~**vexelray: `DeviceMemory` and `DeviceBuffer`**~~ **Built 2026-12-30.** The bookkeeping (`Ranges`) is held to a bit for every byte
   over random sizes, alignments and orders. One empty block is kept, so that what comes and goes does not allocate each time.
2. ~~**vexelray: `Uploads`, for buffers.**~~ **Built 2026-12-30.** `stage(parts)` from any thread; `top()` answers with the tickets of
   what has landed. `UploadsTest` reads each buffer in the submission right after its copy, holds a frame in flight behind a
   semaphore while its buffer is closed, runs out of memory half way through an upload, and has four threads stage and close
   600 while the loop goes on. Silent under the validation layer with synchronization checked; with the barrier taken out, or a
   buffer left behind, the layer says so.
3. **vexelray-gui and vexelray-framework: the host.** `GuiApp`, the root, `UploadLanded`.
4. **vexelray-game-engine: the orders carried out.** Numbers on orders, `UploadAsset`, `GpuAssets`. `LoadingTest` then runs with
   a device instead of playing one.
5. **The first loaded mesh drawn.** `DrawCommands` learns indexed drawing; game-render gains a mesh pass that writes `SEEN`, as its
   `docs/pipeline.md` leaves room for, so a mesh is lit and shadowed as a carved thing is. *Its witness:* the demo loads a few hundred
   megabytes while the camera moves, and its frame gaps are compared with the same walk loading nothing.
6. **Textures.** `DeviceTexture` through the same `Uploads`. Last, because nothing in a game can show one yet: a material cannot
   read a picture (vexelray-game-engine's `docs/TODO.md`), and that comes with it.

Steps 1 and 2 touch only new files in vexelray-vulkan, and the constants they need.

## Open questions

1. **How a mesh's vertices are laid out.** A package gives each stream apart (`position`, `normal`, `uv`). Bound apart, a mesh with
   any set of streams needs no conversion, and `GraphicsPipeline` must learn more than one vertex binding. Interleaved, the pipeline stays
   as it is, and the job weaves them for one shader's taste. Proposed: apart. Settled in step 5, and steps 1 to 4 do not
   depend on it.
2. **What a view shows of a thing just freed.** The view blends the last two steps, so for a frame it may draw an entity
   whose package has gone. `GpuAssets` answers nothing and it is not drawn. A frame early is proposed to be good enough.

## Step 0, measured

2026-12-30, by `UploadCostSmoke` (vexelray-gui-harness, a program and not a test): a `GuiApp` window that draws a new picture in
every frame, presenting through DXGI, a background run, with a copy submitted in each frame on the drawing queue and nothing
waited for. RTX 5070 Ti Laptop, driver 616.87, PCIe 5 x8, a 144 Hz display (a frame is 6.94 ms). 420 frames counted a phase, two
phases a size in a mixed order. Each frame also fills 64 MB of device memory 30 times, so that the GPU is as awake as a game keeps it.

| Copied a frame | GPU time, median | Frame gap, median / p99 | Frames late, of 840 |
| --- | --- | --- | --- |
| nothing | | 6.94 / 7.08 to 7.68 ms | 1 |
| 8 MB | 0.32 to 0.34 ms | 6.94 / 7.11 to 7.19 ms | 1 |
| 16 MB | 0.63 ms | 6.94 / 7.10 to 7.12 ms | 1 |
| 32 MB | 1.26 ms | 6.94 / 7.10 to 13.80 ms | 9, all in the run's first phase |

- **The copy goes at about 26 GB a second and grows evenly with its size.** An earlier run without the fills had 64 MB at 2.5 ms.
- **Up to 16 MB a frame could not be told from none.** The late frames at 32 MB were all in the phase the run began with, and
  its other phase had none, so they are more likely the start than the size.
- **Recording and submitting takes the CPU about 0.06 ms**, 0.3 at p99, whatever the size.
- **A CPU writes staging at 13 to 21 GB a second**: 8 MB is about half a millisecond, of a job's time.

**A GPU with nothing to do gives wrong answers.** Without the fills, 16 MB a frame made 30 percent of the frames late, in four phases of
four, and 32 and 64 MB next to none. The driver was lowering the memory's clock from 11001 MHz to 810 and raising it again, seen by
`nvidia-smi` in the same run, and some copies took 5 ms. With the fills the clock stayed up and it was gone. So a loading
screen that draws almost nothing may miss frames of its own while it loads. It would be the power saving and not the copy, and it
is worth a look in step 5.

*Not measured:* a slower bus, an integrated GPU, Linux, and a frame that already takes all the time it has, where the copy's time is
simply added.
