# Driving the app for real: `vexelray-gui-automation`

Status: **A0–A6 landed** (see §8). A module that lets an out-of-process agent run the actual application — real window, real
Vulkan, real frame loop — and interact with it the way a person does, while emitting one correlation log that
explains what happened.

This is a **troubleshooting instrument**, not a test harness. That distinction sets every constraint below: a
test may be approximate as long as it is green or red, but an instrument that is approximate is worse than no
instrument, because it produces confident wrong answers about bugs that are already confusing. Where a choice
is between "convenient" and "cannot lie", this document picks the second one every time.

---

## 1. Why this is nearly free

Three of the four primitives already exist, built for other reasons:

| Need | What supplies it | Status |
|---|---|---|
| **Act** — inject input | Publishing `InputEvent` on the Tactroller topic *is* the input path (architecture.md §13.3). `HeadlessGui` already drives real widgets this way. | Exists |
| **Read** — inspect state | `LayoutSnapshot`: immutable, **versioned**, keyed by stable node id, transport-serializable. | Exists |
| **Settle** — know when a mutation landed | `LayoutSnapshot.version` increments per published frame. | Exists |
| **See** — pixels | The presented frame, read back from the image the presenter put on the screen (`WindowPresenter.readFrame`; DXGI on Windows). A presenter that cannot read back falls back to an offscreen drawing of the tree, which shows nothing of how the window presents it. | Exists (see §8 A0) |
| **Understand** — role, name, structure, state | — | **Missing (§3)** |

Because injection is the ordinary input path, an agent is not a special mode the application can behave
differently in. There is no automation branch to drift out of sync with the real one. This is the
"all input through Tactroller" rule paying a dividend it wasn't designed for.

---

## 2. Fidelity: the pointer has a position, and it moves

**Rule: the automation cursor is stateful, and it never teleports.**

Clicking a node at `(412, 88)` from a cursor resting at `(90, 640)` does not publish a click at `(412, 88)`. It
publishes a *path* of `MouseMove` events from where the cursor actually is to where the target is, stepped and
paced like a hand, and only then the press and release. Enter/leave/hover transitions fire because they are
genuinely provoked, not because the module remembered to simulate them.

This is not decoration. It is the requirement:

> We have had bugs whose only evidence was a hover event fired while crossing an unrelated widget. A tool that
> teleports the pointer cannot produce that evidence, and worse, it produces a clean log that says nothing
> happened.

Consequences, all deliberate:

- **The module owns a virtual cursor.** Position is state, persisted across commands, reported by `where`.
- **Hover is recorded, not just motion.** `state.hover` / `state.normal` rows name the node whose interaction
  state changed, which is what says a crossing *mattered*; `pointer.move` alone never does.
- **A path can have side effects.** Crossing an open menu, arming a hover-delay timer, dragging a splitter under
  a pressed button. This is correct — a person's pointer does the same. The path is deterministic and every
  step is logged, so a spurious hover is *visible in the CSV* rather than an invisible confound.
- **Paths are reproducible.** Same start, same target, same step count and pacing, same events. No jitter, no
  randomness: an instrument that is not reproducible cannot be used to bisect anything.
- **Pacing is real time, not frames.** Hover delays, double-click windows and repeat thresholds are wall-clock
  contracts; stepping them by frame count would silently pass cases that a person fails.
- **`settle` between phases, not within a path.** Motion is continuous, and the frame loop is allowed to drop
  intermediate positions exactly as it does for a real mouse. Settling mid-path would fabricate a fidelity the
  real device never has.

The same rule generalises: `type` publishes per-character key down/up and `CharTyped` through the ordinary path
(never a text-set shortcut, and never auto-repeat for single characters — that is command-keys-only by design);
`scroll` publishes wheel deltas; `drag` is press, path, release with the button held, then the click that puts a latched carry down.

---

## 3. The missing half: `SemanticSnapshot`

`NodeLayout` carries geometry and text metrics. It carries no **role**, no **name**, no **parent/child**, no
**enabled / focused / checked**. An agent needs "the enabled button labelled Save, inside the toolbar"; today
the snapshot can only say "a rect at 412,88".

Filling that in by reaching into `RetainedNode` would be wrong. That is GUI-thread state, not a published
read-model, and touching it from outside re-opens precisely the seam resolved decision 7 closed — it is how you
get behaviour that differs on screen and off it, silently, for as long as nobody looks.

So: **a second published read-model**, `SemanticSnapshot`, keyed by the *same node ids* and carrying the *same*
`version`, so it joins to `LayoutSnapshot` by id and by frame. Pure data, transport-serializable, published from
the compute phase by the same single writer, guarded by `vexelray-gui-architecture` like everything else.

This is not automation scaffolding that the framework then has to carry. It is the missing half of **C4**: a
remote peer with no atlas needs role and structure to draw and to be navigable, and M5's thin client will need
it. Building the instrument forces the framework in the direction it was already going.

---

## 4. The one output file

One run produces **one artifact**: `correlations.csv`. Not a debug log plus a profile log plus an interaction
log — those are *views*, and they are derived from this file, never written beside it.

**Why one writer, not one directory.** Parallel writers are the thing that makes correlation lie: separate
buffers flush at different times, so the order on disk is not the order that happened. A single append-only
writer makes the file's own order the truth. Everything else follows from that.

### Schema

**The writer is `sibarum.probe.Probe`, at `-Dprobe.format=csv`.** Not a new one: Probe already had the single
serialised sink, the per-line flush, and lanes that are exactly this file's `stream` column — and a second
writer in this repo would have recreated the very interleaving problem this section exists to prevent. Turning
it on is `-Dprobe=all -Dprobe.format=csv -Dprobe.out=run.csv`; `csv` implies tracing, because a correlation log
holding only the spans that happened to be slow is not one.

```
seq,t_mono_ns,t_wall,thread,lane,kind,detail
```

| Column | What it is for |
|---|---|
| `seq` | Row number from the single writer. Gapless — **a gap is detectable loss**, which is the whole reason to have it. Not the sort key; it breaks ties when two threads land in the same nanosecond. |
| `t_mono_ns` | Monotonic nanos since the process started. **The sort key**, and the only one — a wall clock can step sideways and sort two events into an order that never happened. |
| `t_wall` | ISO-8601 UTC. For people, and for joining against anything outside this process. |
| `thread` | Who. Essential and easy to forget: the same `kind` on the GUI thread and on a worker are different events. |
| `lane` | Where: `frame`, `layout`, `input`, `bus`, `state`, `draw`, `gpu`, `anim`, `time`, `shader`, `app`. What a derived view filters on. |
| `kind` | What: `frame.present`, `loop.park`, `layout.publish`, a span's name, `open`/`close`. |
| `detail` | The producer's own, escaped, **always last** so a naive split keeps working when it contains commas. |

**Frame, version and node ride in `detail`, not in columns of their own.** Probe is the whole stack's seam and
a message bus has no frames, so bending its schema to one consumer would be the wrong trade. The convention is
`#<frame>`, `v<version>`, `node=<id>`, and a derived view extracts them — `awk -F, '$6=="layout.publish"'` and
so on.

**And this is weaker than a column would have been**, which is worth stating rather than glossing. A version
appears only on the row that published it, so no other row carries the version it happened at: "did my click
land before or after that layout?" is answered by finding the nearest preceding `layout.publish` in the
time-sorted file. That is inference from ordering, not a join, and it is only as good as the ordering — which
is why the monotonic clock is the sort key and why `seq` exists to prove nothing went missing in between. If
this ever proves too weak, the fix is for producers to put the version in `detail` on the rows that matter, not
for Probe to grow a column that means nothing to a message bus.

### Reading it: sort by time, hunt for gaps

The file is read by sorting on `t_mono_ns` alone and looking for **long stretches with no frame in them**. That
is the highest-value query the format has to serve, and it imposes one requirement the schema does not get for
free:

- **`frame.present` is emitted every frame, unconditionally** — including frames where nothing happened. A
  heartbeat you only get when there is news cannot show you the silence.
- **`loop.park` is emitted whenever the loop parks**, carrying the budget it parked for (`forever` for an
  unfocused window). Without this, a gap is ambiguous: the loop deliberately parks indefinitely when nobody is
  looking, and a 30-second nap would read exactly like a 30-second hang.

With both, the rule is mechanical: **a gap preceded by a `loop.park` that covers it is expected; a gap that is
not is a stall**, and the last row before it is the suspect. This is why the frame loop must be instrumented in
A2 even though it is not something the agent drives.

A pass is not a draw: most passes take input and draw nothing. Each draw writes a row of its own on the `draw` lane,
after its `emit canvas` zone: **`draw.ran`**, `#<n> [<cause> ...] [+<more>]`. The number counts the draws of every
window on the loop, apart from the pass's. The causes are those of the tree edits it is the first to show (an edit
that changed layout, geometry or drawing, each cause once, at most 16, then how many more), written while the
`layout` lane is traced. A draw runs in its pass's cause, so this is what links a click's widget writes to the draw
that showed them. atchung's tick writes the same kind of row, `tick.ran` (atchung `docs/probe.md`).

`frame` and `version` stay in the schema, but as *causality* columns rather than ordering ones — once the
timestamp sort has shown you where to look, they answer "did this land before or after that layout", which
timestamps across threads cannot.

### Format rules

- **One event per physical line. Newlines in `detail` are escaped, never raw.** The entire value of this format
  is that `sort`, `grep -n` and `awk` operate on it; one raw stack trace destroys that for every row after it.
- Writes are serialised on the one sink. Producers hand it an event; they never touch the writer.
- **Flushed per line, not buffered.** An instrument used to debug crashes must have already written the last
  line before the crash. This costs throughput and is worth it.
- Emitting must never be able to fail the app: a full disk degrades to a dropped record and a `watchdog` line,
  and `seq` makes the drop visible.

### Derived views

Derived views come from `sibarum.probe.CsvView` — beside the writer, so it cannot drift from the format.
`csvview run.csv --gaps [ms]` is the one that matters: it applies the rule above mechanically, judging every
stretch without a frame against the park that precedes it and naming the last row before the silence. The rest
is projection — `--lane`, `--kind`, `--thread`, `--grep`, `--tail` — generated on demand from the one file and
so consistent with it by construction. No parallel writers, ever.

It reports missing `seq` numbers before anything else and unconditionally: every other answer it gives is
computed from the rows that are present, and a reader who is not told about the absent ones is being invited to
conclude something from a hole.

---

## 5. Module shape

`vexelray-gui-automation`, depending on `-core` only, **speaking nothing but bus message types**. That is the
invariant that makes the module worth having rather than a pile of helpers: it is a bus peer that happens to be
in the same JVM today. When M1–M3 land it becomes a remote peer across an `ElektroBridge` with no change to its
own code — which makes this a more demanding **M4** than the planned one, and one that gets used daily.

### Switching it on

Two lines at the application edge, and a flag on the command line:

```java
Automation driver = new Automation(gui, app.controls());   // controls: for `shot`
AutomationServer server = AutomationServer.start(driver);  // loopback :7654, daemon thread
```

```
-Dprobe=all -Dprobe.format=csv -Dprobe.out=run.csv
```

`AutomationServer` binds **loopback only**, deliberately and not configurably: this hands anyone who can reach
it full control of the application's input, so it is a debugging instrument and not a service. Pass `0` as the
port to be given a free one and ask `server.port()`.

### Two capabilities, switched while it runs

A socket offers **remote control**, **diagnostics**, or both (`Capability`). Each verb surface answers which one a
line needs (`Commands.needs`), so the server holds no list:

