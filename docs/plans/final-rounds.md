# Final rounds

**Implemented.** A final round narrows the list
of themes to one, collects private stakes, then asks everyone the same
question. The host judges one answer at a time. A Pack can start
with a final, contain several finals, or continue with a regular round.

The rules below apply to the first release. Class and command names are
implementation suggestions. Follow [AGENTS.md](../../AGENTS.md),
[CONTEXT.md](../../CONTEXT.md) and the existing [phone protocol](../phone-protocol.md).

## What the room sees

| Phase | Shared Display | Phone | Host |
| --- | --- | --- | --- |
| `FinalThemeElimination` | Remaining themes, current player and 30 s clock | Current player can remove a theme | Resolve ties, remove a theme on the player's behalf |
| `FinalBetting` | Surviving theme, readiness and 30 s clock | Enter a stake or choose All in, then confirm | See readiness and close betting early |
| `RevealingFinalQuestion` | Theme and 3 s countdown | Wait for the question | Pause or resume |
| `FinalAnswering` | Question, media, readiness and 45 s clock | Edit a private answer or submit it early | See the Pack answer and readiness, close answers early |
| `FinalReview` | Current player, then their answer, then stake and score change | Wait for review | Pause or resume the reveal, judge, advance |
| `ShowingFinalAnswer` | Correct answer and any answer media | Wait for the host | Continue to `RoundEnd` manually |

Use the existing visual style and panel sizes. Give theme names, the active
player, readiness and the score change clear visual prominence. Keep sound
on the Shared Display. During collection show only which players have finished
each step. A draft does not mark its author ready. Neither desktop window
receives private text or stakes through its audience view before reveal.

### Participants and theme elimination

- Everyone registered at round entry answers, including players with zero
  or negative scores. A disconnect leaves the player in the round. Freeze
  the roster until `RoundEnd`. Existing players can reconnect by name.
- Only players with positive scores remove themes. If nobody qualifies, all
  players remove themes. With one theme, go straight to betting. No Chooser,
  Buzz Window, Host Pick, Buzz or player Skip vote is needed in a final.
- Freeze the score groups at entry. For N remaining themes, schedule N−1
  removals by cycling through eligible players in ascending score order,
  rotating the cycle so a leader makes the last removal. At an unresolved
  tied position the host picks from that score group. Remember the chosen
  order on later cycles. Start each 30 s clock once the player is known.
- The player and host can both act on the current turn. Accept the first
  valid removal only. On expiry remove a random remaining theme. Use stable
  theme identifiers even when names repeat.

For scores 100, 300 and 700, five themes give the order **700 → 100 → 300 →
700**. With two themes only 700 acts. With one eligible player they remove
all but one theme.

### Stakes and answers

- Freeze each player's limit when betting begins. A score above 1 allows an
  integer from 1 through that score. At 1 or below, assign 1 automatically.
  All in fills the maximum. Only explicit confirmation commits an entered
  amount. A confirmed stake is final. Unconfirmed stakes become 1 on timeout
  or early close, even if the player typed another amount.
- Once all stakes are fixed, including when all were automatic, start the
  three-second reveal. Do not expose the question while betting. Enable text
  input as soon as the question appears. For options, players type the label
  or answer text. For a Point Answer, they describe the spot in words. Keep
  the options and unmarked image on the Shared Display.
- Start the 45 s answer clock when the question appears, after Media Hold if
  present. Accept input throughout the hold. Preserve media skip, failure
  handling and Media Replay. Replay consumes answer time. Stop playback when
  collection ends, even if everyone submits during Media Hold.
- Save private drafts in engine memory as players type. Submit locks the
  current text immediately. When everyone submits, begin review automatically.
  On timeout or early close, lock the last draft received by the engine for
  each remaining player. Blank or missing text means no answer. The host
  cannot enter a stake or answer for a player.
- The host can pause and resume every timer and media. Reject player actions
  and stale expirations during pause. The host can skip the whole round
  before review, discarding submissions without scoring or recording answers.
  Manual score changes remain available throughout. They never reorder a
  frozen turn sequence or change a frozen stake limit or accepted stake.

