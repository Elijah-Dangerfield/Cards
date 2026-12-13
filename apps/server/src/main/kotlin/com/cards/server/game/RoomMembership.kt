package com.dangerfield.cards.server.game

import com.dangerfield.cards.server.di.ServerScope
import com.dangerfield.cards.server.domain.RoomService
import me.tatarka.inject.annotations.Inject
import software.amazon.lastmile.kotlin.inject.anvil.ContributesBinding
import software.amazon.lastmile.kotlin.inject.anvil.SingleIn

/**
 * Who is in a room right now, as engine player ids (humans and bots alike).
 * The next-hand deal reads it so a player who left is never re-dealt, even
 * after a restart wiped the session's in-memory record of departures.
 */
fun interface RoomMembership {
    /** Null when the room can't be found, so the caller can't tell who left. */
    suspend fun memberIds(code: String): Set<String>?

    companion object {
        val Unknown = RoomMembership { null }
    }
}

/**
 * Lazy because the room service already reaches the session registry through
 * its room-closed listener, and the registry needs this.
 */
@SingleIn(ServerScope::class)
@ContributesBinding(ServerScope::class)
@Inject
class RoomServiceMembership(
    private val rooms: Lazy<RoomService>,
) : RoomMembership {
    override suspend fun memberIds(code: String): Set<String>? =
        rooms.value.find(code)?.members?.mapTo(mutableSetOf()) { it.userId.value.toString() }
}
