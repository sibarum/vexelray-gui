# Background runs: driving an application nobody can see or touch

Status: **Landed 2026-10-18 on Windows.** Linux and macOS have no background window yet. Proposed 2026-10-11 from a
MainFrame session in which the person at the desk and an agent driving MainFrame with `ottermate` kept getting in each
other's way. The rest of this document is the proposal as written. What landed differs from it in one deliberate way,
described next.

## What landed

**It is not a switch.** The proposal asked for one (`--background`), and earlier attempts at this were flags too. A
flag is something an agent leaves off as soon as the visible run looks easier, so it always ended up left off.
Instead, the process decides for itself, from the environment it inherits: an agent's shell carries `CLAUDECODE` or
`AI_AGENT`, and anything started from it inherits them, whether through `mvn exec`, `ottermate --launch` or a script.
`dev.vexelray.os.BackgroundRun` (in `vexelray-os-api`) reads them once. The only way out is
`VEXELRAY_FOREGROUND=1` or `-Dvexelray.foreground=true`, for when the person asks to see the application. A Claude
Code hook in the user's settings (`~/.claude/hooks/vexelray-background-guard.sh`) makes any agent command that sets
it, or that clears the two variables, ask the person first. `-Dvexelray.background=true` forces a background run,
and `vexelray-os-windows`'s own tests run that way so no build puts a window on the desk.

**Where each piece lives:**

- **`Win32Window`** (repo `vexelray`), the one place every window of every application is made. A background window
  is created with `WS_EX_NOACTIVATE` and cloaked (`DWMWA_CLOAK`) before anything can show it, with its style and size
  unchanged. It is shown with `SW_SHOWNOACTIVATE`. `focus()` only makes it exist. Full screen moves it without
  raising it. `isFocused()` answers yes: the driver is always at it, and the loop must not park it as if nobody were.
- **Minimized is the window's own state in a background run.** Coming back from minimized activates a window
  whatever show state it is restored with (`SW_SHOWNOACTIVATE`, `SetWindowPlacement`: both measured to take the
  foreground). So a background `minimize()` hides the window and remembers that it is minimized, and `isMinimized()`
  answers from that. `GuiWindow` then does what it already does for a minimized window.
- **`WindowsInputBackend`** (repo `tactroller`) reads the fact from the window it is handed: a window cloaked by its
  own application (`DWM_CLOAKED_APP`, as opposed to `DWM_CLOAKED_SHELL` for another virtual desktop) is
  *unattended*. Tactroller hands it nothing from the real devices, never moves or hides the real cursor (pointer
  lock and warp included), and reports it focused, so the GUI draws it active, exactly as a focused visible run. The
  socket's input reaches the bus without the backend, as before. No second copy of the environment check, and no
  new dependency.
- **Point 3 above was not a problem.** An occluded present is a success code the presenter ignores, and `shot`
  reads back the Vulkan image, not the screen.

**Measured:** `BackgroundRunWindowTest` (in `vexelray-os-windows`, every build) takes a window through create, focus,
maximize, restore, minimize, restore and full screen and back. At every step it checks that the foreground has not
moved, that DWM reports the window cloaked, and that `WindowFromPoint` at its centre does not land on it. It was the
test that found full screen and the restore from minimized taking the foreground. End to end, the gui demo was
driven with `ottermate --launch` (settle, tree, click, type, shot) while a watcher sampled `GetForegroundWindow`
every 50 ms: the foreground never changed. The frame was complete, the typed text landed, and the field showed its
focus ring in the active colour.

**Not yet measured:** a pixel comparison against a visible run. Making one means putting a window on the desk.

### The person's handle on it: the notification-area icon

Added 2026-10-18. A background run is not quite invisible: it shows the application's icon in the notification
area, the tray end of the taskbar (`Win32Tray`, one per process, there while any window is). A taskbar button can't
be used for this: the run's windows are cloaked, so they have none, and right-clicking a taskbar button shows the
shell's jump list, never a menu of the application's own. The icon's menu is `BackgroundRun.menu(...)`. Entries
added with `BackgroundRun.addMenuItem` come first, in the order added. **Exit Program** is always last, below a
separator. The menu opens on a right-click or a left-click.

**Exit Program** ends the run, and says so where nobody can take it for a crash:

- stderr gets `vexelray: STOPPED BY USER: <app> (pid …) was intentionally shut down by the user … Not a crash. Agent:
  stop what you are doing and talk to the user before going on.` `ottermate --launch` passes the application's
  stderr through, so the agent that started the run reads it.
