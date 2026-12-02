@file:OptIn(ExperimentalMaterial3Api::class)

package io.github.socek.finanse.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.socek.finanse.data.EXPENSE
import io.github.socek.finanse.data.INCOME
import io.github.socek.finanse.data.Money
import io.github.socek.finanse.data.Recurring
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** Tyle dni przed terminem płatność jest wyróżniana jako zbliżająca się. */
private const val DUE_SOON_DAYS = 7

private val UNIT_FORMS = mapOf(
    "day" to Triple("dzień", "dni", "dni"),
    "week" to Triple("tydzień", "tygodnie", "tygodni"),
    "month" to Triple("miesiąc", "miesiące", "miesięcy"),
    "year" to Triple("rok", "lata", "lat"),
)

/** Forma po liczbie: 1, 2–4 (poza 12–14) i pozostałe. */
private fun unitName(unit: String, count: Long): String {
    val (one, few, many) = UNIT_FORMS.getValue(unit)
    return when {
        count == 1L -> one
        count % 10 in 2L..4L && count % 100 !in 12L..14L -> few
        else -> many
    }
}

private fun periodText(unit: String?, count: Int?): String = when {
    unit == null -> "bez terminu"
    count == null || count == 1 -> "co ${unitName(unit, 1)}"
    else -> "co $count ${unitName(unit, count.toLong())}"
}

private fun daysUntilDue(item: Recurring): Long? {
    if (item.nextDueOn == null || item.finished || item.suspended) return null
    return ChronoUnit.DAYS.between(LocalDate.now(), LocalDate.parse(item.nextDueOn))
}

private fun dueText(days: Long): String = when {
    days < 0 -> "po terminie ${-days} ${unitName("day", -days)}"
    days == 0L -> "dzisiaj"
    days == 1L -> "jutro"
    else -> "za $days ${unitName("day", days)}"
}

@Composable
fun RecurringScreen(app: AppState) {
    val items = rememberLoaded(app) { app.repo.recurring() }
    val scope = rememberCoroutineScope()
    var skipping by remember { mutableStateOf<Recurring?>(null) }

    Scaffold(
        topBar = { MainTopBar(app, "Płatności cykliczne") },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { padding ->
        if (items == null) return@Scaffold
        if (items.isEmpty()) {
            EmptyState(
                "Nie ma transakcji cyklicznych.\nSzablony płatności, np. czynszu czy abonamentu, dodasz w aplikacji na komputerze.",
                Modifier.padding(padding),
            )
            return@Scaffold
        }
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(items, key = { it.id }) { item ->
                RecurringCard(
                    item,
                    onPay = { app.open(Screen.Transaction(recurringId = item.id, kind = item.kind)) },
                    onSkip = { skipping = item },
                    onSuspend = {
                        scope.launch {
                            val errors = attempt { app.repo.setSuspended(item.id, !item.suspended) }
                            if (errors.isEmpty()) {
                                app.changed()
                                app.message = if (item.suspended) "Wznowiono „${item.description}”." else "Zawieszono „${item.description}”."
                            } else {
                                app.message = errors.joinToString("\n")
                            }
                        }
                    },
                )
            }
            item(key = "totals") { RecurringTotals(items) }
        }
    }

    skipping?.let { item ->
        ConfirmDialog(
            title = "Pominąć płatność?",
            text = "Termin „${item.description}” przesunie się o jeden okres bez tworzenia transakcji.",
            confirm = "Pomiń",
            onConfirm = {
                scope.launch {
                    val errors = attempt { app.repo.skipDue(item.id) }
                    if (errors.isEmpty()) app.changed() else app.message = errors.joinToString("\n")
                }
            },
            onDismiss = { skipping = null },
        )
    }
}

/** Sumy wydatków i przychodów według walut, bez zakończonych, zawieszonych i bez ustalonej kwoty. */
@Composable
private fun RecurringTotals(items: List<Recurring>) {
    val counted = items.filter { it.countsToTotals }
    val expense = counted.filter { it.kind == EXPENSE }.groupBy { it.currency }.mapValues { (_, l) -> l.sumOf { it.totalCents ?: 0L } }
    val income = counted.filter { it.kind == INCOME }.groupBy { it.currency }.mapValues { (_, l) -> l.sumOf { it.totalCents ?: 0L } }
    val colors = LocalAmountColors.current
    Column(Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("Suma", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        if (expense.isEmpty() && income.isEmpty()) Text("Brak kwot do zsumowania.", style = MaterialTheme.typography.bodyMedium)
        if (expense.isNotEmpty()) Text("Wydatki: " + Money.formatTotals(expense, "−"), color = colors.expense)
        if (income.isNotEmpty()) Text("Przychody: " + Money.formatTotals(income, "+"), color = colors.income)
        Text(
            "Bez zakończonych, zawieszonych i tych z kwotą ustalaną przy płatności.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun RecurringCard(item: Recurring, onPay: () -> Unit, onSkip: () -> Unit, onSuspend: () -> Unit) {
    val colors = LocalAmountColors.current
    val days = daysUntilDue(item)
    Card(Modifier.fillMaxWidth().alpha(if (item.suspended) 0.6f else 1f)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(item.description, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                if (item.totalCents != null && item.productCount > 0) {
                    AmountText(item.totalCents, item.currency, item.kind)
                } else {
                    Text("kwota przy płatności", style = MaterialTheme.typography.bodySmall)
                }
            }
            Text(
                listOfNotNull(item.walletName, periodText(item.periodUnit, item.periodCount), item.categories)
                    .joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            when {
                item.finished -> Text("Zakończona: licznik doszedł do zera", style = MaterialTheme.typography.bodyMedium)
                item.suspended -> Text(
                    "Zawieszona" + (item.nextDueOn?.let { " · termin ${formatDate(it)}" } ?: "") +
                        ": nie liczy się do sum ani płatności po terminie",
                    style = MaterialTheme.typography.bodyMedium,
                )
                days != null -> Text(
                    "Termin: ${formatDate(item.nextDueOn!!)} (${dueText(days)})",
                    color = when {
                        days < 0 -> colors.expense
                        days <= DUE_SOON_DAYS -> colors.warning
                        else -> MaterialTheme.colorScheme.onSurface
                    },
                    fontWeight = if (days <= DUE_SOON_DAYS) FontWeight.SemiBold else FontWeight.Normal,
                )
            }
            val details = listOfNotNull(
                item.remaining?.takeIf { !item.finished }?.let { "Zostało płatności: $it" },
                item.lastPaidOn?.let { "Ostatnio: ${formatDate(it)}" },
            )
            if (details.isNotEmpty()) {
                Text(details.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
            }
            if (!item.finished) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                    Button(onClick = onPay) { Text("Zapłać") }
                    if (item.nextDueOn != null && !item.suspended) TextButton(onClick = onSkip) { Text("Pomiń") }
                    TextButton(onClick = onSuspend) { Text(if (item.suspended) "Wznów" else "Zawieś") }
                }
            }
        }
    }
}
