# Final drafts live in the engine and follow the player's identity

A final can close while a phone is offline. The engine needs one authoritative
answer for each player at that instant. It keeps the most recent accepted draft
in memory, including an explicit clear. A phone sends the full text on Submit
so the last edit need not wait for a draft acknowledgement. The engine locks
that answer immediately. On expiry or early close it locks remaining drafts in
the same transition that freezes review order.

Every edit must advance the current player's version by exactly one. A fresh
step UUID invalidates commands and ticks across turns, pauses, review steps
and round changes. Concurrent tabs and expiry compete under the engine lock.
A stale edit cannot unlock an answer. The phone shows save status and restores
the server draft on reconnect. Unsent edits can be lost. Replaying them would
risk replacing a newer answer from another tab.

[ADR 0005](0005-reactive-phone-websocket.md) allows recovery by name. Anyone
using the same name can see that player's editable draft and act for them.
The local HTTP connection also offers no transport confidentiality. Use a
trusted network. The game does not log or persist private input.

Phone views include only the identified player's editable draft and status.
Both desktop views expose readiness during collection. A name appears first
in Final Review. One second later, only that player's answer appears.
Judgment reveals the original stake alongside the signed score change.
The two can differ when the host uses a Score Multiplier. A missing answer combines reveal
and judgment. The host can see the Pack solution once the question opens.
The Shared Display receives the solution only after the last outcome.
The game discards private submissions on exit, skip or session replacement.
