# Flight recorder: the automation socket as an instrument panel

Status: **In progress. §9 steps 1–5 landed 2026-10-17: the live sink (atchung), `LoopCounters`, the recorder and its verbs, many observers and one hand, and both forms of the stream (5a text, 5b the Inspector link over elektro-Q). Step 6 (meter.md's verbs) landed 2026-11-20 but for retiring the witness; step 7 in part (`ledger`, `threads`; `bus`, `kron`, `gpu`, `heap` wait for their hooks); step 8 (`diagnose`) 2026-11-20; step 9 (`help --schema`, no MCP adapter) 2026-11-20.** This plan extends the automation socket
([automation.md](../reference/automation.md)) so a running application can report what its frame loop, bus, clock,
GPU and threads are doing, both to a person and to an agent. It is the first step on the
[Inspector](../../../vexelray-inspector/docs/roadmap.md) roadmap. It folds in [meter.md](meter.md): that plan's
verbs, counters and CPU readings become part of this one unchanged. meter.md stays the specification for them, and
§9 here replaces its order of work.

There are four additions:

1. **A recorder.** A ring of recent probe rows held inside the application. Today those rows go only to a file.
2. **Query verbs over the ring.** They answer what happened, in replies an agent can read and a script can assert on.
3. **Many observers, one hand.** Several connections may watch at once. Only the one holding the pointer can act.
4. **A stream.** The same rows, pushed live to whoever asks. The Inspector draws from it.

---

## 1. What is missing

Everything the Inspector wants to show is already measured somewhere, and nothing outside the process can read any
of it while the application runs.

- **The probe writes only to a file.** `sibarum.probe.Probe` records every span, mark and counter on eleven lanes,
  but its `Sink` is package-private and can only write to a file or stdout. To ask "why was frame 18,342 slow", you
  stop the run, find the CSV and run `csvview` over it. Nothing can ask the running application.
- **The socket takes one connection** (lifted by §4, landed). [automation.md](../reference/automation.md) §5 limited it to one connection
  because a pointer is one hand. That reason is about input. Because of it, an Inspector cannot watch while
  `ottermate` drives, which is exactly when watching matters most.
- **Every reply is a reply to a request.** Nothing is pushed. Polling `tree` at frame rate would cost the frames it
  is trying to observe.
- **The numbers the loop already keeps are private.** meter.md §1 tells the story: every question needed code
  added to the application under test.

## 2. Two readers, one source

The Inspector and an agent ask different questions of the same facts:

| | The Inspector | An agent |
|---|---|---|
| Wants | Everything, live, in order | The answer to one question |
| Volume | Thousands of rows a second | A few kilobytes per reply, because every byte costs context |
| Shape | Rows it can lay on a timeline | Facts in a fixed shape, plus enough explanation to act on |
| Time | Now, continuously | A window: "the last five seconds", "since my mark", "frame N" |
| Loss | Must be visible, so a gap can be drawn as a gap | Must be stated, so a conclusion is not drawn from a hole |

So there is **one source and two shapes**. The recorder (§3) holds the rows. Query verbs (§5) summarise them for an
agent. The stream (§6) hands them over raw to the Inspector. Both read the same ring, so an agent's `why 18342` and
the frame the Inspector highlights cannot disagree.

The rules from [otter.md](otter.md) §2 apply to every new verb:

- **A reply is a fact in a fixed shape.** The first line is `ok` or `err` followed by `key=value` pairs. Any table
  follows with a header row.
- **Units are part of the key**, as in `took_us=21700` or `heap_mb=212`. A reader should never have to guess a unit.
- **Every reply states what it covers**: the ring span it read (`over=+3.2s..+12.4s`), and `lost=` when rows are
  missing from that span. This applies the rule from [automation.md](../reference/automation.md) §4, *a reader
  who is not told about the absent rows is being invited to conclude something from a hole*, to every verb.
- **Every reply is bounded.** A list has a default limit and says `more=N` when it stops early. No verb can flood
  an agent's context by accident.
- **The probe and log state appear where they change the numbers**, as meter.md §2 requires.

## 3. The recorder

The recorder is a fixed-size ring in the application, fed by the probe.

- **Feed.** It takes rows from a **live sink**, a new atchung addition (§8): `Probe` hands each row to the
  registered sinks as well as to the file. The row is the `correlations.csv` row, with the same fields and meaning.
- **Frame stamp.** The recorder adds one field to each row: the loop's current frame number, read from a volatile
  counter that `GuiApp` advances at the top of each frame. This turns "which frame was this in" from an inference
  ([automation.md](../reference/automation.md) §4, *weaker than a column would have been*) into a field. Rows
  from other threads get the frame in progress when they were written, which is honest to within one frame. The
  file format keeps its schema unless Q1 decides otherwise.
- **Size.** It holds a fixed number of rows, set with `--recorder=<rows>` and defaulting to 2^18 (Q2). When full,
  it overwrites the oldest rows. Overwriting is not loss: the span it covers simply shrinks, and every reply says
  what span it read. Loss is a `seq` gap, which the recorder counts and reports.
- **Hot path.** Writing a row is one slot claim and some stores into arrays allocated at startup. There are no
  locks, no allocation and no logging (`vexelray-framework/CLAUDE.md`). A row's text fields are the strings the
  probe has already built.
- **Always-on counters live beside it.** `LoopCounters` (meter.md §3) is always on and costs almost nothing. The
  recorder exists only when the probe is on. A driven run turns the probe on already (`Logging.probeLanes()`), so
  in practice the recorder is there whenever the socket is. Verbs that need it answer
  `err the recorder is off: start with -Dprobe=...` when it is not.

## 4. Many observers, one hand

The socket accepts several connections, four by default. Each one is an **observer**: it can use any verb that
reads.

Only one connection at a time holds **the hand**, which means it can drive input. The input verbs are `move`,
`click`, `rightclick`, `drag`, `down`, `up`, `scroll`, `type` and `key`, plus `resize`, `zoom` and `dpi` when they
are given a value.

- **Taking it.** The first input verb from any connection takes the hand if it is free. `hand take` and
  `hand release` do the same explicitly, and `hand` on its own reports who holds it.
- **Refusing.** An input verb from a connection without the hand is refused, and the refusal names the holder:
  `err the hand is held by connection 2 (since +4.1s)`.
- **Releasing.** The hand is released when its connection closes. A crashed script therefore cannot leave the
  pointer locked, which is the same reason meter.md §2 puts focus back on disconnect.

This keeps exactly what the single-connection rule protected: two agents cannot interleave pointer paths into a
gesture neither asked for. It lifts what that rule cost: being able to watch while something else drives.

Each connection runs on its own `vexelray-automation-<n>` daemon thread. These belong with the existing automation
thread, outside the closed lane list (`vexelray-framework/docs/threading.md` T1.1).

**As landed** ([automation.md](../reference/automation.md) §5, *Many observers, one hand*, is now the
specification): the cap is `-Dautomation.connections`, read by `AutomationServer.start(commands, port)`, so no host
plumbs a setting. `go` joined the driving verbs, because it moves focus and scroll under the holder. Letting go of
the hand releases any button a `down` left held. The chosen `window` is per connection, the pointer is shared (it
is the hand), and `log` levels stay process-wide and need no hand. `agent.command` marks begin `#<connection>`, and
the hand and connections have marks of their own (`agent.hand`, `agent.connection`).

## 5. Query verbs

All of these read. None of them changes the application, with one exception: `focus loop` (from meter.md) changes
what the loop believes about focus.

The transcripts below are **illustrative**. They show the intended reply shapes, not runs captured from a real
application.

**Records first.** Every verb computes its answer as a plain immutable record, free of GUI, bus and serialization
types, and its text reply is a pure function of that record, so another transport can carry the same answer
unchanged (as landed: `vexelray-gui-recorder`'s records and `Replies`, guarded by `RecorderRecordsGuardTest`).

### Over the ring

| Verb | Answers |
|---|---|
| `recorder` | Rows held, the span they cover, rows lost, the current row rate, and the probe lanes that are on |
| `frames [last N \| worst N \| since <mark>]` | One line per frame: number, start, time taken, the stage it spent most time in, what woke the loop, and whether the frame was drawn and presented. Defaults to `last 20` |
| `why <frame>` | One frame explained: what woke it, the messages that reached it, time per stage, layout passes and their cause, and any GC, stall or overrun inside it |
| `gaps [ms]` | `csvview --gaps` over the ring: silences longer than `ms`, each judged against the park before it |
| `rows [--lane L] [--kind K] [--thread T] [--grep S] [--frame N] [limit]` | Raw rows, projected the way `csvview` projects a file. Defaults to the last 50 |

```
> why 18342
ok frame=18342 at=+12.401s took_us=21700 budget_us=16600 over_us=5100 drawn=yes presented=yes lost=0
woke    mutation: vexelray.gui.mutations, 3 messages from vexel-handler
stage   input=90 clock=310 drain=420 layout=14210 resolve=2080 draw=3890 present=700   (us)
layout  2 passes: full (layoutDirty), reveal (scrollTo node 4411)
also    gc=none stall=none overrun=none
see     rows --frame 18342 --lane layout
```

The `see` line names the verb that shows the evidence. An agent should always be able to check an explanation, not
just accept it.

### Over the loop (from meter.md)

`meter`, `wake`, `focus loop`, and the `focus=` field in `size`, exactly as [meter.md](meter.md) §2–§4 specify,
including CPU per native thread.

### Snapshots, one verb per domain

Each verb lands when the upstream hook it reads lands (§8). Until then it answers
`err not available yet: <what is missing>`, so the verb list in `help` stays honest.

| Verb | Shows | Reads |
|---|---|---|
| `bus [top N]` | Topics, subscriber counts, publish rate, mailbox depth, drops and backpressure policy. `top` sorts by rate | An atchung topic registry and tap |
| `kron` | Live shreds and their state, the next scheduled entries, effects and their dependencies, running animations, `whyBusy`, slip and slack | A kronometer snapshot |
| `gpu` | Presenter (DXGI or Vulkan swapchain), present mode, buffer count and size, the fence values in flight, submit→fence latency, rebuilds, validation message count | `GuiApp` and presenter statistics |
| `ledger` | Open resources by kind: count, bytes, the oldest one, and opened-minus-closed over the span | A public `Ledger` snapshot |
| `threads` | Every native thread: lane, busy, parked or stalled, and CPU cycles over the span | meter.md §4 `ProcessCpu`, plus `Lanes` gauges |
| `heap` | Occupancy, allocation rate, and GCs with their pause times, linked to the frames they fell in | JVM management beans or JFR events, depending on the Q5 spike |

### Diagnosis

`diagnose [since <mark>]` runs named rules over the ring and lists what they find. Every finding names its frame or
span and the verb that shows the evidence:

```
> diagnose
ok over=+0.0s..+31.2s lost=0 rules=9 findings=2
rule              where             what                                        see
frame-over-budget frames 18342,18350 2 frames over 16.6ms, both in layout        why 18342
mailbox-growth    vexelray.gui.clicks depth 0 -> 41 over 3.0s, still rising      bus
```

The rules: frame over budget, a wake that drew nothing, not idling while focus is off, mailbox growth, a message
storm, a main-thread stall, a GC during an animation, a missed vblank, and a resource leak.

meter.md §6 keeps thresholds out of the protocol. `diagnose` is the one place that holds opinions, and it keeps
them in plain view: each rule has a name, every finding prints the threshold it applied, and the thresholds can
be set per call (`diagnose frame-over-budget=8ms`). A finding is reported as an `ok` fact and never turns a reply
into `err`. Deciding whether a finding fails a run is the caller's job, with `expect` once otter.md lands.

### Describing itself

`help <verb>` describes a verb's forms, fields and units. `help --schema` prints every verb as one line of
structured data (name, arguments, reply fields, whether it reads or acts). An adapter can generate tool
definitions from that, which is §7's MCP route.

## 6. The stream

The stream has two forms, and both read from one source: the ring. The choice between them was measured
(atchung [`docs/spikes/elektroq-inspector-stream.md`](../../../atchung/docs/spikes/elektroq-inspector-stream.md)).

### For the Inspector: typed records over elektro-Q

The Inspector's stream lives in a separate module, `vexelray-gui-inspector-link`.

- **The socket.** The module serves a Unix domain socket at `~/.vexelray/automation/<app>-<pid>.sock`, beside the
  discovery file ([discovery.md](discovery.md)). When that path would be longer than 106 characters, it serves a
  loopback TCP port instead. Either way the discovery file advertises it as `stream=uds:<path>` or
  `stream=tcp:<port>`.
- **Opening.** The Inspector sends `StreamOpen(lanes, fromSeq, snapEveryMs)`. The application answers
  `StreamOpened(headSeq, oldestSeq)`, then sends a `RowBatch` to that peer every 10 ms.
- **Dependencies.** `vexelray-gui-automation`, `vexelray-gui-recorder` and `ottermate` do not depend on this module.

What it carries:

- **Rows.** Each batch holds `Row(seq, tMonoNs, tWallNs, frame, thread, lane, kind, detail)` records, with `detail`
  sent raw (newlines kept). A batch also carries `lostFrom..lostTo` when rows were lost before it.
- **Backfill.** `fromSeq` starts the connection's cursor at that row, if the ring still holds it.
- **Snapshots.** A typed `Snap` (loop counters, mailboxes, kronometer, heap) arrives every `snapEveryMs`, 100 ms by
  default. A domain whose upstream hook has not landed is absent from the snapshot, not reported as zero.
- **Queries.** `Query(line)` carries any read verb. The reply is that verb's record from §5 (`FrameExplanation`
  and so on), with an `err` field. Agents get the same verbs as text.

How it behaves:

- **Backpressure: the ring is the queue.** Each streaming connection has one sender thread and its own cursor into
  the ring. A slow reader blocks only its own thread. When the writer laps a cursor, the gap goes out in the next
  batch and the recorder counts it. Encoding never happens inside the probe's live sink.
- **Never broadcast.** Each connection gets its own batches.
- **Measured.** A full trace peaks at about 95k rows/s over 100 ms. The link sustains 6.8M rows/s over UDS and costs
  the application about 0.65% of a core at 100k rows/s. Batching every 10 ms (or once per frame) keeps a row under
  one Inspector frame old on arrival. Batching every 1 ms costs 12–15% of a core whatever the encoding.
- **elektro-Q fixes come first or alongside.** The spike found three gaps in elektro-Q:
  - a blocking send has no timeout;
  - stale socket files are left behind;
  - `Conduit` has no peer events.

### For agents and files: text

`stream <lanes|all> [from <seq>] [for <ms>]` on the automation socket sends a header row, then CSV rows with the
frame stamp, so that ottermate and `csvview` can read it.

- **Ending.** It ends after `for <ms>` with the `.` terminator, which makes it an ordinary bounded reply an agent can
  use through `ottermate`. Without `for`, it lasts until the client closes the connection.
- **Same machinery.** It runs on the same per-connection sender and cursor as the link, and reports loss the same
  way, as a `lost` row giving the `seq` range dropped.
- **Speed.** Text sustains about 2.5M rows/s, 27 times the real peak, so it is not a bottleneck for anyone who
  wants the rows raw.

The Inspector's `--replay` keeps reading CSV files. So "files and live streams the same way" holds at the level of
rows, not bytes: the link source maps `Row` records straight to the Inspector's rows.

## 7. How an agent uses it

**Through ottermate, with nothing new.** ottermate relays verbs it does not know
([ottermate.md](../guides/ottermate.md) §7), so every verb above works from a shell as soon as the server has it.
The Inspector does not use this path: it uses the typed link of §6, and an agent never needs the link. An agent
attaches to a running application, or launches one, exactly as it does today:

```
ottermate recorder
ottermate frames worst 5
ottermate why 18342
ottermate diagnose
ottermate stream frame,gpu for 2000
```

Because the socket allows several observers (§4), an agent can read `diagnose` while a person, or the Inspector,
drives the application. An agent can also drive the application in one connection and watch it in another.

**Later, through MCP, if wanted.** A small `ottermate mcp` mode could serve the socket's verbs as typed tools over
stdio, generated from `help --schema` (§5). It is cheap once the verbs describe themselves and it is not needed
first, because the shell route already works. It waits until an agent's experience with plain verbs shows that
typed tools would help.

**And the agent shows up in the recording.** Each command is already a probe mark (`agent.command`), so an agent's
actions appear in the recorder, in the stream and in the Inspector, in order with the effects they caused.

## 8. What other repositories must supply

| Repository | Addition | Needed by |
|---|---|---|
| atchung (`atchung-probe`) | A live sink SPI: a registered sink receives each row, allocation-free, alongside the file sink | §3, and everything after it |
| atchung (`atchung-probe`) | A public `Ledger` snapshot, with sizes | `ledger` |
| atchung (`atchung-core`) | A topic registry, a tap, and per-owner mailbox names (todo.md §6.12) | `bus`, and the storm rule |
| vexelray-gui-core | `LoopCounters` (meter.md §3) and a public frame counter | §3 frame stamp, `meter`, `frames` |
| vexelray-gui-core | `GuiApp` publishing frame, resize, present and rebuild events, plus presenter statistics | `gpu` |
| kronometer | A read-only snapshot (shreds, scheduled entries, effects, animations), a bounded trace ring, and more than one work listener | `kron` |
| vexelray-os | `ProcessCpu` (meter.md §4) | `threads`, `meter` |
| vexelray / supirvast | A validation message listener, and GPU timestamp queries | `gpu` |
| atchung (`elektroq`) | A send timeout, cleanup of stale socket files, and peer events on `Conduit` | §6, the Inspector link |

## 9. Order of work

1. **The live sink** in atchung-probe, with a test that a registered sink receives exactly the rows the file
   receives, in the same order.
2. **`LoopCounters` and the frame counter**, which is meter.md step 2. **Landed 2026-10-17**: the frame stamp is `LoopCounters.frame()`, the frame in progress, advanced before anything in the frame runs (a frame pulled during a move or resize counts as one).
3. **Landed 2026-10-17.** **The recorder and its first verbs:** `recorder`, `rows`, `gaps`, `frames`, `why`. After this step an agent can
   ask why a frame was slow. As landed ([automation.md](../reference/automation.md) §5, *The flight recorder*, is now
   the specification): the module is `vexelray-gui-recorder`, on atchung-probe alone. A reader copies a chunk of
   the ring and then drops any slot the writer may have reused meanwhile (a claim counter bumped before each
   write and a publish counter after it), so it never blocks the writer, and a streaming reader follows from a
   ring position. That is what step 5 reads. `gaps` is `CsvView.gapsOf`, factored out of csvview so both share
   one rule. Its first live run called every 200 ms idle park a stall, because frame to frame includes the next
   frame's work, so the rule now judges only what the park leaves uncovered, against the threshold (atchung
   420f6b4). `why` cannot give a frame budget, GC or the cause of a layout, because no row records them; it says
   so on an `unknown` line instead of printing `budget_us`/`over_us`. ottermate now passes options it does not
   know to the command once the command has begun, so `why`'s `see` line (`rows --frame N --lane L`) runs as written.
