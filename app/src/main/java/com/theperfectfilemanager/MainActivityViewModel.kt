package com.theperfectfilemanager

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import com.theperfect.core.data.db.EncryptedVaultSession
import com.theperfect.feature.browser.BrowserUiViewModel
import com.theperfect.feature.vault.VaultUiViewModel

class MainActivityViewModel(application: Application) : AndroidViewModel(application) {
  val appGraph: AppGraph = AppGraph(application.applicationContext)
  val browserViewModel: BrowserUiViewModel = appGraph.createBrowserViewModel()
  val vaultViewModel: VaultUiViewModel<EncryptedVaultSession> = appGraph.createVaultViewModel()

  override fun onCleared() {
    vaultViewModel.close()
    super.onCleared()
  }
}
