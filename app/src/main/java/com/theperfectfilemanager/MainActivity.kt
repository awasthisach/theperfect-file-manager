package com.theperfectfilemanager

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModelProvider
import com.theperfectfilemanager.ui.theme.ThePerfectTheme

class MainActivity : FragmentActivity() {
  private val retainedState: MainActivityViewModel by lazy {
    ViewModelProvider(this)[MainActivityViewModel::class.java]
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    setContent {
      ThePerfectTheme {
        ThePerfectAppShell(
          appGraph = retainedState.appGraph,
          browserViewModel = retainedState.browserViewModel,
          vaultViewModel = retainedState.vaultViewModel,
        )
      }
    }
  }
}
