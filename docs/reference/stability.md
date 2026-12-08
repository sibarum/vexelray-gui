# Stability: what an application may hold on to

**Landed 2026-11-16.** `dev.vexelray.gui.core.Stability` marks every public member of the four types an application is
handed (`Gui`, `TitleBar`, `Keymap`, `Settings`) `FROZEN` or `EXPERIMENTAL`, a test in each owning module refuses one
that is unmarked, and the tables in §6 are the census each mark was taken from, held to the class files by the same
tests. This page is the map; the marker's own contract is its Javadoc.

## 1. Why vexelray-gui has a marker of its own

vexelray-framework's `Shell` hands an application `Gui`, `TitleBar`, `Settings` and the rest, so an application holds
this repo's types directly, and v1's promise ("no major refactor of an application afterwards", the framework's
`docs/v1.md`) is no stronger than theirs. The framework's TODO calls this *the seventh surface*, and two rulings settle
it:

- **2026-09-28: `Gui` is frozen**, the subset applications use, with the remainder marked experimental. And: hide or
  delete what nothing needs; delete is preferred.
- **2026-11-16: the rest is frozen by marking.** vexelray-gui gets a stability marker of its own, every public method of
  `Gui`, `TitleBar`, `Keymap` and `Settings` a view can reach carries it, and a test fails on one that does not.

The framework's `@Stability` cannot be used here: it sits above this repo in the dependency order. So this one mirrors
it: the same two levels, the same `CLASS` retention, and the same refusal to be checked by a processor (a check would
be a new compile error, which v1 says a release may not add). It differs in one way: it marks **members** as well as
types, because the ruling is per method. On a type the mark is the type's own (that it exists under this name), and
all four types are `FROZEN`.

## 2. What earns `FROZEN`

Use, not age. A member is `FROZEN` when:

1. **Some application on the stack, or the code the framework's template writes into every new one, calls it** (§5
   says how that was counted). An application's tests count: a test that breaks is a refactor of that application. Or,
2. **it is plainly the other half of one that is called**, and its mark says so in a comment. Four kinds, and no
   others:
   - the setter of a getter applications read, or the getter of a setter they call (`reducedMotion(boolean)`,
     `theme(Theme)`, `clipboard(TextClipboard)`, `TitleBar.wordmark()`);
   - an overload that is sugar for a frozen one (`TitleBar.wordmark(String)`);
   - the inverse of a frozen operation (`blur()`, of `focus(Node)`);
   - the typed accessors of one store, beside the ones that are called (`Settings`' `getLong`, `putLong`,
     `getBoolean`, `putBoolean`, `putFloat`).

Everything else is `EXPERIMENTAL`: it works, and it may be renamed, restructured, moved onto `Seams` or deleted before
the freeze. That includes what the framework calls on an application's behalf (the motion knobs `WindowMotion` sets,
the zoom range `Appearance` sets, `Keymap.persist`): the framework is the author's own and moves with this repo, so
its use alone freezes nothing. An application that calls an experimental member is not wrong; it is betting that the
member stays, and the census will count it next time.

## 3. How it is held

| What | Held by |
| --- | --- |
| Every public constructor, method and field of `Gui` and `Settings`, and each type, is marked | `vexelray-gui-core`'s `StabilityMarksTest` |
| The same for `TitleBar` | `vexelray-gui-widget`'s `StabilityMarksTest` |
| The same for `Keymap` | `vexelray-gui-keymap`'s `StabilityMarksTest` |
| §6 says exactly what the marks say: a row per member, the same level, no row for a member that is gone | the same three tests (`theCensusSaysWhatTheMarksSay`) |

