package com.dangerfield.cards.server.routes

import com.dangerfield.cards.libraries.bots.BotDifficulty
import com.dangerfield.cards.libraries.gameplay.BettingRound
import com.dangerfield.cards.libraries.gameplay.GameState
import com.dangerfield.cards.libraries.gameplay.HandParticipation
import com.dangerfield.cards.libraries.gameplay.PlayerIntent
import com.dangerfield.cards.libraries.gameplay.Seat
import com.dangerfield.cards.libraries.gameplay.SeatStatus
import com.dangerfield.cards.server.data.createOrFail
import com.dangerfield.cards.server.domain.MatchmakingResult
import com.dangerfield.cards.server.domain.Room
import com.dangerfield.cards.server.domain.RoomService
import com.dangerfield.cards.server.domain.SYSTEM_HOST_USER_ID
import com.dangerfield.cards.server.domain.UserId
import com.dangerfield.cards.server.domain.Wallet
import kotlinx.coroutines.test.runTest
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * End-to-end tests for the **gameplay** leg of the per-room WebSocket —
 * Round 4 of [docs/testing-plan.md]. [RoomSocketRoutesTest] covers the
 * lobby / presence / reconnect flow; [GameSessionTest] +
 * [com.cards.server.game.GameSessionRegistryIntegrationTest] cover the
 * session/registry in isolation. Nothing exercised the plumbing
 * *between* the WS route and the registry — the wire-level decode →
 * dispatch → per-recipient broadcast cycle — which is where wire
 * regressions hide.
 *
 * Each test brings up a real Ktor server with a real
 * [DefaultGameSessionRegistry] and drives it through real client
 * sockets sending real [RoomClientFrame] bytes.
 *
 * What we pin:
 *  - `StartHand` from the host applies to the engine + broadcasts a
 *    `GameStateSnapshot`; from a non-host it's rejected with an
 *    `IntentAck(accepted=false)` and no session is created.
 *  - A second `StartHand` while a hand is in progress is rejected.
 *  - `SubmitIntent` (valid) applies + broadcasts; (out-of-turn) is
 *    rejected and leaves engine state untouched; (duplicate nonce) is
 *    idempotently accepted without re-applying.
 *  - `RequestNextHand` from any seated player (not just the host)
 *    advances to the next hand.
 *  - `GameStateSnapshot` is scrubbed per recipient — the viewer sees
 *    their own hole cards, never an opponent's.
 *  - `GameEventOccurred` frames carry monotonically increasing
 *    sequence numbers.
 *  - A socket dropping mid-hand doesn't stall the engine — the other
 *    seat's action still processes.
 *
 * NOT covered here: engine rule correctness (`:libraries:gameplay`),
 * reconnect/hydration (covered in [RoomSocketRoutesTest]), and the
 * client-side frame projection ([RemotePokerSessionTest]).
 *
 * Server bring-up, auth, the client socket wrapper and the order-
 * independent frame readers all live in [RoomSocketTestClient] /
 * [withRoomSocketTestApp] (see RoomSocketTestSupport.kt).
 */
class RoomSocketGameplayRoutesTest {

    private val host = UserId(UUID.fromString("11111111-1111-1111-1111-111111111111"))
    private val alice = UserId(UUID.fromString("22222222-2222-2222-2222-222222222222"))
    private val carol = UserId(UUID.fromString("33333333-3333-3333-3333-333333333333"))

    // ===================================================================
    // StartHand
    // ===================================================================

    @Test
    fun startHand_fromHost_acksAccepted_andBroadcastsGameStateSnapshot() = runTest {
        val rooms = newRoomService()
        val room = rooms.createOrFail(host, "Host", maxSeats = 4)
        rooms.join(room.code, alice, "Alice")

        withRoomSocketTestApp(rooms) { client ->
            val socket = client.connect(room.code, host)
            try {
                socket.drainSnapshot()
                socket.sendFrame(RoomClientFrame.StartHand(clientNonce = "start-1"))

                val ack = socket.receiveUntilAck("start-1")
                assertTrue(ack.accepted, "host start should be accepted; error=${ack.error}")

                val snapshot = socket.receiveUntilGameState()
                assertEquals(1, snapshot.state.handNumber)
                assertEquals(2, snapshot.state.seats.size)
            } finally {
                socket.closeQuietly()
            }
        }
    }

    @Test
    fun startHand_fromNonHost_isRejected_andNoSessionCreated() = runTest {
        val rooms = newRoomService()
        val room = rooms.createOrFail(host, "Host", maxSeats = 4)
        rooms.join(room.code, alice, "Alice")
        val registry = newRegistry()

        withRoomSocketTestApp(rooms, registry) { client ->
            // The host's socket must be open: authority follows the *effective*
            // host (first connected human, Room.wieldsHostPowers — ROOM-16), so
            // with the host offline alice would legitimately hold host powers
            // and her start would be accepted.
            val hostSocket = client.connect(room.code, host)
            val socket = client.connect(room.code, alice)
            try {
                hostSocket.drainSnapshot()
                socket.drainSnapshot()
                socket.sendFrame(RoomClientFrame.StartHand(clientNonce = "nh-1"))

                val ack = socket.receiveUntilAck("nh-1")
                assertTrue(!ack.accepted, "non-host start must be rejected")
                assertTrue(
                    ack.error?.contains("host") == true,
                    "rejection should explain host-gating; was '${ack.error}'",
                )
                // Defense-in-depth: the engine never started.
                assertNull(registry.peek(room.code), "no session should exist after a rejected start")
            } finally {
                socket.closeQuietly()
                hostSocket.closeQuietly()
            }
        }
    }

