package com.theperfectfilemanager

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.theperfect.feature.search.SearchUiViewModel
import com.theperfectfilemanager.ui.theme.MyApplicationTheme

class MainActivity : ComponentActivity() {
  private val searchViewModel: SearchUiViewModel by lazy { createUnwiredSearchViewModel() }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    setContent {
      MyApplicationTheme {
        ThePerfectAppShell(searchViewModel = searchViewModel)
      }
    }
  }
}
