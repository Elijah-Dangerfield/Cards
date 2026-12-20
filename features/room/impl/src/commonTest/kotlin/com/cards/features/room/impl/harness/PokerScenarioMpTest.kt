package com.dangerfield.cards.features.room.impl

import com.dangerfield.cards.libraries.cards.AchievementId
import com.dangerfield.cards.libraries.cards.AllAchievementsById
import com.dangerfield.cards.libraries.cards.AppData
import com.dangerfield.cards.libraries.cards.EarnedAchievement
import com.dangerfield.cards.libraries.game.ConnectionState
import com.dangerfield.cards.libraries.gameplay.BettingRound
import com.dangerfield.cards.libraries.gameplay.GameEvent
import com.dangerfield.cards.libraries.gameplay.HandParticipation
import com.dangerfield.cards.libraries.gameplay.HandWinner
import com.dangerfield.cards.libraries.gameplay.PlayerAction
import com.dangerfield.cards.libraries.gameplay.Pot
import com.dangerfield.cards.libraries.gameplay.PlayerIntent
import com.dangerfield.cards.libraries.rooms.ClientFrame
import com.dangerfield.cards.libraries.rooms.ClosedReason
import com.dangerfield.cards.libraries.rooms.Room
import com.dangerfield.cards.libraries.rooms.RoomConnection
import com.dangerfield.cards.libraries.rooms.RoomMember
import com.dangerfield.cards.libraries.rooms.RoomStatus
import kotlinx.coroutines.test.TestScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Multiplayer behaviour scenarios. The server is authoritative, so an opponent
 * action is injected as the frames the server would send — a [GameState]
 * snapshot plus (for a pill) a [GameEvent.ActionTaken] — and assertions use the
 * same [assertTable] vocabulary as the solo suite.
 *
 * Heads-up table: the local user is seat 0 ([MP_LOCAL_USER]); the peer is seat 1.
 */
class PokerScenarioMpTest : PokerScenarioTest() {

    @Test
    fun firstSnapshot_seatsLocalHuman_andItIsTheirTurn() = runUnitTest {
        val s = mpScenario().start()

        s.serverSnapshot(
            mpTable(
                seats = listOf(
                    mpSeat(0, playerId = MP_LOCAL_USER, displayName = "Alice"),
                    mpSeat(1, playerId = "peer", displayName = "Bob"),
                ),
                actingSeatIndex = 0,
                currentBetThisStreet = 10,
            ),
        )

        assertTable(s.table) { isHumanTurn(true) }
        assertEquals(0, s.table.seats.single { it.isHuman }.index)
    }

    @Test
    fun opponentRaisesTo200_humanFacesCall_andSeesRaisePill() = runUnitTest {
        val s = mpScenario().start()

        s.opponentActs(
            action = GameEvent.ActionTaken(
                sequence = 1,
                seatIndex = 1,
                action = PlayerAction.Raise(totalStreetContribution = 200, raiseAmount = 190),
                resultingStreetContribution = 200,
            ),
            resultingState = mpTable(
                seats = listOf(
                    mpSeat(0, playerId = MP_LOCAL_USER, displayName = "Alice", stack = 990, contributedThisStreet = 10),
                    mpSeat(1, playerId = "peer", displayName = "Bob", stack = 800, contributedThisStreet = 200),
                ),
                actingSeatIndex = 0,
                currentBetThisStreet = 200,
                lastFullRaiseSize = 190,
            ),
        )

        assertTable(s.table) {
            isHumanTurn(true)
            humanCannotCheck()
            humanCanCall(190) // 200 − 10 already in
            seatPill(1, "Raised to 200")
        }
    }

    @Test
    fun humanFold_sendsSubmitIntentFrameOverWire() = runUnitTest {
        val s = mpScenario().start()
        s.serverSnapshot(
            mpTable(
                seats = listOf(
                    mpSeat(0, playerId = MP_LOCAL_USER),
                    mpSeat(1, playerId = "peer"),
                ),
                actingSeatIndex = 0,
                currentBetThisStreet = 10,
            ),
        )

        s.iSubmitAndAck(PlayerIntent.Fold(seatIndex = 0))

        val frame = assertIs<ClientFrame.SubmitIntent>(s.lastSent())
        assertEquals(PlayerIntent.Fold(seatIndex = 0), frame.intent)
    }

    @Test
    fun serverPushesShowdown_handResultDialogOpens_withWinner() = runUnitTest {
        val s = mpScenario().start()
        val board = cards("Ah Kd 7c 2s 9h")

        s.serverSnapshot(
            mpTable(
                seats = listOf(
                    mpSeat(0, playerId = MP_LOCAL_USER, holeCards = cards("As Ad")),
                    mpSeat(1, playerId = "peer", holeCards = cards("Kh Kc")),
                ),
                actingSeatIndex = null,
                street = BettingRound.Complete,
                community = board,
            ),
        )
        s.serverEvent(
            GameEvent.HandEnded(
                sequence = 5,
                winners = listOf(HandWinner(seatIndex = 0, amount = 400, handRank = null, byFold = false)),
                board = board,
                revealedHoleCards = mapOf(0 to cards("As Ad"), 1 to cards("Kh Kc")),
            ),
        )

        assertTable(s.table) {
            handResultShowing()
            handResultWinner(seat = 0)
        }
    }

