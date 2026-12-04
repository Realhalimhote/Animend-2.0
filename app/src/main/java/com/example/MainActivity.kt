package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.example.ui.AniMendApp
import com.example.ui.theme.AniMendTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val appContainer = (application as AniMendApplication).appContainer
        setContent {
            AniMendTheme {
                AniMendApp(appContainer = appContainer)
            }
        }
    }
}
