-- Synchronizacja między urządzeniami (komputer i telefon) przez pliki zmian.
--
-- Wiersze, które się synchronizuje, dostają globalny identyfikator `uid`, wspólny dla
-- wszystkich urządzeń; lokalne `id` może się na nich różnić. Transakcja razem z produktami
-- i tagami oraz transakcja cykliczna razem z produktami to jedna całość: zmiana produktu
-- oznacza zmianę jego transakcji.
--
-- Triggery zapisują w sync_changes, które wiersze zmieniono i kiedy. Zmiany wczytane
-- z innego urządzenia mają remote = 1 (operacja z remote = 1), więc nie wracają do niego.
-- Ten plik powstał ze skryptu, bo triggerów jest dużo i muszą wymieniać wszystkie kolumny.

ALTER TABLE operations ADD COLUMN remote INTEGER NOT NULL DEFAULT 0;

CREATE TABLE sync_changes (
    id         INTEGER PRIMARY KEY AUTOINCREMENT,
    table_name TEXT NOT NULL,
    row_id     INTEGER NOT NULL,
    uid        TEXT,
    deleted    INTEGER NOT NULL DEFAULT 0,
    remote     INTEGER NOT NULL DEFAULT 0,
    changed_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ', 'now'))
);

-- Wersja wiersza: czas ostatniej zmiany i urządzenie. Wygrywa późniejsza.
CREATE TABLE sync_versions (
    table_name TEXT NOT NULL,
    uid        TEXT NOT NULL,
    version    TEXT NOT NULL,
    PRIMARY KEY (table_name, uid)
) WITHOUT ROWID;

-- Stan synchronizacji tej bazy: identyfikator urządzenia, kursory i numery plików.
CREATE TABLE sync_meta (
    key   TEXT PRIMARY KEY,
    value TEXT NOT NULL
) WITHOUT ROWID;

-- Pliki zmian przygotowane do wysłania; znikają po udanej wysyłce.
CREATE TABLE sync_outbox (
    name    TEXT PRIMARY KEY,
    payload TEXT NOT NULL
) WITHOUT ROWID;


-- wallets

ALTER TABLE wallets ADD COLUMN uid TEXT;
UPDATE wallets SET uid = lower(hex(randomblob(16)));
CREATE UNIQUE INDEX idx_wallets_uid ON wallets (uid);
CREATE TRIGGER sync_uid_wallets AFTER INSERT ON wallets WHEN NEW.uid IS NULL BEGIN
    UPDATE wallets SET uid = lower(hex(randomblob(16))) WHERE id = NEW.id;
END;
DROP TRIGGER log_wallets_insert;
DROP TRIGGER log_wallets_update;
DROP TRIGGER log_wallets_delete;
CREATE TRIGGER log_wallets_insert AFTER INSERT ON wallets BEGIN
    INSERT INTO change_log (operation_id, table_name, row_id, action, old_values, new_values)
    VALUES ((SELECT id FROM operations WHERE is_open = 1), 'wallets', NEW.id, 'insert', NULL, json_object('id', NEW.id, 'name', NEW.name, 'currency', NEW.currency, 'initial_balance_cents', NEW.initial_balance_cents, 'created_at', NEW.created_at, 'wallet_type', NEW.wallet_type, 'uid', NEW.uid));
END;
CREATE TRIGGER log_wallets_update AFTER UPDATE ON wallets
WHEN OLD.id IS NOT NEW.id OR OLD.name IS NOT NEW.name OR OLD.currency IS NOT NEW.currency OR OLD.initial_balance_cents IS NOT NEW.initial_balance_cents OR OLD.created_at IS NOT NEW.created_at OR OLD.wallet_type IS NOT NEW.wallet_type BEGIN
    INSERT INTO change_log (operation_id, table_name, row_id, action, old_values, new_values)
    VALUES ((SELECT id FROM operations WHERE is_open = 1), 'wallets', NEW.id, 'update', json_object('id', OLD.id, 'name', OLD.name, 'currency', OLD.currency, 'initial_balance_cents', OLD.initial_balance_cents, 'created_at', OLD.created_at, 'wallet_type', OLD.wallet_type, 'uid', OLD.uid), json_object('id', NEW.id, 'name', NEW.name, 'currency', NEW.currency, 'initial_balance_cents', NEW.initial_balance_cents, 'created_at', NEW.created_at, 'wallet_type', NEW.wallet_type, 'uid', NEW.uid));
END;
CREATE TRIGGER log_wallets_delete AFTER DELETE ON wallets BEGIN
    INSERT INTO change_log (operation_id, table_name, row_id, action, old_values, new_values)
    VALUES ((SELECT id FROM operations WHERE is_open = 1), 'wallets', OLD.id, 'delete', json_object('id', OLD.id, 'name', OLD.name, 'currency', OLD.currency, 'initial_balance_cents', OLD.initial_balance_cents, 'created_at', OLD.created_at, 'wallet_type', OLD.wallet_type, 'uid', OLD.uid), NULL);
END;
CREATE TRIGGER sync_wallets_insert AFTER INSERT ON wallets BEGIN
    INSERT INTO sync_changes (table_name, row_id, remote) VALUES ('wallets', NEW.id, (SELECT COALESCE(MAX(remote), 0) FROM operations WHERE is_open = 1));
END;
CREATE TRIGGER sync_wallets_update AFTER UPDATE ON wallets WHEN OLD.uid IS NOT NULL BEGIN
    INSERT INTO sync_changes (table_name, row_id, remote) VALUES ('wallets', NEW.id, (SELECT COALESCE(MAX(remote), 0) FROM operations WHERE is_open = 1));
