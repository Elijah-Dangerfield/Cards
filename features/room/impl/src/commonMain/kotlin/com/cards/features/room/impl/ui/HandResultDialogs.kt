package com.dangerfield.cards.features.room.impl.ui

import com.dangerfield.cards.features.room.impl.HandResultView
import com.dangerfield.cards.features.room.impl.RebuyBalanceCheck
import com.dangerfield.cards.features.room.impl.RebuyOffer
import com.dangerfield.cards.features.room.impl.SeatView
import com.dangerfield.cards.features.room.impl.session.LocalBotsSession

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import cards.libraries.resources.generated.resources.Res
import cards.libraries.resources.generated.resources.room_achievement_callout_heading
import cards.libraries.resources.generated.resources.room_achievement_cosmetic_label
import cards.libraries.resources.generated.resources.room_achievement_reward_xp
import cards.libraries.resources.generated.resources.room_achievement_reward_xp_plus_chips
import cards.libraries.resources.generated.resources.room_bust_body
import cards.libraries.resources.generated.resources.room_bust_bot_balance
import cards.libraries.resources.generated.resources.room_bust_bot_minimum
import cards.libraries.resources.generated.resources.room_bust_balance_checking
import cards.libraries.resources.generated.resources.room_bust_balance_failed
import cards.libraries.resources.generated.resources.room_bust_balance_retry
import cards.libraries.resources.generated.resources.room_match_over_busted_title
import com.dangerfield.cards.libraries.ui.components.formatBoostCountdown
import com.dangerfield.cards.libraries.ui.components.rememberBoostRemainingMs
import cards.libraries.resources.generated.resources.room_bust_deal_me_in_button
import cards.libraries.resources.generated.resources.room_bust_title
import cards.libraries.resources.generated.resources.room_mp_bust_body
import cards.libraries.resources.generated.resources.room_mp_bust_buy_chips_button
import cards.libraries.resources.generated.resources.room_mp_bust_leave_button
import cards.libraries.resources.generated.resources.room_mp_bust_rebuy_button
import cards.libraries.resources.generated.resources.room_mp_bust_rebuy_pending_button
import cards.libraries.resources.generated.resources.room_mp_bust_title
import cards.libraries.resources.generated.resources.room_match_over_result_button
import cards.libraries.resources.generated.resources.room_match_over_result_loss_body
import cards.libraries.resources.generated.resources.room_match_over_result_loss_title
import cards.libraries.resources.generated.resources.room_match_over_result_win_body
import cards.libraries.resources.generated.resources.room_match_over_result_win_title
import cards.libraries.resources.generated.resources.room_showdown_board_label
import cards.libraries.resources.generated.resources.room_showdown_next_hand_button
import cards.libraries.resources.generated.resources.room_showdown_outcome_showdown
import cards.libraries.resources.generated.resources.room_showdown_outcome_win_by_fold
import cards.libraries.resources.generated.resources.room_showdown_outcome_you_win
import cards.libraries.resources.generated.resources.room_showdown_pot_amount
import cards.libraries.resources.generated.resources.room_showdown_row_no_hand
import cards.libraries.resources.generated.resources.room_showdown_row_win_amount
import cards.libraries.resources.generated.resources.room_showdown_row_you
import cards.libraries.resources.generated.resources.room_showdown_win_amount
import cards.libraries.resources.generated.resources.room_showdown_winner_fallback_name
import cards.libraries.resources.generated.resources.room_xp_bubble_amount
import cards.libraries.resources.generated.resources.room_xp_bubble_glyph
import cards.libraries.resources.generated.resources.room_xp_bubble_suffix
import com.dangerfield.cards.libraries.cards.AchievementRarity
import com.dangerfield.cards.libraries.cards.EarnedAchievement
import com.dangerfield.cards.libraries.cards.XpMode
import com.dangerfield.cards.libraries.cards.cosmeticRewardFor
import com.dangerfield.cards.libraries.cards.formatThousands
import com.dangerfield.cards.libraries.gameplay.Card
import com.dangerfield.cards.libraries.gameplay.HandEvaluator
import com.dangerfield.cards.libraries.gameplay.HandParticipation
import com.dangerfield.cards.libraries.gameplay.PlayerAction
import com.dangerfield.cards.libraries.gameplay.Rank
import com.dangerfield.cards.libraries.gameplay.Suit
import com.dangerfield.cards.libraries.gameplay.describe
import com.dangerfield.cards.libraries.ui.PreviewContent
import com.dangerfield.cards.libraries.ui.components.button.ButtonPrimary
import com.dangerfield.cards.libraries.ui.components.button.ButtonSecondary
import com.dangerfield.cards.libraries.ui.components.dialog.Dialog
import com.dangerfield.cards.libraries.ui.components.dialog.ModalDialogProperties
import com.dangerfield.cards.libraries.ui.components.dialog.topAccessoryChipBubble
import com.dangerfield.cards.libraries.ui.components.dialog.topAccessoryEmoji
import com.dangerfield.cards.libraries.ui.components.poker.PlayingCard
import com.dangerfield.cards.libraries.ui.components.poker.PlayingCardSize
import com.dangerfield.cards.libraries.ui.components.text.Text
import com.dangerfield.cards.libraries.ui.system.color.ColorResource
import com.dangerfield.cards.libraries.ui.system.color.LevelProgressGradient
import com.dangerfield.cards.system.AppTheme
import com.dangerfield.cards.system.Radii
import com.dangerfield.cards.system.VerticalSpacerD100
import com.dangerfield.cards.system.clip
import org.jetbrains.compose.resources.stringResource
import org.jetbrains.compose.ui.tooling.preview.Preview

