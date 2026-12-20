package com.dangerfield.cards.features.rooms.impl

import app.cash.turbine.test
import com.dangerfield.cards.libraries.core.logging.EXTRA_APP_EVENT
import com.dangerfield.cards.libraries.core.logging.KLog
import com.dangerfield.cards.libraries.core.logging.LogEntry
import com.dangerfield.cards.libraries.core.logging.LogId
import com.dangerfield.cards.libraries.core.logging.LogTree
import com.dangerfield.cards.libraries.flowroutines.AppCoroutineScope
import com.dangerfield.cards.libraries.flowroutines.testing.CoroutineTest
import com.dangerfield.cards.libraries.identity.auth.AuthRepository
import com.dangerfield.cards.libraries.identity.auth.AuthState
import com.dangerfield.cards.libraries.identity.auth.DeleteAccountOutcome
import com.dangerfield.cards.libraries.identity.auth.LinkEmailIdentityOutcome
import com.dangerfield.cards.libraries.identity.auth.LinkIdentityOutcome
import com.dangerfield.cards.libraries.identity.auth.OAuthProvider
import com.dangerfield.cards.libraries.identity.auth.RefreshOutcome
import com.dangerfield.cards.libraries.identity.auth.ResendOutcome
import com.dangerfield.cards.libraries.identity.auth.SendResetOutcome
import com.dangerfield.cards.libraries.identity.auth.SignInOutcome
import com.dangerfield.cards.libraries.identity.auth.SignUpOutcome
import com.dangerfield.cards.libraries.rooms.AddBotOutcome
import com.dangerfield.cards.libraries.rooms.CandidatesOutcome
import com.dangerfield.cards.libraries.rooms.ClientFrame
import com.dangerfield.cards.libraries.rooms.ClosedReason
import com.dangerfield.cards.libraries.rooms.CreateRoomOutcome
import com.dangerfield.cards.libraries.rooms.FindTableOutcome
import com.dangerfield.cards.libraries.rooms.GameplayFrame
import com.dangerfield.cards.libraries.rooms.GetActiveRoomsOutcome
import com.dangerfield.cards.libraries.rooms.JoinRoomOutcome
import com.dangerfield.cards.libraries.rooms.LeaveRoomOutcome
import com.dangerfield.cards.libraries.rooms.MatchmakingCandidate
import com.dangerfield.cards.libraries.rooms.MatchmakingRepository
import com.dangerfield.cards.libraries.rooms.PlayBotsOutcome
import com.dangerfield.cards.libraries.rooms.RemoveBotOutcome
import com.dangerfield.cards.libraries.rooms.Room
import com.dangerfield.cards.libraries.rooms.RoomConnection
import com.dangerfield.cards.libraries.rooms.RoomConnectionHandle
import com.dangerfield.cards.libraries.rooms.RoomMember
import com.dangerfield.cards.libraries.rooms.RoomRepository
import com.dangerfield.cards.libraries.rooms.RoomStatus
import com.dangerfield.cards.libraries.rooms.SubsidyBudgetOutcome
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runCurrent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds

