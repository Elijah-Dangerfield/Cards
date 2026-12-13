package com.dangerfield.cards.libraries.gameplay

/**
 * This state with each seat index and each player appearing at most once, keeping
 * the first occurrence. Returns the same instance when nothing is duplicated.
 *
 * A corrupted snapshot once carried seat indices [0,1,2,3,3,3] (CARDS-DM). Clients
 * key their seat rows by index and the server reveals hole cards by index, so
 * anything that leaves the engine goes through this first. The engine's own state
 * is never rewritten mid-hand; the server heals it at the next deal.
 */
fun GameState.withUniqueSeats(): GameState {
    val indexes = HashSet<Int>()
    val players = HashSet<String>()
    val unique = seats.filter { seat ->
        val fresh = seat.index !in indexes && (seat.playerId == null || seat.playerId !in players)
        if (fresh) {
            indexes += seat.index
            seat.playerId?.let { players += it }
        }
        fresh
    }
    return if (unique.size == seats.size) this else copy(seats = unique)
}
