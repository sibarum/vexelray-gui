# Working in this repo

`vexelray-gui` is the top of a stack of sibling checkouts under `C:\Users\User\Documents\GitHub\`. Most of what
is confusing here is not in this repo, so this file is the map. [README.md](README.md) is the tour;
[docs/reference/architecture.md](docs/reference/architecture.md) is the deep version, and
[docs/README.md](docs/README.md) indexes every document by folder and status.

## The siblings, and what lives where

All of these are the author's own code and are **modifiable**. `sibarum.*` reads like a third-party groupId but
is theirs — if the right fix is in tactroller, change tactroller. A cross-repo change needs the dependency
`mvn install`ed to the local `.m2` before this repo sees it.

| Repo | What it holds |
| --- | --- |
| **vexelray** | The engine. `vexelray-canvas` (2D `Canvas`, the SDF uber-shader, `Color`), `vexelray-text` (MSDF), `vexelray-vulkan` (Panama Vulkan, `SampledImage`, `SampledColorTarget`), `vexelray-os-*` (windowing, no GLFW) — **and `vexelray-surface` + `vexelray-technique-sdf`, which is where 3D content belongs.** See below. |
| **tactroller** | Input middleware. **Every** device event — keys, pointer, scroll, typed characters — flows through it. There is no side channel. |
| **atchung** | The typed bus: topics and versioned `State<T>`. Input in, mutations through. |
| **supirvast** | `vastir` — the expression IR the engine's shaders are authored in. |
| **kronometer** | Timing and animation, wrapped here as `vexelray-gui-krono`. |
| **vexplore**, **text-editor-vexel-demo** (VexelRay IDE), **Rasterware**, **mainframe** (a terminal over ConPTY), **calculator-vexel-demo**, **vexelray-sim-physics** (Fluid Sim and Rigid Sim) | Applications built on this framework, all through `vexelray-framework`. They are where a renderer or a technique lives when it is the consumer's rather than the framework's. `vexelray-designer` is still on disk but is not kept compiling. |

## Drawing something: pick the lane before writing code

This is the choice that is most often got wrong, because `vexelray-gui-draw` is in this repo and the alternative
is not:

- **Flat marks in a box** — `Sketch` → `Picture` → `Node.picture(...)`. Charts, axes, grids, markers, labels,
  enclosure bands. Also exports as SVG, which is the one thing the other lanes cannot do.
  [docs/reference/drawing.md](docs/reference/drawing.md).
- **Shape in world space** — `dev.vexelray.surface.Surface` (repo `vexelray`), lowered by `SurfaceCompiler`,
  marched by `dev.vexelray.technique.sdf.SdfComposer`, into a target from `GuiApp.viewport(w, h)`, shown as
  `Node.image(...)`. **If the subject has depth, is lit, or will be orbited, it goes here** — a picture of it is
  a hand-maintained projection. [docs/reference/architecture.md §6.9](docs/reference/architecture.md), and
  [docs/reference/drawing.md §7](docs/reference/drawing.md) for the decision.
- **Usually both.** `vexelray-designer`'s `Viewport` marches the subject and sketches the grid over it, on one
  node. The subject is marched; the annotations are sketched.

**This repo does not depend on `vexelray-surface` or `vexelray-technique-sdf`** — the framework supplies the
target and the box that samples, and the *application* brings the technique (`vexelray-designer`'s pom has
`vexelray-gui-draw` and `vexelray-technique-sdf` side by side). So `Surface` will not be on the classpath while
you are working in this reactor. That is the layering, not a verdict on the lane.

Note the word collides: a *plot* surface (`z = f(x, y)` over a `Cell`, in `vexelray-gui-plot`) is unrelated to
the engine's `Surface`, and renders as enclosure boxes for the reasons in
[docs/reference/reliable-plotting.md](docs/reference/reliable-plotting.md).

## Constraints that are not visible in the code

- **A widget, in any repo, runs code in the frame through `Seams`, and nothing else.** `Seams.of(gui)` (`spi`) is the
  widget library's and the host's: input handlers, resize, menus, drag and drop, the read models, and a moving
  widget's asked half (`ask`). An application uses `gui.hear`, declared chords and menus, and `@Draw` instead. Before
  proposing any new way onto the GUI thread, read [docs/reference/seams.md](docs/reference/seams.md); the door you
  want is probably there already.

- **`Gui`, `TitleBar`, `Keymap` and `Settings` are what an application holds, so every public member says how long it
  will stay.** Each carries `@Stability(FROZEN)` (an application calls it) or `@Stability(EXPERIMENTAL)`, and has a row
  in [docs/reference/stability.md](docs/reference/stability.md); a test in the owning module fails on either missing.
  A new member is experimental. One that only this repo's host or widgets need goes on `Seams`, not `Gui`.

- **An application an agent starts is a background run, and that is not optional.** `CLAUDECODE`/`AI_AGENT` in the
  environment make every window cloaked, never activated and deaf to the real devices (`dev.vexelray.os.BackgroundRun`,
  [docs/plans/background-runs.md](docs/plans/background-runs.md)). Verbs and `shot` work as in a visible run. Never
  set `VEXELRAY_FOREGROUND` or clear those variables unless the person asked to watch; a hook will ask them. The run's
  notification-area icon has **Exit Program**; `STOPPED BY USER` in a log or a refused tool call means the person
  ended it on purpose: stop and talk to them, never relaunch around it. `IDLE EXIT` is different: the run had no
  automation command for three minutes and ended itself (nobody stopped it); relaunch it if you still need it.
- **Vulkan, the window and present stay on the main thread.** Startup latency is fixed cosmetically, never by
  moving them.
- **All input arrives through tactroller, on the bus.** Adding a device-event path that bypasses it is a bug
  even when it works.
- **Auto-repeat is command-keys-only.** Typed characters never repeat.
- **Nothing appears, moves or grows on hover.** Reserve the space; show a scrollbar on overflow, not on
  proximity.
- **No sealed `switch` and no throwing `default`.** Both put behaviour outside the type it belongs to; invert to
  a method or a sink. `Picture.Mark` (open) with `Picture.Sink` (closed, no defaults) is the pattern.
- **`Ramp` is the motion seam, and the word collides.** A colour ramp is also a ramp — the commoner meaning in a
  drawing framework, and the one `ColorPicker` uses internally. Never *import* `dev.vexelray.gui.widget.Ramp`
  into a file whose own package already has a `Ramp`: the import silently shadows the package member, with no
  complaint at the import, and every `Ramp` in the file changes meaning. Write it out in full at the use site
  (the first `calculator-vexel-demo` had a `Ramp` enum of colour maps and lost a working colour picker to this
  once).

## Building

Siblings install in dependency order, then this repo. `vexelray-framework/bootstrap.sh` does it: it clones what is
missing beside it, builds `imagelib-wrapper`'s native library (`imagelib-wrapper-<os>/native/build.sh`, which needs
a Rust toolchain) and `ffmpeg-wrapper`'s video encoder (`ffmpeg-wrapper-record-<os>/native/build.sh`, which needs
MSYS2 on Windows), and installs `vexelray-build` through `vexelray-framework` and `vexelray-codec` in order. `--from <repo>` reinstalls
from that repo onward. `vexelray-framework/docs/getting-started.md` §2 is the full walk-through:

```bash
../vexelray-framework/bootstrap.sh
../vexelray-framework/bootstrap.sh --from vexelray-gui
```

The interactive showcase, and the headless capture that works without an input backend:

```bash
mvn -pl vexelray-gui-demo -am compile exec:exec
```

```bash
mvn -pl vexelray-gui-demo exec:exec -Ddemo.args=--capture
```
