package com.riteldevelopment.carriertestoverride

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.riteldevelopment.carriertestoverride.ui.OverrideActions
import com.riteldevelopment.carriertestoverride.ui.OverrideScreen
import com.riteldevelopment.carriertestoverride.ui.OverrideViewModel
import com.riteldevelopment.carriertestoverride.ui.theme.CarrierOverrideTheme

class MainActivity : ComponentActivity() {

    private val viewModel: OverrideViewModel by viewModels()

    /**
     * Registered as a field because `registerForActivityResult` has to run before the activity is
     * started. After a response, a fresh scan reads the effective notification permission and posts
     * any missing reminder. The app asks only once whichever way this goes.
     */
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            // Granting the permission does not reliably resume this activity again. Post the ongoing
            // reminder immediately instead of waiting for another scan or an app restart.
            viewModel.refreshSims()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Called before super.onCreate so the decor is laid out edge to edge from the first frame.
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) handleIntent(intent)
        setContent {
            CarrierOverrideTheme {
                val state = viewModel.state.collectAsStateWithLifecycle().value
                val selectedSim = state.selectedSim
                // Driven by state rather than by a lifecycle callback: the first time this matters is
                // usually an apply made with the screen already open, and no resume follows that.
                val canPrompt = state.notificationPromptDue && !state.isBusy && state.dialog == null
                LaunchedEffect(canPrompt) {
                    if (!canPrompt) return@LaunchedEffect
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return@LaunchedEffect
                    viewModel.markNotificationPromptShown()
                    notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
                OverrideScreen(
                    state = state,
                    actions = OverrideActions(
                        onSelectSim = viewModel::selectSim,
                        onSelectPreset = viewModel::selectPreset,
                        onMccMncChange = viewModel::setMccMnc,
                        onCountryIsoChange = viewModel::setCountryIso,
                        onCarrierNameChange = viewModel::setCarrierName,
                        onSimIdentityLayerChange = viewModel::setSimIdentityLayer,
                        onAppCountryLayerChange = viewModel::setAppCountryLayer,
                        onCarrierNameOverrideChange = viewModel::setCarrierNameOverride,
                        onWipeModeChange = viewModel::setWipeMode,
                        onRelaunchChange = viewModel::setRelaunchApps,
                        onApply = { viewModel.requestApply(selectedSim) },
                        onRestore = { viewModel.requestRestore(selectedSim) },
                        onClearAll = { viewModel.requestClearAll(selectedSim) },
                        onRefreshApps = viewModel::requestRefreshApps,
                        onRescan = viewModel::refreshSims,
                        onCancel = viewModel::cancelOperation,
                        onOpenShizuku = viewModel::openShizuku,
                        onOpenGitHub = viewModel::openGitHubProject,
                        onReportIssue = viewModel::openGitHubIssue,
                        onOpenLanguageSettings = viewModel::openLanguageSettings,
                        onChooseTargetApps = viewModel::requestChooseTargetApps,
                        onToggleTargetApp = viewModel::toggleTargetApp,
                        onConfirmTargetApps = viewModel::confirmTargetApps,
                        onResetTargetApps = viewModel::resetTargetApps,
                        onDismissDialog = viewModel::dismissDialog,
                        onConfirmRestoreWithoutMarkers = viewModel::confirmRestoreWithoutMarkers,
                        onConfirmClearAll = viewModel::confirmClearAll,
                        onConfirmWipeData = viewModel::confirmWipeData,
                        onConfirmDialog = viewModel::confirmDialog,
                        onVerifySim = { viewModel.verifySim(selectedSim) },
                        onForgetLegacy = { viewModel.requestForgetLegacy(selectedSim) },
                        onDismissNotice = viewModel::dismissNotice,
                    ),
                )
            }
        }
    }

    /** The activity is `singleTop`, so a second tap on the notification lands here, not in onCreate. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        // Shizuku may have been started or revoked, a SIM swapped, or a target app installed or removed
        // while this screen was in the background. The target-app panel owns any explicit refresh, so
        // returning here only performs cheap state reads.
        viewModel.refreshShizuku()
        viewModel.refreshSims()
        viewModel.refreshTargetApps()
    }

    /**
     * The Restore button on the ongoing notification.
     *
     * The intent is consumed by clearing its action, because the activity keeps it: without that, coming
     * back to the app from Recents after a restore would re-deliver the same intent and run the whole
     * privileged operation a second time on a SIM that no longer has an override.
     */
    private fun handleIntent(intent: Intent?) {
        // MainActivity is the exported launcher. An arbitrary app can send it an explicit intent;
        // only the non-exported alias used by our immutable PendingIntent may request a restore.
        val incoming = intent ?: return
        if (incoming.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val component = incoming.component ?: return
        val restore = NotificationRestoreContract.accepts(incoming.action, component.packageName, component.className, packageName)
        if (!restore && !NotificationRestoreContract.views(incoming.action, component.packageName, component.className, packageName)) return
        val subId = incoming.getIntExtra(EXTRA_SUB_ID, -1)
        incoming.action = Intent.ACTION_MAIN
        viewModel.openNotification(subId, restore, incoming.getStringExtra(EXTRA_CARD), incoming.identifier)
    }

    companion object {
        /** Set on the pending intent behind the notification's Restore action. */
        const val ACTION_RESTORE = "com.ritelt.regionoverride.action.RESTORE"

        const val ACTION_VIEW_SIM = "com.ritelt.regionoverride.action.VIEW_SIM"

        const val EXTRA_CARD = "com.ritelt.regionoverride.extra.CARD"
        const val EXTRA_SUB_ID = "com.ritelt.regionoverride.extra.SUB_ID"
    }
}
