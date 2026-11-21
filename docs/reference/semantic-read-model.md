# The semantic read-model

Status: **landed**. `SemanticSnapshot` is a published, versioned read-model describing what every node in the
tree **is** — role, name, structure and interaction state — beside `LayoutSnapshot`, which describes where it
is. Same node ids, same version, same frame.

---

## 1. Why it exists

`NodeKind` has two values: `BOX` and `TEXT`. That is the correct vocabulary for a renderer — it says how a node
lays out and how it draws, which is everything drawing needs to know — and it is an anonymous tree to everyone
else.

Consider a button. It is a text node with a background, a corner radius, a border and a click handler. Nothing
published anywhere said "button", because nothing that draws it needed to know. So a reader that is not the
renderer could see a box at `(412, 88)` containing the string `"Save"`, and could not distinguish it from a
heading, a disabled label, or a table cell that happens to say the same thing.

Three readers need better than that, and none of them is hypothetical:

- **An automation agent** (docs/reference/automation.md) driving the real app for troubleshooting. It must click "the Save
  button", not "the box at 412,88" — coordinates are exactly the thing that goes stale between the frame it read
  and the frame it clicked in.
- **A remote thin client** (C4 in docs/plans/architecture-proof.md, M5). A peer with no atlas already has glyph
  positions baked into `TextMetrics`, so in principle it can draw. It cannot navigate, focus, or announce
  anything without knowing what the boxes are.
- **A screen reader**, eventually. The same question, asked by a different consumer.

The alternative — each of those reaching into `RetainedNode` for what it needs — is the seam resolved decision 7
closed. `RetainedNode` is GUI-thread state, not a published snapshot; reading it from outside is how you get
behaviour that differs on screen and off it, silently, until somebody looks.

## 2. Shape

```java
public record SemanticSnapshot(long version, long rootId, Map<Long, SemanticNode> nodes)
```

Pure data, keyed by node id, transport-serializable: no node references, no unresolved lengths, nothing that
needs a layout context to interpret. `node(long)` returns `SemanticNode.ABSENT` rather than null for a node the
snapshot does not describe, and `root()` gives a reader somewhere to start.

`SemanticNode` carries:

| Field | Meaning |
|---|---|
| `id`, `parentId`, `children` | Structure. Children in tree order, which is also paint and traversal order. |
| `kind` | `BOX` or `TEXT` — how it draws, kept because it is sometimes the answer. |
| `role` | What it *is*, as declared by the widget that built it. `""` if undeclared. |
| `name` | What a person would call it — see §4. |
| `visible` | Whether it is in the laid-out tree this frame. |
| `hitInert`, `floating` | Pointer-transparent; placed by `floatAt` rather than by flow. |
| `focusable`, `focused` | Whether it can take keyboard focus, and whether it holds it. |
| `editable`, `text`, `caret`, `selectStart`, `selectEnd` | The text node's own state. |
| `itemCount`, `itemIndex`, `itemLevel` | Where it stands in a collection: how many items a collection holds, an item's 0-based position among all of them, an item's depth. `-1` where undeclared — see §8. |

Read it as a coalesced `State` via `Gui.semantics()`, or take the latest lock-free via `Gui.semanticSnapshot()`
— the same two-door pattern `Gui.layout()` / `Gui.layoutSnapshot()` offers.

## 3. The version is the contract

`SemanticSnapshot.version` and `LayoutSnapshot.version` are **the same counter**, and both snapshots are built
from one walk of one tree inside `publishLayout`.

This is the load-bearing property, and it is why they are published together rather than by two independent
producers. A consumer asks the semantic snapshot *which* node is the Save button and the layout snapshot *where*
it is. If those two answers can ever come from different frames, it clicks where the button used to be — and
does so intermittently, under load, in a way that looks like a bug in whatever it was trying to test.

So: join by `id`, and check that the versions match if you held either across a frame.

They are two snapshots rather than one wider `NodeLayout` because they change at very different rates. Geometry
republishes whenever a box moves, which is most frames of an animation; what a node *is* changes rarely. A
consumer of one usually does not want the other at that rate. Sharing the version is what keeps them joinable
in spite of that.

