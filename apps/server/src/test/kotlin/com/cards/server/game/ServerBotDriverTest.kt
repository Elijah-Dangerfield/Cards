package com.dangerfield.cards.server.game

import com.dangerfield.cards.libraries.bots.BotDifficulty
import com.dangerfield.cards.libraries.bots.BotPersonality
import com.dangerfield.cards.libraries.bots.BotThought
import com.dangerfield.cards.libraries.bots.OpponentTracker
import com.dangerfield.cards.libraries.gameplay.BettingRound
import com.dangerfield.cards.libraries.gameplay.GameState
import com.dangerfield.cards.libraries.gameplay.HandParticipation
import com.dangerfield.cards.libraries.gameplay.PlayerIntent
import com.dangerfield.cards.libraries.gameplay.RoomSettings
import com.dangerfield.cards.libraries.gameplay.Seat
import com.dangerfield.cards.libraries.gameplay.SeatStatus
import com.dangerfield.cards.server.domain.BotSeat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Pins the server-side bot driver: it acts only on bot seats, hands control
 * back to humans, and drives bot turns through to a finished hand. Engine
 * correctness lives in :libraries:gameplay; here we care about the driver's
 * orchestration contract over a real [GameSession].
 */
class ServerBotDriverTest {

    private val settings = RoomSettings(
        smallBlind = 5,
        bigBlind = 10,
        startingStack = 1_000,
        maxSeats = 6,
        turnTimerSeconds = 30,
    )

    private val human = SeatOccupant(seatIndex = 0, userId = "human-1", displayName = "You", isBot = false)
    private val bot = SeatOccupant(
        seatIndex = 1,
        userId = "bot-1",
        displayName = "Jane",
        isBot = true,
        avatarEmoji = "🤖",
        bot = BotSeat(BotPersonality.Jane, BotDifficulty.Standard, revealed = true),
    )

    private suspend fun TestScope.waitingBotTable(): GameSession {
        val session = GameSession(random = Random(7))
        val players = listOf(human, bot, bot.copy(seatIndex = 2, userId = "bot-2"))
        session.startHand(players, settings)
        val hand = session.state.value!!
        session.hydrate(
            hand.copy(
                street = BettingRound.Complete,
                actingSeatIndex = null,
                seats = hand.seats.map { it.copy(stack = if (it.isBot) 1_500 else 0) },
            ),
        )
        val driver = unconfinedDriver(session)
        driver.updateRoster(players)
        driver.start()
        advanceUntilIdle()
        assertEquals(hand.handNumber, session.state.value!!.handNumber, "bots must wait for the player")
        return session
    }

    @Test
    fun botsWaitForTheOnlyHumanToRebuy_thenDealThemIn() = runTest {
        val session = waitingBotTable()
        val hand = session.state.value!!
        assertEquals(IntentResult.Accepted, session.rebuy(human.userId, "rebuy"))
        advanceUntilIdle()
        val next = session.state.value!!
        assertEquals(hand.handNumber + 1, next.handNumber)
        assertTrue(next.seats.any { it.playerId == human.userId && it.stack > 0 })
    }

    @Test
    fun waitingBots_resumeWhenANewHumanJoinsAfterTheBust() = runTest {
        val session = waitingBotTable()
        val hand = session.state.value!!
        val joiner = human.copy(seatIndex = 3, userId = "new-player")
        session.queueJoiner(joiner)
        advanceUntilIdle()
        val next = session.state.value!!
        assertEquals(hand.handNumber + 1, next.handNumber)
        assertTrue(next.seats.any { it.playerId == joiner.userId })
    }