END;
CREATE TRIGGER sync_wallets_delete AFTER DELETE ON wallets BEGIN
    INSERT INTO sync_changes (table_name, row_id, uid, deleted, remote)
    VALUES ('wallets', OLD.id, OLD.uid, 1, (SELECT COALESCE(MAX(remote), 0) FROM operations WHERE is_open = 1));
END;

-- categories

ALTER TABLE categories ADD COLUMN uid TEXT;
UPDATE categories SET uid = lower(hex(randomblob(16)));
CREATE UNIQUE INDEX idx_categories_uid ON categories (uid);
CREATE TRIGGER sync_uid_categories AFTER INSERT ON categories WHEN NEW.uid IS NULL BEGIN
    UPDATE categories SET uid = lower(hex(randomblob(16))) WHERE id = NEW.id;
END;
DROP TRIGGER log_categories_insert;
DROP TRIGGER log_categories_update;
DROP TRIGGER log_categories_delete;
CREATE TRIGGER log_categories_insert AFTER INSERT ON categories BEGIN
    INSERT INTO change_log (operation_id, table_name, row_id, action, old_values, new_values)
    VALUES ((SELECT id FROM operations WHERE is_open = 1), 'categories', NEW.id, 'insert', NULL, json_object('id', NEW.id, 'name', NEW.name, 'uid', NEW.uid));
END;
CREATE TRIGGER log_categories_update AFTER UPDATE ON categories
WHEN OLD.id IS NOT NEW.id OR OLD.name IS NOT NEW.name BEGIN
    INSERT INTO change_log (operation_id, table_name, row_id, action, old_values, new_values)
    VALUES ((SELECT id FROM operations WHERE is_open = 1), 'categories', NEW.id, 'update', json_object('id', OLD.id, 'name', OLD.name, 'uid', OLD.uid), json_object('id', NEW.id, 'name', NEW.name, 'uid', NEW.uid));
END;
CREATE TRIGGER log_categories_delete AFTER DELETE ON categories BEGIN
    INSERT INTO change_log (operation_id, table_name, row_id, action, old_values, new_values)
    VALUES ((SELECT id FROM operations WHERE is_open = 1), 'categories', OLD.id, 'delete', json_object('id', OLD.id, 'name', OLD.name, 'uid', OLD.uid), NULL);
END;
CREATE TRIGGER sync_categories_insert AFTER INSERT ON categories BEGIN
    INSERT INTO sync_changes (table_name, row_id, remote) VALUES ('categories', NEW.id, (SELECT COALESCE(MAX(remote), 0) FROM operations WHERE is_open = 1));
END;
CREATE TRIGGER sync_categories_update AFTER UPDATE ON categories WHEN OLD.uid IS NOT NULL BEGIN
    INSERT INTO sync_changes (table_name, row_id, remote) VALUES ('categories', NEW.id, (SELECT COALESCE(MAX(remote), 0) FROM operations WHERE is_open = 1));
END;
CREATE TRIGGER sync_categories_delete AFTER DELETE ON categories BEGIN
    INSERT INTO sync_changes (table_name, row_id, uid, deleted, remote)
    VALUES ('categories', OLD.id, OLD.uid, 1, (SELECT COALESCE(MAX(remote), 0) FROM operations WHERE is_open = 1));
END;

-- tags

ALTER TABLE tags ADD COLUMN uid TEXT;
UPDATE tags SET uid = lower(hex(randomblob(16)));
CREATE UNIQUE INDEX idx_tags_uid ON tags (uid);
CREATE TRIGGER sync_uid_tags AFTER INSERT ON tags WHEN NEW.uid IS NULL BEGIN
    UPDATE tags SET uid = lower(hex(randomblob(16))) WHERE id = NEW.id;
END;
DROP TRIGGER log_tags_insert;
DROP TRIGGER log_tags_update;
DROP TRIGGER log_tags_delete;
CREATE TRIGGER log_tags_insert AFTER INSERT ON tags BEGIN
    INSERT INTO change_log (operation_id, table_name, row_id, action, old_values, new_values)
    VALUES ((SELECT id FROM operations WHERE is_open = 1), 'tags', NEW.id, 'insert', NULL, json_object('id', NEW.id, 'name', NEW.name, 'uid', NEW.uid));
END;
CREATE TRIGGER log_tags_update AFTER UPDATE ON tags
WHEN OLD.id IS NOT NEW.id OR OLD.name IS NOT NEW.name BEGIN
    INSERT INTO change_log (operation_id, table_name, row_id, action, old_values, new_values)
    VALUES ((SELECT id FROM operations WHERE is_open = 1), 'tags', NEW.id, 'update', json_object('id', OLD.id, 'name', OLD.name, 'uid', OLD.uid), json_object('id', NEW.id, 'name', NEW.name, 'uid', NEW.uid));
END;
CREATE TRIGGER log_tags_delete AFTER DELETE ON tags BEGIN
    INSERT INTO change_log (operation_id, table_name, row_id, action, old_values, new_values)
    VALUES ((SELECT id FROM operations WHERE is_open = 1), 'tags', OLD.id, 'delete', json_object('id', OLD.id, 'name', OLD.name, 'uid', OLD.uid), NULL);
END;
CREATE TRIGGER sync_tags_insert AFTER INSERT ON tags BEGIN
    INSERT INTO sync_changes (table_name, row_id, remote) VALUES ('tags', NEW.id, (SELECT COALESCE(MAX(remote), 0) FROM operations WHERE is_open = 1));