    @Test
    fun showdownSnapshotWithoutHandEndedEvent_stillRevealsOpponentCards() = runUnitTest {
        // MP-25: the reporter saw a multiway-river hand jump to the next hand with
        // no showdown reveal. The Complete snapshot already carries the in-hand
        // opponents' cards (the server keeps them visible at Complete); the reveal
        // must NOT hinge on the transient HandEnded event also landing. Push only
        // the Complete snapshot — no HandEnded — and the opponent's cards still show.
        val s = mpScenario().start()
        val board = cards("Ah Kd 7c 2s 9h")

        s.serverSnapshot(
            mpTable(
                seats = listOf(
                    mpSeat(0, playerId = MP_LOCAL_USER, holeCards = cards("As Ad")),
                    mpSeat(1, playerId = "peer", holeCards = cards("Kh Kc")),
                ),
                actingSeatIndex = null,
                street = BettingRound.Complete,
                community = board,
            ),
        )

        assertTable(s.table) {
            seatHoleCardsVisible(seat = 1, count = 2)
        }
        assertEquals(
            cards("Kh Kc"),
            s.table.seats.single { it.index == 1 }.holeCards,
            "the opponent's showdown cards are revealed from the snapshot alone",
        )
    }

    @Test
    fun foldCompleteSnapshotWithoutHandEndedEvent_stillPresentsTheWinner() = runUnitTest {
        // MP-26: a heads-up hand ends because the opponent (seat 1) times out and
        // the server auto-folds them preflop. The non-acting BB (seat 0) only ever
        // receives the terminal Complete snapshot — no ActionTaken(Fold), no
        // HandEnded, no PotAwarded. The pot's eligibleSeatIndexes pin the winner;
        // the client must present the hand result (and thus the Next Hand path)
        // off that snapshot alone instead of freezing on a dead table.
        val s = mpScenario(localUserId = MP_LOCAL_USER).start()

        s.serverSnapshot(
            mpTable(
                seats = listOf(
                    mpSeat(
                        0,
                        playerId = MP_LOCAL_USER,
                        stack = 1_015,
                        holeCards = cards("2s 4h"),
                        participation = HandParticipation.InHand,
                    ),
                    mpSeat(
                        1,
                        playerId = "peer",
                        stack = 985,
                        participation = HandParticipation.Folded,
                    ),
                ),
                actingSeatIndex = null,
                street = BettingRound.Complete,
                buttonSeatIndex = 1,
                pots = listOf(Pot(amount = 15, eligibleSeatIndexes = listOf(0))),
            ),
        )

        assertTable(s.table) {
            handResultShowing()
            handResultWinner(seat = 0)
        }
    }

    @Test
    fun roomClosedMidSession_recordsRoomClosedEvent() = runUnitTest {
        val s = mpScenario().start()
        s.serverSnapshot(
            mpTable(
                seats = listOf(mpSeat(0, playerId = MP_LOCAL_USER), mpSeat(1, playerId = "peer")),
                actingSeatIndex = 1,
            ),
        )

        s.serverConnection(RoomConnection.Closed(ClosedReason.RoomDeleted))

        assertTrue(
            s.events.events.contains(PlayPokerEvent.RoomClosed(ClosedReason.RoomDeleted)),
            "a terminal room close must fan out a one-shot exit event; got ${s.events.events}",
        )
    }

    @Test
    fun reconnectBlip_tablePersists_thenResyncsToFreshSnapshot() = runUnitTest {
        val s = mpScenario().start()
        val peerActing = mpTable(
            seats = listOf(mpSeat(0, playerId = MP_LOCAL_USER), mpSeat(1, playerId = "peer")),
            actingSeatIndex = 1,
        )

        s.serverConnection(RoomConnection.Connected(sampleRoom()))
        s.serverSnapshot(peerActing)
        assertEquals(ConnectionState.Connected, s.connection)
        assertFalse(s.table.isHumanTurn, "peer is acting")

        // The blip must not blank the table.
        s.serverConnection(RoomConnection.Reconnecting(attempt = 1, cause = null))
        assertEquals(ConnectionState.Reconnecting, s.connection)
        assertTable(s.table) { isHumanTurn(false) }

        // On resume a fresh snapshot resyncs the table.
        s.serverConnection(RoomConnection.Connected(sampleRoom()))
        s.serverSnapshot(
            mpTable(
                seats = listOf(mpSeat(0, playerId = MP_LOCAL_USER), mpSeat(1, playerId = "peer")),
                actingSeatIndex = 0,
                lastSequence = 1,
            ),
        )
        assertEquals(ConnectionState.Connected, s.connection)
        assertTable(s.table) { isHumanTurn(true) }
    }

    @Test
    fun allOtherHumansLeave_emitsOpponentsLeft() = runUnitTest {
        val s = mpScenario(localUserId = MP_LOCAL_USER).start()

        // Baseline: two humans seated.
        s.serverConnection(
            RoomConnection.Connected(roomWith(member(MP_LOCAL_USER), member("peer"))),
        )
        // The peer leaves — the local user is the last human standing.
        s.serverConnection(
            RoomConnection.Connected(roomWith(member(MP_LOCAL_USER))),
        )

        assertTrue(
            s.events.events.contains(PlayPokerEvent.OpponentsLeft),
            "dropping to the last human fans out OpponentsLeft; got ${s.events.events}",
        )
    }

