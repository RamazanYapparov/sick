# Special questions on the regular board

Four regular-board flows, covering Pack loading, engine rules, phones, host
controls and Shared Display. The prices, timeouts and edge cases below are
fixed sick rules, not a claim that every SIGame configuration behaves this
way. Player-facing behavior is described in the [README](../../README.md).

| Stage | Who answers | Correct at x1 | Wrong or timeout | Next Chooser |
| --- | --- | --- | --- | --- |
| 1. No risk | Chooser alone | Twice the board price | No loss | Same Chooser |
| 2. Secret | Assigned player alone | Selected price | Lose selected price | Assigned player |
| 3. For all | Everyone independently | Board price each | Lose board price each | Same Chooser, except a race winner |
| 4. Stakes for all | Everyone independently | Own private stake | Lose own stake | Same Chooser |

A Secret without a question pays the selected price immediately. In a race,
only answers up to and including the first correct one count.

## Shared contract

- Keep the board price and question ID unchanged. Reveal the type only after
  selection by the Chooser or host. A host selection still acts for the
  Chooser. Mark only that cell played. Freeze the roster until question exit;
  disconnects do not remove players. No Buzz, Host Pick, player Skip vote or
  `Skip Answer` in these flows. Reject them in the engine, including HTTP.
- Keep the solution on the desktop. Release question media, Answer Options
  and Point Answer image access only when answering opens. The host can see
  the key then; the Shared Display gets it after the last result. Play sound
  only on the Shared Display. Allow input during the first Media Hold; start
  the answer clock when it ends, fails or is skipped. Replay costs answer time.
- Apply the host's Score Multiplier to the **effective** correct award, with
  halves rounded up. Automatically score Answer Options at x1. The host
  judges text, speech and points. Record each judged answer once for accuracy,
  never Reaction Time. Show the base amount and signed delta separately.
- Keep decisions inside `GameEngine.process`. Bind actions to the current
  player, question and turn, attempt or review step. Accept only the first
  valid decision across tabs, host and expiry. Pause clocks and media together;
  reject input and stale callbacks. Reconnect from an authoritative snapshot,
  never replay a command. Score adjustments change live scores, not frozen
  terms. Keep the [phone protocol](../phone-protocol.md) limits and identity rules.
- `Skip Question` consumes the cell without scoring or recording answers before
  direct settlement or group review. Clear private data, image access, timers
  and playback on exit, reset or Pack replacement. Return to the board with a
  fresh selection turn, or to `RoundEnd` if the last cell was played. Never
  use the final's whole-round completion path for a regular question.
- Enable each type in `PackSanitizer` only with its playable flow. Preserve
  special-only themes and rounds. Log malformed questions and omit them, not
  their playable neighbours. Keep the existing `final`/`themeList` first-question
  and admission rules. Do not reinterpret explicit `forAll` in a final here.

## 1. No risk — one direct attempt

1. **Pack.** Map `noRisk`, `forYourself` and legacy `sponsored` to the same
   rule. For legacy scenarios separate question and answer at the first
   `marker` before mapping media. Share that split with ordinary and auction
   scenarios so answer content cannot appear in the prompt. Preserve the
   existing validation for spoken answers, options and points.
2. **Engine.** Extract the direct attempt and settlement from the end of
   [an auction](stake-questions.md). The caller supplies the player, correct
   award and loss. Bidding stays in `AuctionFlow`. Do not fabricate a winning
   bid or Buzz. Start a three-second announcement, then give the Chooser one
   25-second attempt. A submitted point stops the clock for judgment. A wrong
   answer or expiry counts as incorrect even though the score delta is zero.
3. **Room.** Show “No risk”, the player and potential award on both windows.
   Use `QuestionPlayback` for the announcement and clock. Reuse the regular
   `attemptId` submission controls only on that player's phone. Observers see
   who is answering. End with the usual answer reveal, never a second attempt.

**Acceptance.** At a board price of 300, the host can award 300, 600 or 1200;
a correct option earns 600. A wrong option or timeout changes the score by
zero and records one miss. Test a lone player, negative score, host selection,
legacy answer media, skip during announcement and unchanged auction losses.

## 2. Secret — assign a player and choose a price