    @Test
    fun startHand_whenHandInProgress_isRejected() = runTest {
        val rooms = newRoomService()
        val room = rooms.createOrFail(host, "Host", maxSeats = 4)
        rooms.join(room.code, alice, "Alice")

        withRoomSocketTestApp(rooms) { client ->
            val socket = client.connect(room.code, host)
            try {
                socket.drainSnapshot()
                socket.sendFrame(RoomClientFrame.StartHand(clientNonce = "s1"))
                assertTrue(socket.receiveUntilAck("s1").accepted)
                socket.receiveUntilGameState() // hand is now live

                socket.sendFrame(RoomClientFrame.StartHand(clientNonce = "s2"))
                val ack = socket.receiveUntilAck("s2")
                assertTrue(!ack.accepted, "second start mid-hand must be rejected")
                assertTrue(
                    ack.error?.contains("progress") == true,
                    "rejection should explain a hand is already running; was '${ack.error}'",
                )
            } finally {
                socket.closeQuietly()
            }
        }
    }

    // ===================================================================
    // SubmitIntent
    // ===================================================================

    @Test
    fun submitIntent_validFold_isAccepted_andBroadcastsCompletedHand() = runTest {
        val rooms = newRoomService()
        val room = rooms.createOrFail(host, "Host", maxSeats = 4)
        rooms.join(room.code, alice, "Alice")

        withRoomSocketTestApp(rooms) { client ->
            val hostSocket = client.connect(room.code, host)
            val aliceSocket = client.connect(room.code, alice)
            try {
                hostSocket.drainSnapshot()
                aliceSocket.drainSnapshot()

                hostSocket.sendFrame(RoomClientFrame.StartHand(clientNonce = "s"))
                assertTrue(hostSocket.receiveUntilAck("s").accepted)
                val opening = hostSocket.receiveUntilGameState()

                // Act as whichever seat the engine put on the button —
                // heads-up the first actor varies with the shuffle.
                val actingSeat = opening.state.actingSeatIndex!!
                val actorUser = opening.state.seats.first { it.index == actingSeat }.playerId!!
                val actorSocket = if (actorUser == host.value.toString()) hostSocket else aliceSocket

                actorSocket.sendFrame(
                    RoomClientFrame.SubmitIntent(
                        intent = PlayerIntent.Fold(seatIndex = actingSeat),
                        clientNonce = "fold-1",
                    ),
                )
                assertTrue(actorSocket.receiveUntilAck("fold-1").accepted)

                // Heads-up fold ends the hand; a Complete snapshot fans out.
                val completed = actorSocket.receiveUntilGameState { it.street == BettingRound.Complete }
                assertEquals(BettingRound.Complete, completed.state.street)
            } finally {
                hostSocket.closeQuietly()
                aliceSocket.closeQuietly()
            }
        }
    }

    @Test
    fun submitIntent_outOfTurn_isRejected_andStateUnchanged() = runTest {
        val rooms = newRoomService()
        val room = rooms.createOrFail(host, "Host", maxSeats = 4)
        rooms.join(room.code, alice, "Alice")
        val registry = newRegistry()

        withRoomSocketTestApp(rooms, registry) { client ->
            val hostSocket = client.connect(room.code, host)
            val aliceSocket = client.connect(room.code, alice)
            try {
                hostSocket.drainSnapshot()
                aliceSocket.drainSnapshot()
                hostSocket.sendFrame(RoomClientFrame.StartHand(clientNonce = "s"))
                assertTrue(hostSocket.receiveUntilAck("s").accepted)
                val opening = hostSocket.receiveUntilGameState()

                val actingSeat = opening.state.actingSeatIndex!!
                val idleSeat = opening.state.seats.first { it.index != actingSeat }
                val idleUser = idleSeat.playerId!!
                val idleSocket = if (idleUser == host.value.toString()) hostSocket else aliceSocket
                val before = registry.peek(room.code)!!.state.value!!

                idleSocket.sendFrame(
                    RoomClientFrame.SubmitIntent(
                        intent = PlayerIntent.Fold(seatIndex = idleSeat.index),
                        clientNonce = "oot-1",
                    ),
                )
                val ack = idleSocket.receiveUntilAck("oot-1")
                assertTrue(!ack.accepted, "an out-of-turn fold must be rejected")
                assertTrue(
                    ack.error?.contains("turn") == true,
                    "rejection should explain it's not their turn; was '${ack.error}'",
                )

                val after = registry.peek(room.code)!!.state.value!!
                assertEquals(before.street, after.street, "rejected intent must not advance the street")
                assertEquals(
                    before.actingSeatIndex,
                    after.actingSeatIndex,
                    "rejected intent must not move the action",
                )
                assertEquals(before.handNumber, after.handNumber)
            } finally {
                hostSocket.closeQuietly()
                aliceSocket.closeQuietly()
            }
        }
    }

    @Test
    fun submitIntent_duplicateNonce_isAcceptedTwice_butAppliedOnce() = runTest {
        val rooms = newRoomService()
        val room = rooms.createOrFail(host, "Host", maxSeats = 4)
        rooms.join(room.code, alice, "Alice")
        val registry = newRegistry()

        withRoomSocketTestApp(rooms, registry) { client ->
            val hostSocket = client.connect(room.code, host)
            val aliceSocket = client.connect(room.code, alice)
            try {
                hostSocket.drainSnapshot()
                aliceSocket.drainSnapshot()
                hostSocket.sendFrame(RoomClientFrame.StartHand(clientNonce = "s"))
                assertTrue(hostSocket.receiveUntilAck("s").accepted)
                val opening = hostSocket.receiveUntilGameState()

                val actingSeat = opening.state.actingSeatIndex!!
                val actorUser = opening.state.seats.first { it.index == actingSeat }.playerId!!
                val actorSocket = if (actorUser == host.value.toString()) hostSocket else aliceSocket
                val foldFrame = RoomClientFrame.SubmitIntent(
                    intent = PlayerIntent.Fold(seatIndex = actingSeat),
                    clientNonce = "dup",
                )

                actorSocket.sendFrame(foldFrame)
                assertTrue(actorSocket.receiveUntilAck("dup").accepted)
                actorSocket.receiveUntilGameState { it.street == BettingRound.Complete }
                val afterFirst = registry.peek(room.code)!!.state.value!!

                // Resubmit the same nonce — server dedupe returns Accepted
                // without re-running the engine.
                actorSocket.sendFrame(foldFrame)
                val secondAck = actorSocket.receiveUntilAck("dup")
                assertTrue(secondAck.accepted, "a duplicate nonce stays idempotently accepted")

                val afterSecond = registry.peek(room.code)!!.state.value!!
                assertEquals(
                    afterFirst.handNumber,
                    afterSecond.handNumber,
                    "duplicate intent must not advance the hand",
                )
                assertEquals(BettingRound.Complete, afterSecond.street)
            } finally {
                hostSocket.closeQuietly()
                aliceSocket.closeQuietly()
            }
        }
    }

