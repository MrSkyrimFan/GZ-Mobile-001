package com.greenezone.gzphotoeditor

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.ui.ProCanvasSizeDialog
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProCanvasSizeDialogTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun imageSizeFieldsAndFeedbackAreReachableInCompactLargeText() {
        val initial = ProPixelSize(128, 128)
        val attempts = mutableListOf<ProPixelSize>()
        val widthPx = rule.activity.resources.displayMetrics.widthPixels
        rule.setContent {
            val density = LocalDensity.current
            val compactDensity = maxOf(density.density, widthPx / 320f)
            CompositionLocalProvider(LocalDensity provides Density(compactDensity, fontScale = 2f)) {
                MaterialTheme {
                    ProCanvasSizeDialog(
                        initial,
                        "Downsample photos for export and keep the composition’s proportions and editable layers.",
                        onDismiss = {},
                        onApply = { size ->
                            attempts += size
                            if (size.width == size.height) null else "Keep the current width-to-height ratio."
                        },
                        resample = true
                    )
                }
            }
        }

        val width = rule.onNodeWithTag("pro-image-size-width")
        val height = rule.onNodeWithTag("pro-image-size-height")
        val apply = rule.onNodeWithText("Apply image size", substring = false)
        width.performScrollTo().assertIsDisplayed().performTextReplacement("64")
        height.performScrollTo().assertIsDisplayed().performTextReplacement("80")
        apply.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        rule.onNodeWithText("Keep the current width-to-height ratio.").performScrollTo().assertIsDisplayed()

        height.performScrollTo().assertIsDisplayed().performTextReplacement("64")
        apply.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        rule.runOnIdle {
            assertEquals(listOf(ProPixelSize(64, 80), ProPixelSize(64, 64)), attempts)
        }
    }
}