The tests read the marks off the class files with `java.lang.classfile` (`StabilityMarks`, in core's test jar), since
`CLASS` retention is invisible to reflection, which is the point: nothing reads the marks at run time.

**Adding a public member** to one of the four fails the build until it is marked and has a row in §6. Mark it
`EXPERIMENTAL` unless an application already calls it or it is plainly the other half of one that is. **Promoting** a
member to `FROZEN` needs a caller, written in its row. **Demoting or removing** a frozen one is the breaking change v1
is about, and wants the framework's v1 rules, not this page.

**Not covered yet:** the public types nested in these (`TitleBar.Wordmark`, `Keymap.Bound`), and every other type an
application reaches through them (`Node`, `Theme`, `Action`, `Menu` and the rest). The ruling names the four; the
others are the framework's freeze pass.

## 4. What moved, and what went

The census found members public on `Gui` only for this repo's own host and widgets: their Javadoc already called them
"the renderer's", "the host's question", "a widget records here", and no application, nor the framework, nor any
sibling repo on disk called them. They moved to `Seams` (§ *What is on it* in [seams.md](seams.md)), where the host's and
the widget library's seams already are, unchanged in contract: `gui.frameOwed()` is now `Seams.of(gui).frameOwed()`.

| Moved to `Seams` | Who called it |
| --- | --- |
| `takeDrawNeeded()`, `takeDrawnCauses()` | core's `GuiWindow` (the host draws on change); core tests |
| `drawnTheme()`, `drawnThemeBefore()` | core's `TreeRenderer` and `GuiWindow`; core, widget and harness tests |
| `resizeBorderPx()` | core's `GuiWindow` (the window's hit test); core tests |
| `dpi(float)` | `vexelray-gui-automation` (the `dpi` verb); typeset and widget tests |
| `rootEmPx()` | `vexelray-gui-typeset`, the widgets that solve in pixels (`Board`, `ContextMenu`, `ListView`, `Select`, `SplitPane`, `Table`), core's `TreeRenderer`, automation, the demo |
| `frameOwed()`, `awaitNothingOwed(long, TimeUnit)`, `whatIsOwed()` | automation's `settle`, core's `GuiApp`; core, widget and automation tests |
| `nanosUntilDue()` | core's `GuiApp` (the loop's park); core and widget tests |
| `animationClock(AnimationClock)`, `animationClock()` | `vexelray-gui-krono`'s `KronoGui`; core's `GuiApp` |
| `systemReducedMotion(Boolean)`, `suiteGraphics(Boolean, Boolean)` | core's `GuiApp` and `SuiteGraphics`; core tests |
| `displaceWalks()` | core's and krono's tests only: a measure of the loop |
| `focusState()` | core's `TreeRenderer` (the focus ring); widget's `Board` and `FindBar`; tests |
| `historyFor(Node)` | widget's `TextField` and `ValueUndo` |
| `releaseClaimAny(Node)` | keymap's `KeymapEditor`; its pair, `claimAny`, was already on `Seams` |
| `ridePointer()` | widget's `Board`; automation tests. Its host half, `onPointerWarp`, was already on `Seams` |
| `dragSession()` | core, widget and automation tests; `Seams.drag()` is its published state |

