package com.sick.engine

import com.sick.event.*
import com.sick.model.*
import com.sick.service.ScoreMultiplier
import com.sick.state.GamePhase
import com.sick.test.minimalPackage
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.test.*

class SpecialQuestionsTest {
    private val spoken = Answer.Simple(listOf("yes"), emptyList())
    private val options = Answer.Select(listOf(Answer.Select.Option("A", "no", false), Answer.Select.Option("B", "yes", true)))
    private val GameEngine.d get() = checkNotNull(state.directQuestion)
    private val GameEngine.s get() = checkNotNull(state.secretQuestion)
    private val GameEngine.g get() = checkNotNull(state.groupQuestion)
    private fun GameEngine.ok(event: GameEvent) { assertTrue(process(event).isRight(), "${event::class.simpleName} in $phase") }
    private fun GameEngine.no(event: GameEvent) { assertTrue(process(event).isLeft(), "${event::class.simpleName} in $phase") }
    private fun GameEngine.directOpen() { repeat(3) { ok(DirectTick(d.step, d.seconds)) } }
    private fun GameEngine.groupTick(n: Int = g.seconds) { repeat(n) { ok(FinalTick(g.step, g.seconds)) } }
    private fun GameEngine.groupOpen() { groupTick(3) }
    private fun GameEngine.review(correct: Boolean = false, multiplier: ScoreMultiplier = ScoreMultiplier.FULL) {
        groupTick(1)
        if (g.stage == ReviewStage.Answer) ok(JudgeFinalAnswer(g.step, correct, multiplier))
        assertEquals(ReviewStage.Outcome, g.stage)
        ok(AdvanceReview(g.step))
    }

    private fun room(
        type: Question.Type, vararg scores: Int, answer: Answer = spoken, extra: Boolean = true,
        final: Boolean = false, secondType: Question.Type? = null, settings: GameSettings? = null,
    ): GameEngine {
        val base = minimalPackage(questionsPerTheme = if (extra) 2 else 1)
        val round = base.rounds.single()
        val original = round.themes.single().questions
        val special = Question(id = original.first().id, price = 300, type = type, contents = original.first().contents, answer = answer)
        val following = original.drop(1).map { q ->
            if (secondType == null) q else Question(id = q.id, price = q.price, type = secondType, contents = q.contents, answer = q.answer)
        }
        val regular = round.copy(themes = listOf(round.themes.single().copy(questions = listOf(special) + following)))
        val rounds = if (final) listOf(regular, round.copy(type = RoundType.Final)) else listOf(regular)
        return GameEngine(base.copy(rounds = rounds), chooseTheme = { it.last() }).apply {
            scores.forEachIndexed { i, score -> ok(PlayerJoined("P$i")); ok(AdjustPlayerScore(state.players.last().id, score)) }
            if (settings != null) ok(ConfigureGame(settings))
            ok(StartGame)
            ok(SelectActivePlayer(state.players.first().id))
            ok(QuestionSelected(special.id))
        }
    }

    @Test fun `secret recipient price announcement and solo attempt each use their own clock`() {
        val settings = GameSettings(mapOf(
            GameTimerSetting.SECRET_RECIPIENT to 2, GameTimerSetting.SECRET_PRICE to 1,
            GameTimerSetting.ANNOUNCEMENT to 4, GameTimerSetting.SOLO_ANSWER to 5,
        ))
        with(room(Question.Type.Secret(null, true, null), 0, 0, 0, settings = settings)) {
            assertEquals(2, s.seconds)
            repeat(2) { ok(SecretTick(s.step, s.seconds)) }
            assertEquals(state.players.last().id, s.recipientId)
            assertEquals(1, state.timerRemaining)
            ok(SecretTick(s.step, 1))
            assertEquals(s.minimum, d.correctAward)
            assertEquals(4, d.seconds)
            repeat(4) { ok(DirectTick(d.step, d.seconds)) }
            assertEquals(GamePhase.DirectAnswering, phase)
            assertEquals(5, state.answerTimerRemaining)
            assertEquals(s.recipientId, state.answeringPlayerId)
        }
    }

