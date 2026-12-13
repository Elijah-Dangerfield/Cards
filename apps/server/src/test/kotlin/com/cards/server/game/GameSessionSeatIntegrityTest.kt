package com.dangerfield.cards.server.game

import com.dangerfield.cards.libraries.gameplay.BettingRound
import com.dangerfield.cards.libraries.gameplay.GameState
import com.dangerfield.cards.libraries.gameplay.HandParticipation
import com.dangerfield.cards.libraries.gameplay.PlayerIntent
import com.dangerfield.cards.libraries.gameplay.RoomSettings
import com.dangerfield.cards.libraries.gameplay.Seat
import com.dangerfield.cards.libraries.gameplay.SeatStatus
import com.dangerfield.cards.server.domain.CreateResult
import com.dangerfield.cards.server.domain.JoinResult
import com.dangerfield.cards.server.domain.UserId
import com.dangerfield.cards.server.routes.InMemoryTestSnapshotStore
import com.dangerfield.cards.server.routes.newRoomService
import kotlinx.coroutines.test.runTest
import java.util.UUID
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

/**
 * Seat integrity across hand boundaries (Sentry CARDS-DM). Room WQVY2D's persisted
 * state carried seat indices [0,1,2,3,3,3]: after a restart the session no longer
 * remembered who had left, so a departed player came back as a "returning" seat at
 * index 3, and the player who had since joined into the freed index 3 was dealt in
 * beside them. Every client on that table crashed on the duplicate LazyRow key.
 */
@OptIn(ExperimentalTime::class)
class GameSessionSeatIntegrityTest {

    private val settings = RoomSettings(
        smallBlind = 5,
        bigBlind = 10,
        startingStack = 1_000,
        maxSeats = 6,
        turnTimerSeconds = 30,
    )

    private fun occupant(index: Int, id: String) =
        SeatOccupant(seatIndex = index, userId = id, displayName = id, isBot = false)

    @Test
    fun departedPlayerForgottenByRestart_isNotDealtBackInOverTheJoinerInTheirSeat() = runTest {
        var checkpoint: GameState? = null
        val before = GameSession(
            random = Random(seed = 3),
            onStateChange = { state, _ -> checkpoint = state },
        )
        before.startHand(
            listOf(occupant(0, "alice"), occupant(1, "bob"), occupant(2, "carol"), occupant(3, "dave")),
            settings,
        )
        before.removePlayer("dave")
        before.forfeitSeat("dave")
        foldToCompletion(before)
        val persisted = assertNotNull(checkpoint)
        assertEquals(BettingRound.Complete, persisted.street)
        assertEquals(3, persisted.seats.first { it.playerId == "dave" }.index, "dave's seat rides the checkpoint")

        val restarted = GameSession(random = Random(seed = 3))
        restarted.hydrate(persisted)
        restarted.queueJoiner(occupant(3, "erin"))

        val result = restarted.requestNextHand(
            actorUserId = "alice",
            clientNonce = "next",
            roomMembers = setOf("alice", "bob", "carol", "erin"),
        )

        assertIs<IntentResult.Accepted>(result)
        val seats = restarted.state.value!!.seats
        assertEquals(seats.map { it.index }.distinct(), seats.map { it.index }, "seat indices must be unique")
        assertEquals(
            mapOf(0 to "alice", 1 to "bob", 2 to "carol", 3 to "erin"),
            seats.associate { it.index to it.playerId },
        )
    }

    @Test
    fun corruptedPersistedState_healsOnTheNextHand_toTheRoomMembers() = runTest {
        val session = GameSession(random = Random(seed = 3))
        session.hydrate(wqvy2dState())

        val result = session.requestNextHand(
            actorUserId = "p0",
            clientNonce = "next",
            roomMembers = setOf("p0", "p1", "p2"),
        )

        assertIs<IntentResult.Accepted>(result)
        assertEquals(
            listOf(0 to "p0", 1 to "p1", 2 to "p2"),
            session.state.value!!.seats.map { it.index to it.playerId },
        )
    }