    @Test
    fun practiceWithBots_neverEmitsOpponentsLeft() = runUnitTest {
        val s = mpScenario(localUserId = MP_LOCAL_USER).start()

        // A game that begins with a single human + bots must never read as
        // "opponents left" — there were never two humans to drop from.
        val table = roomWith(member(MP_LOCAL_USER), member("bot-1", isBot = true))
        s.serverConnection(RoomConnection.Connected(table))
        s.serverConnection(RoomConnection.Connected(table))

        assertFalse(s.events.events.contains(PlayPokerEvent.OpponentsLeft))
    }

    @Test
    fun opponentsLeft_firesOnceOnlyWhenTheLastHumanRemains() = runUnitTest {
        val s = mpScenario(localUserId = MP_LOCAL_USER).start()

        // Three humans seated.
        s.serverConnection(
            RoomConnection.Connected(roomWith(member(MP_LOCAL_USER), member("p2"), member("p3"))),
        )
        // One leaves — still two humans, so no signal yet.
        s.serverConnection(RoomConnection.Connected(roomWith(member(MP_LOCAL_USER), member("p3"))))
        assertFalse(
            s.events.events.contains(PlayPokerEvent.OpponentsLeft),
            "two humans remain — not yet the last one standing",
        )

        // The second opponent leaves — now the local player is alone.
        s.serverConnection(RoomConnection.Connected(roomWith(member(MP_LOCAL_USER))))

        assertEquals(
            1,
            s.events.events.count { it == PlayPokerEvent.OpponentsLeft },
            "OpponentsLeft fires exactly once on the drop to the last human",
        )
    }

    @Test
    fun realMpBust_opensHandResult_andStateIsRealMultiplayer() = runUnitTest {
        val s = mpScenario(localUserId = MP_LOCAL_USER).start()
        val board = cards("Ah Kd 7c 2s 9h")

        // Showdown snapshot: the local human is busted (stack 0), peer wins.
        s.serverSnapshot(
            mpTable(
                seats = listOf(
                    mpSeat(0, playerId = MP_LOCAL_USER, stack = 0, holeCards = cards("Qs Qd")),
                    mpSeat(1, playerId = "peer", stack = 2_000, holeCards = cards("As Ad")),
                ),
                actingSeatIndex = null,
                street = BettingRound.Complete,
                community = board,
            ),
        )
        s.serverEvent(
            GameEvent.HandEnded(
                sequence = 7,
                winners = listOf(HandWinner(seatIndex = 1, amount = 2_000, handRank = null, byFold = false)),
                board = board,
                revealedHoleCards = mapOf(0 to cards("Qs Qd"), 1 to cards("As Ad")),
            ),
        )

        assertTrue(
            s.vm.state.isRealMultiplayer,
            "two humans, no bots-only → the screen shows the terminal MP bust dialog",
        )
        assertTable(s.table) {
            handResultShowing()
            seatBusted(seat = 0)
        }
    }

    @Test
    fun matchOverPending_bustedRole_setsBustedCountdown() = runUnitTest {
        val s = mpScenario(localUserId = MP_LOCAL_USER).start()
        // Local human (seat 0) busted heads-up; the peer (seat 1) has the chips.
        s.serverSnapshot(
            mpTable(
                seats = listOf(
                    mpSeat(0, playerId = MP_LOCAL_USER, stack = 0),
                    mpSeat(1, playerId = "peer", stack = 2_000),
                ),
                actingSeatIndex = null,
                street = BettingRound.Complete,
            ),
        )

        s.serverMatchOverPending(deadlineEpochMs = 60_000L, bustedSeatIndex = 0)

        val countdown = s.vm.state.matchOverCountdown
        assertEquals(60_000L, countdown?.deadlineEpochMs)
        assertTrue(countdown?.localPlayerIsBusted == true, "local player is the busted seat")
    }

    /**
     * The leave-with-winnings window (north star). When a real-chip hand finishes
     * the server opens the between-hands countdown; the screen renders it (in place
     * of the showdown popup) so the player always knows how long they have to cash
     * out before the next hand auto-deals.
     */
    @Test
    fun nextHandPending_realChipTable_armsTheLeaveWithWinningsCountdown() = runUnitTest {
        val s = mpScenario(localUserId = MP_LOCAL_USER).start()
        // A finished two-human heads-up hand — real chips at stake, result on the felt.
        s.serverSnapshot(
            mpTable(
                seats = listOf(
                    mpSeat(0, playerId = MP_LOCAL_USER, stack = 1_240),
                    mpSeat(1, playerId = "peer", stack = 760),
                ),
                actingSeatIndex = null,
                street = BettingRound.Complete,
            ),
        )

        s.serverNextHandPending(deadlineEpochMs = 6_000L)

        assertEquals(6_000L, s.vm.state.nextHandCountdown?.deadlineEpochMs)
        assertTrue(
            s.vm.state.realChipsAtStake,
            "a two-human MP table stakes real chips, so the felt countdown shows in place of the showdown dialog",
        )
        val table = s.vm.state.table
        assertTrue(
            table is TableUiState.Active && table.handResult != null,
            "the finished hand's result lives on the felt during the countdown",
        )
    }

