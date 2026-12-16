package com.theperfectfilemanager

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.fragment.app.FragmentActivity
import com.theperfect.core.data.db.EncryptedVaultSession
import com.theperfect.feature.browser.BrowserUiViewModel
import com.theperfect.feature.vault.VaultUiViewModel
import com.theperfectfilemanager.ui.theme.ThePerfectTheme

class MainActivity : FragmentActivity() {
  private val appGraph: AppGraph by lazy { AppGraph(applicationContext) }
  private val browserViewModel: BrowserUiViewModel by lazy {
    appGraph.createBrowserViewModel()
  }
  private var vaultViewModelInitialized: Boolean = false
  private val vaultViewModel: VaultUiViewModel<EncryptedVaultSession> by lazy {
    vaultViewModelInitialized = true
    appGraph.createVaultViewModel()
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    setContent {
      ThePerfectTheme {
        ThePerfectAppShell(
          appGraph = appGraph,
          browserViewModel = browserViewModel,
          vaultViewModel = vaultViewModel,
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