    // ===================================================================
    // RequestNextHand
    // ===================================================================

    @Test
    fun requestNextHand_fromNonHost_advancesToNextHand() = runTest {
        val rooms = newRoomService()
        val room = rooms.createOrFail(host, "Host", maxSeats = 4)
        rooms.join(room.code, alice, "Alice")

        withRoomSocketTestApp(rooms) { client ->
            val hostSocket = client.connect(room.code, host)
            val aliceSocket = client.connect(room.code, alice)
            try {
                hostSocket.drainSnapshot()
                aliceSocket.drainSnapshot()
                hostSocket.sendFrame(RoomClientFrame.StartHand(clientNonce = "s"))
                assertTrue(hostSocket.receiveUntilAck("s").accepted)
                val opening = hostSocket.receiveUntilGameState()

                // Complete hand one by folding the actor.
                val actingSeat = opening.state.actingSeatIndex!!
                val actorUser = opening.state.seats.first { it.index == actingSeat }.playerId!!
                val actorSocket = if (actorUser == host.value.toString()) hostSocket else aliceSocket
                actorSocket.sendFrame(
                    RoomClientFrame.SubmitIntent(PlayerIntent.Fold(seatIndex = actingSeat), "fold-1"),
                )
                assertTrue(actorSocket.receiveUntilAck("fold-1").accepted)
                actorSocket.receiveUntilGameState { it.street == BettingRound.Complete }

                // The non-host (Alice) advances — there's no host gate on
                // requestNextHand.
                aliceSocket.sendFrame(RoomClientFrame.RequestNextHand(clientNonce = "next-1"))
                assertTrue(aliceSocket.receiveUntilAck("next-1").accepted)

                val secondHand = aliceSocket.receiveUntilGameState { it.handNumber == 2 }
                assertEquals(2, secondHand.state.handNumber)
                assertEquals(BettingRound.Preflop, secondHand.state.street)
            } finally {
                hostSocket.closeQuietly()
                aliceSocket.closeQuietly()
            }
        }
    }

    // ===================================================================
    // Broadcast contract — scrubbing + sequencing
    // ===================================================================

    @Test
    fun gameStateSnapshot_isScrubbedPerRecipient() = runTest {
        val rooms = newRoomService()
        val room = rooms.createOrFail(host, "Host", maxSeats = 4)
        rooms.join(room.code, alice, "Alice")

        withRoomSocketTestApp(rooms) { client ->
            val hostSocket = client.connect(room.code, host)
            try {
                hostSocket.drainSnapshot()
                hostSocket.sendFrame(RoomClientFrame.StartHand(clientNonce = "s"))
                assertTrue(hostSocket.receiveUntilAck("s").accepted)

                val snapshot = hostSocket.receiveUntilGameState().state
                val mySeat = snapshot.seats.single { it.playerId == host.value.toString() }
                val opponentSeat = snapshot.seats.single { it.playerId == alice.value.toString() }

                assertEquals(2, mySeat.holeCards.size, "viewer must see their own two hole cards")
                assertTrue(
                    opponentSeat.holeCards.isEmpty(),
                    "preflop opponent hole cards must be scrubbed for the viewer",
                )
            } finally {
                hostSocket.closeQuietly()
            }
        }
    }

    @Test
    fun gameEventOccurred_carriesMonotonicSequence() = runTest {
        val rooms = newRoomService()
        val room = rooms.createOrFail(host, "Host", maxSeats = 4)
        rooms.join(room.code, alice, "Alice")

        withRoomSocketTestApp(rooms) { client ->
            val hostSocket = client.connect(room.code, host)
            try {
                hostSocket.drainSnapshot()
                hostSocket.sendFrame(RoomClientFrame.StartHand(clientNonce = "s"))
                assertTrue(hostSocket.receiveUntilAck("s").accepted)

                // The opening burst (HandStarted, blinds, …) is several
                // events — collect a few and assert strict monotonicity.
                val seqs = buildList {
                    repeat(3) { add(hostSocket.receiveUntilEvent().seq) }
                }
                assertEquals(
                    seqs.sorted(),
                    seqs,
                    "event sequences must arrive non-decreasing; got $seqs",
                )
                assertEquals(
                    seqs.toSet().size,
                    seqs.size,
                    "event sequences must be distinct; got $seqs",
                )
            } finally {
                hostSocket.closeQuietly()
            }
        }
    }

    // ===================================================================
    // Resilience
    // ===================================================================