END;
CREATE TRIGGER sync_tags_update AFTER UPDATE ON tags WHEN OLD.uid IS NOT NULL BEGIN
    INSERT INTO sync_changes (table_name, row_id, remote) VALUES ('tags', NEW.id, (SELECT COALESCE(MAX(remote), 0) FROM operations WHERE is_open = 1));
END;
CREATE TRIGGER sync_tags_delete AFTER DELETE ON tags BEGIN
    INSERT INTO sync_changes (table_name, row_id, uid, deleted, remote)
    VALUES ('tags', OLD.id, OLD.uid, 1, (SELECT COALESCE(MAX(remote), 0) FROM operations WHERE is_open = 1));
END;

-- loans

ALTER TABLE loans ADD COLUMN uid TEXT;
UPDATE loans SET uid = lower(hex(randomblob(16)));
CREATE UNIQUE INDEX idx_loans_uid ON loans (uid);
CREATE TRIGGER sync_uid_loans AFTER INSERT ON loans WHEN NEW.uid IS NULL BEGIN
    UPDATE loans SET uid = lower(hex(randomblob(16))) WHERE id = NEW.id;
END;
DROP TRIGGER log_loans_insert;
DROP TRIGGER log_loans_update;
DROP TRIGGER log_loans_delete;
CREATE TRIGGER log_loans_insert AFTER INSERT ON loans BEGIN
    INSERT INTO change_log (operation_id, table_name, row_id, action, old_values, new_values)
    VALUES ((SELECT id FROM operations WHERE is_open = 1), 'loans', NEW.id, 'insert', NULL, json_object('id', NEW.id, 'direction', NEW.direction, 'person', NEW.person, 'description', NEW.description, 'currency', NEW.currency, 'opened_on', NEW.opened_on, 'created_at', NEW.created_at, 'uid', NEW.uid));
END;
CREATE TRIGGER log_loans_update AFTER UPDATE ON loans
WHEN OLD.id IS NOT NEW.id OR OLD.direction IS NOT NEW.direction OR OLD.person IS NOT NEW.person OR OLD.description IS NOT NEW.description OR OLD.currency IS NOT NEW.currency OR OLD.opened_on IS NOT NEW.opened_on OR OLD.created_at IS NOT NEW.created_at BEGIN
    INSERT INTO change_log (operation_id, table_name, row_id, action, old_values, new_values)
    VALUES ((SELECT id FROM operations WHERE is_open = 1), 'loans', NEW.id, 'update', json_object('id', OLD.id, 'direction', OLD.direction, 'person', OLD.person, 'description', OLD.description, 'currency', OLD.currency, 'opened_on', OLD.opened_on, 'created_at', OLD.created_at, 'uid', OLD.uid), json_object('id', NEW.id, 'direction', NEW.direction, 'person', NEW.person, 'description', NEW.description, 'currency', NEW.currency, 'opened_on', NEW.opened_on, 'created_at', NEW.created_at, 'uid', NEW.uid));
END;
CREATE TRIGGER log_loans_delete AFTER DELETE ON loans BEGIN
    INSERT INTO change_log (operation_id, table_name, row_id, action, old_values, new_values)
    VALUES ((SELECT id FROM operations WHERE is_open = 1), 'loans', OLD.id, 'delete', json_object('id', OLD.id, 'direction', OLD.direction, 'person', OLD.person, 'description', OLD.description, 'currency', OLD.currency, 'opened_on', OLD.opened_on, 'created_at', OLD.created_at, 'uid', OLD.uid), NULL);
END;
CREATE TRIGGER sync_loans_insert AFTER INSERT ON loans BEGIN
    INSERT INTO sync_changes (table_name, row_id, remote) VALUES ('loans', NEW.id, (SELECT COALESCE(MAX(remote), 0) FROM operations WHERE is_open = 1));
END;
CREATE TRIGGER sync_loans_update AFTER UPDATE ON loans WHEN OLD.uid IS NOT NULL BEGIN
    INSERT INTO sync_changes (table_name, row_id, remote) VALUES ('loans', NEW.id, (SELECT COALESCE(MAX(remote), 0) FROM operations WHERE is_open = 1));
END;
CREATE TRIGGER sync_loans_delete AFTER DELETE ON loans BEGIN
    INSERT INTO sync_changes (table_name, row_id, uid, deleted, remote)
    VALUES ('loans', OLD.id, OLD.uid, 1, (SELECT COALESCE(MAX(remote), 0) FROM operations WHERE is_open = 1));
END;

-- import_rules

ALTER TABLE import_rules ADD COLUMN uid TEXT;
UPDATE import_rules SET uid = lower(hex(randomblob(16)));
CREATE UNIQUE INDEX idx_import_rules_uid ON import_rules (uid);
CREATE TRIGGER sync_uid_import_rules AFTER INSERT ON import_rules WHEN NEW.uid IS NULL BEGIN
    UPDATE import_rules SET uid = lower(hex(randomblob(16))) WHERE id = NEW.id;
END;
DROP TRIGGER log_import_rules_insert;
DROP TRIGGER log_import_rules_update;
DROP TRIGGER log_import_rules_delete;
CREATE TRIGGER log_import_rules_insert AFTER INSERT ON import_rules BEGIN
    INSERT INTO change_log (operation_id, table_name, row_id, action, old_values, new_values)
    VALUES ((SELECT id FROM operations WHERE is_open = 1), 'import_rules', NEW.id, 'insert', NULL, json_object('id', NEW.id, 'position', NEW.position, 'pattern', NEW.pattern, 'kind', NEW.kind, 'category_id', NEW.category_id, 'product_name', NEW.product_name, 'tags', NEW.tags, 'uid', NEW.uid));