/**
 * Hand-end modals shown when the human's hand finishes — either a normal
 * showdown summary or, when their stack hit 0, a focused bust-recovery
 * moment. [LocalBotsSession] refills free practice stacks on the next deal.
 */

@Composable
internal fun ShowdownDialog(
    result: HandResultView,
    seats: List<SeatView>,
    xpEarned: Int?,
    earnedAchievements: List<EarnedAchievement>,
    xpMode: XpMode,
    onNextHand: () -> Unit,
    ctaText: String = stringResource(Res.string.room_showdown_next_hand_button),
) {
    val winnerIndices = result.winners.map { it.seatIndex }.toSet()
    val humanSeat = seats.firstOrNull { it.isHuman }
    val humanWon = humanSeat != null && humanSeat.index in winnerIndices
    val humanWinAmount = humanSeat
        ?.let { hs -> result.winners.filter { it.seatIndex == hs.index }.sumOf { it.amount } }
        ?: 0L
    val byFold = result.winners.all { it.byFold }
    val totalPot = result.winners.sumOf { it.amount }
    val goldText = AppTheme.colors.poker.chipGold
    val heroEmoji = when {
        humanWon -> "🏆"
        byFold -> "🫳"
        else -> "🃏"
    }

    Dialog(
        onDismissRequest = onNextHand,
        topAccessory = topAccessoryEmoji(emoji = heroEmoji),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 28.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Hero: outcome headline gets a centered, bigger treatment so the
            // dialog reads as celebratory rather than utilitarian.
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val winnerFallback = stringResource(Res.string.room_showdown_winner_fallback_name)
                val headlineText = when {
                    humanWon -> stringResource(Res.string.room_showdown_outcome_you_win)
                    byFold -> {
                        val winnerName = seats.firstOrNull { it.index in winnerIndices }?.displayName ?: winnerFallback
                        stringResource(Res.string.room_showdown_outcome_win_by_fold, winnerName)
                    }
                    else -> stringResource(Res.string.room_showdown_outcome_showdown)
                }
                Text(
                    text = headlineText,
                    typography = AppTheme.typography.Display.D1200,
                    color = if (humanWon) goldText else AppTheme.colors.content,
                )
                if (humanWon) {
                    Text(
                        text = stringResource(Res.string.room_showdown_win_amount, humanWinAmount.toString()),
                        typography = AppTheme.typography.Heading.H800,
                        color = goldText,
                    )
                } else {
                    Text(
                        text = stringResource(Res.string.room_showdown_pot_amount, totalPot.toString()),
                        typography = AppTheme.typography.Body.B500,
                        color = AppTheme.colors.contentSecondary,
                    )
                }
            }

            // XP earned for this hand. Always shown when something was awarded
            // — even if the player lost the pot — to reinforce the "engagement,
            // not outcome" framing from docs/decisions.md.
            if (xpEarned != null && xpEarned > 0) {
                XpEarnedBubble(amount = xpEarned)
            }

            // MP-mode unlocks stay inline so the game flow isn't interrupted by
            // a follow-up sheet (per the locked split: bots get a focused
            // celebration after dismissal, MP keeps the fast inline row).
            // Bot-mode unlocks render in [AchievementCelebrationSheet] sequenced
            // after this dialog dismisses.
            if (xpMode == XpMode.MULTIPLAYER) {
                earnedAchievements.forEach { earned ->
                    AchievementUnlockedCallout(earned = earned)
                }
            }

            // Show the community cards so the player can read each hand against
            // the full board.
            if (result.board.isNotEmpty()) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(Res.string.room_showdown_board_label),
                        typography = AppTheme.typography.Body.B400,
                        color = AppTheme.colors.contentSecondary,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        result.board.forEach { card ->
                            PlayingCard(card = card, size = PlayingCardSize.Deck)
                        }
                    }
                }
            }

            // Real-poker behavior: mucked (folded) hands stay hidden. Only
            // players who reached showdown reveal their cards.
            if (!byFold) {
                val rows = seats.filter {
                    it.participation != HandParticipation.NotDealt &&
                        it.participation != HandParticipation.Folded &&
                        it.holeCards.size == 2
                }
                rows.forEach { seat ->
                    ShowdownRow(
                        seat = seat,
                        board = result.board,
                        isWinner = seat.index in winnerIndices,
                        winAmount = result.winners.filter { it.seatIndex == seat.index }.sumOf { it.amount },
                    )
                }
            }

            VerticalSpacerD100()
            ButtonPrimary(
                onClick = onNextHand,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(text = ctaText)
            }
        }
    }
}

