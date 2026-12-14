# Reactive phone client and mobile question selection

Status: implemented on `codex/mobile-question-selection`. The original scope and
decisions below are retained for context. Implemented messages and limits are in
[the phone protocol](../phone-protocol.md); concurrency and transport rationale
are recorded in [ADR 0005](../adr/0005-reactive-phone-websocket.md).

Verification: core, server, desktop, and focused JavaScript suites pass. Tests
include concurrent host/phone selection, stale turns, phone audience privacy,
initial subscription races, slow consumers, duplicate commands, reconnect,
removal/reset, and real WebSocket selection through DesktopSessionController
with the normal reveal delay and both audience views. Two browser players were
also checked against the running app for join, status, rejection, and refresh
recovery. Native desktop-window capture timed out, so the complete visual check
with two physical phones, rotation/backgrounding, and interrupted Wi-Fi remains
a manual release check.

Transport decision: use one WebSocket per joined phone for commands, command results, and live state snapshots. Keep HTTP for serving the page and the existing name-based join flow. Use a small versioned JSON protocol with Ktor's WebSocket support and the browser's native WebSocket API.

## Context and decision rationale

This document records the feature scope and implementation decisions so the conversation is not required for handoff. It must be read with the repository's [AGENTS.md](../../AGENTS.md), domain terms in [CONTEXT.md](../../CONTEXT.md), and [ADR 0001](../adr/0001-reaction-time-measured-at-host.md). Those remain authoritative for engine threading, audience boundaries, tests, and Reaction Time.

Current implementation facts:

- The phone page is inline HTML/JS with Join, Buzz, and Skip, and receives no live game state. `server` uses Ktor CIO 2.3.12 and depends on `core`; no framework migration or Ktor upgrade is planned for this feature.
- `activePlayerId` represents the Chooser. At each round's start the host names the Chooser from the lowest-score players; an accepted answer transfers the role. The Chooser may Buzz like anyone else.
- Host selection uses `QuestionSelected`. Its current handler finds a question anywhere in the Pack without rejecting played questions or enforcing current-round membership. The plan closes those gaps for both host and player selection.
- `DesktopSessionController` replaces the engine, server, and playback when resetting or loading a Pack. A server restart is therefore a normal reconnect case, and the old player identity must not silently join the replacement game.
- `QuestionPlayback` starts reveal/playback from phase transitions, so a player selection can use the existing path. The controller's `showCompleted` reset currently happens only in its host selection method and needs transition-based handling.

WebSocket is chosen because the desired client exchanges both commands and live updates. HTTP plus SSE would support the first feature, but WebSocket gives subsequent phone interactions the same command/result mechanism. RSocket would add protocol and client-library complexity without a demonstrated need for multiplexed request streams or resumption. Full snapshots are small enough to use initially; optimize only if measurement justifies it.

## Proposed defaults and remaining choices

No product decision blocks implementation if these defaults are accepted:

- Keep the existing identity model: joining with an existing name retrieves that player, including after the game starts. Identifying a WebSocket associates it with that player; it does not introduce stronger authentication.
- Allow multiple tabs/connections for one player, matching the existing client behavior. Engine rules apply per player; having a second connection does not grant another Buzz or a second selection. Refreshing the page uses the existing join flow; automatic recovery covers connection loss within the open page.
- Show the board only to the Chooser during selection; other players see the Chooser's name. Selection is immediate on tapping a price, with no confirmation dialog or undo in this release.
- Keep the browser client lightweight, with no frontend framework or additional frontend build pipeline. Serve required assets from the host so playing does not require internet access.

Exact JSON field names, queue limits, heartbeat/reconnect intervals, and file organization are implementation choices. Choose bounded, testable values and document the resulting protocol. These do not need a separate product decision.

## First-release experience