    @Test fun `zero announcement takes no risk and automatic secret straight to the media hold`() {
        val settings = GameSettings(mapOf(GameTimerSetting.ANNOUNCEMENT to 0, GameTimerSetting.SOLO_ANSWER to 2))
        val fixed = Question.Type.Secret(null, true, Question.Type.Secret.PricingRule(100, 100, 0))
        for (type in listOf(Question.Type.NoRisk, fixed)) with(room(type, 0, settings = settings)) {
            assertEquals(GamePhase.DirectAnswering, phase)
            assertEquals(2, state.answerTimerRemaining)
            val id = checkNotNull(state.answerAttempt).id
            no(AnswerTimerTick(id))
            ok(DirectQuestionRevealed(d.step))
            ok(AnswerTimerTick(id))
            assertEquals(1, state.answerTimerRemaining)
            ok(AnswerTimerExpired(id))
            assertEquals(if (type == fixed) -100 else 0, state.players.single().score)
        }
    }

    @Test fun `group clocks advance independently and final theme controls cannot act on the group step`() {
        val settings = GameSettings(mapOf(
            GameTimerSetting.GROUP_STAKE to 1, GameTimerSetting.ANNOUNCEMENT to 2,
            GameTimerSetting.GROUP_ANSWER to 3, GameTimerSetting.INTRODUCTION to 4,
        ), playAllThemes = true)
        with(room(Question.Type.StakeAll, 50, settings = settings)) {
            val id = state.players.single().id
            no(SelectFinalTheme(g.step, id, 0))
            no(HostSelectFinalTheme(g.step, 0))
            no(SkipFinalQuestion(g.step))
            ok(FinalTick(g.step, 1))
            assertEquals(1, g.stakes[id])
            assertEquals(GamePhase.RevealingGroupQuestion, phase)
            assertEquals(2, g.seconds)
            groupTick()
            assertEquals(GamePhase.GroupAnswering, phase)
            assertEquals(3, g.seconds)
            ok(WriteFinalAnswer(g.step, id, 1, "draft", false))
            groupTick()
            assertEquals(ReviewStage.Name, g.stage)
            assertEquals(4, g.seconds)
            groupTick()
            assertEquals(ReviewStage.Answer, g.stage)
            ok(JudgeFinalAnswer(g.step, true))
            assertEquals(51, state.players.single().score)
        }
    }

    @Test fun `zero group delays settle only the current option or missing answer without a tick`() {
        val settings = GameSettings(mapOf(
            GameTimerSetting.ANNOUNCEMENT to 0, GameTimerSetting.INTRODUCTION to 0, GameTimerSetting.GROUP_ANSWER to 8,
        ))
        with(room(Question.Type.StakeAll, 100, 200, answer = options, settings = settings)) {
            val first = state.players.first().id
            ok(ConfirmStake(g.step, first, 50))
            ok(CloseBetting(g.step))
            assertEquals(GamePhase.GroupAnswering, phase)
            assertEquals(8, g.seconds)
            ok(SubmitFinalOption(g.step, first, 1, checkNotNull(state.currentQuestion).id, 1))
            val close = CloseAnswers(g.step)
            ok(close)
            no(close)
            assertEquals(ReviewStage.Outcome, g.stage)
            assertEquals(listOf(150, 200), state.players.map { it.score })
            val advance = AdvanceReview(g.step)
            ok(advance)
            no(advance)
            assertEquals(ReviewStage.Outcome, g.stage)
            assertEquals(listOf(150, 199), state.players.map { it.score })
            ok(AdvanceReview(g.step))
            assertEquals(GamePhase.ShowingGroupAnswer, phase)
        }
    }

    @Test fun `instant introductions still require judgment for drafts and preserve race verdicts`() {
        val settings = GameSettings(mapOf(GameTimerSetting.ANNOUNCEMENT to 0, GameTimerSetting.INTRODUCTION to 0))
        with(room(Question.Type.ForAll(), 0, settings = settings)) {
            ok(WriteFinalAnswer(g.step, state.players.single().id, 1, "yes", true))
            assertEquals(ReviewStage.Answer, g.stage)
            ok(JudgeFinalAnswer(g.step, true))
            assertEquals(300, state.players.single().score)
        }
        with(room(Question.Type.ForAll(true), 0, 0, settings = settings)) {
            val winner = state.players.last().id
            ok(WriteFinalAnswer(g.step, winner, 1, "yes", true))
            val verdict = JudgeFinalAnswer(g.step, true, ScoreMultiplier.DOUBLE)
            ok(verdict)
            no(verdict)
            assertEquals(ReviewStage.Outcome, g.stage)
            assertEquals(600, state.players.last().score)
            assertEquals(winner, state.activePlayerId)
        }
    }

