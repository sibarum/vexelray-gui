# `ottermate`: driving a running application from a shell

<img src="../../vexelray-gui-automation-cli/ottermate.jpg" width="200"
     alt="ottermate: an otter in a hard hat, holding a screwdriver, one paw resting on a laptop showing a terminal prompt">

The user guide for `vexelray-gui-automation-cli`. The transcripts below are real runs captured against
`calculator-vexel-demo` while writing this — only the working directory in a path has been shortened to
`C:\work`. Where a run is unreliable, the transcript shows it being unreliable rather than being tidied up.
The stack's developer guide is https://sibarum.github.io/vexelray-framework/developers/ .

- [automation.md](../reference/automation.md) — what the socket is and why the pointer travels
- [automation-cli.md](../reference/automation-cli.md) — why the client exists, and what is still missing

---

## 1. Getting it

```bash
cd vexelray-gui && mvn -pl vexelray-gui-automation-cli install
```

The jar is executable as it stands — the module has no dependencies, so there is nothing to shade. It lands in
`vexelray-gui-automation-cli/target/` (on Linux, `target-linux/`, so a Windows host and a Linux VM sharing the
checkout keep their own jars), with the parent pom's version in its name. Run it through the `ottermate` wrapper
rather than by that path.

**Then put `vexelray-gui-automation-cli` on your `PATH`, once**, and the rest of this guide runs as written:

```bash
export PATH="$PATH:$HOME/Documents/GitHub/vexelray-gui/vexelray-gui-automation-cli"
ottermate --help
```

`ottermate` (sh) and `ottermate.cmd` (Windows) sit beside the module's `pom.xml`. Both find the jar by
glob rather than by name, so neither goes stale when the version moves, and both pass the exit status
through unchanged — the status is the verdict, and this guide's §4 build-script example depends on it. If
the jar is not built they say so and exit `127`, with the one command that builds it.

Prefer either to an alias of `java -jar` on the jar's path: an alias has the version number in it, which is
the thing that goes stale, and it does not exist in a script, a `cmd` window, or anyone else's shell.

## 2. Switching the socket on

Nothing is listening unless the application was asked. It is off by default and loopback-only when on,
because it hands whoever reaches it full control of the application's input.

```bash
mvn exec:exec -Dautomation=7654     # the default port
mvn exec:exec -Dautomation=0        # a free one, announced on stdout
mvn exec:exec -Dautomation=on       # same as 7654
```

An application built on `vexelray-framework` takes `--automation=<port>` as a flag too. On binding it prints

```
automation: localhost:50845
```

which is the line `--launch` reads, and the reason `--automation=0` is safe to use for two runs at once.

### Finding what is running

Every application with its socket on also writes a file into `~/.vexelray/automation/` saying which port it is on,
and removes it when it exits. `ottermate list` shows them:

```
$ ottermate list
ok apps=2 folder=C:\Users\User\.vexelray\automation
app                    pid    port   protocol  started                   cwd
demo                   26356  61184  1.0       2026-10-17T22:54:06.804Z  C:\Users\User\Documents\GitHub\vexelray-gui\vexelray-gui-demo
calculator-vexel-demo  25984  61183  1.0       2026-10-17T22:54:07.181Z  C:\Users\User\Documents\GitHub\calculator-vexel-demo
```

So you rarely need a port:

- **`--app <name>` or `--pid <n>`** picks one of the applications listed.
- **`--diagnostics`** attaches to that application's diagnostics socket (`recorder`, `rows`, `frames`, `log`,
  `stream`) rather than its control one. That only matters when the two are on different ports, and `list` has a
  `diagnostics` column that shows it. A verb sent to the socket that does not serve it is refused, with the port of
  the one that does. Sockets open at launch, not while the application runs: the automation button in its title
  bar, beside the key bindings, restarts it in debug mode with both on ([automation.md §5](../reference/automation.md)).
- **With no `--port`, `--app`, `--pid` or `--launch`,** ottermate drives the one application running. It names that
  application on stderr. With several running, it refuses and prints the `--pid` that picks each. With none, it
  tries 7654.
- **An application that crashed** leaves its file behind. The next `list` notices that nothing holds the file's lock
  and deletes it.

`ottermate --app demo hello` asks an application what it offers: its protocol version, its connections and the
hand, its windows, whether the probe and the recorder are on, and which verbs are still `missing(...)`. The
details are in [automation.md](../reference/automation.md) §5, *Finding a running application*.

---

## 3. The first five minutes

### Attach to something already running

```bash
$ ottermate shot after.png
ok C:\work\after.png 132904 bytes
```

One command, one reply, exit 0. A single command prints just its reply, so it pipes.

### Launch, drive, and shut down again

`--launch` takes **the entire rest of the line** as the command to run. It reads the port from what that
command prints, drives it, and takes it down at the end — including a `mvn` wrapper's JVM grandchild.

```bash
$ ottermate settle --launch mvn exec:exec -Dautomation=0
automation: localhost:50845
ottermate: driving localhost:50845
ok v2
```

