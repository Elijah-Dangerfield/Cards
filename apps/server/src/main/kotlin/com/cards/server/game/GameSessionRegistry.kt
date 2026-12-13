package com.dangerfield.cards.server.game

import com.dangerfield.cards.libraries.core.Catching
import com.dangerfield.cards.libraries.gameplay.Deck
import com.dangerfield.cards.libraries.gameplay.GameState
import com.dangerfield.cards.libraries.gameplay.PlayerIntent
import com.dangerfield.cards.libraries.gameplay.RoomSettings
import com.dangerfield.cards.server.di.ServerScope
import com.dangerfield.cards.server.domain.HandOutcome
import com.dangerfield.cards.server.domain.HandTogether
import com.dangerfield.cards.server.domain.HandsFinishedRepository
import com.dangerfield.cards.server.domain.NoOpHandsFinishedRepository
import com.dangerfield.cards.server.domain.NoOpRecentOpponentsRepository
import com.dangerfield.cards.server.domain.NoOpServerWitnessedAchievements
import com.dangerfield.cards.server.domain.RecentOpponentsRepository
import com.dangerfield.cards.server.domain.ServerWitnessedAchievements
import com.dangerfield.cards.server.domain.UserId
import com.dangerfield.cards.server.plugins.SpanAttrs
import com.dangerfield.cards.server.plugins.withRootSpan
import com.dangerfield.cards.server.plugins.withSpan
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.tatarka.inject.annotations.Inject
import org.slf4j.LoggerFactory
import software.amazon.lastmile.kotlin.inject.anvil.ContributesBinding
import software.amazon.lastmile.kotlin.inject.anvil.SingleIn
import java.util.UUID
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/**
 * One [GameSession] per active room. Lifecycle:
 *
 *  - [startHand] creates (or reuses) a session for the room and runs
 *    the engine's `startHand` under the session's mutex. The room
 *    transition to `RoomStatus.Playing` is the caller's job (lives in
 *    `RoomService.markPlaying`).
 *  - [applyIntent] / [requestNextHand] proxy into the session.
 *  - [observeSession] is the socket publisher's subscription point —
 *    fires once on subscribe with whatever's currently registered, then
 *    again whenever sessions come and go. Lets each connected client
 *    pick up game frames the moment the host's StartHand creates the
 *    session, without polling.
 *  - [peek] is the synchronous lookup; mostly useful in tests + one-off
 *    code paths.
 *  - [end] drops the session.
 *
 * Threading: a Mutex serializes registry mutations (create / drop) so
 * the observable map stays consistent. Per-session mutation is
 * serialized by a Mutex inside [GameSession] itself. The two layers
 * handle different concerns — don't merge.
 *
 * Persistence: a session writes through to [SessionSnapshotStore] (the B0
 * `room_sessions` table) at hand boundaries — not on every action; see
 * [GameSession.persistCheckpoint]. On a request
 * for a code that isn't in memory, the registry first asks the store
 * whether a snapshot exists and hydrates a fresh session from it — that
 * is the server-restart-mid-hand recovery path. Tests that don't want
 * Postgres in the loop inject [NoOpSessionSnapshotStore].
 *
 * Bots: the registry doesn't know or care about bots; they're just
 * another `SeatOccupant` with `isBot = true`. Phase 3 adds a server
 * coroutine that observes [GameSession.state] and submits intents on
 * the bot's behalf via [applyIntent] with a `"bot-..."` actorUserId.
 */
interface GameSessionRegistry {
    suspend fun startHand(
        code: String,
        occupants: List<SeatOccupant>,
        settings: RoomSettings,
    ): IntentResult

    suspend fun applyIntent(
        code: String,
        actorUserId: String,
        intent: PlayerIntent,
        clientNonce: String,
    ): IntentResult

    suspend fun requestNextHand(
        code: String,
        actorUserId: String,
        clientNonce: String,
    ): IntentResult