    /** A live-hand resume (the next hand dealt) clears the between-hands countdown. */
    @Test
    fun nextHandCleared_dropsTheCountdown() = runUnitTest {
        val s = mpScenario(localUserId = MP_LOCAL_USER).start()
        s.serverSnapshot(
            mpTable(
                seats = listOf(
                    mpSeat(0, playerId = MP_LOCAL_USER, stack = 1_000),
                    mpSeat(1, playerId = "peer", stack = 1_000),
                ),
                actingSeatIndex = null,
                street = BettingRound.Complete,
            ),
        )
        s.serverNextHandPending(deadlineEpochMs = 6_000L)
        assertEquals(6_000L, s.vm.state.nextHandCountdown?.deadlineEpochMs)

        s.serverNextHandCleared()
        assertNull(s.vm.state.nextHandCountdown, "clearing the beat drops the countdown")
    }

    @Test
    fun matchOverPending_winnerRole_setsWinnerCountdown() = runUnitTest {
        val s = mpScenario(localUserId = MP_LOCAL_USER).start()
        // Local human (seat 0) won; the peer (seat 1) busted.
        s.serverSnapshot(
            mpTable(
                seats = listOf(
                    mpSeat(0, playerId = MP_LOCAL_USER, stack = 2_000),
                    mpSeat(1, playerId = "peer", stack = 0),
                ),
                actingSeatIndex = null,
                street = BettingRound.Complete,
            ),
        )

        s.serverMatchOverPending(deadlineEpochMs = 60_000L, bustedSeatIndex = 1)

        val countdown = s.vm.state.matchOverCountdown
        assertEquals(60_000L, countdown?.deadlineEpochMs)
        assertFalse(countdown?.localPlayerIsBusted == true, "local player is the winner, not busted")
    }

    @Test
    fun matchOverCleared_afterRebuy_clearsCountdown() = runUnitTest {
        val s = mpScenario(localUserId = MP_LOCAL_USER).start()
        s.serverSnapshot(
            mpTable(
                seats = listOf(
                    mpSeat(0, playerId = MP_LOCAL_USER, stack = 0),
                    mpSeat(1, playerId = "peer", stack = 2_000),
                ),
                actingSeatIndex = null,
                street = BettingRound.Complete,
            ),
        )
        s.serverMatchOverPending(deadlineEpochMs = 60_000L, bustedSeatIndex = 0)
        assertTrue(s.vm.state.matchOverCountdown != null)

        // The busted player rebought inside the window — the server clears it.
        s.serverMatchOverCleared()

        assertEquals(null, s.vm.state.matchOverCountdown, "a rebuy clears the countdown")
    }

    @Test
    fun matchOverResolved_winner_surfacesWonResult_notSilentClose() = runUnitTest {
        val s = mpScenario(localUserId = MP_LOCAL_USER).start()
        s.serverSnapshot(
            mpTable(
                seats = listOf(
                    mpSeat(0, playerId = MP_LOCAL_USER, stack = 2_000),
                    mpSeat(1, playerId = "peer", stack = 0),
                ),
                actingSeatIndex = null,
                street = BettingRound.Complete,
            ),
        )

        s.serverMatchOverResolved(winnerUserId = MP_LOCAL_USER)

        assertTrue(
            s.vm.state.matchOverResult?.localPlayerWon == true,
            "the winner sees a won result overlay, not a silent pop; got ${s.vm.state.matchOverResult}",
        )
        // A match-over routes through the result overlay, NOT the generic
        // RoomClosed exit (which would pop silently).
        assertFalse(
            s.events.events.any { it is PlayPokerEvent.RoomClosed },
            "match-over must not fire the generic RoomClosed exit; got ${s.events.events}",
        )
    }

    @Test
    fun matchOverResolved_loser_surfacesLostResult() = runUnitTest {
        val s = mpScenario(localUserId = MP_LOCAL_USER).start()
        s.serverSnapshot(
            mpTable(
                seats = listOf(
                    mpSeat(0, playerId = MP_LOCAL_USER, stack = 0),
                    mpSeat(1, playerId = "peer", stack = 2_000),
                ),
                actingSeatIndex = null,
                street = BettingRound.Complete,
            ),
        )

        s.serverMatchOverResolved(winnerUserId = "peer")

        assertEquals(
            false,
            s.vm.state.matchOverResult?.localPlayerWon,
            "the busted player sees a lost result; got ${s.vm.state.matchOverResult}",
        )
    }

    @Test
    fun staleSnapshot_fromAnEarlierHand_isDropped() = runUnitTest {
        val s = mpScenario(localUserId = MP_LOCAL_USER).start()
        val seats = listOf(mpSeat(0, playerId = MP_LOCAL_USER), mpSeat(1, playerId = "peer"))

        // Live on hand 2, the local player to act.
        s.serverSnapshot(mpTable(seats = seats, actingSeatIndex = 0, handNumber = 2, lastSequence = 5))
        assertTable(s.table) { handNumber(2); isHumanTurn(true) }

        // A late, out-of-order hand-1 snapshot must not clobber the live table.
        s.serverSnapshot(mpTable(seats = seats, actingSeatIndex = 1, handNumber = 1, lastSequence = 99))

        assertTable(s.table) {
            handNumber(2)
            isHumanTurn(true)
        }
    }