END;
CREATE TRIGGER log_import_rules_update AFTER UPDATE ON import_rules
WHEN OLD.id IS NOT NEW.id OR OLD.position IS NOT NEW.position OR OLD.pattern IS NOT NEW.pattern OR OLD.kind IS NOT NEW.kind OR OLD.category_id IS NOT NEW.category_id OR OLD.product_name IS NOT NEW.product_name OR OLD.tags IS NOT NEW.tags BEGIN
    INSERT INTO change_log (operation_id, table_name, row_id, action, old_values, new_values)
    VALUES ((SELECT id FROM operations WHERE is_open = 1), 'import_rules', NEW.id, 'update', json_object('id', OLD.id, 'position', OLD.position, 'pattern', OLD.pattern, 'kind', OLD.kind, 'category_id', OLD.category_id, 'product_name', OLD.product_name, 'tags', OLD.tags, 'uid', OLD.uid), json_object('id', NEW.id, 'position', NEW.position, 'pattern', NEW.pattern, 'kind', NEW.kind, 'category_id', NEW.category_id, 'product_name', NEW.product_name, 'tags', NEW.tags, 'uid', NEW.uid));
END;
CREATE TRIGGER log_import_rules_delete AFTER DELETE ON import_rules BEGIN
    INSERT INTO change_log (operation_id, table_name, row_id, action, old_values, new_values)
    VALUES ((SELECT id FROM operations WHERE is_open = 1), 'import_rules', OLD.id, 'delete', json_object('id', OLD.id, 'position', OLD.position, 'pattern', OLD.pattern, 'kind', OLD.kind, 'category_id', OLD.category_id, 'product_name', OLD.product_name, 'tags', OLD.tags, 'uid', OLD.uid), NULL);
END;
CREATE TRIGGER sync_import_rules_insert AFTER INSERT ON import_rules BEGIN
    INSERT INTO sync_changes (table_name, row_id, remote) VALUES ('import_rules', NEW.id, (SELECT COALESCE(MAX(remote), 0) FROM operations WHERE is_open = 1));
END;
CREATE TRIGGER sync_import_rules_update AFTER UPDATE ON import_rules WHEN OLD.uid IS NOT NULL BEGIN
    INSERT INTO sync_changes (table_name, row_id, remote) VALUES ('import_rules', NEW.id, (SELECT COALESCE(MAX(remote), 0) FROM operations WHERE is_open = 1));
END;
CREATE TRIGGER sync_import_rules_delete AFTER DELETE ON import_rules BEGIN
    INSERT INTO sync_changes (table_name, row_id, uid, deleted, remote)
    VALUES ('import_rules', OLD.id, OLD.uid, 1, (SELECT COALESCE(MAX(remote), 0) FROM operations WHERE is_open = 1));
END;

-- transactions

ALTER TABLE transactions ADD COLUMN uid TEXT;
UPDATE transactions SET uid = lower(hex(randomblob(16)));
CREATE UNIQUE INDEX idx_transactions_uid ON transactions (uid);
CREATE TRIGGER sync_uid_transactions AFTER INSERT ON transactions WHEN NEW.uid IS NULL BEGIN
    UPDATE transactions SET uid = lower(hex(randomblob(16))) WHERE id = NEW.id;
END;
DROP TRIGGER log_transactions_insert;
DROP TRIGGER log_transactions_update;
DROP TRIGGER log_transactions_delete;
CREATE TRIGGER log_transactions_insert AFTER INSERT ON transactions BEGIN
    INSERT INTO change_log (operation_id, table_name, row_id, action, old_values, new_values)
    VALUES ((SELECT id FROM operations WHERE is_open = 1), 'transactions', NEW.id, 'insert', NULL, json_object('id', NEW.id, 'wallet_id', NEW.wallet_id, 'kind', NEW.kind, 'occurred_on', NEW.occurred_on, 'description', NEW.description, 'created_at', NEW.created_at, 'import_hash', NEW.import_hash, 'uid', NEW.uid));
END;
CREATE TRIGGER log_transactions_update AFTER UPDATE ON transactions
WHEN OLD.id IS NOT NEW.id OR OLD.wallet_id IS NOT NEW.wallet_id OR OLD.kind IS NOT NEW.kind OR OLD.occurred_on IS NOT NEW.occurred_on OR OLD.description IS NOT NEW.description OR OLD.created_at IS NOT NEW.created_at OR OLD.import_hash IS NOT NEW.import_hash BEGIN
    INSERT INTO change_log (operation_id, table_name, row_id, action, old_values, new_values)
    VALUES ((SELECT id FROM operations WHERE is_open = 1), 'transactions', NEW.id, 'update', json_object('id', OLD.id, 'wallet_id', OLD.wallet_id, 'kind', OLD.kind, 'occurred_on', OLD.occurred_on, 'description', OLD.description, 'created_at', OLD.created_at, 'import_hash', OLD.import_hash, 'uid', OLD.uid), json_object('id', NEW.id, 'wallet_id', NEW.wallet_id, 'kind', NEW.kind, 'occurred_on', NEW.occurred_on, 'description', NEW.description, 'created_at', NEW.created_at, 'import_hash', NEW.import_hash, 'uid', NEW.uid));
END;
CREATE TRIGGER log_transactions_delete AFTER DELETE ON transactions BEGIN
    INSERT INTO change_log (operation_id, table_name, row_id, action, old_values, new_values)
    VALUES ((SELECT id FROM operations WHERE is_open = 1), 'transactions', OLD.id, 'delete', json_object('id', OLD.id, 'wallet_id', OLD.wallet_id, 'kind', OLD.kind, 'occurred_on', OLD.occurred_on, 'description', OLD.description, 'created_at', OLD.created_at, 'import_hash', OLD.import_hash, 'uid', OLD.uid), NULL);
