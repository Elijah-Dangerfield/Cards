package com.dangerfield.cards.features.room.impl.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.text.style.TextAlign
import cards.libraries.resources.generated.resources.Res
import cards.libraries.resources.generated.resources.room_practice_tier_explainer_body
import cards.libraries.resources.generated.resources.room_practice_tier_explainer_bots_only_body
import cards.libraries.resources.generated.resources.room_practice_tier_explainer_bots_only_subsidized_body
import cards.libraries.resources.generated.resources.room_practice_tier_explainer_subsidized_body
import cards.libraries.resources.generated.resources.room_practice_tier_explainer_title
import com.dangerfield.cards.libraries.ui.PreviewContent
import com.dangerfield.cards.libraries.ui.components.dialog.Dialog
import com.dangerfield.cards.libraries.ui.components.dialog.topAccessoryEmoji
import com.dangerfield.cards.libraries.ui.components.text.Text
import com.dangerfield.cards.system.AppTheme
import com.dangerfield.cards.system.Dimension
import org.jetbrains.compose.resources.stringResource
import org.jetbrains.compose.ui.tooling.preview.Preview

@Composable
internal fun PracticeTierExplainer(
    botsOnly: Boolean,
    subsidized: Boolean,
    onDismiss: () -> Unit,
) {
    Dialog(
        title = stringResource(Res.string.room_practice_tier_explainer_title),
        onDismissRequest = onDismiss,
        topAccessory = topAccessoryEmoji(emoji = "🤖"),
        itemSpacing = Dimension.D700,
    ) {
        Text(
            text = stringResource(
                if (subsidized) {
                    Res.string.room_practice_tier_explainer_subsidized_body
                } else {
                    Res.string.room_practice_tier_explainer_body
                },
            ),
            typography = AppTheme.typography.Body.B500,
            color = AppTheme.colors.contentSecondary,
            textAlign = TextAlign.Center,
        )
        if (botsOnly) {
            Text(
                text = stringResource(
                    if (subsidized) {
                        Res.string.room_practice_tier_explainer_bots_only_subsidized_body
                    } else {
                        Res.string.room_practice_tier_explainer_bots_only_body
                    },
                ),
                typography = AppTheme.typography.Body.B500,
                color = AppTheme.colors.contentSecondary,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Preview
@Composable
private fun PracticeTierExplainerPreview() {
    PreviewContent {
        PracticeTierExplainer(botsOnly = false, subsidized = false, onDismiss = {})
    }
}

@Preview
@Composable
private fun PracticeTierExplainerPreview_BotsOnly() {
    PreviewContent {
        PracticeTierExplainer(botsOnly = true, subsidized = false, onDismiss = {})
    }
}

@Preview
@Composable
private fun PracticeTierExplainerPreview_Subsidized() {
    PreviewContent {
        PracticeTierExplainer(botsOnly = false, subsidized = true, onDismiss = {})
    }
}

@Preview
@Composable
private fun PracticeTierExplainerPreview_SubsidizedBotsOnly() {
    PreviewContent {
        PracticeTierExplainer(botsOnly = true, subsidized = true, onDismiss = {})
    }
}