| SIQ type | Before assignment | After assignment |
| --- | --- | --- |
| `secret` | Show eligible recipients only | Reveal theme and price choices, then play |
| `secretPublicPrice` | Announce theme and price choices first | Recipient sets the price, then plays |
| `secretNoQuestion` | Choose a recipient without showing the price | Resolve price, award it and show the result without asking anything |

1. **Pack.** Keep the three variants distinct. Read `theme`, `selectionMode`
   and the `price` parameter by name, not the first arbitrary `numberSet`.
   Fall back to the board theme for blank overrides. Represent the award-only
   variant explicitly: it requires neither a prompt nor a `right` answer and
   never creates an answer attempt. Do not weaken validation for other types.
   Preserve nested legacy type parameters in `siq/xml`: `cat` means ordinary
   Secret; `bagcat` maps `knows=before/after/never` to public/ordinary/award-only,
   `self=true` permits self-assignment. Convert `cost` as a fixed integer,
   `[min;max]` or `[min;max]/step`. Use the scenario split from stage 1.
2. **Assignment.** The Chooser has 30 seconds to pick another player; `any`
   permits themselves, absent mode means `exceptCurrent`. Auto-assign a sole
   candidate. With none, explicitly announce the solo exception and assign
   the Chooser. On timeout pick an eligible player at random. Transfer the
   next choice immediately, even on loss or later skip. A skip before
   assignment leaves the original Chooser in control.
3. **Price.** The recipient gets 30 seconds. A missing price or zero maximum
   offers the lowest and highest positive board prices in this round, including
   played cells. If none exist, use the nominal price. Equal bounds resolve
   automatically. Otherwise offer the endpoints for an omitted or zero step;
   a positive step allows `min + n × step` up to `max`, starting at `n = 0`.
   Reject negative or inverted ranges. Timeout selects the minimum. This is
   not a bid: the recipient's score does not cap the price.
4. **Room and controls.** Show the public information above on both windows
   and phones, including the acting player and clock. Only that phone gets
   recipient IDs or price controls. Add turn-scoped `assignSecret` and
   `chooseSecretPrice` commands. Let the host act for the current player.
   Commit fixed prices and automatic transitions under the same engine lock.
5. **Result.** Reuse stage 1's announcement and attempt at the selected price.
   For `secretNoQuestion`, credit exactly once on price resolution, without a
   multiplier, media, verdict or accuracy entry. Keep the result visible until
   the host continues, including when both choices were automatic.

**Acceptance.** Cover all three disclosure orders, self allowed/forbidden,
solo play, fixed and default prices, duplicate names in themes, disconnected
recipient and a host/phone/timeout race. For `[150;450]/100`, accept 250 and
reject 200. Verify an award-only Pack with no answers loads and a duplicate
confirmation cannot pay twice. Check both windows for premature disclosure.

## 3. For all — private answers at the board price

1. **Pack and entry.** Stop coercing regular `forAll` to `Simple`. Read
   `completionMode`; use normal review unless it is `firstCorrect`. Announce
   the theme, price and mode for three seconds. Everyone on the frozen roster
   answers without betting, including players at zero or below. Allow 45 seconds.
2. **Shared collection.** Extract private collection and review from
   `FinalRound` behind a module that accepts the roster, question and scoring
   terms and returns outcomes and completion. Leave theme elimination and
   round exit with the final. Preserve [draft recovery and disclosure](../adr/0006-final-drafts-and-disclosure.md)
   for ordinary collection. Do not create a fake final or duplicate its timers.
3. **Phones.** Reuse `draft` and `submit` with a fresh step and per-player
   version. Expose a regular group view distinct from `finalRound`; key local
   input by question ID as several collections can occur in one round. Keep
   the 512-unit text limit, full-text Submit, explicit clearing, saved status
   and reconnect recovery. Options and points require explicit submission.
   Send only the player's own editable draft, controls and lock status. Never
   log or persist submissions. This does not change spoken buzzer questions.
4. **Ordinary review.** Show readiness, not drafts. Close on all submissions,
   expiry or host close. Lock the latest received text; blank text or an
   unsubmitted option or point is missing. Stop playback. Freeze ascending
   score order, breaking ties by roster order. Show a name for one second,
   then that player's answer. Settle missing answers as wrong and options
   automatically; wait for the host on text and points. Advance manually,
   show the solution after all outcomes, then return to regular play.

### Race: `completionMode="firstCorrect"`

