package com.riteldevelopment.carriertestoverride.ui.components

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.riteldevelopment.carriertestoverride.R
import com.riteldevelopment.carriertestoverride.ui.RegionPresets
import com.riteldevelopment.carriertestoverride.ui.theme.CarrierOverrideTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PresetPickerTest {
    @get:Rule val compose = createComposeRule()

    @Test fun combinedSearchFiltersWithoutSelectingUntilTheRowIsTapped() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val choose = context.getString(R.string.preset_choose_region)
        val empty = context.getString(R.string.preset_no_match)
        val choices = mutableListOf<String>()
        compose.setContent {
            CarrierOverrideTheme {
                PresetField(RegionPresets.byId("26201@de"), enabled = true, onSelect = { choices += it.id })
            }
        }

        compose.onNodeWithContentDescription(choose).performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("uk ee 46001")
        compose.onNodeWithText(empty).assertIsDisplayed()
        compose.onNode(hasSetTextAction()).performTextReplacement("uk ee 23430")
        compose.onNodeWithText(empty).assertDoesNotExist()
        compose.onNodeWithText("EE").assertIsDisplayed()
        compose.onNodeWithText("23430").assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.action_close)).performClick()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        compose.runOnIdle { assertTrue(choices.isEmpty()) }

        compose.onNodeWithContentDescription(choose).performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("UK\u3000Ee 23430")
        compose.onNodeWithText("23430").performClick()
        compose.runOnIdle { assertEquals(listOf("23430@gb"), choices) }
    }
}