| Capability | Verbs |
|---|---|
| `control` | the hand and what it is aimed through: `move`, `click`, `drag`, `touch`, `tap`, `type`, `key`, `keydown`, `keyup`, `go`, …, `hide`/`show`, `close`, `zoom`/`dpi`/`resize`, and the view reads `tree`, `find`, `where`, `size`, `windows`, `window`, `shot`, `settle`, `await`, `hand`; and the waits on messages, `hear`, `heard`, `await heard`, `unhear` |
| `diagnostics` | what the process recorded about itself: `recorder`, `rows`, `gaps`, `frames`, `why`, `stream`, `log`, `mark`, `bus graph`, the planned domains (`bus`, `kron`, …), and the Inspector link |
| both | `hello` and `help`, which say what this socket is |

A line a socket does not serve is refused, and nothing of it runs. The refusal says where the other one is:
`err recorder is diagnostics, and this socket serves control; diagnostics is on localhost:61185`, or `… is off`.

`Sockets` owns the process's sockets and switches either capability **while the application runs**:

- **A port names a socket.** `enable(c, port)` with the port the other capability already listens on joins that
  socket, and it serves both. Any other port, or `0` for a free one, binds a socket of its own.
- **Off narrows rather than cuts.** `disable(c)` takes a shared socket down to the other capability, and nobody
  connected to it is dropped. A socket that served only `c` closes.
- **A busy port changes nothing.** The new socket is bound before the old one is let go, so what was listening
  still is.
- **Attachments follow their capability.** `attach(DIAGNOSTICS, server -> InspectorLink.start(server, windows))`
  starts the link whenever diagnostics comes on, beside whichever socket serves it, and closes it when it goes off.

The launch settings are `--automation=<port>` (both on one socket, as before), `--automation.control=<port>` and
`--automation.diagnostics=<port>` (each alone; the same port twice is one socket). `Sockets.enableRequested` reads
all three, and the framework's `Driver` and the gui demo both use it.

**Sockets open at launch, not by hand.** There used to be switches, and they could not work for the Inspector: the
probe it reads is fixed when the process starts (below), so diagnostics switched on later reached a run with nothing
to stream. So the **automation button** in the title bar, beside the key bindings (§7), restarts instead
(`vexelray-framework`'s `Relaunch`):

- **A normal run** wears the plug. Its menu has one item, *Restart in debug mode*: the application closes through
  its own close gate (so unsaved work is asked about, and cancelling cancels the restart), and starts again with
  `--automation=0`, the probe armed from frame 0 with the `bus` lane, and `--automation.inspector`, which opens the
  Inspector attached to the new process (`--attach=pid:<n>`) as soon as its link listens. One click, connected.
- **A debug run** (diagnostics open at launch) wears a bug between the two lamps. Its menu lists both sockets and
  their ports, *Open the Inspector*, and *Restart without debugging*.

The new process waits for the old one to exit (`--restart.after=<pid>`) before it opens anything, so the settings
and window placement the old one saves on the way out are the new one's. A run with remote control alone (an agent
or a macro driving) is not a debug run, and still offers the restart.

### In release builds too, and never out of sight

Applications ship with the sockets, off. Macros and agents drive an application with the same hand a person has
(Maistro's tools are the user's tools), so leaving the module out of a release would leave them out too. What keeps
that honest is that **whatever turned a socket on, the title bar says so**.

A run is started in one of three ways:

- **Available and off**, the default: nothing listens until a person restarts it in debug mode from the plug.
- **Not available**: `--automation.available=none`, `control` or `diagnostics` (or `-D`, or
  `VEXELRAY_AUTOMATION_AVAILABLE` in the environment), read flag, then property, then environment. A capability that
  is not available cannot be switched on by anything: `Sockets.enable` throws, a launch asking for it opens nothing
  and says so, the debug run's menu says *not available in this run*, and with neither available there is no plug.
  A value that is not one of those words offers nothing, since whoever wrote it meant to shut something.
- **On at launch**, for an agent that means to: `--automation=0` and the others above, or `VEXELRAY_AUTOMATION`.

#### Lamps

A debug run's button carries a lamp per capability, remote control's (red, `Role.DANGER`) left of the bug and
diagnostics' (blue) right (`AutomationButton`). `Sockets.state(c)` is what they read:

| `Sockets.State` | Lamp | Means |
|---|---|---|
| `OFF` | none | closed, and nothing has connected this session (never opened, or opened and closed unused) |
| `LISTENING` | ring | open, nothing connected yet |
| `CONNECTED` | filled ring | open, something connected now |
| `WAS_CONNECTED` | ring with a grey dot | open; something was connected, and none is now |
| `CLOSED_AFTER_USE` | grey dot | closed, after something had connected this session |
| `UNAVAILABLE` | none, and no switch | this run does not offer it |

Shape carries the state as well as colour: the ring is *open*, the centre is *connected now, earlier, or never*. A
connection counts for every capability its socket serves while it is open, so diagnostics joining a socket someone
is on lights both. An Inspector on the link counts as a diagnostics connection (`AutomationServer.linked`). Every
connection opening or closing tells `Sockets`' watchers, which is how the button redraws
(`WindowInstrument.Live`). The tooltip says it in words, with the port and how many are connected.

**The probe does not switch.** `Probe.ON` is fixed when the class loads, so that the JIT folds every guard out of a
run that is not profiling. A launch that asks for either socket runs in automation mode, which arms the probe. That
is why a running application becomes a debug run by restarting rather than by switching a socket on.

### Finding a running application

Every server writes a file saying where it listens, and removes it when it stops
([discovery.md](../plans/discovery.md)). So a client can find an application it did not launch, and tell two
applications on free ports apart.

- **Where.** One file per process, `<app>-<pid>.auto`, in `~/.vexelray/automation/`. `-Dvexelray.home=<dir>` on the
  application moves the folder, as it moves any `AppHome`. The environment variable `VEXELRAY_HOME` moves it for
  every process at once, and wins.
- **What.** `key=value` lines: `protocol`, `app`, `title`, `pid`, `started`, `port`, `cwd`, `command` (only the
  executable, on Windows), `build`; from `Sockets`, `control` and `diagnostics` (a port, or `off`), with `port` the
  control socket's, or the diagnostics one's while control is off. The process facts hold for the whole run. The
  endpoints change only when one is switched, and each switch rewrites the file to a temporary name and moves it
  into place. The file is written before `start` returns, so it exists by the time the host prints its
  `automation: localhost:<port>` line. It goes when the last socket closes.
- **The name.** `AutomationServer.start(commands, port, app, title)` names the application. The framework's driver
  passes `@VexelApp`'s name and title. The other `start` overloads name it after the main class (`demo`, for the gui
  demo).
- **Live or stale.** The process holds an OS lock on `<app>-<pid>.lock` for as long as it runs. A reader that can
  take the lock knows the process has gone, by a crash or otherwise, and deletes both files.
- **`hello`** gives the protocol version (`major.minor`, `AutomationServer.PROTOCOL`), this process and its
  connections, then one line each for the windows, the probe, the recorder and the domains. A domain that is not built
  yet shows as `missing(<what it waits for>)`. Its verb answers `err not available yet: <verb> needs <what>` from the
  same table (`Domains`). `bus.graph=yes` or `no` says whether the program declared its bus graph (*The declared bus
  graph* below). It sits beside `bus=missing(...)`, because the graph landed before the registry and tap that `bus`
  waits for. `bus.hear=yes` or `no` says whether it handed over the topics a script can hear (*Hearing the
  program's messages* below). The transcript below is from before both.

`ottermate list` reads the folder, and `--app` or `--pid` choose from it. With none of `--port`, `--app`, `--pid` or
`--launch`, ottermate drives the one application running. If several are running, it refuses and lists them. If none
is, it uses 7654. These are real runs, with the gui demo and calculator-vexel-demo both started with a free port:

```
$ ottermate list
ok apps=2 folder=C:\Users\User\.vexelray\automation
app                    pid    port   protocol  started                   cwd
demo                   26356  61184  1.0       2026-10-17T22:54:06.804Z  C:\Users\User\Documents\GitHub\vexelray-gui\vexelray-gui-demo
calculator-vexel-demo  25984  61183  1.0       2026-10-17T22:54:07.181Z  C:\Users\User\Documents\GitHub\calculator-vexel-demo

$ ottermate size
ottermate: 2 applications are running; choose one with --app or --pid:
  ottermate --pid 26356    demo (pid 26356, port 61184), started 2026-10-17T22:54:06.804Z
  ottermate --pid 25984    calculator-vexel-demo (pid 25984, port 61183), started 2026-10-17T22:54:07.181Z

$ ottermate --app demo hello
ok protocol=1.0 app=demo pid=26356 port=61184 connections=1/4 hand=free this=1 file=C:\Users\User\.vexelray\automation\demo-26356.auto
windows main
probe   on
recorder on rows=6772 capacity_rows=262144 lost_total=0 frame_stamp=yes
domain  loop=yes recorder=yes stream=text bus=missing(the atchung topic registry and tap) kron=missing(the kronometer snapshot) ledger=missing(the public probe Ledger snapshot) threads=missing(ProcessCpu in vexelray-os) heap=missing(the native-image heap and GC spike (flight-recorder.md Q5)) meter=missing(the meter verbs (meter.md)) diagnose=missing(the domain verbs it reads)
see     help
```

The demo was then killed with `Stop-Process -Force`, so it could not remove its file. The next `list` cleared the
file and showed only the calculator, and with one application left, a bare command went to it:

```
$ ottermate size
ottermate: driving calculator-vexel-demo (pid 25984, port 61183)
ok 700x600 zoom=1.25 dpi=1 em=20px
```

ottermate reads the protocol version from the file before it sends anything, and refuses a major it does not speak.

### Many observers, one hand

The socket takes **several connections at once — four by default**, each on its own `vexelray-automation-<n>`
daemon thread. `-Dautomation.connections=<n>` raises or lowers the cap for any host, because
`AutomationServer.start(commands, port)` reads it; `start(commands, port, n)` sets it in code. A connection over
the cap is answered, line by line, with `err the automation socket is full: 4 connections are open
(-Dautomation.connections=<n> raises the cap)` and closed when it goes quiet — answered rather than dropped,
because a client that has already written its first command would otherwise see a reset and not a reason.

Every connection is an **observer**: any verb that reads works on any of them, at any time, including while
another connection's `click` or `await` is in flight. Only the connection holding **the hand** may run a verb
that drives: `move`, `click`, `rightclick`, `drag`, `down`, `up`, `scroll`, `touch`, `tap`, `type`, `key`,
`keydown`, `keyup`, `go`, `hide`, `show`, `close`, and `zoom`, `dpi` and `resize` when given a value. `go` is on the list although it is not input: it moves focus and scrolls,
which is where the holder's next `type` lands and what its next `click` aims through. Each verb surface answers
for its own verbs (`Commands.drives`), so the server holds no list.

- **Taking it.** The first driving verb from a connection takes the hand if it is free. `hand take` does so
  explicitly; `hand` reports the holder, when it took the hand, and which connection is asking.
- **Refusing.** A driving verb from anyone else is refused, and nothing of it runs:
  `err the hand is held by connection 2 (since +4.1s)`. The time is on the server's clock, so every connection
  reads the same `+s` for the same event.
- **Releasing.** `hand release`, or the connection closing — `quit`, a clean close, or a script that died. A
  crashed script cannot leave the pointer locked. Letting go also **releases any button a `down` left held**,
  where the pointer is: otherwise the next holder's first `move` would carry on a drag nobody is performing.

This keeps what the old single-connection rule protected — two agents cannot interleave pointer paths into a
gesture neither asked for — and lifts what it cost: something can watch while something else drives.

What each connection has of its own, and what is shared:

| State | Decision | Why |
|---|---|---|
| The chosen `window` | **Per connection.** Each starts on the main window. | An Inspector looking at the settings window must not move the window an agent's next `click` lands in. `Windows.session()` gives each connection its own choice over shared drivers. |
| The pointer (`Cursor`) | **Shared**, one per window. | It *is* the hand. `where` from any connection reads the one pointer; only the holder moves it. |
| `log` levels | **Process-wide**, any connection may change them, last change wins. | Logging is the process's, not a connection's, and turning it up changes what is recorded, not what the application does — so it needs no hand. The change is a probe-marked command like any other, so the log says who. |
| `zoom`, `dpi`, `resize` | Per window, and only the holder sets them. | They change what the holder's next target resolves to. Reading them is free. |

Every command is a probe mark (`agent.command`) whose detail begins with the connection's number — `#2 click
save` — so a recording of two clients reads apart. The hand's changes are marks too (`agent.hand`: `#2 take`,
`#2 release (disconnect)`), as are connections opening and closing (`agent.connection`).