The port line comes seconds before the window does, so a window verb sent in that gap (`settle`, `tree`, `shot`,
anything but the recorder's) waits for the first window to open, up to 30 seconds, rather than answering
`err no window is open yet`. That covers a script attached to an application still starting, too. Once a window
has been open, none open is answered at once.

**"The entire rest of the line" is exact**, so every option `ottermate` itself takes — `--script`, `--quiet`,
`--timeout` — has to come *before* `--launch`. Put one after and it is passed to the application, which will
not know what to do with it.

**On Windows the command is `mvn.cmd`.** The launched command line goes to `ProcessBuilder`, which does not
consult `PATHEXT`, so a bare `mvn` never starts and is reported as `Cannot run program "mvn"`. Every
`--launch mvn ...` line in these docs is written the Unix way; add the `.cmd` here.

The application's own output and `ottermate`'s own messages both go to **stderr**. Only replies go to
stdout, so `ottermate tree > tree.txt` gets a tree and nothing else.

### A conversation

With no command and no `--script`, commands come from stdin. At a terminal that is a prompt:

```
$ ottermate
ottermate> settle
ok v1
ottermate> find entry
ok 1
18 textfield "" @entry [22,482 659x80] clipped to [22,482 650x80]
ottermate> quit
```

---

## 4. Worked examples

### Read the tree

**`settle` first.** The read-models are published by the frame loop, so a `tree` before the first frame is
honest about knowing nothing:

```
> tree
ok (no tree yet)
```

After a `settle`, the same command answers (the calculator demo, `calculator-vexel-demo`):

```
> settle
ok v1
> tree
ok v1
15 titlebar "Calculator" [0,0 700x32]
  27 titlebar-lockup @titlebar-mark [4,4 132x24]
  3 box "Calculator" [140,0 113x32]
    2 text "Calculator" [146,7 65x19]
16 box @tape [0,32 768x403] clipped to [0,32 673x403]
17 text @error [22,446 723x30] clipped to [22,446 650x30]
18 textfield @entry [22,482 659x80] clipped to [22,482 650x80] focused ring
21 box @button.settings [690,494 56x56] offscreen
```

Read the columns as: **ref**, role, accessible name, box, then the state suffixes — `@landmark` for a node
the application named, and `clipped to [...]` / `offscreen` / `hidden` / `focused` for what is actually
pointable. Those suffixes matter: a rect says where a node was put, and `clipped to` says how much of it a
person could hit. A node marked `offscreen hidden` with a `[0,0 0x0]` box is a panel that is closed, not a
missing one.

`scrolls x` / `scrolls y` / `scrolls x y` marks a scroller: where the wheel goes. Every scroller is listed, named
or not, so an unexpected scrollbar has a line here. Two lines scrolling along the same axis, the inner one as long
as the outer, are two scrollbars side by side; [scrolling.md §3](../reference/scrolling.md) says why, and the
application's log says which two (`vexelray.diag - one scrollbar along y — ...`).

### Find something, and go to it

```
> find entry
ok 1
18 textfield "" @entry [22,482 659x80] clipped to [22,482 650x80]
> where
ok 0,0
> go entry
ok entry
> click entry
ok 343,522
```

`find` matches role, name or landmark, case-insensitively, and says so plainly when it matches nothing:

```
> find Save
ok (nothing matches 'Save')
```

That is an **`ok`** — a search that found nothing succeeded at searching. Only a command that could not be
carried out answers `err`.

Prefer a landmark (`@entry`) to a ref (`18`). Refs are stable within a run and meaningless between
runs; a landmark is what the application called the thing.

`go` is worth knowing: it uses the framework's own navigation, so a target inside a collapsed tree or a
scrolled-away row is *revealed* rather than refused. `click` on the same target does the revealing too, then
travels the pointer there and presses — `ok 343,522` is where it landed.

### Name it by what it is, read it, and look

Since protocol 1.9 a target can be a **selector**: a role, a name, and where it is
([otter.md](../plans/otter.md) §3.2). It resolves to exactly one node, or it is an `err` that says which selector
picks each candidate. A real run against the gui demo:

```
> click "Tables"
err 2 nodes match "Tables":
  #318 text "Tables"    try: "Tables":1
  #317 tab "Tables"     try: tab "Tables"
> click "Tables":1
ok 85,212
> expect "Tables":1 visible
ok
```

`"Save"` is an exact, case-sensitive name; `~"save"` contains it, in any case; `button "Save"` adds the role;
`row:2 in @list` is the second row inside the landmark `list`; `[focused]`, `[clipped]` and the other states filter.
One bare word is still the landmark it always was, so `click save` means what it meant. `find` with a selector lists
every match with its `try:`.

`get <target>` prints what the read-models publish about a node, one `key value` line each (`get <target> box`
prints one value), and `expect <target> clipped`, `expect <target> name ~ report` turn a fact into `ok` or an `err`
with what was there, which fails a script. `await dialog "Rename" exists` waits for a node to exist, in any window.

`look` draws the window's visible text on a character grid, 120 columns by default (`look @list cols 60` for one
node). A name a column cuts off is cut off in the readout, so `grep` can find it; landmarks are boxed. It is text
only: a plot or an icon is blank.

`ottermate start --launch <command...>` launches the application and returns, leaving it running; every later
`ottermate` without `--port`, `--app`, `--pid` or `--launch` drives it, and `ottermate stop` takes it down. Its
output goes to `.ottermate/session.log`. That is the loop to use: look, act, look, one call each.

