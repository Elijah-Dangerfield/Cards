package com.dangerfield.cards.server.data

import com.dangerfield.cards.libraries.bots.BotDifficulty
import com.dangerfield.cards.libraries.bots.BotPersonality
import com.dangerfield.cards.libraries.core.Catching
import com.dangerfield.cards.server.di.ServerScope
import com.dangerfield.cards.server.plugins.ServerMetrics
import com.dangerfield.cards.server.plugins.StandingMaterializationOutcome
import com.dangerfield.cards.libraries.gameplay.BuyInTier
import com.dangerfield.cards.server.domain.AddBotResult
import com.dangerfield.cards.server.domain.BotSeat
import com.dangerfield.cards.server.domain.CreateResult
import com.dangerfield.cards.server.domain.EntryBar
import com.dangerfield.cards.server.domain.JoinResult
import com.dangerfield.cards.server.domain.LeaveResult
import com.dangerfield.cards.server.domain.MatchmakingResult
import com.dangerfield.cards.server.domain.RemoveBotResult
import com.dangerfield.cards.server.domain.NoOpRoomStore
import com.dangerfield.cards.server.domain.Room
import com.dangerfield.cards.server.domain.RoomCodeAllocator
import com.dangerfield.cards.server.domain.StandingTableRepository
import com.dangerfield.cards.server.domain.NoOpStandingTableRepository
import com.dangerfield.cards.libraries.gameplay.RoomSettings
import com.dangerfield.cards.server.domain.RoomClosedListener
import com.dangerfield.cards.server.domain.RoomMember
import com.dangerfield.cards.server.domain.RoomService
import com.dangerfield.cards.server.domain.RoomStatus
import com.dangerfield.cards.server.domain.RoomStore
import com.dangerfield.cards.server.domain.RoomSweepResult
import com.dangerfield.cards.server.domain.RoomVisibility
import com.dangerfield.cards.server.domain.SYSTEM_HOST_USER_ID
import com.dangerfield.cards.server.domain.UserId
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.tatarka.inject.annotations.Inject
import software.amazon.lastmile.kotlin.inject.anvil.ContributesBinding
import software.amazon.lastmile.kotlin.inject.anvil.SingleIn
import kotlin.math.abs
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * Concurrent-safe in-memory [RoomService]. V1 ships only this — when MP
 * graduates to "rejoin a hand after a cold start," persistence + a
 * shared backplane (Redis pub/sub or Postgres LISTEN/NOTIFY) become
 * required and this becomes the L1 cache in front of that.
 *
 * Concurrency model: one global [Mutex] for the rooms table (small N,
 * cheap to hold during a create/join/leave). Each room's observation
 * uses its own [MutableStateFlow]; subscribers don't take the global
 * mutex. Mutations emit through the flow at the end of the locked
 * critical section so observers see one consistent snapshot per change.
 *
 * Code generation: 6-char alphanumeric from an unambiguous alphabet
 * (no 0/O/1/I/L). 31^6 ≈ 890 million combos — collision-rate analysis at
 * 10k concurrent rooms is < 1 / 100k creations. Retry on conflict
 * caps at [MAX_CODE_RETRIES] before giving up (would only fire under
 * pathological RNG misalignment).
 *
 * Reconnect grace: a member's `disconnectedAt` field stamps the moment
 * their socket dropped (or, for fresh joins, the join time itself).
 * The socket route schedules an in-process reaper per disconnect via
 * [reapIfStillDisconnected]; that's the live path. [sweepDisconnected]
 * remains as a bulk utility for tests + recovery scripts.
 */