4. **Landed 2026-10-17.** **Many observers, one hand** (§4), with a test that two connections cannot interleave input and that the hand
   is released on disconnect.
5. **The stream** (§6), in two parts:
   - **5a. Landed 2026-10-17.** **The per-connection sender and cursor, with the text form** (`stream ... [for <ms>]`). Agents and tests
     can use it at once. As landed: the cursor is `dev.vexelray.gui.recorder.Follower`, which 5b reuses; the connection
     thread is the sender, batching every 10 ms; loss is a `seq` gap, written as `# lost a..b` where it happened;
     `# idle` after 2 s quiet; `# end` last. [automation.md](../reference/automation.md) §5, *Streaming the ring*, is
     the specification.
   - **5b. Landed 2026-10-17.** **The link module** (`vexelray-gui-inspector-link`), with the three elektro-Q fixes
     from §6 landing first or alongside it. The Inspector's first light (roadmap M1) depends on 5b.

     The elektro-Q fixes are atchung `943b128`:
     - a `sendTimeout` on both stream transports;
     - a UDS listener that clears a stale socket file, after a dial gets no answer;
     - `Conduit.addPeerListener`.

     As landed, the link works like this:
     - **The host starts it.** `InspectorLink.start(server, windows)` runs beside the automation server, in the
       framework's `Driver` and in the gui demo. It is on whenever the socket is, and `-Dautomation.link=off` leaves
       it out.
     - **Discovery.** The link adds `stream=uds:<path>` to the discovery file through
       `AutomationServer.advertise`. A path over 106 characters gets `stream=tcp:<port>` on loopback instead.
     - **One sender per Inspector.** Each Inspector gets one `vexelray-automation-link-<peer>` daemon thread with
       its own `Follower`. It sends a `RowBatch` every 10 ms, at most 4,096 rows, addressed to that peer. A 2 s send
       timeout drops a stalled Inspector, and a peer that leaves stops its sender.
     - **The Inspector's end** is `LinkClient`.

     Three things are narrower than this plan describes:
     - **A `Query` is answered with `QueryReply(ok, text)`, the socket's text.** Typed replies per verb (`why`'s
       `FrameExplanation`, and so on) come later, as further message types.
     - **`Snap` carries the loop counters and the ring's own counters only.** Mailboxes, kronometer and heap are
       added as fields when their hooks land.
     - **`hello` and `hand` are not answered over the link.** They are the automation server's own verbs, not the
       host's. The Inspector reads `hello` on the socket, or the discovery file.

     Checked live against the gui demo: a client found the link through the discovery file, streamed `frame` and
     `gpu` for 2.5 s while ottermate clicked, and received 455 rows in 51 batches with 0 lost. It also received 13
     snapshots, the `frames worst 2` table as a query reply, and the refusal of `click`.
