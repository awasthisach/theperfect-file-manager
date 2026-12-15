package com.theperfectfilemanager

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.fragment.app.FragmentActivity
import com.theperfect.core.data.db.EncryptedVaultSession
import com.theperfect.feature.browser.BrowserUiViewModel
import com.theperfect.feature.search.SearchUiViewModel
import com.theperfect.feature.settings.SettingsUiViewModel
import com.theperfect.feature.vault.VaultUiViewModel
import com.theperfectfilemanager.ui.theme.ThePerfectTheme

class MainActivity : FragmentActivity() {
  private val appGraph: AppGraph by lazy { AppGraph(applicationContext) }
  private val searchViewModel: SearchUiViewModel by lazy {
    appGraph.createSearchViewModel(session = null)
  }
  private val browserViewModel: BrowserUiViewModel by lazy {
    appGraph.createBrowserViewModel()
  }
  private var vaultViewModelInitialized: Boolean = false
  private val vaultViewModel: VaultUiViewModel<EncryptedVaultSession> by lazy {
    vaultViewModelInitialized = true
    appGraph.createVaultViewModel()
  }
  private val settingsViewModel: SettingsUiViewModel by lazy {
    appGraph.createSettingsViewModel(
      session = null,
      onIndexMutated = { searchViewModel.refreshStatus() },
    )
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    setContent {
      ThePerfectTheme {
        ThePerfectAppShell(
          searchViewModel = searchViewModel,
          browserViewModel = browserViewModel,
          vaultViewModel = vaultViewModel,
          settingsViewModel = settingsViewModel,
        )
      }
    }
  }

  override fun onDestroy() {
    if (!isChangingConfigurations && vaultViewModelInitialized) {
      vaultViewModel.close()
    }
    super.onDestroy()
  }
}
