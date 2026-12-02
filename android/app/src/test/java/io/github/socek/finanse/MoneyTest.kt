package io.github.socek.finanse

import io.github.socek.finanse.data.BORROWED
import io.github.socek.finanse.data.EXPENSE
import io.github.socek.finanse.data.INCOME
import io.github.socek.finanse.data.LENT
import io.github.socek.finanse.data.Loans
import io.github.socek.finanse.data.Money
import io.github.socek.finanse.data.PricePurchase
import io.github.socek.finanse.data.PRINCIPAL
import io.github.socek.finanse.data.REPAYMENT
import io.github.socek.finanse.data.Repository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** Wartości oczekiwane policzone funkcjami z finanse/money.py. */
class MoneyTest {
    @Test
    fun parsesLikeDesktop() {
        assertEquals(123450L, Money.parseMoney("1 234,5"))
        assertEquals(-1200L, Money.parseMoney("-12"))
        assertThrows(NumberFormatException::class.java) { Money.parseMoney("0,005") }
        assertThrows(NumberFormatException::class.java) { Money.parseMoney("12,345678") }
        assertThrows(NumberFormatException::class.java) { Money.parseMoney("999999999999999") }
        assertEquals(249999L, Money.parsePrecise("2,49999"))
        assertEquals(50000L, Money.parseQuantity("0,5"))
        assertThrows(NumberFormatException::class.java) { Money.parseQuantity("0") }
    }

    @Test
    fun roundsLikeDesktop() {
        assertEquals(125000L, Money.lineTotal(50000, 249999))
        assertEquals(125L, Money.toCents(124999))
        assertEquals(125L, Money.toCents(125000))
        assertEquals(2300L, Money.vatFromGross(12300, 23))
        assertEquals(741L, Money.vatFromGross(10000, 8))
        assertEquals(1L, Money.netFromGross(1, 23))
        assertEquals(0L, Money.vatFromGross(10000, null))
    }

    @Test
    fun formatsLikeDesktop() {
        assertEquals("1 234 567,89 PLN", Money.format(123456789, "PLN"))
        assertEquals("-0,05", Money.format(-5))
        assertEquals("2,50", Money.formatPreciseInput(250000))
        assertEquals("2,49999", Money.formatPreciseInput(249999))
        assertEquals("1,5", Money.formatQuantityInput(150000))
        assertEquals("1", Money.formatQuantityInput(100000))
        assertEquals("0,33", Money.formatQuantity(33333))
        assertEquals("-12,00", Money.formatInput(-1200))
    }

    @Test
    fun advancesDueDates() {
        assertEquals("2026-02-28", Repository.advanceDue("2026-01-31", "month", 1, 31))
        assertEquals("2026-03-31", Repository.advanceDue("2026-02-28", "month", 1, 31))
        assertEquals("2027-01-15", Repository.advanceDue("2026-01-15", "year", 1, 15))
        assertEquals("2026-01-29", Repository.advanceDue("2026-01-15", "week", 2, null))
    }

    @Test
    fun sortsPolishLetters() {
        val names = listOf("łódź", "Lato", "zebra", "Żaba", "ćma", "Car")
        assertEquals(listOf("Car", "ćma", "Lato", "łódź", "zebra", "Żaba"), names.sortedBy { Repository.polishSortKey(it) })
    }

    @Test
    fun loanRolesFollowDirection() {
        assertEquals(PRINCIPAL, Loans.roleOf(LENT, EXPENSE))
        assertEquals(REPAYMENT, Loans.roleOf(LENT, INCOME))
        assertEquals(PRINCIPAL, Loans.roleOf(BORROWED, INCOME))
        assertEquals(REPAYMENT, Loans.roleOf(BORROWED, EXPENSE))
        assertEquals(EXPENSE, Loans.kindOf(BORROWED, REPAYMENT))
        assertEquals("Pożyczka od Jan", Loans.defaultDescription(BORROWED, "Jan", PRINCIPAL))
    }

    @Test
    fun averagesPricesLikeDesktop() {
        fun purchase(quantity: Long, total: Long) = PricePurchase(1, "2026-12-01", "Sklep", "Konto", quantity, 0, total)
        assertEquals(216667L, Repository.averageE5(listOf(purchase(100000, 250000), purchase(200000, 400000))))
        assertEquals(0L, Repository.averageE5(emptyList()))
        assertEquals("masło extra", Repository.normalizeName("  Masło   EXTRA "))
    }
}