    @Test
    fun newHandSnapshot_clearsStaleActionPill_whenHandStartedLosesTheRace() = runUnitTest {
        val s = mpScenario(localUserId = MP_LOCAL_USER).start()
        val seats = listOf(mpSeat(0, playerId = MP_LOCAL_USER), mpSeat(1, playerId = "peer"))

        s.serverSnapshot(mpTable(seats = seats, actingSeatIndex = 1, handNumber = 1))
        s.opponentActs(
            action = GameEvent.ActionTaken(
                sequence = 1,
                seatIndex = 1,
                action = PlayerAction.Fold,
                resultingStreetContribution = 0,
            ),
            resultingState = mpTable(
                seats = seats,
                actingSeatIndex = 0,
                handNumber = 1,
                lastSequence = 1,
            ),
        )
        assertTable(s.table) { seatPill(1, "Folded") }

        // The next hand's snapshot can land before its HandStarted event clears
        // the pills (the two ride unordered flows). The stale "Folded" badge must
        // not survive into hand 2 (GAME-33).
        s.serverSnapshot(mpTable(seats = seats, actingSeatIndex = 0, handNumber = 2, lastSequence = 5))

        assertTable(s.table) {
            handNumber(2)
            noSeatPill(1)
        }
    }

    @Test
    fun addFriend_sendsRequest_andFlipsSeatToSent() = runUnitTest {
        val s = mpScenario().start()
        s.serverSnapshot(
            mpTable(
                seats = listOf(
                    mpSeat(0, playerId = MP_LOCAL_USER, displayName = "Alice"),
                    mpSeat(1, playerId = "peer", displayName = "Bob"),
                ),
                actingSeatIndex = 0,
            ),
        )

        s.vm.takeAction(PlayPokerAction.AddFriend("peer"))

        assertEquals(listOf("peer"), s.friendRepository.sentTo)
        assertTrue("peer" in s.vm.state.friendRequestSentIds)
    }

    @Test
    fun addFriend_rejectedByServer_unflipsSentState() = runUnitTest {
        val s = mpScenario().start()
        s.friendRepository.nextResult =
            com.dangerfield.cards.libraries.social.SendFriendRequestResult.NotPlayedWith
        s.serverSnapshot(
            mpTable(
                seats = listOf(
                    mpSeat(0, playerId = MP_LOCAL_USER, displayName = "Alice"),
                    mpSeat(1, playerId = "peer", displayName = "Bob"),
                ),
                actingSeatIndex = 0,
            ),
        )

        s.vm.takeAction(PlayPokerAction.AddFriend("peer"))

        assertEquals(listOf("peer"), s.friendRepository.sentTo)
        assertFalse("peer" in s.vm.state.friendRequestSentIds)
    }

    @Test
    fun addFriend_isIdempotent_onDoubleTap() = runUnitTest {
        val s = mpScenario().start()
        s.serverSnapshot(
            mpTable(
                seats = listOf(
                    mpSeat(0, playerId = MP_LOCAL_USER, displayName = "Alice"),
                    mpSeat(1, playerId = "peer", displayName = "Bob"),
                ),
                actingSeatIndex = 0,
            ),
        )

        s.vm.takeAction(PlayPokerAction.AddFriend("peer"))
        s.vm.takeAction(PlayPokerAction.AddFriend("peer"))

        assertEquals(listOf("peer"), s.friendRepository.sentTo)
    }

    @Test
    fun submitThatGetsNoAck_surfacesTimedOutHint_notSilentPause() = runUnitTest {
        val s = mpScenario().start()
        s.serverSnapshot(
            mpTable(
                seats = listOf(mpSeat(0, playerId = MP_LOCAL_USER), mpSeat(1, playerId = "peer")),
                actingSeatIndex = 0,
                currentBetThisStreet = 10,
            ),
        )

        // The server never acks — the submit times out after INTENT_TIMEOUT_MS.
        s.iSubmitAndLetTimeOut(PlayerIntent.Fold(seatIndex = 0))

        assertTrue(
            s.events.events.contains(PlayPokerEvent.IntentFeedback(IntentFeedbackKind.TimedOut)),
            "a submit that never acks must surface a timed-out hint, not a dead pause; got ${s.events.events}",
        )
    }

    @Test
    fun submitRejectedByServer_surfacesRejectedHint() = runUnitTest {
        val s = mpScenario().start()
        s.serverSnapshot(
            mpTable(
                seats = listOf(mpSeat(0, playerId = MP_LOCAL_USER), mpSeat(1, playerId = "peer")),
                actingSeatIndex = 0,
                currentBetThisStreet = 10,
            ),
        )

        s.iSubmitAndAck(PlayerIntent.Fold(seatIndex = 0), accepted = false, error = "not your turn")

        assertTrue(
            s.events.events.contains(PlayPokerEvent.IntentFeedback(IntentFeedbackKind.Rejected)),
            "a rejected submit must surface a not-allowed hint; got ${s.events.events}",
        )
    }

    @Test
    fun nextHandRefused_emitsNextHandUnavailable() = runUnitTest {
        val s = mpScenario().start()
        s.serverSnapshot(
            mpTable(
                seats = listOf(
                    mpSeat(0, playerId = MP_LOCAL_USER, stack = 2_000),
                    mpSeat(1, playerId = "peer", stack = 0),
                ),
                actingSeatIndex = null,
                street = BettingRound.Complete,
            ),
        )

        // Heads-up, the opponent busted to 0 with no rebuy — the server refuses
        // the winner's "next hand" tap with the canonical can't-deal reason.
        s.serverRefusesNextHand(error = "not enough players with chips for next hand")

        assertTrue(
            s.events.events.contains(PlayPokerEvent.NextHandUnavailable),
            "a genuine can't-deal refusal must surface NextHandUnavailable so the tap isn't a silent no-op; got ${s.events.events}",
        )
    }