    /**
     * Fold [userId]'s seat out of the live hand because they left or were
     * reaped from the room mid-hand. Resolves via [peek] (no hydrate — a
     * leave only matters while a live in-memory session exists) and delegates
     * to [GameSession.forfeitSeat]. Idempotent and a no-op (Accepted) when no
     * session is registered for [code]. Keeps the table from stalling on a
     * gone player and lets the hand resolve for whoever remains.
     */
    suspend fun forfeitSeat(code: String, userId: String): IntentResult

    /**
     * Buy [userId]'s busted seat back into the table. Resolves via [peek]
     * (no hydrate — a rebuy only matters while a live in-memory session
     * exists) and delegates to [GameSession.rebuy]. Rejected when no session
     * is registered for [code], in which case [authorizeBuyIn] never runs.
     *
     * The route still owns the wallet debit — it passes it as [authorizeBuyIn],
     * which the session invokes under its own lock once the seat is confirmed
     * busted. See [GameSession.rebuy] for why the ordering matters.
     */
    suspend fun rebuy(
        code: String,
        userId: String,
        clientNonce: String,
        authorizeBuyIn: suspend () -> IntentResult = { IntentResult.Accepted },
    ): IntentResult

    /**
     * Queue a player who joined the room mid-hand to be dealt in at the next
     * hand boundary (true mid-hand join). Resolves via [peek] and delegates to
     * [GameSession.queueJoiner]; a no-op when no live session exists (the table
     * is between games, so a normal next [startHand] from the room already seats
     * them). [dequeueJoiner] drops one who left before being seated.
     */
    suspend fun queueJoiner(code: String, occupant: SeatOccupant)

    suspend fun dequeueJoiner(code: String, userId: String)

    /**
     * Permanently drop [userId] from this session's future hands. Resolves via
     * [peek] (no hydrate — only matters while a live session exists) and
     * delegates to [GameSession.removePlayer]. Used both for a human who left
     * (so their seat isn't re-dealt — the ghost-seat fix) and for a bot trimmed
     * out as real players arrive on a public table. A no-op when no session is
     * registered for [code].
     */
    suspend fun removePlayer(code: String, userId: String)

    /**
     * Fan a table emote out to every socket in the room. Resolves to the
     * in-memory session via [peek] (no hydrate — emotes only matter while
     * a hand is live and someone's watching the table) and delegates to
     * [GameSession.emitEmoji]. Rejected when no session is registered for
     * [code].
     */
    fun broadcastEmoji(code: String, actorUserId: String, emoji: String): IntentResult

    /**
     * Synchronous lookup of an in-memory session. Returns null when the
     * registry doesn't currently hold one for [code] — does **not**
     * consult the snapshot store. Mostly for tests and one-off code
     * paths; production subscribers use [observeSession] so they pick
     * up the session at its moment of birth and use [findOrHydrate] when
     * they explicitly need the post-restart recovery path.
     */
    fun peek(code: String): GameSession?

    /**
     * Suspending lookup that also hydrates from the snapshot store on
     * miss. Use this when callers (HTTP routes, WS connection setup)
     * need to discover whether a durable session exists for the code,
     * even after a server restart.
     */
    suspend fun findOrHydrate(code: String): GameSession?

    /**
     * Reactive lookup. Emits the current session for [code] (null if
     * none) on subscribe and re-emits whenever the registry creates or
     * drops a session for that code. Used by the socket publisher to
     * `flatMapLatest` into the session's state / events streams.
     */
    fun observeSession(code: String): Flow<GameSession?>

    /**
     * Drop the session for [code]. Called when the room closes or the
     * last player leaves. Removes the durable snapshot too so a future
     * lookup doesn't resurrect the dead session.
     */
    suspend fun end(code: String)

    /**
     * Persist every live room's current state, mid-hand included.
     *
     * Normal play only checkpoints at hand boundaries, which is the right
     * recovery point for a crash but would rewind any hand in progress on an
     * ordinary redeploy. Call this on a graceful stop so in-flight hands
     * survive it. Best-effort: an individual room's write failing is logged,
     * not raised.
     */
    suspend fun flushSnapshots()
}

