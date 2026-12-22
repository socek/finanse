package io.github.socek.finanse.data

const val EXPENSE = "expense"
const val INCOME = "income"
const val WALLET_PLAIN = "plain"
const val WALLET_VAT = "vat"
val VAT_RATES = listOf(23, 8, 5, 0)

data class Wallet(
    val id: Long,
    val name: String,
    val currency: String,
    val initialCents: Long,
    val type: String,
    val balanceCents: Long,
) {
    val hasVat: Boolean get() = type == WALLET_VAT
}

data class Category(
    val id: Long,
    val name: String,
    val productCount: Long,
    val recurringCount: Long,
) {
    /** Dlaczego kategorii nie można usunąć; pusty tekst, gdy można. */
    val deletionBlockReason: String
        get() {
            val uses = buildList {
                if (productCount > 0) add("produkty: $productCount")
                if (recurringCount > 0) add("produkty transakcji cyklicznych: $recurringCount")
            }
            if (uses.isEmpty()) return ""
            return "Można usunąć tylko pustą kategorię, a ta jest używana (${uses.joinToString(", ")})."
        }
}

data class Product(
    val name: String,
    val categoryId: Long?,
    val categoryName: String?,
    val quantityE5: Long,
    val unitPriceE5: Long,
    val totalCents: Long,
)

sealed interface Entry {
    val id: Long
    val date: String
    val createdAt: String
    val description: String
}

data class TransactionEntry(
    override val id: Long,
    val walletId: Long,
    val walletName: String,
    val currency: String,
    val kind: String,
    override val date: String,
    override val description: String,
    override val createdAt: String,
    val totalCents: Long,
    val products: List<Product>,
    val tags: List<String>,
    val loanPerson: String? = null,
    val toComplete: Boolean = false,
) : Entry

data class TransferEntry(
    override val id: Long,
    val fromId: Long,
    val fromName: String,
    val fromCurrency: String,
    val toId: Long,
    val toName: String,
    val toCurrency: String,
    override val date: String,
    override val description: String,
    override val createdAt: String,
    val amountFromCents: Long,
    val amountToCents: Long,
) : Entry

data class Day(
    val date: String,
    val entries: List<Entry>,
    val income: Map<String, Long>,
    val expense: Map<String, Long>,
)

data class EntryList(
    val days: List<Day>,
    val income: Map<String, Long>,
    val expense: Map<String, Long>,
)

/** Wiersz produktu w formularzu, z polami w postaci tekstu, jak w aplikacji na komputer. */
data class ProductRow(
    val name: String = "",
    val categoryId: Long? = null,
    val quantity: String = "1",
    val price: String = "",
    val total: String = "",
    val vatRate: Int? = null,
) {
    val isEmpty: Boolean
        get() = name.isBlank() && price.isBlank() && total.isBlank() && quantity.trim() in setOf("", "1")
}

data class TransactionDraft(
    val walletId: Long?,
    val kind: String,
    val date: String,
    val description: String,
    val rows: List<ProductRow>,
    val tags: String,
    /** Transakcja „do wypełnienia”: do uzupełnienia później na komputerze. */
    val toComplete: Boolean = false,
)

data class ParsedProduct(
    val name: String,
    val categoryId: Long?,
    val quantityE5: Long,
    val unitPriceE5: Long,
    val totalE5: Long,
    val totalCents: Long,
    val vatRate: Int?,
    val vatCents: Long,
)

data class TransferDraft(
    val fromId: Long?,
    val toId: Long?,
    val date: String,
    val description: String,
    val amountFrom: String,
    val amountTo: String,
)

data class Recurring(
    val id: Long,
    val walletId: Long,
    val walletName: String,
    val currency: String,
    val kind: String,
    val description: String,
    val remaining: Long?,
    val lastPaidOn: String?,
    val nextDueOn: String?,
    val periodUnit: String?,
    val periodCount: Int?,
    val productCount: Long,
    val totalCents: Long?,
    val categories: String?,
    val suspended: Boolean,
) {
    val finished: Boolean get() = remaining == 0L

    /** Liczy się do sum: nie jest zakończona ani zawieszona i ma ustaloną kwotę. */
    val countsToTotals: Boolean get() = totalCents != null && productCount > 0 && !finished && !suspended
}

data class CategoryAmount(
    val categoryId: Long?,
    val name: String,
    val cents: Long,
    val budgetCents: Long?,
)

data class Report(
    val currency: String,
    val incomeCents: Long,
    val expenseCents: Long,
    val expenses: List<CategoryAmount>,
    val incomes: List<CategoryAmount>,
)

data class DatabaseInfo(
    val path: String,
    val sizeBytes: Long,
    val schemaVersion: Int,
    val wallets: Long,
    val transactions: Long,
)

/** Produkt na liście produktów, z transakcją, do której należy. */
data class ProductEntry(
    val id: Long,
    val transactionId: Long,
    val name: String,
    val categoryId: Long?,
    val categoryName: String?,
    val quantityE5: Long,
    val unitPriceE5: Long,
    val totalCents: Long,
    val vatRate: Int?,
    val vatCents: Long,
    val kind: String,
    val date: String,
    val description: String,
    val walletName: String,
    val currency: String,
    val walletType: String,
)

data class ProductDay(
    val date: String,
    val products: List<ProductEntry>,
    val income: Map<String, Long>,
    val expense: Map<String, Long>,
)

data class ProductList(
    val days: List<ProductDay>,
    val income: Map<String, Long>,
    val expense: Map<String, Long>,
)

data class PricePurchase(
    val transactionId: Long,
    val date: String,
    val shop: String,
    val walletName: String,
    val quantityE5: Long,
    val unitPriceE5: Long,
    val totalE5: Long,
)

data class ShopPrice(
    val shop: String,
    val count: Int,
    val minE5: Long,
    val averageE5: Long,
    val lastE5: Long,
    val lastOn: String,
)

/** Historia ceny produktu w jednej walucie, jak price_history.py na komputerze. */
data class PriceHistory(
    val currency: String,
    val purchases: List<PricePurchase>,
    val averageE5: Long,
    val changePercent: Double?,
    val shops: List<ShopPrice>,
) {
    val first: PricePurchase get() = purchases.first()
    val last: PricePurchase get() = purchases.last()
    val cheapest: PricePurchase get() = purchases.minBy { it.unitPriceE5 }
    val dearest: PricePurchase get() = purchases.maxBy { it.unitPriceE5 }
}