The verbs are also callable directly — `driver.command("click 41")`, or `driver.cursor()` for the pointer — so
a test can drive the same surface with no socket in the way.

### The flight recorder

With the probe on, the application keeps its most recent probe rows in a ring
(`vexelray-gui-recorder`, [flight-recorder.md](../plans/flight-recorder.md) §3), and six verbs read it:
`recorder`, `rows`, `gaps`, `frames`, `why`, and `stream`, which follows it live (*Streaming the ring*, below).
They all read, so any connection may use them and none needs the hand. None needs a window either: the ring
belongs to the process, like the probe that feeds it.

- **Switching it on.** `Windows` starts the recorder when the probe is on. A driven run already turns the probe
  on (`Logging.probeLanes()`), in CSV and so with tracing. Asking for lanes yourself switches that default off: use
  `-Dprobe=all -Dprobe.format=csv` (or `-Dprobe.trace=true`), because an untraced probe hands the ring nothing but
  its `SLOW` rows, and `recorder` then shows a ring that hardly grows. `-Drecorder=<rows>` sizes the ring (rounded up
  to a power of two, default 2^18, about 32 MB of heap, measured in flight-recorder.md Q2). With the probe off,
  every ring verb answers `err the recorder is off: start with -Dprobe=...`.
- **The frame stamp.** Each row carries the loop's frame in progress (`LoopCounters.frame()`), which the host
  hands over as the third argument of `new Windows(app::windows, timeline, app)`. A host that hands over no
  counters still records rows, `gaps` and `rows` still work, and `frames` and `why` say what is missing.
- **Every reply states its span and its loss.** `over=+a..+b` gives the ring span read, on the probe's clock
  (seconds since the probe started, the same clock as `t_mono_ns`). `lost=` counts the `seq` numbers missing
  inside that span. Overwriting the oldest row is not loss: the span shrinks instead. Every list ends its first
  line with `more=N`.
- **Answers are records.** Each verb computes a plain record (`RecorderStatus`, `RowList`, `GapList`,
  `FrameList`, `FrameExplanation`), and `Replies` renders it. The text is a pure function of the record, so
  another transport can carry the same record and mean the same thing.

A real run against the gui demo (`-Dprobe=all -Dprobe.format=csv`), with a `mark` and a click on the rail opening a panel:

```
$ ottermate recorder
ok rows=10687 capacity_rows=262144 over=+1.412s..+8.966s lost=0 lost_total=0 rate_rows_per_s=4 frames=1..97 frame_stamp=yes ring_mb=12.0 sink_failures=0 lanes=bus,state,time,anim,input,frame,layout,draw,gpu,shader,app,trace

$ ottermate frames worst 5
ok frames=5 order=worst held=1..97 over=+1.412s..+9.154s lost=0 more=92
frame  at       took_us  stage     stage_us  woke  drawn  presented  park
1      +1.413s  96760    present   15380     -     yes    yes        0ms
2      +1.511s  31960    emit      21400     wake  yes    yes        0ms
85     +6.552s  20930    gpu_wait  11773     wake  yes    yes        0ms
88     +6.613s  20750    gpu_wait  16706     wake  yes    yes        0ms
89     +6.634s  20640    gpu_wait  16637     wake  yes    yes        0ms

$ ottermate why 88
ok frame=88 at=+6.613s took_us=20750 drawn=yes presented=yes over=+6.594s..+6.634s lost=0
woke    wake: paint motion on Gui@2133c8f8 (main; 1 wake mark)
stage   before=780 update=294 draw=19580 other=97   (us; together they make up took_us)
inside  input=174 clock=491 dispatch=22 drain=52 layout=0 resolve=0 emit=1570 gpu_wait=16706 submit=134 present=609   (us)
layout  0 passes
bus     drained=2 published=vexelray.gui.mutations x2 (shred-0)
park    0ms waited_us=-
also    slow_spans=0
unknown budget_us (the loop marks no frame budget, so over_us cannot be given); gc (the probe has no gc rows); layout cause (flex layout rows do not say what made the tree dirty)
see     rows --frame 88 --lane gpu

$ ottermate rows --frame 88 --lane gpu
ok rows=5 over=+1.412s..+15.571s lost=0 more=0
seq,t_mono_ns,t_wall,thread,lane,kind,detail,frame
34963,6630598300,2026-10-17T22:00:26.074572200Z,main,gpu,dxgi wait,16.61ms,88
34964,6630740000,2026-10-17T22:00:26.074572200Z,main,gpu,wait fence,96.2us,88
34968,6632871900,2026-10-17T22:00:26.076138Z,main,gpu,queue submit,133.9us,88
34969,6633513700,2026-10-17T22:00:26.077466Z,main,gpu,dxgi copy+present,608.8us,88
34970,6633535400,2026-10-17T22:00:26.077466Z,main,gpu,present frame,19.58ms,88

$ ottermate gaps
ok gaps=16 stalls=0 threshold_ms=100 over=+1.412s..+9.343s lost=0 more=0
frame  at       gap_ms  verdict   park     last
4      +1.561s  201.0   expected  200ms    main frame frame 1.67ms
5      +1.762s  167.3   expected  200ms    main frame frame 11.36ms
...
74     +4.709s  215.8   expected  forever  main frame frame 2.02ms
75     +4.924s  1483.2  expected  forever  main frame frame 3.34ms
```

Read in order: the slowest frames after startup are the panel's slide, and `why 88` puts 16.7 ms of its 20.8 ms
in `gpu_wait`. Following the `see` line shows all of it is `dxgi wait`, the presenter blocking on the swap
chain's frame-latency waitable. So those frames were held by presentation, not by layout or by drawing. (The
`gaps` table is cut here; the run printed all 16 rows.)

How each verb reads the rows the probe already writes:

- **`frames`, `why`.** A frame is the set of rows stamped with its number. The stages are the loop thread's span
  names: `before` (`before frame`, the input pump and clock), `update` (`tree update`), `draw` (`present frame` or
  `offscreen frame`) and `other`, the rest of the `frame` span. These four add up to `took_us`. `inside` names
  the pieces within those, which need not add up. A stage whose lane recorded nothing in the ring prints `-`,
  never 0. The first frame stamp in the ring is never listed, because the ring may hold only its tail.
- **What woke a frame** is read from the frame before. A `wake` mark posted during frame F-1 is owed to frame
  F. Without one: key edges in F's own input pump give `input`. A park that ran its whole budget gives
  `timeout`, and a park on 0 ms gives `unparked`. Anything else ended the park without a row, for example an OS
  message such as pointer motion, so `woke` says `-` and gives that reason.
- **`gaps`** is `sibarum.probe.CsvView.gapsOf`, the rule `csvview --gaps` prints, applied to the ring. A gap
  is a stall when nothing said the loop would sleep, or when the part the park leaves uncovered is itself at
  least the threshold. Frame to frame is the park plus the next frame's work, so a 200 ms idle park shows
  200.6 ms gaps, and those are `expected`.
- **The `unknown` line** names what `why` would need that no row records today: the loop's frame budget, GC,
  and what made layout dirty.
- **What made layout dirty** (export.md M3, since 2026-11-20). With the layout lane traced, every edit is a
  `mutation <outcome>` row with its cause, so `why` names the frame's first `mutation layout` edit on its `layout`
  line: the edit, the thread that applied it, its cause, the cause's kind and, when the ring still holds the
  source's `cause.source` row, its name. Under it, one `via` line per `@Trace` site that cause passed through,
  resolved to its qualified line by the ring's `trace.site` rows. A frame whose first layout edit is in the ring
  drops `layout cause` from its `unknown` line. A real run against the gui demo:

  ```
  $ ottermate why 3
  ok frame=3 at=+4.380s took_us=21610 drawn=yes presented=yes over=+3.819s..+4.401s lost=0
  ...
  layout  1 pass: flex layout 1430us, first dirtied by Remove node=2300 (main), cause 90475.t02.2 (timer)
  ...
  unknown budget_us (the loop marks no frame budget, so over_us cannot be given); gc (the probe has no gc rows)
  ```

  The demo traces no methods, so it has no `via` lines; its timer source was registered before the ring's oldest
  row, so the source's name is not given.

`ottermate` hands options it does not know to the command once the command has begun, so
`ottermate rows --frame 88 --lane gpu`, the line `why` prints, runs as written.

#### Streaming the ring

`stream [lanes|all] [from <seq>] [for <ms>]` writes the rows as the recorder takes them, on the connection that
asked. It is the text form of the stream ([flight-recorder.md](../plans/flight-recorder.md) §6), for agents,
scripts and files. The Inspector will use the typed elektro-Q link instead.

The reply has this shape:

- **The first line** is `ok stream`, followed by the lanes, the `seq` asked for (`from_seq`), the `seq` it really
  started at (`start_seq`), and the oldest and newest `seq` the ring held when it began.
- **The header row** comes next, then the rows: correlation-log lines with the frame stamp last, exactly as `rows`
  prints them.
- **`#` lines** sit between the rows. A reader of the correlation log, `csvview` and the Inspector's `--replay`
  included, skips them as not-a-row.
  - `# lost a..b rows=n` says those rows never reached this stream. It appears where the gap happened.
  - `# idle quiet_ms=n` appears after 2 s with nothing to send.
- **`# end`** is the last line before the terminator. It gives the rows delivered, their span and loss, the `seq`
  range, and why the stream stopped.

How it behaves:

- **Where it starts.** With no `from`, it starts with the next row published. With `from <seq>`, it starts at that
  row if the ring still holds it, and otherwise at the oldest row there is. Rows overwritten before the stream
  began are the ring's span shrinking, not loss, so they show as `start_seq` later than `from_seq` rather than as a
  `# lost` line.
- **The connection is the sender.** The stream runs on the connection's own thread through one cursor into the
  ring (`dev.vexelray.gui.recorder.Follower`), copying and writing what has arrived every 10 ms. A slow reader slows
  only itself. One that falls a whole ring behind gets a `# lost` line for what it missed. Nothing runs on the
  probe's thread. The other connections carry on meanwhile, and the stream needs no hand.
