# Phone protocol v1

`POST /join` is unchanged: form field `name`, JSON response `{"playerId":"UUID"}`.
The page opens `/ws` using `ws:` or `wss:` to match its origin. All messages are
UTF-8 JSON text objects. No command carries a player ID: identification binds it
for the lifetime of the connection. Joining/identifying by an existing name is
identity recovery, not authentication.

First client message, within 10 seconds:

```json
{"type":"identify","version":1,"playerId":"UUID"}
```

A valid identity receives `{"type":"ready","version":1}` followed by a full
`state`. Invalid identification/version receives an `error` with reason
`invalid_identification`, then closure. An absent player receives
`{"type":"sessionEnded","reason":"player_gone"}` and must join again.

Commands after identification:

```json
{"type":"buzz","requestId":1}
{"type":"skip","requestId":2}
{"type":"select","requestId":3,"questionId":"UUID","selectionTurn":4}
```

Request IDs must be increasing positive safe JSON integers (at most 2^53 − 1).
The latest 64 results are cached per connection. Repeating an ID returns its
original result, even if the command payload differs. An older evicted ID returns
`expired_request` and never executes again. Reconnecting starts a new ID scope.

Every valid command receives:

```json
{"type":"result","requestId":1,"outcome":"accepted","reason":null,"message":null,"revision":12}
```

Outcomes are `accepted`, `late_buzz` (recorded, without the right to answer), and
`rejected`. Rejection reasons are `wrong_phase_or_ineligible`, `paused`,
`forbidden_selection`, `stale_turn`, `question_unavailable`, `player_gone`,
`player_error`, `expired_request`, or `malformed_message`. Human-readable `message`
is explanatory, not an enum. Malformed commands use `requestId:null` because the
message cannot be trusted; invalid JSON, duplicate keys, trailing JSON values,
unknown fields/types, invalid UUIDs, and incorrect numeric types never mutate
the engine. Binary messages are rejected. Client frames and messages are limited
to 4096 bytes; oversized frames close the socket.

A snapshot is `{"type":"state","view":{...}}`, containing:

| Field | Meaning |
| --- | --- |
| `revision` | Engine revision, incremented after each accepted event |
| `phase` | Domain phase name, such as `ChoosingQuestion` or `PlayerAnswering` |
| `round`, `chooser` | Current round and Chooser names, nullable |
| `player` | `id`, `name`, `score`, and `role` (`player`, `chooser`, `answering`) |
| `status`, `paused` | Audience status text and pause flag |
| `actions` | Advisory `buzz`, `skip`, `select` booleans |
| `board` | Chooser only during ChoosingQuestion; otherwise null |

The board contains `selectionTurn` and `themes`. Fully played themes are omitted.
Each theme has `name` and
`questions`; each question has only `id`, `price`, and `played`. No Pack metadata,
question text, Pack answer, media, or local path is serialized. All text is rendered
as text on the phone. A phone ignores snapshots at or below its current revision
within a connection. A fresh connection's initial snapshot is authoritative.

Snapshots and results can arrive in either order. The client tracks pending
request IDs independently; any correlated result releases its pending command,
but an older result cannot replace newer snapshot status. The displayed board's
DOM survives unrelated updates. Selection is disabled while pending, disconnected,
or waiting for the initial snapshot. An accepted selection keeps that turn's
prices disabled even if the result arrives before the updated board.
Buzz availability remains advisory to avoid
delaying a fresh Buzz Window or Late Buzz until a phone gets an enabling update.

There is one replaceable pending snapshot and a separate queue of 32 required
results per connection. Result overflow closes the connection; it never blocks
the engine. Each write/flush has a five-second deadline. Server ping/pong runs
every 15 seconds with a 15-second timeout. The browser reconnects with jittered
exponential backoff from 400–500 ms to 8–10 seconds, re-identifies, and waits for
a fresh snapshot. Identification has a ten-second deadline on both ends.

An unacknowledged client command times out after five seconds. On either a command
or identification timeout, the phone starts reconnecting without waiting for the
old socket to finish closing. It ignores late messages and close events from that
socket. Pending and offline commands are
discarded, never replayed. A lost acknowledgement means an uncertain outcome.
Confirmed removal sends `sessionEnded` with `player_gone`; shutdown/reset/Pack
replacement uses `session_replaced` where possible. Either returns the page to
joining. A plain connection loss only reconnects and does not remove the player.

Compatibility HTTP routes retain 200 for accepted Buzz/Skip, 409 `Too slow` for a
recorded Late Buzz, 410 for an absent player when checked by the engine, 400 for
invalid requests, and 503 when the supplied pause gate denies the action.

## Final rounds

Use the same identified socket, request IDs, result cache and revision rules.
Example commands from different steps follow.

```json
{"type":"removeTheme","requestId":4,"step":"d25a563f-b0f0-40cc-88ea-52fc5b509e32","themeId":2}
{"type":"confirmStake","requestId":5,"step":"1e2182f1-7dc0-45c5-b3f5-2b6934a97ed5","amount":120}
{"type":"draft","requestId":6,"step":"cc93c7ac-554d-43c3-807a-278ce9ec5651","version":1,"text":"Paris"}
{"type":"submit","requestId":7,"step":"cc93c7ac-554d-43c3-807a-278ce9ec5651","version":2,"text":"Paris, France"}
```

The view adds nullable `finalRound` and four `actions` flags named after these
commands. `roundIndex` is zero-based. Discard unsent input if that index
changes, including when snapshots were conflated. Use the current snapshot's opaque `step` UUID. It changes on each
turn, review step, phase, pause and resume. Commands from an obsolete step
are rejected. No player action is available while paused.

- Only the current remover gets `themes`, a list of `{id,name}` with stable
  zero-based indices into the loaded round. Names may repeat.
- `limit` is the player's maximum during betting. `confirmed` indicates a fixed
  stake. All in edits the phone field locally. Only `confirmStake` sends an
  integer amount between 1 and the limit. Unconfirmed stakes default to 1.
- `draft` and `version` are available only while editing the player's own
  answer, initially an empty string and 0. Both commands send the full text
  and exactly the next version. The limit is 512 UTF-16 code units, allowing
  even fully escaped input inside the 4096-byte message. The page sends at
  most one draft per 250 ms with one outstanding draft. Submit can immediately
  follow a pending draft on the ordered socket. `locked` indicates submission.
- The client preserves the input element during updates. It discards unsent
  edits on disconnect, then loads the fresh saved draft or locked status.
  Anyone joining under the same name has that player's access. See
  [ADR 0006](adr/0006-final-drafts-and-disclosure.md).

No view sends stake amounts, someone else's drafts, locked text or Pack
solutions to a phone. The desktop windows show readiness during collection.