@SingleIn(ServerScope::class)
@ContributesBinding(ServerScope::class)
@Inject
@OptIn(ExperimentalTime::class)
class InMemoryRoomService(
    private val clock: Clock,
    private val random: Random = Random.Default,
    // Durable backing (B2). Write-through on every mutation, hydrate on a
    // cache miss. Last + defaulted so the many direct test constructions stay
    // valid; DI resolves the real Postgres binding here (same pattern as
    // DefaultGameSessionRegistry's repos), the default only serves tests that
    // don't want Postgres in the loop.
    private val store: RoomStore = NoOpRoomStore,
    // Fired (outside the mutex) whenever a room is GC'd, so its game session +
    // escrow die with it. Defaulted to no-op for tests that don't care; DI binds
    // the real teardown coordinator.
    private val roomClosedListener: RoomClosedListener = RoomClosedListener.NoOp,
    private val standingTables: StandingTableRepository = NoOpStandingTableRepository,
    private val codeAllocator: RoomCodeAllocator = DefaultRoomCodeAllocator(random, store, standingTables),
) : RoomService {

    private val log = org.slf4j.LoggerFactory.getLogger("RoomService")
    private val startedAt = clock.now()

    private val mutex = Mutex()
    /** All live rooms by code. Each value also owns its own flow for observers. */
    private val rooms: MutableMap<String, RoomState> = mutableMapOf()

    /**
     * Last hand number a bot was trimmed for, per room code. Makes
     * [trimBotForNewHumans] idempotent per hand: the socket trim collector fires
     * once per remaining subscriber at each boundary, but only the first call
     * for a given (code, handNumber) actually trims. Guarded by [mutex] like
     * [rooms]; the entry is dropped when the room is GC'd ([forget]).
     */
    private val lastBotTrimHand: MutableMap<String, Int> = mutableMapOf()

    /**
     * Current socket connection id per (code, member). Each [openSocketConnection]
     * bumps [nextConnectionId] and records it here; the socket carries its own id
     * and passes it back to [closeSocketConnectionIfCurrent], which acts only when
     * the id is still current. That's the reconnect-race guard: a socket that was
     * superseded by a newer one (the member reconnected before the old teardown
     * ran) can't disconnect the live member or arm a spurious reaper. Guarded by
     * [mutex] like [rooms]; entries for a room are dropped when it's GC'd ([forget]).
     */
    private val connectionIds: MutableMap<Pair<String, UserId>, Long> = mutableMapOf()
    private var nextConnectionId: Long = 0L

    private data class RoomState(
        var room: Room,
        val flow: MutableStateFlow<Room> = MutableStateFlow(room),
    ) {
        fun update(next: Room) {
            room = next
            flow.value = next
        }
    }

    override suspend fun create(
        hostUserId: UserId,
        hostName: String,
        maxSeats: Int,
        hostAvatarEmoji: String,
        hostAvatarBackgroundColor: String?,
        buyIn: Long,
        visibility: RoomVisibility,
        feltProductId: String?,
        cardBackProductId: String?,
    ): CreateResult = mutex.withLock {
        val activeHosted = rooms.values.count { it.room.hostUserId == hostUserId }
        if (activeHosted >= RoomService.MAX_ROOMS_PER_HOST) {
            return@withLock CreateResult.TooManyRooms(activeCount = activeHosted)
        }
        val now = clock.now()
        codeAllocator.withCode(rooms.keys.toSet()) { code ->
            val host = RoomMember(
                userId = hostUserId,
                displayName = hostName,
                seatIndex = 0,
                joinedAt = now,
                isConnected = false,
                // Stamped at join so the sweep treats "never-connected" the
                // same as "disconnected": the seat-grace clock starts now.
                // Cleared by markConnected(true) when the socket opens.
                disconnectedAt = now,
                avatarEmoji = sanitizeMemberAvatar(hostAvatarEmoji),
                avatarBackgroundColor = hostAvatarBackgroundColor,
            )
            val room = Room(
                code = code,
                hostUserId = hostUserId,
                createdAt = now,
                maxSeats = maxSeats,
                status = RoomStatus.Lobby,
                members = listOf(host),
                buyIn = buyIn,
                visibility = visibility,
                feltProductId = feltProductId,
                cardBackProductId = cardBackProductId,
            )
            rooms[code] = RoomState(room = room)
            persist(room)
            CreateResult.Success(room)
        }
    }

    override suspend fun createWithCode(
        code: String, hostUserId: UserId, hostName: String, settings: RoomSettings,
        visibility: RoomVisibility, feltProductId: String?, cardBackProductId: String?,
        hostAvatarEmoji: String, hostAvatarBackgroundColor: String?,
    ): Room = Catching {
        mutex.withLock {
            (rooms[code] ?: hydrateLocked(code))?.let {
                ServerMetrics.recordStandingMaterialization(StandingMaterializationOutcome.Reused)
                return@withLock it.room
            }
            val now = clock.now()
            val host = RoomMember(hostUserId, hostName, 0, now, false, now,
                sanitizeMemberAvatar(hostAvatarEmoji), hostAvatarBackgroundColor)
            val room = Room(code, hostUserId, now, settings.maxSeats, RoomStatus.Lobby, listOf(host),
                settings.startingStack, visibility, feltProductId, cardBackProductId, findStandingTable(code))
            store.save(room)
            rooms[code] = RoomState(room)
            ServerMetrics.recordStandingMaterialization(StandingMaterializationOutcome.Created)
            room
        }
    }.onFailure {
        ServerMetrics.recordStandingMaterialization(StandingMaterializationOutcome.Error)
    }.getOrThrow()

    override suspend fun findLoaded(code: String): Room? = mutex.withLock { rooms[code]?.room }

    override suspend fun refreshStandingTable(code: String) {
        mutex.withLock {
            val state = rooms[code] ?: return@withLock
            val table = Catching { standingTables.find(code) }
                .onFailure { log.warn("Room $code standing table refresh failed", it) }
                .getOrNull() ?: return@withLock
            state.update(state.room.copy(standingTable = table))
        }
    }

    override suspend fun reclaimIfAbandoned(code: String, grace: Duration): Boolean {
        val reclaimed = mutex.withLock {
            val wasLoaded = rooms[code] != null
            val room = hydrateLocked(code)?.room ?: return@withLock null
            val cutoff = clock.now() - grace
            val humans = room.members.filterNot { it.isBot }
            val nobodyReturnedAfterRestart = !wasLoaded && startedAt <= cutoff
            val everyoneLeftLongAgo = humans.all { member -> member.disconnectedAt?.let { it <= cutoff } == true }
            if (humans.any { it.isConnected } || !(nobodyReturnedAfterRestart || everyoneLeftLongAgo)) {
                return@withLock null
            }
            rooms.remove(code)
            forget(code)
            room
        } ?: return false
        log.info("Room $code reclaimed: no human returned within $grace, ${reclaimed.members.size} stale seats dropped")
        roomClosedListener.onRoomClosed(reclaimed)
        return true
    }

    override suspend fun join(
        code: String,
        userId: UserId,
        name: String,
        avatarEmoji: String,
        avatarBackgroundColor: String?,
    ): JoinResult = mutex.withLock {
        // Hydrate on a cache miss like find()/observe() do: after a restart the
        // invited friend may be the first to touch the room, and refusing them a
        // room the durable store still holds is the whole point of persisting it.
        val state = (rooms[code] ?: hydrateLocked(code)) ?: return@withLock JoinResult.RoomNotFound
        val current = state.room

        current.memberFor(userId)?.let { return@withLock JoinResult.AlreadyJoined(current) }
        // Mid-hand join is allowed for Lobby AND Playing rooms — the joiner
        // becomes a member now and is seated/dealt in at the next hand
        // boundary by the engine's per-hand seating (the socket handshake
        // wires queueMidHandJoinerIfNeeded on connect). Private rooms gate
        // entry via the room code rather than via room status: knowing the
        // code is the membership credential, and there's no reason to make
        // a friend wait outside a live game when they have the invite. Only
        // a terminal Finished room rejects new members.
        if (current.status == RoomStatus.Finished) return@withLock JoinResult.NotJoinable(current.status)
        if (current.isFull) return@withLock JoinResult.Full

        val seatIndex = nextFreeSeat(current)
        val now = clock.now()
        val newMember = RoomMember(
            userId = userId,
            displayName = name,
            seatIndex = seatIndex,
            joinedAt = now,
            isConnected = false,
            disconnectedAt = now,
            avatarEmoji = sanitizeMemberAvatar(avatarEmoji),
            avatarBackgroundColor = avatarBackgroundColor,
        )
        val next = current.copy(members = (current.members + newMember).sortedBy { it.seatIndex })
        state.update(next)
        persist(next)
        JoinResult.Success(next)
    }

    override suspend fun findOrJoinPublic(
        userId: UserId,
        name: String,
        minBuyIn: Long,
        maxBuyIn: Long,
        blockedUserIds: Set<UserId>,
        callerBalance: Long,
        avatarEmoji: String,
        avatarBackgroundColor: String?,
    ): MatchmakingResult = mutex.withLock {
        // Idempotent: already seated in an eligible room *in this range* → hand
        // it back, so a double-tap / reconnect doesn't mint a second table. A
        // search at a different tier is NOT idempotent against a stale seat at
        // another tier — it falls through to a real find/create for the range
        // asked for (the old seat self-heals via the forming-table reaper), so
        // the function never returns a room outside [minBuyIn, maxBuyIn].
        rooms.values.firstOrNull {
            it.room.isMatchmakingEligible &&
                it.room.memberFor(userId) != null &&
                it.room.buyIn in minBuyIn..maxBuyIn
        }?.let { return@withLock MatchmakingResult.Joined(it.room) }

        // Atomic pick: eligible, joinable, in-range, no blocked member; prefer the
        // most real humans (ties → oldest room, for stable convergence). A Playing
        // room with a free seat is fair game — the searcher lands as a spectator
        // and is dealt in at the next hand boundary (true mid-hand join). Only a
        // Finished room is off-limits.
        //
        // A bot-fallback table (a lone player who gave up waiting and went to
        // bots) IS still matchmaking inventory — we want a later searcher to land
        // there and rescue them into a real human game. Real-pairing always wins;
        // the bots yield to the arriving human (server-side bot trimming).
        val candidate = matchmakingCandidates(minBuyIn, maxBuyIn, blockedUserIds, callerBalance).firstOrNull()

        val now = clock.now()
        if (candidate != null) {
            return@withLock MatchmakingResult.Joined(
                seatSearcher(candidate, userId, name, avatarEmoji, avatarBackgroundColor, now),
            )
        }

        // Relaxed rescue (MP-34): nothing fits this exact range, but another human
        // may be waiting alone one canonical step away. Seat the two together
        // rather than opening a second table neither will find. Bounded to a stake
        // the searcher can still afford — they're never pulled above their ceiling.
        val rescue = lonelyRescueCandidate(userId, minBuyIn, maxBuyIn, blockedUserIds, callerBalance)
        if (rescue != null) {
            return@withLock MatchmakingResult.Joined(
                seatSearcher(rescue, userId, name, avatarEmoji, avatarBackgroundColor, now),
            )
        }

        // No eligible room — open a fresh Public table seated with just this
        // player. No bots: the disclosed fallback only fires later, on consent.
        // Synthetic system host (no per-host cap, no host-migration), buy-in
        // snapped to a canonical tier so overlapping ranges converge. The snap
        // ceiling is clamped to what the caller can fund ([EntryBar]) so we never
        // open a table the founder can't sit at — the affordable-matchmaking half
        // of the stuck-in-Lobby fix. The route already fenced callers who can't
        // afford the smallest table in range, so this floor is always ≥ minBuyIn.
        val affordableMax = minOf(maxBuyIn, EntryBar.maxAffordableBuyIn(callerBalance))
        codeAllocator.withCode(rooms.keys.toSet()) { code ->
            val founder = RoomMember(
                userId = userId,
                displayName = name,
                seatIndex = 0,
                joinedAt = now,
                isConnected = false,
                disconnectedAt = now,
                avatarEmoji = sanitizeMemberAvatar(avatarEmoji),
                avatarBackgroundColor = avatarBackgroundColor,
            )
            val room = Room(
                code = code,
                hostUserId = SYSTEM_HOST_USER_ID,
                createdAt = now,
                maxSeats = RoomService.MAX_SEATS,
                status = RoomStatus.Lobby,
                members = listOf(founder),
                buyIn = BuyInTier.within(minBuyIn, affordableMax),
                visibility = RoomVisibility.Public,
            )
            rooms[code] = RoomState(room = room)
            persist(room)
            log.info("Matchmaking opened public room $code at buy-in ${room.buyIn} for $userId")
            MatchmakingResult.Created(room)
        }
    }

    override suspend fun findPublicCandidates(
        userId: UserId,
        minBuyIn: Long,
        maxBuyIn: Long,
        blockedUserIds: Set<UserId>,
    ): List<Room> = mutex.withLock {
        // The chooser deliberately returns the FULL in-range set — including tables
        // the caller can't yet afford — so the client can show them disabled with a
        // "need X chips" label (aspirational; the ecosystem looks worth buying
        // into). Per-table affordability is flagged by the route from the same
        // balance, never filtered here. Unbounded balance = no affordability cut.
        matchmakingCandidates(minBuyIn, maxBuyIn, blockedUserIds, callerBalance = Long.MAX_VALUE)
    }

    /**
     * The ordered set of eligible Open/Public tables a searcher could land on for
     * `[minBuyIn, maxBuyIn]`: not Finished, not full, in range, no blocked member,
     * and — when [callerBalance] is bounded — affordable under [EntryBar]. Ordered
     * most-real-humans-first (ties → oldest room) so the auto-pick takes the head
     * and the chooser presents the same priority. The auto-pick path passes the
     * real balance so a searcher is never seated on a table they can't fund; the
     * chooser passes an unbounded balance so it can still surface (disabled) the
     * ones they can't. Must be called under [mutex] — reads the live rooms map.
     */
    private fun matchmakingCandidates(
        minBuyIn: Long,
        maxBuyIn: Long,
        blockedUserIds: Set<UserId>,
        callerBalance: Long,
    ): List<Room> = rooms.values
        .map { it.room }
        .filter { room ->
            room.isMatchmakingEligible &&
                room.status != RoomStatus.Finished &&
                !room.isFull &&
                room.buyIn in minBuyIn..maxBuyIn &&
                EntryBar.canSit(callerBalance, room.buyIn) &&
                room.members.none { it.userId in blockedUserIds }
        }
        .sortedWith(
            compareByDescending<Room> { room -> room.members.count { !it.isBot } }
                .thenBy { it.createdAt },
        )

    /**
     * A lonely public table to rescue a searcher onto when nothing in their exact
     * range exists (MP-34) — two humans each waiting alone one canonical step
     * apart should pair up instead of each opening a table. Restricted to a
     * single-human lobby table (no bots, not the searcher's own, not full, no
     * blocked member) whose stake is within one tier of what they asked for and at
     * or below their buy-in ceiling, so a searcher is never pulled above the stake
     * they said they'd sit for. Prefers the closest stake, ties → oldest waiting.
     * Must be called under [mutex].
     */
    private fun lonelyRescueCandidate(
        userId: UserId,
        minBuyIn: Long,
        maxBuyIn: Long,
        blockedUserIds: Set<UserId>,
        callerBalance: Long,
    ): Room? {
        val target = BuyInTier.within(minBuyIn, maxBuyIn)
        return rooms.values
            .map { it.room }
            .filter { room ->
                room.isMatchmakingEligible &&
                    room.status == RoomStatus.Lobby &&
                    !room.isFull &&
                    room.buyIn <= maxBuyIn &&
                    EntryBar.canSit(callerBalance, room.buyIn) &&
                    room.members.size == 1 &&
                    room.members.none { it.isBot } &&
                    room.members.none { it.userId == userId } &&
                    room.members.none { it.userId in blockedUserIds } &&
                    BuyInTier.withinOneStep(room.buyIn, target)
            }
            .minWithOrNull(
                compareBy<Room> { abs(it.buyIn - target) }.thenBy { it.createdAt },
            )
    }

    /** Seat [userId] into [room], persist, and return the updated room. Under [mutex]. */
    private suspend fun seatSearcher(
        room: Room,
        userId: UserId,
        name: String,
        avatarEmoji: String,
        avatarBackgroundColor: String?,
        now: Instant,
    ): Room {
        val member = RoomMember(
            userId = userId,
            displayName = name,
            seatIndex = nextFreeSeat(room),
            joinedAt = now,
            isConnected = false,
            disconnectedAt = now,
            avatarEmoji = sanitizeMemberAvatar(avatarEmoji),
            avatarBackgroundColor = avatarBackgroundColor,
        )
        val next = room.copy(members = (room.members + member).sortedBy { it.seatIndex })
        rooms.getValue(room.code).update(next)
        persist(next)
        return next
    }

    override suspend fun leave(code: String, userId: UserId): LeaveResult {
        var closedRoom: Room? = null
        val result = mutex.withLock {
            val state = rooms[code] ?: return@withLock LeaveResult.RoomNotFound
            val current = state.room
            if (current.memberFor(userId) == null) return@withLock LeaveResult.NotInRoom

            val remaining = current.members.filterNot { it.userId == userId }
            if (remaining.isEmpty() || remaining.all { it.isBot }) {
                // Last one out kills the lights — and a table left with only bots is
                // "empty" for our purposes: nobody's watching, host-migration would
                // otherwise promote a bot to host, and the bot driver idles it anyway.
                // GC it (memory + durable) so an abandoned fallback table doesn't
                // linger; the room-closed listener ends its session so nothing leaks.
                rooms.remove(code)
                forget(code)
                closedRoom = current
                log.info("Room $code closed: last member $userId left")
                return@withLock LeaveResult.Success(roomGone = true)
            }

            // Host migration: if the host is the one leaving, promote the
            // longest-tenured remaining human. Without this the room would keep a
            // stale `hostUserId` pointing at someone who's no longer a
            // member — start-game permissions break, the UI shows a ghost
            // host, the next leave loops.
            val nextHostUserId = if (current.hostUserId == userId) {
                nextHumanHost(remaining)
            } else {
                current.hostUserId
            }

            val next = current.copy(
                hostUserId = nextHostUserId,
                members = remaining,
            )
            state.update(next)
            persist(next)
            if (nextHostUserId != current.hostUserId) {
                log.info("Room $code: $userId left (was host); host migrated to $nextHostUserId, ${remaining.size} remain")
            } else {
                log.info("Room $code: $userId left, ${remaining.size} remain")
            }
            LeaveResult.Success(roomGone = false)
        }
        closedRoom?.let { roomClosedListener.onRoomClosed(it) }
        return result
    }

    override suspend fun addBot(
        code: String,
        requestedBy: UserId,
        difficulty: BotDifficulty,
        seatIndex: Int?,
        revealed: Boolean,
    ): AddBotResult = mutex.withLock {
        val state = rooms[code] ?: return@withLock AddBotResult.RoomNotFound
        val current = state.room
        if (!current.wieldsHostPowers(requestedBy)) return@withLock AddBotResult.NotHost
        if (current.status != RoomStatus.Lobby) return@withLock AddBotResult.NotJoinable(current.status)
        if (current.isFull) return@withLock AddBotResult.Full

        val seat = seatIndex ?: nextFreeSeat(current)
        if (seat !in 0 until current.maxSeats) return@withLock AddBotResult.SeatTaken
        if (current.members.any { it.seatIndex == seat }) return@withLock AddBotResult.SeatTaken

        val next = current.copy(
            members = (current.members + newBotMember(current, difficulty, revealed, seat)).sortedBy { it.seatIndex },
        )
        state.update(next)
        persist(next)
        AddBotResult.Success(next)
    }

    override suspend fun fillBotsUpTo(
        code: String,
        requestedBy: UserId,
        target: Int,
        difficulty: BotDifficulty,
        revealed: Boolean,
    ): AddBotResult = mutex.withLock {
        val state = rooms[code] ?: return@withLock AddBotResult.RoomNotFound
        var current = state.room
        if (!current.wieldsHostPowers(requestedBy)) return@withLock AddBotResult.NotHost
        if (current.status != RoomStatus.Lobby) return@withLock AddBotResult.NotJoinable(current.status)

        while (current.members.size < target && !current.isFull) {
            val seat = nextFreeSeat(current)
            current = current.copy(
                members = (current.members + newBotMember(current, difficulty, revealed, seat)).sortedBy { it.seatIndex },
            )
        }
        state.update(current)
        persist(current)
        AddBotResult.Success(current)
    }

    private fun newBotMember(room: Room, difficulty: BotDifficulty, revealed: Boolean, seat: Int): RoomMember {
        val personality = pickBotPersonality(room, difficulty)
        return RoomMember(
            userId = UserId(UUID.randomUUID()),
            // Revealed bots wear their personality name (Jane/David/…), matching
            // the solo-game roster. A hidden bot would draw a human-style name
            // from a pool instead; not needed until matchmaking auto-fill ships.
            displayName = personality.name,
            seatIndex = seat,
            joinedAt = clock.now(),
            // Bots are always present: connected + no disconnect stamp means the
            // reaper (which requires !isConnected) can never free their seat.
            isConnected = true,
            disconnectedAt = null,
            // The reserved robot emoji is the wire signal for "revealed bot".
            // A hidden bot would carry a normal avatar; left blank here since
            // this slice only produces revealed bots.
            avatarEmoji = if (revealed) RESERVED_BOT_AVATAR_EMOJI else "",
            avatarBackgroundColor = null,
            bot = BotSeat(personality = personality, difficulty = difficulty, revealed = revealed),
        )
    }

    override suspend fun removeBot(
        code: String,
        requestedBy: UserId,
        botUserId: UserId,
    ): RemoveBotResult = mutex.withLock {
        val state = rooms[code] ?: return@withLock RemoveBotResult.RoomNotFound
        val current = state.room
        if (!current.wieldsHostPowers(requestedBy)) return@withLock RemoveBotResult.NotHost
        val target = current.members.firstOrNull { it.userId == botUserId }
        if (target?.bot == null) return@withLock RemoveBotResult.NotABot
        val next = current.copy(members = current.members.filterNot { it.userId == botUserId })
        state.update(next)
        persist(next)
        RemoveBotResult.Success(next)
    }

    override suspend fun trimBotForNewHumans(code: String, handNumber: Int): UserId? = mutex.withLock {
        val state = rooms[code] ?: return@withLock null
        val current = state.room

        // Only a public table sheds bots — Open/Private tables are host-run and
        // their bots are a deliberate host choice, not a matchmaking placeholder.
        if (current.visibility != RoomVisibility.Public) return@withLock null

        // Idempotent per hand: the trim collector fires once per remaining
        // socket subscriber, so the first call for this (code, handNumber) trims
        // and the rest no-op. <= guards a stale/replayed lower hand number too.
        val alreadyTrimmed = lastBotTrimHand[code]
        if (alreadyTrimmed != null && handNumber <= alreadyTrimmed) return@withLock null

        // "Rescued" means two or more real humans are now seated. Below that the
        // table is still a lone human vs bots (a real-money practice table) and
        // keeps every bot.
        val humans = current.members.count { !it.isBot }
        val bots = current.members.count { it.isBot }
        if (humans < 2 || bots == 0) return@withLock null

        // Gentle landing: don't strip a freshly-rescued pair down to a bare
        // heads-up table. While the table is still short on humans, hold a small
        // bot cushion so it keeps at least [MIN_TABLE_BODIES] players; only trim
        // past that once enough humans ([COMFORTABLE_HUMAN_COUNT]) are seated to
        // carry the table themselves. The held cushion bot still bows out on its
        // own — dropped the moment a third human arrives, or when it busts (the
        // next-hand deal already skips a zero-stack seat). So the table always
        // converges to all-human, just without the abrupt drop.
        val cushionNeeded = humans < COMFORTABLE_HUMAN_COUNT
        if (cushionNeeded && humans + bots <= MIN_TABLE_BODIES) return@withLock null
        val victim = current.members.first { it.isBot }

        // Stamp the hand even though we trimmed, so a duplicate collector call
        // for the same hand can't trim a second bot.
        lastBotTrimHand[code] = handNumber
        val next = current.copy(members = current.members.filterNot { it.userId == victim.userId })
        state.update(next)
        persist(next)
        log.info(
            "Room $code: trimmed bot ${victim.userId} for new humans (hand $handNumber, " +
                "$humans humans, ${next.members.count { it.isBot }} bots remain)",
        )
        victim.userId
    }

    override suspend fun markConnected(code: String, userId: UserId, connected: Boolean): Room? = mutex.withLock {
        val state = rooms[code] ?: return@withLock null
        val current = state.room
        val member = current.memberFor(userId) ?: return@withLock current
        if (member.isConnected == connected) return@withLock current
        val now = clock.now()
        val next = current.copy(
            members = current.members.map { m ->
                if (m.userId == userId) {
                    // The sweep reads this stamp to decide grace-window expiry.
                    m.copy(
                        isConnected = connected,
                        disconnectedAt = if (connected) null else now,
                    )
                } else m
            },
        )
        state.update(next)
        persist(next)
        next
    }

    override suspend fun openSocketConnection(code: String, userId: UserId): Long? = mutex.withLock {
        val state = rooms[code] ?: return@withLock null
        val current = state.room
        val member = current.memberFor(userId) ?: return@withLock null
        val id = ++nextConnectionId
        connectionIds[code to userId] = id
        // Same presence effect as markConnected(true): flip connected + clear the
        // seat-grace stamp. Skip the rebuild (and its flow emission) when nothing
        // actually changes — a reconnect onto an already-live member only needs the
        // bumped id above.
        if (!member.isConnected || member.disconnectedAt != null) {
            val next = current.copy(
                members = current.members.map { m ->
                    if (m.userId == userId) m.copy(isConnected = true, disconnectedAt = null) else m
                },
            )
            state.update(next)
            persist(next)
        }
        id
    }

    override suspend fun closeSocketConnectionIfCurrent(
        code: String,
        userId: UserId,
        connectionId: Long,
    ): Room? = mutex.withLock {
        // Superseded socket: the member reconnected on a newer socket (which bumped
        // the id) before this close ran. Ignore it — flipping the live member
        // disconnected here would arm a reaper against a connected seat.
        if (connectionIds[code to userId] != connectionId) return@withLock null
        connectionIds.remove(code to userId)
        val state = rooms[code] ?: return@withLock null
        val current = state.room
        val member = current.memberFor(userId) ?: return@withLock null
        // Already down (defensive — a matching id closes exactly once): nothing to
        // do, and returning null keeps the route from arming a duplicate reaper.
        if (!member.isConnected) return@withLock null
        val now = clock.now()
        val next = current.copy(
            members = current.members.map { m ->
                if (m.userId == userId) m.copy(isConnected = false, disconnectedAt = now) else m
            },
        )
        state.update(next)
        persist(next)
        next
    }

    override suspend fun markPlaying(code: String): Room? = mutex.withLock {
        val state = rooms[code] ?: return@withLock null
        val current = state.room
        if (current.status == RoomStatus.Playing) return@withLock current
        val next = current.copy(status = RoomStatus.Playing)
        state.update(next)
        persist(next)
        next
    }

    override suspend fun markFinished(code: String): Room? = mutex.withLock {
        val state = rooms[code] ?: return@withLock null
        val current = state.room
        // A room that never left the lobby has no match to finish — leave it be.
        if (current.status == RoomStatus.Lobby) return@withLock current
        val next = current.copy(status = RoomStatus.Finished)
        state.update(next)
        persist(next)
        next
    }

    override suspend fun find(code: String): Room? = mutex.withLock {
        (rooms[code] ?: hydrateLocked(code))?.room
    }

    override suspend fun observe(code: String): Flow<Room>? = mutex.withLock {
        (rooms[code] ?: hydrateLocked(code))?.flow?.asStateFlow()
    }

    override suspend fun snapshot(): List<Room> = mutex.withLock {
        // Stable order by creation time keeps the admin dashboard scan
        // predictable; ties (same instant from FixedClock) fall back to
        // code so the output is fully deterministic.
        rooms.values.map { it.room }
            .sortedWith(compareBy({ it.createdAt }, { it.code }))
    }

    override suspend fun sweepDisconnected(maxIdle: Duration): RoomSweepResult {
        val closedRooms = mutableListOf<Room>()
        val result = mutex.withLock {
            val cutoff = clock.now() - maxIdle
            val roomsSeen = rooms.size
            var membersReaped = 0
            var roomsReaped = 0

            // Iterate via a snapshot of entries — we may remove entries mid-loop.
            val codes = rooms.keys.toList()
            for (code in codes) {
                val state = rooms[code] ?: continue
                val current = state.room
                // create() and join() both stamp disconnectedAt = now, so
                // "joined-but-never-opened-a-socket" ages into sweep eligibility
                // at the same rate as a clean drop.
                val toReap = current.members.filter { member ->
                    val droppedAt = member.disconnectedAt
                    !member.isConnected && droppedAt != null && droppedAt <= cutoff
                }
                if (toReap.isEmpty()) continue

                val survivors = current.members - toReap.toSet()
                membersReaped += toReap.size
                if (survivors.isEmpty() || survivors.all { it.isBot }) {
                    // Sweep emptied the room — or left only bots, which we treat the
                    // same (see leave()). GC it + close its session after the lock.
                    rooms.remove(code)
                    forget(code)
                    closedRooms += current
                    roomsReaped++
                    // No flow update — the room is gone and any straggling
                    // subscribers will simply stop receiving emissions.
                } else {
                    // Migrate the host if the sweep reaped them — same ghost-host
                    // fix as leave(), which the batch sweep path was missing.
                    val hostReaped = toReap.any { it.userId == current.hostUserId }
                    val nextHostUserId =
                        if (hostReaped) nextHumanHost(survivors) else current.hostUserId
                    val swept = current.copy(hostUserId = nextHostUserId, members = survivors)
                    state.update(swept)
                    persist(swept)
                }
            }
            // Durable backstop: reclaim persisted rooms with no in-memory owner.
            // The per-disconnect reaper + the loop above only ever touch rooms
            // loaded in `rooms`; a process death leaves persisted rooms behind with
            // no owner and nothing else deletes them. Anything still live (in
            // `rooms`) is excluded so a long-running game is never swept. Best-effort
            // — a DB hiccup here must not fail the in-memory sweep that already ran.
            // Right after a restart nothing is loaded yet, so every persisted room
            // looks orphaned. Wait until players have had the whole idle window to
            // reconnect (which hydrates their room) before deleting any.
            val orphansReaped = if (startedAt > cutoff) {
                0
            } else {
                Catching { store.deleteStaleRooms(cutoff, keepCodes = rooms.keys.toSet()) }
                    .onFailure { log.warn("Durable stale-room sweep failed", it) }
                    .getOrNull() ?: 0
            }

            RoomSweepResult(
                membersReaped = membersReaped,
                roomsReaped = roomsReaped,
                roomsSeen = roomsSeen,
                orphanedRoomsReaped = orphansReaped,
            )
        }
        closedRooms.forEach { roomClosedListener.onRoomClosed(it) }
        return result
    }

    override suspend fun reapIfStillDisconnected(
        code: String,
        userId: UserId,
        expectedDisconnectedAt: Instant,
    ): Boolean {
        var closedRoom: Room? = null
        val reaped = mutex.withLock {
            val state = rooms[code] ?: return@withLock false
            val current = state.room
            val member = current.memberFor(userId) ?: return@withLock false
            // Only reap when the disconnect we're scheduled for is the one
            // still in place. A reconnect (disconnectedAt == null) or a
            // re-disconnect (different stamp) means a fresh timer was
            // scheduled and this call must no-op.
            if (member.isConnected || member.disconnectedAt != expectedDisconnectedAt) {
                return@withLock false
            }
            val survivors = current.members - member
            if (survivors.isEmpty() || survivors.all { it.isBot }) {
                rooms.remove(code)
                forget(code)
                closedRoom = current
                log.info("Room $code: reaped $userId after disconnect grace; only bots/none left, closed")
            } else {
                // Migrate the host if the reaped member was it — without this the
                // room keeps a ghost host pointer (the reaped, now-gone host), so
                // the survivor can never start the next hand on a private table
                // and the room is stranded. The leave() path already did this; the
                // grace-reaper path was silently missing it.
                val nextHostUserId =
                    if (current.hostUserId == userId) nextHumanHost(survivors) else current.hostUserId
                val swept = current.copy(hostUserId = nextHostUserId, members = survivors)
                state.update(swept)
                persist(swept)
                if (nextHostUserId != current.hostUserId) {
                    log.info("Room $code: reaped $userId (was host) after grace; host migrated to $nextHostUserId, ${survivors.size} remain")
                } else {
                    log.info("Room $code: reaped $userId after disconnect grace, ${survivors.size} remain")
                }
            }
            true
        }
        closedRoom?.let { roomClosedListener.onRoomClosed(it) }
        return reaped
    }

    /**
     * Write-through the full room snapshot. Best-effort (mirrors the B0 session
     * persist): a DB hiccup must never break a live lobby, so a failure is
     * logged and the in-memory state — which stays authoritative while the room
     * is loaded — carries on. Durability is a restart backstop, not a
     * gate on the response.
     */
    private suspend fun persist(room: Room) {
        Catching { store.save(room) }
            .onFailure { log.warn("Room ${room.code} persist failed", it) }
    }

    /** Write-through a room deletion. Best-effort, same rationale as [persist]. */
    private suspend fun forget(code: String) {
        // Drop the per-room trim bookkeeping along with the room — a future code
        // reuse (astronomically unlikely, but cheap to be correct) starts clean.
        lastBotTrimHand.remove(code)
        connectionIds.keys.removeAll { it.first == code }
        Catching { store.delete(code) }
            .onFailure { log.warn("Room $code delete-persist failed", it) }
    }

    /**
     * Pull a room the in-memory map has no entry for from the durable store and
     * install it as a fresh [RoomState] (so observers attach to a live flow).
     * This is the server-restart recovery path: the first [find] / [observe] for
     * a persisted code rehydrates it. Members come back disconnected — sockets
     * re-establish presence, and the disconnect-grace sweep (its `disconnectedAt`
     * stamps survived) reaps any that never return. Caller must hold [mutex].
     */
    private suspend fun hydrateLocked(code: String): RoomState? {
        rooms[code]?.let { return it }
        val loaded = Catching { store.load(code) }
            .onFailure { log.warn("Room $code hydrate failed", it) }
            .getOrNull() ?: return null
        val state = RoomState(room = loaded.copy(standingTable = findStandingTable(code)))
        rooms[code] = state
        log.info("Room $code hydrated from durable store after a cache miss")
        return state
    }

    /** Best-effort: a room without its standing summary still plays; the next refresh restores it. */
    private suspend fun findStandingTable(code: String) =
        Catching { standingTables.find(code) }
            .onFailure { log.warn("Room $code standing table lookup failed", it) }
            .getOrNull()

    /**
     * The member to promote to host when the current host departs (leaves, is
     * reaped, or is swept), given the [survivors]. Longest-tenured human wins,
     * ties broken by lowest seat. Prefers humans so the host pointer never lands
     * on a bot — a bot has no socket and can't start a hand, which would strand a
     * private table. Callers reach this only when survivors contain a human
     * (all-bot rooms are GC'd first), so the filter is always non-empty.
     */
    private fun nextHumanHost(survivors: List<RoomMember>): UserId =
        survivors.filter { !it.isBot }.minWith(compareBy({ it.joinedAt }, { it.seatIndex })).userId

    /**
     * The robot emoji is reserved as the bot avatar — opponents read it as
     * "this seat is a backend bot." A human must never broadcast it (an old
     * or third-party client could put it on a profile), so we strip it to
     * blank here at the one chokepoint every member flows through. Blank
     * renders as initials downstream — the same fallback as a member with no
     * avatar — so the human appears as a normal player, never as a bot.
     * Mirrors `BotAvatarEmoji` in `:libraries:cards` (the server doesn't
     * depend on that client module; this is the deliberate cross-boundary
     * duplicate, like the avatar starter-pack fallback list).
     */
    private fun sanitizeMemberAvatar(emoji: String): String =
        if (emoji == RESERVED_BOT_AVATAR_EMOJI) "" else emoji

    /**
     * Pick a personality for a new bot that, where possible, differs from the
     * bots already seated so a multi-bot table spans archetypes instead of
     * cloning one name. [BotPersonality.forDifficulty] already orders its roster
     * to span archetypes; we ask for one more than the seated-bot count and take
     * the first not already in use, falling back to the last (a duplicate, which
     * is unavoidable once the roster of 5 is exhausted).
     */
    private fun pickBotPersonality(room: Room, difficulty: BotDifficulty): BotPersonality {
        val seatedBotNames = room.members.mapNotNull { it.bot?.personality?.name }.toSet()
        val candidates = BotPersonality.forDifficulty(difficulty, seatedBotNames.size + 1)
        return candidates.firstOrNull { it.name !in seatedBotNames } ?: candidates.last()
    }

    /** Lowest unused seat index — keeps the seating chart stable as people leave + rejoin. */
    private fun nextFreeSeat(room: Room): Int {
        val taken = room.members.map { it.seatIndex }.toSet()
        for (i in 0 until room.maxSeats) if (i !in taken) return i
        error("No free seats in room ${room.code}")
    }

    companion object {
        const val CODE_LENGTH = 6
        // Unambiguous alphabet — drops 0/O, 1/I/L. 31 chars × 6 length
        // = ~890 million combos.
        const val CODE_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
        private const val MAX_CODE_RETRIES = 50

        /** The bot avatar emoji a human member may never carry. */
        const val RESERVED_BOT_AVATAR_EMOJI = "🤖"

        /**
         * Smallest body count a rescued public table is trimmed down to while it's
         * still short on humans — a 3-handed table reads as a real game, where a
         * bare heads-up (two humans, no cushion) can feel like a dead lobby. The
         * cushion is disclosed bots that bow out as humans arrive or as they bust.
         */
        private const val MIN_TABLE_BODIES = 3

        /**
         * At this many real humans a public table carries itself, so the bot
         * cushion is dropped entirely and it trims all the way to all-human.
         */
        private const val COMFORTABLE_HUMAN_COUNT = 3
    }
}