- **Ending.** With `for <ms>` (at most 600000), it ends when that has passed and ignores input until then. Without
  `for`, it ends when any line arrives, and that line is then answered as the next command, so `quit` ends both the
  stream and the session. A reader that goes away is noticed at the next write, which the idle line guarantees
  within 2 s even when the application is parked.
- **Loss means only the `# lost` lines.** A stream of some lanes leaves the other lanes' rows out, so its `seq`
  column skips numbers by design. `csvview` reads such a file but reports those skips as missing rows. The `# end`
  line's `lost=`, and the `# lost` lines, are the stream's real loss. `stream all` writes a file whose `seq` is
  gapless unless rows were really lost.

A real run against the gui demo (started as for the transcripts above, with `-Dautomation=7655`). One connection
streams for 1.5 s, while another clicks the panel button and settles. The middle of the stream is cut here; the
run printed 247 rows:

```
$ ottermate --port 7655 stream frame,gpu for 1500
ok stream lanes=frame,gpu from_seq=- start_seq=- oldest_seq=24747 head_seq=31651
seq,t_mono_ns,t_wall,thread,lane,kind,detail,frame
31660,10913348400,2026-10-17T22:37:34.576867100Z,vexelray-automation-5,frame,wake,injected input on Gui@2133c8f8,6
31661,10913375500,2026-10-17T22:37:34.576867100Z,vexelray-automation-5,frame,wake.post,nudging the OS message queue,6
31663,10913524800,2026-10-17T22:37:34.576867100Z,main,frame,wait for events,8.96s,6
31677,10915037600,2026-10-17T22:37:34.577867100Z,main,frame,before frame,1.41ms,7
...
33298,11290365100,2026-10-17T22:37:34.954206600Z,main,frame,frame.present,#29,29
33299,11290368100,2026-10-17T22:37:34.954206600Z,main,frame,loop.park,forever,29
# end rows=247 over=+10.913s..+11.290s lost=0 seq=31660..33299 why=for elapsed
```

The first rows are the click arriving: the other connection's thread posts a wake for injected input, and the
loop leaves a park of 8.96 s. Asking again with `from` replays the same stretch from the ring:

```
$ ottermate --port 7655 stream gpu from 31660 for 100
ok stream lanes=gpu from_seq=31660 start_seq=31660 oldest_seq=24747 head_seq=33308
seq,t_mono_ns,t_wall,thread,lane,kind,detail,frame
31920,10997220900,2026-10-17T22:37:34.660288700Z,main,gpu,dxgi wait,16.6us,12
31921,10997296900,2026-10-17T22:37:34.660288700Z,main,gpu,wait fence,63.0us,12
...
# end rows=85 over=+10.997s..+11.279s lost=0 seq=31920..33271 why=for elapsed
```

#### The Inspector link

The Inspector does not read the text stream. It reads the same ring as typed intrabuf records over elektro-Q, from
the module `vexelray-gui-inspector-link` ([flight-recorder.md](../plans/flight-recorder.md) §6). The automation
socket and ottermate do not depend on that module.

- **Where.** The host starts it next to the server (`InspectorLink.start(server, windows)`). The framework's driver
  and the gui demo both do, whenever the socket is on. It listens on a Unix domain socket beside the discovery
  file, `<app>-<pid>.sock`, and the discovery file says so in a `stream=uds:<path>` line. It uses a loopback TCP
  port (`stream=tcp:<port>`) when the path is too long for `AF_UNIX`. `-Dautomation.link=off` leaves it out.
- **What.**
  - `StreamOpen(lanes, fromSeq, snapEveryMs)` opens the stream, and `StreamOpened` answers it with the same facts as
    `ok stream`, or an `err`.
  - `RowBatch` follows every 10 ms. It carries rows with `detail` raw, and the `seq` range lost before them.
  - `Snap` follows on its schedule, with the loop's counters and the ring's.
  - `StreamClose` ends the stream. Leaving ends it too.
  - `Query(line)` asks any read verb in the socket's words. `QueryReply` carries the socket's text. A verb that
    drives is refused, because the hand stays the socket's. The Inspector asks `bus graph` this way once, on
    attaching.
- **How it behaves.** Each Inspector gets its own sender thread and cursor into the ring, so a slow one slows only
  itself. A send blocked for 2 s drops that Inspector.
- **The client.** The Inspector's end is `LinkClient`: `connect(discoveryFile)`, then `open`, `query` and
  `closeStream`.

#### The declared bus graph

The program's message graph, as its declarations state it: every part and the lane it runs on, every way each hears
a topic (a mailbox, an inbox, a job's request, a source's start and stop), what each sends, and each topic's kind. The
format, version 2, is fixed by the Inspector's contract
([vexelray-inspector docs/bus-graph.md](../../../vexelray-inspector/docs/bus-graph.md)). The Inspector draws its
graph and flows panels from it.

- **Where it comes from.** vexelray-framework's processor writes it as a `BUS_GRAPH` constant, its topic lines read
  off each topic's own constant when the wiring loads, and the generated wiring hands it to `BusGraph.declare(String)`
  at startup, the way the build identity reaches `Discovery.build`. `declare` refuses, at once, any text whose first
  line is not `# vexelray bus graph 2`. An application not built by the processor declares none.
- **How to read it.** `bus graph` is a diagnostics read. It answers `ok bus graph lines=<n>`, then the `n` lines as
  declared, header first, or `err no bus graph: <why>` when none was declared. The link answers the same verb as a
  `Query`. `BusGraph.text()` gives it in-process.

The reply's shape, cut short:

```
$ ottermate --app vexelray-inspector bus graph
ok bus graph lines=95
# vexelray bus graph 2
part component dev.sibarum.inspector.core.Bench lane=logic timer
...
sends dev.sibarum.inspector.core.ListRuns topic=dev.sibarum.inspector.core.Messages.Runs
topic dev.sibarum.inspector.core.Messages.Rows kind=edge
```

The rest of `bus` (the topic registry and the tap) is still `missing`, and `bus` alone or with any other word
answers so.

#### Hearing the program's messages

`await` waits on what an application *shows*: a landmark's name. A save that finished, the answer a job sent back,
a message one part sent another, are not shown anywhere, and a script waits on them by hearing their topic before
doing what provokes them, then waiting for the message (vexelray-framework docs/TODO.md, *One seam carries three of
the four differentiators*, ruled 2026-11-16: the reactive half of automation is the socket's, not a subscription in
the application).

```
> hear Saved
ok hearing dev.example.Messages.Saved capacity=256
> key CTRL+S
ok LEFT_CONTROL+S
> await heard Saved notes.txt
ok Saved[path=C:\work\notes.txt, bytes=1210]
```

- **Only a declared channel can be named.** The names are the `topic` lines of the bus graph (above), and the topics
  are the constants the generated wiring hands over beside it (`Hearing(bus, busGraph, topics)`, which the framework's
  `Driver` builds from `Shell.busGraph()` and `Shell.topics()`). A name is the payload's canonical name or any whole
  tail of it that picks out one: `Saved`, `Messages.Saved`, `dev.example.Messages.Saved`; case is asked about only
  when nothing matches as written. A name picking out several is refused, listing them; one picking out none is
  refused, naming the close ones (`did you mean dev.example.Messages.Saved?`). A topic the graph declares whose
  constant the wiring cannot see (not visible from the application's package) is refused, saying so.
- **One recorder a topic, bounded.** It holds 256 unread messages (`Hearing.CAPACITY`) and drops the oldest when
  full, counting them, so `heard` can say `dropped=<n>`. The subscription is atchung's inline one, and its body is
  only what a mailbox's enqueue does on the sender's thread: a lock, a store into a ring allocated when hearing began,
  and a count. A pumped mailbox would put the hand-off in atchung, but its lossy policies cannot say how many they
  dropped, and its others stop the application or make it wait on an agent. Rendering, matching and waiting run on
  the asking connection's thread.
- **A key narrows an addressed topic.** `hear <topic> <key>` on a topic whose messages each name a key (a state
  topic, or an edge declared with one) records only that key's messages, tested before they take room, as atchung's
  own `Inbox` filters. The key is compared as text. On a topic with no key it is refused. A topic is heard one way at
  a time: hearing it with another key is refused until `unhear`.
- **A message is its record's `toString`**, so nothing reflects. It is rendered when read, which for a record,
  immutable, is the text it had when sent. A line break in it is written `\n`, so no message can end a reply early.
- **Reading reads.** `heard` lists every unread message and reads them all; `await heard` reads its match and
  everything before it, and leaves what came after. A wait that runs out reads nothing, and says the latest message
  it passed over, so `heard` can show what came instead.
- **Process-wide, like the flight recorder.** What one connection began hearing another reads, so `ottermate hear X`
  and a later `ottermate await heard X` work as two connections. `unhear` stops one topic, or every one, and the
  framework's driver closes every subscription when it closes. None of these needs the hand or a window: they read.

| Verb | Reply |
|---|---|
| `hear` | `ok <n>` and a line per topic heard, `<topic> [key=<k>] unread=<u> dropped=<d>`; or `ok (hearing nothing)` |
| `hear <topic> [key]` | `ok hearing <topic> [key=<k>] capacity=256`, with `(already, <u> unread)` when it already was |
| `heard <topic>` | `ok <n> dropped=<d>`, then the `n` unread messages, oldest first. `unkeyed=<k>` too when a key could not be read |
| `await heard <topic> [text]` | `ok <message>` once an unread message contains the text, case-insensitively (any, with none); `err nothing heard on <topic> … within 30000ms` otherwise |
| `unhear [topic]` | `ok unheard <topic>, <u> unread discarded`, or `ok unheard <n>` for all |

A landmark named `heard` is shadowed by `await heard`; `await <window>/heard` still reaches it.

#### The loop's counters: `meter`, `wake`, `focus loop`

Three verbs read the frame loop's always-on counters (`LoopCounters`, [meter.md](../plans/meter.md) §2–§4), so a
render-on-demand claim is checked from a script with no code in the application. They need no probe and no window:
the counters are the loop's, kept whether or not anything reads them. Each connection has its own meter window and
its own override (`LoopVerbs`); nothing is reset, so two connections meter at once without disturbing each other.

- **`meter start|read|stop|<ms>`** opens a window (a second `start` is `err a meter is already open`), reads it, or
  reads and closes it; `meter <ms>` (1 to 600000) opens, waits on the connection's own thread, and closes. The first
  line is `key=value` pairs: `iterations` (passes begun), `drawn` (passes that asked a presenter for a frame) and
  `presented`, three numbers and not one; `gaps` and `gap_median_us`/`gap_p99_us`/`gap_max_us`, presented frame start
  to frame start, from the last 1,024 starts (`gaps=N(last)` when the window presented more); `wakes`, `coalesced`;
  `parks` by what bounded them (`forever`, `deadline`, `floor`, `ceiling`, `zero`); `focus` for the whole window
  (`on`, `off`, `mixed`, read from how many of its parks were decided with focus, `(simulated)` while an override held);
  `probe` and `log`, because they change the CPU and the gaps; and the layout work, every tree's, from
  `LoopCounters.layout()` (incremental-layout.md §S6): `layout_passes`, `laid_out` (nodes whose box a pass resolved),
  `measured` and `measure_hits` (measurements asked, and answered by a cache on the node), `text_hits` (line breaks a
  cache answered) and `shifted` (nodes a scroll moved with no layout). Then the CPU, from cycle counters
  (`ProcessCpu`, vexelray-os): `cycles` for the process, `cpu_core_pct_est`, a share of one core estimated from the
  counters' nominal rate (`nominal_mhz`, the processor's `~MHz`), and a table of the threads that spent anything, by
  native id and description, most first (twelve, then `more=`), with a `-` row for cycles no living thread accounts
  for. HotSpot names its Java threads in Windows, so they read by their Java names; the primordial `main` thread and
  some runtime threads have no description and read `(unnamed)`. A platform with no cycle counters answers `cpu=-`
  and `cpu_missing=`, never a tick-accounted figure. The reading itself is charged to the connection's thread
  (`vexelray-automation-<n>`): a Toolhelp snapshot of every thread costs tens of milliseconds, and it is in the table.