/** Only local practice refills the stack automatically. A public bot table uses wallet chips. */
@Composable
internal fun BustDialog(
    xpEarned: Int?,
    earnedAchievements: List<EarnedAchievement>,
    xpMode: XpMode,
    onDealMeIn: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDealMeIn,
        topAccessory = topAccessoryChipBubble(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = stringResource(Res.string.room_bust_title),
                    typography = AppTheme.typography.Heading.H700,
                    color = AppTheme.colors.content,
                )
                Text(
                    text = stringResource(Res.string.room_bust_body),
                    typography = AppTheme.typography.Body.B500,
                    color = AppTheme.colors.contentSecondary,
                    textAlign = TextAlign.Center,
                )
            }
            if (xpEarned != null && xpEarned > 0) {
                XpEarnedBubble(amount = xpEarned)
            }
            if (xpMode == XpMode.MULTIPLAYER) {
                earnedAchievements.forEach { earned ->
                    AchievementUnlockedCallout(earned = earned)
                }
            }
            ButtonPrimary(
                onClick = onDealMeIn,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = stringResource(Res.string.room_bust_deal_me_in_button),
                )
            }
        }
    }
}

@Composable
internal fun MultiplayerBustDialog(
    xpEarned: Int?,
    earnedAchievements: List<EarnedAchievement>,
    offer: RebuyOffer,
    rebuyInFlight: Boolean,
    onRebuy: () -> Unit,
    onBuyChips: () -> Unit,
    onLeaveGame: () -> Unit,
    onCheckBalance: () -> Unit,
    deadline: Long? = null,
) {
    Dialog(
        onDismissRequest = onLeaveGame,
        // Real-chips bust: require an explicit choice (rebuy or leave). A stray
        // scrim-tap or back-press must not silently leave the table and reconcile
        // the wallet, so both dismissal paths are locked.
        properties = ModalDialogProperties(
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
        ),
        topAccessory = topAccessoryChipBubble(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 28.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = if (offer.publicBots) {
                        stringResource(Res.string.room_bust_title)
                    } else {
                        stringResource(Res.string.room_mp_bust_title)
                    },
                    typography = AppTheme.typography.Heading.H700,
                    color = AppTheme.colors.content,
                )
                Text(
                    text = when {
                        !offer.publicBots -> stringResource(Res.string.room_mp_bust_body)
                        offer.check == RebuyBalanceCheck.Checking ->
                            stringResource(Res.string.room_bust_balance_checking)
                        offer.check == RebuyBalanceCheck.Failed || offer.balance == null ->
                            stringResource(Res.string.room_bust_balance_failed)
                        offer.canRebuy -> stringResource(
                            Res.string.room_bust_bot_balance,
                            formatThousands(offer.balance),
                            formatThousands(offer.buyIn),
                        )
                        else -> stringResource(
                            Res.string.room_bust_bot_minimum,
                            formatThousands(offer.balance),
                            formatThousands(offer.minimum),
                            formatThousands(offer.buyIn),
                        )
                    },
                    typography = AppTheme.typography.Body.B500,
                    color = AppTheme.colors.contentSecondary,
                    textAlign = TextAlign.Center,
                )
            }
            if (xpEarned != null && xpEarned > 0) {
                XpEarnedBubble(amount = xpEarned)
            }
            if (deadline != null) {
                Text(
                    text = stringResource(
                        Res.string.room_match_over_busted_title,
                        formatBoostCountdown(rememberBoostRemainingMs(deadline)),
                    ),
                    typography = AppTheme.typography.Body.B500,
                    color = AppTheme.colors.content,
                )
            }
            earnedAchievements.forEach { earned ->
                AchievementUnlockedCallout(earned = earned)
            }
            if (offer.canRebuy || rebuyInFlight) {
                ButtonPrimary(
                    onClick = onRebuy,
                    enabled = !rebuyInFlight,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = if (rebuyInFlight) {
                            stringResource(Res.string.room_mp_bust_rebuy_pending_button)
                        } else {
                            stringResource(
                                Res.string.room_mp_bust_rebuy_button,
                                formatThousands(offer.buyIn),
                            )
                        },
                    )
                }
            } else if (offer.publicBots && (offer.check != RebuyBalanceCheck.Ready || offer.balance == null)) {
                if (offer.check != RebuyBalanceCheck.Checking) {
                    ButtonPrimary(onClick = onCheckBalance, modifier = Modifier.fillMaxWidth()) {
                        Text(text = stringResource(Res.string.room_bust_balance_retry))
                    }
                }
            } else {
                ButtonPrimary(
                    onClick = onBuyChips,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(text = stringResource(Res.string.room_mp_bust_buy_chips_button))
                }
            }
            ButtonSecondary(
                onClick = onLeaveGame,
                enabled = !rebuyInFlight,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(text = stringResource(Res.string.room_mp_bust_leave_button))
            }
        }
    }
}

