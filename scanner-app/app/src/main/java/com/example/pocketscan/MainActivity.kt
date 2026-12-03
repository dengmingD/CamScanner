package com.example.pocketscan

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.example.pocketscan.core.ui.PocketScanTheme
import com.example.pocketscan.navigation.AppNavHost

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val repository = (application as PocketScanApp).repository
        setContent {
            PocketScanTheme {
                AppNavHost(repository = repository)
            }
        }
    }
}