    @Test
    fun socketDisconnect_midHand_engineContinues_forOtherSeat() = runTest {
        val rooms = newRoomService()
        val room = rooms.createOrFail(host, "Host", maxSeats = 4)
        rooms.join(room.code, alice, "Alice")
        val registry = newRegistry()

        withRoomSocketTestApp(rooms, registry) { client ->
            val hostSocket = client.connect(room.code, host)
            val aliceSocket = client.connect(room.code, alice)
            try {
                hostSocket.drainSnapshot()
                aliceSocket.drainSnapshot()
                hostSocket.sendFrame(RoomClientFrame.StartHand(clientNonce = "s"))
                assertTrue(hostSocket.receiveUntilAck("s").accepted)
                val opening = hostSocket.receiveUntilGameState()

                val actingSeat = opening.state.actingSeatIndex!!
                val actingUser = opening.state.seats.first { it.index == actingSeat }.playerId!!
                val idleUser = opening.state.seats.first { it.index != actingSeat }.playerId!!
                val actorSocket = if (actingUser == host.value.toString()) hostSocket else aliceSocket
                val idleSocket = if (idleUser == host.value.toString()) hostSocket else aliceSocket
                val idleUserId = if (idleUser == host.value.toString()) host else alice

                // The non-acting player's socket drops mid-hand.
                idleSocket.closeQuietly()
                awaitDisconnected(rooms, room.code, idleUserId)

                // The acting player's action still processes — the engine
                // isn't bound to any single connection.
                actorSocket.sendFrame(
                    RoomClientFrame.SubmitIntent(PlayerIntent.Fold(seatIndex = actingSeat), "fold-1"),
                )
                assertTrue(
                    actorSocket.receiveUntilAck("fold-1").accepted,
                    "the surviving socket's intent must still be processed",
                )
                assertEquals(BettingRound.Complete, registry.peek(room.code)!!.state.value!!.street)
            } finally {
                hostSocket.closeQuietly()
                aliceSocket.closeQuietly()
            }
        }
    }

    // ===================================================================
    // Rebuy
    // ===================================================================

    /**
     * Inject a hand-Complete state where [bustedUser] has 0 chips and the host
     * still has chips — the window a rebuy acts in. Hydrated over the live
     * session after a real StartHand (which seeds the engine's settings).
     */
    private fun bustedCompleteState(bustedUser: UserId, otherUser: UserId, settings: com.dangerfield.cards.libraries.gameplay.RoomSettings) =
        GameState(
            settings = settings,
            handNumber = 2,
            buttonSeatIndex = 0,
            seats = listOf(
                Seat(
                    index = 0,
                    playerId = otherUser.value.toString(),
                    displayName = "Host",
                    stack = settings.startingStack * 2,
                    seatStatus = SeatStatus.Active,
                    handParticipation = HandParticipation.InHand,
                ),
                Seat(
                    index = 1,
                    playerId = bustedUser.value.toString(),
                    displayName = "Alice",
                    stack = 0,
                    seatStatus = SeatStatus.Active,
                    handParticipation = HandParticipation.Folded,
                ),
            ),
            community = emptyList(),
            street = BettingRound.Complete,
            currentBetThisStreet = 0,
            lastFullRaiseSize = 0,
            actingSeatIndex = null,
            deckRemaining = emptyList(),
        )

