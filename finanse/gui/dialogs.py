"""Formularze: portfel, transakcja i przelew."""

from PySide6.QtCore import QDate, QStringListModel, Qt
from PySide6.QtWidgets import (
    QAbstractItemView,
    QComboBox,
    QCompleter,
    QDialog,
    QDialogButtonBox,
    QFormLayout,
    QHBoxLayout,
    QHeaderView,
    QLabel,
    QLineEdit,
    QPushButton,
    QSpinBox,
    QTableWidget,
    QTableWidgetItem,
    QToolButton,
    QVBoxLayout,
)

from ..budgets import budget_currencies, list_budgets
from ..categories import MAX_NAME_LENGTH as MAX_CATEGORY_NAME_LENGTH
from ..categories import list_categories, update_category
from ..errors import ValidationError
from ..loans import (
    REPAYMENT,
    list_loans,
    loan_of_transaction,
    role_of,
    set_transaction_loan,
    validate_person,
)
from ..money import (
    format_money,
    format_money_input,
    format_precise_input,
    gross_from_net,
    line_total,
    net_from_gross,
    parse_precise,
    parse_quantity,
    to_cents,
    unit_price,
)
from ..recurring import (
    MAX_PERIOD_COUNT,
    PERIOD_UNITS,
    create_recurring,
    get_recurring,
    pay_recurring,
    payment_draft,
    unit_name,
    update_recurring,
)
from ..suggestions import last_purchase, product_names
from ..transactions import (
    EMPTY_ROW,
    VAT_RATES,
    create_transaction,
    get_transaction,
    update_transaction,
)
from ..transfers import create_transfer, get_transfer, update_transfer
from ..wallets import PLAIN, VAT, create_wallet, get_wallet, list_wallets, update_wallet
from . import common, shortcuts
from .category_combo import CategoryCombo
from .tags_edit import TagsEdit


def _buttons(dialog, accept_text="Zapisz", shortcut=None):
    box = QDialogButtonBox()
    accept = box.addButton(accept_text, QDialogButtonBox.ButtonRole.AcceptRole)
    if shortcut:
        shortcuts.show_on(accept, shortcut)
    box.addButton("Anuluj", QDialogButtonBox.ButtonRole.RejectRole)
    box.accepted.connect(dialog.accept)
    box.rejected.connect(dialog.reject)
    return box


class _SavingDialog(QDialog):
    """Okno, które zamyka się dopiero po udanym zapisie."""

    def save(self):
        raise NotImplementedError

    def accept(self):
        try:
            self.save()
        except ValidationError as error:
            common.show_errors(self, error.errors)
            return
        super().accept()


class WalletDialog(_SavingDialog):
    def __init__(self, db, wallet=None, parent=None):
        super().__init__(parent)
        self.db = db
        self.wallet = wallet
        self.wallet_id = wallet["id"] if wallet else None
        self.setWindowTitle("Edycja portfela" if wallet else "Nowy portfel")

        self.name = QLineEdit(wallet["name"] if wallet else "")
        self.name.setMaxLength(100)
        self.currency = QLineEdit(wallet["currency"] if wallet else "PLN")
        self.currency.setMaxLength(3)
        self.initial_balance = QLineEdit(
            format_money_input(wallet["initial_balance_cents"]) if wallet else "0,00"
        )

        self.wallet_type = QComboBox()
        self.wallet_type.addItem("Zwykły", PLAIN)
        self.wallet_type.addItem("Z VAT (netto, brutto i stawki)", VAT)
        self.wallet_type.setCurrentIndex(
            max(self.wallet_type.findData(wallet["wallet_type"] if wallet else PLAIN), 0)
        )

        form = QFormLayout(self)
        form.addRow("Nazwa", self.name)
        form.addRow("Waluta", self.currency)
        form.addRow("Saldo początkowe", self.initial_balance)
        form.addRow("Typ", self.wallet_type)
        form.addRow(_buttons(self))
        self.setMinimumWidth(380)

    def save(self):
        values = (
            self.name.text(),
            self.currency.text(),
            self.initial_balance.text(),
            self.wallet_type.currentData(),
        )
        if self.wallet_id is None:
            self.wallet_id = create_wallet(self.db, *values)
        else:
            update_wallet(self.db, self.wallet_id, *values)


VAT_DIALOG_WIDTH = 1060  # kolumny netto i VAT nie mogą zabrać miejsca na nazwę
MINUS_SIGNS = "-−–—"  # zwykły minus oraz znaki, które wklejają się np. z wyciągów


def _remove_minus(field):
    """Ilość, cena i wartość są dodatnie, a rodzaj transakcji wybiera się osobno."""
    text = field.text()
    if not any(sign in text for sign in MINUS_SIGNS):
        return
    cursor = field.cursorPosition()
    before_cursor = text[:cursor]
    for sign in MINUS_SIGNS:
        text = text.replace(sign, "")
        before_cursor = before_cursor.replace(sign, "")
    field.setText(text)
    field.setCursorPosition(len(before_cursor))