/**
 * Heads-up match-over result (MP-14). Shown when the rebuy grace expired and the
 * match ended — terminal, so it replaces the old silent pop with an explicit
 * outcome. [localPlayerWon] picks the copy: the winner kept the table, the busted
 * player is out. Single "Done" CTA routes the player off the dead table. Both
 * dismissal paths are locked so a stray scrim-tap can't skip the result.
 */
@Composable
internal fun MatchOverResultDialog(
    localPlayerWon: Boolean,
    onDismiss: () -> Unit,
) {
    val goldText = AppTheme.colors.poker.chipGold
    Dialog(
        onDismissRequest = onDismiss,
        properties = ModalDialogProperties(
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
        ),
        topAccessory = topAccessoryEmoji(emoji = if (localPlayerWon) "🏆" else "🃏"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = stringResource(
                        if (localPlayerWon) {
                            Res.string.room_match_over_result_win_title
                        } else {
                            Res.string.room_match_over_result_loss_title
                        },
                    ),
                    typography = AppTheme.typography.Heading.H700,
                    color = if (localPlayerWon) goldText else AppTheme.colors.content,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = stringResource(
                        if (localPlayerWon) {
                            Res.string.room_match_over_result_win_body
                        } else {
                            Res.string.room_match_over_result_loss_body
                        },
                    ),
                    typography = AppTheme.typography.Body.B500,
                    color = AppTheme.colors.contentSecondary,
                    textAlign = TextAlign.Center,
                )
            }
            ButtonPrimary(
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(text = stringResource(Res.string.room_match_over_result_button))
            }
        }
    }
}