### Review and scoring

1. At review entry, freeze the player list in ascending order of current
   score, breaking ties by roster order. Show the first player's name.
2. Automatically reveal only that player's answer one second after showing
   their name. Keep the stake hidden from everyone else, including the host,
   until judgment.
3. The host uses the regular judgment controls. Apply the Score Multiplier
   to the stake for a correct answer, rounding halves up. A wrong answer
   always costs the full stake. Show the original stake and signed score
   change separately. Revealing a missing answer displays “No answer” and
   automatically settles it as wrong.
4. Leave the outcome visible until the host advances. Repeat for each player.
   Manual score adjustments remain available without undoing a verdict or
   rewriting statistics. There is no separate undo action.
5. After the last outcome, show the Pack answer, including correct options,
   the Point Answer marker or answer media as appropriate. Keep it visible
   until the host continues, even after media ends. Enter `RoundEnd` directly.
   Preserve next-round navigation, tied standings on the last round and
   `Finish Game` leading to `GameOver` and the Pack's Finished record.

Each judged final answer contributes to accuracy. Track the count of answers
with a Reaction Time separately from total judged answers. A player with
only final answers has no average Reaction Time. Skip votes stay unchanged.

## Implementation sequence

### 1. Load final rounds in `siq`

- In `mapper/package.kt`, map both `final` and `themeList` to `RoundType.Final`.
  Recognize both spellings in the Pack browser badge. Preserve Pack order.
- Select the first **original XML question** in each named, nonempty final
  theme before mapping or filtering. The existing `mapNotNull` can otherwise
  promote a later question after a mapping failure. If the first is broken
  or unsupported, log and omit the entire theme.
- Accept absent or empty type, `simple`, `stakeAll` and `forAll` under the
  same final rules. Distinguish `stakeAll` from `stake` before the current
  type mapping loses that information. Keep regular-round rules unchanged.
  Preserve existing Pack media validation and `OpenedPack` ownership.
- Update `PackSanitizer.kt` and its error message. Drop empty rounds and
  allow final-only Packs. Reject only when no playable rounds survive.

### 2. Model the round in `core`

- Add the six phases above in `state/States.kt`, events in `event/FinalEvents.kt`
  and nullable `GameState.finalRound` backed by immutable `FinalRoundState`.
  Store roster IDs, remaining themes, elimination turns and tie choices,
  stake limits and commitments, drafts and locked answers, timer identity
  and remaining time, frozen review order, cursor and reveal stage.
- Extract final rules into `FinalRound` and `ThemeEliminationOrder` under
  `engine`. Keep all validation and mutation inside `GameEngine.process`.
  Make random removal deterministic in tests through an injected choice.
  Resolve automatic steps in the same transition without reentrant events.
- Share round entry between `StartGame` and `NextRound`. Clear ordinary
  question state on entry. A final ends after one question regardless of
  eliminated themes. Clear private data, pending turns and timers on exit,
  skip, reset or Pack replacement. Preserve regular completion logic.
- Bind every command and scheduled event to its round and relevant turn,
  timer or review step. An old timeout, duplicate tab or double host click
  cannot remove a second theme, change a commitment or apply a second verdict.
  Use the engine lock and injected clock as described in
  [ADR 0001](../adr/0001-reaction-time-measured-at-host.md).

### 3. Connect phones through `server`

- Extend `PhoneProtocol`, `PhoneView` and the existing `/ws` route with
  actions for theme removal, stake confirmation, draft update and answer
  submission. Retain request IDs, bounded results, validated connection
  identity and fresh snapshots from [ADR 0005](../adr/0005-reactive-phone-websocket.md).
  Keep board selection and compatibility HTTP routes unchanged.
- Send each phone its own available actions, limit, saved draft while editing
  and confirmation status. Keep another player's private data, Pack answers,
  question content, media and paths out of phone payloads. Never log private
  input or persist it to disk. Name recovery still lets someone using the
  same name act as that player and recover their draft.
