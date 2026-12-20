# Stake questions: open auctions

In a regular round, players bid in public for the exclusive
right to answer a question. The winner plays for the winning bid instead of
the board price and becomes the next Chooser, even if the answer is wrong.

## Pack support

- Play SIQ 5 `question` elements with `type="stake"` and older SIQ questions
  with a nested `<type name="auction" />` and a legacy scenario. Map both to
  the same auction rules. This is not a general upgrade of pre-5.0 Packs.
- Keep `stakeAll` separate. It means private stakes from multiple players,
  not an auction; regular play follows [Stakes for all](special-questions.md).
  Leave Final Round loading and play unchanged, including the exclusion of
  `stake` there.
- Keep the existing validation for question content, media and answers.
  Support spoken answers, Answer Options and Point Answers, with text,
  images, audio and video. Keep playable auction-only themes and rounds.
- On the board, show only the usual price. Neither the phone nor the desktop
  board should identify an auction before selection.

## What the room sees

| Stage | Shared Display | Phone | Host |
| --- | --- | --- | --- |
| Bidding · 30 s per turn | Leading bid and bidder, whose turn it is, timer and recent actions | Current bidder gets controls; everyone sees the public state | Full history, act for the current bidder, resolve ties |
| Winner · 3 s | Winner and winning bid | Winner and winning bid | Pause or skip |
| Answer · 25 s | Question, media, winning bid, winner and timer | Only the winner can answer; others see who is answering | Manage media and judge spoken answers or points |
| Result | Correct answer, original winning bid and signed score change | Existing answer feedback where applicable | Same result and normal continuation |

Keep the question, answer choices, images and playback hidden until the
winner announcement ends. Bidding starts immediately on selection. Sound
plays only on the Shared Display.

## Bidding rules

### Eligibility and turns

1. Freeze the scores used for eligibility, order and bidding limits when
   bidding opens. Host score adjustments still change actual scores but do
   not change this auction's limits or order.
2. The Chooser opens and cannot pass. Everyone else needs a score **strictly
   above** the board price. The Chooser participates even at zero or below.
3. If the Chooser cannot choose a higher amount, use the board price
   automatically, even if it exceeds their score. This forced bid is not
   All in. If the Chooser can bid higher, let them choose the opening amount
   even when nobody else qualifies.
4. After the Chooser, take turns in ascending score order. For a tie the host
   chooses the next player from the tied group. After 30 seconds without a
   decision, choose randomly from that group. Reuse the established order on
   subsequent circuits, skipping eliminated players.
5. A player may pass **only on their own turn**. Passing is permanent for
   this auction. After a bid, eliminate every opponent whose frozen score is
   at most the bid. Matching a bid is not allowed.
6. Once a bid stands and only one bidder remains, end bidding immediately.
   The winner cannot raise their own winning bid. Transfer the Chooser role
   at this point, before revealing the question. No points change hands yet.

### Amounts and All in

- The step is the largest power of ten no greater than the smallest positive
  question price in the round, with a minimum step of 1. A minimum price of
  50 gives a step of 10; 200 or 500 gives 100; 1000 gives 1000.
- The opening minimum is the board price. For ordinary bids, round it up to
  the step. For a raise, round the current bid plus one step up to the step.
  Do not accept ordinary bids off the step or above the player's frozen limit.
- Any voluntary bid for the entire frozen score is **All in**, whether typed
  or entered with the button. It need not be a multiple of the step. It must
  still beat the current bid. After All in, only a larger All in or a pass
  is legal.
- Example: at 500 with a step of 100, a player with 550 can go All in for
  550 or pass. A Chooser with 200 forced to open at 500 does **not** prevent
  the next player from making an ordinary bid of 600.

### Controls, timers and connection loss

- Start a fresh 30-second clock for each bidder. Opening timeout means the
  board price; later timeouts mean pass. A disconnected player gets the full
  turn. The host may act on the player's behalf.
- Show a numeric field starting at the lowest legal bid, `−` and `+` for one
  step, `All in`, `Bid` and `Pass`. `All in` fills the field; `Bid` commits it.
  If only All in and pass are legal, prevent ordinary raises and still require
  confirmation for All in. On the phone, keep Pass visible but disabled on the first turn.
- Show observers, including players who passed, the leader, bid, current
  bidder and clock without actionable controls. Reconnecting restores the
  current authoritative turn and eligibility, not an offline command queue.
- Accept only the first valid decision for each turn across host, phones and
  timeout. Reject late actions, including an old command from the same player
  after the order has cycled back to them.
- The host can pause and resume every stage, including the winner announcement,
  tie resolution, bidding, media and the answer clock. Freeze timers and
  playback, block player actions and preserve the amount entered on the phone.

## Answer and scoring

- Give the winner a single direct attempt. No Buzz Window, Late Buzz, Host
  Pick, player Skip vote or `Skip Answer`. A wrong answer or timeout ends the
  question; nobody else can answer.