/**
 * Per-achievement unlock celebration shown in the hand-end dialogs. Renders
 * as a horizontal card with the achievement's icon + name + reward summary.
 * Multiple achievements stack vertically.
 */
@Composable
private fun AchievementUnlockedCallout(earned: EarnedAchievement) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(Radii.R700)
            .background(AppTheme.colors.poker.chipGold.color.copy(alpha = 0.18f))
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Text(
            text = earned.achievement.icon,
            typography = AppTheme.typography.Heading.H700,
            color = AppTheme.colors.content,
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(Res.string.room_achievement_callout_heading),
                typography = AppTheme.typography.Body.B400,
                color = AppTheme.colors.contentSecondary,
            )
            Text(
                text = earned.achievement.name,
                typography = AppTheme.typography.Body.B600,
                color = AppTheme.colors.content,
            )
            if (earned.achievement.description.isNotBlank()) {
                Text(
                    text = earned.achievement.description,
                    typography = AppTheme.typography.Body.B400,
                    color = AppTheme.colors.contentSecondary,
                )
            }
            val rewardSummary = if (earned.achievement.chipReward > 0L) {
                stringResource(
                    Res.string.room_achievement_reward_xp_plus_chips,
                    earned.achievement.xpReward,
                    formatThousands(earned.achievement.chipReward),
                )
            } else {
                stringResource(Res.string.room_achievement_reward_xp, earned.achievement.xpReward)
            }
            Text(
                text = rewardSummary,
                typography = AppTheme.typography.Body.B400,
                color = AppTheme.colors.contentSecondary,
            )
            cosmeticRewardFor(earned.achievement.id)?.let { cosmetic ->
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "🎁",
                        typography = AppTheme.typography.Body.B500,
                        color = AppTheme.colors.content,
                    )
                    Text(
                        text = stringResource(Res.string.room_achievement_cosmetic_label, cosmetic.label),
                        typography = AppTheme.typography.Body.B500,
                        color = AppTheme.colors.content,
                    )
                }
            }
        }
    }
}

@Composable
private fun XpEarnedBubble(amount: Int) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .clip(Radii.Round)
            .background(AppTheme.colors.surfaceRaised.color)
            .padding(horizontal = 18.dp, vertical = 12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(LevelProgressGradient),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = stringResource(Res.string.room_xp_bubble_glyph),
                typography = AppTheme.typography.Body.B500,
                color = AppTheme.colors.content,
            )
        }
        Text(
            text = stringResource(Res.string.room_xp_bubble_amount, amount),
            typography = AppTheme.typography.Heading.H600,
            color = AppTheme.colors.content,
        )
        Text(
            text = stringResource(Res.string.room_xp_bubble_suffix),
            typography = AppTheme.typography.Body.B400,
            color = AppTheme.colors.contentSecondary,
        )
    }
}

