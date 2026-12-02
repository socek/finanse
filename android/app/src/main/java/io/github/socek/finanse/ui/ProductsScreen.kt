@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package io.github.socek.finanse.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.socek.finanse.data.INCOME
import io.github.socek.finanse.data.Money
import io.github.socek.finanse.data.PriceHistory
import io.github.socek.finanse.data.ProductEntry
import io.github.socek.finanse.data.WALLET_VAT

/** Wybór kategorii w filtrze: `id` null to wszystkie, 0 to produkty bez kategorii. */
private data class CategoryFilter(val id: Long?, val name: String)

/**
 * Same pozycje rachunków wybranych portfeli, według dni, jak zakładka „Produkty” na
 * komputerze. Portfele, miesiąc i szukany tekst są wspólne z listą operacji.
 */
@Composable
fun ProductsScreen(app: AppState) {
    val wallets = rememberLoaded(app) { app.repo.wallets() }
    val categories = rememberLoaded(app) { app.repo.categories() }
    val selected = app.walletFilter.filter { id -> wallets?.any { it.id == id } ?: true }.toSet()
    val shownIds = if (selected.isEmpty()) wallets.orEmpty().map { it.id } else selected.toList()
    val month = app.month
    val list = rememberLoaded(app, shownIds, month, app.search, app.productCategory) {
        app.repo.products(shownIds, month.atDay(1).toString(), month.atEndOfMonth().toString(), app.search, app.productCategory)
    }
    var searching by remember { mutableStateOf(app.search.isNotEmpty()) }
    var marked by remember(list) { mutableStateOf(emptySet<Long>()) }
    var menuFor by remember { mutableStateOf<Long?>(null) }
    val markedProducts = list?.days.orEmpty().flatMap { it.products }.filter { it.id in marked }
    BackHandler(enabled = marked.isNotEmpty()) { marked = emptySet() }

    val categoryOptions = listOf(CategoryFilter(null, "Wszystkie kategorie"), CategoryFilter(0L, "Bez kategorii")) +
        categories.orEmpty().map { CategoryFilter(it.id, it.name) }

    Scaffold(
        topBar = {
            if (marked.isEmpty()) {
                MainTopBar(app, "Produkty") {
                    IconButton(onClick = {
                        searching = !searching
                        if (!searching) app.search = ""
                    }) { Icon(if (searching) Icons.Filled.Clear else Icons.Filled.Search, contentDescription = "Szukaj") }
                }
            } else {
                TopAppBar(
                    title = { Text("Zaznaczone: ${marked.size}") },
                    navigationIcon = {
                        IconButton(onClick = { marked = emptySet() }) { Icon(Icons.Filled.Close, contentDescription = "Odznacz") }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                )
            }
        },
        bottomBar = {
            if (markedProducts.isNotEmpty()) {
                val totals = mutableMapOf<String, Long>()
                markedProducts.forEach {
                    totals[it.currency] = (totals[it.currency] ?: 0L) + if (it.kind == INCOME) it.totalCents else -it.totalCents
                }
                Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
                    Text(
                        "Suma: " + totals.toSortedMap().entries.joinToString(", ") { (currency, cents) ->
                            (if (cents < 0) "−" else if (cents > 0) "+" else "") + Money.format(Math.abs(cents), currency)
                        },
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                    )
                }
            }
        },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (searching) {
                OutlinedTextField(
                    value = app.search,
                    onValueChange = { app.search = it },
                    placeholder = { Text("Nazwa produktu…") },
                    singleLine = true,
                    leadingIcon = { Icon(Icons.Filled.Search, null) },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                )
            }
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(selected = selected.isEmpty(), onClick = { app.walletFilter = emptySet() }, label = { Text("Wszystkie") })
                wallets.orEmpty().forEach { wallet ->
                    FilterChip(
                        selected = wallet.id in selected,
                        onClick = { app.walletFilter = if (wallet.id in selected) selected - wallet.id else selected + wallet.id },
                        label = { Text(wallet.name) },
                    )
                }
            }
            SelectField(
                label = "Kategoria",
                options = categoryOptions,
                selected = categoryOptions.firstOrNull { it.id == app.productCategory },
                text = { it.name },
                onSelect = { app.productCategory = it.id },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            )
            MonthSwitcher(month, { app.month = it })
            if (list != null && (list.income.isNotEmpty() || list.expense.isNotEmpty())) {
                val colors = LocalAmountColors.current
                Column(Modifier.padding(horizontal = 16.dp)) {
                    if (list.income.isNotEmpty()) Text("Przychody: " + Money.formatTotals(list.income, "+"), color = colors.income)
                    if (list.expense.isNotEmpty()) Text("Wydatki: " + Money.formatTotals(list.expense, "−"), color = colors.expense)
                }
            }
            HorizontalDivider(Modifier.padding(top = 8.dp))
            when {
                list == null -> Unit
                list.days.isEmpty() -> EmptyState(
                    if (app.search.isNotBlank() || app.productCategory != null) "Brak produktów spełniających wybrane filtry w tym miesiącu."
                    else "Brak produktów w tym miesiącu.",
                )
                else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
                    list.days.forEach { day ->
                        item(key = "day-${day.date}") {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .combinedClickable(
                                        onClick = {},
                                        onLongClick = { marked = marked + day.products.map { it.id } },
                                    )
                                    .background(MaterialTheme.colorScheme.surfaceContainer)
                                    .padding(horizontal = 16.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(formatDay(day.date), style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                                Column(horizontalAlignment = Alignment.End) {
                                    val colors = LocalAmountColors.current
                                    if (day.income.isNotEmpty()) {
                                        Text(Money.formatTotals(day.income, "+"), color = colors.income, style = MaterialTheme.typography.labelMedium)
                                    }
                                    if (day.expense.isNotEmpty()) {
                                        Text(Money.formatTotals(day.expense, "−"), color = colors.expense, style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                            }
                        }
                        items(day.products, key = { "p-${it.id}" }) { product ->
                            Box {
                                ProductItem(
                                    product,
                                    showWallet = shownIds.size > 1,
                                    modifier = Modifier
                                        .combinedClickable(
                                            onClick = {
                                                if (marked.isNotEmpty()) {
                                                    marked = if (product.id in marked) marked - product.id else marked + product.id
                                                } else {
                                                    menuFor = product.id
                                                }
                                            },
                                            onLongClick = {
                                                marked = if (product.id in marked) marked - product.id else marked + product.id
                                            },
                                        )
                                        .background(
                                            if (product.id in marked) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                                        ),
                                )
                                DropdownMenu(expanded = menuFor == product.id, onDismissRequest = { menuFor = null }) {
                                    DropdownMenuItem(text = { Text("Historia ceny") }, onClick = {
                                        menuFor = null
                                        app.open(Screen.PriceHistory(product.name))
                                    })
                                    DropdownMenuItem(text = { Text("Otwórz transakcję") }, onClick = {
                                        menuFor = null
                                        app.open(Screen.Transaction(id = product.transactionId))
                                    })
                                    DropdownMenuItem(text = { Text("Duplikuj transakcję") }, onClick = {
                                        menuFor = null
                                        app.open(Screen.Transaction(copyOf = product.transactionId))
                                    })
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProductItem(product: ProductEntry, showWallet: Boolean, modifier: Modifier) {
    val details = buildList {
        add(product.description)
        if (showWallet) add(product.walletName)
        add(product.categoryName ?: "Bez kategorii")
        add("${Money.formatQuantity(product.quantityE5)} × ${Money.format(Money.toCents(product.unitPriceE5))}")
        if (product.walletType == WALLET_VAT) {
            add(if (product.vatRate == null) "VAT zw." else "VAT ${product.vatRate}%")
        }
    }
    ListItem(
        headlineContent = { Text(product.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = { Text(details.joinToString(" · "), maxLines = 2, overflow = TextOverflow.Ellipsis) },
        trailingContent = { AmountText(product.totalCents, product.currency, product.kind) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = modifier,
    )
}

// ------------------------------------------------------------------ historia ceny

@Composable
fun PriceHistoryScreen(app: AppState, screen: Screen.PriceHistory) {
    val history = rememberLoaded(app, screen.name) { app.repo.priceHistory(screen.name) }
    Scaffold(topBar = { BackTopBar(app, screen.name) }) { padding ->
        when {
            history == null -> Unit
            history.isEmpty() -> EmptyState("Tego produktu nie ma w żadnym wydatku.", Modifier.padding(padding))
            else -> LazyColumn(
                Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                history.forEach { currencyHistory ->
                    item(key = "summary-${currencyHistory.currency}") { PriceSummary(currencyHistory) }
                    item(key = "shops-${currencyHistory.currency}") { ShopsCard(currencyHistory) }
                    item(key = "title-${currencyHistory.currency}") {
                        Text("Zakupy (${currencyHistory.currency})", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                    }
                    items(currencyHistory.purchases.reversed()) { purchase ->
                        ListItem(
                            headlineContent = { Text(price(purchase.unitPriceE5, currencyHistory.currency)) },
                            supportingContent = {
                                Text("${formatDate(purchase.date)} · ${purchase.shop} · ${Money.formatQuantity(purchase.quantityE5)} szt.")
                            },
                            modifier = Modifier.combinedClickable(
                                onClick = { app.open(Screen.Transaction(id = purchase.transactionId)) },
                            ),
                        )
                    }
                }
            }
        }
    }
}

private fun price(valueE5: Long, currency: String) = Money.format(Money.toCents(valueE5), currency)

@Composable
private fun PriceSummary(history: PriceHistory) {
    val colors = LocalAmountColors.current
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Ostatnio ${price(history.last.unitPriceE5, history.currency)}", style = MaterialTheme.typography.headlineSmall)
            Text("${formatDate(history.last.date)}, ${history.last.shop}", style = MaterialTheme.typography.bodySmall)
            Text("Średnio: ${price(history.averageE5, history.currency)} · zakupów: ${history.purchases.size}")
            Text("Najtaniej: ${price(history.cheapest.unitPriceE5, history.currency)} (${history.cheapest.shop}, ${formatDate(history.cheapest.date)})")
            Text("Najdrożej: ${price(history.dearest.unitPriceE5, history.currency)} (${history.dearest.shop}, ${formatDate(history.dearest.date)})")
            history.changePercent?.let { change ->
                Text(
                    "Zmiana od pierwszego zakupu: ${if (change > 0) "+" else ""}${"%.1f".format(POLISH, change)}%",
                    color = when {
                        change > 0 -> colors.expense
                        change < 0 -> colors.income
                        else -> MaterialTheme.colorScheme.onSurface
                    },
                )
            }
        }
    }
}

@Composable
private fun ShopsCard(history: PriceHistory) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Sklepy, od najtańszego średnio", style = MaterialTheme.typography.titleSmall)
            history.shops.forEach { shop ->
                Column {
                    Text(shop.shop, style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "średnio ${price(shop.averageE5, history.currency)} · najtaniej ${price(shop.minE5, history.currency)}" +
                            " · ostatnio ${price(shop.lastE5, history.currency)} (${formatDate(shop.lastOn)}) · zakupów: ${shop.count}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