    @Test
    fun driver_playsBotTurns_handsControlBackToHuman_untilHandCompletes() = runTest {
        val session = GameSession(random = Random(seed = 7))
        val dispatcher = StandardTestDispatcher(testScheduler)
        val driver = ServerBotDriver(
            session = session,
            scope = backgroundScope,
            cpuDispatcher = dispatcher,
            random = Random(seed = 7),
            equityIterations = 20,
            thinkDelay = { _, _, _ -> 0 },
            nextHandBeatMs = 0,
        )
        driver.updateRoster(listOf(human, bot))
        driver.start()

        session.startHand(listOf(human, bot), settings)

        // Drive the hand: after each settle the driver has played every
        // consecutive bot turn and stalled on the human (or finished the hand).
        var guard = 0
        while (guard++ < 50) {
            advanceUntilIdle()
            val state = session.state.value!!
            if (state.street == BettingRound.Complete) break
            val acting = state.actingSeatIndex
            assertNotNull(acting, "a non-complete hand always has an actor")
            assertEquals(0, acting, "driver must never leave a bot seat waiting — only the human should be on the clock")
            // Human folds when facing a bet, else checks — the simplest legal line.
            val seat = state.seats.first { it.index == 0 }
            val toCall = state.currentBetThisStreet - seat.contributedThisStreet
            val intent = if (toCall > 0) PlayerIntent.Fold(0) else PlayerIntent.Check(0)
            session.applyIntent("human-1", intent, "human-$guard")
        }

        assertEquals(BettingRound.Complete, session.state.value!!.street, "the hand reaches completion under the driver")
    }

    @Test
    fun driver_feedsOpponentTracker_fromTheSessionEventStream() = runTest {
        val session = GameSession(random = Random(seed = 7))
        val tracker = OpponentTracker()
        // Eager scope so the driver's event-stream collector delivers under the
        // virtual clock; production runs it on real Dispatchers.Default.
        val driverScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val driver = ServerBotDriver(
            session = session,
            scope = driverScope,
            cpuDispatcher = UnconfinedTestDispatcher(testScheduler),
            random = Random(seed = 7),
            equityIterations = 20,
            thinkDelay = { _, _, _ -> 0 },
            nextHandBeatMs = 0,
            opponentTracker = tracker,
        )
        driver.updateRoster(listOf(human, bot))
        driver.start()
        session.startHand(listOf(human, bot), settings)

        // The human jams every time it's on the clock; the driver plays the bot
        // and drives the hand to completion.
        var guard = 0
        while (guard++ < 50) {
            advanceUntilIdle()
            val state = session.state.value!!
            if (state.street == BettingRound.Complete) break
            if (state.actingSeatIndex == 0) {
                session.applyIntent("human-1", PlayerIntent.AllIn(0), "human-$guard")
            }
        }
        advanceUntilIdle()

        // The tracker the driver was constructed with saw the human's shove — proof
        // the event stream is wired into the opponent read passed into every
        // decision (MP-32). The read's effect on decisions is covered in
        // :libraries:bots (BotDecisionTest / OpponentTrackerTest).
        val read = tracker.snapshot(0)
        assertTrue(read.shoveCount >= 1, "driver must feed the human's all-in into the opponent read")
        assertTrue(read.streetActionCount >= 1, "driver must feed actions into the opponent read")

        driverScope.cancel()
    }

    @Test
    fun serverThinkDelay_isVariable_acrossIdenticalSpots() {
        val thought = BotThought(
            handStrength = 0.5,
            potOdds = 0.4,
            drawProfile = null,
            opponentNote = null,
            rationale = "",
        )
        val random = Random(seed = 99)
        val samples = (0 until 200).map {
            serverThinkDelayMs(BotPersonality.Jane, thought, random)
        }

        // Same spot, same personality — yet the timing spreads, including the
        // occasional snap and tank, so the bot never reads as a metronome.
        assertTrue(samples.toSet().size > 50, "delays should vary decision-to-decision")
        assertTrue(samples.any { it < 600 }, "some decisions snap")
        assertTrue(samples.any { it > 2_500 }, "some decisions tank")
        assertTrue(samples.all { it in 300..6_000 }, "delays stay within sane bounds")
    }

    @Test
    fun driver_noBots_takesNoActions() = runTest {
        val session = GameSession(random = Random(seed = 1))
        val dispatcher = StandardTestDispatcher(testScheduler)
        val driver = ServerBotDriver(
            session = session,
            scope = backgroundScope,
            cpuDispatcher = dispatcher,
            thinkDelay = { _, _, _ -> 0 },
        )
        driver.start()

        val other = SeatOccupant(seatIndex = 1, userId = "human-2", displayName = "Peer", isBot = false)
        session.startHand(listOf(human, other), settings)
        val actorBefore = session.state.value!!.actingSeatIndex
        advanceUntilIdle()

        // With no bot seats the driver is inert: the acting seat is untouched.
        assertEquals(actorBefore, session.state.value!!.actingSeatIndex)
        assertTrue(session.state.value!!.seats.all { !it.hasActedThisStreet })
    }

