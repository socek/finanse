package io.github.socek.finanse.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import io.github.socek.finanse.data.EXPENSE
import io.github.socek.finanse.data.Loans
import io.github.socek.finanse.data.Repository
import io.github.socek.finanse.data.Storage
import io.github.socek.finanse.data.ValidationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.YearMonth

sealed interface Screen {
    data object Home : Screen
    data class Transaction(
        val id: Long? = null,
        val kind: String = EXPENSE,
        val walletId: Long? = null,
        val recurringId: Long? = null,
        val copyOf: Long? = null,
        val notificationId: Long? = null,
    ) : Screen
    data class Transfer(val id: Long? = null, val fromId: Long? = null) : Screen
    data class Loan(val id: Long) : Screen
    data class LoanEdit(val id: Long? = null, val walletId: Long? = null) : Screen
    data class LoanItem(val loanId: Long, val role: String, val itemId: Long? = null) : Screen
    data class PriceHistory(val name: String) : Screen
    data object Inbox : Screen
    data object Categories : Screen
    data object Database : Screen
}

enum class Tab(val label: String) {
    Wallets("Portfele"),
    Entries("Operacje"),
    Products("Produkty"),
    Recurring("Cykliczne"),
    Loans("Pożyczki"),
    Report("Raport"),
}

/** Stan całej aplikacji: nawigacja, wspólne filtry i licznik zmian danych. */
class AppState(val storage: Storage) {
    val repo: Repository get() = storage.repository
    val loans: Loans get() = storage.loans

    /** Zwiększany po każdym zapisie; ekrany wczytują dane ponownie, gdy się zmieni. */
    var version by mutableIntStateOf(0)
        private set

    /** Liczba zmian wpisanych na telefonie; po każdej synchronizacja rusza po chwili. */
    var localChanges by mutableIntStateOf(0)
        private set

    var syncing by mutableStateOf(false)
    var syncStatus by mutableStateOf<String?>(null)
    var googleConnected by mutableStateOf(storage.prefs.getBoolean("google_connected", false))
        private set
    var syncAuto by mutableStateOf(storage.prefs.getBoolean("sync_auto", true))
        private set

    fun setGoogle(connected: Boolean) {
        googleConnected = connected
        storage.prefs.edit().putBoolean("google_connected", connected).apply()
    }

    fun setAutoSync(enabled: Boolean) {
        syncAuto = enabled
        storage.prefs.edit().putBoolean("sync_auto", enabled).apply()
    }

    val stack = mutableStateListOf<Screen>(Screen.Home)
    var tab by mutableStateOf(Tab.Wallets)

    /** Portfele na liście operacji; pusty zbiór to wszystkie. */
    var walletFilter by mutableStateOf<Set<Long>>(emptySet())
    var month by mutableStateOf(YearMonth.now())
    var search by mutableStateOf("")

    /** Kategoria na liście produktów: null to wszystkie, 0 to produkty bez kategorii. */
    var productCategory by mutableStateOf<Long?>(null)
    var reportCurrency by mutableStateOf<String?>(null)

    var message by mutableStateOf<String?>(null)

    val screen: Screen get() = stack.last()

    fun changed() {
        version++
        localChanges++
    }

    /** Dane zmieniły się poza ekranami, np. po synchronizacji: tylko odświeżenie widoków. */
    fun reload() {
        version++
    }

    fun open(screen: Screen) {
        stack.add(screen)
    }

    fun back() {
        if (stack.size > 1) stack.removeAt(stack.lastIndex)
    }

    fun showWallet(walletId: Long) {
        walletFilter = setOf(walletId)
        tab = Tab.Entries
    }
}

/** Wykonuje zapis w tle; zwraca komunikaty błędów, pustą listę po sukcesie. */
suspend fun attempt(block: () -> Unit): List<String> = withContext(Dispatchers.IO) {
    try {
        block()
        emptyList()
    } catch (error: ValidationException) {
        error.errors
    } catch (error: Exception) {
        listOf(error.message ?: error.toString())
    }
}

/** Dane wczytane w tle; poprzednia wartość zostaje widoczna do czasu nowej. */
@Composable
fun <T> rememberLoaded(app: AppState, vararg keys: Any?, load: () -> T): T? {
    var value by remember { mutableStateOf<T?>(null) }
    LaunchedEffect(app.version, *keys) {
        value = withContext(Dispatchers.IO) {
            try {
                load()
            } catch (error: Exception) {
                app.message = error.message ?: error.toString()
                null
            }
        } ?: value
    }
    return value
}