@SingleIn(ServerScope::class)
@ContributesBinding(ServerScope::class)
@Inject
@OptIn(ExperimentalTime::class)
class DefaultGameSessionRegistry(
    private val snapshotStore: SessionSnapshotStore,
    private val clock: Clock,
    // Last + defaulted so existing positional constructions stay valid. DI
    // resolves the real binding here; the default only serves direct
    // construction in tests that don't care about the counter.
    private val handsFinishedRepository: HandsFinishedRepository = NoOpHandsFinishedRepository,
    private val serverWitnessedAchievements: ServerWitnessedAchievements = NoOpServerWitnessedAchievements,
    private val recentOpponentsRepository: RecentOpponentsRepository = NoOpRecentOpponentsRepository,
    // Scope the per-session bot drivers launch on. SupervisorJob so one bot's
    // failure can't tear down the others. Defaulted for direct test construction.
    private val botDriverScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    // The universal between-hands beat: how long every auto-advancing table holds
    // before dealing the next hand, so a player sees the result and can leave with
    // their winnings first. Defaulted to production (8s); integration tests over
    // the real wire shrink it so a multi-hand test isn't gated on real seconds per
    // hand boundary.
    private val nextHandBeatMs: Long = 8_000,
    // Fixed per-bot-turn pause override, in ms. Null keeps the production
    // humanlike timing ([serverThinkDelayMs]); a value pins every bot turn to it
    // so an integration test over the real wire isn't gated on real bot
    // think-time (which can tank to several seconds). A scalar — not the driver's
    // delay function — so callers needn't see the bots types.
    private val botThinkDelayMsOverride: Long? = null,
    // Rebuy-grace window before a heads-up bust resolves to a terminal match-over
    // (MP-14). Defaulted to production; integration tests over the real wire shrink
    // it so a bust-to-resolution test isn't gated on the real 60s.
    private val matchOverGraceMillis: Long = MatchOverGraceDriver.DEFAULT_GRACE_MILLIS,
    // Test seam (MP-18): resolves a scripted deck per (room, hand) so integration
    // tests can force busts / chops / side pots over the real wire. Returns null
    // in production → each hand deals a freshly shuffled deck.
    private val deckSource: (code: String, handNumber: Int) -> Deck? = { _, _ -> null },
    private val roomMembership: RoomMembership = RoomMembership.Unknown,
) : GameSessionRegistry {
    // StateFlow (not ConcurrentHashMap) so subscribers can observe the
    // moment a session for their code shows up. The mutex serializes
    // the read-modify-write of the map so two concurrent startHand
    // requests don't lose a session to last-writer-wins.
    private val mutex = Mutex()
    private val sessions = MutableStateFlow<Map<String, GameSession>>(emptyMap())
    // Parallel to [sessions], keyed by code. Mutated only under [mutex] in
    // createSession / end, so it stays consistent with the session map.
    private val botDrivers = mutableMapOf<String, ServerBotDriver>()
    // Parallel to [sessions], keyed by code. Enforces the per-turn time limit
    // for human seats. Same lifecycle as [botDrivers] — spawned in createSession,
    // cancelled in end. Mutated only under [mutex].
    private val turnTimerDrivers = mutableMapOf<String, TurnTimerDriver>()
    // Parallel to [sessions], keyed by code. Resolves the heads-up dead-end (one
    // player busted, no rebuy) to a terminal match-over. Same lifecycle as the
    // other drivers — spawned in createSession, cancelled in end, mutated only
    // under [mutex].
    private val matchOverGraceDrivers = mutableMapOf<String, MatchOverGraceDriver>()

    override suspend fun startHand(
        code: String,
        occupants: List<SeatOccupant>,
        settings: RoomSettings,
    ): IntentResult {
        val session = obtain(code)
        // Seed the driver's personality roster from this hand's occupants before
        // the hand opens, so the first bot to act already knows how to play.
        peekDriver(code)?.updateRoster(occupants)
        return session.startHand(occupants, settings)
    }

    override suspend fun applyIntent(
        code: String,
        actorUserId: String,
        intent: PlayerIntent,
        clientNonce: String,
    ): IntentResult = findOrHydrate(code)
        ?.applyIntent(actorUserId, intent, clientNonce)
        ?: IntentResult.Rejected("no game session for room $code")

    override suspend fun requestNextHand(
        code: String,
        actorUserId: String,
        clientNonce: String,
    ): IntentResult {
        val session = findOrHydrate(code) ?: return IntentResult.Rejected("no game session for room $code")
        return session.requestNextHand(actorUserId, clientNonce, roomMembers = currentMembers(code))
    }

    private suspend fun currentMembers(code: String): Set<String>? =
        Catching { roomMembership.memberIds(code) }
            .onFailure { log.warn("Room membership read failed for room {}", code, it) }
            .getOrNull()

    override suspend fun forfeitSeat(code: String, userId: String): IntentResult =
        peek(code)?.forfeitSeat(userId) ?: IntentResult.Accepted

    override suspend fun rebuy(
        code: String,
        userId: String,
        clientNonce: String,
        authorizeBuyIn: suspend () -> IntentResult,
    ): IntentResult =
        peek(code)?.rebuy(userId, clientNonce, authorizeBuyIn)
            ?: IntentResult.Rejected("no game session for room $code")

    override suspend fun queueJoiner(code: String, occupant: SeatOccupant) {
        peek(code)?.queueJoiner(occupant)
    }

    override suspend fun dequeueJoiner(code: String, userId: String) {
        peek(code)?.dequeueJoiner(userId)
    }

    override suspend fun removePlayer(code: String, userId: String) {
        peek(code)?.removePlayer(userId)
    }

    override fun broadcastEmoji(code: String, actorUserId: String, emoji: String): IntentResult =
        peek(code)?.emitEmoji(actorUserId, emoji)
            ?: IntentResult.Rejected("no game session for room $code")

    override fun peek(code: String): GameSession? = sessions.value[code]

    override suspend fun findOrHydrate(code: String): GameSession? {
        sessions.value[code]?.let { return it }
        val snapshot = snapshotStore.readByCode(code) ?: return null
        return mutex.withLock {
            sessions.value[code]?.let { return@withLock it }
            val hydrated = createSession(code = code, sessionId = snapshot.sessionId)
            hydrated.hydrate(snapshot.state, snapshot.lastKnownStacks)
            sessions.value = sessions.value + (code to hydrated)
            hydrated
        }
    }

    override fun observeSession(code: String): Flow<GameSession?> =
        sessions.asStateFlow().map { it[code] }.distinctUntilChanged()

    override suspend fun end(code: String) {
        mutex.withLock {
            sessions.value = sessions.value - code
            botDrivers.remove(code)?.cancel()
            turnTimerDrivers.remove(code)?.cancel()
            matchOverGraceDrivers.remove(code)?.cancel()
        }
        Catching { snapshotStore.deleteByCode(code) }
            .onFailure { log.warn("Failed to delete snapshot for room {} during end()", code, it) }
    }

    override suspend fun flushSnapshots() {
        // Read the map under the registry mutex, then write outside it: each
        // persist is a Supabase round-trip, and holding the registry lock
        // across all of them would block every room lookup on the way down.
        // Concurrent so one slow room can't eat the caller's whole budget.
        val live = mutex.withLock { sessions.value.values.toList() }
        coroutineScope {
            live.map { session -> async { session.persistNow() } }.awaitAll()
        }
    }

    private suspend fun persist(
        code: String,
        sessionId: UUID,
        state: GameState,
        lastKnownStacks: Map<String, Long>,
    ) {
        withSpan(
            name = "persist_snapshot",
            configure = {
                setAttribute(SpanAttrs.SessionId, sessionId.toString())
                setAttribute(SpanAttrs.RoomCode, code)
            },
        ) {
            Catching {
                snapshotStore.upsert(
                    SessionSnapshot(
                        sessionId = sessionId,
                        code = code,
                        state = state,
                        lastKnownStacks = lastKnownStacks,
                        updatedAt = clock.now(),
                    ),
                )
            }.onFailure { log.warn("Snapshot persist failed for room {} session {}", code, sessionId, it) }
        }
    }

    private fun peekDriver(code: String): ServerBotDriver? = botDrivers[code]

    private suspend fun obtain(code: String): GameSession {
        sessions.value[code]?.let { return it }
        val snapshot = snapshotStore.readByCode(code)
        return mutex.withLock {
            sessions.value[code] ?: run {
                val fresh = if (snapshot != null) {
                    createSession(code = code, sessionId = snapshot.sessionId)
                        .also { it.hydrate(snapshot.state, snapshot.lastKnownStacks) }
                } else {
                    createSession(code = code, sessionId = UUID.randomUUID())
                }
                sessions.value = sessions.value + (code to fresh)
                fresh
            }
        }
    }

    // Always called under [mutex] (obtain / findOrHydrate), so mutating
    // [botDrivers] here is safe. Spawns and starts the session's bot driver so
    // it's ready before the first hand opens (and re-spawns on a hydrate).
    private fun createSession(code: String, sessionId: UUID): GameSession {
        val session = GameSession(
            id = sessionId,
            deckFactory = { handNumber -> deckSource(code, handNumber) ?: Deck.shuffled() },
            onStateChange = { state, lastKnownStacks ->
                persist(code = code, sessionId = sessionId, state = state, lastKnownStacks = lastKnownStacks)
            },
            // Counters, achievement grants and the recently-played-with shelf are
            // best-effort bookkeeping (every write below is already wrapped in
            // Catching and logged rather than surfaced). Running them inline made
            // every hand boundary cost a serial chain of Supabase round-trips —
            // ~1.7s in prod for a two-human table — with the room mutex held, so
            // nobody at the table could act until the last grant returned.
            onHandFinished = { outcome ->
                botDriverScope.launch {
                    withRootSpan(
                        name = "hand_finished",
                        configure = {
                            setAttribute(SpanAttrs.SessionId, sessionId.toString())
                            setAttribute(SpanAttrs.RoomCode, code)
                            setAttribute(SpanAttrs.HandNumber, outcome.handNumber.toLong())
                        },
                    ) {
                        recordHandsFinished(sessionId = sessionId, outcome = outcome)
                    }
                }
            },
        )
        botDrivers.remove(code)?.cancel()
        botDrivers[code] = ServerBotDriver(
            session = session,
            scope = botDriverScope,
            thinkDelay = botThinkDelayMsOverride
                ?.let { fixed -> { _, _, _ -> fixed } }
                ?: ::serverThinkDelayMs,
            clock = clock,
            nextHandBeatMs = nextHandBeatMs,
            roomMembers = { currentMembers(code) },
        ).also { it.start() }
        turnTimerDrivers.remove(code)?.cancel()
        turnTimerDrivers[code] = TurnTimerDriver(session = session, scope = botDriverScope).also { it.start() }
        matchOverGraceDrivers.remove(code)?.cancel()
        matchOverGraceDrivers[code] = MatchOverGraceDriver(
            session = session,
            scope = botDriverScope,
            clock = clock,
            graceMillis = matchOverGraceMillis,
        ).also { it.start() }
        return session
    }

    /**
     * Witness each human's finished-hand count, then re-evaluate the
     * server-witnessed achievements: the count-based ids off the
     * freshly-incremented count, and the per-hand-shape ids off this hand's
     * [HandOutcome]. Best-effort: a counter write or grant failing must
     * never break gameplay, so each is wrapped in [Catching]. A non-UUID
     * userId (a `"bot-..."` string slipping through, or a test fixture) is
     * skipped — only real Supabase users carry a server-witnessed count.
     * The count record runs *before* both [ServerWitnessedAchievements.evaluate]
     * and [ServerWitnessedAchievements.evaluateHand] so the count and the
     * cumulative outcome tallies (busts dealt, wins by fold) include the hand
     * just finished.
     */
    private suspend fun recordHandsFinished(sessionId: UUID, outcome: HandOutcome) {
        val handNumber = outcome.handNumber
        // Bots-only / solo table: a lone human (or none) with the rest of the
        // seats bots. Such a hand earns no MP credit — it isn't played against
        // real opponents — so it doesn't tick the server-witnessed finished-hand
        // count or its achievements ("Took a seat" and friends). Mirrors the
        // 2-human floor [recordRecentOpponents] already applies. Bots never enter
        // [HandOutcome.perHuman], so the human count is exactly its size.
        if (outcome.perHuman.size < 2) return
        for ((userIdString, playerOutcome) in outcome.perHuman) {
            val userId = Catching { UserId(UUID.fromString(userIdString)) }.getOrNull() ?: continue
            Catching {
                handsFinishedRepository.recordHandFinished(
                    userId = userId,
                    idempotencyKey = "$sessionId:$handNumber:$userIdString",
                    handSessionId = sessionId,
                    handNumber = handNumber,
                    bustsDealt = playerOutcome.bustsDealt,
                    wonByFold = playerOutcome.wonByFold,
                )
            }.onFailure { log.warn("hands_finished record failed for user {} hand {}", userIdString, handNumber, it) }
            Catching { serverWitnessedAchievements.evaluate(userId) }
                .onFailure { log.warn("server-witnessed eval failed for user {} hand {}", userIdString, handNumber, it) }
            Catching { serverWitnessedAchievements.evaluateHand(userId, playerOutcome) }
                .onFailure { log.warn("server-witnessed per-hand eval failed for user {} hand {}", userIdString, handNumber, it) }
        }
        recordRecentOpponents(sessionId, outcome)
    }

    /**
     * Record every human-vs-human pairing in this finished hand into the
     * recently-played-with shelf, both directions, with each pair's head-to-head
     * record (V91). Bots are absent from [HandOutcome.perHuman] so they never
     * enter a rivalry; a non-UUID key (a test fixture) is skipped. Best-effort:
     * a write failing must never break gameplay, so each is wrapped in
     * [Catching].
     *
     * One call per ordered pair, and each call is one increment, so the hand must
     * reach here exactly once. The dedup boundary upstream is the hands-finished
     * ledger's `(user, idempotency_key)` primary key; a hand observed twice after
     * a server restart carries the same session id and hand number, which is what
     * keeps the session count honest even if the row write is replayed.
     */
    private suspend fun recordRecentOpponents(sessionId: UUID, outcome: HandOutcome) {
        val humans = outcome.perHuman.mapNotNull { (id, playerOutcome) ->
            Catching { UserId(UUID.fromString(id)) }.getOrNull()?.let { it to playerOutcome }
        }
        if (humans.size < 2) return
        for ((viewer, viewerOutcome) in humans) {
            for ((opponent, opponentOutcome) in humans) {
                if (viewer == opponent) continue
                Catching {
                    recentOpponentsRepository.recordPlayedTogether(
                        userId = viewer,
                        opponentId = opponent,
                        hand = HandTogether(
                            sessionId = sessionId,
                            handNumber = outcome.handNumber,
                            viewerWon = viewerOutcome.won,
                            opponentWon = opponentOutcome.won,
                            potTotal = viewerOutcome.potTotal,
                        ),
                    )
                }.onFailure {
                    log.warn(
                        "recently-played-with record failed for {} vs {} hand {}",
                        viewer,
                        opponent,
                        outcome.handNumber,
                        it,
                    )
                }
            }
        }
    }

    private companion object {
        private val log = LoggerFactory.getLogger(DefaultGameSessionRegistry::class.java)
    }
}