    /**
     * MP-39 regression. The bot nonce was `bot:<session>:<hand>:<seat>:<street>`,
     * so a bot that had to act twice on one street (a human raise re-opened the
     * betting) produced the same nonce twice and the session swallowed the second
     * as a replay. Nothing mutated, `state` never re-emitted, and the table sat on
     * the bot's turn forever. Drives only with `runCurrent` so no virtual time
     * passes: the stall watchdog can't paper over a bad nonce here.
     */
    @Test
    fun bot_actsAgain_whenAHumanRaiseReopensBettingOnTheSameStreet() = runTest {
        val session = GameSession(random = Random(seed = 7))
        val driver = unconfinedDriver(session)
        driver.updateRoster(listOf(human, bot))
        driver.start()
        session.startHand(listOf(human, bot), settings)

        var reopens = 0
        var guard = 0
        while (guard++ < 200 && reopens < 3) {
            runCurrent()
            val state = session.state.value!!
            if (state.street == BettingRound.Complete) continue
            assertEquals(
                0,
                state.actingSeatIndex,
                "bot left on the clock in hand ${state.handNumber} on the ${state.street} after $reopens re-open(s)",
            )
            val me = state.seatAt(0)
            val botSeat = state.seatAt(1)
            val reopening = botSeat.hasActedThisStreet && botSeat.canAct
            if (reopening) reopens++
            val intent = if (reopening) reopeningIntent(state, me) else passiveIntent(state, me)
            session.applyIntent("human-1", intent, "human-$guard")
        }

        assertTrue(reopens >= 1, "the scenario must re-open betting on a street the bot already acted on")
    }

    /**
     * The watchdog half of MP-39. A bot's submit that leaves the table exactly
     * where it was must not be trusted: after [stallTimeoutMs] the driver re-reads
     * the table, logs at ERROR, and re-drives on a fresh nonce. The only way left
     * to make a submit a silent no-op is to burn its nonce first, so the test lets
     * the bot act once and then rewinds the session to that same decision point
     * via [GameSession.hydrate]: same hand, street, seat and sequence, so the
     * driver rebuilds the identical nonce and the ring swallows it.
     */
    @Test
    fun watchdog_redrivesABotWhoseSubmitLeftTheTableUnchanged() = runTest {
        val session = GameSession(random = Random(seed = 7))
        val observed = mutableListOf<GameState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            session.state.collect { it?.let(observed::add) }
        }
        val driver = unconfinedDriver(session, stallTimeoutMs = 5_000)
        driver.updateRoster(listOf(human, bot))
        driver.start()
        session.startHand(listOf(human, bot), settings)
        runCurrent()

        // Preflop heads-up the human (button, SB) acts first; the call hands the
        // bot its first decision, which the driver plays immediately.
        session.applyIntent("human-1", PlayerIntent.Call(0), "human-call")
        runCurrent()
        val burned = observed.last { it.actingSeatIndex == 1 && it.street != BettingRound.Complete }
        assertTrue(session.state.value!!.lastSequence > burned.lastSequence, "the bot acted from the captured point")

        session.hydrate(burned)
        runCurrent()
        assertEquals(
            burned.lastSequence,
            session.state.value!!.lastSequence,
            "the replayed decision point is swallowed by the nonce ring and the table sits",
        )

