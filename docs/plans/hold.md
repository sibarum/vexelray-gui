# Hold: a command that lasts as long as something is held down

Status: **Landed: proposed 2026-11-21, steps 0 to 6 done that day, step 7 on 2026-11-23** (tactroller `a997c02`: a key release says why it
happened, §2.1; and the listener loop, which never unwound, now unwinds as the bus publisher does. Step 1: `Hold`
and `Holds` in `core.input`, held by `HoldsTest`. Step 2: `Seams.claimHold`, the key latch and `HELD` published, held
by `HoldClaimTest`; an `UNWOUND` release already cancels, as it is the release route. Step 3: Escape, the focus edge,
the holding node disabled, hidden or removed, the window closing, and `Seams.cancelHold` for a paused keymap, held by
`HoldCancelTest`. Step 4: `Seams.holdOnPress`, a node that holds exactly while it looks pressed, held by
`HoldPointerTest`. Step 5: `Button.holds(name)`, held by `ButtonHoldTest`; `HELD` is heard by key, not by address.
Step 6: `Keymap.hold`, held by `KeymapHoldTest`. Step 7: `held` in the semantic snapshot and `ottermate`, and the
demo's Hold chapter. No application outside the demo uses it yet). Open: the stepped count across releases (§3), and
`Ref.tap()` (§6.1).

## 1. The problem

Every command today is a moment. A click is a press and a release on one node, published once on `Button.PRESSED`;
a chord is a claim whose command runs on the press (`InputDispatcher.handleKeyDown`), and its release goes nowhere:
`keyReleased` only clears a modifier or stops auto-repeat. So nothing in the stack can say *while this is down*:
push to talk, jog a timeline, pan a view, peek at the original under an edit, hold to show hidden marks, step a
spinner while its arrow is held.

An application can fake it today only by subscribing to raw `KeyPressed`/`KeyReleased` and to `onState`, which
skips the keymap (so it cannot be rebound), skips claims (so a focused field does not outrank it), and has to
solve the stuck-key cases itself.

What is wanted is one thing with two ways in: a button on the screen and a chord in the keymap, both holding the
same command, rebindable like any other action.

## 2. Tactroller: almost everything, and one assumption a hold breaks

The substrate for a hold is a press and its release, reliably paired and stamped, and tactroller gives nearly all of
it:

- **Edges, not polls.** `InputEdge` carries every press and release with its capture time, including a tap that
  falls inside one frame, and `EdgeLedger` reconciles the queue with the poll so a release the OS lost is still
  published, once.
- **No OS repeat.** A press of a key already down is dropped by the ledger, so a held key is one press and one
  release whatever the keyboard's repeat rate. A hold never stutters.
- **Focus edges.** `focusChanged(false)` is what tells the dispatcher that a release will never arrive.
- **A baseline.** Whatever is down at the first frame was pressed before anyone listened; its release arrives with
  no press, and nothing latched it, so nothing hears it.
- **Pointer capture.** Once a window's press is delivered it owns the gesture: motion and the release reach it
  wherever the pointer goes, over another window or none, focused or not (`InputPublisher`, *held by the gesture*;
  `aReleaseReachesTheWindowThatSawThePressEvenOutsideIt`). And a release is never invented for a press it did not
  deliver (`aReleaseIsNotInventedForAPressThisWindowNeverSaw`).

### 2.1 The one change: a release says why

When the window loses focus, `InputPublisher.focusChanged` publishes a `KeyReleased` for every key still held, then
`FocusChanged(false)`. It must: from then on the focal gate drops this window's key events, so the real release would
never arrive and the key would stay down for good. Its comment states the assumption that makes this safe:
*releases are inert — they cannot fire a command.*

A hold breaks that assumption. A release now ends something, and for a detonator, push to talk or a dead-man switch
the release **is** the command. An unwound release is indistinguishable from a person letting go, and it arrives
before the focus edge, so the dispatcher cannot tell them apart: alt-tab would fire the charge.

So a key release carries its reason:

```java
record KeyReleased(Key key, Release why, long timestampNanos) implements InputEvent { ... }
enum Release { LIFTED, UNWOUND }   // the key came up | this window stopped hearing it
```

- **`LIFTED`** is every release from an edge, and every release `EdgeLedger` derives from the poll: the poll says the
  key is up, so it is.
- **`UNWOUND`** is the focus unwind's, and only that.
- Everything that treats a release as inert (held modifiers, the dispatcher's auto-repeat) ignores the reason and is
  unchanged. A hold maps `UNWOUND` to `CANCELLED` (§5).
- Ordering the focus edge first instead would carry the same fact in the order of two events, which a consumer reading
  one event cannot see. The reason is on the event it is about.

Buttons need no reason. They are not unwound on focus loss, because pointer capture (above) delivers the real release
wherever it happens.

Not in this: a pointer button as a chord (mouse 4/5 as a hold), which is §8's.

## 3. The model: a hold is a clock of time held

The obvious shape is two messages, started and stopped. It is the wrong one: two messages can go unbalanced (a
subscriber that arrives between them, a window closed mid-hold), and a press and a release in one frame fold to
nothing on a state topic, so a tap is lost. Tactroller went to the trouble of keeping that tap.

Instead a hold publishes one **state**, and the state is a monotone accumulator:

```java
/** The hold at {@code address}: how many times it began, and how long it has been held, in edge time. */
public record Hold(String address, long starts, long heldNanos, boolean down, long downSince, End end)
        implements Addressed {
    /** Time held up to {@code now}: the closed intervals plus the open one. Never decreases. */
    public long heldUntil(long now) { return down ? heldNanos + Math.max(0, now - downSince) : heldNanos; }
    public enum End { NONE, RELEASED, CANCELLED }
}
public static final Topic<Hold> HELD = Addressed.state(Hold.class, Hold::address);
```

- **`starts`** counts holds begun. A reader that saw 4 and now sees 6 knows two began, even if both ended inside
  one frame.
- **`heldNanos`** is the total of every finished hold, from the edges' own timestamps, not from frame counts.
- **`down`** says a hold is open and **`downSince`** when it began. A flag, not a sentinel time: `System.nanoTime()`
  may be negative, so -1 can be a real press time.
- **`end`** says how the last one finished (§5).

Everything a consumer needs is a pure function of this, so no consumer keeps a timer and no message can be missed:

- **Continuous** (pan, jog, scrub): `delta = hold.heldUntil(now) - last; last += delta;` then move by
  `speed * delta`. Exact to the edge, whatever the frame rate, and a tap moves exactly as far as it was held.
- **Discrete** (push to talk, peek): act on `down()` changing; `starts` catches the tap that never showed `down()`.
- **Stepped** (a spinner arrow): one step per start, then repeats after a delay at an interval, as a count:
  `Hold.steps(now, delay, interval)` = `starts + repeatsOf(now - downSince)`. The consumer performs the difference
  since it last looked. This is auto-repeat derived from the clock rather than armed by the dispatcher, and it is
  allowed: a hold is a command, and command keys repeat (typed characters still never do).
  **Open (found in step 1):** as written that count is not monotone. When a hold ends, its repeats leave the count
  (`downSince` no longer applies), so a consumer comparing against its last reading would see it go back. Either the
  repeat timing is declared on the hold and `Holds` accumulates finished holds' repeats beside `heldNanos`, or the
  consumer resets its count on each new start and accepts losing the repeats of a hold that began and ended between
  two of its readings. To settle when stepping is built; step 1 has no `steps`.

**A hold owes no frames.** Whoever animates from it says so in its own asked half (`@Draw`'s next-due). A held key
that nothing animates costs nothing, which is the reduced-load rule.

## 4. Who holds: the holder set

One hold may be held by several things at once: the button under the pointer, Space on that button while it has
focus, and each chord bound to its action. The hold is `down()` while **any** holder holds it, and ends when the
last lets go. Two hands on one control are one hold, never two that fight.

Core owns this, because claims and pointer presses are core's. A `Holds` registry in the dispatcher keeps, per
address, the set of holders: `Pointer(nodeId)` and `Key(key)`.

**A holder is latched at its press and released by its own release, nothing else.** That is the rule the pointer
already keeps (the press origin decides `PRESSED`, not what is under the pointer later), carried over to keys:

- When a hold claim takes a press, the dispatcher latches `key -> hold`. The release of that key ends that holder,
  **however the world changed during the hold**: focus moved, the claim was outranked, Shift was let go first,
  the chord was rebound. The claim is resolved once, at the press.
- **Modifiers count only at the press.** Ctrl+Space starts a hold; letting Ctrl up first does not end it. Pressing
  Alt during it does not either. People release chords in either order.
- The latched key's release is consumed: it reaches no focused node.
- Claims still do not arm the dispatcher's auto-repeat (§8.4 of keyboard-focus-text.md); stepping is §3's.

## 5. Ending: released or cancelled

A hold ends one of two ways, and the consumer often needs to know which (a hold that confirms on release must not
confirm on alt-tab):

- **`RELEASED`**: the last holder's own release.
- **`CANCELLED`**, every holder at once:
  - a key holder's release came `UNWOUND` (§2.1): the window lost focus, to alt-tab, another window taking it, a UAC
    prompt or a locked screen. Only key holders end this way; a pointer holder carries on (below);
  - Escape, while a hold is down, as Escape already cancels a drag (`escapeCancelledDrag`): it ends the hold and
    reaches nothing else;
  - the holding node became disabled, hidden or left the tree;
  - the keymap was `paused(true)`, so the key's release would otherwise go to whatever has the keyboard (a terminal's
    shell). Pausing releases the keymap's claims, which on its own leaves a latched key to finish (a rebind, §4), so
    the keymap also calls `Seams.cancelHold(address)` for each of its holds: that is the difference between "this
    chord means something else now" and "stop".

The holding node is the node whose claim the key pressed; disabled and hidden are judged on it and its ancestors
before each frame's input, as a disabled node's focus is dropped, so a release in the same frame ends nothing more.
Escape is asked of a drag and of the holds alike: one press cancels both, and reaches no claim or focused node.

**The pointer follows the pressed look.** A hold button is held exactly while it looks pressed, which
`InteractionState.PRESSED` already defines: press on it, slide off, and the pointer's holder ends (`CANCELLED` if
it was the last); slide back with the button still down and it holds again, a new start. One visible invariant
instead of a rule the person has to learn. Nothing about the button's size or place changes while held.

### 5.1 The cases that look like edge cases

Each is answered by a rule above, not by a case of its own:

| What happens | What the hold does | Because |
| --- | --- | --- |
| Pointer hold; the cursor leaves the button, then the window | ends `CANCELLED` when it leaves the button | it no longer looks pressed; capture keeps the motion coming outside the window, so the dispatcher sees it leave |
| ... and comes back with the button still down | holds again, a new start | it looks pressed again |
| ... and the button comes up over another window | nothing more | capture delivers that release here; the holder had already ended |
| Pointer hold; another window takes focus | carries on until the release | the hand is still on the button, and pointer events go by capture, not focus |
| Key hold; the window loses focus | ends `CANCELLED` | the release arrives `UNWOUND` |
| ... focus comes back with the key still down | stays ended | tactroller re-presses only modifiers on return, never a command key; a press aimed at a window that then lost focus is not replayed. The person presses again |
| Key hold; a click elsewhere in the same window moves focus | carries on | the holder was latched at its press (§4) |
| The window closes, or the holding node is hidden or removed | ends `CANCELLED` | the holding node left the tree, or is no longer shown |
| The window is minimised during a key hold | ends `CANCELLED` | minimising takes focus, so the release arrives `UNWOUND` |
| Both a key and the pointer hold it, and focus is lost | the key's holder ends; the hold stays `down()` on the pointer's | any holder holds it (§4) |

### 5.2 Why a hold does not latch, when a drag does

A drag latches by default (`DragRelease.KEEP`, transfer.md §13.1): letting go of the button leaves the thing in hand,
and the next click puts it down. A hold deliberately does not, and the difference is not taste.

A carry is a task with steps inside it: scroll to the far end of a list, open a folder, look somewhere else. Each
step wants the hand, and holding the button for the carry takes the hand away from all of them. That is what the
latch gives back. A hold has no steps inside it. Holding **is** the input, the way pressing a detonator, keying a
radio or gripping a dead-man switch is: the press means *now*, the release means *stop*, and nothing in between
needs the hand. Latching it would take away the one thing it says.

What it shares with the drag is the other half of the rule: **the mode is unmistakable.** The held look shows from
any holder, so a key held across the room lights the button on screen (§6.2), and a hold that ended shows that it
ended, whether released or cancelled.

## 6. The two ways in

### 6.1 The keymap

A hold is an action of its own kind, declared beside commands and stored in the same file:

```java
Hold.Ref pan = keys.hold("view.pan-left", "Pan left", Shortcut.of(Key.A), Shortcut.of(Key.LEFT));
```

It sends nothing on its own: its state is published on `Hold.HELD` keyed by `gui.address("view.pan-left")`, so logic
reads it like any other state, by key (`gui.mailbox(Hold.HELD, h -> ..., 1, Set.of(address))`), and a view reads it in
`@Draw`. A hold is heard by key rather than by address because many parts hear it and none owns it, as
`History.STATUS` is: an address answers to one mailbox, and a button and a view hearing one hold would be two (found
in step 5). No function of an application's is handed to the GUI, which keeps the application boundary (seams.md)
where it is. `keys.action("view.pan-left").within(...)` narrows it as any action, and `new Button(gui, "◀").holds(pan)`
makes a button a holder of the same hold.

- **Places, the invariant and taking chords are unchanged.** A hold claims its chords as a command does, ranked by
  scope, and within one place a chord belongs to one action of either kind.
- **Only keys hold.** A touchpad swipe or tap is over the moment it is recognised, so a hold refuses a `Gesture` as a
  default when declared, the editor records none for it, and one read from a file is dropped as a file's unknown
  entries are, kept for writing back.
- **The palette offers no holds**, and a menu line cannot be one: neither has a release. `Ref.tap()` was to give code
  that needs it one start and an immediate release; it is not built (step 6), since `ottermate` has `keydown`/`keyup`
  and a test presses the key, and a `Ref` is a name with no tree to tap in.
- The editor shows a hold's chips as it shows any action's, with a small held mark on the row so a person knows the
  key is meant to be kept down.

### 6.2 The button

```java
new Button(gui, "◀").holds(pan);           // the same hold as the chord
new Button(gui, "Talk").holds("talk");     // a hold with no keymap action
```

A holding button:

- holds while the left button is down on it and it looks pressed (§5), from the press, with no delay;
- holds while Space or Enter is down with the button focused: the existing `FOCUSED` claims become hold claims, so the
  keyboard way onto the button is the same pattern as the chord;
- publishes no `PRESSED`. A button either does a thing once or does it while held; a press that also clicks would
  run the command twice;
- shows held while the hold is `down()` from **any** holder, so pressing A lights the on-screen ◀. The look follows
  the command, not just the pointer, which is how a person learns the key from the button;
- ripples once at the start, if it has `ripple(cues)`, and nothing during;
- plays a cue of its own on `CANCELLED`, through the same `Cues`, so a hold the person did not end themselves is seen
  to have ended. A `RELEASED` hold just returns to rest: the person's own hand already told them.

A disabled holding button leaves the focus order and cancels a hold in progress (§5).

## 7. Automation and the read model

`ottermate` already has `keydown`/`keyup` and `down`/`up`, which go through tactroller as a person's would, so a hold
is driven with no new verb. The semantic read model adds `held` to a holding node while its hold is `down()`, and
`ottermate tree` prints it, so an agent can see that pressing A lit the button. `get <target> held` answers it and
`[held]` filters by it, as every other state. A holding node is one registered by `Seams.holdOnPress` (a holding
button); a keymap's own claims are on a node of the keymap's, never in the tree, so they have nothing to light but the
button that holds the same hold. The snapshot is republished when a hold changes, as when focus moves, since neither
edits the tree.

## 8. Not in this

- **Long press** (hold for a time to confirm, a progress ring filling). It is a consumer of §3, not a new mechanism:
  `heldUntil` crossing a threshold while `down()`, and `CANCELLED` or an early `RELEASED` meaning no. It deserves its
  own widget once a second application wants one, built on this.
- **Pointer buttons as chords** (mouse 4 to pan). Would make `Trigger` take a `MouseButton`; a hold is its obvious
  first customer, and nothing here blocks it.
- **Pressure and analogue triggers.** A gamepad trigger is a hold with a magnitude; `Hold` would grow a level, not a
  second type.

## 9. Steps

0. **The release reason, in tactroller** (§2.1). `Release` on `KeyReleased` and on the sinks that hand it on;
   `UNWOUND` from the focus unwind only. Tests: the unwind's releases are `UNWOUND`, a poll-derived release is
   `LIFTED`, and every existing consumer behaves as before. Installed to `.m2` before step 2 here sees it.
1. **`Hold` and `Holds` in core.** The record, `HELD`, the holder set, `starts`/`heldNanos` from edge timestamps.
   Tests on the accumulator alone: a tap inside a frame, two taps in one frame, overlapping holders.
2. **Hold claims in the dispatcher.** `Seams.claimHold(node, chord, scope, address)`, the key latch, release
   routing, the modifier rule, consumption of the latched release. Tests: release after focus moved, Ctrl let go
   first, rebind mid-hold.
3. **Cancellation.** Escape, disabled/hidden/removed, paused keymap, and a window that loses focus with no unwound
   releases before it (a backend or a test that sends only the focus edge); `End` set correctly in each, and every row
   of §5.1's table as a test. (An `UNWOUND` release cancelling landed with step 2.) **Done:** `HoldCancelTest`, the
   key rows; the pointer rows are step 4's. `Seams.cancelHold` is the paused keymap's door; the keymap calls it with
   step 6, as it has no holds before then. The window closing cancels too, published before the bus is let go of.
4. **Pointer holders.** `Seams.holdOnPress(node, address)` tied to `PRESSED`: slide off, slide back. **Done:**
   `HoldPointerTest`, the pointer rows of §5.1. The holder is worked out where the states are, from the same press and
   hover chains, so it cannot disagree with the look; each change is stamped with its edge's capture time. A press
   cancelled for the person (Escape, the node disabled or hidden) is spent: sliding off and back holds nothing more
   until the button comes up, because "not this one" outlasts a wobble of the hand.
5. **`Button.holds`.** Space/Enter as hold claims, the held look from any holder, no `PRESSED`. **Done:**
   `Button.holds(name)` holds the tree's `gui.address(name)`; `Button.holds(Hold.Ref)` comes with step 6, which makes
   the `Ref`. The button hears the hold in its mailbox like any other state, so the look follows `HELD` a frame on, and
   a start or a cancel is told from the clock (`starts` grew, `down` fell), so a tap inside one frame still ripples. The
   cancel cue is one ring pulse in the label's ink: "that ended without you", not the two pulses of a refusal.
   **Found:** `Hold` was `Addressed`, and an address answers to one mailbox, so the button and a view hearing one hold
   were refused. `HELD` is now keyed and heard with a key filter, as `History.STATUS` is (§6.1).
6. **`Keymap.hold`.** Declaration, storage (no format change), gesture refusal, palette exclusion, the editor's held
   mark. **Done:** `KeymapHoldTest`. A hold is an `Action` of its own kind (`Action.holds()`), so listing, storing,
   binding and the one-chord-per-place invariant are the commands' code, unchanged; the action itself decides how its
   chord is claimed (a command, or `claimHold` at `gui.address(id)` in each tree) and whether a trigger reaches it.
   `keys.hold(...)` returns a `Hold.Ref` (core, a name), which `Button.holds(Hold.Ref)` takes, since the widget library
   cannot see the keymap; `keys.action(id).within(...)` narrows a hold as any action. The defaults are typed
   `Shortcut...`, so a gesture default is refused at compile time; a gesture in a file or a bind is kept and filtered
   where the chords are derived, and the editor's recorder refuses one for a hold and stays armed. Pausing cancels
   every hold through `Seams.cancelHold`, which now queues from any thread and lands before the next frame's input,
   because `paused` is called from anywhere. The editor's mark is a word, "hold", in a column every row reserves once
   any action is a hold. `Ref.tap()` is not built (§6.1).
7. **Read model and a demo chapter.** `held` in the semantic snapshot; a chapter with a jog button bound to a key, a
   push-to-talk chip and a stepping spinner, so all three consumer shapes are seen side by side. **Done:**
   `SemanticNode.held`, from the dispatcher (`InputDispatcher.held`), republished when a hold moved (`takeHoldsMoved`, the dispatcher's state, since `Gui` is at its field cap);
   `ottermate`'s `tree`, `get` and `[held]`; `ButtonHoldTest` holds the snapshot to it. The demo's **Hold** chapter
   (`HoldChapter`) has a jog on F7/F8, push to talk on F9, and a spinner held by its buttons or Space, all declared on
   the gallery's keymap and so rebindable there. Function keys, because they type nothing: a hold claimed
   application-wide outranks the focused field, and a letter would have been taken from a text field on another
   page. Each consumer is a few lines over the same `Hold`, and the page asks for frames only while one is down.
   **Found:** a `VISIBLE` claim applies while its node is in the tree, hidden or not, so a hold narrowed to a gallery
   page (pages are hidden, not removed) would have claimed its chord on every page; the function keys sidestep it, and
   whether `VISIBLE` should mean shown is a question for the claim system, not this plan. **Found, and fixed:**
   `ottermate`'s keys were stamped zero while its pointer was stamped from `System.nanoTime`, so a key hold read the
   whole uptime as held while down and nothing once released; the jog leapt to the end and back to the start. A hold
   is only monotone when its edges share the reader's clock, so the driver now stamps its keys as its pointer. Seen
   in the running demo through `ottermate` (`await [held] exists`, `get button "Forward" held`, a shot each way).