    /** A Complete heads-up state where both seats still have chips (so the next
     *  hand keeps both and a queued joiner makes three). */
    private fun completeBothFunded(
        seatA: UserId,
        seatB: UserId,
        settings: com.dangerfield.cards.libraries.gameplay.RoomSettings,
    ) = GameState(
        settings = settings,
        handNumber = 1,
        buttonSeatIndex = 0,
        seats = listOf(
            Seat(
                index = 0,
                playerId = seatA.value.toString(),
                displayName = "Host",
                stack = settings.startingStack,
                seatStatus = SeatStatus.Active,
                handParticipation = HandParticipation.Folded,
            ),
            Seat(
                index = 1,
                playerId = seatB.value.toString(),
                displayName = "Alice",
                stack = settings.startingStack,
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
    )

    @Test
    fun rebuy_withSufficientWallet_acceptsRefillsSeat_andDebitsBuyIn() = runTest {
        val rooms = newRoomService()
        val room = rooms.createOrFail(host, "Host", maxSeats = 4)
        rooms.join(room.code, alice, "Alice")
        val registry = newRegistry()
        val wallets = InMemoryTestWalletRepository()

        withRoomSocketTestApp(rooms, registry, wallets = wallets) { client ->
            val hostSocket = client.connect(room.code, host)
            val aliceSocket = client.connect(room.code, alice)
            try {
                hostSocket.drainSnapshot()
                aliceSocket.drainSnapshot()
                hostSocket.sendFrame(RoomClientFrame.StartHand(clientNonce = "s"))
                assertTrue(hostSocket.receiveUntilAck("s").accepted)
                hostSocket.receiveUntilGameState()

                val buyIn = rooms.find(room.code)!!.settings.startingStack
                registry.peek(room.code)!!.hydrate(
                    bustedCompleteState(alice, host, rooms.find(room.code)!!.settings),
                )
                wallets.setBalance(alice, buyIn)

                aliceSocket.sendFrame(RoomClientFrame.Rebuy(clientNonce = "r1"))
                val ack = aliceSocket.receiveUntilAck("r1")

                assertTrue(ack.accepted, "rebuy with enough chips should be accepted; error=${ack.error}")
                assertEquals(
                    buyIn,
                    registry.peek(room.code)!!.state.value!!.seats.first { it.playerId == alice.value.toString() }.stack,
                    "seat refilled to the buy-in",
                )
                assertEquals(0, wallets.balanceOf(alice), "wallet debited by exactly the buy-in")
                assertTrue(
                    wallets.applyCalls.any { it.delta == -buyIn && it.reason == "mp_rebuy" },
                    "a rebuy debit for the buy-in was applied via escrow",
                )
            } finally {
                hostSocket.closeQuietly()
                aliceSocket.closeQuietly()
            }
        }
    }

    @Test
    fun rebuy_withInsufficientWallet_isRejected_noStackChange_noNetDebit() = runTest {
        val rooms = newRoomService()
        val room = rooms.createOrFail(host, "Host", maxSeats = 4)
        rooms.join(room.code, alice, "Alice")
        val registry = newRegistry()
        val wallets = InMemoryTestWalletRepository()

        withRoomSocketTestApp(rooms, registry, wallets = wallets) { client ->
            val hostSocket = client.connect(room.code, host)
            val aliceSocket = client.connect(room.code, alice)
            try {
                hostSocket.drainSnapshot()
                aliceSocket.drainSnapshot()
                hostSocket.sendFrame(RoomClientFrame.StartHand(clientNonce = "s"))
                assertTrue(hostSocket.receiveUntilAck("s").accepted)
                hostSocket.receiveUntilGameState()

                val buyIn = rooms.find(room.code)!!.settings.startingStack
                registry.peek(room.code)!!.hydrate(
                    bustedCompleteState(alice, host, rooms.find(room.code)!!.settings),
                )
                wallets.setBalance(alice, buyIn - 1)

                aliceSocket.sendFrame(RoomClientFrame.Rebuy(clientNonce = "r1"))
                val ack = aliceSocket.receiveUntilAck("r1")

                assertFalse(ack.accepted, "rebuy must be rejected when the wallet can't cover the buy-in")
                assertTrue(ack.error?.contains("insufficient", ignoreCase = true) == true, "error: ${ack.error}")
                assertEquals(
                    0,
                    registry.peek(room.code)!!.state.value!!.seats.first { it.playerId == alice.value.toString() }.stack,
                    "seat stays busted",
                )
                assertEquals(buyIn - 1, wallets.balanceOf(alice), "balance unchanged — no debit committed")
            } finally {
                hostSocket.closeQuietly()
                aliceSocket.closeQuietly()
            }
        }
    }

    @Test
    fun rebuy_whenHandInProgress_isRejected() = runTest {
        val rooms = newRoomService()
        val room = rooms.createOrFail(host, "Host", maxSeats = 4)
        rooms.join(room.code, alice, "Alice")
        val registry = newRegistry()
        val wallets = InMemoryTestWalletRepository()

        withRoomSocketTestApp(rooms, registry, wallets = wallets) { client ->
            val hostSocket = client.connect(room.code, host)
            val aliceSocket = client.connect(room.code, alice)
            try {
                hostSocket.drainSnapshot()
                aliceSocket.drainSnapshot()
                hostSocket.sendFrame(RoomClientFrame.StartHand(clientNonce = "s"))
                assertTrue(hostSocket.receiveUntilAck("s").accepted)
                hostSocket.receiveUntilGameState() // hand is live (not Complete)

                wallets.setBalance(alice, rooms.find(room.code)!!.settings.startingStack)
                aliceSocket.sendFrame(RoomClientFrame.Rebuy(clientNonce = "r1"))
                val ack = aliceSocket.receiveUntilAck("r1")

                assertFalse(ack.accepted, "can't rebuy mid-hand")
                // The deal funded both players (mp_buyin); the rejected rebuy adds
                // no further movement — it's stopped at the pre-check before escrow.
                assertTrue(
                    wallets.applyCalls.none { it.reason == "mp_rebuy" },
                    "no rebuy debit on a mid-hand rebuy",
                )
            } finally {
                hostSocket.closeQuietly()
                aliceSocket.closeQuietly()
            }
        }
    }

    @Test
    fun rebuy_retryAfterSuccess_doesNotDoubleDebit() = runTest {
        // Once rebought the seat is no longer busted, so a redundant retry is
        // rejected by the pre-check before any wallet movement — the buy-in is
        // never charged twice.
        val rooms = newRoomService()
        val room = rooms.createOrFail(host, "Host", maxSeats = 4)
        rooms.join(room.code, alice, "Alice")
        val registry = newRegistry()
        val wallets = InMemoryTestWalletRepository()

        withRoomSocketTestApp(rooms, registry, wallets = wallets) { client ->
            val hostSocket = client.connect(room.code, host)
            val aliceSocket = client.connect(room.code, alice)
            try {
                hostSocket.drainSnapshot()
                aliceSocket.drainSnapshot()
                hostSocket.sendFrame(RoomClientFrame.StartHand(clientNonce = "s"))
                assertTrue(hostSocket.receiveUntilAck("s").accepted)
                hostSocket.receiveUntilGameState()

                val buyIn = rooms.find(room.code)!!.settings.startingStack
                registry.peek(room.code)!!.hydrate(
                    bustedCompleteState(alice, host, rooms.find(room.code)!!.settings),
                )
                wallets.setBalance(alice, buyIn + 500)

                aliceSocket.sendFrame(RoomClientFrame.Rebuy(clientNonce = "r1"))
                assertTrue(aliceSocket.receiveUntilAck("r1").accepted)
                aliceSocket.sendFrame(RoomClientFrame.Rebuy(clientNonce = "r2"))
                assertFalse(aliceSocket.receiveUntilAck("r2").accepted, "already rebought → rejected")

                assertEquals(500, wallets.balanceOf(alice), "charged exactly one buy-in across both attempts")
            } finally {
                hostSocket.closeQuietly()
                aliceSocket.closeQuietly()
            }
        }
    }

    @Test
    fun searcherJoiningAPlayingPublicTable_spectatesScrubbed_thenIsDealtInNextHand() = runTest {
        val rooms = newRoomService()
        val registry = newRegistry()
        val wallets = InMemoryTestWalletRepository()
        // Two searchers form a public table (system host, server-dealt).
        val room = assertIs<com.dangerfield.cards.server.domain.MatchmakingResult.Created>(
            rooms.findOrJoinPublic(host, "Host", 1_000, 1_000, emptySet()),
        ).room
        rooms.findOrJoinPublic(alice, "Alice", 1_000, 1_000, emptySet())

        withRoomSocketTestApp(rooms, registry, wallets = wallets) { client ->
            val hostSocket = client.connect(room.code, host)
            val aliceSocket = client.connect(room.code, alice)
            try {
                hostSocket.drainSnapshot()
                aliceSocket.drainSnapshot()
                // The server auto-deals once both are present.
                hostSocket.receiveUntilGameState()

                // Carol searches and is matched INTO the live table (mid-hand join).
                assertIs<com.dangerfield.cards.server.domain.MatchmakingResult.Joined>(
                    rooms.findOrJoinPublic(carol, "Carol", 1_000, 1_000, emptySet()),
                )
                val carolSocket = client.connect(room.code, carol)

                // She spectates: her view of the live hand is fully scrubbed — no
                // hole cards, since she holds no seat in it yet.
                val spectated = carolSocket.receiveUntilGameState()
                assertTrue(
                    spectated.state.seats.none { it.holeCards.isNotEmpty() },
                    "a mid-hand spectator sees no hole cards",
                )

                // Force the current hand Complete, then a seated player advances.
                registry.peek(room.code)!!.hydrate(
                    completeBothFunded(host, alice, rooms.find(room.code)!!.settings),
                )
                hostSocket.sendFrame(RoomClientFrame.RequestNextHand(clientNonce = "next"))

                // Carol is dealt into the next hand — she now holds a seat.
                val dealtIn = carolSocket.receiveUntilGameState { st ->
                    st.seats.any { it.playerId == carol.value.toString() }
                }
                assertTrue(
                    dealtIn.state.seats.any { it.playerId == carol.value.toString() },
                    "the mid-hand joiner is dealt into the next hand",
                )
            } finally {
                hostSocket.closeQuietly()
                aliceSocket.closeQuietly()
            }
        }
    }

    @Test
    fun startHand_debitsEachHumanBuyIn_andNeverDebitsABot() = runTest {
        val rooms = newRoomService()
        val room = rooms.createOrFail(host, "Host", maxSeats = 4)
        rooms.join(room.code, alice, "Alice")
        // 2 humans + 1 bot = a real-stakes table (humans >= 2, humans >= bots),
        // so escrow runs; a 1H+1B table would be practice (no escrow).
        rooms.addBot(room.code, requestedBy = host, difficulty = BotDifficulty.Standard)
        val wallets = InMemoryTestWalletRepository()

        withRoomSocketTestApp(rooms, wallets = wallets) { client ->
            val hostSocket = client.connect(room.code, host)
            val aliceSocket = client.connect(room.code, alice)
            try {
                hostSocket.drainSnapshot()
                aliceSocket.drainSnapshot()
                hostSocket.sendFrame(RoomClientFrame.StartHand(clientNonce = "s"))
                assertTrue(hostSocket.receiveUntilAck("s").accepted)

                val buyIn = rooms.find(room.code)!!.settings.startingStack
                assertEquals(Wallet.STARTER_GRANT - buyIn, wallets.balanceOf(host), "host's buy-in moved to the table")
                assertEquals(Wallet.STARTER_GRANT - buyIn, wallets.balanceOf(alice), "alice's buy-in moved too")
                assertEquals(2, wallets.applyCalls.count { it.reason == "mp_buyin" }, "exactly two human buy-ins")
                val botId = rooms.find(room.code)!!.members.first { it.isBot }.userId
                assertTrue(wallets.applyCalls.none { it.userId == botId }, "a bot never touches the wallet")
            } finally {
                hostSocket.closeQuietly()
                aliceSocket.closeQuietly()
            }
        }
    }

    private suspend fun publicBotRoom(rooms: RoomService): Room {
        // A public table where one searcher plays disclosed bots = the subsidy case.
        val room = assertIs<MatchmakingResult.Created>(
            rooms.findOrJoinPublic(host, "Host", 1_000, 1_000, emptySet()),
        ).room
        rooms.fillBotsUpTo(
            room.code,
            requestedBy = SYSTEM_HOST_USER_ID,
            target = 4,
            difficulty = BotDifficulty.Standard,
            revealed = true,
        )
        return room
    }

    @Test
    fun publicBotRebuy_checksTheMinimum_debitsOnce_andDealsThePlayerBackIn() = runTest {
        val rooms = newRoomService()
        val wallets = InMemoryTestWalletRepository()
        val room = publicBotRoom(rooms)
        val registry = newRegistry()
        withRoomSocketTestApp(rooms, registry, wallets = wallets) { client ->
            val sock = client.connect(room.code, host)
            try {
                sock.drainSnapshot()
                sock.receiveUntilGameState()
                val session = registry.peek(room.code)!!
                val hand = session.state.value!!
                val player = host.value.toString()
                val buyIn = hand.settings.startingStack
                val winner = hand.seats.first { it.isBot }
                session.hydrate(
                    hand.copy(
                        street = BettingRound.Complete,
                        actingSeatIndex = null,
                        seats = hand.seats.map { seat ->
                            seat.copy(stack = when {
                                seat.playerId == player -> 0
                                seat == winner -> buyIn * 2
                                else -> buyIn
                            })
                        },
                    ),
                )
                sock.sendFrame(RoomClientFrame.RequestNextHand("skip"))
                assertFalse(sock.receiveUntilAck("skip").accepted)
                wallets.setBalance(host, 4 * buyIn - 1)
                sock.sendFrame(RoomClientFrame.Rebuy("short"))
                assertEquals("below entry bar", sock.receiveUntilAck("short").error)
                assertEquals(4 * buyIn - 1, wallets.balanceOf(host))
                wallets.setBalance(host, 4 * buyIn)
                sock.sendFrame(RoomClientFrame.Rebuy("funded"))
                assertTrue(sock.receiveUntilAck("funded").accepted)
                sock.sendFrame(RoomClientFrame.Rebuy("repeat"))
                assertFalse(sock.receiveUntilAck("repeat").accepted)
                assertEquals(1, wallets.applyCalls.count { it.reason == "mp_rebuy" })
                assertEquals(3 * buyIn, wallets.balanceOf(host))
                assertEquals(buyIn, session.state.value!!.seats.single { it.playerId == player }.stack)
                sock.sendFrame(RoomClientFrame.RequestNextHand("deal"))
                assertTrue(sock.receiveUntilAck("deal").accepted)
                val next = session.state.value!!
                assertEquals(hand.handNumber + 1, next.handNumber)
                assertTrue(next.seats.single { it.playerId == player }.holeCards.isNotEmpty())
            } finally {
                sock.closeQuietly()
            }
        }
    }

    @Test
    fun publicLoneHumanVsBots_isSubsidized_humanIsFunded() = runTest {
        val rooms = newRoomService()
        val wallets = InMemoryTestWalletRepository()
        val room = publicBotRoom(rooms)
        withRoomSocketTestApp(rooms, wallets = wallets) { client ->
            val sock = client.connect(room.code, host)
            try {
                sock.drainSnapshot()
                sock.receiveUntilGameState() // server auto-deals the public table
                val buyIn = rooms.find(room.code)!!.settings.startingStack
                assertEquals(
                    Wallet.STARTER_GRANT - buyIn,
                    wallets.balanceOf(host),
                    "a public lone-human-vs-bots table is subsidised — the human's buy-in is escrowed",
                )
            } finally {
                sock.closeQuietly()
            }
        }
    }

    @Test
    fun startHand_onASoloVsBotsTable_movesNoRealChips_practiceUntilSubsidy() = runTest {
        val rooms = newRoomService()
        val room = rooms.createOrFail(host, "Host", maxSeats = 4)
        rooms.addBot(room.code, requestedBy = host, difficulty = BotDifficulty.Standard) // 1H + 1B = practice
        val wallets = InMemoryTestWalletRepository()

        withRoomSocketTestApp(rooms, wallets = wallets) { client ->
            val hostSocket = client.connect(room.code, host)
            try {
                hostSocket.drainSnapshot()
                hostSocket.sendFrame(RoomClientFrame.StartHand(clientNonce = "s"))
                assertTrue(hostSocket.receiveUntilAck("s").accepted, "1 human + 1 bot still deals — just as practice")
                assertTrue(wallets.applyCalls.isEmpty(), "a solo-vs-bots table is practice — no real chips move")
            } finally {
                hostSocket.closeQuietly()
            }
        }
    }

    @Test
    fun matchmakingPair_createdThenChooserJoin_serverAutoDealsForBoth() = runTest {
        // MP-35 repro: the reported funnel is asymmetric — searcher A opens a fresh
        // public table via find (Created) and waits, then searcher B discovers it
        // through the read-only candidates browse and JOINS by code (the chooser
        // pick, a REST join distinct from the dual-findOrJoinPublic path already
        // covered). With both seated + connected the server must auto-deal for both
        // — proving the server auto-start is sound for the created+chooser-join+
        // staggered-connect path, so the "game never starts" gap is client-side.
        val rooms = newRoomService()
        val registry = newRegistry()
        val wallets = InMemoryTestWalletRepository()

        val created = assertIs<com.dangerfield.cards.server.domain.MatchmakingResult.Created>(
            rooms.findOrJoinPublic(host, "QuickJack", 1_000, 1_000, emptySet()),
        ).room

        withRoomSocketTestApp(rooms, registry, wallets = wallets) { client ->
            val quickJack = client.connect(created.code, host)
            quickJack.drainSnapshot()

            val candidates = rooms.findPublicCandidates(alice, 1_000, 1_000, emptySet())
            assertEquals(listOf(created.code), candidates.map { it.code }, "the searcher sees the waiting table")
            assertIs<com.dangerfield.cards.server.domain.JoinResult.Success>(
                rooms.join(created.code, alice, "SlyTen"),
            )
            val slyTen = client.connect(created.code, alice)
            try {
                slyTen.drainSnapshot()
                quickJack.receiveUntilGameState()
                slyTen.receiveUntilGameState()
            } finally {
                quickJack.closeQuietly()
                slyTen.closeQuietly()
            }
        }
    }

    @Test
    fun twoFreshGrantSearchers_atTheDefaultBand_areFundedAndTheHandDeals() = runTest {
        // The reported stuck-in-Lobby repro. Pre-fix the matchmaker snapped this
        // range to the 5,000 tier (its 4× entry bar needs 20,000), but a fresh
        // 10,000 grant can't fund it — so BOTH players failed BelowEntryBar, the
        // deal collapsed to a returned Rejected, and the table sat in Lobby forever.
        // Affordable matchmaking now snaps to a table a fresh grant can fund, so the
        // hand actually deals and the room leaves Lobby.
        val rooms = newRoomService()
        val registry = newRegistry()
        val wallets = InMemoryTestWalletRepository() // default balance = STARTER_GRANT (10,000)

        val created = assertIs<com.dangerfield.cards.server.domain.MatchmakingResult.Created>(
            rooms.findOrJoinPublic(host, "Host", 1_000, 5_000, emptySet(), callerBalance = Wallet.STARTER_GRANT),
        ).room
        assertTrue(
            com.dangerfield.cards.server.domain.EntryBar.canSit(Wallet.STARTER_GRANT, created.buyIn),
            "the created table is fundable by a fresh grant (buyIn=${created.buyIn})",
        )
        rooms.findOrJoinPublic(alice, "Alice", 1_000, 5_000, emptySet(), callerBalance = Wallet.STARTER_GRANT)

        withRoomSocketTestApp(rooms, registry, wallets = wallets) { client ->
            val hostSocket = client.connect(created.code, host)
            val aliceSocket = client.connect(created.code, alice)
            try {
                hostSocket.drainSnapshot()
                aliceSocket.drainSnapshot()
                // Both funded → the server auto-deals → both see the dealt hand.
                hostSocket.receiveUntilGameState()
                aliceSocket.receiveUntilGameState()
                assertEquals(
                    com.dangerfield.cards.server.domain.RoomStatus.Playing,
                    rooms.find(created.code)!!.status,
                    "the table left Lobby — the hand dealt",
                )
                // Both buy-ins actually moved to the table (nobody was silently dropped).
                assertEquals(2, wallets.applyCalls.count { it.reason == "mp_buyin" }, "both humans funded")
            } finally {
                hostSocket.closeQuietly()
                aliceSocket.closeQuietly()
            }
        }
    }

    @Test
    fun aConnectedMemberDroppedForTheEntryBar_getsSeatUnaffordable_notAnInfiniteSpinner() = runTest {
        // The Phase 2 terminal signal. Three searchers form a public 1k table, but
        // Carol's balance drops below the 4× bar (a 1k table needs 4,000) after she
        // matched. The server-dealt hand seats Host + Alice and leaves Carol out —
        // without the signal her client waits on "dealing you in" forever (the room
        // reads Playing but she holds no seat). She must instead receive a terminal
        // SeatUnaffordable carrying the chips she'd need.
        val rooms = newRoomService()
        val registry = newRegistry()
        val wallets = InMemoryTestWalletRepository()

        val created = assertIs<com.dangerfield.cards.server.domain.MatchmakingResult.Created>(
            rooms.findOrJoinPublic(host, "Host", 1_000, 1_000, emptySet(), callerBalance = Wallet.STARTER_GRANT),
        ).room
        rooms.findOrJoinPublic(alice, "Alice", 1_000, 1_000, emptySet(), callerBalance = Wallet.STARTER_GRANT)
        rooms.findOrJoinPublic(carol, "Carol", 1_000, 1_000, emptySet(), callerBalance = Wallet.STARTER_GRANT)
        wallets.setBalance(carol, 1_000)

        withRoomSocketTestApp(rooms, registry, wallets = wallets) { client ->
            val hostSocket = client.connect(created.code, host)
            val aliceSocket = client.connect(created.code, alice)
            val carolSocket = client.connect(created.code, carol)
            try {
                hostSocket.drainSnapshot()
                aliceSocket.drainSnapshot()
                carolSocket.drainSnapshot()
                // Host + Alice are funded and dealt; Carol is left out for the bar.
                hostSocket.receiveUntilGameState()
                val signal = carolSocket.receiveUntil(RoomSocketEventDto.SeatUnaffordable::class)
                assertEquals(4_000, signal.minBalanceToSit, "told she needs 4× the 1k buy-in to sit")
            } finally {
                hostSocket.closeQuietly()
                aliceSocket.closeQuietly()
                carolSocket.closeQuietly()
            }
        }
    }

    @Test
    fun startServerDealtTableIfReady_onAnUnfundableTable_returnsRejected_soTheFailureIsObservable() = runTest {
        // Phase 1 makes the fresh-player case impossible, so the only way a *ready*
        // public table still can't fund is a balance drop between find and deal.
        // When it happens the deal must collapse to a RETURNED Rejected (not a
        // silent Unit) carrying the funding reason, so the caller logs/spans it in
        // Loki/Tempo instead of stranding the players on "dealing you in" forever.
        val rooms = newRoomService()
        val registry = newRegistry()
        val wallets = InMemoryTestWalletRepository()
        val tableSessions = InMemoryTestTableSessionService(wallets)

        val created = assertIs<com.dangerfield.cards.server.domain.MatchmakingResult.Created>(
            rooms.findOrJoinPublic(host, "Host", 1_000, 1_000, emptySet(), callerBalance = Wallet.STARTER_GRANT),
        ).room
        rooms.findOrJoinPublic(alice, "Alice", 1_000, 1_000, emptySet(), callerBalance = Wallet.STARTER_GRANT)
        // Both present (the readiness gate), but their balance dropped below the 4×
        // bar (a 1k table needs 4,000) after they were matched.
        rooms.markConnected(created.code, host, true)
        rooms.markConnected(created.code, alice, true)
        wallets.setBalance(host, 1_000)
        wallets.setBalance(alice, 1_000)

        val result = startServerDealtTableIfReady(
            created.code, rooms, registry, tableSessions, EmptyEquipmentRepository, EmptyProgressionRepository,
        )

        val rejected = assertIs<com.dangerfield.cards.server.game.IntentResult.Rejected>(result)
        assertTrue(
            rejected.reason.contains("funded"),
            "the rejection names the funding failure (was '${rejected.reason}')",
        )
        assertEquals(
            com.dangerfield.cards.server.domain.RoomStatus.Lobby,
            rooms.find(created.code)!!.status,
            "an unfundable table never flips to Playing",
        )
    }

    @Test
    fun leavingMidGame_cashesOutTheCurrentStack_toTheWallet() = runTest {
        val rooms = newRoomService()
        val room = rooms.createOrFail(host, "Host", maxSeats = 4)
        rooms.join(room.code, alice, "Alice")
        val registry = newRegistry()
        val wallets = InMemoryTestWalletRepository()

        withRoomSocketTestApp(rooms, registry, wallets = wallets) { client ->
            val hostSocket = client.connect(room.code, host)
            val aliceSocket = client.connect(room.code, alice)
            try {
                hostSocket.drainSnapshot()
                aliceSocket.drainSnapshot()
                hostSocket.sendFrame(RoomClientFrame.StartHand(clientNonce = "s"))
                assertTrue(hostSocket.receiveUntilAck("s").accepted)
                hostSocket.receiveUntilGameState()

                val buyIn = rooms.find(room.code)!!.settings.startingStack
                // Alice's live stack after the deal (buy-in minus any posted blind).
                val aliceStack = registry.peek(room.code)!!.state.value!!
                    .seats.first { it.playerId == alice.value.toString() }.stack

                rooms.leave(room.code, alice) // host's publisher sees MemberLeft → cashOut(alice)

                // Cash-out credits her current stack back; pot chips (a blind) are
                // forfeit. Net = starter − buyIn + stack. Poll, since the publisher
                // settles asynchronously.
                val expected = Wallet.STARTER_GRANT - buyIn + aliceStack
                kotlinx.coroutines.withTimeout(2_000) {
                    while (wallets.balanceOf(alice) != expected) kotlinx.coroutines.delay(10)
                }
                assertEquals(expected, wallets.balanceOf(alice), "a leaving player cashes out her live stack")
            } finally {
                hostSocket.closeQuietly()
                aliceSocket.closeQuietly()
            }
        }
    }

}