### Press a key, or a shortcut

`type` sends text one character at a time; `key` sends a command key, and a chord of one with modifiers held:

```
> key ENTER
ok ENTER
> key CTRL+T
ok LEFT_CONTROL+T
> key ctrl+shift+w
ok LEFT_CONTROL+LEFT_SHIFT+W
> key ALT+UP
ok LEFT_ALT+UP
```

Key names are tactroller's `Key` names (`ENTER`, `TAB`, `F5`, `PAGE_DOWN`), in any case. A modifier is
`CONTROL`, `SHIFT`, `ALT` or `SUPER` as tactroller's `Modifier` names them, or `CTRL`, `META`, `WIN`, `CMD`.
The reply names the keys that went down: each modifier's left-hand key is pressed, then the key is pressed
and released, then the modifiers are released in reverse, which is what a claim for that shortcut is waiting
for. Nothing is left held afterwards.

To hold a key across commands — Shift held through a click, to photograph what the application proposes while
it is down — use `keydown` and `keyup`, with the same names:

```
> keydown SHIFT
ok LEFT_SHIFT held: LEFT_SHIFT
> click list.row.7
ok 212,340
> shot shift-click.png
ok ...
> keyup SHIFT
ok LEFT_SHIFT held: (none)
```

`keyup` with nothing named releases everything held, and so does the session ending: `quit`, a dropped
connection or `hand release` lets go of every held key, last pressed first, so a script that crashes cannot leave
Shift down in the application. A `key` chord leaves a modifier that `keydown` holds held. A held non-modifier
key auto-repeats, as a real one does.

### Fingers on the touchpad

`touch` puts fingers on a pretend touchpad with the pointer over a target, moves them and lifts them; `tap`
touches and lifts. Distances are millimetres on the pad, as tactroller reports them:

```
> touch 500,350 3 -30 0          # three fingers swipe 30 mm left
ok 500,350
> touch 500,350 2 0 0 2.5 84 400 # two fingers spread 2.5x and turn 84 degrees over 400 ms
ok 500,350
> tap 500,350 2 2                # a two-finger double tap
ok 500,350
```

The fingers are published as raw contacts (`TouchpadChanged`), a report every 8 ms in real time, never as a
ready-made gesture. So what runs is the whole path: the recognizer, the dispatcher's claims on swipes and taps,
and whatever reads the pans and pinches. The velocities the fingers lift with are real ones.

### A scene ladder in a file

Blank lines and `#` comments are the client's own, and never reach the application. (This one is from an older
calculator with a side rail of panels, `@rail.layers` and `@rail.view`; the current one has none, so read the
landmarks as placeholders.)

```bash
# panels.txt — one shot per rail panel
settle

# each click toggles the panel open, then closed again
click rail.layers
settle
shot panel-layers.png
click rail.layers

click rail.view
settle
shot panel-view.png
click rail.view
```

```bash
$ ottermate --script panels.txt
> settle
ok v2
> click rail.layers
ok 44,224
...
```

A run of several commands echoes each one above its reply, because a transcript of seven `ok` lines says
nothing about which scene each belonged to. `--quiet` drops the `ok` replies and keeps the failures.

### Choose what the picture is of: size, zoom, density, window

Everything a screenshot can vary is a verb, so a ladder is still a file:

```bash
# sizes.txt
size                          # ok 1180x720 zoom=1 dpi=1 em=16px
shot normal.png
zoom 1.5                      # ok zoom=1.5   (clamped, and said so, if the application will not go that far)
shot zoomed.png
zoom 1
resize 24emx16em              # ok 384x256    -- the application's declared minimum, in em, at this zoom
shot smallest.png
resize 24emx12em              # ok 384x256 (asked for 384x192; the window would not go there)
                              #   the minimum is the window's floor too, so a resize stops at it as a drag does
resize 1600x900               # pixels need no unit
dpi 2                         # ok dpi=2      -- the framework's density factor, in the same window
shot dense.png
```

**A zoom resizes a window that is not at a bound.** A restored window's client area scales with the zoom (and back
to the exact pixel), so `zoom 1.5` on a 1180x720 window answers `size` with 1770x1080 unless the screen stops it; a
maximized window, or an axis already spanning the work area, keeps its size. To photograph a zoom at a fixed size,
`resize` after `zoom`, as the options below do.

The same four as options, for a one-off. They are sent first, in the order window, dpi, zoom, size, and the run
stops if one answers `err` — a picture at the wrong zoom reported as the right one is the thing to avoid:

```bash
ottermate --zoom 1.5 --size 1600x900 shot big.png --launch mvn.cmd compile exec:exec -Dautomation=0
```

An em is whatever the zoom and density in force make it, so set those first (the options already do). `resize`
answers with the size the window *became* and says when it is not the one asked for: the application's minimum
and the desktop both have a say. `dpi` is a factor, not a real surface, so `dpi 2` makes every em twice the pixels
in the same window — for a denser display's proportions, `resize` as well.

### Reading what a run did

A driven application is in its loudest mode on its own: `DEBUG` on the console, `TRACE` in a file, and the probe on
with its trace beside the log — every command you send and its reply are in the file, in time order, next to what
the application did about them. `log` says where it is:

