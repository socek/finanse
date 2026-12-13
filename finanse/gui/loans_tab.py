"""Zakładka pożyczek: lista z pozostałą kwotą; historię pożyczki pokazuje jej okno."""

from PySide6.QtCore import Qt, Signal
from PySide6.QtWidgets import (
    QCheckBox,
    QHBoxLayout,
    QHeaderView,
    QLabel,
    QMenu,
    QPushButton,
    QTableWidget,
    QTableWidgetItem,
    QVBoxLayout,
    QWidget,
)

from ..loans import (
    BORROWED,
    DIRECTION_NAMES,
    LENT,
    PRINCIPAL,
    REPAYMENT,
    delete_loan,
    list_loans,
    loan_totals,
)
from ..money import format_money, format_totals
from . import common, shortcuts
from .loan_dialogs import LoanDialog, LoanItemDialog, make_table, outstanding_text

RIGHT = Qt.AlignmentFlag.AlignRight | Qt.AlignmentFlag.AlignVCenter
PERSON, DIRECTION, DESCRIPTION, OPENED, PRINCIPAL_AMOUNT, REPAID, OUTSTANDING, PAY = range(8)
SETTLED_HINT = "Spłacona: nie liczy się do sum pod listą."


class LoansTab(QWidget):
    selection_changed = Signal()

    def __init__(self, db, parent=None):
        super().__init__(parent)
        self.db = db
        self.loans = {}

        new_button = QPushButton("Nowa pożyczka")
        shortcuts.show_on(new_button, "new_loan")
        new_button.clicked.connect(lambda: self.create())
        self.hide_settled = QCheckBox("Ukryj spłacone")
        self.hide_settled.toggled.connect(lambda _: self.refresh())
        top = QHBoxLayout()
        top.addWidget(new_button)
        top.addStretch()
        top.addWidget(self.hide_settled)

        self.empty = QLabel("Nie masz jeszcze pożyczek.")
        self.table = make_table(
            ["Osoba", "Rodzaj", "Opis", "Data", "Pożyczono", "Spłacono", "Pozostało", ""],
            DESCRIPTION,
        )
        self.table.itemDoubleClicked.connect(lambda *_: self.edit())
        self.table.currentCellChanged.connect(lambda *_: self._current_changed())
        self.table.itemSelectionChanged.connect(self.selection_changed)
        self.table.itemSelectionChanged.connect(self._update_buttons)
        common.attach_row_menu(self.table, self._row_menu)
        self.delete_shortcut = shortcuts.bind(
            "delete_selected", self.table, self.delete, Qt.ShortcutContext.WidgetShortcut
        )

        self.summary = common.plain_label()
        self.summary.setToolTip(
            "Kwoty, które zostały do spłaty, osobno dla każdej waluty; bez spłaconych pożyczek."
        )
        self.repay_button = QPushButton("Spłać…")
        self.repay_button.setToolTip(
            shortcuts.tooltip("pay_selected", "Spłata całości lub części zaznaczonej pożyczki.")
        )
        self.repay_button.clicked.connect(lambda: self.repay())
        self.lend_more_button = QPushButton("Pożycz więcej…")
        self.lend_more_button.setToolTip(
            "Kolejna kwota pożyczona tej samej osobie, jako nowa pozycja pożyczki."
        )
        self.lend_more_button.clicked.connect(lambda: self.lend_more())
        self.edit_button = QPushButton("Historia i edycja…")
        shortcuts.show_on(self.edit_button, "edit_selected")
        self.edit_button.clicked.connect(self.edit)
        self.delete_button = QPushButton("Usuń")
        shortcuts.show_on(self.delete_button, "delete_selected")
        self.delete_button.clicked.connect(self.delete)
        actions = QHBoxLayout()
        actions.addWidget(self.summary)
        actions.addStretch()
        for button in (self.repay_button, self.lend_more_button, self.edit_button,
                       self.delete_button):  # fmt: skip
            actions.addWidget(button)

        top_part = QWidget()
        top_layout = QVBoxLayout(top_part)
        top_layout.setContentsMargins(0, 0, 0, 0)
        top_layout.addLayout(top)
        top_layout.addWidget(self.empty)
        top_layout.addWidget(self.table, 1)
        top_layout.addLayout(actions)

        layout = QVBoxLayout(self)
        layout.addWidget(top_part)
        self.refresh()

    # Odświeżanie

    def refresh(self):
        selected = self.selected_id()
        loans = list_loans(self.db)
        self.loans = {loan["id"]: loan for loan in loans}
        visible = [
            loan for loan in loans
            if not (self.hide_settled.isChecked() and loan["outstanding_cents"] <= 0)
        ]  # fmt: skip
        self.table.setRowCount(len(visible))
        for row, loan in enumerate(visible):
            self._fill_row(row, loan)
            if loan["id"] == selected:
                self.table.setCurrentCell(row, PERSON)
        if selected not in {loan["id"] for loan in visible}:
            self.table.setCurrentCell(-1, -1)
        self.empty.setVisible(not visible)
        self.empty.setText(
            "Wszystkie pożyczki są spłacone." if loans else "Nie masz jeszcze pożyczek."
        )
        self._update_summary(loans)
        self._current_changed()

    def _update_summary(self, loans):
        totals = loan_totals(loans)
        parts = []
        if totals[LENT]:
            parts.append(f"Do oddania tobie: {format_totals(totals[LENT])}")
        if totals[BORROWED]:
            parts.append(f"Do oddania przez ciebie: {format_totals(totals[BORROWED])}")
        self.summary.setText("   |   ".join(parts))
        self.summary.setVisible(bool(parts))

    def _fill_row(self, row, loan):
        currency = loan["currency"]
        outstanding = loan["outstanding_cents"]
        cells = {
            PERSON: loan["person"],
            DIRECTION: DIRECTION_NAMES[loan["direction"]],
            DESCRIPTION: loan["description"],
            OPENED: loan["opened_on"],
            PRINCIPAL_AMOUNT: format_money(loan["principal_cents"], currency),
            REPAID: format_money(loan["repaid_cents"], currency),
            OUTSTANDING: outstanding_text(outstanding, currency),
        }
        for column, text in cells.items():
            cell = QTableWidgetItem(text)
            if column in (PRINCIPAL_AMOUNT, REPAID, OUTSTANDING):
                cell.setTextAlignment(RIGHT)
            self.table.setItem(row, column, cell)
        first = self.table.item(row, PERSON)
        first.setData(Qt.ItemDataRole.UserRole, loan["id"])
        # Udzielona to pieniądze, które wrócą, a zaciągnięta to te, które trzeba oddać.
        lent = loan["direction"] == LENT
        if outstanding > 0:
            first.setData(common.SUM_ROLE, [(currency, outstanding if lent else -outstanding)])
            self.table.item(row, OUTSTANDING).setForeground(
                common.positive_color() if lent else common.negative_color()
            )
        else:
            for column in cells:
                self.table.item(row, column).setForeground(common.muted_text())
                self.table.item(row, column).setToolTip(SETTLED_HINT)
        pay = QPushButton("Spłać")
        pay.setToolTip(shortcuts.tooltip("pay_selected", "Dotyczy zaznaczonego wiersza."))
        pay.setEnabled(outstanding > 0)
        pay.clicked.connect(lambda: self.repay(loan["id"]))
        self.table.setCellWidget(row, PAY, pay)

    def _current_changed(self):
        self._update_buttons()

    # Zaznaczenie

    def selected_id(self):
        row = self.table.currentRow()
        if row < 0 or self.table.item(row, PERSON) is None:
            return None
        return self.table.item(row, PERSON).data(Qt.ItemDataRole.UserRole)

    def selected_loan(self):
        return self.loans.get(self.selected_id())

    def _selected_ids(self):
        return [
            self.table.item(row, PERSON).data(Qt.ItemDataRole.UserRole)
            for row in common.selected_rows(self.table)
            if self.table.item(row, PERSON)
        ]

    def selection_summary(self):
        """Suma pozostałych kwot: udzielone na plus, zaciągnięte na minus."""
        rows = common.selected_rows(self.table)
        totals = {}
        for row in rows:
            common.add_amounts(totals, self.table.item(row, PERSON).data(common.SUM_ROLE))
        return common.selection_summary(len(rows), totals, "Pozostało")

    def can_repay(self):
        loan = self.selected_loan()
        return loan is not None and loan["outstanding_cents"] > 0

    def _delete_label(self):
        count = len(self._selected_ids())
        return f"Usuń zaznaczone ({count})" if count > 1 else "Usuń"

    def _update_buttons(self):
        selected = self.selected_loan() is not None
        self.repay_button.setEnabled(self.can_repay())
        self.lend_more_button.setEnabled(selected)
        self.edit_button.setEnabled(selected)
        self.delete_button.setEnabled(selected or bool(self._selected_ids()))
        self.delete_button.setText(self._delete_label())

    def _row_menu(self):
        menu = QMenu(self)
        if self.can_repay():
            menu.addAction("Spłać…", self.repay)
        menu.addAction("Pożycz więcej…", self.lend_more)
        menu.addAction("Historia i edycja…", self.edit)
        menu.addAction(self._delete_label(), self.delete)
        return menu

    # Pożyczki

    def edit_selected(self):
        self.edit()

    def pay_selected(self):
        self.repay()

    def create(self, wallet_id=None):
        dialog = LoanDialog(self.db, wallet_id=wallet_id, parent=self)
        if dialog.exec():
            self.refresh()
            self._select(dialog.loan_id)
            return dialog.loan_id
        return None

    def _select(self, loan_id):
        for row in range(self.table.rowCount()):
            if self.table.item(row, PERSON).data(Qt.ItemDataRole.UserRole) == loan_id:
                self.table.setCurrentCell(row, PERSON)
                return

    def edit(self):
        loan_id = self.selected_id()
        if loan_id is None:
            return
        LoanDialog(self.db, loan_id, parent=self).exec()
        self.refresh()  # pozycje zapisują się w oknie od razu, także po jego zamknięciu

    def delete(self):
        ids = self._selected_ids()
        if len(ids) > 1:
            question = (
                f"Usunąć zaznaczone pożyczki ({len(ids)}) razem z pozycjami? "
                "Ich transakcje zostaną w portfelach i wrócą do raportów."
            )
        else:
            loan = self.selected_loan()
            if loan is None:
                return
            ids = [loan["id"]]
            question = (
                f"Usunąć pożyczkę „{loan['person']}” razem z pozycjami? "
                "Jej transakcje zostaną w portfelach i wrócą do raportów."
            )
        if common.confirm(self, question):
            for loan_id in ids:
                delete_loan(self.db, loan_id)
            self.refresh()

    # Pozycje

    def _add_item(self, role, loan_id=None):
        """Nowa pozycja; zwraca jej identyfikator albo None."""
        loan = self.loans.get(loan_id) if loan_id else self.selected_loan()
        if loan is None:
            return None
        dialog = LoanItemDialog(self.db, loan["id"], role, parent=self)
        if dialog.exec():
            self.refresh()
            return dialog.item_id
        return None

    def repay(self, loan_id=None):
        """Spłata całości albo części jako nowa pozycja pożyczki."""
        return self._add_item(REPAYMENT, loan_id)

    def lend_more(self, loan_id=None):
        """Kolejna pożyczona kwota jako nowa pozycja pożyczki."""
        return self._add_item(PRINCIPAL, loan_id)
