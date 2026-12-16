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
| `actions` | Advisory booleans: `buzz`, `skip`, `select`, `bid`, `pass` and the answer and final actions below |
| `board` | Chooser only during ChoosingQuestion; otherwise null |
| `auction` | Public auction state and, for the current bidder only, a turn and bid limits; otherwise null |
| `choice` | The identified player's Answer Options or submission status, otherwise null |
| `point` | The identified player's Point Answer image reference or submission status, otherwise null |

The board contains `selectionTurn` and `themes`. Fully played themes are omitted.
Each theme has `name` and
`questions`; each question has only `id`, `price`, and `played`. No Pack metadata,
question text, answer key, media, or local path is serialized. All text is rendered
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

## Open auctions

The board never marks an auction. Once selected, `phase` is `Auction` for
`auction.stage` values `BIDDING`, `TIE` and `WINNER`. Bidding starts immediately. Everyone
sees the leader's name (`leader`), current `bid`, `allIn` flag, current
`bidder` name and `remaining` seconds. Names and amounts are null when not
yet determined. During a tie the host chooses who bids next. No phone gets
the question, choices or image reference during these stages.

Only the current bidder receives non-null `turnId`, `minimum`, `maximum`
and `step`. `minimum` is the lowest legal amount. An ordinary bid must be
in range and a multiple of `step`. The frozen `maximum` is always All in,
even off step. When both limits coincide, only All in is possible. All in
fills the local field; only Bid commits it. `canPass` is false on the opening
turn and for all observers. A pass is permanent for this auction, not a Skip
vote. Examples from different turns:

```json
{"type":"bid","requestId":4,"turnId":"620ae28e-c75d-45ca-9e0e-084f9b37ec9b","amount":550}
{"type":"pass","requestId":5,"turnId":"4917cfdd-9839-433b-b5cc-66276eb795ce"}
```

Check `actions.bid` and `actions.pass`. Pause disables both without changing
the turn or local amount. Keep edits only for the same connected turn.
Each new turn has a fresh UUID, even for the same bidder. On reconnect
use the authoritative snapshot and never resend. Only the first legal
decision from a phone, host or timeout counts. An expired turn or invalid
bid is rejected, even when the bidder has another turn.

`auction` stays present through `ANSWER` (`PlayerAnswering`) and `RESULT`
(`ShowingAnswer`), with the winner as `leader` and the winning `bid`.
`remaining` is null during judgment of a submitted point and at result.
Buzz and Skip are unavailable. Only the winner can submit an option or
point using the regular commands below, starting immediately on reveal.
The host judges spoken answers. Public bids are unrelated to private
Final Round stakes.

## Answer Options

For SIQ `answerType="select"`, `choice` appears during `PlayerAnswering` for
the Answering Player only, during the resulting regular reveal for that
same player, or during `FinalAnswering` for each finalist. It contains
`questionId`, `attemptId`, `locked`, `verdict` and an ordered `options` array.
Each entry has exactly `id` (zero-based position in this question), `label`
and `text`. Labels and text are plain text and can repeat. The array is
empty once locked. No view echoes the submitted ID or the answer key.

A regular submission settles immediately. Only the submitting phone gets
`choice.verdict` (`correct` or `wrong`) during `ShowingAnswer` or
`ShowingRejectedOption`. Otherwise it is null. A command result of `accepted`
means the submission was valid regardless of the verdict. In a final the
choice stays private until that player's reveal. The player's `status` then
shows the result and their score includes the full stake change.

Use `submit` for one option. The first example is regular and the second
is final. The existing `select` command always picks a board question.

```json
{"type":"submit","requestId":8,"questionId":"59c95f6e-cb85-413d-a05a-4f59688455eb","attemptId":"e644e69a-a544-401e-b57c-3a50761dabfc","optionId":0}
{"type":"submit","requestId":9,"questionId":"e22a3595-b7dd-4c27-8bee-ec2977f4f61c","step":"cc93c7ac-554d-43c3-807a-278ce9ec5651","version":1,"optionId":2}
```