    @Test fun `no risk gives one direct attempt at twice price with every host multiplier`() {
        for ((multiplier, delta) in listOf(ScoreMultiplier.HALF to 300, ScoreMultiplier.FULL to 600, ScoreMultiplier.DOUBLE to 1200)) {
            with(room(Question.Type.NoRisk, -20)) {
                assertNull(state.auction)
                assertEquals(300, state.currentQuestion?.price)
                assertEquals(GamePhase.RevealingDirectQuestion, phase)
                no(PlayerBuzzed(state.players.first().id)); no(PlayerSkipped(state.players.first().id)); no(HostSkippedAnswer)
                directOpen()
                no(HostAccepted()); no(HostRejected); no(QuestionRevealed)
                ok(DirectVerdict(d.step, true, multiplier))
                assertEquals(-20 + delta, state.players.single().score)
                assertEquals(1, state.players.single().stats.correct)
                assertNull(state.players.single().stats.averageReactionMillis)
                no(DirectVerdict(d.step, true))
                no(AnswerShown)
                val continuation = DirectContinue(d.step)
                ok(continuation)
                no(continuation)
                assertEquals(GamePhase.ChoosingQuestion, phase)
                assertNull(state.directQuestion)
            }
        }
    }

    @Test fun `ordinary answer callback cannot dismiss a newer direct result and old continue cannot dismiss the next one`() = with(
        room(Question.Type.Simple, 0, secondType = Question.Type.NoRisk),
    ) {
        ok(QuestionRevealed)
        ok(PlayerBuzzed(state.players.single().id))
        ok(HostAccepted())
        val ordinaryCallback = AnswerShown
        ok(ordinaryCallback)
        ok(QuestionSelected(state.currentRound!!.themes.single().questions.last().id))
        directOpen()
        ok(DirectVerdict(d.step, true))
        no(ordinaryCallback)
        val continuation = DirectContinue(d.step)
        ok(continuation)
        no(continuation)
        assertEquals(GamePhase.RoundEnd, phase)
    }

    @Test fun `a prior direct continue cannot consume another result in the same round`() = with(
        room(Question.Type.NoRisk, 0, secondType = Question.Type.NoRisk),
    ) {
        directOpen(); ok(DirectVerdict(d.step, true))
        val old = DirectContinue(d.step)
        ok(old)
        ok(QuestionSelected(state.currentRound!!.themes.single().questions.last().id))
        directOpen(); ok(DirectVerdict(d.step, false))
        no(old)
        assertEquals(GamePhase.ShowingDirectResult, phase)
        ok(DirectContinue(d.step))
        assertEquals(GamePhase.RoundEnd, phase)
    }

    @Test fun `no risk option and expiry record exactly one answer without a loss or buzz`() {
        for (choice in listOf(0, 1, null)) with(room(Question.Type.NoRisk, -10, answer = options)) {
            directOpen()
            val p = state.players.single().id
            val attempt = checkNotNull(state.answerAttempt)
            if (choice == null) {
                ok(DirectQuestionRevealed(d.step))
                ok(AnswerTimerExpired(attempt.id))
            } else ok(SubmitOption(p, checkNotNull(state.currentQuestion).id, attempt.id, choice))
            assertEquals(if (choice == 1) 590 else -10, state.players.single().score)
            assertEquals(if (choice == 1) 1 else 0, state.players.single().stats.correct)
            assertEquals(if (choice == 1) 0 else 1, state.players.single().stats.wrong)
            assertEquals(GamePhase.ShowingDirectResult, phase)
            no(AnswerTimerExpired(attempt.id))
        }
    }

