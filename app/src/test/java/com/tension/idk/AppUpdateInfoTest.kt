package com.tension.idk

import com.tension.idk.data.AppUpdateInfo
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateInfoTest {

    @Test
    fun testForcedUpdateFlag() {
        val forcedInfo = AppUpdateInfo(
            apkUrl = "https://example.com/app.apk",
            latestVersion = 5L,
            minVersion = 4L,
            forceUpdate = true,
            isForced = true
        )
        assertTrue(forcedInfo.isForced)

        val optionalInfo = AppUpdateInfo(
            apkUrl = "https://example.com/app.apk",
            latestVersion = 5L,
            minVersion = 1L,
            forceUpdate = false,
            isForced = false
        )
        assertFalse(optionalInfo.isForced)
    }
}