- A regular `attemptId` is a UUID assigned on the winning Buzz, Host Pick
  or auction question reveal.
  It survives Late Buzzes, ticks and pause. On rejection with eligible players
  remaining, `ShowingRejectedOption` blocks Buzz for two seconds. Each new
  Answering Player gets a new attempt.
- In a final, `attemptId` is null. Use the latest `finalRound.step` and
  `finalRound.version + 1`. The step changes across pause and resume.
  Keep local input for the same round index and question through that change.
  `finalRound.draft` is null and text commands are rejected.
- Check `actions.submit` and disable input while paused, pending or offline.
  Keep edits local. Only the first valid submission locks the player's answer.
  After reconnect use the new snapshot and discard unsent input. An option
  still unsubmitted when final collection closes counts as missing.

## Point Answers

For `answerType="point"`, only the Answering Player during `PlayerAnswering`
and individual finalists during `FinalAnswering` receive a non-null `point`.
It contains `questionId`, `attemptId` (null in a final), `locked` and
`imageRef`. Check `actions.submit`. Pausing disables submission and keeps
the image reference. In a final, `finalRound.draft` is null and text
commands are rejected. Use the latest step and the next version.

Fetch `GET /point-image/{imageRef}` while unlocked. The opaque UUID grants
access to the unmarked first question image on this socket's current attempt.
Treat it as a bearer link. Anyone who knows it can read the image while it
is live. Joining by the same name also grants that player's access. Use a
trusted network. A new connection gets a fresh reference. The server checks
eligibility again after loading. Submission, attempt end, disconnect,
player removal, reset and Pack replacement invalidate access.

Success returns `image/png` with `Cache-Control: private, no-store`.
The longest side is at most 1600 pixels. The response limit is 12 MiB.
The route accepts no source path or URL. A bad reference or unavailable
image returns 404. At 16 concurrent requests the server returns 503 to
additional requests. Retry on failure. The timer continues. In regular
rounds the host can judge a spoken answer. In finals only a submitted
point counts.

Use `submit` with finite JSON numbers `x` and `y` in [0, 1], measured from
the top left of the image after removing margins, zoom and pan.

```json
{"type":"submit","requestId":10,"questionId":"59c95f6e-cb85-413d-a05a-4f59688455eb","attemptId":"e644e69a-a544-401e-b57c-3a50761dabfc","x":0.25,"y":0.5}
{"type":"submit","requestId":11,"questionId":"e22a3595-b7dd-4c27-8bee-ec2977f4f61c","step":"cc93c7ac-554d-43c3-807a-278ce9ec5651","version":1,"x":0,"y":1}
```

The first valid submission locks the answer across tabs. While awaiting
judgment or the end of collection, `locked` is true and `imageRef` is null.
No view echoes coordinates or sends the target, radius or suggested verdict.
Discard tentative markers on disconnect or attempt change. Never replay
a submission. A regular submission stops the answer timer. A final submission
leaves the shared clock running for the other finalists. The host judges
each revealed point. A missing final answer settles as wrong on reveal.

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
- For text answers, `draft` and `version` are available only while editing the player's own
  answer, initially an empty string and 0. Both commands send the full text
  and exactly the next version. The limit is 512 UTF-16 code units, allowing
  even fully escaped input inside the 4096-byte message. The page sends at
  most one draft per 250 ms with one outstanding draft. Submit can immediately
  follow a pending draft on the ordered socket. `locked` indicates submission.
- The client preserves the input element during updates. It discards unsent
  edits on disconnect, then loads the fresh saved draft or locked status.
  Anyone joining under the same name has that player's access. See
  [ADR 0006](adr/0006-final-drafts-and-disclosure.md).

No view sends private final stake amounts, someone else's drafts, locked text or Pack
solutions to a phone. The desktop windows show readiness during collection.