    @Test fun `pause invalidates direct reveal judgments and attempt callbacks without restarting terms`() = with(room(Question.Type.NoRisk, 0)) {
        val announcement = d.step
        ok(PauseTimer); no(DirectTick(announcement, 3)); ok(ResumeTimer); no(DirectTick(announcement, 3))
        directOpen()
        val step = d.step
        val attempt = checkNotNull(state.answerAttempt).id
        ok(DirectQuestionRevealed(step))
        ok(PauseTimer); no(DirectVerdict(step, true)); ok(ResumeTimer)
        no(DirectVerdict(step, true)); no(AnswerTimerExpired(attempt)); no(AnswerTimerTick(attempt)); no(DirectQuestionRevealed(step))
        assertEquals(600, d.correctAward)
        ok(AnswerTimerExpired(checkNotNull(state.answerAttempt).id))
        assertEquals(1, state.players.single().stats.wrong)
    }

    @Test fun `point submission ends direct clock and waits for step scoped verdict`() {
        val image = Content.Media(Content.Type.Image, Content.Media.Source.Local(Path.of("point.png")))
        with(room(Question.Type.NoRisk, 0, answer = Answer.Point(image, .5, .5, 1.0, .1))) {
            directOpen()
            val attempt = checkNotNull(state.answerAttempt)
            ok(SubmitPoint(attempt.playerId, checkNotNull(state.currentQuestion).id, attempt.id, ImagePoint(.2, .3)))
            no(AnswerTimerExpired(attempt.id))
            val beforePause = d.step
            ok(PauseTimer)
            no(DirectQuestionRevealed(beforePause))
            no(AnswerTimerTick(attempt.id))
            ok(ResumeTimer)
            assertEquals(ImagePoint(.2, .3), state.answerAttempt?.point)
            no(AnswerTimerExpired(checkNotNull(state.answerAttempt).id))
            ok(DirectVerdict(d.step, false))
            ok(PauseTimer)
            ok(ResumeTimer)
            assertEquals(ImagePoint(.2, .3), state.answerAttempt?.point)
            assertEquals(0, state.players.single().score)
            assertEquals(1, state.players.single().stats.wrong)
        }
    }

    @Test fun `skip announcement consumes just the selected last cell and rejects stale session callbacks`() = with(room(Question.Type.NoRisk, 0, extra = false)) {
        val tick = DirectTick(d.step, d.seconds)
        ok(SkipQuestion)
        assertEquals(GamePhase.RoundEnd, phase)
        assertNull(state.directQuestion)
        assertEquals(0, state.players.single().stats.wrong)
        no(tick)
        val replacement = room(Question.Type.NoRisk, 0)
        replacement.no(tick)
    }

    @Test fun `secret variants retain metadata until assignment and transfer chooser even when skipped`() {
        for (variant in SecretVariant.entries) with(room(Question.Type.Secret("Secret theme", true, Question.Type.Secret.PricingRule(150, 450, 100), variant), 0, 0, 0)) {
            assertEquals(GamePhase.SecretAssignment, phase)
            assertEquals(variant, s.variant)
            assertEquals("Secret theme", s.theme)
            val chooser = state.players.first().id
            val recipient = state.players.last().id
            assertFalse(chooser in s.candidates)
            no(AssignSecret(s.step, chooser, chooser))
            val step = s.step
            ok(AssignSecret(step, chooser, recipient))
            no(AssignSecret(step, chooser, state.players[1].id))
            assertEquals(recipient, state.activePlayerId)
            assertEquals(GamePhase.SecretPrice, phase)
            no(ChooseSecretPrice(s.step, recipient, 200))
            no(ChooseSecretPrice(s.step, chooser, 250))
            ok(SkipQuestion)
            assertEquals(recipient, state.activePlayerId)
            assertNull(state.secretQuestion)
            assertNull(previousState.secretQuestion)
        }
    }

    @Test fun `secret self assignment solo exception and fixed award have no answer attempt or stats`() {
        with(room(Question.Type.Secret(null, true, Question.Type.Secret.PricingRule(250, 250, 0), SecretVariant.NoQuestion), -10)) {
            assertEquals(GamePhase.ShowingSecretAward, phase)
            assertTrue(s.soloException)
            assertEquals("Theme 1", s.theme)
            assertEquals(240, state.players.single().score)
            assertNull(state.answerAttempt); assertNull(state.directQuestion)
            assertEquals(0, state.players.single().stats.correct)
            no(ChooseSecretPrice(s.step, state.players.single().id, 250))
            no(SkipQuestion)
            no(AnswerShown)
            val continuation = SecretContinue(s.step)
            ok(continuation)
            no(continuation)
            assertEquals(240, state.players.single().score)
        }
        with(room(Question.Type.Secret(" ", false, Question.Type.Secret.PricingRule(100, 300, 0), SecretVariant.Ordinary), 0, 0)) {
            val chooser = state.activePlayerId!!
            assertTrue(chooser in s.candidates)
            ok(AssignSecret(s.step, chooser, chooser))
            assertEquals("Theme 1", s.theme)
            ok(ChooseSecretPrice(s.step, chooser, 300))
            assertEquals(300, d.loss)
        }
    }