- Allow answers as soon as the question appears. Start the 25-second clock
  after the first Media Hold, or immediately if there is none. Preserve media
  skip, failure handling and Media Replay. Replay consumes answer time.
- For spoken answers and Point Answers, the host awards half the winning bid
  rounded up, the full bid or twice the bid. A submitted point stops the clock
  for judgment. Score Answer Options automatically at full value using the Pack
  key, without a host verdict or multiplier.
- A wrong answer or timeout costs the full winning bid. Apply the delta once
  to the player's actual score. Show the original bid and signed delta on both
  desktop windows, e.g. a bid of 700 and an award of +1400.
- Count judged answers and timeouts towards accuracy, never Reaction Time.
  Passing is not a Skip vote. The winner keeps the next choice after a loss.
- Before settlement, `Skip Question` is available throughout the auction and
  answer, including the winner announcement. Mark the question played without
  scoring or recording an answer. Before a winner is determined, retain the
  original Chooser; afterwards retain the winner. Follow the usual end of
  round flow if no questions remain.

## Implementation plan

1. **`siq` and `siq/xml`** — Read the legacy nested type as well as the
   modern attribute. Distinguish `stake` from `stakeAll` before filtering.
   Update Pack sanitization and its existing tests without widening Final Round
   eligibility.
2. **`core`** — Model auction progress, frozen limits, turn order, legal
   actions, history, winner and winning bid. Keep the board price unchanged.
   Route selection through bidding and a direct answer, not a synthetic Buzz.
   Apply the winning bid consistently across verdicts, submissions, timeouts,
   statistics and Chooser transitions. Clear auction state on exit or reset.
3. **`server` and phone client** — Extend the [phone protocol](../phone-protocol.md)
   with turn-scoped bidding actions and public auction state. Validate identity,
   turn, amount and pause state in the engine. Render bidder and observer views,
   then reuse the winner's option and point controls. Do not expose question
   content early or send the answer key to phones.
4. **`composeApp`** — Add host and Shared Display views, host proxy controls,
   tie selection, winner announcement and timer orchestration. Integrate playback,
   pause, skip, results and the return to the board. Cancel stale callbacks on
   stage changes and reset.
5. **Documentation** — Update the [README](../../README.md),
   [domain vocabulary](../../CONTEXT.md) and phone protocol when implemented.
   Distinguish a public auction bid from a private final stake.

## Verification before release

| Area | Required cases |
| --- | --- |
| Pack loading | Modern `stake`, legacy `auction` with scenario, mixed and auction-only Packs, invalid content, regular `stakeAll` kept separate from bidding, finals unchanged |
| Eligibility | One player, no eligible opponents, negative and zero Chooser, scores equal to price, tied scores over several circuits, host tie timeout, score edits during bidding |
| Bids | Step boundaries, off-step maximum, forced nominal vs voluntary All in, larger All in only, matching or excessive bids rejected, no early pass, elimination and automatic win |
| Timing and races | Immediate bidding, 3 s winner announcement, 30 s turns and ties, 25 s answer, pause at each stage, disconnected bidder, reconnect, duplicate tabs, host vs phone vs timeout, stale events after reset |
| Answer | Spoken, options and points; all multipliers and odd bids; wrong answer and timeout without a second attempt; no double scoring; accuracy without Reaction Time; no Skip vote on pass |
| Playback and UI | No disclosure on the board or during bidding, observer controls absent, recent vs full history, first playback, replay, media skip and failure, bid and signed delta on both windows |
| Integration | Play through with phones and host proxy actions; skip before and after winning; verify next Chooser after loss, last question of a round, subsequent simple question and Final Round |

Run the affected checks after implementation and exercise the phone, host and
Shared Display together. Relevant test commands from the repository root:

```sh
./gradlew :core:test :siq:test :server:test :composeApp:desktopTest
node --test server/src/test/js/phone.test.cjs
```

## Reference and intentional differences

SIGame revision `f472327` informed the [legacy conversion](https://github.com/VladimirKhil/SI/blob/f47232764d129fb5d547bdd26ce9351c4ab08dde/src/Common/SIPackages/Question.cs#L316-L332),
[question sequence](https://github.com/VladimirKhil/SI/blob/f47232764d129fb5d547bdd26ce9351c4ab08dde/src/Common/SIPackages/ScriptsLibrary.cs#L49-L73),
[auction turns](https://github.com/VladimirKhil/SI/blob/f47232764d129fb5d547bdd26ce9351c4ab08dde/src/SICore/SICore/Clients/Game/GameController.cs#L3650-L3971)
and [winner assignment](https://github.com/VladimirKhil/SI/blob/f47232764d129fb5d547bdd26ce9351c4ab08dde/src/SICore/SICore/Clients/Game/GameController.cs#L2333-L2350).
The rules above govern SICK: no out-of-turn pass, every voluntary maximum is
All in, disconnects do not shorten turns, and existing SICK multipliers apply.