class _ProductRowsMixin:
    """Tabela produktów z sumą, wspólna dla transakcji i transakcji cyklicznych."""

    NAME, CATEGORY, QUANTITY, VAT_RATE, NET_PRICE, PRICE, NET_VALUE, VALUE, REMOVE = range(9)

    def _product_section(self, rows, categories):
        self.categories = categories
        # Jedna lista nazw dla wszystkich wierszy; czytana raz przy otwarciu okna.
        self.product_names = QStringListModel(product_names(self.db), self)
        self.total = QLabel()
        self.table = QTableWidget(0, 9)
        self.table.setSelectionMode(QAbstractItemView.SelectionMode.NoSelection)
        self.table.verticalHeader().hide()
        header = self.table.horizontalHeader()
        header.setSectionResizeMode(self.NAME, QHeaderView.ResizeMode.Stretch)
        for column, width in (
            (self.CATEGORY, 150),
            (self.QUANTITY, 80),
            (self.VAT_RATE, 70),
            (self.NET_PRICE, 90),
            (self.PRICE, 90),
            (self.NET_VALUE, 90),
            (self.VALUE, 90),
            (self.REMOVE, 60),
        ):
            header.setSectionResizeMode(column, QHeaderView.ResizeMode.Fixed)
            self.table.setColumnWidth(column, width)
        self._net_fields = {}
        self._editing_net = None
        for row in rows or [EMPTY_ROW]:
            self._add_row(row)
        self._update_vat_columns()

        add = QPushButton("Dodaj produkt")
        shortcuts.show_on(add, "add_product")
        add.setAutoDefault(False)
        add.clicked.connect(self._next_product)
        bottom = QHBoxLayout()
        bottom.addWidget(add)
        bottom.addStretch()
        bottom.addWidget(self.total)
        return bottom

    def keyPressEvent(self, event):
        """Klawisze z ustawień: kolejny produkt i zapis całości."""
        if shortcuts.matches(event, "save"):
            self.accept()
        elif shortcuts.matches(event, "add_product"):
            self._next_product()
        elif event.key() not in (Qt.Key.Key_Return, Qt.Key.Key_Enter):
            super().keyPressEvent(event)
        # Enter bez przypisanego działania nie może zapisywać przez domyślny przycisk.

    def _next_product(self):
        """Dodaje wiersz, a jeśli ostatni jest jeszcze pusty, tylko do niego przechodzi."""
        last = self.table.rowCount() - 1
        fields = [
            self.table.cellWidget(last, column).text().strip()
            for column in (self.NAME, self.PRICE, self.VALUE)
        ]
        quantity = self.table.cellWidget(last, self.QUANTITY).text().strip()
        if any(fields) or quantity not in ("", "1"):
            self._add_row(EMPTY_ROW, focus=True)
        else:
            self.table.cellWidget(last, self.NAME).setFocus()

    def _has_vat(self):
        raise NotImplementedError

    def _update_vat_columns(self):
        """Kolumny VAT są widoczne tylko w portfelu z VAT."""
        has_vat = self._has_vat()
        for column in (self.VAT_RATE, self.NET_PRICE, self.NET_VALUE):
            self.table.setColumnHidden(column, not has_vat)
        if has_vat and self.width() < VAT_DIALOG_WIDTH:
            self.resize(VAT_DIALOG_WIDTH, self.height())
        self.table.setHorizontalHeaderLabels(
            [
                "Produkt", "Kategoria", "Ilość", "VAT", "Cena netto",
                "Cena brutto" if has_vat else "Cena", "Wartość netto",
                "Wartość brutto" if has_vat else "Wartość", "",
            ]
        )  # fmt: skip

    def _add_row(self, row, focus=False):
        index = self.table.rowCount()
        self.table.insertRow(index)
        name = QLineEdit(row["name"])
        name.setMaxLength(200)
        completer = QCompleter(self.product_names, name)
        completer.setCaseSensitivity(Qt.CaseSensitivity.CaseInsensitive)
        completer.setFilterMode(Qt.MatchFlag.MatchContains)
        completer.setMaxVisibleItems(10)
        name.setCompleter(completer)
        category = CategoryCombo()
        category.addItem("Bez kategorii", None)
        for item in self.categories:
            category.addItem(item["name"], item["id"])
        found = category.findData(row["category"])
        category.setCurrentIndex(max(found, 0))
        common.style_category_combo(category)
        quantity = QLineEdit(row["quantity"])
        price = QLineEdit(row["price"])
        value = QLineEdit()
        value.setAlignment(Qt.AlignmentFlag.AlignRight)
        computed = self._line_value(quantity.text(), price.text())
        stored = row.get("total", "")
        value.setText(stored or computed)
        value.setProperty("fixed", self._is_fixed_value(stored, computed, price.text()))
        vat_rate = QComboBox()
        for rate in VAT_RATES:
            vat_rate.addItem(f"{rate}%", rate)
        vat_rate.addItem("zw.", None)
        vat_rate.setCurrentIndex(max(vat_rate.findData(row.get("vat_rate", VAT_RATES[0])), 0))
        net_price = QLineEdit()
        net_price.setAlignment(Qt.AlignmentFlag.AlignRight)
        net_value = QLineEdit()
        net_value.setAlignment(Qt.AlignmentFlag.AlignRight)
        net_value.setProperty("net_basis", False)
        self._net_fields[value] = (vat_rate, net_price, net_value)
        remove = QToolButton()
        remove.setText("Usuń")
        remove.clicked.connect(lambda: self._remove_row(remove))

        for field in (quantity, price, value, net_price, net_value):
            field.textEdited.connect(lambda _text, edited=field: _remove_minus(edited))
        for field in (name, quantity, price, value, net_price, net_value):
            common.select_all_on_focus(field)
        name.textChanged.connect(self._update_totals)

        def suggest(*_):
            self._apply_suggestion(name, category, price, value, vat_rate)

        completer.activated.connect(suggest)
        name.editingFinished.connect(suggest)
        quantity.textChanged.connect(lambda: self._quantity_edited(quantity, price, value))
        price.textChanged.connect(lambda: self._price_edited(quantity, price, value))
        value.textChanged.connect(lambda: self._value_edited(quantity, price, value))
        net_price.textChanged.connect(lambda: self._net_price_edited(price, value))
        net_value.textChanged.connect(lambda: self._net_value_edited(value))
        vat_rate.currentIndexChanged.connect(lambda: self._rate_changed(price, value))
        self._sync_nets(price, value)

        self.table.setCellWidget(index, self.NAME, name)
        self.table.setCellWidget(index, self.CATEGORY, category)
        self.table.setCellWidget(index, self.QUANTITY, quantity)
        self.table.setCellWidget(index, self.VAT_RATE, vat_rate)
        self.table.setCellWidget(index, self.NET_PRICE, net_price)
        self.table.setCellWidget(index, self.PRICE, price)
        self.table.setCellWidget(index, self.NET_VALUE, net_value)
        self.table.setCellWidget(index, self.VALUE, value)
        self.table.setCellWidget(index, self.REMOVE, remove)
        if focus:
            name.setFocus()
            self._update_totals()

    def _apply_suggestion(self, name, category, price, value, vat_rate):
        """Uzupełnia puste pola wiersza wartościami z ostatniego zakupu tej nazwy.

        Wpisanej już kategorii, ceny ani wartości nigdy nie nadpisuje. Stawkę VAT ustawia
        tylko w wierszu bez ceny i wartości, bo inaczej zmieniłaby wyliczone netto.
        """
        if not name.text().strip():
            return
        found = last_purchase(self.db, name.text(), self._currency())
        if found is None:
            return
        if category.selected_category() is None and found["category_id"] is not None:
            index = category.findData(found["category_id"])
            if index >= 0:
                category.setCurrentIndex(index)
        if price.text().strip() or value.text().strip():
            return
        if self._has_vat() and found["has_vat_rate"]:
            vat_rate.setCurrentIndex(max(vat_rate.findData(found["vat_rate"]), 0))
        if found["unit_price_e5"] is not None:
            price.setText(format_precise_input(found["unit_price_e5"]))

    @staticmethod
    def _is_fixed_value(stored, computed, price):
        """Czy wartość nie wynika z ilości i ceny, np. 10,00 przy 3 sztukach."""
        if not stored or stored == computed:
            return False
        if not computed:
            return True
        # Dane sprzed 5 miejsc po przecinku mają cenę i wartość zaokrąglone do groszy, więc
        # 72,38 x 8,57 = 620,2966 zapisane jako 620,30 nadal wynika z ilości i ceny.
        stored_e5, computed_e5 = parse_precise(stored), parse_precise(computed)
        rounded_legacy = (
            parse_precise(price) % 1000 == 0
            and stored_e5 % 1000 == 0
            and to_cents(computed_e5) * 1000 == stored_e5
        )
        return not rounded_legacy

    @staticmethod
    def _line_value(quantity, price):
        """Wartość z ilości i ceny jako tekst; pusty, gdy któreś pole jest niepoprawne."""
        try:
            price_e5 = parse_precise(price)
            if price_e5 < 0:
                return ""
            return format_precise_input(line_total(parse_quantity(quantity), price_e5))
        except ValueError:
            return ""

    @staticmethod
    def _set_quietly(field, text):
        """Ustawia wyliczone pole bez uruchamiania jego własnej obsługi zmiany."""
        field.blockSignals(True)
        field.setText(text)
        field.blockSignals(False)

    def _sync_value(self, quantity, price, value):
        self._set_quietly(value, self._line_value(quantity.text(), price.text()))

    def _sync_price(self, quantity, price, value):
        """Niepoprawne pole zostawia cenę bez zmian; błąd zgłosi dopiero zapis."""
        try:
            total_e5 = parse_precise(value.text())
            if total_e5 >= 0:
                quantity_e5 = parse_quantity(quantity.text())
                self._set_quietly(price, format_precise_input(unit_price(total_e5, quantity_e5)))
        except ValueError:
            pass

    def _sync_nets(self, price, value):
        """Netto wynika z brutto; pole, które użytkownik właśnie wpisuje, zostaje nietknięte."""
        vat_rate, net_price, net_value = self._net_fields[value]
        rate = vat_rate.currentData()
        for gross, net in ((price, net_price), (value, net_value)):
            if net is self._editing_net:
                continue
            try:
                amount = parse_precise(gross.text())
            except ValueError:
                amount = -1
            self._set_quietly(
                net, format_precise_input(net_from_gross(amount, rate)) if amount >= 0 else ""
            )

    def _set_gross_from_net(self, net, gross, value):
        """Wpisane netto ustawia brutto, a dalej działa zwykłe przeliczanie."""
        try:
            amount = parse_precise(net.text())
        except ValueError:
            return
        if amount < 0:
            return
        rate = self._net_fields[value][0].currentData()
        self._editing_net = net
        try:
            gross.setText(format_precise_input(gross_from_net(amount, rate)))
        finally:
            self._editing_net = None

    def _net_price_edited(self, price, value):
        self._net_fields[value][2].setProperty("net_basis", True)
        self._set_gross_from_net(self._net_fields[value][1], price, value)

    def _net_value_edited(self, value):
        self._net_fields[value][2].setProperty("net_basis", True)
        self._set_gross_from_net(self._net_fields[value][2], value, value)

    def _rate_changed(self, price, value):
        """Po wpisaniu netto stawka zmienia brutto; w przeciwnym razie zmienia netto."""
        _vat_rate, net_price, net_value = self._net_fields[value]
        if not net_value.property("net_basis"):
            self._sync_nets(price, value)
        elif value.property("fixed"):
            self._set_gross_from_net(net_value, value, value)
        else:
            self._set_gross_from_net(net_price, price, value)
        self._update_totals()

    def _quantity_edited(self, quantity, price, value):
        """Ilość przelicza to pole, które użytkownik zmienił jako ostatnie."""
        if value.property("fixed"):
            self._sync_price(quantity, price, value)
        else:
            self._sync_value(quantity, price, value)
        self._sync_nets(price, value)
        self._update_totals()

    def _keep_net_basis_only_while_editing_net(self, value):
        if self._editing_net is None:
            self._net_fields[value][2].setProperty("net_basis", False)

    def _price_edited(self, quantity, price, value):
        self._keep_net_basis_only_while_editing_net(value)
        value.setProperty("fixed", False)
        self._sync_value(quantity, price, value)
        self._sync_nets(price, value)
        self._update_totals()

    def _value_edited(self, quantity, price, value):
        # Puste pole w trakcie pisania niczego nie nadpisuje.
        self._keep_net_basis_only_while_editing_net(value)
        value.setProperty("fixed", bool(value.text().strip()))
        if value.property("fixed"):
            self._sync_price(quantity, price, value)
        self._sync_nets(price, value)
        self._update_totals()

    def _remove_row(self, button):
        if self.table.rowCount() == 1:
            self.table.cellWidget(0, self.NAME).clear()
            self.table.cellWidget(0, self.CATEGORY).setCurrentIndex(0)
            self.table.cellWidget(0, self.VALUE).clear()
            self.table.cellWidget(0, self.QUANTITY).setText("1")
            self.table.cellWidget(0, self.PRICE).clear()
            self.table.cellWidget(0, self.VAT_RATE).setCurrentIndex(0)
        else:
            for index in range(self.table.rowCount()):
                if self.table.cellWidget(index, self.REMOVE) is button:
                    self.table.removeRow(index)
                    break
        self._update_totals()

    def _row_total(self, index):
        """Wartość do sumy; niepoprawne pole zgłosi dopiero zapis."""
        text = self.table.cellWidget(index, self.VALUE).text().strip()
        if not text:
            text = self._line_value(
                self.table.cellWidget(index, self.QUANTITY).text(),
                self.table.cellWidget(index, self.PRICE).text(),
            )
        try:
            return to_cents(max(parse_precise(text), 0))
        except ValueError:
            return 0

    def _update_totals(self):
        total = sum(self._row_total(index) for index in range(self.table.rowCount()))
        self.total.setText(f"Suma: {format_money(total, self._currency())}")

    def rows(self):
        rows = []
        for index in range(self.table.rowCount()):
            value = self.table.cellWidget(index, self.VALUE)
            rows.append(
                {
                    "name": self.table.cellWidget(index, self.NAME).text(),
                    "category": self.table.cellWidget(index, self.CATEGORY).selected_category(),
                    "quantity": self.table.cellWidget(index, self.QUANTITY).text(),
                    "price": self.table.cellWidget(index, self.PRICE).text(),
                    "total": value.text() if value.property("fixed") else "",
                    "vat_rate": (
                        self.table.cellWidget(index, self.VAT_RATE).currentData()
                        if self._has_vat()
                        else None
                    ),
                }
            )
        return rows


