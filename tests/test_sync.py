"""Synchronizacja dwóch baz przez wspólny folder plików, tu w pamięci."""

import time

import pytest

from finanse.budgets import set_budgets
from finanse.categories import create_category, rename_category
from finanse.db import connect, init_db, restore_backup
from finanse.loans import create_loan, list_loans, repay_loan
from finanse.recurring import create_recurring, list_recurring, set_suspended
from finanse.sync import SyncError, join, start, synchronize
from finanse.transactions import create_transaction, delete_transaction, get_transaction, update_transaction
from finanse.transfers import create_transfer
from finanse.wallets import create_wallet, list_wallets, update_wallet


class Folder:
    """Transport w pamięci: tak jak folder na Dysku."""

    def __init__(self):
        self.files = {}

    def list(self):
        return sorted(self.files)

    def download(self, name):
        return self.files[name]

    def upload(self, name, data):
        self.files[name] = data

    def delete(self, name):
        del self.files[name]


@pytest.fixture
def folder():
    return Folder()


def open_db(path):
    init_db(str(path))
    return connect(str(path))


@pytest.fixture
def pair(tmp_path, folder):
    """Komputer z danymi i telefon dołączony do synchronizacji."""
    desktop = open_db(tmp_path / "desktop.db")
    phone = open_db(tmp_path / "phone.db")
    create_wallet(desktop, "Konto", "PLN", "100")
    (tmp_path / "work-a").mkdir()
    (tmp_path / "work-b").mkdir()
    start(desktop, folder, tmp_path / "work-a")
    join(phone, folder, tmp_path / "work-b", lambda path: restore_backup(phone, path))
    yield desktop, phone
    desktop.close()
    phone.close()


def both(pair, folder):
    """Dwa przebiegi, żeby zmiany każdej strony dotarły do drugiej."""
    desktop, phone = pair
    for _ in range(2):
        synchronize(desktop, folder)
        synchronize(phone, folder)


def wallet_id(db, name):
    return next(w["id"] for w in list_wallets(db) if w["name"] == name)


def product(name, price, category=None):
    return {"name": name, "quantity": "1", "price": price, "category": category}


def shop(db, description="Zakupy", price="10", tags=None):
    return create_transaction(
        db, wallet_id(db, "Konto"), "expense", "2026-12-01", description, [product("Chleb", price)], tags
    )


def descriptions(db):
    return sorted(row[0] for row in db.execute("SELECT description FROM transactions"))


def test_joined_device_starts_with_the_same_data(pair):
    desktop, phone = pair
    assert [w["name"] for w in list_wallets(phone)] == ["Konto"]
    uids = lambda db: db.execute("SELECT uid FROM wallets").fetchall()  # noqa: E731
    assert [tuple(r) for r in uids(desktop)] == [tuple(r) for r in uids(phone)]


def test_changes_travel_both_ways_with_products_and_tags(pair, folder):
    desktop, phone = pair
    shop(desktop, "Z komputera", tags="Wakacje")
    shop(phone, "Z telefonu", price="7,50")
    both(pair, folder)
    assert descriptions(desktop) == descriptions(phone) == ["Z komputera", "Z telefonu"]
    for db in pair:
        transaction = db.execute("SELECT id FROM transactions WHERE description = 'Z komputera'").fetchone()
        details = get_transaction(db, transaction[0])
        assert details["tags"] == ["Wakacje"]
        assert details["rows"][0]["price"] == "10,00"
        assert list_wallets(db)[0]["balance_cents"] == 10000 - 1000 - 750


def test_nothing_echoes_back(pair, folder):
    desktop, phone = pair
    shop(desktop)
    synchronize(desktop, folder)
    files = len(folder.files)
    assert synchronize(phone, folder)[:2] == (0, 1)
    assert synchronize(desktop, folder)[:2] == (0, 0)
    assert synchronize(phone, folder)[:2] == (0, 0)
    assert len(folder.files) == files


def test_later_edit_wins_and_products_are_not_duplicated(pair, folder):
    desktop, phone = pair
    shop(desktop)
    both(pair, folder)
    on_phone = phone.execute("SELECT id FROM transactions").fetchone()[0]
    on_desktop = desktop.execute("SELECT id FROM transactions").fetchone()[0]
    update_transaction(desktop, on_desktop, "expense", "2026-12-01", "Komputer", [product("A", "1")])
    time.sleep(0.01)  # wersja ma rozdzielczość milisekundy; przy remisie wygrywa urządzenie, nie czas
    update_transaction(phone, on_phone, "expense", "2026-12-01", "Telefon", [product("B", "2")])
    both(pair, folder)
    for db in pair:
        assert descriptions(db) == ["Telefon"]
        assert [r[0] for r in db.execute("SELECT name FROM products")] == ["B"]


