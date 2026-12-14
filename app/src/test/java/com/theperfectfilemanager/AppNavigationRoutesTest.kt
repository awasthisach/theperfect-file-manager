package com.theperfectfilemanager

import com.theperfect.core.model.search.EmbeddingModelReadiness
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppNavigationRoutesTest {

  @Test
  fun navigationDestinations_containSearchBrowserVaultAndSettings_andStartAtSearch() {
    val routes = AppDestination.entries.map { it.route }
    assertEquals(4, routes.size)
    assertTrue("Navigation must include 'search' route", "search" in routes)
    assertTrue("Navigation must include browser route", "browser" in routes)
    assertTrue("Navigation must include 'vault' route", "vault" in routes)
    assertTrue("Navigation must include 'settings' route", "settings" in routes)
    assertEquals("search", AppShellRoutes.SEARCH)
    assertEquals("browser", AppShellRoutes.BROWSER)
    assertEquals("vault", AppShellRoutes.VAULT)
    assertEquals("settings", AppShellRoutes.SETTINGS)
    assertEquals("privacy", AppShellRoutes.PRIVACY)
    assertEquals("search", AppShellRoutes.START_DESTINATION)
  }

  @Test
  fun unwiredSearchViewModel_preservesHonestLicenseStopReadiness() {
    val viewModel = createUnwiredSearchViewModel()
    val state = viewModel.uiState.value
    assertEquals(EmbeddingModelReadiness.LICENSE_UNVERIFIED_STOP, state.modelReadiness)
    assertFalse(state.isSemanticSearchEnabled)
    assertFalse(state.isIndexStoreWired)
    assertFalse(state.isStartOrResumeEnabled)
    assertFalse(state.isPauseEnabled)
  }
}