@Composable
private fun ShowdownRow(
    seat: SeatView,
    board: List<Card>,
    isWinner: Boolean,
    winAmount: Long,
) {
    // Render the full descriptor ("Pair of Kings, Queen kicker") rather than
    // just the category — that's the difference between "I tied and somehow
    // lost" and "ah, the kicker decided it."
    val handDescription = remember(seat.holeCards, board) {
        if (seat.holeCards.size == 2 && board.size in 3..5) {
            HandEvaluator.evaluateOrNull(seat.holeCards + board)?.describe()
        } else null
    }
    val goldText = AppTheme.colors.poker.chipGold
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = if (seat.isHuman) stringResource(Res.string.room_showdown_row_you) else seat.displayName,
            typography = AppTheme.typography.Body.B500,
            color = if (isWinner) goldText else AppTheme.colors.content,
            modifier = Modifier.width(64.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            seat.holeCards.forEach { PlayingCard(card = it, size = PlayingCardSize.Deck) }
        }
        Spacer(modifier = Modifier.weight(1f))
        Column(horizontalAlignment = Alignment.End) {
            Text(
                text = handDescription ?: stringResource(Res.string.room_showdown_row_no_hand),
                typography = AppTheme.typography.Body.B400,
                color = if (isWinner) goldText else AppTheme.colors.contentSecondary,
                textAlign = androidx.compose.ui.text.style.TextAlign.End,
            )
            if (isWinner && winAmount > 0) {
                Text(
                    text = stringResource(Res.string.room_showdown_row_win_amount, formatThousands(winAmount)),
                    typography = AppTheme.typography.Body.B500,
                    color = goldText,
                )
            }
        }
    }
}

@Preview
@Composable
private fun ShowdownDialogPreview_HumanWinsAtRiver() {
    PreviewContent {
        val board = PreviewSamples.riverBoard()
        ShowdownDialog(
            result = HandResultView(
                winners = listOf(PreviewSamples.handWinner(seatIndex = 0, amount = 240)),
                board = board,
            ),
            seats = listOf(
                PreviewSamples.humanSeat(
                    stack = 1_220,
                    holeCards = listOf(
                        PreviewSamples.card(Rank.Ace, Suit.Spades),
                        PreviewSamples.card(Rank.Ace, Suit.Clubs),
                    ),
                ),
                PreviewSamples.botSeat(
                    index = 1,
                    name = "Jane",
                    stack = 760,
                    holeCards = listOf(
                        PreviewSamples.card(Rank.King, Suit.Hearts),
                        PreviewSamples.card(Rank.Queen, Suit.Hearts),
                    ),
                ),
            ),
            xpEarned = 75,
            earnedAchievements = listOf(
                PreviewSamples.earnedAchievement(
                    name = "Pocket rockets",
                    description = "Win a hand with pocket aces.",
                    icon = "🚀",
                    rarity = AchievementRarity.RARE,
                    xpReward = 200,
                ),
            ),
            xpMode = XpMode.MULTIPLAYER,
            onNextHand = {},
        )
    }
}

@Preview
@Composable
private fun ShowdownDialogPreview_BotWinsByFold() {
    PreviewContent {
        ShowdownDialog(
            result = HandResultView(
                winners = listOf(
                    PreviewSamples.handWinner(seatIndex = 1, amount = 60, byFold = true),
                ),
                board = emptyList(),
            ),
            seats = listOf(
                PreviewSamples.humanSeat(
                    participation = HandParticipation.Folded,
                    lastAction = PlayerAction.Fold,
                ),
                PreviewSamples.botSeat(index = 1, name = "Jane", stack = 1_060),
            ),
            xpEarned = 10,
            earnedAchievements = emptyList(),
            xpMode = XpMode.BOTS,
            onNextHand = {},
        )
    }
}

@Preview
@Composable
private fun MatchOverResultDialogPreview_Won() {
    PreviewContent {
        MatchOverResultDialog(localPlayerWon = true, onDismiss = {})
    }
}

@Preview
@Composable
private fun MatchOverResultDialogPreview_Lost() {
    PreviewContent {
        MatchOverResultDialog(localPlayerWon = false, onDismiss = {})
    }
}

@Preview
@Composable
private fun BustDialogPreview() {
    PreviewContent {
        BustDialog(
            xpEarned = 25,
            earnedAchievements = emptyList(),
            xpMode = XpMode.BOTS,
            onDealMeIn = {},
        )
    }
}