    @Test fun `secret default prices include already played cells and do not cap by score`() = with(room(Question.Type.Secret(null, true, null), -100, -50)) {
        assertEquals(GamePhase.SecretPrice, phase)
        assertEquals(200, s.minimum); assertEquals(300, s.maximum)
        val recipient = state.players.last().id
        ok(AdjustPlayerScore(recipient, -1000))
        val confirmation = ChooseSecretPrice(s.step, recipient, 300)
        ok(confirmation); no(confirmation)
        directOpen(); ok(DirectVerdict(d.step, false))
        assertEquals(-1350, state.players.last().score)
        assertEquals(recipient, state.activePlayerId)
    }

    @Test fun `secret timeout and phone confirmation compete once under frozen price step`() = with(room(Question.Type.Secret(null, false, Question.Type.Secret.PricingRule(150, 450, 100)), 0, 0)) {
        repeat(30) { ok(SecretTick(s.step, s.seconds)) }
        assertEquals(state.players.last().id, s.recipientId)
        val old = s.step
        ok(PauseTimer); no(ChooseSecretPrice(old, s.recipientId!!, 250)); ok(ResumeTimer)
        val confirmation = ChooseSecretPrice(s.step, s.recipientId!!, 250)
        val expiry = SecretTick(s.step, 1)
        ok(confirmation); no(confirmation); no(expiry)
        assertEquals(250, d.correctAward)
    }

    @Test fun `ordinary collection recovers latest draft locks clear and reviews by live scores`() = with(room(Question.Type.ForAll(), 0, -10, 0)) {
        groupOpen()
        val ids = state.players.map { it.id }
        val step = g.step
        ok(WriteFinalAnswer(step, ids[0], 1, "old", false))
        assertEquals("old", g.answers[ids[0]]?.text)
        no(WriteFinalAnswer(step, ids[0], 1, "stale", false))
        ok(WriteFinalAnswer(step, ids[0], 2, "latest", false))
        ok(WriteFinalAnswer(step, ids[1], 1, "clear me", false))
        ok(WriteFinalAnswer(step, ids[1], 2, "", false))
        ok(AdjustPlayerScore(ids[2], -20))
        ok(CloseAnswers(step))
        assertEquals(listOf(ids[2], ids[1], ids[0]), g.reviewOrder)
        assertEquals("latest", g.answers[ids[0]]?.text)
        assertEquals("", g.answers[ids[1]]?.text)
        no(WriteFinalAnswer(step, ids[0], 3, "late", true))
        no(SkipQuestion)
        review(); review(); review(true, ScoreMultiplier.HALF)
        assertEquals(listOf(150, -310, -320), state.players.map { it.score })
        assertEquals(GamePhase.ShowingGroupAnswer, phase)
        assertTrue(g.answers.isEmpty())
        ok(EndFinal(g.step))
        assertEquals(GamePhase.ChoosingQuestion, phase)
        assertNull(state.finalRound); assertNull(state.groupQuestion); assertNull(previousState.groupQuestion)
        assertTrue(state.players.all { it.stats.averageReactionMillis == null })
    }