6. **Landed 2026-11-20, but for the witness.** **The rest of meter.md:** the CPU spike, then `meter`, `focus loop` and `wake` (meter.md steps 1 and 3–5). Retire
   the pacing witness code (meter.md step 6). As landed: `ProcessCpu` in vexelray-os (vexelray `7b52b35`), `LoopVerbs`
   with `MeterReading` and `WakeTrials` records, protocol 1.3, and [automation.md](../reference/automation.md) §5,
   *The loop's counters*, as the specification; meter.md §5 has what changed on the way. The witness is not retired:
   it lives in vexelray-framework, which was left alone (meter.md step 6).
7. **The domain verbs**, each landing with its upstream hook: `bus`, `kron`, `gpu`, `ledger`, `threads`, then
   `heap` after the Q5 spike.

   **`bus graph` landed ahead of `bus`** (2026-10-19). It is the program's declared message graph, which
   vexelray-framework's processor hands to `BusGraph.declare` at startup, for the Inspector's bus circuit
   (vexelray-inspector docs/bus-circuit.md). It needs no registry or tap, so `hello` lists it on its own as
   `bus.graph=yes|no`. `bus` itself stays `missing` until the registry and tap land. See automation.md §5, *The
   declared bus graph*.

   **`ledger` and `threads` landed 2026-11-20** (`DomainVerbs`, protocol 1.4; automation.md §5, *Domain snapshots*).
   `ledger` reads atchung `fd17c72`'s `Probe.ledger`, a public `LedgerSnapshot` of the ledger. The ledger records
   no sizes, so the plan's "with sizes" is not met: the reply says `bytes=-`, and sizing would mean every
   `Probe.opened` call site passing one. Counts are since the probe started, not "opened-minus-closed over the
   span": the ledger is kept beside the ring, not in it. `threads` samples `ProcessCpu` over `[ms]` and joins each
   Java thread's state by its (unique) name. Its lane column needs vexelray-framework's lane gauges, which this
   repo cannot see, so it prints an `unknown lane` line. **Not landed, each waiting for its hook:** `bus` (the
   atchung topic registry and tap, todo.md §6.12), `kron` (a kronometer snapshot), `gpu` (presenter statistics,
   which need the DXGI and Vulkan presenters to keep them) and `heap` (the Q5 spike). None of those hooks exists in
   its repository yet, and each is a change of its own there.