@Preview
@Composable
private fun MultiplayerBustDialogPreview_CanAffordRebuy() {
    PreviewContent {
        MultiplayerBustDialog(
            xpEarned = 25,
            earnedAchievements = emptyList(),
            offer = RebuyOffer(buyIn = 1_000, balance = 8_400),
            onCheckBalance = {},
            rebuyInFlight = false,
            onRebuy = {},
            onBuyChips = {},
            onLeaveGame = {},
        )
    }
}

@Preview
@Composable
private fun MultiplayerBustDialogPreview_RebuyInFlight() {
    PreviewContent {
        MultiplayerBustDialog(
            xpEarned = 25,
            earnedAchievements = emptyList(),
            offer = RebuyOffer(buyIn = 1_000, balance = 8_400),
            onCheckBalance = {},
            rebuyInFlight = true,
            onRebuy = {},
            onBuyChips = {},
            onLeaveGame = {},
        )
    }
}

@Preview
@Composable
private fun MultiplayerBustDialogPreview_CannotAffordRebuy() {
    PreviewContent {
        MultiplayerBustDialog(
            xpEarned = 0,
            earnedAchievements = emptyList(),
            offer = RebuyOffer(buyIn = 1_000, balance = 120),
            onCheckBalance = {},
            rebuyInFlight = false,
            onRebuy = {},
            onBuyChips = {},
            onLeaveGame = {},
        )
    }
}

@Preview
@Composable
private fun MultiplayerBustDialogPreview_PublicBotMinimum() {
    PreviewContent {
        MultiplayerBustDialog(
            xpEarned = 25,
            earnedAchievements = emptyList(),
            offer = RebuyOffer(buyIn = 1_000, balance = 3_999, publicBots = true),
            rebuyInFlight = false,
            onCheckBalance = {},
            onRebuy = {},
            onBuyChips = {},
            onLeaveGame = {},
        )
    }
}

@Preview
@Composable
private fun BustDialogPreview_WithAchievement() {
    // MP variant — inline row is the legacy shape kept for multiplayer
    // hands. Bot-mode unlocks render in [AchievementCelebrationSheet].
    PreviewContent {
        BustDialog(
            xpEarned = 25,
            earnedAchievements = listOf(
                PreviewSamples.earnedAchievement(
                    name = "Tilt resistance",
                    description = "Bust without leaving the table.",
                    icon = "🧘",
                    rarity = AchievementRarity.COMMON,
                ),
            ),
            xpMode = XpMode.MULTIPLAYER,
            onDealMeIn = {},
        )
    }
}

@Preview
@Composable
private fun ShowdownDialogPreview_AchievementUnlocksCosmetic() {
    PreviewContent {
        ShowdownDialog(
            result = HandResultView(
                winners = listOf(PreviewSamples.handWinner(seatIndex = 0, amount = 4_800)),
                board = PreviewSamples.riverBoard(),
            ),
            seats = listOf(
                PreviewSamples.humanSeat(
                    stack = 5_200,
                    holeCards = listOf(
                        PreviewSamples.card(Rank.Ace, Suit.Spades),
                        PreviewSamples.card(Rank.Ace, Suit.Clubs),
                    ),
                ),
                PreviewSamples.botSeat(
                    index = 1,
                    name = "Mike",
                    stack = 240,
                    holeCards = listOf(
                        PreviewSamples.card(Rank.King, Suit.Hearts),
                        PreviewSamples.card(Rank.King, Suit.Diamonds),
                    ),
                ),
            ),
            xpEarned = 500,
            earnedAchievements = listOf(
                PreviewSamples.earnedAchievement(
                    id = com.dangerfield.cards.libraries.cards.AchievementId.DONT_CALL_IT_COMEBACK,
                    name = "Don't call it a comeback",
                    description = "Dip to 10 BB, climb back to a full 100 BB stack.",
                    icon = "🎙️",
                    rarity = AchievementRarity.EPIC,
                    xpReward = 500,
                ),
            ),
            xpMode = XpMode.MULTIPLAYER,
            onNextHand = {},
        )
    }
}