```bash
$ ottermate log
ok mode=AUTOMATION console=DEBUG file=TRACE -> C:\...\target\logs\calculator.log probe=on
$ ottermate log gui.frame trace     # one logger and everything beneath it, from now on
```

The file is `<app>.log` and the trace is `<app>-probe.csv` beside it (`target/logs` in a checkout, `target-linux/logs` on Linux, `~/.<app>/logs`
otherwise). Everything about levels, settings and locations is in `atchung/docs/logging.md`.

### Asking why a frame was slow

With the probe on, the application keeps its recent probe rows in memory, and six verbs read them while it runs:
`recorder`, `rows`, `gaps`, `frames`, `why`, and `stream`, which follows them live (see *Watching while something
else drives*) ([automation.md](../reference/automation.md) §5, *The flight recorder*). Put a `mark` before the thing you want to look at, and then ask for the frames after it. Here is a
real run against the gui demo, started with `-Ddemo.jvmArgs="-Dprobe=all -Dprobe.format=csv -Dprobe.out=run.csv"` (asking for lanes yourself needs
the CSV format, or `-Dprobe.trace=true`, for rows to reach the recorder):

```
$ ottermate --quiet mark open-panel
$ ottermate --quiet click 85
$ ottermate --quiet settle
$ ottermate frames since open-panel
ok frames=20 order=since held=1..97 over=+1.412s..+9.526s lost=0 more=2
frame  at       took_us  stage     stage_us  woke     drawn  presented  park
76     +6.404s  3340     clock     443       wake     no     no         forever
77     +6.420s  1400     clock     392       wake     no     no         forever
78     +6.436s  1500     dispatch  374       wake     no     no         forever
79     +6.452s  1450     clock     382       wake     no     no         forever
80     +6.470s  7560     emit      3460      wake     yes    yes        9ms
81     +6.486s  9820     gpu_wait  3964      wake     yes    yes        6ms
...
```

The table is cut here; the reply had 20 rows, and `more=2` says two more frames came after the mark. Frame 76 is
the click arriving. Ask about it:

```
$ ottermate why 76
ok frame=76 at=+6.404s took_us=3340 drawn=no presented=no over=+4.923s..+6.420s lost=0
woke    wake: injected input on Gui@2133c8f8 (vexelray-automation-3; 1 wake mark)
stage   before=2700 update=476 draw=0 other=164   (us; together they make up took_us)
inside  input=390 clock=443 dispatch=260 drain=252 layout=0 resolve=0 emit=0 gpu_wait=0 submit=0 present=0   (us)
layout  0 passes
bus     drained=1 published=tactroller.input x1 (vexelray-automation-3)
park    forever waited_us=12250
also    slow_spans=0
unknown budget_us (the loop marks no frame budget, so over_us cannot be given); gc (the probe has no gc rows); layout cause (flex layout rows do not say what made the tree dirty)
see     rows --frame 76 --lane time
```

It was woken by the injected input from ottermate's own connection, it drew nothing, and it parked forever
afterwards. Every reply says which span of the ring it read (`over=`) and how many rows were missing from it
(`lost=`). `why` always ends with a `see` line, the verb that shows the evidence, and you can run it as written:
options that ottermate does not know are passed to the command once the command has begun.

`frames worst 5` lists the slowest frames still in the ring. `gaps` lists silences between frames, each judged
against the park before it. With the probe off, all six verbs answer
`err the recorder is off: start with -Dprobe=...`.

### Measuring the loop: `meter`, `wake`, `focus loop`