    @Test fun `private points require explicit submit and stale tabs cannot replace the accepted marker`() {
        val image = Content.Media(Content.Type.Image, Content.Media.Source.Local(Path.of("point.png")))
        with(room(Question.Type.ForAll(), 0, 0, answer = Answer.Point(image, .5, .5, 1.0, .1))) {
            groupOpen()
            val ids = state.players.map { it.id }
            val step = g.step
            val point = ImagePoint(.2, .3)
            val question = state.currentQuestion!!.id
            no(SubmitFinalPoint(step, ids[0], 1, question, ImagePoint(1.1, .3)))
            no(SubmitFinalPoint(step, ids[0], 1, java.util.UUID.randomUUID(), point))
            ok(SubmitFinalPoint(step, ids[0], 1, question, point))
            no(SubmitFinalPoint(step, ids[0], 2, question, ImagePoint(.5, .5)))
            assertEquals(listOf(0, 0), state.players.map { it.score })
            ok(CloseAnswers(step))
            groupTick(1)
            assertEquals(point, g.answers[g.reviewing]?.point)
            ok(AdjustPlayerScore(ids[1], -1000))
            assertEquals(ids, g.reviewOrder)
            ok(JudgeFinalAnswer(g.step, true, ScoreMultiplier.DOUBLE))
            no(JudgeFinalAnswer(step, true))
            ok(AdvanceReview(g.step))
            review()
            assertEquals(listOf(600, -1300), state.players.map { it.score })
        }
    }

    @Test fun `secret price expiry selects minimum once and skips before assignment keep chooser`() {
        val type = Question.Type.Secret(null, true, Question.Type.Secret.PricingRule(150, 450, 100), SecretVariant.NoQuestion)
        with(room(type, 0, 0, 0)) {
            val chooser = state.activePlayerId
            ok(SkipQuestion)
            assertEquals(chooser, state.activePlayerId)
            assertEquals(listOf(0, 0, 0), state.players.map { it.score })
        }
        with(room(type, 0, -10)) {
            val recipient = s.recipientId!!
            val old = s.step
            repeat(30) { ok(SecretTick(s.step, s.seconds)) }
            assertEquals(GamePhase.ShowingSecretAward, phase)
            assertEquals(140, state.players.last().score)
            no(ChooseSecretPrice(old, recipient, 250))
            no(SecretTick(old, 1))
            assertEquals(0, state.players.last().stats.correct + state.players.last().stats.wrong)
        }
    }

    @Test fun `ordinary options settle only at reveal and unsubmitted options count as missing`() = with(room(Question.Type.ForAll(), 0, 0, answer = options)) {
        groupOpen()
        val ids = state.players.map { it.id }
        ok(SubmitFinalOption(g.step, ids[0], 1, state.currentQuestion!!.id, 1))
        assertEquals(listOf(0, 0), state.players.map { it.score })
        ok(CloseAnswers(g.step))
        review(); review()
        assertEquals(listOf(300, -300), state.players.map { it.score })
    }

    @Test fun `race preserves explicit acceptance order and never scores later correct submissions`() = with(room(Question.Type.ForAll(true), 0, 0, 0)) {
        groupOpen()
        val ids = state.players.map { it.id }
        ok(WriteFinalAnswer(g.step, ids[0], 1, "wrong", true))
        ok(WriteFinalAnswer(g.step, ids[1], 1, "right", true))
        val old = g.step
        ok(JudgeFinalAnswer(old, false))
        no(JudgeFinalAnswer(old, true))
        assertEquals(listOf(0, 0, 0), state.players.map { it.score })
        ok(WriteFinalAnswer(g.step, ids[2], 1, "also right", true))
        assertEquals(ids, g.reviewOrder)
        review() // stored A verdict
        groupTick(1)
        ok(JudgeFinalAnswer(g.step, true))
        ok(AdvanceReview(g.step))
        assertEquals(GamePhase.ShowingGroupAnswer, phase)
        assertEquals(listOf(-300, 300, 0), state.players.map { it.score })
        assertEquals(ids[1], state.activePlayerId)
        assertEquals(0, state.players[2].stats.correct + state.players[2].stats.wrong)
    }

