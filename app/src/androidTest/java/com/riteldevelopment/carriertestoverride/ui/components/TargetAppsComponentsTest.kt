package com.riteldevelopment.carriertestoverride.ui.components

import androidx.compose.foundation.layout.sizeIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.tryPerformAccessibilityChecks
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.riteldevelopment.carriertestoverride.R
import com.riteldevelopment.carriertestoverride.data.TargetApp
import com.riteldevelopment.carriertestoverride.data.WipeMode
import com.riteldevelopment.carriertestoverride.ui.DialogRequest
import com.riteldevelopment.carriertestoverride.ui.theme.CarrierOverrideTheme
import android.telephony.TelephonyManager
import com.riteldevelopment.carriertestoverride.data.LayerSelection
import com.riteldevelopment.carriertestoverride.data.OverrideStore
import com.riteldevelopment.carriertestoverride.data.RegionTarget
import com.riteldevelopment.carriertestoverride.data.SimInfo
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TargetAppsComponentsTest {
    @get:Rule
    val compose = createComposeRule()

    @Before
    fun enableAccessibilityValidation() {
        compose.enableAccessibilityChecks()
    }

    @Test
    fun targetAppsStayQuietUntilExpanded() {
        val app = TargetApp("com.example.store", "Galaxy Store", installed = true)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val heading = context.getString(R.string.target_apps_heading)
        val stopAndOpen = context.getString(R.string.target_app_stop_open)

        compose.setContent {
            CarrierOverrideTheme(darkTheme = true, dynamicColor = false) {
                TargetAppsPanel(
                    apps = listOf(app),
                    wipeMode = WipeMode.NONE,
                    relaunch = true,
                    enabled = true,
                    onWipeModeChange = {},
                    onRelaunchChange = {},
                    onRun = {},
                    onChoose = {},
                )
            }
        }

        compose.onNodeWithText("Galaxy Store").assertDoesNotExist()
        compose.onNodeWithText(heading).performClick()
        compose.onNodeWithText("Galaxy Store").assertIsDisplayed()
        compose.onNodeWithText(stopAndOpen).assertIsDisplayed()
        compose.onRoot().tryPerformAccessibilityChecks()
    }

    @Test
    fun longPanelIdentifiesDuplicatePackagesAndComposesRowsOnDemand() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val apps = listOf(
            TargetApp("com.first", "Store", installed = true),
            TargetApp("com.other", "STORE", installed = false),
        ) + List(100) { index -> TargetApp("com.example.app$index", "App $index", installed = true) }

        compose.setContent {
            CarrierOverrideTheme(darkTheme = true, dynamicColor = false) {
                TargetAppsPanel(
                    apps = apps,
                    modifier = Modifier.sizeIn(maxWidth = 320.dp, maxHeight = 640.dp),
                    wipeMode = WipeMode.NONE,
                    relaunch = false,
                    enabled = true,
                    onWipeModeChange = {},
                    onRelaunchChange = {},
                    onRun = {},
                    onChoose = {},
                )
            }
        }

        compose.onNodeWithText(context.getString(R.string.target_apps_heading)).performClick()
        compose.onNodeWithText("com.first").assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.target_app_not_installed, "com.other")).assertIsDisplayed()
        compose.onNodeWithText(apps.last().label).assertDoesNotExist()
        compose.onNode(hasText(context.getString(R.string.target_app_open_after)) and isToggleable())
            .assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex))
            .performScrollToIndex(apps.lastIndex)
        compose.onNodeWithText(apps.last().label).assertIsDisplayed()
    }

    @Test
    fun targetAppsHeaderOffersExpandThenCollapse() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val heading = context.getString(R.string.target_apps_heading)

        compose.setContent {
            CarrierOverrideTheme(darkTheme = true, dynamicColor = false) {
                TargetAppsPanel(
                    apps = emptyList(),
                    wipeMode = WipeMode.NONE,
                    relaunch = false,
                    enabled = true,
                    onWipeModeChange = {},
                    onRelaunchChange = {},
                    onRun = {},
                    onChoose = {},
                )
            }
        }

        compose.onNodeWithText(heading)
            .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.Expand))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsActions.Collapse))
        compose.onNodeWithText(heading).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(heading)
            .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.Collapse))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsActions.Expand))
    }

    @Test
    fun targetAppPickerExposesOneTogglePerRow() {
        val store = TargetApp("com.example.store", "Galaxy Store", installed = true)
        val maps = TargetApp("com.example.maps", "Maps", installed = true)
        var request by mutableStateOf(
            DialogRequest.ChooseTargetApps(
                available = listOf(store, maps),
                selected = emptySet(),
                loading = false,
            )
        )

        compose.setContent {
            CarrierOverrideTheme(darkTheme = true, dynamicColor = false) {
                TargetAppPickerDialog(
                    request = request,
                    showReset = false,
                    onToggle = { packageName ->
                        request = request.copy(
                            selected = if (packageName in request.selected) {
                                request.selected - packageName
                            } else {
                                request.selected + packageName
                            }
                        )
                    },
                    onConfirm = {},
                    onReset = {},
                    onDismiss = {},
                )
            }
        }

        compose.onAllNodes(isToggleable()).assertCountEquals(2)
        compose.onNode(hasText("Galaxy Store") and isToggleable()).assertIsOff().performClick().assertIsOn()
        compose.onRoot().tryPerformAccessibilityChecks()
    }

    @Test
    fun dataEraseConfirmationNamesThePackageEvenWhenLabelsAreIdentical() {
        val app = TargetApp("com.example.duplicate", "Store", installed = true)
        val dialog = DialogRequest.ConfirmWipeData(listOf(app), relaunch = false)
        compose.setContent {
            CarrierOverrideTheme {
                OverrideDialogs(dialog, true, {}, {}, {}, {}, {}, {}, {}, {})
            }
        }
        compose.onNodeWithText(app.packageName, substring = true).assertIsDisplayed()
    }

    @Test
    fun countryConsentNamesTheSimAndCommitsOnlyAfterConfirmation() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val sim = SimInfo(1, 7, TelephonyManager.SIM_STATE_READY, "46001", "Carrier", "cn",
            OverrideStore.Flags(false, false), OverrideStore.Snapshot(null, null, null, null, -1),
            cardFingerprint = "chosen-card")
        val apply = DialogRequest.ApplyCountry(sim, RegionTarget("23430", "gb", "EE"),
            LayerSelection(false, true, true), null)
        val restore = DialogRequest.RestoreCountry(sim, false)
        var request by mutableStateOf<DialogRequest>(apply)
        val confirmed = mutableListOf<DialogRequest>()
        compose.setContent {
            CarrierOverrideTheme {
                OverrideDialogs(request, true, {}, {}, {}, { confirmed += it }, {}, {}, {}, {})
            }
        }
        val simName = ctx.getString(R.string.sim_number, 2)
        compose.onNodeWithText(ctx.getString(R.string.dialog_apply_country_body, simName)).assertIsDisplayed()
        assertEquals(emptyList<DialogRequest>(), confirmed)
        compose.onNodeWithText(ctx.getString(R.string.action_apply)).performClick()
        compose.runOnIdle { request = restore }
        compose.onNodeWithText(ctx.getString(R.string.dialog_restore_country_title, simName)).assertIsDisplayed()
        compose.onNodeWithText(ctx.getString(R.string.action_restore_now)).performClick()
        compose.runOnIdle { assertEquals(listOf(apply, restore), confirmed) }
    }
}