def _kind_combo(selected):
    combo = QComboBox()
    combo.addItem("Wydatek", "expense")
    combo.addItem("Przychód", "income")
    combo.setCurrentIndex(combo.findData(selected))
    return combo


DESCRIPTION_HINT = "np. Zakupy spożywcze"
NO_LOAN = "Nie dotyczy pożyczki"
NEW_LOAN = "Nowa pożyczka…"
NEW_LOAN_DATA = -1  # dane pozycji „Nowa pożyczka…”; identyfikatory pożyczek są dodatnie


class TransactionDialog(_ProductRowsMixin, _SavingDialog):
    ACCEPT_TEXT = "Zapisz"
    # Data ostatnio dodanej transakcji; żyje tylko do zamknięcia aplikacji, żeby wygodnie
    # dopisywać kilka transakcji z przeszłości.
    remembered_date = None

    def __init__(
        self, db, wallet, transaction_id=None, parent=None, initial=None, copy_from=None
    ):
        """`copy_from` otwiera nową transakcję wypełnioną kopią istniejącej."""
        super().__init__(parent)
        self.db = db
        self.wallet = wallet
        self.transaction_id = transaction_id
        if transaction_id:
            title = "Edycja transakcji"
        elif copy_from:
            title = "Kopia transakcji"
        else:
            title = "Nowa transakcja"
        self.setWindowTitle(title)

        if copy_from:
            data = get_transaction(db, copy_from)
            # Kopia zaczyna w portfelu oryginału; można go zmienić przed zapisem.
            self.wallet = wallet = get_wallet(db, data["wallet_id"])
        else:
            data = initial or (
                get_transaction(db, transaction_id)
                if transaction_id
                else {"kind": "expense", "occurred_on": None, "description": "", "rows": []}
            )

        self.kind = _kind_combo(data["kind"])
        is_new = transaction_id is None and initial is None
        self.occurred_on = common.date_edit(
            TransactionDialog.remembered_date if is_new else data["occurred_on"]
        )
        self.today_button = QPushButton("Dzisiaj")
        shortcuts.show_on(self.today_button, "today")
        self.today_button.setAutoDefault(False)
        self.today_button.clicked.connect(self.set_today)
        self.today_shortcut = shortcuts.bind("today", self, self.set_today)
        date_row = QHBoxLayout()
        date_row.addWidget(self.occurred_on, 1)
        date_row.addWidget(self.today_button)
        self.description = QLineEdit(data["description"])
        self.description.setMaxLength(200)
        self.description.setPlaceholderText(DESCRIPTION_HINT)
        self.tags = TagsEdit(db, data.get("tags", ()))

        top = QFormLayout()
        # Portfel wybiera się tylko przy nowej transakcji; płatność ma go z szablonu.
        self.wallet_combo = None
        if is_new:
            self.wallet_combo = QComboBox()
            self.currencies = {}
            self.vat_wallets = set()
            for item in list_wallets(db):
                self.wallet_combo.addItem(item["name"], item["id"])
                self.currencies[item["id"]] = item["currency"]
                if item["wallet_type"] == VAT:
                    self.vat_wallets.add(item["id"])
            if wallet is not None:
                self.wallet_combo.setCurrentIndex(
                    max(self.wallet_combo.findData(wallet["id"]), 0)
                )
            top.addRow("Portfel", self.wallet_combo)
        top.addRow("Rodzaj", self.kind)
        top.addRow("Data", date_row)
        top.addRow("Opis", self.description)
        top.addRow("Tagi", self.tags)
        self._add_loan_row(top, transaction_id)

        bottom = self._product_section(data["rows"], list_categories(db))

        layout = QVBoxLayout(self)
        layout.addLayout(top)
        layout.addWidget(self.table, 1)
        layout.addLayout(bottom)
        layout.addWidget(_buttons(self, self.ACCEPT_TEXT, "save"))
        self.resize(VAT_DIALOG_WIDTH if self._has_vat() else 760, 480)
        if self.wallet_combo is not None:
            self.wallet_combo.currentIndexChanged.connect(self._update_totals)
            self.wallet_combo.currentIndexChanged.connect(self._update_vat_columns)
            self.wallet_combo.currentIndexChanged.connect(self._fill_loans)
            self.table.cellWidget(0, self.NAME).setFocus()
        self._update_totals()

    def _add_loan_row(self, form, transaction_id):
        """Wybór pożyczki: transakcja staje się jej pozycją i nie liczy się do raportów."""
        current = loan_of_transaction(self.db, transaction_id) if transaction_id else None
        self._current_loan_id = current["id"] if current else None
        self.loan = QComboBox()
        self.loan.setToolTip(
            "Transakcja zostanie pozycją pożyczki: zwiększy ją albo spłaci, zależnie od rodzaju."
            " Nie liczy się wtedy do przychodów i wydatków w raportach."
        )
        self.loan_person = QLineEdit()
        self.loan_person.setMaxLength(200)
        self.loan_person.setPlaceholderText("Osoba lub instytucja nowej pożyczki")
        self.loan_hint = common.plain_label()
        self._fill_loans(selected=self._current_loan_id)
        self.loan.currentIndexChanged.connect(self._update_loan_fields)
        self.kind.currentIndexChanged.connect(self._update_loan_fields)
        row = QVBoxLayout()
        row.setSpacing(2)
        row.addWidget(self.loan)
        row.addWidget(self.loan_person)
        row.addWidget(self.loan_hint)
        form.addRow("Pożyczka", row)
        self._update_loan_fields()

    def _fill_loans(self, *_, selected=None):
        """Pożyczki w walucie portfela; wybór zostaje, jeśli nadal pasuje."""
        if selected is None:
            selected = self.loan.currentData()
        currency = self._currency()
        self.loan.blockSignals(True)
        self.loan.clear()
        self.loan.addItem(NO_LOAN, None)
        for loan in list_loans(self.db):
            if loan["currency"] == currency:
                direction = "dla" if loan["direction"] == "lent" else "od"
                left = format_money(loan["outstanding_cents"], currency)
                self.loan.addItem(
                    f"{loan['person']} ({direction}, {loan['opened_on']}) · pozostało {left}",
                    loan["id"],
                )
        self.loan.addItem(NEW_LOAN, NEW_LOAN_DATA)
        self.loan.setCurrentIndex(max(self.loan.findData(selected), 0))
        self.loan.blockSignals(False)
        self._update_loan_fields()

    def _update_loan_fields(self, *_):
        choice = self.loan.currentData()
        self.loan_person.setVisible(choice == NEW_LOAN_DATA)
        kind = self.kind.currentData()
        if choice == NEW_LOAN_DATA:
            text = "Pożyczka udzielona" if kind == "expense" else "Pożyczka zaciągnięta"
            text += ": ta transakcja jest jej pierwszym pożyczeniem."
        elif choice is not None:
            loan = next((x for x in list_loans(self.db) if x["id"] == choice), None)
            repayment = loan is not None and role_of(loan["direction"], kind) == REPAYMENT
            text = "Ta transakcja " + ("spłaca" if repayment else "zwiększa") + " pożyczkę."
        else:
            text = ""
        self.loan_hint.setText(text)
        self.loan_hint.setVisible(bool(text))

    def _save_loan(self):
        """Pożyczka transakcji po zapisie; nic nie robi, gdy wybór się nie zmienił."""
        choice = self.loan.currentData()
        if choice == NEW_LOAN_DATA:
            set_transaction_loan(self.db, self.transaction_id, new_person=self.loan_person.text())
        elif choice != self._current_loan_id:
            set_transaction_loan(self.db, self.transaction_id, choice)
        self._current_loan_id = choice if choice != NEW_LOAN_DATA else None

    def set_today(self):
        self.occurred_on.setDate(QDate.currentDate())

    def _has_vat(self):
        if self.wallet_combo is not None:
            return self.wallet_combo.currentData() in self.vat_wallets
        return self.wallet["wallet_type"] == VAT

    def selected_wallet_id(self):
        if self.wallet_combo is not None:
            return self.wallet_combo.currentData()
        return self.wallet["id"]

    def _currency(self):
        if self.wallet_combo is not None:
            return self.currencies.get(self.wallet_combo.currentData(), "")
        return self.wallet["currency"]

    def suggested_description(self):
        """Nazwa jedynego produktu nowej transakcji; pusty tekst, gdy jej nie ma."""
        if self.wallet_combo is None:
            return ""
        filled = [
            row
            for row in self.rows()
            if row["name"].strip()
            or row["price"].strip()
            or row["total"].strip()
            or row["quantity"].strip() not in ("", "1")
        ]
        return filled[0]["name"].strip() if len(filled) == 1 else ""

    def _update_totals(self):
        super()._update_totals()
        self.description.setPlaceholderText(
            self.suggested_description() or DESCRIPTION_HINT
        )

    def values(self):
        return (
            self.kind.currentData(),
            common.iso_date(self.occurred_on),
            self.description.text().strip() or self.suggested_description(),
            self.rows(),
            self.tags.text(),
        )

    def save(self):
        if self.loan.currentData() == NEW_LOAN_DATA:
            validate_person(self.loan_person.text())  # przed zapisem transakcji
        if self.transaction_id is None:
            self.transaction_id = create_transaction(
                self.db, self.selected_wallet_id(), *self.values()
            )
            TransactionDialog.remembered_date = common.iso_date(self.occurred_on)
        else:
            update_transaction(self.db, self.transaction_id, *self.values())
        self._save_loan()