    @Test
    fun nextHandRefused_transientRace_emitsResyncing_notRebuyToast() = runUnitTest {
        // MP-22: a "current hand not complete" refusal (a stale-snapshot race
        // after the user backgrounded) must NOT show the terminal rebuy copy —
        // it resyncs off the live snapshot stream instead.
        val s = mpScenario().start()
        s.serverSnapshot(
            mpTable(
                seats = listOf(
                    mpSeat(0, playerId = MP_LOCAL_USER, stack = 2_000),
                    mpSeat(1, playerId = "peer", stack = 1_000),
                ),
                actingSeatIndex = null,
                street = BettingRound.Complete,
            ),
        )

        s.serverRefusesNextHand(error = "current hand not complete")

        assertTrue(
            s.events.events.contains(PlayPokerEvent.NextHandResyncing),
            "a transient refusal must surface NextHandResyncing; got ${s.events.events}",
        )
        assertTrue(
            !s.events.events.contains(PlayPokerEvent.NextHandUnavailable),
            "a transient refusal must NOT surface the terminal rebuy toast; got ${s.events.events}",
        )
    }

    @Test
    fun reconnectFailed_isTerminal_firesRoomClosedExit() = runUnitTest {
        val s = mpScenario().start()
        s.serverSnapshot(
            mpTable(
                seats = listOf(mpSeat(0, playerId = MP_LOCAL_USER), mpSeat(1, playerId = "peer")),
                actingSeatIndex = 1,
            ),
        )

        // The socket gave up after repeated half-open reconnects — terminal, the
        // screen must pop rather than spin on the reconnecting banner forever.
        s.serverConnection(RoomConnection.Closed(ClosedReason.ReconnectFailed))

        assertTrue(
            s.events.events.contains(PlayPokerEvent.RoomClosed(ClosedReason.ReconnectFailed)),
            "ReconnectFailed is terminal and must fan out a RoomClosed exit; got ${s.events.events}",
        )
    }

    @Test
    fun midGameJoiner_waitsToBeDealtIn_thenSeatsOnNextHandSnapshot() = runUnitTest {
        val s = mpScenario(localUserId = "joiner").start()

        // Joined mid-hand: the snapshot has no seat for the local user, so they
        // spectate with a "dealt in next hand" notice rather than waiting forever.
        s.serverSnapshot(
            mpTable(
                seats = listOf(mpSeat(0, playerId = "p1"), mpSeat(1, playerId = "p2")),
                actingSeatIndex = 0,
            ),
        )
        assertTrue(
            s.table.waitingToBeDealtIn,
            "a seatless mid-game joiner must show the waiting-to-be-dealt-in notice",
        )

        // The next-hand snapshot seats them — the notice clears and it's a real seat.
        s.serverSnapshot(
            mpTable(
                seats = listOf(
                    mpSeat(0, playerId = "p1"),
                    mpSeat(1, playerId = "p2"),
                    mpSeat(2, playerId = "joiner"),
                ),
                actingSeatIndex = 2,
                handNumber = 2,
            ),
        )
        assertFalse(
            s.table.waitingToBeDealtIn,
            "once dealt in, the joiner is seated and the notice clears",
        )
        assertEquals(2, s.table.seats.single { it.isHuman }.index)
    }

    /**
     * PROG-13: a real-chip MP hand that finishes without the local player
     * busting shows its result on the felt (leave-with-winnings countdown), not
     * in a dialog — so an achievement earned there has no at-table reveal. It
     * must be banked for a Home celebration instead of silently vanishing.
     */
    @Test
    fun mpAchievementEarnedWithoutBust_queuesForHomeCelebration() = runUnitTest {
        val s = mpScenario(localUserId = MP_LOCAL_USER)
            .withEarnedAchievements(listOf(earnedAchievement(AchievementId.HANDS_10)))
            .start()
        val board = cards("Ah Kd 7c 2s 9h")

        // A finished heads-up hand the local player won — real chips, both seats
        // still have a stack, so no bust dialog and no showdown popup.
        s.serverSnapshot(
            mpTable(
                seats = listOf(
                    mpSeat(0, playerId = MP_LOCAL_USER, stack = 1_400, holeCards = cards("As Ad")),
                    mpSeat(1, playerId = "peer", stack = 600, holeCards = cards("Kh Kc")),
                ),
                actingSeatIndex = null,
                street = BettingRound.Complete,
                community = board,
            ),
        )
        s.serverEvent(
            GameEvent.HandEnded(
                sequence = 5,
                winners = listOf(HandWinner(seatIndex = 0, amount = 800, handRank = null, byFold = false)),
                board = board,
                revealedHoleCards = mapOf(0 to cards("As Ad"), 1 to cards("Kh Kc")),
            ),
        )

        assertTrue(s.vm.state.realChipsAtStake, "two humans → a real-chip table with no at-table reveal")
        assertEquals(
            listOf(AchievementId.HANDS_10.name),
            s.appCache.get().pendingHomeAchievementIds,
            "an unsurfaced real-chip MP unlock must queue for a Home celebration",
        )
    }