/**
 * Pins [PublicSearchingViewModel]'s honest-matchmaking state machine: find →
 * watch for humans → hand off when a hand deals, or offer disclosed bots if the
 * long window elapses alone. Heavy use of in-memory fakes so the assertions stay
 * on the VM's branching.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PublicSearchingViewModelTest : CoroutineTest() {

    @Test
    fun start_autoSeatsViaFind_evenWhenSeveralTablesExist() = runUnitTest {
        // MP-35: two humans searching at once must converge with no manual step.
        // The server's find-or-create is the atomic authority — the client never
        // parks the second searcher on a "pick a table" list while the first
        // one sits waiting for a deal that can't start without them.
        val matchedRoom = roomOf(
            code = "AAA111",
            members = listOf(
                member("h1", "H1", isConnected = true),
                member(LOCAL_USER, "You", isConnected = false, seatIndex = 1),
            ),
        )
        val mm = FakeMatchmakingRepository(
            find = FindTableOutcome.Success(matchedRoom, created = false),
            candidates = candidatesOf(roomOf(code = "AAA111"), roomOf(code = "BBB222")),
        )
        val vm = buildVm(matchmaking = mm)
        runCurrent()

        // Capture before tearing down: on the pre-fix code this test fails, and
        // an assert firing before Cancel would leave the chooser's re-poll loop
        // spinning the virtual clock forever instead of reporting red.
        val findCalls = mm.findCalls
        val phase = vm.state.phase
        val joinedCode = vm.state.joinedRoom?.code
        vm.takeAction(PublicSearchingAction.Cancel)
        runCurrent()

        assertEquals(1, findCalls, "find-or-create runs immediately — the server picks the table")
        assertEquals(SearchPhase.Joined, phase, "matched into the pre-deal lobby, not a chooser")
        assertEquals("AAA111", joinedCode)
    }

    @Test
    fun onStart_findsTable_andStaysSearching() = runUnitTest {
        val mm = FakeMatchmakingRepository(find = FindTableOutcome.Success(roomOf(), created = true))
        val vm = buildVm(matchmaking = mm)
        runCurrent()

        assertEquals(1, mm.findCalls, "find-or-create runs straight away")
        assertEquals(0, mm.candidatesCalls, "no pre-browse — the server is the one picking tables")
        assertEquals(SearchPhase.Searching, vm.state.phase, "a fresh table means genuinely waiting")
        assertNull(vm.state.error)
    }

    @Test
    fun matchedIntoExistingTable_handsOffWhenTheDealLands() = runUnitTest {
        val conn = MutableSharedFlow<RoomConnection>(extraBufferCapacity = 8)
        val matched = roomOf(
            code = "AAA111",
            members = listOf(member(LOCAL_USER, "You", isConnected = true)),
        )
        val mm = FakeMatchmakingRepository(find = FindTableOutcome.Success(matched, created = false))
        val vm = buildVm(matchmaking = mm, rooms = FakeRoomRepository(connection = conn))
        runCurrent()
        assertEquals(SearchPhase.Joined, vm.state.phase, "matched → the pre-deal lobby")
        assertEquals("AAA111", vm.state.joinedRoom?.code, "the seated table is staged for the lobby")

        vm.eventFlow.test {
            // A snapshot with a second human keeps the staged room fresh…
            conn.emit(
                RoomConnection.Connected(
                    roomOf(
                        code = "AAA111",
                        members = listOf(
                            member(LOCAL_USER, "You", isConnected = true),
                            member("peer", "Peer", isConnected = true, seatIndex = 1),
                        ),
                    ),
                ),
            )
            runCurrent()
            assertEquals(SearchPhase.Joined, vm.state.phase, "still pre-deal until the hand deals")
            assertEquals(2, vm.state.joinedRoom?.members?.size, "the staged room tracks new arrivals")
            assertEquals(1, vm.state.realPlayersFound)

            // …and the server dealing flips us straight onto the live table.
            conn.emit(
                RoomConnection.Connected(
                    roomOf(
                        code = "AAA111",
                        status = RoomStatus.Playing,
                        members = listOf(
                            member(LOCAL_USER, "You", isConnected = true),
                            member("peer", "Peer", isConnected = true, seatIndex = 1),
                        ),
                    ),
                ),
            )
            val event = assertIs<PublicSearchingEvent.NavigateToTable>(awaitItem())
            assertEquals("AAA111", event.roomCode)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun genuineWaitMigration_staysOnTheRadar_notTheJoinedLobby() = runUnitTest {
        // ROOM-11 + ROOM-12: a wait-time consolidation into a discovered table is
        // still genuine waiting, so it must stay on the radar, never flip to the
        // explicit-join pre-deal lobby.
        val ownTable = roomOf(code = "MINE99", createdAtEpochMs = 2_000)
        val olderPeerTable = roomOf(code = "PEER11", createdAtEpochMs = 1_000)
        val mm = FakeMatchmakingRepository(
            find = FindTableOutcome.Success(ownTable, created = true),
            candidatesSequence = listOf(candidatesOf(olderPeerTable)),
        )
        val vm = buildVm(matchmaking = mm, rooms = FakeRoomRepository())
        runCurrent()
        assertEquals(SearchPhase.Searching, vm.state.phase)

        testScheduler.advanceTimeBy(6.seconds)
        testScheduler.runCurrent()

        assertEquals(SearchPhase.Searching, vm.state.phase, "a migration is still genuine waiting")
        assertNull(vm.state.joinedRoom, "migration never stages a joined lobby")

        vm.takeAction(PublicSearchingAction.Cancel)
        runCurrent()
    }

    @Test
    fun genuineWait_discoversAnOlderTableThatAppearsLater_andMigratesIntoIt() = runUnitTest {
        // ROOM-12: the find opened our OWN fresh waiting table. A table created a
        // moment earlier by someone else shows up on a later wait-time candidates
        // poll. The searcher must still discover it and consolidate in (older
        // table wins), rather than sit alone forever.
        val ownTable = roomOf(code = "MINE99", createdAtEpochMs = 2_000)
        val olderPeerTable = roomOf(code = "PEER11", createdAtEpochMs = 1_000)
        val mm = FakeMatchmakingRepository(
            find = FindTableOutcome.Success(ownTable, created = true),
            candidatesSequence = listOf(
                // A wait-time re-poll surfaces the peer's table (born just before ours).
                candidatesOf(olderPeerTable),
            ),
        )
        val rooms = FakeRoomRepository()
        val vm = buildVm(matchmaking = mm, rooms = rooms)
        runCurrent()
        assertEquals(SearchPhase.Searching, vm.state.phase, "a created table → genuine wait")
        assertEquals(1, mm.findCalls, "we opened our own waiting table")

        // The wait poll fires on the interval and discovers the peer's table.
        testScheduler.advanceTimeBy(6.seconds)
        testScheduler.runCurrent()

        assertEquals(listOf("PEER11"), rooms.joinedCodes, "we consolidated into the older peer table")
        assertEquals(listOf("MINE99"), rooms.leftCodes, "we released our own waiting seat on migrating")

        vm.takeAction(PublicSearchingAction.Cancel)
        runCurrent()
    }

    @Test
    fun genuineWait_doesNotMigrateToItsOwnWaitingTable() = runUnitTest {
        // The /candidates endpoint includes the caller's own table, so a wait-time
        // poll that only returns our own table must NOT trigger a pointless
        // leave-and-rejoin of the seat we already hold.
        val ownTable = roomOf(code = "MINE99", createdAtEpochMs = 2_000)
        val mm = FakeMatchmakingRepository(
            find = FindTableOutcome.Success(ownTable, created = true),
            candidatesSequence = listOf(candidatesOf(ownTable)),
        )
        val rooms = FakeRoomRepository()
        val vm = buildVm(matchmaking = mm, rooms = rooms)
        runCurrent()

        testScheduler.advanceTimeBy(6.seconds)
        testScheduler.runCurrent()

        assertEquals(emptyList(), rooms.joinedCodes, "our own table is never a migration target")
        assertEquals(emptyList(), rooms.leftCodes, "we keep the seat we already hold")

        vm.takeAction(PublicSearchingAction.Cancel)
        runCurrent()
    }

    @Test
    fun genuineWait_doesNotMigrateToANewerTable() = runUnitTest {
        // The age tiebreak: of two mutual searchers, only the newer-table owner
        // migrates. Our table is the older one, so a newer peer table appearing in
        // the poll must NOT pull us off our seat (else both swap and both end alone).
        val ownTable = roomOf(code = "MINE99", createdAtEpochMs = 1_000)
        val newerPeerTable = roomOf(code = "PEER11", createdAtEpochMs = 2_000)
        val mm = FakeMatchmakingRepository(
            find = FindTableOutcome.Success(ownTable, created = true),
            candidatesSequence = listOf(candidatesOf(ownTable, newerPeerTable)),
        )
        val rooms = FakeRoomRepository()
        val vm = buildVm(matchmaking = mm, rooms = rooms)
        runCurrent()

        testScheduler.advanceTimeBy(6.seconds)
        testScheduler.runCurrent()

        assertEquals(emptyList(), rooms.joinedCodes, "the older table stays put; only the newer one migrates")
        assertEquals(emptyList(), rooms.leftCodes)

        vm.takeAction(PublicSearchingAction.Cancel)
        runCurrent()
    }

    @Test
    fun connected_countsOtherConnectedHumans_excludingSelfAndBots() = runUnitTest {
        val conn = MutableSharedFlow<RoomConnection>(extraBufferCapacity = 8)
        val vm = buildVm(rooms = FakeRoomRepository(connection = conn))
        runCurrent()

        conn.emit(
            RoomConnection.Connected(
                roomOf(
                    members = listOf(
                        member(LOCAL_USER, "You", isConnected = true),
                        member("peer", "Peer", isConnected = true, seatIndex = 1),
                        member("bot-1", "Robo", isConnected = true, seatIndex = 2, isBot = true),
                        member("ghost", "Ghost", isConnected = false, seatIndex = 3),
                    ),
                ),
            ),
        )
        runCurrent()

        assertEquals(1, vm.state.realPlayersFound, "only the one other *connected human* counts")
    }

    @Test
    fun tableStartsPlaying_emitsNavigateToTable() = runUnitTest {
        val conn = MutableSharedFlow<RoomConnection>(extraBufferCapacity = 8)
        val vm = buildVm(rooms = FakeRoomRepository(connection = conn))
        runCurrent()

        vm.eventFlow.test {
            conn.emit(
                RoomConnection.Connected(
                    roomOf(
                        status = RoomStatus.Playing,
                        members = listOf(
                            member(LOCAL_USER, "You", isConnected = true),
                            member("peer", "Peer", isConnected = true, seatIndex = 1),
                        ),
                    ),
                ),
            )
            val event = assertIs<PublicSearchingEvent.NavigateToTable>(awaitItem())
            assertEquals("ABC123", event.roomCode)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun searchWindowElapsesAlone_offersDisclosedBots() = runUnitTest {
        val vm = buildVm()
        runCurrent()
        assertEquals(SearchPhase.Searching, vm.state.phase)

        testScheduler.advanceTimeBy(61.seconds)
        testScheduler.runCurrent()

        assertEquals(SearchPhase.BotFallbackOffer, vm.state.phase, "alone at the window → honest bot offer")
    }

    @Test
    fun browseFindsNobodyAnywhere_cutsTheWaitAndSaysSo() = runUnitTest {
        // 618 searches produced 6 matches over 30 days, and 73% of hours have
        // nobody playing at all. A flat minute of "a good table is worth the
        // wait" is a promise the population cannot keep, so an empty browse ends
        // the wait early and the copy stops asking for patience.
        val ownTable = roomOf(code = "ABC123", members = listOf(member(LOCAL_USER, "You", isConnected = true)))
        val mm = FakeMatchmakingRepository(
            find = FindTableOutcome.Success(ownTable, created = true),
            candidatesSequence = listOf(candidatesOf(ownTable)),
        )
        val vm = buildVm(matchmaking = mm)
        runCurrent()

        testScheduler.advanceTimeBy(6.seconds)
        testScheduler.runCurrent()
        val sawEmptyLobby = vm.state.lobbyLooksEmpty
        val phaseBeforeShortWindow = vm.state.phase

        testScheduler.advanceTimeBy(6.seconds)
        testScheduler.runCurrent()
        val phaseAfter = vm.state.phase
        vm.takeAction(PublicSearchingAction.Cancel)

        assertEquals(true, sawEmptyLobby, "an empty browse is the server saying nobody is here")
        assertEquals(SearchPhase.Searching, phaseBeforeShortWindow, "still a beat for a late searcher")
        assertEquals(SearchPhase.BotFallbackOffer, phaseAfter, "and then the honest offer, nowhere near 60s")
    }

    @Test
    fun aHumanTurningUpRestoresTheFullWait() = runUnitTest {
        val ownTable = roomOf(code = "ABC123", members = listOf(member(LOCAL_USER, "You", isConnected = true)))
        val withPeer = roomOf(
            code = "ABC123",
            members = listOf(
                member(LOCAL_USER, "You", isConnected = true),
                member("h1", "H1", isConnected = true, seatIndex = 1),
            ),
        )
        val conn = MutableSharedFlow<RoomConnection>(extraBufferCapacity = 8)
        val mm = FakeMatchmakingRepository(
            find = FindTableOutcome.Success(ownTable, created = true),
            candidatesSequence = listOf(candidatesOf(ownTable)),
        )
        val vm = buildVm(matchmaking = mm, rooms = FakeRoomRepository(connection = conn))
        runCurrent()
        testScheduler.advanceTimeBy(6.seconds)
        testScheduler.runCurrent()
        assertEquals(true, vm.state.lobbyLooksEmpty)

        conn.emit(RoomConnection.Connected(withPeer))
        testScheduler.runCurrent()
        val clearedFlag = vm.state.lobbyLooksEmpty

        testScheduler.advanceTimeBy(6.seconds)
        testScheduler.runCurrent()
        val phase = vm.state.phase
        vm.takeAction(PublicSearchingAction.Cancel)

        assertEquals(false, clearedFlag, "somebody is here, so stop saying nobody is")
        assertEquals(SearchPhase.Searching, phase, "and the short window must not fire behind them")
    }

    @Test
    fun offerAppears_nearCapBudget_setsSubsidyNotice() = runUnitTest {
        val mm = FakeMatchmakingRepository(
            subsidyBudget = SubsidyBudgetOutcome.Success(grantedToday = 8_500, cap = 10_000, remaining = 1_500),
        )
        val vm = buildVm(matchmaking = mm)
        runCurrent()

        testScheduler.advanceTimeBy(61.seconds)
        testScheduler.runCurrent()

        assertEquals(SearchPhase.BotFallbackOffer, vm.state.phase)
        assertEquals(1, mm.subsidyBudgetCalls, "the offer reads the subsidy headroom once")
        assertEquals(SubsidyNotice(remaining = 1_500, cap = 10_000), vm.state.subsidyNotice)
    }

    @Test
    fun offerAppears_fullHeadroom_omitsSubsidyNotice() = runUnitTest {
        val mm = FakeMatchmakingRepository(
            subsidyBudget = SubsidyBudgetOutcome.Success(grantedToday = 0, cap = 10_000, remaining = 10_000),
        )
        val vm = buildVm(matchmaking = mm)
        runCurrent()

        testScheduler.advanceTimeBy(61.seconds)
        testScheduler.runCurrent()

        assertNull(vm.state.subsidyNotice, "full headroom needs no caveat")
    }

    @Test
    fun offerAppears_subsidyReadFails_offerStillStands_withoutNotice() = runUnitTest {
        val mm = FakeMatchmakingRepository(
            subsidyBudget = SubsidyBudgetOutcome.NetworkError(RuntimeException("blip")),
        )
        val vm = buildVm(matchmaking = mm)
        runCurrent()

        testScheduler.advanceTimeBy(61.seconds)
        testScheduler.runCurrent()

        assertEquals(SearchPhase.BotFallbackOffer, vm.state.phase)
        assertEquals(true, vm.state.canOfferBots, "a failed budget read never blocks the offer")
        assertNull(vm.state.subsidyNotice)
    }

    @Test
    fun exhaustedBudget_blocksBothBotActions_butKeepsTheHumanSearchAvailable() = runUnitTest {
        val mm = FakeMatchmakingRepository(
            subsidyBudget = SubsidyBudgetOutcome.Success(grantedToday = 10_000, cap = 10_000, remaining = 0),
        )
        val vm = buildVm(matchmaking = mm)
        runCurrent()

        assertEquals(false, vm.state.canPlayBotsNow)
        assertEquals(SubsidyNotice(remaining = 0, cap = 10_000), vm.state.subsidyNotice)
        vm.takeAction(PublicSearchingAction.PlayBotsNow)
        runCurrent()
        assertEquals(0, mm.playBotsCalls)

        vm.takeAction(PublicSearchingAction.SearchTimedOut)
        runCurrent()
        assertEquals(SearchPhase.BotFallbackOffer, vm.state.phase)
        assertEquals(false, vm.state.canOfferBots)
        vm.takeAction(PublicSearchingAction.PlayBots)
        runCurrent()
        assertEquals(0, mm.playBotsCalls)

        vm.takeAction(PublicSearchingAction.KeepWaiting)
        runCurrent()
        assertEquals(SearchPhase.Searching, vm.state.phase)
        assertEquals(false, vm.state.canPlayBotsNow)
        assertEquals(SubsidyNotice(remaining = 0, cap = 10_000), vm.state.subsidyNotice)
        vm.eventFlow.test {
            vm.takeAction(PublicSearchingAction.Cancel)
            assertIs<PublicSearchingEvent.NavigateBack>(awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun keepWaiting_keepsTheSubsidyNotice_forTheEarlyBotsButton() = runUnitTest {
        val mm = FakeMatchmakingRepository(
            subsidyBudget = SubsidyBudgetOutcome.Success(grantedToday = 8_500, cap = 10_000, remaining = 1_500),
        )
        val vm = buildVm(matchmaking = mm)
        runCurrent()
        testScheduler.advanceTimeBy(61.seconds)
        testScheduler.runCurrent()
        assertEquals(SubsidyNotice(remaining = 1_500, cap = 10_000), vm.state.subsidyNotice)

        vm.takeAction(PublicSearchingAction.KeepWaiting)
        runCurrent()

        assertEquals(SearchPhase.Searching, vm.state.phase)
        assertEquals(true, vm.state.canPlayBotsNow)
        assertEquals(
            SubsidyNotice(remaining = 1_500, cap = 10_000),
            vm.state.subsidyNotice,
            "the early bots button still sits on the radar, so its disclosure stays",
        )
    }

    // ---------- Play bots now, before the window elapses ----------

    @Test
    fun waitingAlone_offersBotsNow_andAcceptingSeatsDisclosedBots() = runUnitTest {
        val mm = FakeMatchmakingRepository(
            find = FindTableOutcome.Success(roomOf(), created = true),
            playBots = PlayBotsOutcome.Success(roomOf()),
        )
        val vm = buildVm(matchmaking = mm)
        runCurrent()
        assertEquals(SearchPhase.Searching, vm.state.phase)
        assertEquals(true, vm.state.canPlayBotsNow, "bots are on the table from the first second of a lonely wait")

        vm.takeAction(PublicSearchingAction.PlayBotsNow)
        runCurrent()

        assertEquals(1, mm.playBotsCalls, "same server path as accepting the timeout offer")
        assertEquals(SearchPhase.JoiningBots, vm.state.phase)
    }

    @Test
    fun waitingAlone_readsSubsidyHeadroom_beforeTheWindowElapses() = runUnitTest {
        val mm = FakeMatchmakingRepository(
            find = FindTableOutcome.Success(roomOf(), created = true),
            subsidyBudget = SubsidyBudgetOutcome.Success(grantedToday = 8_500, cap = 10_000, remaining = 1_500),
        )
        val vm = buildVm(matchmaking = mm)
        runCurrent()

        assertEquals(SearchPhase.Searching, vm.state.phase)
        assertEquals(
            SubsidyNotice(remaining = 1_500, cap = 10_000),
            vm.state.subsidyNotice,
            "a near-cap player learns the limit before tapping play bots now",
        )
    }

    @Test
    fun playBotsNow_logsAcceptanceWithEarlyButtonTrigger() = runUnitTest {
        val tree = CapturingLogTree()
        KLog.plant(tree)
        try {
            val mm = FakeMatchmakingRepository(find = FindTableOutcome.Success(roomOf(), created = true))
            val vm = buildVm(matchmaking = mm)
            runCurrent()

            vm.takeAction(PublicSearchingAction.PlayBotsNow)
            runCurrent()

            assertEquals(
                listOf(
                    "matchmaking.search_started",
                    "matchmaking.wait_started",
                    "matchmaking.bot_offer_accepted",
                ),
                tree.eventNames(),
                "no offer was shown, the player chose bots on their own",
            )
            assertEquals("early_button", tree.eventExtras("matchmaking.bot_offer_accepted")["trigger"])
        } finally {
            KLog.uproot(tree)
        }
    }

    @Test
    fun realPlayerArrives_botsNowGoesAway_andAStaleTapIsIgnored() = runUnitTest {
        val conn = MutableSharedFlow<RoomConnection>(extraBufferCapacity = 8)
        val mm = FakeMatchmakingRepository(find = FindTableOutcome.Success(roomOf(), created = true))
        val vm = buildVm(matchmaking = mm, rooms = FakeRoomRepository(connection = conn))
        runCurrent()
        assertEquals(true, vm.state.canPlayBotsNow)

        conn.emit(
            RoomConnection.Connected(
                roomOf(
                    members = listOf(
                        member(LOCAL_USER, "You", isConnected = true),
                        member("peer", "Peer", isConnected = true, seatIndex = 1),
                    ),
                ),
            ),
        )
        runCurrent()
        assertEquals(false, vm.state.canPlayBotsNow, "a real player is here, bots would be the wrong offer")

        vm.takeAction(PublicSearchingAction.PlayBotsNow)
        runCurrent()

        assertEquals(0, mm.playBotsCalls, "a tap that raced the arrival never seats bots")
        assertEquals(SearchPhase.Searching, vm.state.phase)
    }

    @Test
    fun matchedIntoExistingTable_neverOffersBotsNow() = runUnitTest {
        val mm = FakeMatchmakingRepository(find = FindTableOutcome.Success(roomOf(code = "AAA111"), created = false))
        val vm = buildVm(matchmaking = mm)
        runCurrent()

        assertEquals(SearchPhase.Joined, vm.state.phase)
        assertEquals(false, vm.state.canPlayBotsNow)
    }

    @Test
    fun offerShowing_hidesTheEarlyButton() = runUnitTest {
        val vm = buildVm()
        runCurrent()
        testScheduler.advanceTimeBy(61.seconds)
        testScheduler.runCurrent()

        assertEquals(SearchPhase.BotFallbackOffer, vm.state.phase)
        assertEquals(false, vm.state.canPlayBotsNow, "the offer carries its own play-bots action")
    }

    @Test
    fun searchWindowElapses_withAHumanPresent_doesNotOfferBots() = runUnitTest {
        val conn = MutableSharedFlow<RoomConnection>(extraBufferCapacity = 8)
        val vm = buildVm(rooms = FakeRoomRepository(connection = conn))
        runCurrent()
        conn.emit(
            RoomConnection.Connected(
                roomOf(
                    members = listOf(
                        member(LOCAL_USER, "You", isConnected = true),
                        member("peer", "Peer", isConnected = true, seatIndex = 1),
                    ),
                ),
            ),
        )
        runCurrent()

        testScheduler.advanceTimeBy(61.seconds)
        testScheduler.runCurrent()

        assertEquals(SearchPhase.Searching, vm.state.phase, "a human is here — never fall back to bots")
    }

    @Test
    fun playBots_success_movesToJoiningBots_andCallsPlayBots() = runUnitTest {
        val mm = FakeMatchmakingRepository(
            find = FindTableOutcome.Success(roomOf(), created = true),
            playBots = PlayBotsOutcome.Success(roomOf()),
        )
        val vm = buildVm(matchmaking = mm)
        runCurrent()
        vm.takeAction(PublicSearchingAction.PlayBots)
        runCurrent()

        assertEquals(1, mm.playBotsCalls)
        assertEquals(SearchPhase.JoiningBots, vm.state.phase)
    }

    @Test
    fun playBots_whenARealPlayerJoined_returnsToSearching() = runUnitTest {
        val mm = FakeMatchmakingRepository(
            find = FindTableOutcome.Success(roomOf(), created = true),
            playBots = PlayBotsOutcome.RealPlayerJoined,
        )
        val vm = buildVm(matchmaking = mm)
        runCurrent()
        vm.takeAction(PublicSearchingAction.PlayBots)
        runCurrent()

        assertEquals(SearchPhase.Searching, vm.state.phase, "a real player beat the bots — keep the real game")
    }

    @Test
    fun findFailure_network_surfacesError() = runUnitTest {
        val mm = FakeMatchmakingRepository(find = FindTableOutcome.NetworkError(RuntimeException("boom")))
        val vm = buildVm(matchmaking = mm)
        runCurrent()

        assertEquals(SearchError.Network, vm.state.error)
    }

    @Test
    fun roomDeletedUnderUs_silentlyReFinds() = runUnitTest {
        val conn = MutableSharedFlow<RoomConnection>(extraBufferCapacity = 8)
        val mm = FakeMatchmakingRepository(find = FindTableOutcome.Success(roomOf(), created = true))
        val vm = buildVm(matchmaking = mm, rooms = FakeRoomRepository(connection = conn))
        runCurrent()
        assertEquals(1, mm.findCalls)

        // The table is GC'd (e.g. a server restart) — the code is dead.
        conn.emit(RoomConnection.Closed(ClosedReason.RoomDeleted))
        runCurrent()
        // The re-find is backed off so a flapping server can't spin a tight loop.
        testScheduler.advanceTimeBy(3.seconds)
        testScheduler.runCurrent()

        assertEquals(2, mm.findCalls, "a vanished table triggers a fresh find, not a dead reconnect")
    }

    @Test
    fun repeatedlyVanishingTable_stopsReFinding_andShowsAnError() = runUnitTest {
        // A server that keeps handing back dead tables must not loop forever.
        val conn = MutableSharedFlow<RoomConnection>(extraBufferCapacity = 8)
        val mm = FakeMatchmakingRepository(find = FindTableOutcome.Success(roomOf(), created = true))
        val vm = buildVm(matchmaking = mm, rooms = FakeRoomRepository(connection = conn))
        runCurrent()

        // Each Closed triggers one backed-off re-find, up to the cap.
        repeat(5) {
            conn.emit(RoomConnection.Closed(ClosedReason.RoomDeleted))
            runCurrent()
            testScheduler.advanceTimeBy(3.seconds)
            testScheduler.runCurrent()
        }

        // 1 initial find + the 3-attempt re-find cap = 4, then it gives up.
        assertEquals(4, mm.findCalls, "re-finding is capped, not infinite")
        assertEquals(SearchError.Network, vm.state.error)
    }

    @Test
    fun playBots_roomNotFound_reFinds() = runUnitTest {
        // The table was reclaimed before we could fill it — find a fresh one.
        val mm = FakeMatchmakingRepository(
            find = FindTableOutcome.Success(roomOf(), created = true),
            playBots = PlayBotsOutcome.RoomNotFound,
        )
        val vm = buildVm(matchmaking = mm)
        runCurrent()
        vm.takeAction(PublicSearchingAction.PlayBots)
        runCurrent()

        assertEquals(2, mm.findCalls, "a gone table on play-bots triggers a re-find")
    }

    @Test
    fun playBots_networkError_returnsToOffer_withError() = runUnitTest {
        val mm = FakeMatchmakingRepository(
            find = FindTableOutcome.Success(roomOf(), created = true),
            playBots = PlayBotsOutcome.NetworkError(RuntimeException("boom")),
        )
        val vm = buildVm(matchmaking = mm)
        runCurrent()
        vm.takeAction(PublicSearchingAction.PlayBots)
        runCurrent()

        assertEquals(SearchPhase.BotFallbackOffer, vm.state.phase, "a failed play-bots returns to the offer")
        assertEquals(SearchError.Network, vm.state.error)
    }

    @Test
    fun tryAgainLater_leavesTheSeat_andNavigatesBack() = runUnitTest {
        val rooms = FakeRoomRepository()
        val vm = buildVm(rooms = rooms)
        runCurrent()

        vm.eventFlow.test {
            vm.takeAction(PublicSearchingAction.TryAgainLater)
            assertIs<PublicSearchingEvent.NavigateBack>(awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
        runCurrent()
        assertEquals(listOf("ABC123"), rooms.leftCodes, "bowing out releases the seat")
    }

    @Test
    fun transientReconnect_isBenign_keepsSearching() = runUnitTest {
        val conn = MutableSharedFlow<RoomConnection>(extraBufferCapacity = 8)
        val vm = buildVm(rooms = FakeRoomRepository(connection = conn))
        runCurrent()

        conn.emit(RoomConnection.Reconnecting(attempt = 2, cause = null))
        runCurrent()

        assertEquals(SearchPhase.Searching, vm.state.phase, "a transient blip doesn't error or bail")
        assertNull(vm.state.error)
    }

    @Test
    fun rejectedSocket_isTerminal_doesNotReFind() = runUnitTest {
        val conn = MutableSharedFlow<RoomConnection>(extraBufferCapacity = 8)
        val mm = FakeMatchmakingRepository(find = FindTableOutcome.Success(roomOf(), created = true))
        val vm = buildVm(matchmaking = mm, rooms = FakeRoomRepository(connection = conn))
        runCurrent()

        // Rejected (not a member / unknown code) is terminal — chasing it with a
        // re-find would just loop. Surface an error instead.
        conn.emit(RoomConnection.Closed(ClosedReason.Rejected))
        runCurrent()

        assertEquals(SearchError.Connection, vm.state.error)
        assertEquals(1, mm.findCalls, "a rejected socket is terminal, not re-found")
    }

    @Test
    fun seatUnaffordableFrame_terminatesWithCannotBeSeated_notInfiniteDealing() = runUnitTest {
        // A balance drop between find and deal: the server dealt without us and sent
        // seat_unaffordable, surfaced as a terminal Closed. The search must show a
        // real "need X chips" state, not sit on "dealing you in" forever.
        val conn = MutableSharedFlow<RoomConnection>(extraBufferCapacity = 8)
        val mm = FakeMatchmakingRepository(find = FindTableOutcome.Success(roomOf(), created = true))
        val vm = buildVm(matchmaking = mm, rooms = FakeRoomRepository(connection = conn))
        runCurrent()
        assertEquals(SearchPhase.Searching, vm.state.phase)

        conn.emit(RoomConnection.Closed(ClosedReason.SeatUnaffordable(minBalanceToSit = 4_000)))
        runCurrent()

        assertEquals(SearchError.CannotBeSeated(neededChips = 4_000), vm.state.error)
        assertEquals(1, mm.findCalls, "a terminal seat-unaffordable is not re-found")
    }

    @Test
    fun searchTimedOut_whileJoiningBots_isIgnored() = runUnitTest {
        // A stray late timer must not re-offer bots once the player already
        // accepted them.
        val mm = FakeMatchmakingRepository(
            find = FindTableOutcome.Success(roomOf(), created = true),
            playBots = PlayBotsOutcome.Success(roomOf()),
        )
        val vm = buildVm(matchmaking = mm)
        runCurrent()
        vm.takeAction(PublicSearchingAction.PlayBots)
        runCurrent()
        assertEquals(SearchPhase.JoiningBots, vm.state.phase)

        vm.takeAction(PublicSearchingAction.SearchTimedOut)
        runCurrent()
        assertEquals(SearchPhase.JoiningBots, vm.state.phase, "the offer guard holds outside the Searching phase")
    }

    @Test
    fun peerDisconnects_dropsTheFoundCount_backToAlone() = runUnitTest {
        val conn = MutableSharedFlow<RoomConnection>(extraBufferCapacity = 8)
        val vm = buildVm(rooms = FakeRoomRepository(connection = conn))
        runCurrent()
        conn.emit(
            RoomConnection.Connected(
                roomOf(
                    members = listOf(
                        member(LOCAL_USER, "You", isConnected = true),
                        member("peer", "Peer", isConnected = true, seatIndex = 1),
                    ),
                ),
            ),
        )
        runCurrent()
        assertEquals(1, vm.state.realPlayersFound)

        // The peer's socket drops — they no longer count as present.
        conn.emit(
            RoomConnection.Connected(
                roomOf(
                    members = listOf(
                        member(LOCAL_USER, "You", isConnected = true),
                        member("peer", "Peer", isConnected = false, seatIndex = 1),
                    ),
                ),
            ),
        )
        runCurrent()
        assertEquals(0, vm.state.realPlayersFound, "a disconnected peer isn't counted as a found player")
    }

    @Test
    fun cancel_leavesTheSeat_andNavigatesBack() = runUnitTest {
        val rooms = FakeRoomRepository()
        val vm = buildVm(rooms = rooms)
        runCurrent()

        vm.eventFlow.test {
            vm.takeAction(PublicSearchingAction.Cancel)
            assertIs<PublicSearchingEvent.NavigateBack>(awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
        runCurrent()
        assertEquals(listOf("ABC123"), rooms.leftCodes, "cancelling releases the held seat")
    }

    @Test
    fun keepWaiting_returnsToSearching_andReArmsTheWindow() = runUnitTest {
        val vm = buildVm()
        runCurrent()
        testScheduler.advanceTimeBy(61.seconds)
        testScheduler.runCurrent()
        assertEquals(SearchPhase.BotFallbackOffer, vm.state.phase)

        vm.takeAction(PublicSearchingAction.KeepWaiting)
        runCurrent()
        assertEquals(SearchPhase.Searching, vm.state.phase)

        // The re-armed window elapses again → the offer comes back.
        testScheduler.advanceTimeBy(61.seconds)
        testScheduler.runCurrent()
        assertEquals(SearchPhase.BotFallbackOffer, vm.state.phase)
    }

    // ---------- Matchmaking funnel app events (ENG-18) ----------

    @Test
    fun funnelEvents_fireThroughSearchWaitOfferAndAcceptance() = runUnitTest {
        val tree = CapturingLogTree()
        KLog.plant(tree)
        try {
            val mm = FakeMatchmakingRepository(
                find = FindTableOutcome.Success(roomOf(), created = true),
            )
            val vm = buildVm(matchmaking = mm)
            runCurrent()

            // Fresh waiting table, nobody else anywhere → the browse reports the
            // empty lobby and the shortened window elapses alone.
            testScheduler.advanceTimeBy(61.seconds)
            testScheduler.runCurrent()

            vm.takeAction(PublicSearchingAction.PlayBots)
            runCurrent()

            assertEquals(
                listOf(
                    "matchmaking.search_started",
                    "matchmaking.wait_started",
                    "matchmaking.lobby_empty",
                    "matchmaking.bot_offer_shown",
                    "matchmaking.bot_offer_accepted",
                ),
                tree.eventNames(),
            )
            assertEquals("timeout", tree.eventExtras("matchmaking.bot_offer_accepted")["trigger"])
        } finally {
            KLog.uproot(tree)
        }
    }

    @Test
    fun matchedIntoExistingTable_emitsMatchedEvent_andAbandonedCarriesJoinedPhase() = runUnitTest {
        val tree = CapturingLogTree()
        KLog.plant(tree)
        try {
            val matched = roomOf(code = "AAA111")
            val mm = FakeMatchmakingRepository(find = FindTableOutcome.Success(matched, created = false))
            val vm = buildVm(matchmaking = mm)
            runCurrent()
            assertEquals(SearchPhase.Joined, vm.state.phase)
            assertEquals(listOf("matchmaking.search_started", "matchmaking.matched"), tree.eventNames())

            vm.takeAction(PublicSearchingAction.Cancel)
            runCurrent()

            val abandoned = tree.eventExtras("matchmaking.abandoned")
            assertEquals("joined", abandoned["phase"])
        } finally {
            KLog.uproot(tree)
        }
    }

    @Test
    fun realPlayerArriving_duringTheWait_emitsArrivalOnce() = runUnitTest {
        val tree = CapturingLogTree()
        KLog.plant(tree)
        try {
            val conn = MutableSharedFlow<RoomConnection>(extraBufferCapacity = 8)
            val mm = FakeMatchmakingRepository(find = FindTableOutcome.Success(roomOf(), created = true))
            val vm = buildVm(matchmaking = mm, rooms = FakeRoomRepository(connection = conn))
            runCurrent()
            assertEquals(SearchPhase.Searching, vm.state.phase)

            val withOpponent = roomOf(
                members = listOf(
                    member(LOCAL_USER, "You", isConnected = true),
                    member("opponent", "Them", isConnected = true),
                ),
            )
            conn.emit(RoomConnection.Connected(withOpponent))
            runCurrent()
            conn.emit(RoomConnection.Connected(withOpponent))
            runCurrent()

            val arrivals = tree.eventNames().filter { it == "matchmaking.real_player_arrived" }
            assertEquals(1, arrivals.size, "one arrival event per search episode, not per snapshot")
            assertEquals("wait", tree.eventExtras("matchmaking.real_player_arrived")["during"])

            vm.takeAction(PublicSearchingAction.Cancel)
            runCurrent()
        } finally {
            KLog.uproot(tree)
        }
    }

    private class CapturingLogTree : LogTree() {
        val entries = mutableListOf<LogEntry>()
        override fun log(entry: LogEntry): LogId? {
            entries += entry
            return null
        }

        fun eventNames(): List<String> =
            entries.mapNotNull { it.context.extras[EXTRA_APP_EVENT] as? String }

        fun eventExtras(name: String): Map<String, Any?> =
            entries.first { it.context.extras[EXTRA_APP_EVENT] == name }.context.extras
    }

    // ---------- scaffolding ----------

    private fun buildVm(
        matchmaking: MatchmakingRepository = FakeMatchmakingRepository(),
        rooms: RoomRepository = FakeRoomRepository(),
        auth: AuthRepository = AlwaysSignedInAuth(),
        minBuyIn: Long = 1_000,
        maxBuyIn: Long = 5_000,
    ): PublicSearchingViewModel = PublicSearchingViewModel(
        minBuyIn = minBuyIn,
        maxBuyIn = maxBuyIn,
        matchmaking = matchmaking,
        rooms = rooms,
        auth = auth,
        appScope = AppCoroutineScope(dispatchers),
    )

    private val LOCAL_USER = "11111111-1111-1111-1111-111111111111"

    private fun candidate(
        room: Room,
        affordable: Boolean = true,
        minBalanceToSit: Long = 0,
    ) = MatchmakingCandidate(room = room, affordable = affordable, minBalanceToSit = minBalanceToSit)

    /** Wrap rooms as affordable candidates — the common case for the chooser/migration fakes. */
    private fun candidatesOf(vararg rooms: Room): CandidatesOutcome.Success =
        CandidatesOutcome.Success(rooms.map { candidate(it) })

    private fun member(
        userId: String,
        displayName: String,
        isConnected: Boolean,
        seatIndex: Int = 0,
        isBot: Boolean = false,
    ) = RoomMember(
        userId = userId,
        displayName = displayName,
        seatIndex = seatIndex,
        joinedAtEpochMs = 1_700_000_000_000,
        isConnected = isConnected,
        isBot = isBot,
    )

    private fun roomOf(
        code: String = "ABC123",
        status: RoomStatus = RoomStatus.Lobby,
        members: List<RoomMember> = listOf(member("11111111-1111-1111-1111-111111111111", "You", isConnected = true)),
        createdAtEpochMs: Long = 1_700_000_000_000,
        buyIn: Long = 2_000,
    ) = Room(
        code = code,
        hostUserId = "00000000-0000-0000-0000-000000000000",
        createdAtEpochMs = createdAtEpochMs,
        maxSeats = 6,
        status = status,
        members = members,
        buyIn = buyIn,
    )

    private class FakeMatchmakingRepository(
        private val find: FindTableOutcome = FindTableOutcome.Success(
            Room("ABC123", "00000000-0000-0000-0000-000000000000", 0, 6, RoomStatus.Lobby, emptyList()),
            created = true,
        ),
        private val playBots: PlayBotsOutcome = PlayBotsOutcome.Success(
            Room("ABC123", "00000000-0000-0000-0000-000000000000", 0, 6, RoomStatus.Lobby, emptyList()),
        ),
        // Default to no candidates so the VM falls through to the genuine
        // find-and-wait path — keeps the legacy assertions on findTable valid.
        private val candidates: CandidatesOutcome = CandidatesOutcome.Success(emptyList()),
        // Successive findCandidates calls walk this list (the initial browse +
        // each re-poll); once exhausted the last entry repeats. Lets a test
        // drive the chooser's live re-poll without a custom fake.
        private val candidatesSequence: List<CandidatesOutcome> = emptyList(),
        private val subsidyBudget: SubsidyBudgetOutcome =
            SubsidyBudgetOutcome.Success(grantedToday = 0, cap = 10_000, remaining = 10_000),
    ) : MatchmakingRepository {
        var findCalls: Int = 0
            private set
        var playBotsCalls: Int = 0
            private set
        var candidatesCalls: Int = 0
            private set
        var subsidyBudgetCalls: Int = 0
            private set

        override suspend fun findTable(minBuyIn: Long, maxBuyIn: Long): FindTableOutcome {
            findCalls += 1
            return find
        }

        override suspend fun findCandidates(minBuyIn: Long, maxBuyIn: Long): CandidatesOutcome {
            val outcome = candidatesSequence.getOrNull(candidatesCalls)
                ?: candidatesSequence.lastOrNull()
                ?: candidates
            candidatesCalls += 1
            return outcome
        }

        override suspend fun playBots(code: String): PlayBotsOutcome {
            playBotsCalls += 1
            return playBots
        }

        override suspend fun subsidyBudget(): SubsidyBudgetOutcome {
            subsidyBudgetCalls += 1
            return subsidyBudget
        }
    }

    private class FakeRoomRepository(
        private val connection: Flow<RoomConnection> = flow { },
        private val join: JoinRoomOutcome = JoinRoomOutcome.Success(
            Room("ABC123", "00000000-0000-0000-0000-000000000000", 0, 6, RoomStatus.Lobby, emptyList()),
            alreadyJoined = false,
        ),
    ) : RoomRepository {
        val leftCodes: MutableList<String> = mutableListOf()
        val joinedCodes: MutableList<String> = mutableListOf()

        override fun connect(code: String): RoomConnectionHandle = object : RoomConnectionHandle {
            override val connection: Flow<RoomConnection> = this@FakeRoomRepository.connection
            override val gameplayFrames: Flow<GameplayFrame> = flow { }
            override suspend fun send(frame: ClientFrame) = Unit
        }

        override suspend fun leaveRoom(code: String): LeaveRoomOutcome {
            leftCodes += code
            return LeaveRoomOutcome.Success()
        }

        override suspend fun joinRoom(code: String): JoinRoomOutcome {
            joinedCodes += code
            return join
        }

        override suspend fun createRoom(
            maxSeats: Int?,
            buyIn: Long?,
            open: Boolean,
            feltProductId: String?,
            cardBackProductId: String?,
        ): CreateRoomOutcome = error("unused")
        override suspend fun addBot(code: String, seatIndex: Int?): AddBotOutcome = error("unused")
        override suspend fun removeBot(code: String, botUserId: String): RemoveBotOutcome = error("unused")
        override suspend fun getActiveRooms(): GetActiveRoomsOutcome = GetActiveRoomsOutcome.Success(emptyList())
        override fun observeActiveRooms(): Flow<List<Room>> = flow { }
    }

    private class AlwaysSignedInAuth : AuthRepository {
        private val authenticated: AuthState = AuthState.Authenticated(
            userId = "11111111-1111-1111-1111-111111111111",
            isAnonymous = true,
            email = null,
        )
        private val flow = MutableStateFlow<AuthState>(authenticated).asStateFlow()

        override suspend fun current(): AuthState = authenticated
        override fun observe(): Flow<AuthState> = flow
        override suspend fun retry(): AuthState = authenticated
        override suspend fun signInWithEmail(email: String, password: String): SignInOutcome = SignInOutcome.Success
        override suspend fun signUpWithEmail(email: String, password: String): SignUpOutcome =
            SignUpOutcome.VerificationRequired(email)
        override suspend fun refreshSession(): RefreshOutcome = RefreshOutcome.EmailConfirmed
        override suspend fun resendVerificationEmail(email: String): ResendOutcome = ResendOutcome.Sent
        override suspend fun sendPasswordResetEmail(email: String): SendResetOutcome = SendResetOutcome.Sent
        override suspend fun signOut() = Unit
        override suspend fun deleteAccount(): DeleteAccountOutcome = DeleteAccountOutcome.Success
        override suspend fun linkOAuthIdentity(provider: OAuthProvider): LinkIdentityOutcome = LinkIdentityOutcome.Success
        override suspend fun linkEmailIdentity(email: String, password: String): LinkEmailIdentityOutcome =
            LinkEmailIdentityOutcome.VerificationRequired(email)
        override suspend fun signInWithOAuth(provider: OAuthProvider): SignInOutcome = SignInOutcome.Success
    }
}