8. **Landed 2026-11-20.** **`diagnose`.** As landed (`Diagnoses`, the `Diagnosis` record, protocol 1.5;
   automation.md §5, *`diagnose`*): all nine rules are listed on every reply, and four run: frame over budget, a wake
   that drew nothing, a main-thread stall (`gaps`' stalls) and a resource leak (the ledger's `open`/`close` rows over
   the span, which is the plan's "opened-minus-closed over the span"). The other five say `unavailable:` and why:
   not idling while unfocused (no row records the focus a park was decided with; `meter` has it), mailbox growth and
   a message storm (the bus domain), a GC during an animation (no gc rows), and a missed vblank (no row marks one). A
   rule that cannot run refuses a threshold rather than accept one silently. Live, the demo's own start-up frames
   meet frame-over-budget, and the wakes that only update meet wake-drew-nothing: since frame-loop.md step A an
   update without a draw is by design, so that rule counts wakes that bought no picture, which is a cost to look at,
   not a fault.
9. **Landed 2026-11-20, without the adapter.** **`help --schema`.** An `ottermate mcp` adapter only if §7's condition is met.
   As landed (`Schema`, protocol 1.6; automation.md §5, *Describing itself*): `help <verb>` and `help --schema`
   (JSON Lines), answered by the server. Forms and meanings are parsed from the verbs' own `HELP` lines, so the schema
   and `help` cannot drift apart; `needs` is the server's own check. Narrower than §5 asks: reply fields are listed
   for the instrument verbs only (the rest say `"text"`), and units are carried in the key names rather than as a
   field of their own. The `ottermate mcp` adapter is not built: §7's condition (an agent's experience with plain verbs
   showing typed tools would help) has not been met, and that is the author's call.

