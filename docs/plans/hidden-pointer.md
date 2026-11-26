# Hidden pointer: hiding the cursor, always with a way back

Status: **Proposed 2026-11-25, not started.** Found by Pix (`Pix/docs/framework-notes.md` FN-49: the pointer hidden
with a video's faded controls). Window scope for `WHILE_FOCUSED` is deferred (§6).

## 1. The problem

Nothing an application can ask for hides the pointer. `CursorShape` has a shape for every pointer the system draws
and none for no pointer; below it `NativeWindow.Cursor`, `Win32Window`'s `WM_SETCURSOR` and `X11Window.setCursor`
map only to system cursors. The one thing on the stack that hides the cursor is the pointer lock (tactroller's
`ShowCursor`, carried by the framework's `PointerLock`), and that is a different thing: a drag's relative motion,
with a start and a stop the gesture defines.

What an application wants is the pointer out of the way of what it shows — a film, a slideshow, a full-screen
picture, a 3D view with its own crosshair — and back the moment the person reaches for it.

## 2. The principle this is built around

**In a desktop application one does not hide the pointer forever.** So it is not a thing an application can
merely set:

- **Every hide names how it ends.** There is no call that hides without a `PointerHiding`, and no `PointerHiding`
  that never ends. The rule is held by the shape of the API, not by a check.
- **The application can always show it again by hand**, and that ability can never be lost: the handle a hide
  returns ends it, and `gui.showPointer()` ends every hide, so dropping the handle loses nothing.
- **The application hears every change** as a message, because whatever it draws in place of the pointer (a
  crosshair, a cursor of its own) has to come and go with it.

This is why `HIDDEN` is **not** a `CursorShape`. A shape is a declaration, and a declaration left in place is a
pointer hidden forever. Hidden exists only below the GUI, in `NativeWindow.Cursor`, where nothing but this
mechanism asks for it.

## 3. The shape of the answer

```java
PointerHide hide = gui.hidePointer(node, PointerHiding.UNTIL_NUDGED);   // or WHILE_FOCUSED
hide.show();          // by hand; safe to call twice, always works
gui.showPointer();    // ends every hide on this Gui
```

### 3.1 A hide belongs to a node

The pointer is hidden only while it is over the node's area, by the same position rule node cursor shapes follow
today. The title bar, the OS frame and everything outside the node keep their pointer, so a person never clicks a
visible control with an invisible pointer. A hide ends when its node leaves the tree.

### 3.2 `UNTIL_NUDGED` — one hide, ended by the person

Ends on the first pointer input: a change of the pointer's position, a press or a wheel event. Keys do not end it;
typing is often the point. It also ends when the window loses focus, and on `show()`. It never hides again of its
own accord: Pix starts a new hide each time its controls fade.

### 3.3 `WHILE_FOCUSED` — hidden while its node has focus

Lasts until `show()` or its node leaves the tree. While it lasts, the pointer is hidden exactly when the node has
keyboard focus, its window has focus, and the pointer is over the node. Focus lost shows it; focus regained hides it
again. A nudge does nothing. Being positional (§3.1), a focused 3D view hides the pointer over itself while the
toolbar beside it still shows one.

A `WHILE_FOCUSED` hide on a node that cannot take focus could never hide anything, so `hidePointer` refuses it at the
call, with a message naming the fix (make the node focusable). See §6 for how this loosens later.

### 3.4 What the application hears

`PointerShown(why)` with `why` one of `NUDGED`, `FOCUS_LOST`, `ASKED`, `REMOVED`, and `PointerHidden` each time a
`WHILE_FOCUSED` hide hides again (and when any hide first takes effect). Messages, not callbacks: app parts talk by
messages, and a `-core` controller may care that the pointer is back.

### 3.5 Precedence with what already decides the cursor

A hide covering the pointer outranks every shape inside its node, declared or inferred: nothing is drawn there, so
no shape is either. Outside the node, `InputDispatcher.desiredCursor` decides as today.

### 3.6 The pointer lock

Separate and independent. The lock hides with the process-wide `ShowCursor` counter; a hide sets this window's
cursor to none on `WM_SETCURSOR` and never touches the counter. A locked drag is pointer input, so it ends an
`UNTIL_NUDGED` hide; a `WHILE_FOCUSED` hide simply outlasts the lock.

## 4. Rulings

- **Hidden is not a `CursorShape`** (§2). Why: a shape can be declared and forgotten, which is the one outcome this
  design exists to make impossible.
- **"Nudged" means the position changed, not that a move message arrived.** Why: Windows sends a synthetic
  `WM_MOUSEMOVE` when the content under a still pointer changes, which would end a hide nobody touched — a flicker,
  against the no-visual-discontinuity rule.
- **`UNTIL_NUDGED` also ends on focus loss.** Why: an unfocused application has no claim on the pointer, and it is
  FN-49's own requirement.
- **Every hide is scoped to a node**, a window being its root (§6). Why: it makes the position rule of cursor shapes
  apply for free, so no hide can cover a control the person can see.
- **`WHILE_FOCUSED` hides again the moment focus returns**, including focus returned by a click. Why: asked for
  (2026-11-25). Where to doubt it: `PointerLock` does the opposite on purpose (its point 4: nothing is snatched until
  the person moves). If it feels abrupt, the change is to hide again on the first nudge after focus returns.
- **The modes are an enum whose behaviour is methods on it** (`endsOnNudge()`, `followsFocus()`), not a switch over
  it, per the style rules.

## 5. Steps

1. **vexelray-os.** `NativeWindow.Cursor.HIDDEN`. `Win32Window`: `HIDDEN` maps to a null cursor on `WM_SETCURSOR`
   (today `CURSORS.getOrDefault` would give the arrow), and `setCursor` takes effect at once — post a private
   message to the pump thread, which re-applies the cursor if the pointer is over the client area. Today a change
   waits for the next `WM_SETCURSOR`, i.e. the next move, so a hide after the pointer went still would never take
   effect, and the move that applies it is the one that should end it. Every other shape gains the same fix.
   `X11Window`: an empty 1×1 pixmap cursor (`XCreatePixmapCursor`), with its downcalls in the native metadata.
2. **vexelray-gui.** `PointerHiding`, `PointerHide`, `Gui.hidePointer` / `showPointer`; the dispatcher keeps the
   live hides, ends them per §3.2–3.3, and has `desiredCursor` answer hidden per §3.5 through the existing
   `onCursorChange` seam (`GuiApp.osCursor` maps it). `InputDispatcher.setCursor` calls `updateCursor()`, so any
   change with no pointer event reaches the window now rather than at the next `refreshStates`. Headless dispatcher
   tests for each `why`, for the synthetic-move case, and for the position rule.
3. **Window focus as a message** (Pix FN-41). `WHILE_FOCUSED` and `UNTIL_NUDGED`'s focus rule both need it; if FN-41
   has not landed, this lands it.
4. **vexelray-framework.** The messages reach the view that asked. Nothing else: views already hold their `Gui`.
5. **Pix.** The pointer hidden with the controls (`Pix/docs/TODO.md`), closing FN-49.

## 6. Deferred: `WHILE_FOCUSED` on a whole window

Wanted for a full-screen 3D view, a game. Not needed yet, and it poses no difficulty, so it waits rather than being
designed now. The mechanism already covers it: a window is its root node, and the only missing piece is what
"focused" means for the root, which is the window's focus — the message step 3 brings. Adding it then loosens §3.3's
refusal for the root, so no application that compiled before stops compiling.

What deciding it involves: a window hidden while focused is one in which every click lands on something the person
cannot see. That suits a game with its own crosshair, and it is why the case is a decision about intent rather than
mechanism.
