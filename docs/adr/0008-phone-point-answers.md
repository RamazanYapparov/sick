# Phones can fetch the unmarked image for a Point Answer

A player needs the first question image to mark a spot. This narrows
[ADR 0005](0005-reactive-phone-websocket.md) for that image alone.
An identified socket gets one random reference while its player can
answer. Access follows the regular attempt or the finalist and question
through pause. The route checks current eligibility before loading and
before responding. The server discards all grants on session replacement.

Anyone with the live link can read the image. Name-based identification
lets another tab recover the same player's access and submit first.
Local HTTP offers no confidentiality. Use a trusted network.

The desktop loads one unmarked bitmap per question from the Pack file or
its HTTP(S) URL, using the [Skia and ImageIO path](0004-avif-decoded-by-imageio-reader.md).
Both windows use that bitmap. Re-encoding its pixels as PNG preserves
orientation even when a phone would interpret metadata differently. It
also supports phones without AVIF decoding. The source limits are 24 MiB
and 32 million pixels. The server receives a bounded PNG and knows
nothing about Compose. File reads, network access, decoding and scaling
run outside the engine lock. See the [protocol](../phone-protocol.md)
for delivery limits and invalidation.

A marker is tentative until Submit, like an [Answer Option](0007-phone-answer-options.md).
It stays on the phone through pause and rotation. Reconnecting recovers
only submission status. A regular submission stops the answer clock under
the same attempt rules that reject stale timeouts. The player can also
answer aloud. In a final, a failed load offers retry while the shared
clock continues. A missing submission loses the stake on reveal. Points
follow the [final disclosure order](0006-final-drafts-and-disclosure.md).

The host judges each submitted point. A positive radius allows a suggestion.
Scale horizontal and vertical differences by the displayed bitmap's width
and height, and the radius by the shorter side. Include the boundary.
Editor aspect metadata can differ from the displayed image. A missing
or zero radius gives the host no useful tolerance for a finger tap, so
the game makes no suggestion.