- In `server/src/main/resources/phone`, preserve focus, caret and local typing
  across timer snapshots. Bound draft traffic and input size within the
  protocol limits. Version draft edits per attempt to reject stale writes.
  Include the current text in Submit so a pending draft cannot overwrite it.
  Explain automatic submission and show whether changes reached the host.
- Reconnect from a fresh snapshot without replaying commands. Restore the
  server draft or show the locked status. A disconnected phone's unsent
  keystrokes cannot be recovered. Build views and write sockets outside
  the engine lock.

### 4. Integrate desktop timing and audiences in `composeApp`

- Extend `QuestionPlayback` to own the final clocks, reveal delay, pause and
  media queue. Cancel obsolete work on transitions. Repeated draft events
  must never restart media or a timer. Keep regular reveal offsets and
  automatic answer dismissal confined to regular questions.
- Keep `DesktopSessionController` transition handling queued on the EDT.
  Implement host controls and disclosure rules in `audienceViews`. Use
  dedicated panels through `PanelContent`, with no raw final state in the UI.
  Preserve [media thread isolation](../adr/0003-video-frames-cross-threads-as-pixels.md).
- Update the README, domain vocabulary, engine guidance and phone protocol
  with the new flow and privacy limits. Record the draft recovery and
  disclosure decisions alongside ADR 0005.

## Verification before release

| Area | Required cases |
| --- | --- |
| Pack loading | Both aliases, all accepted types, excluded auction, broken first question followed by a valid one, empty themes, text descriptions of Point Answers, options, final-only and mixed Packs |
| Elimination | One theme, one player, all scores nonpositive, mixed scores, tied leaders across cycles, duplicate theme names, timeout racing the host and phone |
| Stakes and drafts | All automatic, min/max and invalid amounts, unconfirmed All in, blank or cleared draft, early close, lost connection, reconnect, duplicate tabs, stale commands, simultaneous expiry and submit |
| Review | Both desktop views before and after every reveal, no answer, equal scores, score edits at each stage, duplicate verdict, all three multipliers, unchanged average Reaction Time |
| Playback | Virtual time for 30/30/3/45 s and each 1 s answer reveal, pause and resume, Media Hold, replay, media failure, early completion, last answer stays visible, no stale callback after reset |
| Integration | Ktor and browser tests for private snapshots, restored drafts and no offline replay. Play through two phones, host and Shared Display. Skip a final and play consecutive finals followed by a regular round. Check standings and Pack history |

Run from the repository root after implementation.

```sh
./gradlew :core:test :siq:test :server:test :composeApp:desktopTest
node --test server/src/test/js/phone.test.cjs
```

## Scope and references

Admission rules and timers are fixed for now. A later game configuration
feature can expose them. [Choosing an option](mobile-answer-options.md) and
[marking a Point Answer](mobile-point-answer.md) on a phone are separate
features for regular and final rounds. Regular answers stay spoken for now.

SIGame revision `f472327` informed the [round rules](https://github.com/VladimirKhil/SI/blob/f47232764d129fb5d547bdd26ce9351c4ab08dde/src/Common/SIEngine/Rules/WellKnownGameRules.cs#L62-L74),
[theme selection](https://github.com/VladimirKhil/SI/blob/f47232764d129fb5d547bdd26ce9351c4ab08dde/src/Common/SIEngine/QuestionSelectionStrategies/RemoveOtherThemesStrategy.cs#L68-L120),
[turn order](https://github.com/VladimirKhil/SI/blob/f47232764d129fb5d547bdd26ce9351c4ab08dde/src/SICore/SICore/Clients/Game/ThemeDeletersEnumerator.cs#L94-L154)
and [hidden stakes](https://github.com/VladimirKhil/SI/blob/f47232764d129fb5d547bdd26ce9351c4ab08dde/src/SICore/SICore/Clients/Game/GameController.cs#L2603-L2668).
The rules agreed for sick above govern implementation.