Whether the application idles, what a wake costs and whose CPU it was are read from the loop's own counters
([automation.md](../reference/automation.md) §5, *The loop's counters*). An agent's run is never focused, so say which
regime you are measuring rather than finding out afterwards:

```
focus loop off
settle
meter 30000
focus loop on
settle
meter 30000
wake 10
focus loop os
```

```bash
ottermate --script idle.txt --launch mvn.cmd -q -pl vexelray-gui-demo -am compile exec:exec -Dautomation=0
```

A real run of it against the gui demo, at 5 s windows:

```
> meter 5000
ok ms=5050 meter=closed focus=off(simulated) probe=on log=TRACE iterations=0 drawn=0 presented=0 gaps=0 ... parks=- cycles=3.94e8 cpu_core_pct_est=2.71 nominal_mhz=2880 threads=12 more=9
thread  cycles  share  name
19516   1.39e8  35.3%  vexelray-automation-1
14252   9.57e7  24.3%  JVMCI-native CompilerThread0
...
> meter 5000
ok ms=5044 meter=closed focus=on(simulated) probe=on log=TRACE iterations=25 drawn=0 presented=0 ... parks=floor:25 cycles=6.10e8 cpu_core_pct_est=4.20 nominal_mhz=2880 threads=12 more=10
> wake 10
ok n=10 watch_ms=100 earned=1,1,1,1,1,1,1,1,1,1 drawn=0,0,0,0,0,0,0,0,0,0 latency_median_us=331 latency_p95_us=522 latency_max_us=522
```

Assert on a field, not on prose: `iterations=0` unfocused, `parks=floor:25` at the 200 ms floor, `earned=1` for every
bare wake. `meter <ms>` and `wake` take as long as they were asked to, so ottermate adds that to its reply timeout for
those two commands; `--timeout` stays the bound on an application that stopped answering. `probe=on log=TRACE` says
this was a driven run, the loudest mode, so the CPU is the idle CPU of an instrumented process; and the reading
itself is in the table, on `vexelray-automation-1`.

### Asking what is wrong: `diagnose`

```bash
ottermate mark before-the-click
ottermate click @save
ottermate diagnose since before-the-click frame-over-budget=8ms
```

Each finding's last column is the verb to run next (`why 18342`, `gaps 100`, `ledger`), so a finding can be checked,
not just believed. Findings are `ok`: a script that wants a finding to fail it greps for the rule's name. The rules
that cannot run yet are listed as `unavailable:` with what they wait for. A real run is in
[automation.md](../reference/automation.md) §5, *`diagnose`*.

### Handing over what just happened: `capture`, `export`

```bash
ottermate capture 10000 the save that hung    # the last 10 s of the ring and this window's tree, frozen
ottermate export build/diag/                   # one zip, summary.md first; the tree's text is replaced by its length
```

A person presses Ctrl+Shift+E in a debug run instead of `capture`, and `captured` says what the chord took (the copy
lands a moment after the key). `export ... --text` keeps the tree's text; `from <seq> to <seq>` narrows it. Real runs
of both are in [automation.md](../reference/automation.md) §5, *Capturing the last stretch of time* and *Exporting a
capture*.

### What a verb takes and answers: `help <verb>`, `help --schema`

```bash
ottermate help wake            # its forms, reply keys, whether it reads or acts, and what it needs
ottermate help --schema        # every verb as one line of JSON, to generate tool definitions from
```

The keys `help <verb>` lists are the ones to assert on. A real run is in
[automation.md](../reference/automation.md) §5, *Describing itself*.

### What is open, and whose threads are busy: `ledger`, `threads`

```bash
ottermate ledger 5          # open resources by kind, and the five open longest
ottermate threads 2000      # every native thread's cycles over two seconds, with the JVM's state
```

`ledger` needs the probe (a driven run has it) and says `bytes=-`: the ledger counts resources, it does not size them.
`threads` needs cycle counters, which only Windows has so far; elsewhere it answers `err threads needs cycle counters`.
A real run of both is in [automation.md](../reference/automation.md) §5, *Domain snapshots*.

### Reading the declared bus graph

`bus graph` prints the message graph the program declared: its components, each `@Subscribe` mailbox and its topic,
and who declares publishing what ([automation.md](../reference/automation.md) §5, *The declared bus graph*). It is a
diagnostics read, so add `--diagnostics` when the run keeps that on its own port:

```bash
ottermate --app calculator-vexel-demo bus graph
```

The reply is `ok bus graph lines=<n>` and then the graph, header line first. An application that declared none,
including every one built before vexelray-framework's processor emits the graph, answers
`err no bus graph: none was declared ...`.

### Waiting on a message: `hear` and `await heard`

`await` waits on what the application shows. When what you are waiting for is a message (a save finished, a job
answered, one part told another something), hear its topic first, do what sends it, and wait for it:

```bash
ottermate hear Saved                     # before what sends it, or the message can come first
ottermate key CTRL+S
ottermate await heard Saved notes.txt    # ok Saved[path=C:\work\notes.txt, bytes=1210]
```

Each is its own connection, and that works: what one connection hears, every connection reads. The topic is any
`topic` line of `bus graph`, by its full name or any whole tail of it that picks out one (`Saved`,
`Messages.Saved`). A name that is not there is refused at once, naming the close ones, rather than heard forever.
The text is matched against the message's own `toString`, case-insensitively; with no text, any message will do.
`await heard` answers with the message it matched, and that message and every one before it are then read.

`heard Saved` lists what came and has not been read, oldest first, and reads it:

```
> heard Saved
ok 2 dropped=0
Saved[path=C:\work\a.txt, bytes=12]
Saved[path=C:\work\b.txt, bytes=40]
```

A topic holds 256 unread messages and then drops its oldest; `dropped=` says how many went unread. On a topic whose
messages each name a key, `hear Status main` hears that key only. `hear` alone lists what is being heard; `unhear
Saved` stops one, and `unhear` every one. The subscriptions go when the application's socket closes, so a hearing left
running costs nothing after it.

### An application with more than one window

```bash
$ ottermate windows
ok 2
1 main 1180x720 zoom=1 dpi=1 em=16px *
2 settings 640x480 zoom=1 dpi=1 em=16px
$ ottermate window settings        # or: window 2, or a unique beginning of the name
ok settings
```

Every other verb then acts on the window chosen — `tree`, `click`, `zoom`, `resize`, `shot` — until another is.
Each window has its own tree and its own pointer, so nothing carries across: a zoom set in one window is not set
in the other. Two windows with the same title are `Inspector` and `Inspector#2`. A chosen window that closes is
reported as gone, never quietly swapped for another. Over `--script` the choice lasts for the script; one-off
commands each open their own connection, so use `--window` with them:

```bash
ottermate --window settings shot settings.png --launch ...
```

A target can name its window instead, as `window/landmark` — the same address a hyperlink uses. The command goes
to that window, and the choice stays where it was, so a one-off needs no `--window`:

```bash
ottermate click settings/theme.accent        # in the settings window, whichever one is chosen
ottermate await viewport/view.state ready
```

This works for the verbs that take a target (`click`, `move`, `drag`, `go`, `await`, ...). The verbs with no
target — `tree`, `shot`, `size` — still act on the chosen window. One socket drives every window, including one
that opens after the application starts or is closed and reopened: nothing is bound to a window at startup.

### Watching while something else drives

The socket takes up to four connections at once (`-Dautomation.connections=<n>` on the application changes
that). Any of them can read; only the one holding **the hand** can drive — `move`, `click`, `rightclick`, `drag`,
`down`, `up`, `scroll`, `touch`, `tap`, `type`, `key`, `keydown`, `keyup`, `go`, `hide`, `show`, `close`, and `zoom`, `dpi`, `resize` with a value. The first of those a
connection sends takes the hand if it is free, and closing the connection lets go. A real run against the gui
demo, A driving while B watches from a second `ottermate`:

```
A| > hand
A| ok free (this is connection 3)
A| > click 85
A| ok 92,98
B| > hand
B| ok connection 3 since +23.3s (this is connection 4)
B| > where
B| ok 92,98
B| > click 203
B| err the hand is held by connection 3 (since +23.3s)
B| ottermate: stopped at 'click 203'; --keep-going runs the rest
A| > click 43
A| ok 92,60
```

and once A's script had ended, a new connection took the hand at once:

```
B| > hand
B| ok free (this is connection 5)
B| > click 203
B| ok 92,136
```

Every one-off `ottermate <verb>` is its own connection, so it takes the hand and gives it back by itself; it is
refused only while some other connection is holding it. `hand take` and `hand release` do it explicitly — a
watcher that must not drive by accident simply never sends a driving verb. Each connection also chooses its own
`window`, so watching the settings window does not move the window the driver is in.

Watching can also mean following the flight recorder live. `stream` writes the probe's rows as they happen, for as
long as `for` says. This real run against the gui demo streamed the frame and gpu lanes for 1.5 s, while a second
`ottermate` clicked the panel button and settled. The middle is cut here; it printed 247 rows:

```
$ ottermate --port 7655 stream frame,gpu for 1500
ok stream lanes=frame,gpu from_seq=- start_seq=- oldest_seq=24747 head_seq=31651
seq,t_mono_ns,t_wall,thread,lane,kind,detail,frame
31660,10913348400,2026-10-17T22:37:34.576867100Z,vexelray-automation-5,frame,wake,injected input on Gui@2133c8f8,6
...
33299,11290368100,2026-10-17T22:37:34.954206600Z,main,frame,loop.park,forever,29
# end rows=247 over=+10.913s..+11.290s lost=0 seq=31660..33299 why=for elapsed
```

Save it to a file and `csvview` reads it like any correlation log, since `#` lines are not rows. Give `stream` a
`from <seq>` to replay a stretch the ring still holds. Leave out `for` only from a client that will send a line to
stop it: `ottermate` waits for the end of a reply, so a stream without `for` would never return to it. The
details, including why a stream of some lanes makes `csvview` report missing rows, are in
[automation.md](../reference/automation.md) §5, *Streaming the ring*.

### In a build script

The exit status is the verdict, so no output parsing:

```bash
if ottermate --quiet --script panels.txt --launch mvn exec:exec -Dautomation=0; then
    echo "scenes captured"
else
    echo "something did not answer ok"; exit 1
fi
```

| Status | Meaning | Usually |
| --- | --- | --- |
| `0` | every reply began `ok` | |
| `1` | something answered `err` | a real finding: read the reply |
| `2` | the command line | a typo; the usage is printed |
| `3` | nothing to drive | the application was not started with `--automation` |
| `4` | it went away mid-run | the application crashed — that is the finding |
| `5` | the person holds the hand | they checked in from a background run's tray icon, or have not taken a `hand give` yet; run it again to keep waiting |

A script **stops at the first `err`**, because a ladder is a sequence in which each step assumes the last
one worked: carrying on past a `click` that hit nothing leaves every later step acting on a window that is
not in the state the script assumes, and photographs it. `--keep-going` runs the rest anyway, and still
exits non-zero.

---

## 5. Things that will bite you

### `settle` waits for animation only if the host handed it the clock

`settle` waits for the frame loop to have nothing owed, and then for the timeline to go quiet — **when the
host passed one in**. An application on `vexelray-framework` does: its driver is built with the application's
clock. A host that builds `Automation` itself has to say so, or `settle` is about the frame loop alone:

```java
new Automation(gui, app.controls(), krono::quiescentAtLastTick)
```

`quiescentAtLastTick` rather than `isQuiescent`, because the driver answers on a thread of its own and the
live question is only safe from the thread that ticks; see `KronoGui.quiescentAtLastTick`.

Without it, an application mid-transition with no frame currently owed answers `ok` at once — which is what
this section used to warn about, and what the rest of it records. It was not theoretical. The same
three-line script, run twice a minute apart against the calculator before the fix:

```
> click rail.view
ok 44,434
> settle
ok v56              <- run one:  the panel is absent from the picture entirely
ok v61              <- run two:  the panel is half-faded, its buttons clipped mid-grow
```

Extra `settle`s do not help — five of them produced a **byte-identical** picture to one, because there is
nothing owed between animation ticks for `settle` to wait on.

A `sleep` verb would have been the flake this whole instrument was built to avoid, so the fix went where the
knowledge is: [automation-cli.md](../reference/automation-cli.md) §5 **V3**. One consequence to know about: a
timeline that **never** goes quiet — a repeating cue, a clock face — makes `settle` answer
`err the timeline did not go quiet within 10000ms` rather than wait forever. Wait on a landmark with `await`
in an application like that. The opposite trap is quieter: an application that beats on a timer the host does not
count answers `ok` in the gap between two beats, and the `shot` after it is mid-change. `ok` means nothing counted is
owed now, not that the window is still; a picture of a window that keeps changing waits on a landmark
([automation.md](../reference/automation.md), *what `settle` does and does not promise*).

### A window behind others, or minimized, is still driven

Nothing needs the window in front. A window covered by others draws as usual, and `shot` reads back a
real frame. A **minimized** window draws nothing, but the frame loop keeps laying it out at the size it will be
restored to. So `settle`, `tree`, `click`, `type` and `key` work unchanged, and `shot` draws the tree offscreen at
that size. Only `resize` refuses, because a minimized window has no size to set:
`err the window is minimized, so it has no size to set (it is still laid out and photographed at 1400x900)`.
Never restore or raise the window to get a picture: whoever put it out of the way meant it.

`hide` and `show` take the chosen window off the screen and bring it back, as the application's own `hide()` and
`show()` do, for checking what an application does while it has nothing up. A hidden window stays in `windows` and
is still driven. It wears the application's background icon, and once every window is hidden so does a background
run's icon in the notification area (vexelray's `docs/window-icons.md`). `show` puts the usual icon back.