- **`wake [n]`** posts `n` (10, at most 100) bare `postWake` calls, each only once the loop is parked
  (`LoopCounters.parked()`) and at a random phase of its park, and watches 100 ms after each: `earned` (passes begun),
  `drawn`, and `latency_median_us`/`latency_p95_us`/`latency_max_us` from the wake to the start of the pass it earned.
  A bare wake carries no mutation, so render on demand earns exactly one pass and no draw. A loop that does not park
  within a second refuses the trial: `err the loop did not park within 1000ms`.
- **`focus loop [on|off|os]`** overrides what the loop believes about focus at each park, which decides whether the
  idle floor applies and nothing else, then wakes the loop so the next park is decided under it. The reply says it is
  simulated. It needs the control capability (it changes the application's policy) but not the hand. An override
  lapses to `os` when the connection that set it closes (`Commands.ended`).
- **`size`** ends with `focus=on|off`, what the loop believed at its last park, `(simulated)` while overridden.

A real run against the gui demo, unfocused (a background run), probe on:

```
$ ottermate --script idle.txt --launch mvn.cmd -q -pl vexelray-gui-demo -am compile exec:exec -Dautomation=0
> focus loop off
ok focus=off(simulated): the loop parks as if no window had focus; the windows themselves are unchanged
> meter 5000
ok ms=5050 meter=closed focus=off(simulated) probe=on log=TRACE iterations=0 drawn=0 presented=0 gaps=0 gap_median_us=- gap_p99_us=- gap_max_us=- wakes=0 coalesced=0 parks=- cycles=3.94e8 cpu_core_pct_est=2.71 nominal_mhz=2880 threads=12 more=9
thread  cycles  share  name
19516   1.39e8  35.3%  vexelray-automation-1
14252   9.57e7  24.3%  JVMCI-native CompilerThread0
27700   1.66e7  4.2%   (unnamed)
24956   1.42e7  3.6%   G1 Refine#0
...
-       6.25e7  15.9%  (no living thread: ended threads, and the readings' skew)
> focus loop on
> meter 5000
ok ms=5044 meter=closed focus=on(simulated) probe=on log=TRACE iterations=25 drawn=0 presented=0 ... parks=floor:25 cycles=6.10e8 cpu_core_pct_est=4.20 nominal_mhz=2880 threads=12 more=10
> wake 10
ok n=10 watch_ms=100 earned=1,1,1,1,1,1,1,1,1,1 drawn=0,0,0,0,0,0,0,0,0,0 latency_median_us=331 latency_p95_us=522 latency_max_us=522
```

Unfocused, the loop did not run once in five seconds; under simulated focus it ran the idle floor's five updates a
second and drew none of them; each bare wake bought one pass and no draw, a third of a millisecond after it.

#### Domain snapshots: `ledger`, `threads`

The flight recorder's per-domain verbs land as their upstream hooks do ([flight-recorder.md](../plans/flight-recorder.md)
§5, §8). Two have (`DomainVerbs`), and `gpu` has, over the ring; `bus`, `kron` and `heap` still answer
`err not available yet: ...`, and
`hello`'s `domain` line says which are there.

- **`ledger [n]`** reads atchung-probe's open/close ledger while the process runs (`Probe.ledger`, `LedgerSnapshot`):
  each kind's `opened`, `closed` and `live` since the probe started, then the `n` (10, at most 1000) longest-open
  resources with their lane, thread, when they were opened on the probe's clock and their age. The ledger exists only
  while the probe is on, and records no sizes, so the reply says `bytes=-` rather than print a zero. A kind whose
  `live` grows across two readings of the same workload is the leak.
- **`threads [ms]`** samples every native thread's cycles over `ms` (1000, at most 60000) through `ProcessCpu`, as
  `meter` does, with `core_pct_est` per thread and, for a Java thread whose name is unique, the JVM's state
  (`RUNNABLE`, `WAITING`, ...; `-` for a runtime or driver thread). Forty rows, most cycles first, then `more=`. The
  lane column the plan names needs vexelray-framework's lane gauges, which this socket cannot see, so the reply ends
  with an `unknown lane` line instead.

A real run against the gui demo, two seconds after start:

```
$ ottermate ledger 5
ok kinds=7 kinds_live=7 live=16 oldest=5 more=11 over=since_probe_start bytes=- (the ledger records no sizes)
kind                opened  closed  live
AtlasTexture        10      0       10
BoundStorageBuffer  1       0       1
DxgiPresenter       1       0       1
...
seq  opened   age_s  lane  thread  kind
1    +2.451s  2.0    gpu   main    AtlasTexture
...
$ ottermate threads 1000
ok ms=1050 threads=79 spent=23 cycles=3.56e8 cpu_core_pct_est=11.76 more=39
thread  cycles  core_pct_est  state          name
23844   1.40e8  4.62          RUNNABLE       vexelray-automation-1
24708   6.07e7  2.01          -              JVMCI-native CompilerThread1
14544   2.02e7  0.67          -              (unnamed)
...
11968   4.42e5  0.01          TIMED_WAITING  vexelray-caret-blink
...
unknown lane (vexelray-framework's lane gauges are not on this socket)
```

#### `gpu`

`gpu [since <mark>]` says where the GPU's time went, pass by pass (`Queries.gpu`, answering in a `GpuPasses`
record). It reads the late spans on the probe's `gpu` lane that are timed on the device itself: `pass <kernel>` for
each dispatch of a supirvast recorded run (`PassTimes`, on the compute queue) and `draw <technique>` for each
technique a `SampledTechniqueHost` records into a frame (`DrawTimes`, on the graphics queue). Each row carries its
length and `at=`, when it began on the rows' clock. The header gives each queue's time and how busy it was over the
stretch its passes cover; the table gives each pass's calls, total, mean, p95 and max, and its share of its queue,
the most time first. `since <mark>` starts after the last `mark` with that note, so `mark toss`, a shove, then
`gpu since toss` is the splash alone. The sums are kept as the rows arrive (`GpuTallies`), not read from the ring, so
a stretch can be any length; without `since` it is everything since the recorder started. The last 32 marks can be
asked about, an earlier one still after a later one, and p95 is to within about 2%. A run submitted before a mark and
told after it counts after it. Timing every pass is asked for, never on by itself, since it adds to the GPU's
work and writes a row for every dispatch: `gpu on` starts it in a running application, from its next submission and
frame, and `gpu off` stops it (`Probe.timePasses`); `-Dprobe.passes=true` starts the run with it on. Either needs the
probe's `gpu` lane (an automation run has every lane on), and `gpu on` says so when it is off. So `gpu on`, `mark toss`,
a shove, `gpu since toss`, `gpu off` times the splash and nothing else. A technique's draws are placed in time by a timed
compute context's calibration on the same device, so a window with no compute context shows none. The presenter statistics the plan once gave this verb are still to come.

```
$ ottermate gpu since toss
ok passes=3 since=toss over=+1.000s..+1.120s lost=0 compute_ms=71.00 compute_busy=63% graphics_ms=10.00 graphics_busy=10%
pass                 queue     calls  total_ms  mean_us  p95_us  max_us  share
pass p2g             compute   20     47.00     2350.0   3000.0  9000.0  70.1%
pass g2p             compute   20     20.00     1000.0   1000.0  1000.0  29.9%
draw SprayTechnique  graphics  20     10.00     500.0    500.0   500.0   100.0%
```

#### `diagnose`

`diagnose [since <mark>] [rule=threshold ...]` runs named rules over the ring (`Diagnoses`, answering in a
`Diagnosis` record) and lists what they find. It is the one verb that holds opinions, and keeps them in view: every
finding names where it is and the verb that shows the evidence, every rule is listed with the threshold it applied,
and a threshold is set per call with its unit (`frame-over-budget=8ms`). A finding is an `ok` fact, never `err`;
whether it fails a run is the caller's decision. `since <mark>` limits the rules to what came after the latest
`agent.mark` containing the note.

The nine rules of [flight-recorder.md](../plans/flight-recorder.md) §5 are always listed, so a rule that cannot run
is visible as one. Four run today:

