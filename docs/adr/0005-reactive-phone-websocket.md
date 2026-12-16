# Reactive phones use one WebSocket for state and commands

The phone page uses one native browser WebSocket at `/ws` for identification,
Buzz, Skip, question selection, command results, and full phone-view snapshots.
HTTP still serves the page/assets and the name-based `/join` flow. Existing
HTTP Buzz/Skip endpoints keep their response contracts and share command dispatch
with the socket. Ktor stays on 2.3.12; there is no frontend framework or asset CDN.

HTTP plus SSE would support question selection, but would split commands and
state across two transports. WebSocket gives future phone interactions the same
request/result mechanism. RSocket's multiplexing and resumption are unnecessary
for these small views and would require another browser library and protocol.

The engine authorizes player selection under the same lock as host selection.
Both reject played questions and questions outside the current round; phone
selection additionally requires the Chooser and the current selection turn.
The turn advances only when entering ChoosingQuestion, so score updates do not
invalidate a displayed board. A successful selection follows the normal reveal
and QuestionPlayback transition path for both desktop windows.

The engine supplies atomic state/phase snapshots and an atomic initial-snapshot
subscription. Every accepted event advances a revision. Command results carry
the revision at the decision, and phones ignore older state/status. Only the
dedicated phone view is serialized. The two content exceptions are
[Answer Options](0007-phone-answer-options.md) and a temporary reference
to the unmarked [Point Answer image](0008-phone-point-answers.md).
Image bytes and Pack solutions stay out of snapshots.
Each listener only offers immutable snapshot references to a conflated channel.
View building, JSON serialization, and network writes happen outside the engine
lock, preserving Reaction Time's meaning in ADR 0001.

Each connection retains one pending full snapshot and at most 32 command results.
Snapshots replace older pending snapshots; results are never silently dropped.
Result overflow or a five-second write timeout ends the connection, causing a
fresh-state reconnect. Engine processing never waits for a phone's network writes.
Disconnecting a phone does not remove its player. Subscriptions are removed on
disconnect and synchronously closed when the server stops or the session changes.

Recovery always starts with identification and a fresh full snapshot. Commands
are never queued offline or replayed on reconnect, especially a Buzz with an
uncertain acknowledgement. Monotonically increasing request IDs and a bounded
64-result cache suppress duplicates within a connection; evicted IDs are rejected.
A new connection has a fresh request scope. Ping/pong, command and identification
timeouts, and capped reconnect backoff detect and recover broken connections.
Known removal/session replacement sends a terminal message when possible;
identification validates the old player ID again if the server simply disappears.

Identity remains name-based, without stronger authentication. Multiple tabs may
identify as the same player; engine eligibility remains per player. Phone action
availability is advisory: Buzz is submitted immediately on an identified socket,
even before a newly opened Buzz Window's snapshot arrives. Board selection waits
for a fresh snapshot and carries its selection turn. See [the protocol](../phone-protocol.md)
for exact messages and limits.