| Deleted | Why |
| --- | --- |
| `Gui.releaseClaim(Node, Shortcut)` | Its Javadoc said it was "kept so code compiled against it before still links": legacy, which v1 does not keep. A `Shortcut` is a `Trigger`, so every call compiles unchanged against `releaseClaim(Node, Trigger)`; one compiled before (VexelRay IDE's `FormattedView`) relinks on its next build |

**Left where it is, noted:** some experimental members are public only for a sibling module and could move the same
way, but are not plainly a seam, so they stay on `Gui` until someone decides: `windowKey(String)` (set by `GuiApp`, but
its Javadoc invites an application that embeds a `Gui` to set it), `navigate` (automation and `TextField`, but meant
for applications and tests too), `releaseNode`, `transfer` and `scroller` (widgets only), `undo`/`redo` (`TextField`;
meant for an application's Undo button). And one frozen member says of itself that an application has no reason to
call it: `wakeForInput()`, which `vexelray-mini`'s benchmark and the physics demos' `OrbitControl` call. The census
counts what is called, so it is frozen, and its Javadoc is the thing to revisit.

## 5. How the census was taken

**When:** 2026-11-16. **What:** every `.java` under `C:/Users/User/Documents/GitHub` that is an application on this
stack, main and test sources, excluding `target/`, `.claude/worktrees` and `vexelray-designer` (not kept compiling);
plus the framework template's `files/`. The applications: `Pix` (Rasterware), `calculator-vexel-demo`, `mainframe`,
`phasearray`, `pontif-framework` (Pontif Playground), `text-editor-vexel-demo` (VexelRay IDE), `vex-4mat`,
`vex-suite-common` (what Vexplore and Rasterware share, `TerminalScreen` included), `vexelray-inspector`,
`vexelray-maistro`, `vexelray-mini`, `vexelray-scheduler`, `vexelray-sim-physics` (the fluid and rigid demos) and
`vexplore`. The moved repos `vexelray-sim-core`, `-fluid` and `-rigid`, the other worktrees of this repo, of the
framework and of the codec, and `pix-linux-old` are copies, and were not counted.

**How:** a call was counted where its receiver is declared in the same file as one of the four types (each such file
checked to import the right one), or is an accessor that returns one (`shell.gui()`, `window.titleBar()`,
`shell.keymap()`); chained calls (`settings.putString(...).putList(...).save()`) were read by hand. The class files in
the applications' `target/` were read as well, for what the source does not spell (a `try`-with-resources `close()`, a
constant inlined at compile time, which overload a call resolved to), and only where the source confirms them, since
some are older than their source. The framework, `vexelray-codec` and this repo's own modules were counted too, for
the "who calls it" column, but freeze nothing (§2).

**What the census found besides marks.** `vex-suite-common`, `vexplore`, `vexelray-scheduler` and
`vexelray-sim-physics` still call members that left `Gui` before this census (`onClick`, `onResize`, `onState`,
`shortcut`, `offload`, `modifiers`, `zoom()`): they build against an older vexelray-gui. Their calls on members that are
still here were counted.

## 6. The census

`template` is the framework template's `files/`, which every generated application starts from. An application named
with *(tests)* calls it only from its tests. After the `·`, who else calls it: the framework, `vexelray-codec`, and
this repo's own modules.

| | Frozen | Experimental | Moved to `Seams` | Deleted |
| --- | --- | --- | --- | --- |
| `Gui` (and the type) | 44 | 45 | 21 | 1 |
| `TitleBar` (and the type) | 9 | 11 | 0 | 0 |
| `Keymap` (and the type) | 6 | 18 | 0 | 0 |
| `Settings` (and the type) | 17 | 1 | 0 | 0 |

### Gui

| Member | Mark | Who calls it |
| --- | --- | --- |
| `Gui` | FROZEN | the type itself |
| `Gui()` | FROZEN | pontif-framework (tests), vexelray-sim-physics (tests) · vexelray-gui: most modules' tests |
| `Gui(Atchung)` | FROZEN | vex-suite-common (tests) · framework: shell; vexelray-codec (tests) |
| `Gui(Atchung, String)` | EXPERIMENTAL | no application · framework: shell (a window per name) |
| `bus()` | FROZEN | text-editor-vexel-demo, vex-suite-common, vexelray-mini · framework: shell; vexelray-codec; vexelray-gui: every module |
| `name()` | EXPERIMENTAL | no application · vexelray-gui: core (tests) |
| `address(String)` | FROZEN | vex-suite-common (`TerminalScreen`) · vexelray-gui: core, widget |
| `zoom(float)` | FROZEN | vexelray-scheduler · vexelray-gui: automation, widget, demo |
| `zoomRange(float, float, float)` | EXPERIMENTAL | no application · framework: shell (`Appearance`) |
| `zoomIn()` | FROZEN | template, Pix, calculator-vexel-demo, phasearray, text-editor-vexel-demo, vex-4mat, vexelray-maistro, vexplore · vexelray-gui: widget, demo |
| `zoomOut()` | FROZEN | template, Pix, calculator-vexel-demo, phasearray, text-editor-vexel-demo, vex-4mat, vexelray-maistro, vexplore · vexelray-gui: widget, demo |
| `resetZoom()` | FROZEN | template, Pix, calculator-vexel-demo, phasearray, text-editor-vexel-demo, vex-4mat, vexelray-maistro, vexplore · vexelray-gui: widget, demo |
| `minSize(Length, Length)` | EXPERIMENTAL | no application · framework: shell (`About`, `VexelApplication`); vexelray-gui: demo |
| `resizeBorder(Length)` | EXPERIMENTAL | no application · vexelray-gui: core (tests) |
| `semanticSnapshot()` | FROZEN | vexelray-mini · vexelray-gui: automation, widget, demo |
| `layoutSnapshot()` | FROZEN | vexelray-mini · vexelray-gui: automation |
| `menu(Node, Menu)` | FROZEN | calculator-vexel-demo, mainframe |
| `input()` | FROZEN | pontif-framework (tests), vex-suite-common (tests) · framework: shell; vexelray-codec; vexelray-gui: automation, harness, krono |
| `secretary()` | EXPERIMENTAL | nothing (new 2026-11-20, frame-loop.md step 4) |
| `gestures()` | EXPERIMENTAL | nothing |
| `clicks()` | FROZEN | mainframe · vexelray-gui: widget |
| `transfer()` | EXPERIMENTAL | no application · vexelray-gui: widget (`TreeView`) |
| `transfer(Transfer)` | EXPERIMENTAL | no application · vexelray-gui: widget (`TreeView`) |
| `releaseNode(Node)` | EXPERIMENTAL | no application · vexelray-gui: widget |
| `focusable(Node, boolean)` | FROZEN | calculator-vexel-demo, text-editor-vexel-demo, vex-suite-common, vexelray-inspector · vexelray-gui: keymap, widget |
| `focus(Node)` | FROZEN | template, calculator-vexel-demo, mainframe, phasearray, text-editor-vexel-demo, vex-4mat, vexelray-maistro, vexplore · vexelray-gui: keymap, widget |
| `blur()` | FROZEN | no application; judged: the inverse of `focus(Node)` |
| `landmark(String, Node)` | FROZEN | template, Pix, calculator-vexel-demo, mainframe, phasearray, text-editor-vexel-demo, vex-4mat, vex-suite-common, vexelray-inspector, vexelray-maistro, vexelray-scheduler, vexelray-sim-physics, vexplore · framework: shell; vexelray-codec |
| `clearLandmark(String)` | FROZEN | vexelray-maistro |
| `landmarkNode(String)` | EXPERIMENTAL | nothing |
| `navigate(String)` | EXPERIMENTAL | no application · vexelray-gui: automation, widget (`TextField`) |
| `navigate(Address)` | EXPERIMENTAL | no application · vexelray-gui: automation |
| `windowKey(String)` | EXPERIMENTAL | no application · vexelray-gui: core (`GuiApp`), widget (`Popout`) |
| `windowKey()` | EXPERIMENTAL | no application · vexelray-gui: automation, core, widget |
| `claim(Node, Trigger, ClaimScope, Sender, Object)` | FROZEN | calculator-vexel-demo, text-editor-vexel-demo, vex-suite-common, vexplore |
| `draggable(Node, Payload)` | EXPERIMENTAL | no application · vexelray-gui: core (tests) |
| `releaseClaim(Node, Trigger)` | FROZEN | text-editor-vexel-demo · vexelray-gui: keymap, widget |
| `history(Node, History, ClaimScope)` | EXPERIMENTAL | no application · vexelray-gui: core (`history(History)` is it, on the root) |
| `history()` | FROZEN | mainframe, text-editor-vexel-demo, vexplore |
| `undo(History)` | EXPERIMENTAL | no application · vexelray-gui: widget (`TextField`) |
| `redo(History)` | EXPERIMENTAL | no application · vexelray-gui: widget (`TextField`) |
| `history(History)` | FROZEN | mainframe, text-editor-vexel-demo (tests) · framework: shell |
| `focusEvents()` | FROZEN | calculator-vexel-demo, text-editor-vexel-demo · vexelray-gui: keymap, widget, demo |
| `cursor(Node, CursorShape)` | FROZEN | Pix, calculator-vexel-demo, vex-suite-common · vexelray-gui: keymap, widget |
| `dragLocksPointer(Node, boolean)` | FROZEN | vexelray-sim-physics |
| `dragRelease(DragRelease)` | EXPERIMENTAL | no application · vexelray-gui: demo |
| `dragRelease()` | EXPERIMENTAL | no application · vexelray-gui: demo |
| `scrollGlide(Duration)` | EXPERIMENTAL | no application · framework: shell |
| `focusFade(Duration)` | EXPERIMENTAL | no application · framework: shell |
| `zoomGlide(Duration)` | EXPERIMENTAL | no application · framework: shell |
| `zoomSizesWindow(boolean)` | FROZEN | Pix |
| `flatShading(boolean)` | EXPERIMENTAL | no application · vexelray-gui: core (tests) |
| `flatShading()` | EXPERIMENTAL | no application · vexelray-gui: core (the renderer) |
| `reducedMotion(boolean)` | FROZEN | no application; judged: the setter of `reducedMotion()` · vexelray-gui: core (tests) |
| `reducedMotion()` | FROZEN | vexelray-inspector, vexelray-mini · vexelray-gui: krono, widget |
| `simplifiedGraphics(boolean)` | EXPERIMENTAL | no application · vexelray-gui: core (tests) |
| `simplifiedGraphics()` | EXPERIMENTAL | no application · vexelray-gui: core (`SlowFrames`) |
| `graphics(Settings)` | EXPERIMENTAL | no application · vexelray-gui: core (tests) |
| `theme()` | FROZEN | Pix, calculator-vexel-demo, mainframe, phasearray, pontif-framework, text-editor-vexel-demo, vex-4mat, vex-suite-common, vexelray-inspector, vexelray-maistro, vexelray-mini, vexelray-sim-physics · framework: shell; vexelray-codec |
| `theme(Theme)` | FROZEN | no application; judged: the setter of `theme()` · framework: shell (`Appearance`) |
| `themePending()` | EXPERIMENTAL | new (runtime-themes.md R5, 2026-11-20): whether a swap to a theme whose code differs is still waiting for its shader |
| `requestFrame()` | FROZEN | vexelray-sim-physics (tests) · vexelray-gui: core, widget |
| `clipboard(TextClipboard)` | FROZEN | no application; judged: the setter of `clipboard()` · framework: shell |
| `clipboard()` | FROZEN | template, phasearray, text-editor-vexel-demo, vex-4mat, vex-suite-common, vexelray-inspector, vexelray-maistro · framework: shell; vexelray-gui: widget |
| `root()` | FROZEN | template, Pix, calculator-vexel-demo, mainframe, phasearray, pontif-framework, text-editor-vexel-demo, vex-4mat, vex-suite-common, vexelray-inspector, vexelray-maistro, vexelray-mini, vexelray-scheduler, vexelray-sim-physics, vexplore · framework: shell; vexelray-codec |
| `box()` | FROZEN | Pix, calculator-vexel-demo, mainframe, phasearray, pontif-framework, text-editor-vexel-demo, vex-suite-common, vexelray-inspector, vexelray-maistro, vexelray-scheduler, vexelray-sim-physics, vexplore · framework: shell; vexelray-codec |
| `row()` | FROZEN | template, Pix, calculator-vexel-demo, mainframe, phasearray, pontif-framework, text-editor-vexel-demo, vex-4mat, vex-suite-common, vexelray-inspector, vexelray-maistro, vexelray-scheduler, vexelray-sim-physics, vexplore · framework: shell; vexelray-codec |
| `column()` | FROZEN | template, Pix, calculator-vexel-demo, mainframe, phasearray, pontif-framework, text-editor-vexel-demo, vex-4mat, vex-suite-common, vexelray-inspector, vexelray-maistro, vexelray-scheduler, vexelray-sim-physics, vexplore · framework: shell; vexelray-codec |
| `scroller(Node)` | EXPERIMENTAL | no application · vexelray-gui: scroll |
| `text(String)` | FROZEN | template, Pix, calculator-vexel-demo, mainframe, phasearray, pontif-framework, text-editor-vexel-demo, vex-4mat, vex-suite-common, vexelray-inspector, vexelray-maistro, vexelray-mini, vexelray-scheduler, vexelray-sim-physics, vexplore · framework: shell; vexelray-codec |
| `mailbox(Topic, Subscriber, int)` | FROZEN | calculator-vexel-demo, mainframe · framework: shell; vexelray-gui: keymap, widget |
| `mailbox(Topic, Subscriber, int, Set)` | EXPERIMENTAL | no application · framework: shell |
| `mailbox(String, Topic, Subscriber, int, Set)` | EXPERIMENTAL | no application · framework: shell (each `@View` mailbox the generated wiring names) |
| `mailbox(Topic, Object, Subscriber)` | FROZEN | pontif-framework, vex-suite-common, vexelray-maistro, vexelray-sim-physics · framework: shell; vexelray-gui: keymap, widget |
| `hear(Node, NodeEvent, Subscriber)` | FROZEN | Pix, calculator-vexel-demo, phasearray, pontif-framework, vexelray-inspector, vexelray-maistro |
| `batch(Runnable)` | FROZEN | vex-suite-common, vexelray-scheduler · vexelray-gui: widget, demo |
| `wakeForInput()` | FROZEN | vexelray-mini, vexelray-sim-physics · vexelray-gui: automation (§4: its Javadoc says applications have no reason to) |
| `motion(LayoutMotion)` | EXPERIMENTAL | no application · framework: shell (`WindowMotion`); vexelray-gui: demo |
| `motion()` | EXPERIMENTAL | no application · vexelray-gui: core (tests) |
| `enterMotion(EnterMotion)` | EXPERIMENTAL | no application · framework: shell (`WindowMotion`) |
| `enterMotion()` | EXPERIMENTAL | no application · vexelray-gui: core (tests) |
| `exitMotion(ExitMotion)` | EXPERIMENTAL | no application · framework: shell (`WindowMotion`) |
| `exitMotion()` | EXPERIMENTAL | no application · vexelray-gui: core (tests) |
| `paintMotion(PaintMotion)` | EXPERIMENTAL | no application · framework: shell (`WindowMotion`); vexelray-gui: demo |
| `paintMotion()` | EXPERIMENTAL | no application · vexelray-gui: core (the renderer) |
| `close()` | FROZEN | pontif-framework (tests), vex-suite-common (tests) · vexelray-gui: most modules' tests |
| `FLAT_SHADING` | EXPERIMENTAL | no application · vexelray-gui: core (`SuiteGraphics`) |
| `REDUCED_MOTION` | EXPERIMENTAL | no application · vexelray-gui: core (`SuiteGraphics`) |
| `SIMPLIFIED_GRAPHICS` | EXPERIMENTAL | no application · vexelray-gui: core (`SuiteGraphics`) |
| `FLAT_SHADING_PROPERTY` | EXPERIMENTAL | no application · vexelray-gui: core (tests) |
| `REDUCED_MOTION_PROPERTY` | EXPERIMENTAL | no application · vexelray-gui: core (tests) |
| `SIMPLIFIED_GRAPHICS_PROPERTY` | EXPERIMENTAL | no application · vexelray-gui: core (tests) |

### TitleBar

| Member | Mark | Who calls it |
| --- | --- | --- |
| `TitleBar` | FROZEN | the type itself |
| `TitleBar(Gui, WindowControls, String)` | EXPERIMENTAL | no application · framework: shell; vexelray-gui: keymap (`KeymapWindow`), demo |
| `node()` | FROZEN | template, Pix, calculator-vexel-demo, mainframe, phasearray, text-editor-vexel-demo, vex-4mat, vex-suite-common, vexelray-inspector, vexelray-maistro, vexelray-mini, vexelray-scheduler, vexelray-sim-physics, vexplore · framework: shell; vexelray-codec |
| `instruments(List)` | EXPERIMENTAL | no application · framework: shell, automation |
| `instruments()` | EXPERIMENTAL | no application · framework: automation |
| `controls(WindowControls)` | EXPERIMENTAL | no application · framework: shell; vexelray-gui: widget (`Modals`), demo |
| `commands(WindowSpec)` | EXPERIMENTAL | no application · framework: shell; vexelray-gui: keymap, demo |
| `title(String)` | FROZEN | template, Pix, calculator-vexel-demo, mainframe, phasearray, pontif-framework, text-editor-vexel-demo, vex-4mat, vex-suite-common, vexelray-inspector, vexelray-maistro, vexelray-scheduler |
| `icon(Node)` | EXPERIMENTAL | no application · vexelray-gui: widget |
| `wordmark(Wordmark)` | FROZEN | Pix, mainframe, text-editor-vexel-demo, vexelray-inspector |
| `wordmark(String)` | FROZEN | no application; judged: sugar for `wordmark(Wordmark)` · framework: shell |
| `wordmark()` | FROZEN | no application; judged: the getter of `wordmark(Wordmark)` · framework: shell |
| `onMark(String, Sender, Object)` | EXPERIMENTAL | no application · vexelray-gui: widget (`Hosting`) |
| `icon(GuiApp, Icon)` | EXPERIMENTAL | no application · framework: shell |
| `icon(ImageSdg)` | EXPERIMENTAL | no application · framework: shell |
| `glyphs(IconSource, IconSource, IconSource, IconSource)` | EXPERIMENTAL | no application · vexelray-gui: widget (tests) |
| `addLeading(Node)` | FROZEN | vexelray-inspector |
| `menuLandmark(String)` | EXPERIMENTAL | no application (Rasterware's, MainFrame's and VexelRay IDE's landmark Javadoc name it for scripts) · vexelray-gui: widget |
| `menu(String, String, Menu)` | FROZEN | Pix, mainframe, text-editor-vexel-demo |
| `open(String)` | FROZEN | text-editor-vexel-demo |
| `MARK` | FROZEN | vexelray-mini |

### Keymap

| Member | Mark | Who calls it |
| --- | --- | --- |
| `Keymap` | FROZEN | the type itself |
| `Keymap(Gui)` | FROZEN | vex-suite-common · framework: shell |
| `action(String, String, Trigger...)` | FROZEN | template, Pix, calculator-vexel-demo, mainframe, phasearray, text-editor-vexel-demo, vex-4mat, vex-suite-common, vexelray-inspector, vexelray-maistro, vexplore · framework: shell; vexelray-codec |
| `action(String)` | FROZEN | template (tests), mainframe (tests), vex-4mat (tests) |
| `hold(String, String, Shortcut...)` | EXPERIMENTAL | nothing yet (hold.md step 6) |
| `actions()` | EXPERIMENTAL | no application · framework: shell (`KeyBindings`); vexelray-gui: keymap |
| `attach(Gui)` | EXPERIMENTAL | no application · vexelray-gui: keymap |
| `paused(boolean)` | FROZEN | mainframe |
| `paused()` | FROZEN | mainframe |
| `chords(Action)` | FROZEN | template (tests), mainframe (tests), vex-4mat (tests) · vexelray-gui: keymap |
| `holder(Trigger, Action)` | EXPERIMENTAL | nothing |
| `bind(Action, List)` | EXPERIMENTAL | no application · vexelray-gui: keymap (`KeymapEditor`) |
| `unbind(Action)` | EXPERIMENTAL | no application · vexelray-gui: keymap (tests) |
| `reset(Action)` | EXPERIMENTAL | no application · vexelray-gui: keymap (`KeymapEditor`) |
| `resetAll()` | EXPERIMENTAL | no application · vexelray-gui: keymap (`KeymapEditor`) |
| `text()` | EXPERIMENTAL | no application · vexelray-gui: keymap (tests) |
| `load(String)` | EXPERIMENTAL | no application · vexelray-gui: keymap (tests) |
| `load(Overrides)` | EXPERIMENTAL | no application · vexelray-gui: keymap |
| `load(Settings)` | EXPERIMENTAL | no application · vexelray-gui: keymap |
| `load(Settings, String)` | EXPERIMENTAL | no application · vexelray-gui: keymap |
| `save(Settings)` | EXPERIMENTAL | no application · vexelray-gui: keymap |
| `save(Settings, String)` | EXPERIMENTAL | no application · vexelray-gui: keymap |
| `persist(Settings)` | EXPERIMENTAL | no application · framework: shell; vexelray-gui: demo |
| `persist(Settings, String)` | EXPERIMENTAL | no application · vexelray-gui: keymap |
| `SETTINGS_KEY` | EXPERIMENTAL | no application · vexelray-gui: keymap |

### Settings

`Settings` is `vexelray-runtime-home`'s since the framework moved onto the runtime (its `runtime-migration.md`, D14,
2026-12-08). It keeps every mark below, as `dev.vexelray.runtime.api.Stability`, the same two levels on the same
members; `vexelray-gui-core`'s `StabilityMarksTest` reads either marker and still holds the table to the class file.

| Member | Mark | Who calls it |
| --- | --- | --- |
| `Settings` | FROZEN | the type itself |
| `open(String)` | EXPERIMENTAL | no application · framework: shell (an application is handed its store); vexelray-gui: demo |
| `at(Path)` | FROZEN | mainframe (tests), text-editor-vexel-demo (tests), vexelray-sim-physics (tests) · framework: shell (tests); vexelray-gui: core |
| `path()` | FROZEN | mainframe, text-editor-vexel-demo |
| `save()` | FROZEN | template, mainframe, phasearray, text-editor-vexel-demo, vex-4mat, vexelray-maistro, vexelray-sim-physics, vexplore · framework: shell; vexelray-gui: keymap |
| `getString(String, String)` | FROZEN | template, mainframe, phasearray, text-editor-vexel-demo, vex-4mat, vexelray-maistro, vexplore · framework: shell |
| `putString(String, String)` | FROZEN | template, mainframe, phasearray, text-editor-vexel-demo, vex-4mat, vexelray-maistro, vexplore · framework: shell |
| `getInt(String, int)` | FROZEN | vexelray-sim-physics (tests) · framework: shell |
| `putInt(String, int)` | FROZEN | mainframe, vexelray-sim-physics (tests) |
| `getLong(String, long)` | FROZEN | no application; judged: one of the store's typed accessors · framework: shell |
| `putLong(String, long)` | FROZEN | no application; judged: one of the store's typed accessors · vexelray-gui: core (tests) |
| `getFloat(String, float)` | FROZEN | mainframe · framework: shell |
| `putFloat(String, float)` | FROZEN | no application; judged: the setter of `getFloat` · vexelray-gui: core |
| `getBoolean(String, boolean)` | FROZEN | no application; judged: one of the store's typed accessors · framework: shell; vexelray-gui: core |
| `putBoolean(String, boolean)` | FROZEN | no application; judged: one of the store's typed accessors · vexelray-gui: core |
| `getList(String)` | FROZEN | template, phasearray, text-editor-vexel-demo, vex-4mat · framework: shell; vexelray-gui: keymap |
| `putList(String, List)` | FROZEN | template, phasearray, text-editor-vexel-demo, vex-4mat, vexplore · vexelray-gui: keymap |
| `remove(String)` | FROZEN | mainframe, vexelray-sim-physics · vexelray-gui: core |
| `has(String)` | FROZEN | vexelray-sim-physics · vexelray-gui: core |