`close` asks the chosen window to close the way its close button does. That button is drawn by the system, outside the
tree, so no `click` reaches it, and a synthetic Alt+F4 goes to the application rather than to the window manager.
An application that guards its close is asked first and may keep the window open, so the reply is only
`ok close asked`. What happens next is up to the application. Wait for it:

```
> close
ok close asked
> await dialog "Quit with unsaved changes?" exists
ok
```

Closing the main window quits, as the button does. Under `--launch`, that ends the run.

### Started by an agent, it runs in the background

An application launched from an agent's shell (one carrying `CLAUDECODE` or `AI_AGENT`) is a **background run**.
That covers `--launch` and anything else started there. Its windows are real: they lay out, draw, present, and
`shot` reads back real frames. But they are cloaked, never take the foreground, have no taskbar button, and get
nothing from the real keyboard and mouse. Every verb works as in a visible run, and the person at the desk never
sees it. Nothing has to be passed for this, and nothing should be passed to avoid it: `VEXELRAY_FOREGROUND=1` opens the windows
for real, and it is only for when the person asked to watch. A hook asks them before any agent command sets it. See
[background-runs.md](../plans/background-runs.md).

The one thing the person does see is the application's icon in the notification area, and its menu's **Exit Program**
lets them end the run. When they do, the run prints `vexelray: STOPPED BY USER: ...` and exits 0, and every tool call
from the session that started it is refused until they write to it. That is not a crash to retry around: stop and
talk to them.

