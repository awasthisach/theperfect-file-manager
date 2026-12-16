package com.theperfectfilemanager

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Rule
import org.junit.Test

class AppLaunchSmokeTest {
  @get:Rule
  val composeRule = createAndroidComposeRule<MainActivity>()

  @Test
  fun appLaunches_withoutCrashing() {
    composeRule.waitForIdle()
  }
}
