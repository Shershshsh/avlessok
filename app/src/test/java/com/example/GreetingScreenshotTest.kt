package com.example

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Speed
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.example.ui.screens.InfoChip
import com.example.ui.theme.MyApplicationTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GreetingScreenshotTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun infoChip_rendersLabelAndLatency() {
        composeTestRule.setContent {
            MyApplicationTheme {
                InfoChip(
                    label = "Задержка (нажмите)",
                    value = "42 мс",
                    icon = Icons.Default.Speed
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Задержка (нажмите)").assertIsDisplayed()
        composeTestRule.onNodeWithText("42 мс").assertIsDisplayed()
    }
}