END;
CREATE TRIGGER sync_transactions_insert AFTER INSERT ON transactions BEGIN
    INSERT INTO sync_changes (table_name, row_id, remote) VALUES ('transactions', NEW.id, (SELECT COALESCE(MAX(remote), 0) FROM operations WHERE is_open = 1));
END;
CREATE TRIGGER sync_transactions_update AFTER UPDATE ON transactions WHEN OLD.uid IS NOT NULL BEGIN
    INSERT INTO sync_changes (table_name, row_id, remote) VALUES ('transactions', NEW.id, (SELECT COALESCE(MAX(remote), 0) FROM operations WHERE is_open = 1));
END;
CREATE TRIGGER sync_transactions_delete AFTER DELETE ON transactions BEGIN
    INSERT INTO sync_changes (table_name, row_id, uid, deleted, remote)
    VALUES ('transactions', OLD.id, OLD.uid, 1, (SELECT COALESCE(MAX(remote), 0) FROM operations WHERE is_open = 1));
END;

-- transfers

ALTER TABLE transfers ADD COLUMN uid TEXT;
UPDATE transfers SET uid = lower(hex(randomblob(16)));
CREATE UNIQUE INDEX idx_transfers_uid ON transfers (uid);
CREATE TRIGGER sync_uid_transfers AFTER INSERT ON transfers WHEN NEW.uid IS NULL BEGIN
    UPDATE transfers SET uid = lower(hex(randomblob(16))) WHERE id = NEW.id;
END;
DROP TRIGGER log_transfers_insert;
DROP TRIGGER log_transfers_update;
DROP TRIGGER log_transfers_delete;
CREATE TRIGGER log_transfers_insert AFTER INSERT ON transfers BEGIN
    INSERT INTO change_log (operation_id, table_name, row_id, action, old_values, new_values)
    VALUES ((SELECT id FROM operations WHERE is_open = 1), 'transfers', NEW.id, 'insert', NULL, json_object('id', NEW.id, 'from_wallet_id', NEW.from_wallet_id, 'to_wallet_id', NEW.to_wallet_id, 'occurred_on', NEW.occurred_on, 'description', NEW.description, 'amount_from_cents', NEW.amount_from_cents, 'amount_to_cents', NEW.amount_to_cents, 'created_at', NEW.created_at, 'uid', NEW.uid));
END;
CREATE TRIGGER log_transfers_update AFTER UPDATE ON transfers
WHEN OLD.id IS NOT NEW.id OR OLD.from_wallet_id IS NOT NEW.from_wallet_id OR OLD.to_wallet_id IS NOT NEW.to_wallet_id OR OLD.occurred_on IS NOT NEW.occurred_on OR OLD.description IS NOT NEW.description OR OLD.amount_from_cents IS NOT NEW.amount_from_cents OR OLD.amount_to_cents IS NOT NEW.amount_to_cents OR OLD.created_at IS NOT NEW.created_at BEGIN
    INSERT INTO change_log (operation_id, table_name, row_id, action, old_values, new_values)
    VALUES ((SELECT id FROM operations WHERE is_open = 1), 'transfers', NEW.id, 'update', json_object('id', OLD.id, 'from_wallet_id', OLD.from_wallet_id, 'to_wallet_id', OLD.to_wallet_id, 'occurred_on', OLD.occurred_on, 'description', OLD.description, 'amount_from_cents', OLD.amount_from_cents, 'amount_to_cents', OLD.amount_to_cents, 'created_at', OLD.created_at, 'uid', OLD.uid), json_object('id', NEW.id, 'from_wallet_id', NEW.from_wallet_id, 'to_wallet_id', NEW.to_wallet_id, 'occurred_on', NEW.occurred_on, 'description', NEW.description, 'amount_from_cents', NEW.amount_from_cents, 'amount_to_cents', NEW.amount_to_cents, 'created_at', NEW.created_at, 'uid', NEW.uid));
END;
CREATE TRIGGER log_transfers_delete AFTER DELETE ON transfers BEGIN
    INSERT INTO change_log (operation_id, table_name, row_id, action, old_values, new_values)
    VALUES ((SELECT id FROM operations WHERE is_open = 1), 'transfers', OLD.id, 'delete', json_object('id', OLD.id, 'from_wallet_id', OLD.from_wallet_id, 'to_wallet_id', OLD.to_wallet_id, 'occurred_on', OLD.occurred_on, 'description', OLD.description, 'amount_from_cents', OLD.amount_from_cents, 'amount_to_cents', OLD.amount_to_cents, 'created_at', OLD.created_at, 'uid', OLD.uid), NULL);
END;
CREATE TRIGGER sync_transfers_insert AFTER INSERT ON transfers BEGIN
    INSERT INTO sync_changes (table_name, row_id, remote) VALUES ('transfers', NEW.id, (SELECT COALESCE(MAX(remote), 0) FROM operations WHERE is_open = 1));
END;
CREATE TRIGGER sync_transfers_update AFTER UPDATE ON transfers WHEN OLD.uid IS NOT NULL BEGIN
    INSERT INTO sync_changes (table_name, row_id, remote) VALUES ('transfers', NEW.id, (SELECT COALESCE(MAX(remote), 0) FROM operations WHERE is_open = 1));
