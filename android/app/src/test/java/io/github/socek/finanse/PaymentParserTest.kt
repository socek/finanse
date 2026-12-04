package io.github.socek.finanse

import io.github.socek.finanse.notifications.ParsedPayment
import io.github.socek.finanse.notifications.PaymentParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Treści podobne do powiadomień banków; prawdziwe formaty mogą się różnić. */
class PaymentParserTest {
    private fun parse(title: String?, text: String?) = PaymentParser.parse(title, text)

    @Test
    fun polishCardPayment() {
        assertEquals(
            ParsedPayment(1250, "PLN", "expense", "Biedronka"),
            parse("Płatność kartą", "Zapłacono 12,50 zł w Biedronka. Saldo: 1 234,00 zł"),
        )
    }

    @Test
    fun currencyBeforeAmountInEnglish() {
        assertEquals(ParsedPayment(420, "EUR", "expense", "Starbucks"), parse(null, "You paid €4.20 at Starbucks"))
        assertEquals(ParsedPayment(123456, "USD", "expense", "Amazon"), parse("Revolut", "Paid $1,234.56 to Amazon"))
    }

    @Test
    fun incomeFromSomebody() {
        assertEquals(
            ParsedPayment(5000, "PLN", "income", "Jan Kowalski"),
            parse("Wpływ na konto", "Otrzymano przelew 50,00 PLN od Jan Kowalski"),
        )
        assertEquals("income", parse(null, "+100,00 PLN, uznanie rachunku")?.kind)
    }

    @Test
    fun amountWithThousandsAndCardNumber() {
        assertEquals(123400L, parse(null, "Transakcja kartą *1234: 1 234,00 PLN, ALLEGRO.PL")?.cents)
        assertEquals("Allegro.pl", parse(null, "BLIK: 59,99 zł w Allegro.pl")?.merchant)
    }

    @Test
    fun skipsWithoutAmountAndConfirmations() {
        assertNull(parse("IKO", "Masz nową wiadomość"))
        assertNull(parse("Potwierdź płatność", "Potwierdź płatność 20,00 zł w aplikacji"))
        assertNull(parse(null, "Transakcja odrzucona: 20,00 zł w Lidl"))
        assertNull(parse(null, "Saldo: 120,00 zł"))
    }

    @Test
    fun parsesNumbers() {
        assertEquals(123456L, PaymentParser.parseNumber("1 234,56"))
        assertEquals(123456L, PaymentParser.parseNumber("1,234.56"))
        assertEquals(123400L, PaymentParser.parseNumber("1.234"))
        assertEquals(1250L, PaymentParser.parseNumber("12.5"))
        assertEquals("zabka sklep", PaymentParser.normalize("  ŻABKA   Sklep "))
    }
}
