package com.bingbaihanji.valkey

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.bingbaihanji.valkey.ui.ValkeyApp
import com.bingbaihanji.valkey.ui.theme.ValkeyTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as ValkeyApplication).container
        setContent {
            ValkeyTheme {
                ValkeyApp(container)
            }
        }
    }
}
