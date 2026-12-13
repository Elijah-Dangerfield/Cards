package com.dangerfield.cards.libraries.gameplay

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

class SeatIntegrityTest {

    private val settings = RoomSettings(
        smallBlind = 5,
        bigBlind = 10,
        startingStack = 1_000,
        maxSeats = 6,
        turnTimerSeconds = 30,
    )
    private val ghostCards = listOf(Card(Rank.Ace, Suit.Spades), Card(Rank.King, Suit.Spades))
    private val joinerCards = listOf(Card(Rank.Two, Suit.Clubs), Card(Rank.Seven, Suit.Diamonds))

    private fun seat(index: Int, playerId: String, cards: List<Card> = emptyList()) = Seat(
        index = index,
        playerId = playerId,
        displayName = playerId,
        stack = 1_000,
        seatStatus = SeatStatus.Active,
        handParticipation = HandParticipation.InHand,
        holeCards = cards,
    )

    private fun state(seats: List<Seat>) = GameState(
        settings = settings,
        handNumber = 3,
        buttonSeatIndex = 0,
        seats = seats,
        community = emptyList(),
        street = BettingRound.Flop,
        currentBetThisStreet = 0,
        lastFullRaiseSize = 0,
        actingSeatIndex = 0,
        deckRemaining = emptyList(),
    )

    @Test
    fun corruptedSeats_keepTheFirstSeatPerIndexAndPlayer() {
        val corrupted = state(
            listOf(
                seat(0, "p0"),
                seat(1, "p1"),
                seat(2, "p2"),
                seat(3, "ghost", ghostCards),
                seat(3, "ghost", ghostCards),
                seat(3, "joiner", joinerCards),
            ),
        )

        val clean = corrupted.withUniqueSeats()

        assertEquals(
            listOf(0 to "p0", 1 to "p1", 2 to "p2", 3 to "ghost"),
            clean.seats.map { it.index to it.playerId },
        )
    }

    @Test
    fun aPlayerListedAtTwoIndexes_keepsTheFirst_andFreesTheOtherIndex() {
        val corrupted = state(listOf(seat(0, "p0"), seat(1, "p0"), seat(1, "p1")))

        val clean = corrupted.withUniqueSeats()

        assertEquals(listOf(0 to "p0", 1 to "p1"), clean.seats.map { it.index to it.playerId })
    }

    @Test
    fun cleanState_isReturnedAsIs() {
        val clean = state(listOf(seat(0, "p0"), seat(1, "p1")))

        assertSame(clean, clean.withUniqueSeats())
    }

    @Test
    fun aDroppedDuplicateViewer_seesNoOneElsesHoleCards() {
        val corrupted = state(
            listOf(seat(0, "p0"), seat(3, "ghost", ghostCards), seat(3, "joiner", joinerCards)),
        )

        val clean = corrupted.withUniqueSeats()
        val viewerSeat = clean.seats.firstOrNull { it.playerId == "joiner" }?.index ?: -1
        val wire = clean.scrubbedFor(viewerSeat)

        assertTrue(wire.seats.all { it.holeCards.isEmpty() })
    }
}
