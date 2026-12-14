package com.sick.engine

import com.sick.event.GameEvent
import com.sick.model.GameState
import com.sick.state.GamePhase

/** State and phase read under the same engine lock. */
data class EngineSnapshot(val state: GameState, val phase: GamePhase)

data class EngineResult(val result: arrow.core.Either<GameError, GameState>, val snapshot: EngineSnapshot)

/** What one successful [GameEngine.process] call did: the [event] it applied and the state and phase on both sides. */
data class EngineTransition(
    val event: GameEvent,
    val previousState: GameState,
    val state: GameState,
    val previousPhase: GamePhase,
    val phase: GamePhase,
)