Each step updates [automation.md](../reference/automation.md) §5 and the ottermate guide's worked examples in the
same change. Those examples are real runs, which the transcripts in this plan are not.

## 10. What it deliberately does not do

- **No writes to application state**, apart from meter.md's focus override. Observing must not change what is
  observed, beyond the cost of observing, and that cost is reported.
- **No switching the probe on or off from the socket.** meter.md §6 leaves that question to
  `atchung/docs/probe.md`, and so does this plan.
- **No non-loopback binding.** The socket gives control of the application's input. More connections do not change
  that.
- **No second log.** The recorder holds the probe's rows. It is not a new writer, so the one-writer rule
  ([automation.md](../reference/automation.md) §4) holds.

## 11. Open questions

- **Q1. Should the frame stamp become a column in the file?** The recorder and the stream carry it. Putting it in
  `correlations.csv` too would make all three identical, but Probe is the whole stack's seam and a message bus has
  no frames ([automation.md](../reference/automation.md) §4). Proposed: a header row names the columns, and
  `csvview` accepts either schema.
- **Q2. Ring size.** 2^18 rows covers somewhere between seconds and minutes, depending on which lanes are on. The
  right default depends on how many bytes a row costs in practice, so measure it before choosing. **Measured
  2026-10-17:** the ring's columns are 48 bytes a slot by layout (four `long`s and four compressed references), but
  the heap grew by 79 bytes a row on G1, because each 2^18 column is a humongous allocation that rounds up to whole
  regions. Detail strings, which are fresh per row, add about 48 more. That makes about **127 bytes a row, or
  32 MB at 2^18**, filled from the gui demo's own `-Dprobe=all -Dprobe.format=csv` trace. The same trace ran at about 22,000
  rows/s during startup, 1,500 to 9,000 rows/s while animating and a few rows/s idle. So 2^18 holds roughly
  12 s of startup, half a minute to three minutes of activity, and hours of idle. The default stays 2^18.
- **Q3. When the stream needs a binary encoding**, if ever. **Closed 2026-10-17, measured.** Text keeps up, at 27
  times the real peak. The Inspector moves to elektro-Q for its shapes, typed queries, version checks and
  socket-file access, not for speed (§6, and the spike report).
- **Q4. How the hand interacts with otter.md sessions.** A session that outlives one command (otter.md §1) should
  probably hold the hand for its whole life.
- **Q5. Heap and GC data under native-image.** Which management bean notifications and JFR events work in a
  GraalVM native binary? Spike this before `heap` is scoped.
- **Q6. A lane, or an exemption, for the link's threads.** The link adds one sender thread per streaming
  connection, and elektro-Q adds virtual reader threads. `vexelray-framework/docs/threading.md` T1.1 keeps the lane
  list closed, so these need either a lane of their own or a stated exemption, like the automation threads have.
