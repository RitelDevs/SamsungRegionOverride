package com.riteldevelopment.carriertestoverride

import android.content.ComponentName
import android.content.pm.ActivityInfo
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationRestoreSecurityTest {
    @Test
    fun automaticRestoreEntryPointIsPrivateAndSharesTheLauncherActivity() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = context.packageManager
        val launcher = manager.getActivityInfo(ComponentName(context, MainActivity::class.java), 0)
        val restore = manager.getActivityInfo(
            ComponentName(context.packageName, NotificationRestoreContract.COMPONENT_CLASS), 0,
        )
        assertTrue(launcher.exported)
        assertFalse(restore.exported)
        assertEquals(MainActivity::class.java.name, restore.targetActivity)
        assertEquals(launcher.processName, restore.processName)
        assertEquals(ActivityInfo.LAUNCH_SINGLE_TOP, restore.launchMode)
    }
}