## 4. Role and name

**Role is declared, never inferred.** A widget says what it built:

```java
Node b = gui.text(label).role("button");
```

It is a free-form lower-case string, not an enum, because the set is open by construction: an application
composes widgets this framework has never heard of and must be able to say what they are without editing a core
enum. **Core branches on the value nowhere** — it stores it, publishes it, and is otherwise indifferent — so an
unrecognised role costs nothing and no consumer's vocabulary is privileged.

`Node.role` affects nothing that is drawn, laid out, or hit-tested.

**Name is derived**, because a widget's label is usually a child rather than its own text: asking a button's box
for its text gets nothing, while a person reads the label inside it. So the name of a node with no text of its
own is the text of its descendants, joined in tree order — bounded twice:

1. **Stop at the next declared role.** A toolbar's name is not every button on it; a tab strip's name is not its
   tabs. Those are structure, addressable in their own right.
2. **Stop at two levels down.** Roles alone are not enough: the *content* a container holds is ordinary
   application boxes that declare nothing, so a `tabs` node would otherwise be named after the full text of
   every page inside it. A widget's own label is one or two levels down. Deeper than that, it belongs to
   something else — whether or not that something has said so yet.

A name identifies a node among its siblings. It was never meant to be a transcript of what the node contains; a
reader that wants the text of a subtree walks the structure for it, which is a different question the snapshot
already answers.

**Unless it was given.** `Node.name(String)` (2026-11-20, [loudness.md](../plans/loudness.md) D4) sets the name
outright, and it ends the derivation for that node and for a node gathering from below it. It is for the node whose
visible content is not its name: an icon tile is otherwise named after its glyph, which no reader would search for.
`Rail` names each tile with the title the application already gave it, so `find Layers` reaches the tile with
nothing added by the application.

## 5. Roles in the tree today

Declared by `-widget`:

| Role | Node |
|---|---|
| `textfield` | `TextField`'s editable node |
| `slider` | `Slider`'s track |
| `tabs` / `tab` | `Tabs`' root / each header |
| `tree` / `treeitem` | `TreeView`'s root / each row, which carries `itemLevel` (§8) |
| `list` / `listitem` | `ListView`'s root, carrying `itemCount` / each realized row, carrying `itemIndex` (§8) — the words are an argument, see below |
| `table` | `Table`'s root — no count of its own; the body's is the count (§8) |
| `row` | its header, and (via `ListView.roles`) each body row, which carries `itemIndex` |
| `columnheader` / `columngrip` | one header cell / the boundary a drag resizes it by |
| `rowgroup` | the `ListView` a `Table` uses as its body, carrying `itemCount` |
| `combobox` / `listbox` / `option` | `Select`'s control / its popup's `ListView`, carrying `itemCount` / each realized option, carrying `itemIndex` |
| `menu` / `menuitem` | `ContextMenu`'s column / each row |
| `menubar` / `menubar-item` | `MenuBar`'s row / each menu's target |
| `tooltip`, `titlebar`, `popout` | those widgets' roots |
| `colorpicker` | `ColorPicker`'s panel |
| `colorpicker.field` / `.hue` / `.alpha` | its three draggable ramps |
| `colorpicker.preview` / `.recents` / `.swatch` | the sample, the recents strip, each slot in it |
| `switch` | `Toggle`'s track |
| `segment` / `segment-option` | `Segment`'s bar / each cell |
| `radiogroup` / `radio` | `RadioGroup`'s column / each option's row (only the chosen row is `focusable`: one tab stop) |
| `radio.checked` / `radio.unchecked` | the dot in each option — its state, see below |
| `checkbox` | `Check`'s row (box and label) |
| `checkbox.checked` / `checkbox.unchecked` / `checkbox.mixed` | the mark in the box — its state, see below |
| `swatches` / `swatch` | a `Property.swatches` column / each colour-map card in it |
| `inspector`, `inspector-section`, `inspector-row` | `Inspector`'s panel, a section heading, one labelled row |
| `inspector-card` / `inspector-card-head` | a folding card / the heading that folds it |
| `rail`, `rail-item`, `rail-action` | `Rail`'s icon column, a page icon, a non-page action |
| `rail-panel` / `rail-panel-head` | the panel beside it / its heading |
| `toasts` / `status` | `Toasts`' stack / each toast: advisory, read without being focused, a live region |
| `status` / `statusitem` | `StatusBar`'s strip / each slot — the same word as a toast's, for the same meaning |
| `navigation` / `current` / `separator` | `Breadcrumb`'s bar / the place you are in / a chevron between segments |
| `progressbar` | `Progress`'s track |
| `button` | `Button`'s box, a chip (`Button.toggle`) included |

