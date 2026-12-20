package com.dangerfield.cards.server.domain

import java.util.UUID

/**
 * Public-matchmaking domain types. The matchmaker is find-or-create, not a
 * queue: it seats a searcher into the best eligible open/public room within
 * their buy-in range, else opens a fresh public table for them (no bots yet —
 * we genuinely wait for real humans).
 */

/** Outcome of [RoomService.findOrJoinPublic]. Both carry the room to connect to;
 *  the distinction drives the created-vs-joined "is there organic density yet?"
 *  metric. */
sealed interface MatchmakingResult {
    val room: Room

    /** Seated into an existing eligible room (Open or Public). */
    data class Joined(override val room: Room) : MatchmakingResult

    /** No eligible room — opened a fresh Public table seated with just this player. */
    data class Created(override val room: Room) : MatchmakingResult
}

typealias EntryBar = com.dangerfield.cards.libraries.gameplay.EntryBar

/**
 * Synthetic host for matchmaker-created public tables. No human owns a public
 * room — the server deals it — so its `hostUserId` is this fixed sentinel rather
 * than a player. It is never a *member* (never seated), has no auth.users row,
 * and being constant means the per-host room cap can't apply to public tables
 * (matchmaking uses a separate global cap instead).
 */
val SYSTEM_HOST_USER_ID: UserId = UserId(UUID(0L, 0L))