- It writes the note `~/.vexelray/stopped-by-user/<CLAUDE_CODE_SESSION_ID>`, named for the agent session the run
  inherited the id from.
- Two hooks in the user's Claude Code settings (`~/.claude/hooks/vexelray-stopped-by-user.sh`) act on that note. On
  **PreToolUse, every tool**, it refuses that session's tool calls while the note exists, with a reason telling the
  agent to stop and talk. On **UserPromptSubmit**, it deletes the note and tells the agent why it was paused. So
  the agent pauses until the person has written to it, and only the session that started the run is paused.
  UserPromptSubmit also fires for Claude Code's own automated messages, so a `<task-notification>` (the first one
  to arrive being the notice that the stopped run's task finished) or a session or CI event leaves the note where
  it is. The first live test found this: the task notice lifted the pause before the person had said anything.
- It exits with status 0, from a thread of its own (it is called from the window procedure, and a shutdown hook
  that needs the main thread would otherwise wait on it for ever). The icon is removed the moment the item is
  chosen.

**Windows 11 hides a new icon until the person promotes it.** The shell accepts the icon (`NIM_ADD` succeeds), but
an executable it has not seen before is filed under *Settings > Personalization > Taskbar > Other system tray
icons*, switched off, so the icon shows nowhere at all. Explorer keys that switch by executable and icon id
(`HKCU\Control Panel\NotifyIconSettings\<id>`, `IsPromoted`), so one switch covers every run of that executable:
`java.exe` for everything started through `mvn`, and one per installed native application. On 2026-10-18 the
`java.exe` entry was promoted on this machine. The application does not promote itself. That setting is the
person's, and writing Explorer's undocumented key from an application is exactly what the shell keeps from
programs.

The icon is put back if Explorer restarts (`TaskbarCreated`). A run that is killed rather than exited leaves its
icon until the pointer passes over it, which is the shell's behaviour for every program and not one this can
change.

### A run nobody drives ends itself (2026-11-21)

An agent that starts a run with `mvn exec:exec` and then stops (its shell ends, its turn is over, it forgets) leaves
the process going: Windows does not end a child when its parent shell goes, and `ottermate --launch` is the only way
of starting a run that also stops it. On 2026-11-21 two such runs were in the taskbar, one three days old and still
drawing. So a background run now ends itself after **three minutes** with nothing happening (`BackgroundRun.IDLE_LIMIT`,
vexelray-os, started by the platform when it shows the icon, so no application wires it):

- **What counts as something happening:** an automation command (each one, and one still running such as an `await`
  holds the run awake until it answers), an Inspector attached (held for as long as it is), a window opening, and the
  person opening the icon's menu. A run the person has checked in to is theirs and never ends for being idle.
- **Warned first:** 30 s before the end, the icon says so in a notification. Clicking it, or the menu's **Keep running
  while idle**, keeps the run; from then on only **Exit Program** ends it.
- **Said plainly:** stderr gets `vexelray: IDLE EXIT: <app> (pid …) ended itself after 3 min 0 s with no automation
  command … Not a crash, and not the user`, and the run exits 0. It leaves **no** stopped-by-user note: nobody asked
  for this end, so nothing pauses the agent. Relaunch the run to go on.
- **Changed with** `-Dvexelray.background.idle=` (`5m`, `90s`, `0` or `off` for never), for a run meant to sit (a
  soak). A value that does not parse keeps three minutes, so a typo cannot keep a run alive for ever.

Witnessed 2026-11-21: the calculator under `mvn exec:exec` with a 20 s limit, one `settle` at 14 s, ended itself at
35 s with the line above. Not witnessed: the warning's notification on screen, and the Linux tray, whose menu is built
once, so **Keep running while idle** stays listed there after it is chosen (choosing it again does nothing).

## The problem

An agent verifying a change runs `ottermate --launch <app>`. The application opens a real window on the user's
desktop, and the two people at the machine get in each other's way:

- **If the user is typing elsewhere**, Windows won't hand the new window the foreground. The window lands behind,
  and the first `settle` answers before anything has been drawn (`ok v0`, then `tree` says `(no tree yet)`).
- **If the user is not typing**, the window takes the foreground over whatever they were reading, and they have to
  Alt+Tab it away. The agent gets a proper run, and the user is annoyed.
- Either way the window can be clicked, typed into and focused by the user, in the middle of a script that is
  pressing keys of its own.

## What is wanted

A **background run**: the application runs its real frame loop and presents real frames, and is driven only through
the automation socket.

- It may have a window, and may even show in the taskbar.
- It is invisible to the user. It never takes the foreground, never appears on top, and can't be clicked, typed into
  or focused.