**`ListView` and `Table` declare their parts now**, which was the easy half of the gap this section used to
describe. Two decisions inside it are worth keeping:

- **The row role goes on what the builder built, not on the box `ListView` wraps it in.** Both are "the row" —
  one carries the click and the selected look, the other the contents — and declaring both makes every row two
  rows in the tree. The contents win because a name is derived from the text *below* a node (§4, depth 2) and
  the wrapper is one level too far up: declared there, every row in a table reads `row ""`.
- **The words are an argument** (`ListView.roles(container, item)`), because a `Table`'s body is one of these
  and its rows are rows, not list items. The alternative was the composing widget declaring a second role over
  the top of the first, which is two nodes claiming to be the same row.

**The hard half is closed too**, and not by a role. A virtualised body has no node for a row that is off screen,
so the honest description of a hundred-thousand-row list is not the thirty rows that happen to exist. The list now
says its count, and each row that exists says its place in it: §8.

**A state is published on the part that shows it.** `SemanticNode` has no checked, selected or mixed field, so
`RadioGroup` and `Check` keep the stable word on the control (`radio`, `checkbox` — what a reader searches by) and
put the state on the dot or mark inside it, whose role changes with it. That is a role naming a state rather than
a thing, and it is a stopgap: a state field on `SemanticNode` is the honest shape, and when it exists these marks
move onto it. A role changing after the first frame republishes the snapshot because `ROLE` is one of the props
that describe a node (`PropKey.describes`, §8), without counting as geometry; before, a changed role was read as
the old one until something unrelated relaid out.

Declared by the demo (`Ui`): `button`, for its plain buttons and for its two-state one alike. The gallery composes
those controls from bare nodes on purpose — `Ui` says why — and declares the role itself, which is the seam working as
intended rather than a gap: `Node.role` is how an application says what it built.

**One word, one thing (2026-11-18).** The demo's two-state control used to declare `toggle`, beside the framework's
`switch`, so a reader of one tree met two words for what looked like one kind of thing, and could not tell from either
which one it had. They are not one kind: the demo's is a button whose label names the value it flips to (*Row* /
*Column*, *Wrap: on* / *Wrap: off*), which is a chip, and a pressed chip (`Button.toggle`) already declares `button`;
`switch` is the on/off track `Toggle` draws. So the demo now says `button`, and `toggle` is no role. What neither word
carries is whether the chip is pressed or the switch on: the snapshot has no checked or pressed field, and that is a
value, not a role (`todo.md` §4.6, on what the read model does not hold).

## 6. Two things that will bite

**A hidden node is described, not omitted.** "It exists and you cannot see it" is an answer; "no such node" is
not, and a reader asking why it cannot find the Save button deserves the first one. So hidden subtrees appear in
the snapshot with `visible == false`.

**Do not infer visibility from geometry.** A hidden node is *also* present in `LayoutSnapshot`, carrying
whatever rect it last had — only its derived text metrics are cleared. Finding a rect therefore proves nothing
about whether a node can be seen or clicked. Read `SemanticNode.visible()`. (`SemanticSnapshotTest` pins this
asymmetry rather than assuming it away; whether the geometry snapshot *should* publish hidden rects is an open
question, and a separate one.)

