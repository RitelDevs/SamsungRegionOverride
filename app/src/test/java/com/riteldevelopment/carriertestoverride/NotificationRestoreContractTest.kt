package com.riteldevelopment.carriertestoverride

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationRestoreContractTest {
    private val appPackage = "com.ritelt.regionoverride.debug"

    @Test
    fun exportedLauncherCannotAcceptAutomaticRestore() {
        assertFalse(NotificationRestoreContract.accepts(
            MainActivity.ACTION_RESTORE, appPackage, MainActivity::class.java.name, appPackage,
        ))
        assertFalse(NotificationRestoreContract.accepts(
            MainActivity.ACTION_RESTORE, null, null, appPackage,
        ))
    }

    @Test
    fun onlyOurPrivateAliasAndRestoreActionAreAccepted() {
        assertTrue(NotificationRestoreContract.accepts(
            MainActivity.ACTION_RESTORE, appPackage,
            NotificationRestoreContract.COMPONENT_CLASS, appPackage,
        ))
        assertFalse(NotificationRestoreContract.accepts(
            MainActivity.ACTION_RESTORE, "other.app",
            NotificationRestoreContract.COMPONENT_CLASS, appPackage,
        ))
        assertFalse(NotificationRestoreContract.accepts(
            "android.intent.action.MAIN", appPackage,
            NotificationRestoreContract.COMPONENT_CLASS, appPackage,
        ))
    }
    @Test
    fun viewingANotificationNeedsItsPrivateComponentAndCannotStartRestore() {
        assertTrue(NotificationRestoreContract.views(MainActivity.ACTION_VIEW_SIM, appPackage,
            NotificationRestoreContract.COMPONENT_CLASS, appPackage))
        assertFalse(NotificationRestoreContract.accepts(MainActivity.ACTION_VIEW_SIM, appPackage,
            NotificationRestoreContract.COMPONENT_CLASS, appPackage))
        assertFalse(NotificationRestoreContract.views(MainActivity.ACTION_VIEW_SIM, appPackage,
            MainActivity::class.java.name, appPackage))
    }
}