class PaymentDialog(TransactionDialog):
    """Zwykła transakcja wypełniona z szablonu; zapis zmniejsza też licznik."""

    ACCEPT_TEXT = "Zapłać"

    def __init__(self, db, wallet, recurring_id, parent=None):
        self.recurring_id = recurring_id
        super().__init__(db, wallet, parent=parent, initial=payment_draft(db, recurring_id))
        self.setWindowTitle(f"Płatność: {self.description.text()}")

    def save(self):
        self.transaction_id = pay_recurring(self.db, self.recurring_id, *self.values())
        self._save_loan()


class RecurringDialog(_ProductRowsMixin, _SavingDialog):
    def __init__(self, db, recurring_id=None, parent=None):
        super().__init__(parent)
        self.db = db
        self.recurring_id = recurring_id
        self.setWindowTitle(
            "Edycja transakcji cyklicznej" if recurring_id else "Nowa transakcja cykliczna"
        )
        data = (
            get_recurring(db, recurring_id)
            if recurring_id
            else {
                "wallet_id": None,
                "kind": "expense",
                "description": "",
                "remaining": None,
                "next_due_on": None,
                "period_unit": None,
                "period_count": None,
                "rows": [],
            }
        )
        categories = list_categories(db)

        self.wallet = QComboBox()
        self.currencies = {}
        self.vat_wallets = set()
        for wallet in list_wallets(db):
            self.wallet.addItem(wallet["name"], wallet["id"])
            self.currencies[wallet["id"]] = wallet["currency"]
            if wallet["wallet_type"] == VAT:
                self.vat_wallets.add(wallet["id"])
        self.wallet.setCurrentIndex(max(self.wallet.findData(data["wallet_id"]), 0))
        self.kind = _kind_combo(data["kind"])
        self.description = QLineEdit(data["description"])
        self.description.setMaxLength(200)
        self.description.setPlaceholderText("np. Czynsz")
        self.remaining = QLineEdit(
            "" if data["remaining"] is None else str(data["remaining"])
        )
        self.remaining.setPlaceholderText("puste: bez limitu")

        self.period_count = QSpinBox()
        self.period_count.setRange(1, MAX_PERIOD_COUNT)
        self.period_count.setPrefix("co ")
        self.period_count.setValue(data["period_count"] or 1)
        self.period_unit = QComboBox()
        self.period_unit.addItem("bez terminu", None)
        for unit in PERIOD_UNITS:
            self.period_unit.addItem("", unit)
        self.period_unit.setCurrentIndex(
            max(self.period_unit.findData(data["period_unit"]), 0)
        )
        self.next_due_on = common.date_edit(data["next_due_on"])
        schedule = QHBoxLayout()
        schedule.addWidget(self.period_count)
        schedule.addWidget(self.period_unit, 1)

        top = QFormLayout()
        top.addRow("Portfel", self.wallet)
        top.addRow("Rodzaj", self.kind)
        top.addRow("Opis", self.description)
        top.addRow("Licznik płatności", self.remaining)
        top.addRow("Powtarzanie", schedule)
        top.addRow("Następna płatność", self.next_due_on)
        self.period_count.valueChanged.connect(self._update_schedule)
        self.period_unit.currentIndexChanged.connect(self._update_schedule)
        self._update_schedule()

        bottom = self._product_section(data["rows"], categories)
        hint = QLabel(
            "Produkty są opcjonalne. Bez nich kwotę i kategorię podasz przy płatności."
        )

        layout = QVBoxLayout(self)
        layout.addLayout(top)
        layout.addWidget(hint)
        layout.addWidget(self.table, 1)
        layout.addLayout(bottom)
        layout.addWidget(_buttons(self, "Zapisz", "save"))
        self.resize(VAT_DIALOG_WIDTH if self._has_vat() else 760, 560)
        self.wallet.currentIndexChanged.connect(self._update_totals)
        self.wallet.currentIndexChanged.connect(self._update_vat_columns)
        self._update_totals()

    def _has_vat(self):
        return self.wallet.currentData() in self.vat_wallets

    def _currency(self):
        return self.currencies.get(self.wallet.currentData(), "")

    def _update_schedule(self):
        """Nazwy okresów odmieniają się przez liczbę, a bez terminu pola są wyłączone."""
        count = self.period_count.value()
        for index in range(1, self.period_unit.count()):
            self.period_unit.setItemText(
                index, unit_name(self.period_unit.itemData(index), count)
            )
        scheduled = self.period_unit.currentData() is not None
        self.period_count.setEnabled(scheduled)
        self.next_due_on.setEnabled(scheduled)

    def schedule(self):
        return {
            "unit": self.period_unit.currentData(),
            "count": self.period_count.value(),
            "next_due_on": common.iso_date(self.next_due_on),
        }

    def save(self):
        values = (
            self.wallet.currentData(),
            self.kind.currentData(),
            self.description.text(),
            self.remaining.text(),
            self.rows(),
            self.schedule(),
        )
        if self.recurring_id is None:
            self.recurring_id = create_recurring(self.db, *values)
        else:
            update_recurring(self.db, self.recurring_id, *values)