        advanceTimeBy(5_001)
        runCurrent()
        assertTrue(
            session.state.value!!.lastSequence > burned.lastSequence,
            "the watchdog re-drives the stalled bot on a fresh nonce",
        )
    }

    private fun reopeningIntent(state: GameState, me: Seat): PlayerIntent {
        val minRaise = maxOf(state.lastFullRaiseSize, settings.bigBlind.toLong())
        val currentBet = state.currentBetThisStreet
        return when {
            currentBet == 0L && me.stack <= minRaise -> PlayerIntent.AllIn(0)
            currentBet == 0L -> PlayerIntent.Bet(0, minRaise)
            me.contributedThisStreet + me.stack <= currentBet + minRaise -> PlayerIntent.AllIn(0)
            else -> PlayerIntent.Raise(0, currentBet + minRaise)
        }
    }

    private fun passiveIntent(state: GameState, me: Seat): PlayerIntent {
        val toCall = state.currentBetThisStreet - me.contributedThisStreet
        return when {
            toCall <= 0 -> PlayerIntent.Check(0)
            toCall >= me.stack -> PlayerIntent.AllIn(0)
            else -> PlayerIntent.Call(0)
        }
    }

    /**
     * CARDS-16 regression. A `1 human + N bots` table used to freeze at hand end:
     * the all-bot advance gate skipped it and the lone human stopped tapping
     * "next hand". The driver now advances any bot-occupied table, so consecutive
     * hands deal without a single human next-hand tap.
     */
    @Test
    fun mixedTable_autoAdvancesConsecutiveHands_withoutHumanNextHandTap() = runTest {
        val session = GameSession(random = Random(seed = 7))
        val driver = unconfinedDriver(session)
        driver.updateRoster(listOf(human, bot))
        driver.start()

        session.startHand(listOf(human, bot), settings)

        // Play the human's in-hand turns only — never call requestNextHand. The
        // bot driver must carry the table across hand boundaries on its own.
        val humanId = "human-1"
        var guard = 0
        while (guard++ < 300 && session.state.value!!.handNumber < 3) {
            advanceUntilIdle()
            val state = session.state.value!!
            if (state.handNumber >= 3) break
            if (state.street == BettingRound.Complete) continue // driver auto-advances
            val acting = state.actingSeatIndex ?: continue
            val seat = state.seats.first { it.index == acting }
            if (seat.playerId != humanId) continue // bot's turn — the driver acts
            val toCall = state.currentBetThisStreet - seat.contributedThisStreet
            val intent = if (toCall > 0) PlayerIntent.Fold(acting) else PlayerIntent.Check(acting)
            session.applyIntent(humanId, intent, "human-$guard")
        }

        assertTrue(
            session.state.value!!.handNumber >= 3,
            "a bot-occupied table advances consecutive hands with no human next-hand tap",
        )
    }

    /**
     * Play-screen overhaul: a pure all-human table (the host-run Private case) now
     * auto-advances too — manual "next hand" pacing was traded for one simple
     * lifecycle, so the lowest-seat human stands in as the advancer. This used to
     * be the "all-human tables never auto-advance" guard; the universal beat flips
     * it. The countdown's deadline is announced to clients before the beat (see
     * [allHumanTable_announcesNextHandCountdown_beforeDealing]).
     */
    @Test
    fun allHumanTable_autoAdvances_underUniversalBeat() = runTest {
        val session = GameSession(random = Random(seed = 3))
        val driver = unconfinedDriver(session)
        driver.start()

        val human2 = SeatOccupant(seatIndex = 1, userId = "human-2", displayName = "Peer", isBot = false)
        session.startHand(listOf(human, human2), settings)

        // Play only the humans' in-hand turns — never call requestNextHand. The
        // universal beat must carry an all-human table across hand boundaries.
        var guard = 0
        while (guard++ < 300 && session.state.value!!.handNumber < 3) {
            advanceUntilIdle()
            val state = session.state.value!!
            if (state.handNumber >= 3) break
            if (state.street == BettingRound.Complete) continue // driver auto-advances
            val acting = state.actingSeatIndex ?: continue
            val seat = state.seats.first { it.index == acting }
            val toCall = state.currentBetThisStreet - seat.contributedThisStreet
            val intent = if (toCall > 0) PlayerIntent.Fold(acting) else PlayerIntent.Check(acting)
            session.applyIntent(seat.playerId!!, intent, "h-$guard")
        }

        assertTrue(
            session.state.value!!.handNumber >= 3,
            "an all-human table advances consecutive hands with no client next-hand tap",
        )
    }

    /**
     * The between-hands beat announces its deadline on [GameSession.nextHandEvents]
     * before it deals, so clients can render an honest "Next hand in 0:0X" countdown
     * (and leave with their winnings) for the whole window. The deadline is in the
     * future relative to when the hand completed.
     */
    @Test
    fun allHumanTable_announcesNextHandCountdown_beforeDealing() = runTest {
        val session = GameSession(random = Random(seed = 3))
        val events = mutableListOf<NextHandEvent>()
        backgroundScope.launch { session.nextHandEvents.collect { events += it } }
        // A non-zero beat so the Pending is observable before the deal fires.
        val driver = ServerBotDriver(
            session = session,
            scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)),
            cpuDispatcher = UnconfinedTestDispatcher(testScheduler),
            random = Random(seed = 3),
            equityIterations = 20,
            thinkDelay = { _, _, _ -> 0 },
            nextHandBeatMs = 1_000,
        )
        driver.start()

        val human2 = SeatOccupant(seatIndex = 1, userId = "human-2", displayName = "Peer", isBot = false)
        session.startHand(listOf(human, human2), settings)

        // Play hand 1 to completion with both humans acting.
        var guard = 0
        while (guard++ < 100 && session.state.value!!.street != BettingRound.Complete) {
            runCurrent()
            val state = session.state.value!!
            if (state.street == BettingRound.Complete) break
            val acting = state.actingSeatIndex ?: continue
            val seat = state.seats.first { it.index == acting }
            val toCall = state.currentBetThisStreet - seat.contributedThisStreet
            val intent = if (toCall > 0) PlayerIntent.Fold(acting) else PlayerIntent.Check(acting)
            session.applyIntent(seat.playerId!!, intent, "h-$guard")
        }
        assertEquals(BettingRound.Complete, session.state.value!!.street, "hand 1 reaches completion")

        // The countdown is announced immediately at completion, before the beat elapses.
        runCurrent()
        val pending = events.filterIsInstance<NextHandEvent.Pending>().firstOrNull()
        assertNotNull(pending, "a completed, advanceable hand announces a next-hand countdown")
        assertTrue(pending.deadlineEpochMs > 0, "the countdown carries a wall-clock deadline")
        assertEquals(1, session.state.value!!.handNumber, "the deal is held until the beat elapses")

        // Once the beat passes, the next hand deals.
        advanceTimeBy(1_001)
        runCurrent()
        assertEquals(2, session.state.value!!.handNumber, "the next hand deals when the beat elapses")
    }

    /**
     * The teardown half: an all-bot table (no human left — the lone human quit a
     * fallback table, or every human dropped a private bot room) must NOT keep
     * simulating hands to an empty room. It goes idle at hand end so the orphan
     * sweep can reclaim it; no infinite equity-sim CPU burn.
     */
    @Test
    fun allBotTable_goesIdle_doesNotAdvance() = runTest {
        val session = GameSession(random = Random(seed = 11))
        val botA = SeatOccupant(seatIndex = 0, userId = "bot-1", displayName = "Jane", isBot = true,
            bot = BotSeat(BotPersonality.Jane, BotDifficulty.Standard, revealed = true))
        val botB = SeatOccupant(seatIndex = 1, userId = "bot-2", displayName = "David", isBot = true,
            bot = BotSeat(BotPersonality.David, BotDifficulty.Standard, revealed = true))

        // Reach a completed hand deterministically (one bot folds preflop) BEFORE
        // attaching the driver — so we isolate the advance decision from self-play.
        session.startHand(listOf(botA, botB), settings)
        val acting = session.state.value!!.actingSeatIndex!!
        val actorId = session.state.value!!.seats.first { it.index == acting }.playerId!!
        session.applyIntent(actorId, PlayerIntent.Fold(acting), "fold-1")
        assertEquals(BettingRound.Complete, session.state.value!!.street, "the fold ends hand 1")
        val handAtComplete = session.state.value!!.handNumber

        // Now attach the driver to the already-complete all-bot table.
        val driver = unconfinedDriver(session)
        driver.updateRoster(listOf(botA, botB))
        driver.start()
        advanceUntilIdle()

        assertEquals(
            handAtComplete,
            session.state.value!!.handNumber,
            "an all-bot table stays idle — never simulates a hand to an empty room",
        )
        assertEquals(BettingRound.Complete, session.state.value!!.street)
    }

    /**
     * CARDS-24 regression. A human matched into an in-progress public table is
     * queued for the next hand. If the table then drops to a single seated player
     * with chips (the only opponent busts or trims out), the seated-only "2 with
     * chips" advance gate used to skip the boundary — so [requestNextHand] never
     * fired and the queued joiner was stranded while the table sat idle. The gate
     * now counts the pending joiner, so a single survivor + one waiting joiner
     * advances and the joiner is dealt in.
     */
    @Test
    fun serverDealtTable_oneSurvivorPlusPendingJoiner_advancesAndDealsTheJoinerIn() = runTest {
        val session = GameSession(random = Random(seed = 5))
        // A Complete heads-up state where seat 0 busted (0 chips) and seat 1
        // survives — only one seated player has chips at the boundary.
        session.startHand(
            listOf(
                SeatOccupant(seatIndex = 0, userId = "busted", displayName = "Busted", isBot = false),
                SeatOccupant(seatIndex = 1, userId = "survivor", displayName = "Survivor", isBot = false),
            ),
            settings,
        )
        session.hydrate(
            GameState(
                settings = settings,
                handNumber = 2,
                buttonSeatIndex = 0,
                seats = listOf(
                    Seat(
                        index = 0,
                        playerId = "busted",
                        displayName = "Busted",
                        stack = 0,
                        seatStatus = SeatStatus.Active,
                        handParticipation = HandParticipation.Folded,
                    ),
                    Seat(
                        index = 1,
                        playerId = "survivor",
                        displayName = "Survivor",
                        stack = 2_000,
                        seatStatus = SeatStatus.Active,
                        handParticipation = HandParticipation.InHand,
                    ),
                ),
                community = emptyList(),
                street = BettingRound.Complete,
                currentBetThisStreet = 0,
                lastFullRaiseSize = 0,
                actingSeatIndex = null,
                deckRemaining = emptyList(),
            ),
        )
        // A searcher matched in mid-hand — queued, not yet seated.
        val joiner = SeatOccupant(seatIndex = 2, userId = "joiner", displayName = "Joiner", isBot = false)
        session.queueJoiner(joiner)

        val driver = unconfinedDriver(session)
        driver.start()
        advanceUntilIdle()

        assertEquals(3, session.state.value!!.handNumber, "the boundary advances despite a lone seated survivor")
        assertEquals(
            setOf("survivor", "joiner"),
            session.state.value!!.seats.mapNotNull { it.playerId }.toSet(),
            "the queued joiner is dealt in; the busted seat drops out",
        )
    }

    /**
     * The production advance path. After a restart the session has forgotten who
     * left, so the driver has to hand it the room's current members or a departed
     * player is re-dealt on top of the joiner who took their seat (CARDS-DM).
     */
    @Test
    fun advance_dealsOnlyCurrentRoomMembers_afterARestartForgotWhoLeft() = runTest {
        val session = GameSession(random = Random(seed = 5))
        fun seat(index: Int, id: String) = Seat(
            index = index,
            playerId = id,
            displayName = id,
            stack = 1_000,
            seatStatus = SeatStatus.Active,
            handParticipation = HandParticipation.Folded,
        )
        session.hydrate(
            GameState(
                settings = settings,
                handNumber = 4,
                buttonSeatIndex = 0,
                seats = listOf(seat(0, "human-1"), seat(1, "departed")),
                community = emptyList(),
                street = BettingRound.Complete,
                currentBetThisStreet = 0,
                lastFullRaiseSize = 0,
                actingSeatIndex = null,
                deckRemaining = emptyList(),
            ),
        )
        session.queueJoiner(SeatOccupant(seatIndex = 1, userId = "joiner", displayName = "Joiner", isBot = false))

        val driver = unconfinedDriver(session, roomMembers = { setOf("human-1", "joiner") })
        driver.start()
        advanceUntilIdle()

        assertEquals(5, session.state.value!!.handNumber)
        assertEquals(
            listOf(0 to "human-1", 1 to "joiner"),
            session.state.value!!.seats.map { it.index to it.playerId },
        )
    }

    /**
     * Build a driver whose collector runs on an [UnconfinedTestDispatcher] so the
     * `collectLatest` loop actually drives state changes under `advanceUntilIdle`.
     * A `StandardTestDispatcher`-backed `backgroundScope` doesn't reliably pump the
     * hot-flow collector, which is fine for the snappy fold-immediately tests above
     * but hides the cross-hand advance these tests exercise. Delays are zeroed so
     * the table advances without burning virtual time.
     */
    private fun TestScope.unconfinedDriver(
        session: GameSession,
        stallTimeoutMs: Long = 5_000,
        roomMembers: suspend () -> Set<String>? = { null },
    ): ServerBotDriver =
        ServerBotDriver(
            session = session,
            scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)),
            cpuDispatcher = UnconfinedTestDispatcher(testScheduler),
            random = Random(seed = 7),
            equityIterations = 20,
            thinkDelay = { _, _, _ -> 0 },
            nextHandBeatMs = 0,
            stallTimeoutMs = stallTimeoutMs,
            roomMembers = roomMembers,
        )
}