    /**
     * PROG-13 no-double-fire: a bust is the one real-chip case with an inline
     * surface — [MultiplayerBustDialog] shows the unlocks — so they must NOT also
     * queue for Home, or the player sees the same celebration twice.
     */
    @Test
    fun mpAchievementEarnedOnBust_shownInline_notQueuedForHome() = runUnitTest {
        val s = mpScenario(localUserId = MP_LOCAL_USER)
            .withEarnedAchievements(listOf(earnedAchievement(AchievementId.HANDS_10)))
            .start()
        val board = cards("Ah Kd 7c 2s 9h")

        s.serverSnapshot(
            mpTable(
                seats = listOf(
                    mpSeat(0, playerId = MP_LOCAL_USER, stack = 0, holeCards = cards("Qs Qd")),
                    mpSeat(1, playerId = "peer", stack = 2_000, holeCards = cards("As Ad")),
                ),
                actingSeatIndex = null,
                street = BettingRound.Complete,
                community = board,
            ),
        )
        s.serverEvent(
            GameEvent.HandEnded(
                sequence = 7,
                winners = listOf(HandWinner(seatIndex = 1, amount = 2_000, handRank = null, byFold = false)),
                board = board,
                revealedHoleCards = mapOf(0 to cards("Qs Qd"), 1 to cards("As Ad")),
            ),
        )

        assertEquals(
            listOf(AchievementId.HANDS_10),
            s.vm.state.recentlyEarned.map { it.achievement.id },
            "the bust dialog surfaces the unlock inline",
        )
        assertTrue(
            s.appCache.get().pendingHomeAchievementIds.isEmpty(),
            "a bust already shows the unlock inline, so it must not also queue for Home",
        )
    }

    /** Silenced pop-ups suppress the at-table reveal AND the queued Home celebration. */
    @Test
    fun mpAchievementEarned_withPopupsSilenced_queuesNothing() = runUnitTest {
        val s = mpScenario(localUserId = MP_LOCAL_USER)
            .withAppData(AppData(showAchievementPopups = false))
            .withEarnedAchievements(listOf(earnedAchievement(AchievementId.HANDS_10)))
            .start()
        val board = cards("Ah Kd 7c 2s 9h")

        s.serverSnapshot(
            mpTable(
                seats = listOf(
                    mpSeat(0, playerId = MP_LOCAL_USER, stack = 1_400, holeCards = cards("As Ad")),
                    mpSeat(1, playerId = "peer", stack = 600, holeCards = cards("Kh Kc")),
                ),
                actingSeatIndex = null,
                street = BettingRound.Complete,
                community = board,
            ),
        )
        s.serverEvent(
            GameEvent.HandEnded(
                sequence = 5,
                winners = listOf(HandWinner(seatIndex = 0, amount = 800, handRank = null, byFold = false)),
                board = board,
                revealedHoleCards = mapOf(0 to cards("As Ad"), 1 to cards("Kh Kc")),
            ),
        )

        assertTrue(
            s.appCache.get().pendingHomeAchievementIds.isEmpty(),
            "a silenced session enqueues nothing, matching the muted at-table behaviour",
        )
    }

    // ---------- Rebuy (MP-38) ----------

    @Test
    fun publicBotBust_refreshesTheWallet_guardsStaleTaps_andWaitsForApprovalAfterTopUp() = runUnitTest {
        val s = mpScenario().start(isPublicTable = true)
        s.chipsRepository.emit(4_999)
        s.chipsRepository.creditOnNextSync = -1_000
        val busted = mpTable(
            seats = listOf(
                mpSeat(0, playerId = MP_LOCAL_USER, stack = 0),
                mpSeat(1, playerId = "bot", stack = 2_000, isBot = true),
            ),
            actingSeatIndex = null,
            street = BettingRound.Complete,
        )
        s.serverSnapshot(busted)
        assertEquals(3_999L, s.vm.state.chipBalance)
        s.iTapRebuy()
        s.chipsRepository.emit(4_000)
        s.serverSnapshot(busted.copy(lastSequence = 2))
        assertEquals(1, s.chipsRepository.syncCount)
        assertTrue(s.sentFrames().none { it is ClientFrame.Rebuy })

        s.iTapRebuy(times = 5)
        s.chipsRepository.creditOnNextSync = -1_000
        s.serverAcksRebuy()
        assertEquals(1, s.sentFrames().count { it is ClientFrame.Rebuy })
        assertEquals(3_000L, s.vm.state.chipBalance)
        assertTrue(s.vm.state.rebuyInFlight)
        s.serverSnapshot(busted.copy(lastSequence = 3, seats = busted.seats.map { it.copy(stack = 1_000) }))
        assertFalse(s.vm.state.rebuyInFlight)
        s.iTapRebuy()
        assertEquals(1, s.sentFrames().count { it is ClientFrame.Rebuy })
    }