    @Test
    fun corruptedPersistedState_healsOnTheNextHand_evenWithoutMembership() = runTest {
        val session = GameSession(random = Random(seed = 3))
        session.hydrate(wqvy2dState())

        val result = session.requestNextHand(actorUserId = "p0", clientNonce = "next")

        assertIs<IntentResult.Accepted>(result)
        val seats = session.state.value!!.seats
        assertEquals(seats.map { it.index }.distinct(), seats.map { it.index }, "seat indices must be unique")
        assertEquals(seats.map { it.playerId }.distinct(), seats.map { it.playerId }, "player ids must be unique")
        assertEquals("ghost", seats.first { it.index == 3 }.playerId, "the seat already held wins the index")
    }

    @Test
    fun startHand_withCollidingOccupants_prefersTheRoomMember() = runTest {
        val session = GameSession(random = Random(seed = 3))
        session.hydrate(wqvy2dState())

        session.requestNextHand(
            actorUserId = "p0",
            clientNonce = "next",
            roomMembers = setOf("p0", "p1", "p2", "joiner"),
        )

        val seats = session.state.value!!.seats
        assertEquals(
            listOf(0 to "p0", 1 to "p1", 2 to "p2", 3 to "joiner"),
            seats.map { it.index to it.playerId },
        )
    }

    @Test
    fun registryNextHand_readsTheLiveRoomMembership() = runTest {
        val rooms = newRoomService()
        val host = UserId(UUID.randomUUID())
        val joiner = UserId(UUID.randomUUID())
        val departed = UUID.randomUUID().toString()
        val room = assertIs<CreateResult.Success>(rooms.create(hostUserId = host, hostName = "Host")).room
        assertIs<JoinResult.Success>(rooms.join(room.code, joiner, "Joiner"))

        val store = InMemoryTestSnapshotStore()
        val restartedState = wqvy2dState().copy(
            seats = listOf(
                wqvy2dState().seats[0].copy(playerId = host.value.toString()),
                wqvy2dState().seats[1].copy(playerId = departed),
            ),
        )
        store.upsert(
            SessionSnapshot(
                sessionId = UUID.randomUUID(),
                code = room.code,
                state = restartedState,
                updatedAt = Clock.System.now(),
            ),
        )
        val registry = DefaultGameSessionRegistry(
            snapshotStore = store,
            clock = Clock.System,
            botDriverScope = backgroundScope,
            roomMembership = RoomServiceMembership(lazy { rooms }),
        )
        assertNotNull(registry.findOrHydrate(room.code))
        registry.queueJoiner(room.code, occupant(1, joiner.value.toString()))

        val result = registry.requestNextHand(room.code, host.value.toString(), "next")

        assertIs<IntentResult.Accepted>(result)
        assertEquals(
            listOf(0 to host.value.toString(), 1 to joiner.value.toString()),
            registry.peek(room.code)!!.state.value!!.seats.map { it.index to it.playerId },
        )
    }

    private suspend fun foldToCompletion(session: GameSession) {
        var guard = 0
        while (session.state.value!!.street != BettingRound.Complete && guard++ < 20) {
            val state = session.state.value!!
            val acting = state.actingSeatIndex ?: break
            val actor = state.seats.first { it.index == acting }
            session.applyIntent(actor.playerId!!, PlayerIntent.Fold(seatIndex = acting), "fold-$guard")
        }
    }

    private fun wqvy2dState(): GameState {
        fun seat(index: Int, id: String) = Seat(
            index = index,
            playerId = id,
            displayName = id,
            stack = 1_000,
            seatStatus = SeatStatus.Active,
            handParticipation = HandParticipation.Folded,
        )
        return GameState(
            settings = settings,
            handNumber = 7,
            buttonSeatIndex = 0,
            seats = listOf(
                seat(0, "p0"),
                seat(1, "p1"),
                seat(2, "p2"),
                seat(3, "ghost"),
                seat(3, "ghost"),
                seat(3, "joiner"),
            ),
            community = emptyList(),
            street = BettingRound.Complete,
            currentBetThisStreet = 0,
            lastFullRaiseSize = 0,
            actingSeatIndex = null,
            deckRemaining = emptyList(),
        )
    }
}