END;
CREATE TRIGGER sync_transfers_delete AFTER DELETE ON transfers BEGIN
    INSERT INTO sync_changes (table_name, row_id, uid, deleted, remote)
    VALUES ('transfers', OLD.id, OLD.uid, 1, (SELECT COALESCE(MAX(remote), 0) FROM operations WHERE is_open = 1));
END;

-- recurring_transactions

ALTER TABLE recurring_transactions ADD COLUMN uid TEXT;
UPDATE recurring_transactions SET uid = lower(hex(randomblob(16)));
CREATE UNIQUE INDEX idx_recurring_transactions_uid ON recurring_transactions (uid);
CREATE TRIGGER sync_uid_recurring_transactions AFTER INSERT ON recurring_transactions WHEN NEW.uid IS NULL BEGIN
    UPDATE recurring_transactions SET uid = lower(hex(randomblob(16))) WHERE id = NEW.id;
END;
DROP TRIGGER log_recurring_transactions_insert;
DROP TRIGGER log_recurring_transactions_update;
DROP TRIGGER log_recurring_transactions_delete;
CREATE TRIGGER log_recurring_transactions_insert AFTER INSERT ON recurring_transactions BEGIN
    INSERT INTO change_log (operation_id, table_name, row_id, action, old_values, new_values)
    VALUES ((SELECT id FROM operations WHERE is_open = 1), 'recurring_transactions', NEW.id, 'insert', NULL, json_object('id', NEW.id, 'wallet_id', NEW.wallet_id, 'kind', NEW.kind, 'description', NEW.description, 'remaining', NEW.remaining, 'last_paid_on', NEW.last_paid_on, 'created_at', NEW.created_at, 'next_due_on', NEW.next_due_on, 'period_unit', NEW.period_unit, 'period_count', NEW.period_count, 'due_day', NEW.due_day, 'suspended', NEW.suspended, 'uid', NEW.uid));
END;
CREATE TRIGGER log_recurring_transactions_update AFTER UPDATE ON recurring_transactions
WHEN OLD.id IS NOT NEW.id OR OLD.wallet_id IS NOT NEW.wallet_id OR OLD.kind IS NOT NEW.kind OR OLD.description IS NOT NEW.description OR OLD.remaining IS NOT NEW.remaining OR OLD.last_paid_on IS NOT NEW.last_paid_on OR OLD.created_at IS NOT NEW.created_at OR OLD.next_due_on IS NOT NEW.next_due_on OR OLD.period_unit IS NOT NEW.period_unit OR OLD.period_count IS NOT NEW.period_count OR OLD.due_day IS NOT NEW.due_day OR OLD.suspended IS NOT NEW.suspended BEGIN
    INSERT INTO change_log (operation_id, table_name, row_id, action, old_values, new_values)
    VALUES ((SELECT id FROM operations WHERE is_open = 1), 'recurring_transactions', NEW.id, 'update', json_object('id', OLD.id, 'wallet_id', OLD.wallet_id, 'kind', OLD.kind, 'description', OLD.description, 'remaining', OLD.remaining, 'last_paid_on', OLD.last_paid_on, 'created_at', OLD.created_at, 'next_due_on', OLD.next_due_on, 'period_unit', OLD.period_unit, 'period_count', OLD.period_count, 'due_day', OLD.due_day, 'suspended', OLD.suspended, 'uid', OLD.uid), json_object('id', NEW.id, 'wallet_id', NEW.wallet_id, 'kind', NEW.kind, 'description', NEW.description, 'remaining', NEW.remaining, 'last_paid_on', NEW.last_paid_on, 'created_at', NEW.created_at, 'next_due_on', NEW.next_due_on, 'period_unit', NEW.period_unit, 'period_count', NEW.period_count, 'due_day', NEW.due_day, 'suspended', NEW.suspended, 'uid', NEW.uid));
END;
CREATE TRIGGER log_recurring_transactions_delete AFTER DELETE ON recurring_transactions BEGIN
    INSERT INTO change_log (operation_id, table_name, row_id, action, old_values, new_values)
    VALUES ((SELECT id FROM operations WHERE is_open = 1), 'recurring_transactions', OLD.id, 'delete', json_object('id', OLD.id, 'wallet_id', OLD.wallet_id, 'kind', OLD.kind, 'description', OLD.description, 'remaining', OLD.remaining, 'last_paid_on', OLD.last_paid_on, 'created_at', OLD.created_at, 'next_due_on', OLD.next_due_on, 'period_unit', OLD.period_unit, 'period_count', OLD.period_count, 'due_day', OLD.due_day, 'suspended', OLD.suspended, 'uid', OLD.uid), NULL);
END;
CREATE TRIGGER sync_recurring_transactions_insert AFTER INSERT ON recurring_transactions BEGIN
    INSERT INTO sync_changes (table_name, row_id, remote) VALUES ('recurring_transactions', NEW.id, (SELECT COALESCE(MAX(remote), 0) FROM operations WHERE is_open = 1));
END;
CREATE TRIGGER sync_recurring_transactions_update AFTER UPDATE ON recurring_transactions WHEN OLD.uid IS NOT NULL BEGIN
    INSERT INTO sync_changes (table_name, row_id, remote) VALUES ('recurring_transactions', NEW.id, (SELECT COALESCE(MAX(remote), 0) FROM operations WHERE is_open = 1));
END;
CREATE TRIGGER sync_recurring_transactions_delete AFTER DELETE ON recurring_transactions BEGIN
    INSERT INTO sync_changes (table_name, row_id, uid, deleted, remote)
    VALUES ('recurring_transactions', OLD.id, OLD.uid, 1, (SELECT COALESCE(MAX(remote), 0) FROM operations WHERE is_open = 1));
