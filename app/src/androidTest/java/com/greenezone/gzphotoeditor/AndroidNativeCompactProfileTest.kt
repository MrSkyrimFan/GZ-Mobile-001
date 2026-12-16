package com.greenezone.gzphotoeditor

import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidNativeCompactProfileTest {
    @Test
    fun restoresPriorNativeProfileAfterAssertionFailure() {
        val ordinaryActivity = launchAndReadActivityProfile()
        val priorNativeProfile = AndroidNativeCompactProfile.snapshot()
        assertTrue(
            "The ordinary Activity must exercise both compact profile changes. Observed $ordinaryActivity",
            ordinaryActivity.screenWidthDp != 320 && ordinaryActivity.fontScale != 2f,
        )

        val expectedFailure = AssertionError("Intentional failure after closing the compact Activity")
        val observedFailure = assertThrows(AssertionError::class.java) {
            AndroidNativeCompactProfile.withCompactProfile<Unit> {
                val compactActivity = launchAndReadActivityProfile()
                assertEquals("Compact Activity width in dp", 320, compactActivity.screenWidthDp)
                assertEquals("Compact Activity font scale", 2f, compactActivity.fontScale, 0f)
                throw expectedFailure
            }
        }

        assertSame("The fixture assertion must remain the primary failure", expectedFailure, observedFailure)
        assertArrayEquals(
            "Compact profile cleanup must succeed after the fixture assertion",
            emptyArray<Throwable>(),
            observedFailure.suppressed,
        )
        assertEquals(
            "Native display configuration and settings must be restored exactly",
            priorNativeProfile,
            AndroidNativeCompactProfile.snapshot(),
        )
        assertEquals(
            "A fresh ordinary Activity must start with its original configuration",
            ordinaryActivity,
            launchAndReadActivityProfile(),
        )
    }

    private fun launchAndReadActivityProfile(): ActivityProfile =
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            lateinit var profile: ActivityProfile
            scenario.onActivity { activity ->
                val config = activity.resources.configuration
                profile = ActivityProfile(
                    densityDpi = config.densityDpi,
                    screenWidthDp = config.screenWidthDp,
                    screenHeightDp = config.screenHeightDp,
                    smallestScreenWidthDp = config.smallestScreenWidthDp,
                    fontScale = config.fontScale,
                    orientation = config.orientation,
                )
            }
            profile
        }

    private data class ActivityProfile(
        val densityDpi: Int,
        val screenWidthDp: Int,
        val screenHeightDp: Int,
        val smallestScreenWidthDp: Int,
        val fontScale: Float,
        val orientation: Int,
    )
}