A run with **no automation command for three minutes** ends itself, warning from the icon 30 s before. It prints
`vexelray: IDLE EXIT: ...` and exits 0, and nothing is refused afterwards: nobody stopped it, it was forgotten. Relaunch
it to go on. A command still running (an `await`) or an attached Inspector keeps it going; `-Dvexelray.background.idle=10m`
(or `0`) changes the limit for a run meant to sit. See [background-runs.md](../plans/background-runs.md#a-run-nobody-drives-ends-itself-2026-11-21).

The same menu's first entry is **Check-in** ([check-in.md](../plans/check-in.md)). It does not end anything: the
person takes the hand, the window appears for them, and the agent's driving commands and `settle` wait, answering
`pending the person holds the hand (since +41.0s)`. `ottermate` asks a `pending` reply again until its `--timeout`,
then exits **5**: run it again to keep waiting. When they choose **Check-out**, the window goes back into the
background, a waiting `settle` answers `ok v52 hand back after 1m12s (v14 -> v52)`, and a connection that had the
hand is refused its next action once as `err stale: ...` unless it read the screen first. To ask the person to do
something, in one script so the offer outlives the call:

```
printf 'hand give Please sign in with the test account, then hand it back.\nsettle\n' | ottermate --script -
```

The notification and the menu entry (`Check-in: Please sign in ...`) carry the request; the window stays hidden until
they accept. `hand take` withdraws an offer nobody took. The tray side of this has not yet been tried at a desk.

### `await` is for the application having finished thinking

`settle` is exact about the frame loop, including the click's own handler on its worker: it waits for the
frame that dispatched the click, for the handler to return, and for the frame that publishes what the handler
did. It is blind to work the application starts for itself (`Gui.async`, a thread of its own): that is not
the loop's debt, so nothing reports it. `await <landmark> <text>` waits until that landmark's accessible name contains the
text — which means an application declares readiness by *writing it down where it is legible* rather than by
a hook this tool would have to know about.

With no text, `await <landmark>` waits until a node with that landmark exists at all, and answers with its ref:

```
> await view.canvas
ok 57 "" @view.canvas
```

That is the first wait of a scene: straight after launch the tree may not be built yet, so a `settle` can answer
before the landmark is in it and a `click` on it then says there is no such landmark. Write `await <landmark>`
rather than a loop over `find`.

Both forms are bounded at 30s and say so rather than hanging:

```
> await nosuchlandmark neverappears
err no landmark 'nosuchlandmark' within 30000ms; try tree
```

Note it waits on a **name**, so it cannot stand in for the animation gap above: a panel whose name does not
change as it opens is invisible to it. Work that shows nothing at all, a save or a job's answer, is waited on as a
message instead: `hear` its topic, then `await heard` (*Waiting on a message* above).

### `shot` refuses to hand you a stale picture

It deletes the target first and waits for a new file to appear, so an `err` from `shot` means no picture was
taken — never that an older one is being passed off as this one:

```
> shot after.png
err no picture appeared at C:\work\after.png within 5000ms
```

Paths are the **application's**, resolved in *its* working directory, and it is a Windows JVM: a Unix-style
`/c/Users/...` from a Git Bash prompt becomes `C:\c\Users\...` and fails. Absolute paths with forward
slashes (`C:/work/after.png`) work everywhere.

---

## 6. Troubleshooting

| What you see | What it means |
| --- | --- |
| `ottermate: nothing is listening on localhost:7654; start the application with --automation=7654` | The socket is off. It is off by default. `--automation=7654` is the flag a `vexelray-framework` application takes when run directly, as its exe or with `java`; under Maven it is `mvn exec:exec -Dautomation=7654` (§2) |
| `ottermate: Cannot run program "mvn": CreateProcess error=2` | Windows: `mvn` is `mvn.cmd`, and `--launch` hands the line to `ProcessBuilder`, which does not consult `PATHEXT`. Name the real program |
| `ottermate: launched '...' and it did not announce a port within 60s` | The command started something, but nothing printed `automation: localhost:<port>`. Add `--automation=0` to the launched command line when it runs the application directly, or `-Dautomation=0` when it is `mvn exec:exec` |
| `ottermate: launched '...' and it exited without announcing one (status 1)` | It fell over on startup. Its own output is above, on stderr |
| `err the hand is held by connection 2 (since +4.1s)` | Another connection is driving. Reads still work; wait for it to close or `hand release`. `hand` says who |
| `err the automation socket is full: 4 connections are open …` | Four clients already attached — often a forgotten interactive `ottermate`. Close one, or start the application with `-Dautomation.connections=<n>` |
| `err no command 'shto'; try help` | The application does not know that verb. `ottermate help` lists what it does know |
| `err IllegalArgumentException: no landmark 'x'; try tree` | The commonest real failure. The landmark is not published — `tree` shows what is |
| `err IllegalArgumentException: no node 9999` | A ref from an earlier run. Refs are per-run; address by landmark instead |
| `err no topic 'Svaed' in this program's bus graph; did you mean …?` | `hear` takes only a topic the program declares. `bus graph` lists them, as its `topic` lines |
| `err not hearing dev.example.Saved; hear Saved first, before what sends it` | `heard` and `await heard` read a recorder `hear` started. Hear before acting, or the message can come before anything listens |
| `err nothing heard on dev.example.Saved containing 'x' within 30000ms; heard 3 others, the latest …` | The message never came, or came saying something else. What came instead is still unread: `heard` lists it |
| `err hear: this program declares no topics to hear …` | The application was not built by vexelray-framework's processor, or by a version from before the verbs |
| `err cannot navigate to x: gave up after 240 frames` | `go` could not reveal it. Either it does not exist, or nothing on the way opens |
| `ottermate: the application did not finish answering 'settle' within 120s` | It stopped answering. `--timeout` raises the bound; a hang is usually the finding |
| `ottermate: the application exited on its own, status 1` | Printed after a `--launch` run where the application died before being shut down |
| `err did not settle within 2000ms (frame still owed)` | The loop never caught up — a genuine stall, and worth keeping. `(a handler still running)` instead means a click handler has not returned in 2s: blocking work belongs on `Gui.async`, with `await` on a landmark |
| Two scrollbars side by side, or the whole window scrolling | A scroller inside a scroller along the same axis, usually a `Gui.minSize` taller than the window over a body that scrolls already. `tree` marks both `scrolls y`, and the application's log names them. [scrolling.md](../reference/scrolling.md) §2 and §3 |
| `err the timeline did not go quiet within 10000ms …` | Something on the clock never ends — a repeating cue. Use `await` on a landmark instead; `KronoGui.whyBusy()` names what is running |
| Non-ASCII coming back as `?` | Fixed: replies print as UTF-8. If your console still shows boxes, that is its font, not the reply |

---

## 7. What it deliberately does not do

- **It knows no verbs.** Commands are relayed as typed and replies printed as returned, so a verb added to
  `Automation` needs no change here. `ottermate help` asks the application.
- **It knows no applications.** `--launch` runs a command line it was handed. Knowing that this application
  is a Maven exec and that one a native binary is `mainframe`'s job if it is anyone's.
- **It has no image comparison, no recording, no replay, and no scene names.** A ladder is a script file;
  naming scenes in the client is how `--capture` grew the first time.
- **It offers no `--host`.** The server binds loopback and says the address is not configurable; a flag here
  would advertise a capability that does not exist.
