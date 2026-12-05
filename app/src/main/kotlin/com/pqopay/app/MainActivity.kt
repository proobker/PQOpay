package com.pqopay.app

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import com.pqopay.app.ui.Ink
import com.pqopay.app.ui.PqoTheme

private enum class Screen { Home, AddMoney, Receive, Pay }

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        setContent {
            PqoTheme {
                val auth = remember { SampleAuth(applicationContext) }
                var signedUp by remember { mutableStateOf(auth.hasProfile) }
                // Survives rotation but not the process, so a cold start always asks for the PIN.
                var unlocked by rememberSaveable { mutableStateOf(false) }

                Box(Modifier.fillMaxSize().background(Ink.paper).statusBarsPadding()) {
                    when {
                        !signedUp -> SignUpScreen(auth) {
                            signedUp = true
                            unlocked = true
                        }
                        !unlocked -> UnlockScreen(auth) { unlocked = true }
                        else -> Wallet(onLock = { unlocked = false })
                    }
                }
            }
        }
    }
}

@Composable
private fun Wallet(onLock: () -> Unit) {
    val vm: WalletViewModel = viewModel()
    val ui by vm.ui.collectAsState()
    var screen by rememberSaveable { mutableStateOf(Screen.Home) }
    val home = { screen = Screen.Home }
    BackHandler(screen != Screen.Home, home)

    when (screen) {
        Screen.Home -> HomeScreen(
            vm,
            onReceive = { screen = Screen.Receive },
            onPay = { screen = Screen.Pay },
            onAddMoney = { screen = Screen.AddMoney },
            onLock = onLock,
        )
        Screen.AddMoney -> AmountScreen(
            title = "Add money",
            hint = "Paid from your bank or wallet, then issued as bonds",
            action = "Add",
            currency = ui.currency,
            onBack = home,
        ) {
            vm.load(it)
            home()
        }
        Screen.Receive -> ReceiveScreen(vm, ui.currency, home)
        Screen.Pay -> PayScreen(vm, ui.currency, ui.balance, home)
    }
}
