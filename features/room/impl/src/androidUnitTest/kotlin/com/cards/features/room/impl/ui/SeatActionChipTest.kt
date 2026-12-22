package com.dangerfield.cards.features.room.impl.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.dangerfield.cards.libraries.gameplay.PlayerAction
import com.dangerfield.cards.libraries.ui.PreviewContent
import kotlin.test.Test
import kotlin.test.assertFalse
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(manifest = Config.NONE, sdk = [34])
class SeatActionChipTest {

    @Test
    fun allInLabel_isNotCutOff_whenWiderThanTheAvatar() = runComposeUiTest {
        setContent {
            PreviewContent {
                Box(Modifier.size(AVATAR_SIZE)) {
                    SeatActionChip(action = PlayerAction.AllIn(amount = 980))
                }
            }
        }

        val layouts = mutableListOf<TextLayoutResult>()
        onNodeWithText("ALL-IN").fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)

        assertFalse(layouts.single().hasVisualOverflow, "the ALL-IN label was cut off")
    }

    private companion object {
        val AVATAR_SIZE = 56.dp
    }
}
