from helpers import priced

from finanse.transactions import count_to_complete, create_transaction, update_transaction
from finanse.wallets import create_wallet


def test_saving_a_transaction_clears_the_to_complete_mark(db):
    wallet = create_wallet(db, "Konto", "PLN", "0")
    transaction = create_transaction(
        db, wallet, "expense", "2026-12-01", "Sklep", priced("Sklep", "10")
    )
    db.execute("UPDATE transactions SET to_complete = 1 WHERE id = ?", (transaction,))
    db.commit()
    assert count_to_complete(db) == 1

    update_transaction(
        db, transaction, "expense", "2026-12-01", "Sklep", priced("Chleb", "10")
    )

    assert count_to_complete(db) == 0