END;

-- budgets

ALTER TABLE budgets ADD COLUMN uid TEXT;
UPDATE budgets SET uid = lower(hex(randomblob(16)));
CREATE UNIQUE INDEX idx_budgets_uid ON budgets (uid);
CREATE TRIGGER sync_uid_budgets AFTER INSERT ON budgets WHEN NEW.uid IS NULL BEGIN
    UPDATE budgets SET uid = lower(hex(randomblob(16))) WHERE id = NEW.id;
END;
DROP TRIGGER log_budgets_insert;
DROP TRIGGER log_budgets_update;
DROP TRIGGER log_budgets_delete;
CREATE TRIGGER log_budgets_insert AFTER INSERT ON budgets BEGIN
    INSERT INTO change_log (operation_id, table_name, row_id, action, old_values, new_values)
    VALUES ((SELECT id FROM operations WHERE is_open = 1), 'budgets', NEW.id, 'insert', NULL, json_object('id', NEW.id, 'category_id', NEW.category_id, 'currency', NEW.currency, 'amount_cents', NEW.amount_cents, 'uid', NEW.uid));
END;
CREATE TRIGGER log_budgets_update AFTER UPDATE ON budgets
WHEN OLD.id IS NOT NEW.id OR OLD.category_id IS NOT NEW.category_id OR OLD.currency IS NOT NEW.currency OR OLD.amount_cents IS NOT NEW.amount_cents BEGIN
    INSERT INTO change_log (operation_id, table_name, row_id, action, old_values, new_values)
    VALUES ((SELECT id FROM operations WHERE is_open = 1), 'budgets', NEW.id, 'update', json_object('id', OLD.id, 'category_id', OLD.category_id, 'currency', OLD.currency, 'amount_cents', OLD.amount_cents, 'uid', OLD.uid), json_object('id', NEW.id, 'category_id', NEW.category_id, 'currency', NEW.currency, 'amount_cents', NEW.amount_cents, 'uid', NEW.uid));
END;
CREATE TRIGGER log_budgets_delete AFTER DELETE ON budgets BEGIN
    INSERT INTO change_log (operation_id, table_name, row_id, action, old_values, new_values)
    VALUES ((SELECT id FROM operations WHERE is_open = 1), 'budgets', OLD.id, 'delete', json_object('id', OLD.id, 'category_id', OLD.category_id, 'currency', OLD.currency, 'amount_cents', OLD.amount_cents, 'uid', OLD.uid), NULL);
END;
CREATE TRIGGER sync_budgets_insert AFTER INSERT ON budgets BEGIN
    INSERT INTO sync_changes (table_name, row_id, remote) VALUES ('budgets', NEW.id, (SELECT COALESCE(MAX(remote), 0) FROM operations WHERE is_open = 1));
END;
CREATE TRIGGER sync_budgets_update AFTER UPDATE ON budgets WHEN OLD.uid IS NOT NULL BEGIN
    INSERT INTO sync_changes (table_name, row_id, remote) VALUES ('budgets', NEW.id, (SELECT COALESCE(MAX(remote), 0) FROM operations WHERE is_open = 1));
END;
CREATE TRIGGER sync_budgets_delete AFTER DELETE ON budgets BEGIN
    INSERT INTO sync_changes (table_name, row_id, uid, deleted, remote)
    VALUES ('budgets', OLD.id, OLD.uid, 1, (SELECT COALESCE(MAX(remote), 0) FROM operations WHERE is_open = 1));
END;

-- loan_items

ALTER TABLE loan_items ADD COLUMN uid TEXT;
UPDATE loan_items SET uid = lower(hex(randomblob(16)));
CREATE UNIQUE INDEX idx_loan_items_uid ON loan_items (uid);
CREATE TRIGGER sync_uid_loan_items AFTER INSERT ON loan_items WHEN NEW.uid IS NULL BEGIN
    UPDATE loan_items SET uid = lower(hex(randomblob(16))) WHERE id = NEW.id;
END;
DROP TRIGGER log_loan_items_insert;
DROP TRIGGER log_loan_items_update;
DROP TRIGGER log_loan_items_delete;
CREATE TRIGGER log_loan_items_insert AFTER INSERT ON loan_items BEGIN
    INSERT INTO change_log (operation_id, table_name, row_id, action, old_values, new_values)
    VALUES ((SELECT id FROM operations WHERE is_open = 1), 'loan_items', NEW.id, 'insert', NULL, json_object('id', NEW.id, 'loan_id', NEW.loan_id, 'transaction_id', NEW.transaction_id, 'role', NEW.role, 'occurred_on', NEW.occurred_on, 'amount_cents', NEW.amount_cents, 'description', NEW.description, 'created_at', NEW.created_at, 'uid', NEW.uid));
END;
CREATE TRIGGER log_loan_items_update AFTER UPDATE ON loan_items
WHEN OLD.id IS NOT NEW.id OR OLD.loan_id IS NOT NEW.loan_id OR OLD.transaction_id IS NOT NEW.transaction_id OR OLD.role IS NOT NEW.role OR OLD.occurred_on IS NOT NEW.occurred_on OR OLD.amount_cents IS NOT NEW.amount_cents OR OLD.description IS NOT NEW.description OR OLD.created_at IS NOT NEW.created_at BEGIN
    INSERT INTO change_log (operation_id, table_name, row_id, action, old_values, new_values)
    VALUES ((SELECT id FROM operations WHERE is_open = 1), 'loan_items', NEW.id, 'update', json_object('id', OLD.id, 'loan_id', OLD.loan_id, 'transaction_id', OLD.transaction_id, 'role', OLD.role, 'occurred_on', OLD.occurred_on, 'amount_cents', OLD.amount_cents, 'description', OLD.description, 'created_at', OLD.created_at, 'uid', OLD.uid), json_object('id', NEW.id, 'loan_id', NEW.loan_id, 'transaction_id', NEW.transaction_id, 'role', NEW.role, 'occurred_on', NEW.occurred_on, 'amount_cents', NEW.amount_cents, 'description', NEW.description, 'created_at', NEW.created_at, 'uid', NEW.uid));
