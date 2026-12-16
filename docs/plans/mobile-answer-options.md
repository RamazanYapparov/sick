# Choose an answer on a phone

**Implemented for regular and final rounds.** Players choose an option on their
phones for SIQ `answerType="select"`. The engine scores each choice from the Pack key. See
[ADR 0007](../adr/0007-phone-answer-options.md) and the
[phone protocol](../phone-protocol.md). The [Point Answer plan](mobile-point-answer.md)
can ship independently.

## Player and host experience

| Stage | Regular question | Final question |
| --- | --- | --- |
| Who can choose | The Answering Player after a Buzz or Host Pick | Each finalist during answer collection |
| What the phone shows | The options in Shared Display order | The same options, with a private selection per player |
| After submission | End the attempt and show the result immediately | Lock only that player's answer. Close collection when everyone submits or time expires |
| Judging | Automatically add or subtract the full price | Reveal one choice at a time in final review order. Automatically add or subtract the full stake at reveal |

Tapping an option selects it locally. Let the player change it until they press
Submit. Show clear pending and submitted states. Preserve the selection across
timer updates and pause. Disable submission during pause or disconnection.
In a regular round the host may pause or skip a pending attempt.

Keep the Shared Display neutral until the appropriate reveal. A wrong regular
answer can reopen the Buzz Window. The next Answering Player gets a fresh
selection with no previous player's choice or correctness hint.

## Implementation

1. **Check Pack mapping.** Inspect `siq/.../mapper/question.kt` and add
   `SiqPack.open` fixtures for answers keyed by label and by text. Preserve
   option order, repeated text and every accepted alternative. Match the key
   against `param.name`, `param.value` and the displayed text from
   `param.item.single().value`. Cover this distinction and
   malformed item counts before using the flag to score a choice. Assign an
   identifier scoped to the question, such as the option index. Use
   `Answer.Select.Option.correct` in the engine and keep the key off phones.
2. **Accept one choice per attempt.** Reuse the final answer submission path
   and any regular answer submission support already in place. In
   `GameEngine.process`, check player, phase, question, attempt, pause state,
   answer kind and option ID together. Bind regular attempts to the current
   right to answer. Resolve races with timeout, Skip Answer and duplicate
   tabs under the engine lock. Score a regular choice in that same transition.
3. **Extend the phone view and protocol.** Send only eligible players an
   ordered list of IDs, labels and text. Keep `select` for board selection.
   Send the selected ID through the answer command on `/ws` with the
   current attempt and request ID. Derive identity from the
   connection. Use the existing snapshot and result handling for reconnects.
   Recover submission status without replaying the command. Never serialize
   the answer key, Pack objects or another player's submission. Render labels
   and text as plain text. Keep the draft local to the current attempt.
4. **Integrate desktop playback and judging.** Use `QuestionPlayback` for
   timer cancellation and `audienceViews` for public reveal. Hide and reject
   host verdicts for options. Reuse regular and final scoring and statistics.
   Choice submission adds no Buzz. Final scores stay private until reveal.
5. **Document the audience change.** Update [the phone protocol](../phone-protocol.md),
   [ADR 0005](../adr/0005-reactive-phone-websocket.md) through a follow-up
   decision, [CONTEXT.md](../../CONTEXT.md) and the README. Describe which
   option fields may reach a phone and when.

## Verification

- Use engine sequences and virtual time to cover Host Pick, Late Buzz, a
  second attempt after rejection, expiry before submission, a delayed timer
  after submission, pause, Skip Answer and attempts to override the verdict.
- Test independent final choices, identical choices by multiple players,
  missing answers and automatic scoring at reveal. Verify one score change per verdict and
  no final contribution to average Reaction Time.
- Inspect serialized snapshots for each audience. Test invalid IDs, stale
  attempts, two tabs, lost acknowledgements, and reconnects through Ktor.
- Exercise long labels, duplicate text, non-Latin text, rotation, keyboard
  navigation and repeated snapshots in the phone client. Play both round
  types with two phones and the Shared Display before release.

## Decisions

- One selection is enough. Multiple accepted options are alternatives.
- The host sees the submitted regular choice immediately. When other players
  remain eligible, the Shared Display highlights the rejected choice for two
  seconds before the next Buzz Window opens.
