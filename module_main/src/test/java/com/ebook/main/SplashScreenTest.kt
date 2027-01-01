package com.ebook.main

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.ebook.common.ui.preview.AppPreview
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemClock

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class SplashScreenTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `欢迎页重建沿用原倒计时`() {
        var launches = 0
        val restore = StateRestorationTester(ui)
        restore.setContent { AppPreview { SplashScreen { launches++ } } }
        ui.waitForIdle()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(2))
        restore.emulateSavedInstanceStateRestore()
        ui.runOnIdle { assertEquals(0, launches) }
        ShadowSystemClock.advanceBy(Duration.ofMillis(1100))
        ui.mainClock.advanceTimeBy(1200)
        ui.runOnIdle { assertEquals(1, launches) }
    }

    @Test
    fun `点击跳过只跳转一次`() {
        var launches = 0
        ui.setContent { AppPreview { SplashScreen { launches++ } } }
        ui.onNodeWithText(ui.activity.getString(R.string.skip_countdown, 3)).performClick()
        ui.mainClock.advanceTimeBy(200)
        ui.runOnIdle { assertEquals(1, launches) }
        ShadowSystemClock.advanceBy(Duration.ofSeconds(4))
        ui.mainClock.advanceTimeBy(4000)
        ui.runOnIdle { assertEquals(1, launches) }
    }
}