class CategoryDialog(_SavingDialog):
    """Nazwa kategorii i jej miesięczne limity, po jednym polu na walutę."""

    def __init__(self, db, category_id, category_name, focus_budget=False, parent=None):
        super().__init__(parent)
        self.db = db
        self.category_id = category_id
        self.setWindowTitle("Edycja kategorii")
        current = {
            budget["currency"]: budget["amount_cents"]
            for budget in list_budgets(db)
            if budget["category_id"] == category_id
        }
        self.name = QLineEdit(category_name)
        self.name.setMaxLength(MAX_CATEGORY_NAME_LENGTH)
        form = QFormLayout()
        form.addRow("Nazwa", self.name)
        self.amounts = {}
        for currency in budget_currencies(db):
            field = QLineEdit(
                format_money_input(current[currency]) if currency in current else ""
            )
            field.setPlaceholderText("puste: bez budżetu")
            field.textEdited.connect(lambda _text, f=field: _remove_minus(f))
            self.amounts[currency] = field
            form.addRow(f"Budżet miesięcznie w {currency}", field)
        if self.amounts:
            text = (
                "Budżet to limit wydatków w tej kategorii w każdym miesiącu. Raport porównuje"
                " go z wydatkami z wybranych w nim portfeli."
            )
        else:
            text = "Dodaj portfel, żeby ustawić budżet w jego walucie."
        hint = common.plain_label(text)
        hint.setWordWrap(True)
        layout = QVBoxLayout(self)
        layout.addLayout(form)
        layout.addWidget(hint)
        layout.addWidget(_buttons(self, "Zapisz", "save"))
        self.resize(420, self.sizeHint().height())
        first = next(iter(self.amounts.values()), None)
        (first if focus_budget and first else self.name).setFocus()
        if not (focus_budget and first):
            self.name.selectAll()

    def save(self):
        update_category(
            self.db,
            self.category_id,
            self.name.text(),
            {currency: field.text() for currency, field in self.amounts.items()},
        )