END;
CREATE TRIGGER log_loan_items_delete AFTER DELETE ON loan_items BEGIN
    INSERT INTO change_log (operation_id, table_name, row_id, action, old_values, new_values)
    VALUES ((SELECT id FROM operations WHERE is_open = 1), 'loan_items', OLD.id, 'delete', json_object('id', OLD.id, 'loan_id', OLD.loan_id, 'transaction_id', OLD.transaction_id, 'role', OLD.role, 'occurred_on', OLD.occurred_on, 'amount_cents', OLD.amount_cents, 'description', OLD.description, 'created_at', OLD.created_at, 'uid', OLD.uid), NULL);
END;
CREATE TRIGGER sync_loan_items_insert AFTER INSERT ON loan_items BEGIN
    INSERT INTO sync_changes (table_name, row_id, remote) VALUES ('loan_items', NEW.id, (SELECT COALESCE(MAX(remote), 0) FROM operations WHERE is_open = 1));
END;
CREATE TRIGGER sync_loan_items_update AFTER UPDATE ON loan_items WHEN OLD.uid IS NOT NULL BEGIN
    INSERT INTO sync_changes (table_name, row_id, remote) VALUES ('loan_items', NEW.id, (SELECT COALESCE(MAX(remote), 0) FROM operations WHERE is_open = 1));
END;
CREATE TRIGGER sync_loan_items_delete AFTER DELETE ON loan_items BEGIN
    INSERT INTO sync_changes (table_name, row_id, uid, deleted, remote)
    VALUES ('loan_items', OLD.id, OLD.uid, 1, (SELECT COALESCE(MAX(remote), 0) FROM operations WHERE is_open = 1));
END;

-- Zmiana produktu lub tagu to zmiana transakcji, do której należy.

CREATE TRIGGER sync_products_insert AFTER INSERT ON products BEGIN
    INSERT INTO sync_changes (table_name, row_id, remote) VALUES ('transactions', NEW.transaction_id, (SELECT COALESCE(MAX(remote), 0) FROM operations WHERE is_open = 1));
END;
CREATE TRIGGER sync_products_update AFTER UPDATE ON products BEGIN
    INSERT INTO sync_changes (table_name, row_id, remote) VALUES ('transactions', NEW.transaction_id, (SELECT COALESCE(MAX(remote), 0) FROM operations WHERE is_open = 1));
END;
CREATE TRIGGER sync_products_delete AFTER DELETE ON products BEGIN
    INSERT INTO sync_changes (table_name, row_id, remote) VALUES ('transactions', OLD.transaction_id, (SELECT COALESCE(MAX(remote), 0) FROM operations WHERE is_open = 1));
END;
CREATE TRIGGER sync_transaction_tags_insert AFTER INSERT ON transaction_tags BEGIN
    INSERT INTO sync_changes (table_name, row_id, remote) VALUES ('transactions', NEW.transaction_id, (SELECT COALESCE(MAX(remote), 0) FROM operations WHERE is_open = 1));
END;
CREATE TRIGGER sync_transaction_tags_update AFTER UPDATE ON transaction_tags BEGIN
    INSERT INTO sync_changes (table_name, row_id, remote) VALUES ('transactions', NEW.transaction_id, (SELECT COALESCE(MAX(remote), 0) FROM operations WHERE is_open = 1));
END;
CREATE TRIGGER sync_transaction_tags_delete AFTER DELETE ON transaction_tags BEGIN
    INSERT INTO sync_changes (table_name, row_id, remote) VALUES ('transactions', OLD.transaction_id, (SELECT COALESCE(MAX(remote), 0) FROM operations WHERE is_open = 1));
END;
CREATE TRIGGER sync_recurring_products_insert AFTER INSERT ON recurring_products BEGIN
    INSERT INTO sync_changes (table_name, row_id, remote) VALUES ('recurring_transactions', NEW.recurring_id, (SELECT COALESCE(MAX(remote), 0) FROM operations WHERE is_open = 1));
END;
CREATE TRIGGER sync_recurring_products_update AFTER UPDATE ON recurring_products BEGIN
    INSERT INTO sync_changes (table_name, row_id, remote) VALUES ('recurring_transactions', NEW.recurring_id, (SELECT COALESCE(MAX(remote), 0) FROM operations WHERE is_open = 1));
END;
CREATE TRIGGER sync_recurring_products_delete AFTER DELETE ON recurring_products BEGIN
    INSERT INTO sync_changes (table_name, row_id, remote) VALUES ('recurring_transactions', OLD.recurring_id, (SELECT COALESCE(MAX(remote), 0) FROM operations WHERE is_open = 1));
END;

-- Zmiany sprzed włączenia synchronizacji niczego nie zmieniają: dane trafiają na drugie
-- urządzenie w całości, jako kopia bazy.
DELETE FROM sync_changes;

-- Pliki zmian innych urządzeń już wczytane do tej bazy, a także własne wysłane pliki.
CREATE TABLE sync_applied (
    name TEXT PRIMARY KEY
) WITHOUT ROWID;