    @Test fun `race closes at first confirmed correct and ignores drafts non submitters and provisional misses on skip`() {
        with(room(Question.Type.ForAll(true), 0, 0, 0)) {
            groupOpen()
            val ids = state.players.map { it.id }
            no(WriteFinalAnswer(g.step, ids[0], 1, " ", true))
            ok(WriteFinalAnswer(g.step, ids[2], 1, "draft only", false))
            ok(WriteFinalAnswer(g.step, ids[0], 1, "wrong", true))
            ok(JudgeFinalAnswer(g.step, false))
            ok(SkipQuestion)
            assertEquals(listOf(0, 0, 0), state.players.map { it.score })
            assertTrue(state.players.all { it.stats.wrong == 0 })
            assertNull(previousState.groupQuestion)
        }
        with(room(Question.Type.ForAll(true), 0, 0, 0)) {
            groupOpen()
            val winner = state.players[1].id
            ok(WriteFinalAnswer(g.step, winner, 1, "yes", true))
            ok(JudgeFinalAnswer(g.step, true))
            assertEquals(GamePhase.GroupReview, phase)
            assertEquals(listOf(winner), g.reviewOrder)
            assertEquals(listOf(0, 0, 0), state.players.map { it.score })
            no(SkipQuestion)
            review()
            assertEquals(listOf(0, 300, 0), state.players.map { it.score })
        }
    }

    @Test fun `race without winner scores submitted misses only and keeps original chooser`() = with(room(Question.Type.ForAll(true), 0, 0, 0)) {
        groupOpen()
        val chooser = state.activePlayerId
        ok(WriteFinalAnswer(g.step, state.players[1].id, 1, "wrong", true))
        ok(CloseAnswers(g.step))
        review(false)
        assertEquals(listOf(0, -300, 0), state.players.map { it.score })
        assertEquals(chooser, state.activePlayerId)
        assertEquals(listOf(0, 1, 0), state.players.map { it.stats.wrong })
    }

    @Test fun `race options automatically close at first correct without exposing provisional scoring`() = with(room(Question.Type.ForAll(true), 0, 0, 0, answer = options)) {
        groupOpen()
        val ids = state.players.map { it.id }
        ok(SubmitFinalOption(g.step, ids[0], 1, state.currentQuestion!!.id, 0))
        assertEquals(0, state.players[0].score)
        ok(SubmitFinalOption(g.step, ids[1], 1, state.currentQuestion!!.id, 1))
        no(SubmitFinalOption(g.step, ids[2], 1, state.currentQuestion!!.id, 1))
        review(); review()
        assertEquals(listOf(-300, 300, 0), state.players.map { it.score })
    }

    @Test fun `stake all freezes limits requires explicit confirmation and rounds odd winnings up`() = with(room(Question.Type.StakeAll, 501, -10)) {
        val ids = state.players.map { it.id }
        assertEquals(GamePhase.GroupBetting, phase)
        assertEquals(mapOf(ids[1] to 1), g.stakes)
        val step = g.step
        no(ConfirmStake(step, ids[0], 0)); no(ConfirmStake(step, ids[0], 502))
        ok(AdjustPlayerScore(ids[0], -500))
        assertEquals(501, g.limits[ids[0]])
        ok(ConfirmStake(step, ids[0], 501)); no(ConfirmStake(step, ids[0], 501))
        groupOpen()
        ok(WriteFinalAnswer(g.step, ids[0], 1, "yes", true))
        ok(CloseAnswers(g.step))
        review() // -10 missing loses 1
        review(true, ScoreMultiplier.HALF)
        assertEquals(listOf(252, -11), state.players.map { it.score })
        assertEquals(ids[0], state.activePlayerId)
    }

    @Test fun `unconfirmed stake defaults to one and pause invalidates drafts timer and commitment`() = with(room(Question.Type.StakeAll, 100, 200)) {
        val old = g.step
        ok(PauseFinal(old, true)); no(ConfirmStake(old, state.players[0].id, 100))
        ok(PauseFinal(g.step, false)); no(FinalTick(old, 30))
        ok(CloseBetting(g.step))
        assertEquals(listOf(1, 1), g.stakes.values.toList())
        groupOpen()
        val collection = g.step
        ok(WriteFinalAnswer(collection, state.players[0].id, 1, "saved", false))
        ok(PauseFinal(collection, true)); ok(PauseFinal(g.step, false))
        no(WriteFinalAnswer(collection, state.players[0].id, 2, "stale", true))
        no(FinalTick(collection, 45))
        assertEquals("saved", g.answers[state.players[0].id]?.text)
        ok(SkipQuestion)
        assertEquals(listOf(100, 200), state.players.map { it.score })
        assertNull(state.groupQuestion)
    }