- `shot`, `tree`, `click`, `type` and `settle` behave exactly as they do in a visible run. A picture taken in the
  background is the same picture.
- It is one switch for whoever launches the application, e.g. `--automation=0 --background`, or an `ottermate
  --background --launch ...` that passes it on. It is not something each application wires itself.

## What is already known

1. **Done.** `Gui.frameOwed` is now a count (`Owed`) that starts owing the first frame, and `onWork` delivers a
   pending wake to the new listener instead of clearing it. The same change closed the gap where `settle` read
   the wake flag after the frame had cleared it but before it published, or while the click's handler ran.
   What follows is the original finding.

   **The first `settle` races the first frame, whatever the foreground is doing.** `settle` waits only while
   `Gui.frameOwed()` is true. Building the tree before the window exists sets that flag, and then `Gui.onWork`
   (called when `GuiApp.run` wires the loop) deliberately clears it. Until frame #1 publishes, "nothing has been
   published yet" reads the same as "settled". In a MainFrame probe trace (`target/logs/vexelray-probe.csv`), the
   first ottermate command reached the app 35 ms before `frame.present #1`. Fix this first, because a background
   run will hit it every time:
   - `onWork` should call the new listener once and keep the flag set when it was already set, instead of clearing it.
   - As a safeguard, `settle` should treat "no layout ever published" as owed.

   This may also explain "it never renders until it comes to the front". If the loop parks after losing that first
   wake, nothing wakes it until an OS message arrives, and being activated is such a message. The probe's
   `loop.park` / `wake` marks will say whether that is what happens.
2. **Windows are shown with `SW_SHOW`**, which activates them (`vexelray-os-windows` `Win32Window.java:502`). A
   background run wants a window that is shown without being activated, or not shown at all.
3. **An occluded window presents nothing.** DXGI returns `STATUS_OCCLUDED` (`dxgi-bridge` `Dxgi.java:45`) when the
   window is not visible. Check what the loop does on that code. A loop that skips layout or publishing while
   occluded would leave a hidden window's tree stale. `shot` reads the GUI's own render bundle rather than the
   screen, so drawing must go on even when presenting does not.
4. **Input from the OS has to be off.** Tactroller polls real devices and gates on focus. In a background run the
   only input should be what the socket injects, which already goes onto the GUI's bus without the OS (`Automation`'s
   cursor), so the OS backend should simply not be attached.

## Ways to hide the window (Windows), to try in this order

- **Cloak it**: `DwmSetWindowAttribute(hwnd, DWMWA_CLOAK, TRUE)`. The window exists and keeps its size, but DWM
  doesn't compose it, the user can't see it, and it isn't hit-testable. Combine with `WS_EX_NOACTIVATE` and showing
  it without activating (`SW_SHOWNOACTIVATE`), so it never takes the foreground. Question: does a cloaked flip-model
  swapchain report occluded, and does that stop the loop (point 3)?
- **Put it where no monitor is**: create it at a position outside every monitor, not activated, with
  `WS_EX_NOACTIVATE`. Simple, but the user can still reach it through Alt+Tab or the taskbar. `WS_EX_TOOLWINDOW` takes
  it out of both, at the cost of the taskbar button.
- **Make it transparent to the pointer**: `WS_EX_LAYERED | WS_EX_TRANSPARENT` with alpha 0. This is probably
  incompatible with a flip-model DXGI swapchain, so try it last.
- **Truly headless** (the todo entry as written): present to an offscreen target with no window at all. This is the
  cleanest, but most code depends on having a window: `GuiApp`, `WindowControls` and capture. The cloak should give
  nearly the same result for a fraction of the work, and it can come first.

Whichever is chosen, a background window must also never be raised by the framework later. `AppWindow.show()`
calls `focus()`, and so does opening a dialog. In background mode, "show" has to mean "make it exist" and nothing
more.

## How to know it works

A probe run while the user keeps typing into another application:

- no change of foreground at any point (log `GetForegroundWindow` before and after);
- the first `settle` returns only after `frame.present #1`;
- `shot` gives the same pixels as a visible run;
- a real mouse click and real keystrokes anywhere on the screen never reach the application.

## Related: give ottermate a home of its own

Every session spends time finding ottermate: it is two modules inside vexelray-gui
(`vexelray-gui-automation`, the server side; `vexelray-gui-automation-cli`, the client). The proposal is to move it
into its own repository with a parent POM and modules: the protocol and server, the CLI, and later the background
launcher this plan describes. The server side depends on `vexelray-gui-core`, so the new repository would sit after
vexelray-gui in the install order. In return, the tool has one obvious place, its own README, and a version of its own.
