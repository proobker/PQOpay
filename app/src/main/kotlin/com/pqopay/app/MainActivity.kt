package com.pqopay.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel

private enum class Screen { Home, Receive, Pay }

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(Modifier.safeDrawingPadding()) {
                    val vm: WalletViewModel = viewModel()
                    var screen by rememberSaveable { mutableStateOf(Screen.Home) }
                    BackHandler(screen != Screen.Home) { screen = Screen.Home }
                    when (screen) {
                        Screen.Home -> HomeScreen(vm, onReceive = { screen = Screen.Receive }, onPay = { screen = Screen.Pay })
                        Screen.Receive -> ReceiveScreen(vm) { screen = Screen.Home }
                        Screen.Pay -> PayScreen(vm) { screen = Screen.Home }
                    }
                }
            }
        }
    }
}