- Rank explicit submissions by engine acceptance order, never phone clocks,
  draft timestamps or the speed of judging. No second attempt. Explain on
  the phone that unsubmitted drafts do not enter the race. Reject blank Submit.
- While collection is open, privately show the host the earliest unresolved
  submission for judgment. Keep accepting later submissions while that one is
  pending. Options use the key. Keep verdicts, scores and answers off the
  Shared Display and phones until collection closes. This is the only exception
  to readiness-only host disclosure. Do not apply provisional deltas yet.
- Close immediately at the first confirmed correct answer. Otherwise close
  when everyone submits, time expires or the host closes; finish pending
  judgments in order. Reveal and settle only earlier wrong submissions and
  the winner, using the stored verdicts once. Ignore later submissions and
  non-submitters without changing their stats or scores. If nobody wins,
  settle submitted misses only. Transfer the choice to the winner, otherwise
  keep the original Chooser. No skip once collection has closed.

**Acceptance.** Exercise consecutive group questions, last draft vs Submit,
reconnect, option and point privacy, no answers, early close during media and
score edits during review. Race example: A submits wrong, B correct, C correct
before A is judged. At 300 and x1, A loses 300, B gains 300 and chooses next,
C stays unchanged. Test no winner and a skip with provisional verdicts. Replay
a real final to verify unchanged draft, disclosure and completion rules.

## 4. Stakes for all — private stakes on one board cell

1. **Pack.** Allow regular `stakeAll` without changing `stake`, legacy
   `auction` or final loading. Keep a distinct path from public bidding.
2. **Betting.** Share the [final's private betting rules](final-rounds.md),
   entering directly from selection without removing themes. Freeze each
   limit at `max(1, score)`. Assign 1 automatically at scores of 1 or less.
   Others have 30 seconds to confirm an integer from 1 through their limit.
   All in fills the field only. Expiry or early close assigns 1 to unconfirmed
   players. Start the announcement immediately once all stakes are fixed.
3. **Room.** Show theme, clock and readiness only during betting. Reuse
   `confirmStake` with a new step and the player's own limit. No host proxy.
   Hide amounts from other players and both desktop views until judgment.
   The host may close betting or answers early, pause or skip before review.
4. **Settlement.** Use stage 3's ordinary collection and review, substituting
   the player's committed stake for the board price. Reveal the stake and
   signed delta together. Missing answers lose the full stake. Do not change
   the Chooser, eliminate themes or mark other questions played.

**Acceptance.** Test all automatic stakes, unconfirmed All in, invalid and
repeated confirmations, changing scores after betting opens and skip without
loss. A player at 501 who stakes 501 and earns x0.5 gains 251; a player at −10
with no answer loses 1. Check a mixed round followed by a real final; no stake,
draft, countdown or review cursor may carry over.

## Verification and delivery

For each stage update the [README](../../README.md), [vocabulary](../../CONTEXT.md)
and phone protocol to describe only shipped behaviour. Replace tests asserting
that the newly supported type is filtered out. Exercise mixed and single-type
Packs through `SiqPack.open`, engine events with deterministic time and choices,
Ktor snapshots, browser input, desktop audience views and virtual playback time.
Test pause, stale callbacks after reset, duplicate tabs and the last cell in
both a continuing and a last round. Play through with two phones, host and
Shared Display, including a returning player and an ordinary question afterward.

Run the affected test classes and phone checks after each stage. Before release:

```sh
./gradlew :siq:test :core:test :server:test :composeApp:desktopTest
node --test server/src/test/js/phone.test.cjs
```

## References and scope

SI: [question scripts](https://github.com/VladimirKhil/SI/blob/master/src/Common/SIPackages/ScriptsLibrary.cs),
[legacy conversion](https://github.com/VladimirKhil/SI/blob/master/src/Common/SIPackages/Question.cs#L316-L445),
[legacy price syntax](https://github.com/VladimirKhil/SI/blob/master/src/Common/SIPackages/TypeConverters/NumberSetTypeConverter.cs),
[race order](https://github.com/VladimirKhil/SI/blob/master/src/SICore/SICore/Clients/Game/GameController.cs#L4590-L4685),
[prices and stakes](https://github.com/VladimirKhil/SI/blob/master/src/SICore/SICore/Clients/Game/GameController.cs#L4929-L5128).
Keep fixed sick rules for now. Configurable modes, arbitrary SIQ scripts,
new answer formats and changes to final eligibility are separate work.