class TransferDialog(_SavingDialog):
    def __init__(self, db, from_wallet=None, transfer_id=None, parent=None):
        super().__init__(parent)
        self.db = db
        self.transfer_id = transfer_id
        self.wallets = list_wallets(db)
        self.setWindowTitle("Edycja przelewu" if transfer_id else "Nowy przelew")
        transfer = get_transfer(db, transfer_id) if transfer_id else None

        self.source = self._wallet_combo(
            transfer["from_wallet_id"] if transfer else from_wallet
        )
        self.target = self._wallet_combo(transfer["to_wallet_id"] if transfer else None)
        self.occurred_on = common.date_edit(transfer["occurred_on"] if transfer else None)
        self.description = QLineEdit(transfer["description"] if transfer else "")
        self.description.setMaxLength(200)
        self.amount_from = QLineEdit(
            format_money_input(transfer["amount_from_cents"]) if transfer else ""
        )
        self.amount_to = QLineEdit(
            format_money_input(transfer["amount_to_cents"]) if transfer else ""
        )

        form = QFormLayout(self)
        form.addRow("Z portfela", self.source)
        form.addRow("Do portfela", self.target)
        form.addRow("Data", self.occurred_on)
        form.addRow("Opis (opcjonalnie)", self.description)
        form.addRow("Kwota", self.amount_from)
        form.addRow("Kwota w walucie docelowej", self.amount_to)
        form.addRow(_buttons(self))
        self.setMinimumWidth(460)

        self.source.currentIndexChanged.connect(self._update_amount_to)
        self.target.currentIndexChanged.connect(self._update_amount_to)
        self._update_amount_to()

    def _wallet_combo(self, selected):
        combo = QComboBox()
        combo.addItem("Wybierz…", None)
        for wallet in self.wallets:
            balance = format_money(wallet["balance_cents"], wallet["currency"])
            combo.addItem(f"{wallet['name']} ({balance})", wallet["id"])
        combo.setCurrentIndex(max(combo.findData(selected), 0))
        return combo

    def _update_amount_to(self):
        """Druga kwota ma sens tylko przy różnych walutach."""
        currencies = {wallet["id"]: wallet["currency"] for wallet in self.wallets}
        source = currencies.get(self.source.currentData())
        target = currencies.get(self.target.currentData())
        self.amount_to.setEnabled(bool(source and target and source != target))

    def save(self):
        values = (
            self.source.currentData(),
            self.target.currentData(),
            common.iso_date(self.occurred_on),
            self.description.text(),
            self.amount_from.text(),
            self.amount_to.text(),
        )
        if self.transfer_id is None:
            self.transfer_id = create_transfer(self.db, *values)
        else:
            update_transfer(self.db, self.transfer_id, *values)