- Joining keeps the existing name-based flow.
- While choosing a question, the Chooser sees the current round's themes and prices. Available prices are large buttons; played questions cannot be selected. Use stacked theme rows suited to a narrow phone screen.
- Tapping a price selects immediately, matching the host board. Disable selection while the command is pending and explain a rejected selection without leaving the player stuck.
- Other players see who is choosing. During a question, preserve the large Buzz and Skip controls and show useful status: paused, answering, skipped, failed, or waiting.
- The host keeps question selection and all judging controls. Either host or Chooser can select; the first valid action wins.
- The page reconnects after a temporary interruption. A removed player or replaced game returns it to joining once the server confirms the old player ID is gone.

Question and answer content, media, phone answer submission, persistent login, RSocket, and changes to Reaction Time measurement are outside this first release.

## 1. Make selection safe in the engine

Files: `core/.../event/Events.kt`, `core/.../engine/GameEngine.kt`, engine tests.

- Keep `QuestionSelected` as the host action and add an explicit player question-selection event carrying the player and question IDs.
- Share the selection handler. Both paths require `ChoosingQuestion`, an unplayed question, and membership in the current round. The player path also requires a known player who is the Chooser.
- Perform validation and mutation together inside `GameEngine.process`; route-side reads cannot authorize an action.
- Bind phone selections to the question-selection turn shown to the phone. Reject a delayed request from an earlier turn even if the same player is Chooser again. Use a turn identifier rather than the revision of every timer update.
- Both paths enter the existing reveal/playback flow and reset identical per-question bookkeeping.

Acceptance: host and phone selections work; wrong player, wrong phase, played question, another round, stale turn, and duplicate requests cannot change state. Concurrent host/phone selection produces one accepted question.

## 2. Define the phone view and publish consistent snapshots

Files: new view builder and update publisher in `server`; a small snapshot/subscription API in `core` if needed.

- Define an immutable phone view derived from engine state and phase: revision, round, Chooser, player identity/score/role, status, action availability, and the Chooser's board with selection-turn identifier.
- Keep phone presentation rules in this builder, with shared domain eligibility helpers where useful. `server` must remain independent of `composeApp`.
- Serialize only the phone view, never `GameState` or Pack question objects. Board data contains IDs, theme names, prices, and played status.
- Obtain state and phase consistently. Coordinate initial snapshot and subscription so a transition cannot disappear between them; ignore older revisions on the client.
- Engine listeners only enqueue immutable transition references or perform an equivalent cheap handoff. Build views, serialize JSON, and write to the network outside the engine lock.
- Bound pending updates per connection. A slow phone receives the latest full snapshot instead of accumulating timer updates or delaying a Buzz.

Acceptance: view tests cover phases, Chooser changes, player eligibility, pause, and absence of question/answer content. Subscription tests cover initial-update races, ordering, and slow consumers.

## 3. Define the WebSocket protocol and connection lifecycle

Files: `server/.../GameServer.kt`, new WebSocket route and protocol types, server dependencies and version catalog.

- Add `/ws`. The first client message identifies the player returned by `/join` and the protocol version. Validate the player against the current engine and bind that identity to the connection; commands do not choose their own player ID.
- Define client messages: identify, Buzz, Skip, and Select Question. Each command carries a request ID; Select Question also carries question ID and selection-turn identifier.
- Define server messages: ready, state snapshot, command result, and session ended. Results correlate to request IDs and distinguish accepted, Late Buzz recorded, and rejection reasons such as wrong phase, forbidden selection, or stale turn. Include the relevant state revision so delayed results cannot overwrite newer UI state.
- Use proper JSON serialization, explicit protocol versioning, message-size limits, and structured errors. Reject malformed or unsupported messages without changing game state.
- Dispatch commands through `GameEngine.process`. Share dispatch/result mapping with existing Buzz/Skip HTTP routes, retaining their current response contracts for compatibility. The updated phone uses WebSocket commands without automatic HTTP fallback.
- Send a full snapshot after identification and subsequent updates. Reconnect starts a fresh subscription with the latest snapshot; historical event replay is unnecessary.
- Use ping/pong and timeouts to detect dead connections. The phone reconnects with capped exponential backoff and jitter, re-identifies, and waits for a fresh snapshot before allowing selection.
- Never queue offline commands or replay pending commands on reconnect, especially a Buzz. A lost acknowledgement means the outcome is uncertain; reconcile against the new snapshot. Ignore repeated request IDs within a connection using bounded bookkeeping; if an old ID cannot be safely resolved, reject it rather than execute it again. A new connection starts a fresh request scope.
- Keep command results separate from replaceable snapshots. Bound both queues; if a connection cannot keep up with required results, close it and resynchronize on reconnect rather than silently dropping acknowledgements or blocking engine processing.
- On reconnect, report a departed player explicitly. Use a terminal session-ended message when possible for removal, reset, and Pack replacement; validation on the new connection handles cases where the old connection simply drops. Temporary network failure alone does not mean the player has been removed.
- Remove listeners and stop publisher jobs/connections on server shutdown or session replacement. Connection loss never removes the player from the game.