def test_deletion_reaches_the_other_device(pair, folder):
    desktop, phone = pair
    shop(desktop)
    both(pair, folder)
    delete_transaction(phone, phone.execute("SELECT id FROM transactions").fetchone()[0])
    both(pair, folder)
    assert descriptions(desktop) == []
    assert desktop.execute("SELECT COUNT(*) FROM products").fetchone()[0] == 0


def test_same_new_category_on_both_devices_gets_a_number(pair, folder):
    desktop, phone = pair
    create_category(desktop, "Kino")
    create_category(phone, "kino")
    both(pair, folder)
    names = lambda db: sorted(  # noqa: E731
        (r["name"].lower(), r["uid"]) for r in db.execute("SELECT name, uid FROM categories WHERE name LIKE 'kino%'")
    )
    assert names(desktop) == names(phone)
    assert [name for name, _uid in names(desktop)] == ["kino", "kino (2)"]


def test_renamed_wallet_and_transfer(pair, folder):
    desktop, phone = pair
    create_wallet(phone, "Gotówka", "PLN", "0")
    create_transfer(phone, wallet_id(phone, "Konto"), wallet_id(phone, "Gotówka"), "2026-12-01", "", "20")
    both(pair, folder)
    update_wallet(desktop, wallet_id(desktop, "Gotówka"), "Portfel", "PLN", "0")
    both(pair, folder)
    for db in pair:
        balances = {w["name"]: w["balance_cents"] for w in list_wallets(db)}
        assert balances == {"Konto": 8000, "Portfel": 2000}


def test_recurring_with_products_and_suspension(pair, folder):
    desktop, phone = pair
    recurring = create_recurring(desktop, wallet_id(desktop, "Konto"), "expense", "Czynsz", "",
                                 [product("Czynsz", "1500")])  # fmt: skip
    set_suspended(desktop, recurring, True)
    both(pair, folder)
    item = list_recurring(phone)[0]
    assert (item["description"], item["total_cents"], item["suspended"]) == ("Czynsz", 150000, 1)


def test_budgets_and_loans(pair, folder):
    desktop, phone = pair
    category = create_category(desktop, "Jedzenie2")
    set_budgets(desktop, category, {"PLN": "500"})
    loan = create_loan(desktop, "lent", "Jan", "", "2026-12-01", "100", wallet_id(desktop, "Konto"))
    both(pair, folder)
    repay_loan(phone, phone.execute("SELECT id FROM loans").fetchone()[0], "2026-12-02", "40",
               wallet_id=wallet_id(phone, "Konto"))  # fmt: skip
    both(pair, folder)
    for db in pair:
        assert db.execute("SELECT amount_cents FROM budgets").fetchone()[0] == 50000
        assert [loan["outstanding_cents"] for loan in list_loans(db)] == [6000]
    assert loan


def test_category_deleted_on_one_side_leaves_products_without_category(pair, folder):
    desktop, phone = pair
    category = create_category(desktop, "Stara")
    both(pair, folder)
    rename_category(desktop, category, "Nowa")
    phone_category = phone.execute("SELECT id FROM categories WHERE name = 'Stara'").fetchone()[0]
    create_transaction(phone, wallet_id(phone, "Konto"), "expense", "2026-12-01", "X",
                       [product("P", "1", phone_category)])  # fmt: skip
    both(pair, folder)
    for db in pair:
        assert db.execute(
            "SELECT c.name FROM products p JOIN categories c ON c.id = p.category_id"
        ).fetchone()[0] == "Nowa"


def test_not_joined_database_refuses_to_sync(tmp_path, folder):
    db = open_db(tmp_path / "other.db")
    with pytest.raises(SyncError):
        synchronize(db, folder)
    db.close()


def test_spec_covers_every_data_table(tmp_path):
    """Nowa tabela z danymi musi trafić do sync_spec.json, inaczej nie dotrze do telefonu."""
    from finanse.sync import SPEC

    db = open_db(tmp_path / "spec.db")
    tables = {
        row[0]
        for row in db.execute(
            "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%'"
            " AND name NOT LIKE 'sync_%' AND name NOT IN ('operations', 'change_log')"
        )
    }
    children = {child for table in SPEC.values() for child in table.get("children", {})}
    assert tables == set(SPEC) | children
    for table in SPEC:
        columns = {row[1] for row in db.execute(f"PRAGMA table_info({table})")}
        assert "uid" in columns, table
    db.close()