| Rule | Default | Finds | See |
|---|---|---|---|
| `frame-over-budget` | `16.6ms` | frames whose `frame` span took longer, the worst first | `why <worst>` |
| `wake-drew-nothing` | `1` | at least that many frames woken by a wake that drew nothing | `why <first>` |
| `main-thread-stall` | `100ms` | silences no park covered (`gaps`' stalls) | `gaps <ms>` |
| `resource-leak` | `10` | kinds opened that many more times than closed over the span, from the ledger's `open`/`close` rows | `ledger` |

Five answer `unavailable:` with what they wait for: `not-idling-unfocused` (no row says what focus a park was decided
with; `meter` does), `mailbox-growth` and `message-storm` (the bus domain), `gc-during-animation` (no gc rows) and
`missed-vblank` (no row marks a vblank). A real run against the gui demo, a second and a half into the ring:

```
$ ottermate diagnose frame-over-budget=4ms resource-leak=3
ok over=+3.114s..+4.741s lost=0 since=- rules=9 ran=4 findings=3 more=0
rule               where                 what                                                         see
frame-over-budget  frames 1,2,3,4,5 +13  18 frames over 4ms; the worst took 599.0ms, most in present  why 1
wake-drew-nothing  frames 6,8,11,15,17   5 frames woken by a wake drew nothing (at least 1)           why 6
resource-leak      AtlasTexture          opened 4, closed 0 over the span: 4 more open (at least 3)   ledger
rule    frame-over-budget threshold=4ms
rule    wake-drew-nothing threshold=1
rule    not-idling-unfocused unavailable: the rows do not say which focus each park was decided with; meter's focus= and parks= do
rule    mailbox-growth unavailable: needs the atchung topic registry and tap (the bus domain)
...
rule    resource-leak threshold=3
```

#### Describing itself: `help <verb>`, `help --schema`

`help <verb>` gives one verb's forms, what it means, whether it reads or acts, the capability it needs and, for a verb
whose first reply line is `key=value` pairs, those keys. `help --schema` gives every verb as one line of JSON (JSON
Lines after an `ok verbs=<n> format=jsonl` line), from which an adapter can generate tool definitions
([flight-recorder.md](../plans/flight-recorder.md) §7). Both are answered by the server (`Schema`), so they need no
window. **The help text is the source**: forms and meanings are read from the same `HELP` lines `help` prints, so the
two cannot disagree; `needs` is the answer the server enforces (`Windows.lineNeeds`); `reply` lists keys only for the
instrument verbs and says `"text"` for the rest. A real run against the gui demo:

```
$ ottermate help meter
ok verb=meter does=reads needs=diagnostics reply=ms,meter,focus,probe,log,iterations,drawn,presented,gaps,gap_median_us,gap_p99_us,gap_max_us,wakes,coalesced,parks,cycles,cpu_core_pct_est,nominal_mhz,threads,more,cpu,cpu_missing
form    meter start|read|stop
form    meter <ms>
means   a window over the frame loop: passes, draws, gaps, parks by kind, wakes, CPU; start, wait ms (at most 600000) on the driver's thread, stop
$ ottermate help --schema
ok verbs=51 format=jsonl
{"verb":"tree","forms":["tree"],"does":"reads","needs":"control","reply":"text","means":"the addressable tree: ref, role, name, box"}
...
{"verb":"wake","forms":["wake [n]"],"does":"reads","needs":"diagnostics","reply":["n","watch_ms","earned","drawn","latency_median_us","latency_p95_us","latency_max_us"],"means":"n (10, at most 100) bare wakes, each while the loop is parked: what each earned in the 100 ms after it, and its latency to the pass it began"}
{"verb":"focus","forms":["focus loop [on|off|os]"],"does":"acts","needs":"control","reply":["focus","override"],"means":"read, or simulate, what the loop believes about focus (the idle floor only)"}
...
```

#### Capturing the last stretch of time: `capture`, `captured`

`capture [reach_ms] [note]` does what the `debug.capture` chord does ([export.md](../plans/export.md), *Capture*):
it writes a `capture` mark on the app lane (the span's end), freezes the ring's rows from the mark less `reach_ms`
(30000, at most 600000) up to the mark into a recorder of their own (`Recorder.freeze`, column copies, frame stamps
and causes kept), and takes this window's `tree` at that moment. Nothing written afterwards can lap the frozen span,
and every ring query answers on it as on the ring. One capture per process, shared by every connection; a second
replaces the first and says `replaced=yes`. `captured` says what it holds without taking one. Both are diagnostics.

The reply: `capture=<n>`, `rows`, the span read (`over=`, `lost=`), `mark`, `reach_ms`, `cut_ms` (how much of the
reach the ring had already lost: non-zero only once it has wrapped), `frames`, `window`, `tree_lines`, `note`. A real
run against the gui demo, the verb and then the chord:

```
> capture 5000 by the verb
ok capture=1 rows=35704 over=+2.920s..+4.651s lost=0 mark=+4.651s reach_ms=5000 cut_ms=0 frames=17 window=main tree_lines=1427 note=by_the_verb replaced=no
> key CTRL+SHIFT+E
ok LEFT_CONTROL+LEFT_SHIFT+E
...
> captured
ok capture=2 rows=36201 over=+2.920s..+4.736s lost=0 mark=+4.736s reach_ms=30000 cut_ms=0 frames=17 window=main tree_lines=1427 note=chord replaced=no
```

**The chord is the host's to declare**, in a debug run only: `Windows.capture(reachMs, note)` is what it calls.
The gui demo declares `debug.capture` (Ctrl+Shift+E) when its launch asked for a socket and the recorder is on, and
copies on a thread of its own, so the capture lands a moment after the key (as above, `captured` after a `settle`
can still see the previous one). vexelray-framework's debug run does not declare it yet.

#### Exporting a capture: `export`

`export <path> [from <seq> to <seq>] [--text]` writes the capture as one zip a person or an agent can read cold
([export.md](../plans/export.md), *Export*; `ExportZip`). A directory (or a path ending in a separator) gets
`<app>-<time>.zip` inside it; `from`/`to` narrow it to part of the span; the zip is written beside its name and moved
into place, so a reader never meets half a file. It needs the control capability, since it writes where the caller
says, but not the hand. Everything in it is computed from the capture alone:

| File | What |
|---|---|
| `summary.md` | Read first: the run (OS, Java, presenter, protocol), the span and its loss and how much of the reach was gone, frame times p50/p95/p99/max, stalls, `diagnose`'s findings, then **writes by cause** (the cause's kind and source, the `@Trace` sites it passed through, writes/s, % unchanged, % laid out), **layout causes**, **topics by rate**, **what could not slow**, and **writes with no cause, by thread** |
| `rows.csv` | The span as correlation-log lines, frame and cause last |
| `log.txt` | The span's log records, from their `app` rows, each with its cause |
| `sites.txt` | The `@Trace` sites the span's rows name, resolved by its `trace.site` rows |
| `tree.txt` | The tree at the mark; every quoted text replaced by its length unless `--text` |
| `frames.txt` | `frames worst 20`, then `why` for the worst five |

A real run against the gui demo, after Ctrl+Shift+E:

```
> export C:/.../exp/
ok export=C:\...\exp\vexelray-20261121-021911.zip bytes=403874 rows=36365 capture=1 files=6 text=redacted narrowed=no
```

and the head of its `summary.md`'s first table:

```
| cause | via | writes/s | unchanged | laid out |
|---|---|---|---|---|
| timer | - | 3072.2 | 12% | 68% |
| command automation.command | - | 147.9 | 43% | 0% |
```

Not in it yet: the build stamp, the GPU and scale (no row records them), the dilation and what could not slow
(export.md M4), each said so in `summary.md` rather than left out.

### The protocol

One command per line in; one reply out, terminated by a line containing only `.`. Replies begin `ok` or `err`,
so a script can branch on the first two characters without parsing anything.

```bash
printf 'find Save\nclick save\nsettle\nshot after.png\n' | ottermate --script -
```

The client is `vexelray-gui-automation-cli` ([automation-cli.md](automation-cli.md)); it is worth using
rather than `nc` even where `nc` exists, because it carries the verdict in its exit status — an `err` reply
fails the run. Anything that can open a loopback socket and read to a `.` speaks this, which is the point of
a terminator rather than a length, but a caller that reimplements the frame also reimplements deciding
whether the run succeeded.

| Command | Meaning |
|---|---|
| `tree` | The joined semantic + layout snapshot as an indented outline: ref, role, name, `@landmark`, box, plus `clipped to […]` / `offscreen` / `hidden` / `focused`. A collection that declares its count says `count=N realized=a..b` (or `realized=none`, or `realized=k in a..b` when the indices have a hole), and each item `index=i` and `level=l` where declared: a virtualised list's rows are a window, and this is how a line says so (semantic-read-model.md §8). `find` lines carry the same words. |
| `find <text>` | Refs whose role, name or landmark contains the text, case-insensitively. Given a selector (one with a sigil: `find button ~"save"`), every node it matches, each with the selector that names it alone (`try:`). |
| `get <target> [key]` | A node's published facts, one `key value` line each in a fixed order (`role name landmark text caret selection box visible clipped content scroll focused editable disabled held focusable count index level in`); with a key, its value. A fact no read-model publishes (`unclip`, `selected`, ...) is refused, naming what would carry it. Protocol 1.10, [otter.md](../plans/otter.md) §3.3. |
| `expect <target> <state>`, `expect <target> <key> = \| != \| ~ <value>` | `ok`, or `err expected ..., was ...` with the node's box and visible part. States: `exists`, `absent`, and every filter state. Reads the current frame and never waits. §3.4. |
| `look [target] [cols <n>]` | The visible text on a character grid (120 columns), each line cut where the layout cuts it, landmarks boxed, focus `>...<`. Text only. Protocol 1.11, §3.5. |
| `where` | Where the pointer is now. |
| `go <landmark>` | The framework's own navigation: reveal whatever conceals it, scroll it into view, focus it. Given a selector, its node's landmark. |
| `move <target>` | Travel there. Hover happens on the way, and is recorded. A target is `x,y`, a ref (`41`, `#41`), a landmark (`save`, `@save`, `window/landmark`) or, since protocol 1.9, a selector: `button "Save"`, `~"part of a name"`, `row:2 in @list`, `[focused]`, `... in window "Preferences"` ([otter.md](../plans/otter.md) §3.2). A selector names exactly one node, in whichever window has it, or answers `err` listing each candidate with the selector that picks it. `drag <from> to <to>` and `drag <from> by <dx>,<dy>` (em unless `px`) end on a node or at a distance; `await <selector> exists\|absent` waits for one or none, across windows. |
| `click` / `rightclick <target>` | Travel there, then press and release. |
| `drag <target> <target>` | Press, travel, release, and put down: under the default `DragRelease.KEEP` a release keeps the carry in hand (transfer.md §13), so `drag` then clicks where it let go, as a hand would. `down`/`up` do not, so a latched carry can still be photographed. |
| `down <target>` / `up [target]` | A drag held open: travel there and press; then `move` and `shot` as often as wanted; then let go, where the pointer is or after travelling. `drag` is over before anything could photograph it, and the middle of a gesture — a card half-carried, a gap half-open — is often what needs looking at. |
| `scroll <target> <dx> <dy>` | Wheel notches there. |
| `touch <target> <n> <dx> <dy> [scale] [turn] [ms]` | `n` fingers on the touchpad, the pointer there: they land in a ring, then over `ms` (200) their centre moves `dx`, `dy` mm, their spread grows by `scale` and they turn `turn` degrees, and they lift. A swipe is `touch @x 3 -30 0`; a pinch, `touch @x 2 0 0 2`. Published as the touchpad's driver path publishes contacts, so the recognizer, the dispatcher's claims and the widget are all exercised. |
| `tap <target> <n> [times]` | `n` fingers touch down together and lift without moving, `times` over (once by default; 2 is a double tap). |
| `type <text>` | One code point at a time, through the ordinary character channel. |
| `key <NAME>`, `key <MOD+...+NAME>` | Press and release a named `Key`; or a chord (`key CTRL+SHIFT+W`): each modifier's left-hand key down in the order written, the key down and up, the modifiers up in reverse — the dispatcher derives what is held from the modifier keys it has seen go down, so this is how a chord reaches a claim. Modifiers `CONTROL`\|`CTRL`, `SHIFT`, `ALT`, `SUPER`\|`META`\|`WIN`\|`CMD`, any case. A modifier `keydown` already holds is left held. |
| `keydown <[MOD+...+]NAME>` / `keyup [MOD+...+NAME]` | Hold keys across commands: `keydown SHIFT`, then `click`, `key` or `shot` as often as wanted, then `keyup SHIFT`. `keyup` releases in reverse; alone, it releases everything held. Refuses a key already held (down) or not held (up) before touching anything. The reply ends `held: <keys>`. **Everything held is released when the hand is let go** — `quit`, a dropped connection, `hand release` — last pressed first. A held non-modifier key auto-repeats as a real one does (the dispatcher's own repeat). |
| `settle` | Wait for the loop to catch up with everything published so far, and any animation to finish. |
| `await <landmark> <text>` | Wait until that landmark's name contains the text — how an application's own readiness is waited on. |
| `await <landmark>` | Wait until a node with that landmark exists (hidden counts), and answer `ok <ref> "<name>" @<landmark>`. The first wait of a scene, where `settle` straight after launch can answer before the tree is built. Same 30 s bound and refusal as the form with text. |
| `shot [path]` | PNG of the window this driver is attached to: its tree presented, then that frame read back from the presenter's image, so it is the screen's pixels, not a second drawing. Not the desktop compositor's: the window border and anything the compositor does are outside it. Clears the target, waits for the file, `err` if none arrives. |
| `record <path.mkv>` / `record stop` / `record` | A video of the window this driver is attached to, from its presenter's frames as they are shown: the camera's *Record video to file…*, told where instead of asking (`WindowRecording`). `record <path>` answers once frames flow, with the canvas every frame is drawn on (the monitor's usable area); `record stop` answers once the file is whole, with its size; `record` alone says what is recording. One recording per process, so a person can stop from the camera what a script started. `err` when no module records video (`vexelray-codec-record` is the one that does). |
| `size` | The window's pixels, zoom, dpi and em, in one line. |
| `zoom [factor]`, `dpi [factor]` | Read, or set and wait for layout. Answer with the value the window *became*, and say when a clamp changed it. |
| `resize <w>x<h>` | Size the drawable area — pixels, or em with a unit (`46emx30em`), which an em resolves at the zoom and density in force. Answers with the size reached. |
| `hide`, `show` | Take this window off the screen, as the application's `hide()` does; bring a hidden window back. Answer `ok hidden` / `ok shown`, or `err` when there is no window. |
| `close` | Ask this window to close by the route its close button takes, which no click can reach: the button is the system's. An application that guards its close is asked first and may keep the window, so the answer is `ok close asked`, or `err` when there is no window; `await` what follows. Closing the main window quits. |
| `windows`, `window <name\|n>` | List the application's open windows; choose the one the other verbs act on (default: the main one). Each window has its own driver. A window a modal dialog blocks says `blocked-by=<name>` and the dialog says `modal`; acting on a blocked window is refused, as the OS refuses a person, and reading it still works (protocol 1.12). |
| `log [logger] [level]` | Read how much is logged and where the file is; or set a level for both sinks, or for one logger and everything beneath it. To the running process only. A driven run is already the loudest mode (`TRACE` file, probe on) — see `atchung/docs/logging.md`. |
| `mark <note>` | Write a row into the correlation log saying *why*. Changes nothing else. |
| `hand`, `hand take`, `hand release`, `hand give <message>` | Who holds the hand (a connection, or the person) and which connection this is; take it if free; let it go; offer it to the person of a background run from its tray, without taking the foreground. While the person holds it, driving verbs and `settle` wait and answer `pending ...`, and the hand comes back marked stale ([check-in.md](../plans/check-in.md), protocol 1.14). See *Many observers, one hand* above. |
| `hello` | The protocol version, this process, what this socket `serves=`, its connections and the hand; then the windows, the probe, the recorder and each domain, present or `missing(...)`. See *Finding a running application* above. Answered on every socket. |
| `bus graph` | The program's declared message graph, `ok bus graph lines=<n>` and then its lines, or `err no bus graph: <why>`. See *The declared bus graph* above. |
| `hear [topic [key]]`, `heard <topic>`, `await heard <topic> [text]`, `unhear [topic]` | Record a declared topic's messages from now on, read them, wait for one containing the text, stop. See *Hearing the program's messages* above. |
| `meter start\|read\|stop\|<ms>` | A window over the frame loop's counters: passes, draws, presented gaps, parks by kind, wakes, focus, and CPU by native thread from cycle counters. See *The loop's counters* above. |
| `wake [n]` | `n` (10) bare wakes, each while the loop is parked: passes and draws each earned in 100 ms, and the latency to the pass it began. |
| `focus loop [on\|off\|os]` | Read, or simulate, what the loop believes about focus (the idle floor only); lapses when the connection closes. |
| `ledger [n]` | The probe's open/close ledger: each kind's opened, closed and live counts since the probe started, then the `n` (10) longest-open resources with lane, thread and age. No sizes: the ledger records none. See *Domain snapshots* above. |
| `threads [ms]` | Every native thread: cycles over a sample of `ms` (1000), an estimated share of a core, and the JVM's state for a Java thread. See *Domain snapshots* above. |
| `diagnose [since <mark>] [rule=threshold ...]` | Named rules over the ring: each finding names where and the verb with the evidence; every rule listed with its threshold or why it cannot run. See *`diagnose`* above. |
| `gpu [since <mark>]` | Where the GPU's time went, pass by pass: calls, total, mean, p95, max and share of its queue, from the device-timed `pass`/`draw` spans on the `gpu` lane, while timing is on. See *`gpu`* above. |
| `gpu on` / `gpu off` | Time each GPU pass and draw on the device from the next submission and frame, or stop (`-Dprobe.passes=true` starts a run with it on). Needs the probe's `gpu` lane. |
| `bus`, `kron`, `heap` | Not built yet: each answers `err not available yet: <verb> needs <what>`, in the words `hello`'s `domain` line uses. |
| `recorder` | The flight recorder: rows held, the span they cover, loss, row rate, frame range, lanes on. See *The flight recorder* below. |
| `rows [--lane L] [--kind K] [--thread T] [--grep S] [--frame N] [n]` | The last `n` (50) matching rows from the ring, as correlation-log lines with the frame stamp last. |
| `gaps [ms]` | Silences between frames of `ms` (100) or more, each judged against the park before it — `csvview --gaps` over the ring. |
| `frames [last N \| worst N \| since <mark>]` | One line per frame: start, time taken, slowest stage, what woke it, drawn, presented, park. Default `last 20`. |
| `why <frame>` | One frame explained: what woke it, time per stage, layout passes, bus traffic, the park after; ends with a `see` line. |
| `stream [lanes\|all] [from <seq>] [for <ms>]` | The rows as the recorder takes them, written as they happen: correlation-log lines with the frame stamp, `# lost` and `# idle` lines between, `# end` last. Without `for`, until any line arrives. See *Streaming the ring* above. |
| `capture [reach_ms] [note]`, `captured` | Freeze the last `reach_ms` (30000) of the ring and this window's tree, as the `debug.capture` chord does; say what the capture holds. See *Capturing the last stretch of time* above. |
| `export <path> [from <seq> to <seq>] [--text]` | Write the capture as one zip: `summary.md`, `rows.csv`, `log.txt`, `sites.txt`, `tree.txt`, `frames.txt`. See *Exporting a capture* above. |
| `help`, `quit` | The list; and end the session. |
| `help <verb>`, `help --schema` | One verb's forms, reply fields, whether it reads or acts and the capability it needs; or every verb as one line of JSON. See *Describing itself* above. |

**Two ways to name a node, and the difference is durability.** A **ref** is a node id: minted per run, resolved
to a box at the moment of acting — never a coordinate read a frame earlier, which is the classic automation
flake and cannot be retried, because the click has already landed. A **landmark** (`Gui.landmark(name, node)`)
is the name that still means something tomorrow, and unlike an id it can be *navigated* to, so a concealed
target is revealed rather than refused. `tree` and `find` show it as `@name`. Anything written down — a script,
a recorded session — should say the landmark.

**A target is resolved to where it is, not to where it was put** — the centre of `NodeLayout.visibleRect`, its
box less every clip its ancestors impose. The two differ exactly where automation is hardest: a virtualised
list keeps rows it has scrolled past, lays each out where its index says, and a row above the window has a rect
whose every pixel belongs to the sticky header drawn over it. Aiming at that rect sorted a table this driver
had been told to select a row of, and answered `ok` — the one outcome an instrument may never produce.

So a target that cannot be reached where it is gets the same answer as a concealed one, because there is only
one answer worth giving: **reveal it, or refuse and say why**. A landmark is navigated to (`go` scrolls it into
view) and then rechecked once the frame carrying that scroll has been published; a node with no landmark is
refused, naming which kind of unreachable it was — `is not visible`, `has no laid-out box`, `is scrolled out of
view`. A row half out of the window is neither: it is clicked on the half that is there.

**What `settle` does and does not promise.** It waits until the loop owes nothing (`Seams.frameOwed`): the wake,
the frame that took it until that frame has published, and every handler the frame dispatched until it has
returned, so a click's own handler, which posts its mutation after the frame that dispatched it, is waited for
too. It is woken by the debt being paid, not by a layout commit, because a frame that changed nothing publishes
nothing (2 s, then `err did not settle`, unless the timeline is busy: a tween owes the next frame at every step, so
motion longer than 2 s keeps the loop owed, and that debt is the timeline's to wait for). Then, when the host handed over a `Timeline`, it waits for the
timeline to go quiet (10 s; a repeating cue is named rather than waited out), and for the loop once more. So it
is exact about the frame loop, its handlers and the clock, and never a sleep. It cannot see work the
application started for itself, on `Gui.async` or a thread of its own: that is not the loop's debt, unless the
host counts it into the `Timeline`, which is the host's whole declaration of "not quiet yet" and not only a clock.
`vexelray-framework`'s driver counts its jobs and its undelivered logic-lane messages there, so a capture after a
request waits for the answer to land. An agent needing "the application has finished thinking" past that has to
wait on something the application names.

**`ok` from `settle` does not mean the window has stopped changing.** It means nothing counted is owed at the
instant it looked. An application whose work comes back on a timer of its own (a metronome, a poll, a live readout)
is quiet in the gap between two beats, and `settle` answers `ok` there; a `shot` after it photographs the window
mid-change, which is the flake `settle` exists to remove. So **a photograph of an application that does not go
quiet wants a landmark to wait on**: `await <landmark> <text>` for the state the picture is meant to show, which is
what every assertion in the framework's long-running witness does. A host that can count such a timer should, so
that `settle` refuses by name after its 10 s as it does a repeating cue, rather than answer `ok` early.

**`await` is how it waits on that**, and deliberately without an application-specific hook. An accessible name
is published for every node and a landmark is already the durable way to say *which* node, so an application
declares readiness by writing it down where it is legible — a landmark whose name says what state it is in —
and `await <landmark> <text>` blocks on the layout commit signal until it does. The rejected alternative was a
readiness predicate supplied by the host, which would have made each application's synchronisation a private
arrangement with `Automation` instead of a fact in the read-model that `tree` and `find` can already see.

**`shot` waits for the picture, and can fail.** `WindowControls.capture` is asynchronous and cannot report, so
a `shot` that replied on return said `ok` for a minimized window, for a host whose capture sink does nothing,
and for a write that failed to `System.err` where no agent on a socket can see it — §6's exact prohibition, on
the one command whose entire value is that its answer can be looked at. It now deletes the target first (a path
photographed earlier in the session already holds a complete PNG, and "wait for it to appear" would be
satisfied instantly by the previous run's picture), then waits for the file, which is sound rather than a sleep
because `GuiWindow.capture` writes beside the path and moves it into place for precisely this consumer.

Main-thread discipline: `shot` posts to `GuiApp`'s existing `tasks` queue via `WindowControls`. Reads post
nothing — snapshots are lock-free by design — and input goes on the bus, so no command touches GUI-thread state.

**And putting input on the bus is not enough on its own**, which is the one place the "nearly free" story in §1
has a cost. A host loop that parks when nothing is looking at the window has three reasons to wake, and injected
input is none of them: it is not a mutation, no clock has run out, and no OS event arrived carrying it. So the
publish succeeds, every command answers `ok`, and nothing happens — no click lands, no key is typed, the tree
never changes — until any real event arrives and it all comes right at once. That presents as *the application
ignoring the clicks*, which is a bug hunt in the wrong program entirely. `Gui.wakeForInput()` is the fix and it
is deliberately named for its caller's situation rather than made general: an application never needs it,
because everything an application does to a tree goes through a mutation, and a mutation already wakes the loop.

---

## 6. What makes it trustworthy

An instrument used to troubleshoot other bugs must not have interesting failure modes of its own.

1. **No second input path.** Injection is the production path. There is no mode to drift.
2. **No polling for readiness.** `settle` is exact, off a counter the framework already publishes. Automation
   flakiness is overwhelmingly "slept long enough?" — that failure mode is structurally absent here.
3. **No synthesized consequences.** Hover, enter, leave, focus and repeat are all *provoked*. The module
   publishes only what a device backend publishes: motion, buttons, keys, wheel.
4. **Deterministic paths.** Same inputs, same event sequence, every run.
5. **Detectable loss.** `seq` gaps.
6. **Self-describing runs.** The CSV records the agent's own commands in the same order as their effects, so a
   run can be read back without the transcript that produced it.

---

## 7. Window instruments: the same tool, driven by hand

An agent is not the only thing that wants to screenshot a window or record what happened in it. A person
troubleshooting wants exactly that, on the window in front of them, without a socket or a CLI. So the same
capabilities surface as **instruments in the title bar** — and where they live is a design decision, not a
placement one.

### Chrome belongs to the framework

The app menu, the badges and the window controls are window chrome, and chrome belongs to whoever owns the window.
An application contributes **identity** there — its title, and an icon only as identity — and never a button.

This is what makes a utility free everywhere. The moment one app puts its own button in the caption, the strip
is app-addressable, and no framework instrument can rely on the space existing or on its meaning being the same
from one window to the next. "Screenshot this window" is only free if the framework owns the place it lives.

An application's own commands go in **its menus** (`TitleBar.menu`): a menu bar after the lockup, the place a desktop
application's menu bar has always been. They never reach the caption's slack, the badges or the window controls, so
those still mean the same in every window. *Ruled 2026-11-03 by the author, with VexelRay IDE's Run menu as the
witness; until then an application had no controls in the bar at all, and its commands lived over its content.*

### Four zones

```
[ lockup | app's menus | title | caption (flex, DRAG) | badges | window controls ]
```

- **lockup** — the application's identity: its mark and its name as a logo (`TitleBar.icon`, `TitleBar.wordmark`),
  one target that opens the **app menu**. Under the pointer a plate lifts behind it and the logo takes the accent; a
  colour change, so nothing appears or grows. The menu is the framework's: an About line (`TitleBar.onMark`, which
  `vexelray-framework` uses for the About window), then each instrument's section. The lockup is
  `WindowRegion.INTERACTIVE` only while the menu has a line, and a script reaches it as the landmark `titlebar-mark`.
  An application gives its logo while it builds its tree, as identity; the framework sets the name in the theme's
  type on any bar still without one.
- **app's menus** — the application's own (`TitleBar.menu(name, label, Menu)`), in the order first declared, each a
  label that wears the lockup's plate and accent under the pointer and hangs its `Menu` from its lower left. A `Menu`
  is data, each item a message to send, declared again when its facts change; `TitleBar.open(name)` drops one from a
  key. One that is empty stays, greyed and caption. A script reaches each as `titlebar-menu.<name>`, and its items as
  any menu's are (`menu.<label>`).
- **title** and **caption** — what the window shows, then the flexing drag region, still `WindowRegion.DRAG`.
- **badges** — an instrument's button stands here only while its state must be seen without asking (a recording, a
  debug run), each `WindowRegion.INTERACTIVE`, with the gaps between them left draggable exactly as the caption
  buttons already manage.
- **window controls** — minimize, maximize, close. Rightmost, and maximize keeps `MAXIMIZE_BUTTON` so the
  platform's own snap affordance still works.

*Until 2026-11-02 every instrument was a button in a strip at the right. The strip read as out of place beside the
window controls, and each new tool widened it; the app menu holds them all, so the bar's right end is the window's
controls and whatever is going on now.*

### Registered, never enumerated

An instrument is a value — mark, tooltip, role, action, and the icon its line wears — contributed to a registry that
`TitleBar` renders without inspecting. Each is a section of the app menu (`WindowInstrument.section`): its menu's
lines, or one line of its icon and tooltip that runs its action. `TitleBar` branches on nothing, so the automation
module can add its own without `TitleBar` knowing it exists. It does: `WindowInstrument.automation` puts *Restart in
debug mode* in the menu, and in a debug run `WindowInstrument.debugging` heads its section *Debug run* with the
ports, and stands at the right as the bug with its lamps (role, and landmark, `instrument-automation`) the whole run
long. The menu's items are landmarks by what they say (`menu.restart-in-debug-mode`), so a script can choose one:
`click titlebar-mark`, then `click menu.restart-in-debug-mode`. A line that is a setting (`Menu.Builder.toggle`, `.radio`) has the role `menuitemcheckbox` or `menuitemradio`, and while it is on its mark has the role `checked`, so `tree` says where it stands. The menu is handed the window's own
`WindowControls`, as an action is, so what it does is to the window it was opened in.

**The menu is drawn as a card** (`ContextMenu`, every context menu's presenter): a section can open with a heading
(`MenuSink.heading`, small capitals), each line wears its icon, a line about something going on now
(`MenuItem.current`, *Stop recording*) is edged in the accent, and the panel fades up as it opens and out as it
closes.

**The camera records, where something can.** `SaveScreenshot.instrument()` is the plain screenshot line, unless a
`WindowRecorder` is on the class path (`vexelray-codec-record` puts one there). Then it is `WindowInstrument.camera`,
a *Capture* section: `menu.take-screenshot`, and `menu.record-video` (a save dialog, then `WindowRecording.start`)
or, while a recording runs in any window, `menu.stop-recording` first. While recording, the camera stands at the
right of every window's bar with its lens filled, a shape and not a colour, through `WindowRecording.LIVE`, and its
click opens the same section. Frames reach the
recorder through `WindowControls.tap`, the presenter's `FrameTap`, so a recording never causes a frame and never makes
one wait. The recording ends with its window: `GuiWindow.close` finishes the file once the presenter has handed over
its last frames. A
contributor that arrives after the framework's tools appends to `TitleBar.instruments()` and states the whole strip
again, so nobody replaces anybody else's button. The same shape `WindowControls` already
has: the bar commands an interface and knows no implementations.

### Three constraints

- **Never revealed on hover.** A badge comes and goes with the state it shows, never with the pointer, and the
  app menu is opened by a click. Nothing in the bar may appear, move or grow under the pointer.
- **Marks, not glyphs.** The primary atlas carries no camera or record symbol, so instrument marks are `Picture`
  geometry, which also stays crisp under zoom. They are drawn on `CaptionGrid` — the same unit, the same single
  pixel-snapped stroke, the same 16 × 12 unit envelope as the window controls, which `TitleBar` now draws the same
  way — so the strip reads as one hand. Every button paints through one path: secondary ink at rest, full ink on
  a rounded plate under the pointer, the danger colour on close.
- **Windows an instrument opens are readable too.** They take Ctrl+= / Ctrl+- / Ctrl+0 (`ZoomKeys`), and open at
  the zoom of the window they were opened from, at the size that zoom implies.
- **Opt-in per window.** A shipped application must not carry a macro-record button it never asked for. The
  framework supplies a default set; a `WindowSpec` may take fewer, or none. Free to *enable* — not present
  unconditionally.

### Why this shapes A0

The screenshot instrument is A0's first consumer, and it settles A0's scope: capture is **per-window**, not
main-window-only. Building it for the CLI alone would have produced a method on the application that then had
to be widened. Each window owning its own bar means each instrument captures its own window.

**That took one seam more than this section originally claimed, and the gap was silent.** `GuiWindow.capture`
existed and was simply unreachable for a popup: a bar built its own `WindowControls` from the `NativeWindow`
it was handed at `onCreated`, and a native window cannot photograph itself — so `WindowControls.of(window)`
bound a capture sink that did nothing, and the host wired a real one for the main window only. Every other
window had a screenshot button that neither worked nor complained, which is the exact failure this document
spends §6 arguing against. The controls are now handed down *by the host* through `WindowSpec.onControls`:
only `GuiApp` owns a window's render bundle, so only `GuiApp` can make working controls, and nothing else is
allowed to try.

Macro-record lands later for the same reason it belongs here at all: recording a macro *is* the input stream
§4's log already records, and playing one back *is* §2's path synthesis. The person and the agent drive the one
instrument, which is the strongest available guarantee that what the agent synthesizes matches what a hand does.

## 8. Milestones

- **A1 — `SemanticSnapshot`.** The read-model, published from the compute phase, joined by id and version;
  architecture-guard rule added. **The bulk of the work, and owed to C4 regardless.** *(Landed — see
  reference/semantic-read-model.md. Widget and demo roles landed with it.)*
- **A0 — Live capture.** Capture on the running app, **per window** (§7), posted to the `tasks` queue so it
  happens on the main thread inside the frame loop. Keep or delete the static per its remaining CI value.
  *(Prereq for `shot` and for the screenshot instrument.)*
- **A2 — The writer.** *(Landed: `probe.format=csv` in atchung — `seq`, two clocks, one row per physical line.)*
  Core, input and frame-loop events instrumented — including the unconditional `frame.present` heartbeat and
  `loop.park`, without which a stall is indistinguishable from an idle window.
- **A3 — Virtual cursor + paths.** *(Landed: `vexelray-gui-automation`, `Cursor` — stateful, stepped at 125Hz, real-time paced, `move`/`click`/`drag`/`scroll`.)*
- **A4 — Protocol + CLI.** *(Protocol landed: `Automation` + `AutomationServer`, a loopback line protocol. `go` reuses the framework's own navigation, so a concealed target is revealed rather than refused. `csvview` in atchung-probe.)*
  **The CLI half landed later**, in `vexelray-gui-automation-cli` — `ottermate`, an empty-dependency-block client
  that attaches to a running application or launches one and reads the port off its own output, and whose
  exit status is the verdict. It was missing for long enough that the usage example above was the format's
  documentation rather than a runnable command, and an agent needing a picture rebuilt the protocol in
  PowerShell from these notes. Designed in [automation-cli.md](automation-cli.md), together with the
  retirement of per-application `--capture` that it unblocks. That retirement has happened: the calculator's on
  2026-09-10, ahead of the `zoom` and `resize` verbs of its §5 (its §6 records the cost), and
  `vexelray-framework`'s template on 2026-09-30.
- **A6 — Clipping, found by driving a real table.** *(Landed: `NodeLayout.visibleRect` + `Clip` in core;
  reveal-or-refuse in `Automation.target`; `table` / `row` / `columnheader` / `columngrip` / `rowgroup` roles on
  `Table` and `list` / `listitem` on `ListView`.)* The driver clicked a ref for a row a hundred thousand-row
  table had scrolled past, hit the header drawn over it, sorted the table, and said `ok`. Two gaps, one session:
  a virtualised table was an anonymous box tree with no way to say "row" or "the Name column", and the geometry
  read-model published where a node was put with nothing to say none of it was on screen.
- **A5 — Prove it.** *(Landed: `HoverPathDiagnosisTest`.)* A hover-path bug diagnosed from the CSV alone.
  The bug is **planted**, and that is stated rather than glossed over: the historical one is not in the tree to
  reproduce, so the test plants one of the same class — a control that resizes on hover, which this framework's
  own UX rule forbids — and proves the log explains it. An instrument that cannot diagnose a defect placed in
  front of it certainly cannot diagnose one nobody placed, so passing this is **necessary and not sufficient**.
  The sufficient version is a real application nobody has instrumented for the occasion; the calculator is the
  obvious first one.

## 9. Non-goals

An MCP server (the CLI is drivable today; MCP is a later wrapper, not a dependency). Visual diffing or image
assertions. Recording and replaying human sessions. Multi-peer fan-out. Making automation a supported product
feature of the framework — it is a development instrument that happens to be built from published contracts.

## 10. No new debt

Explicitly, this module may not: add a second input path; duplicate any part of the layout read-model; build a
bespoke logging framework beyond the one writer described in §4; introduce a sealed switch or a throwing default
over node kinds; or reach into `RetainedNode` or any GUI-thread state from outside the compute phase. If a
requirement here resists those constraints, that is a design finding about the framework, and it gets solved
there — not worked around in the instrument.