Acceptance: WebSocket tests cover identification, all three commands, correlated results, Late Buzzes, malformed messages, duplicate IDs, selection rejection, departed players, initial snapshots, reconnect, slow connections, and cleanup. Existing HTTP route tests continue to pass.

## 4. Make the phone page react to snapshots

Files: `server/.../routes/PageRoute.kt`; extract HTML/CSS/JS into server resources if this makes the page easier to maintain.

- Open and identify the WebSocket after joining. Render the Chooser board, waiting state, question controls, and status from the latest snapshot.
- Render Pack/player text as text, with accessible buttons, visible focus, and comfortable touch targets.
- Preserve the board DOM when unrelated state changes so a timer update cannot interrupt a tap or move keyboard focus.
- Track pending commands by request ID independently of snapshots. Prevent repeated selection, handle stale results, and recover after errors or acknowledgement timeout. An unresolved command must never leave controls permanently disabled.
- Preserve wake-lock handling and immediate Buzz submission over an open, identified connection. Live updates are advisory; the engine still decides acceptance. Preserve Late Buzzes while another player answers, and do not make a newly opened Buzz Window depend on the phone receiving an enable update first. Reaction Time is still measured when the engine processes the Buzz, not when a socket frame arrives or the phone sends it.
- Show connection loss and recovery. Controls cannot send while disconnected; do not retain actions for later delivery. Reconnect to a full snapshot; return to joining only after confirmed player removal or session replacement.

Acceptance: exercise the page with two players and host selection, including rapid taps, long theme names, phone rotation, background/foreground, and interrupted Wi-Fi.

## 5. Integrate and verify

Files: `composeApp/.../session/DesktopSessionController.kt`, relevant desktop tests, README, ADR.

- Move the host-only `showCompleted` reset into transition handling so mobile selection gets the same board cleanup. Keep playback and UI work queued to the EDT.
- Verify mobile selection triggers the existing reveal delay, timers, media, and Shared Display behavior through the normal transition path.
- Verify that accepting an answer transfers the Chooser role, rejecting an answer preserves it, and each new round still starts with host choice of Chooser.
- Run `./gradlew.bat :core:test :server:test :composeApp:desktopTest --console=plain`.
- Add focused browser checks for message-to-UI behavior: snapshot/result ordering, pending commands, reconnect without replay, and transition between selection and Buzz controls.
- Manually run a small Pack using two phones and both desktop windows; include host/phone selection races, removal, reset, and Pack replacement.
- Update the phone flow in README and record the implemented transport/concurrency decision in an ADR: WebSocket with a small JSON protocol, full-snapshot recovery, no command replay, bounded queues, and delivery outside the engine lock. Explain the tradeoff against HTTP plus SSE and RSocket.

Suggested delivery order: engine rules, phone views and publisher, WebSocket protocol, reactive page, desktop integration and end-to-end verification. Keep each step reviewable; the feature is complete only when a Chooser can select on a phone and every audience follows the same game transition, with Buzz and Skip working over the same connection.
