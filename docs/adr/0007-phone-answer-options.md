# Phones receive Answer Options while eligible to choose

This narrows the content restriction in [ADR 0005](0005-reactive-phone-websocket.md).
For a select question, the Answering Player or each finalist can read the
options already on the Shared Display. Each entry carries its position,
label and text. Position distinguishes repeated text and preserves Pack
order. The phone gets no key, media, question body or other player's answer.
Name-based recovery still grants anyone using that name the same access.

A player chooses one option even when the Pack accepts several alternatives.
Only Submit sends a choice. A tentative tap should never turn into an answer
at timeout. This differs from the saved text drafts in
[ADR 0006](0006-final-drafts-and-disclosure.md). The first valid submission
under the engine lock wins across tabs. Reconnecting restores the current
submission status and never resends the choice. Final submissions use the
same step, version and review order as text.

The Pack supplies a deterministic verdict for each option. The engine
applies the full price or stake once, without a host verdict or multiplier.
Allowing a second, manual verdict would create two ways to settle the same
choice. Spoken and written answers still need host judgment.

A regular attempt belongs to one winning Buzz or Host Pick. Its UUID binds
both the submission and the timer callbacks so a delayed expiry cannot
penalize a subsequent player. A submission ends the attempt and scores
it in the same transition. The submitting phone sees its result during
the reveal, including on reconnect. Both desktop windows show the verdict.
If a wrong choice leaves other players eligible, the Shared Display shows the
rejected option for two seconds with the media and countdown stopped.
Only then does the engine open the next Buzz Window and start measuring
Reaction Time. Skip Answer can dismiss a pending attempt before submission.

During final collection both windows show readiness. Final Review reveals
only the current player's choice. The game settles it in the reveal
transition so scores cannot disclose results during collection. The host
advances to the next player as usual.
