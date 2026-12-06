package com.rootai

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color

class MainActivity : ComponentActivity() {
    private val vm: VM by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Bridge.vm = vm
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                primary = Color(0xFF7AA2FF), onPrimary = Color(0xFF0B1020),
                background = Color(0xFF05070D), surface = Color(0xFF0B1020)
            )) { AppRoot(vm) }
        }
    }
    override fun onStart() { super.onStart(); vm.onForeground() }
    override fun onStop() { super.onStop(); vm.onBackground() }
}