    @Test fun `host phone and assignment timeout commit a single recipient`() = with(room(Question.Type.Secret(null, true, null), 0, 0, 0)) {
        repeat(29) { ok(SecretTick(s.step, s.seconds)) }
        val chooser = state.players[0].id
        val events = listOf(
            AssignSecret(s.step, chooser, state.players[1].id),
            AssignSecret(s.step, chooser, state.players[2].id),
            SecretTick(s.step, 1),
        )
        val start = CountDownLatch(1)
        Executors.newFixedThreadPool(3).use { pool ->
            val results = events.map { event -> pool.submit<Boolean> { start.await(); process(event).isRight() } }
            start.countDown()
            assertEquals(1, results.count { it.get() })
        }
        assertEquals(s.recipientId, state.activePlayerId)
        assertEquals(GamePhase.SecretPrice, phase)
    }

    @Test fun `no answers race finishes without accuracy entries and ordinary empty collection penalizes everyone`() {
        for (race in listOf(false, true)) with(room(Question.Type.ForAll(race), 0, -10, extra = false)) {
            groupOpen()
            ok(CloseAnswers(g.step))
            if (!race) { review(); review() }
            assertEquals(GamePhase.ShowingGroupAnswer, phase)
            assertEquals(if (race) listOf(0, -10) else listOf(-300, -310), state.players.map { it.score })
            assertEquals(if (race) listOf(0, 0) else listOf(1, 1), state.players.map { it.stats.wrong })
            ok(EndFinal(g.step))
            assertEquals(GamePhase.RoundEnd, phase)
        }
    }

    @Test fun `two collections in one round reject prior drafts and timers without carrying terms`() = with(
        room(Question.Type.StakeAll, 0, -10, secondType = Question.Type.ForAll()),
    ) {
        groupOpen()
        val firstQuestion = state.currentQuestion!!.id
        val oldDraft = WriteFinalAnswer(g.step, state.players[0].id, 1, "first", true)
        ok(oldDraft)
        ok(CloseAnswers(g.step)); review(); review()
        ok(EndFinal(g.step))
        val next = state.currentRound!!.themes.single().questions.last()
        ok(QuestionSelected(next.id))
        assertNotEquals(firstQuestion, state.currentQuestion!!.id)
        assertTrue(g.answers.isEmpty())
        assertTrue(g.limits.isEmpty())
        assertEquals(listOf(200, 200), g.stakes.values.toList())
        no(oldDraft)
        groupOpen()
        ok(WriteFinalAnswer(g.step, state.players[0].id, 1, "second", true))
        ok(CloseAnswers(g.step))
        review(true); review()
        ok(EndFinal(g.step))
        assertEquals(GamePhase.RoundEnd, phase)
        assertEquals(2, state.playedQuestionIds.size)
    }

    @Test fun `automatic stakes skip betting and consecutive group then real final retain separate lifecycles`() = with(room(Question.Type.StakeAll, 0, -10, extra = false, final = true)) {
        assertEquals(GamePhase.RevealingGroupQuestion, phase)
        groupOpen(); ok(CloseAnswers(g.step)); review(); review()
        val stale = FinalTick(g.step, 1)
        ok(EndFinal(g.step))
        assertEquals(GamePhase.RoundEnd, phase)
        assertEquals(1, state.playedQuestionIds.size)
        ok(NextRound)
        assertNotNull(state.finalRound)
        assertNull(state.groupQuestion)
        assertEquals(GamePhase.RevealingFinalQuestion, phase)
        no(stale)
        repeat(3) { val f = state.finalRound!!; ok(FinalTick(f.step, f.seconds)) }
        val f = state.finalRound!!
        ok(WriteFinalAnswer(f.step, state.players[0].id, 1, "final draft", false))
        ok(CloseAnswers(f.step))
        repeat(2) {
            val name = state.finalRound!!; ok(FinalTick(name.step, name.seconds))
            val answer = state.finalRound!!
            if (answer.stage == ReviewStage.Answer) ok(JudgeFinalAnswer(answer.step, true))
            ok(AdvanceReview(state.finalRound!!.step))
        }
        assertEquals(GamePhase.ShowingFinalAnswer, phase)
        ok(EndFinal(state.finalRound!!.step))
        assertEquals(GamePhase.RoundEnd, phase)
        assertNull(state.finalRound)
    }
}