**Visible is not the same as reachable, and the other one is geometry.** `visible` says a node is in the
laid-out tree; it says nothing about a row scrolled out of its list, which is in the tree, has a rect, and is
somewhere nobody can point at. That question is answered by `NodeLayout.visibleRect` — the part of a node's box
that survives its ancestors' clips (`clipped()`, `clippedAway()`) — because clipping is geometry and belongs
where the geometry is. A reader deciding whether it can click something has to ask both: `visible()` for "is it
in the tree at all", `visibleRect` for "and is any of it on screen".

## 7. Testing

`SemanticSnapshotTest` in `-widget`. These are compliance conditions, not features, in the same sense as
`LabelGeometryTest`: the snapshot exists so that something which is not the renderer can use it, and every claim
that makes it usable is checkable today, with no such consumer present. The ones that are not checked are the
ones that quietly stop being true.

`CollectionSemanticsTest`, beside it, holds §8 to the same standard.

## 8. Counts and places

A virtualised container realizes a window of its items. Counting its children answers "how big is the window",
and nothing in the tree answered "how big is the list" — the same failure as §6's hidden nodes, where "no such
node" is the wrong answer to a question about something that exists. So a collection says its count, and every
item that has a node says where it stands:

| Field | On | Says | `Node` setter |
|---|---|---|---|
| `itemCount` | the node carrying the collection's role | how many items it holds — all of them, not how many have nodes | `itemCount(int)` |
| `itemIndex` | the node carrying the item's role | its 0-based position among *all* the collection's items | `itemIndex(int)` |
| `itemLevel` | the node carrying the item's role | its depth in a hierarchy, 0 at the top | `itemLevel(int)` |

`-1` means undeclared; a negative passed to a setter clears it. ARIA is the model — `setsize` / `posinset`,
`rowcount` / `rowindex`, `level` — with one deliberate difference: positions are 0-based, as `ListView`'s items and
every index in this framework are, and a reader that wants ARIA's numbering adds one.

**The realized range is not a field.** It is the indices present below the collection, which a reader reads off the
items that exist, stopping at any collection nested inside — and that is all it could honestly be. A field saying
`realized=40..72` would be a second statement of a fact the items already state, kept true by nobody. `tree` derives
it as `count=100000 realized=40..72` (automation.md §5), and says `realized=3 in 0..9` rather than a range when the
indices have a hole.

**Honest, three ways, and each is the writer's to keep:**

- **The count is the list's.** `ListView` writes `items.size()` on its own node, under the same lock and in the same
  call that replaces the items, so a count and the rows built against it never come from two lists. An empty list
  says `0`; a list that is shut and holds no rows still says its count, because its items have not gone anywhere.
- **An index is the item's position in the list.** Written once, when the row is built, and true for the row's life,
  because a row outlives nothing that moves its item: a scroll keeps a row at its index, and a sort, an insert or any
  other new list goes through `ListView.items`, which drops every row and builds them again. A widget that kept rows
  across a reorder would owe a rewrite of every index it moved; this one is never in that position.
- **Nothing is published for a row that does not exist.** The fields are props on nodes, so an item with no node has
  no index by construction — there is no list of indices kept anywhere that could drift from the rows.

**Who declares it.** `ListView` — and so a `Table`'s body (`rowgroup` / `row`) and a `Select`'s popup (`listbox` /
`option`), both of which are one. A `Table` declares no count on the `table` node: its header is a row too, and one
count on the body is a statement with one meaning, where a second on the table would leave a reader to guess whether
it included the header. `TreeView` declares `itemLevel` on each row, because its nesting does not state its depth (a
row is its children's box's sibling, not its parent) and the indent is pixels; it declares no index or count, since
it is not virtualised and every row it has is in the tree to be counted — a position among siblings would be a
second, hand-maintained copy of the structure the snapshot already publishes.

**A description is republished on its own.** None of these props, nor `role`, moves a box, so on their own they did
not use to trigger a publish: a role written alone waited for something unrelated to move. `PropKey.describes()`
marks them, and the reconciler's `semanticDirty` republishes both snapshots — at the shared version, as always (§3) —
with nothing laid out or resolved first.
