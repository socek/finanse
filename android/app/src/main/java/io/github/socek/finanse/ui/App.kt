@file:OptIn(ExperimentalMaterial3Api::class)

package io.github.socek.finanse.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.EventRepeat
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.PieChart
import androidx.compose.material.icons.filled.Receipt
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private const val AUTO_SYNC_DELAY_MS = 10_000L

@Composable
fun App(app: AppState) {
    BackHandler(enabled = app.stack.size > 1) { app.back() }
    BackHandler(enabled = app.stack.size == 1 && app.tab != Tab.Wallets) { app.tab = Tab.Wallets }

    // Automatyczna synchronizacja: po uruchomieniu i chwilę po każdej zmianie na telefonie.
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        if (app.syncAuto && app.googleConnected && withContext(Dispatchers.IO) { app.storage.driveSync.enabled() }) {
            app.runSync(context, SyncAction.Sync, quiet = true)
        }
    }
    LaunchedEffect(app.localChanges) {
        if (app.localChanges == 0 || !app.syncAuto || !app.googleConnected) return@LaunchedEffect
        delay(AUTO_SYNC_DELAY_MS)
        if (withContext(Dispatchers.IO) { app.storage.driveSync.enabled() }) {
            app.runSync(context, SyncAction.Sync, quiet = true)
        }
    }

    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(app.message) {
        val message = app.message ?: return@LaunchedEffect
        snackbar.showSnackbar(message)
        app.message = null
    }

    Box(Modifier.fillMaxSize()) {
        val screen = app.screen
        key(app.stack.size, screen) {
            when (screen) {
                Screen.Home -> HomeScreen(app)
                is Screen.Transaction -> TransactionScreen(app, screen)
                is Screen.Transfer -> TransferScreen(app, screen)
                is Screen.Loan -> LoanScreen(app, screen)
                is Screen.LoanEdit -> LoanEditScreen(app, screen)
                is Screen.LoanItem -> LoanItemScreen(app, screen)
                is Screen.PriceHistory -> PriceHistoryScreen(app, screen)
                Screen.Inbox -> InboxScreen(app)
                Screen.Categories -> CategoriesScreen(app)
                Screen.Database -> DatabaseScreen(app)
            }
        }
        SnackbarHost(
            snackbar,
            Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 80.dp),
        )
    }
}

private fun Tab.icon(): ImageVector = when (this) {
    Tab.Wallets -> Icons.Filled.AccountBalanceWallet
    Tab.Entries -> Icons.Filled.Receipt
    Tab.Products -> Icons.Filled.ShoppingCart
    Tab.Recurring -> Icons.Filled.EventRepeat
    Tab.Loans -> Icons.Filled.People
    Tab.Report -> Icons.Filled.PieChart
}

@Composable
private fun HomeScreen(app: AppState) {
    val due = rememberLoaded(app) { app.repo.countDue() } ?: 0L
    val payments = pendingPayments()
    Scaffold(
        bottomBar = {
            NavigationBar {
                Tab.entries.forEach { tab ->
                    NavigationBarItem(
                        selected = app.tab == tab,
                        onClick = { app.tab = tab },
                        icon = {
                            val badge = when (tab) {
                                Tab.Recurring -> due.toInt()
                                Tab.Entries -> payments
                                else -> 0
                            }
                            if (badge > 0) {
                                BadgedBox(badge = { Badge { Text(badge.toString()) } }) { Icon(tab.icon(), null) }
                            } else {
                                Icon(tab.icon(), null)
                            }
                        },
                        label = { Text(tab.label, maxLines = 1) },
                        // Przy sześciu zakładkach podpis ma tylko wybrana, żeby się nie ściskały.
                        alwaysShowLabel = false,
                    )
                }
            }
        },
    ) { padding ->
        Box(Modifier.padding(bottom = padding.calculateBottomPadding())) {
            when (app.tab) {
                Tab.Wallets -> WalletsScreen(app)
                Tab.Entries -> EntriesScreen(app)
                Tab.Products -> ProductsScreen(app)
                Tab.Recurring -> RecurringScreen(app)
                Tab.Loans -> LoansScreen(app)
                Tab.Report -> ReportScreen(app)
            }
        }
    }
}

/** Górny pasek ekranów głównych, z menu prowadzącym do kategorii i pliku bazy. */
@Composable
fun MainTopBar(app: AppState, title: String, actions: @Composable RowScope.() -> Unit = {}) {
    var menu by remember { mutableStateOf(false) }
    TopAppBar(
        title = { Text(title) },
        actions = {
            actions()
            IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, contentDescription = "Więcej") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("Płatności z powiadomień") }, onClick = {
                    menu = false
                    app.open(Screen.Inbox)
                })
                DropdownMenuItem(text = { Text("Kategorie") }, onClick = {
                    menu = false
                    app.open(Screen.Categories)
                })
                DropdownMenuItem(text = { Text("Baza danych i synchronizacja") }, onClick = {
                    menu = false
                    app.open(Screen.Database)
                })
            }
        },
    )
}

/** Górny pasek ekranów podrzędnych, ze strzałką powrotu. */
@Composable
fun BackTopBar(app: AppState, title: String, actions: @Composable RowScope.() -> Unit = {}) {
    TopAppBar(
        title = { Text(title) },
        navigationIcon = {
            IconButton(onClick = { app.back() }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Wróć")
            }
        },
        actions = actions,
    )
}