    @Test
    fun publicBotBust_unknownBalance_canRetryAndRecoverFromServerRefusal() = runUnitTest {
        val s = mpScenario().start(isPublicTable = true)
        s.chipsRepository.emit(null)
        s.serverSnapshot(
            mpTable(
                seats = listOf(
                    mpSeat(0, playerId = MP_LOCAL_USER, stack = 0),
                    mpSeat(1, playerId = "bot", stack = 2_000, isBot = true),
                ),
                actingSeatIndex = null,
                street = BettingRound.Complete,
            ),
        )
        assertEquals(RebuyBalanceCheck.Failed, s.vm.state.rebuyBalanceCheck)
        s.iTapRebuy()
        assertTrue(s.sentFrames().none { it is ClientFrame.Rebuy })
        s.chipsRepository.creditOnNextSync = 4_000
        s.vm.takeAction(PlayPokerAction.CheckRebuyBalance)
        s.iTapRebuy()
        s.chipsRepository.creditOnNextSync = -1
        s.serverAcksRebuy(accepted = false, error = "below entry bar")
        assertEquals(3_999L, s.vm.state.chipBalance)
        assertFalse(s.vm.state.rebuyInFlight)
        s.iTapRebuy()
        assertEquals(1, s.sentFrames().count { it is ClientFrame.Rebuy })
    }

    @Test
    fun mashingRebuy_sendsOneFrame() = runUnitTest {
        // Prod, 14 days: 10 accepted rebuys and 131 `seat is not busted`
        // rejections behind them — roughly thirteen doomed intents per real
        // rebuy. The tap showed no sign of having landed for a whole round-trip,
        // so players kept tapping.
        val s = bustedLocalPlayer()

        s.iTapRebuy(times = 5)

        assertEquals(
            1,
            s.sentFrames().filterIsInstance<ClientFrame.Rebuy>().size,
            "the seat can only be bought back once, so only one intent may reach the wire",
        )
    }

    @Test
    fun rebuyInFlight_isSet_soTheCtaCanShowItHeardTheTap() = runUnitTest {
        val s = bustedLocalPlayer()

        s.iTapRebuy()

        assertTrue(s.vm.state.rebuyInFlight, "the CTA reads this to disable itself and show progress")
    }

    @Test
    fun rebuyStaysGuarded_afterTheServerAccepts_untilTheRefilledSeatArrives() = runUnitTest {
        // The dialog is still up between the ack and the refilled snapshot. If
        // the guard lifted on the ack, a tap in that window would send a second
        // intent the server can only refuse.
        val s = bustedLocalPlayer()
        s.iTapRebuy()
        s.serverAcksRebuy(accepted = true)

        s.iTapRebuy(times = 3)

        assertEquals(1, s.sentFrames().filterIsInstance<ClientFrame.Rebuy>().size)
        assertTrue(s.vm.state.rebuyInFlight)
    }

    @Test
    fun refilledSeat_clearsTheGuard_soALaterBustCanRebuyAgain() = runUnitTest {
        val s = bustedLocalPlayer()
        s.iTapRebuy()
        s.serverAcksRebuy(accepted = true)

        s.serverSnapshot(
            mpTable(
                seats = listOf(
                    mpSeat(0, playerId = MP_LOCAL_USER, stack = 1_000),
                    mpSeat(1, playerId = "peer", stack = 1_000),
                ),
                actingSeatIndex = 0,
                handNumber = 2,
            ),
        )

        assertFalse(s.vm.state.rebuyInFlight, "the seat has chips again — the guard has nothing left to guard")
    }

    @Test
    fun refusedRebuy_reArmsTheCta_soAPlayerWhoTopsUpCanRetry() = runUnitTest {
        val s = bustedLocalPlayer()
        s.iTapRebuy()

        s.serverAcksRebuy(accepted = false, error = "insufficient chips")

        assertFalse(s.vm.state.rebuyInFlight, "nothing was bought, so the button must come back")
        s.iTapRebuy()
        assertEquals(2, s.sentFrames().filterIsInstance<ClientFrame.Rebuy>().size, "the retry goes through")
    }

    /** Heads-up table where the local player has just busted and the hand is over. */
    private suspend fun TestScope.bustedLocalPlayer(): RunningMpScenario {
        val s = mpScenario(localUserId = MP_LOCAL_USER).start()
        s.serverSnapshot(
            mpTable(
                seats = listOf(
                    mpSeat(0, playerId = MP_LOCAL_USER, stack = 0),
                    mpSeat(1, playerId = "peer", stack = 2_000),
                ),
                actingSeatIndex = null,
                street = BettingRound.Complete,
            ),
        )
        return s
    }

    private fun earnedAchievement(id: AchievementId): EarnedAchievement =
        EarnedAchievement(achievement = AllAchievementsById.getValue(id), earnedAtEpochMs = 0L)

    private fun member(userId: String, isBot: Boolean = false): RoomMember = RoomMember(
        userId = userId,
        displayName = userId,
        seatIndex = 0,
        joinedAtEpochMs = 0L,
        isConnected = true,
        isBot = isBot,
    )

    private fun roomWith(vararg members: RoomMember): Room = Room(
        code = "ABCDEF",
        hostUserId = MP_LOCAL_USER,
        createdAtEpochMs = 0L,
        maxSeats = 6,
        status = RoomStatus.Playing,
        members = members.toList(),
    )

    private fun sampleRoom(): Room = Room(
        code = "ABCDEF",
        hostUserId = "host",
        createdAtEpochMs = 0L,
        maxSeats = 6,
        status = RoomStatus.Playing,
        members = emptyList(),
    )
}
