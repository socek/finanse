-- Transakcje „do wypełnienia”: dodane z telefonu (np. z powiadomienia banku) bez kategorii
-- i szczegółów, do uzupełnienia później na komputerze. Zapis transakcji zdejmuje znacznik.
-- Kolumna jest też w dzienniku zmian, więc cofnięcie przywraca znacznik.

ALTER TABLE transactions ADD COLUMN to_complete INTEGER NOT NULL DEFAULT 0;

DROP TRIGGER log_transactions_insert;
DROP TRIGGER log_transactions_update;
DROP TRIGGER log_transactions_delete;
CREATE TRIGGER log_transactions_insert AFTER INSERT ON transactions BEGIN
    INSERT INTO change_log (operation_id, table_name, row_id, action, old_values, new_values)
    VALUES ((SELECT id FROM operations WHERE is_open = 1), 'transactions', NEW.id, 'insert', NULL, json_object('id', NEW.id, 'wallet_id', NEW.wallet_id, 'kind', NEW.kind, 'occurred_on', NEW.occurred_on, 'description', NEW.description, 'created_at', NEW.created_at, 'import_hash', NEW.import_hash, 'to_complete', NEW.to_complete, 'uid', NEW.uid));
END;
CREATE TRIGGER log_transactions_update AFTER UPDATE ON transactions
WHEN OLD.id IS NOT NEW.id OR OLD.wallet_id IS NOT NEW.wallet_id OR OLD.kind IS NOT NEW.kind OR OLD.occurred_on IS NOT NEW.occurred_on OR OLD.description IS NOT NEW.description OR OLD.created_at IS NOT NEW.created_at OR OLD.import_hash IS NOT NEW.import_hash OR OLD.to_complete IS NOT NEW.to_complete BEGIN
    INSERT INTO change_log (operation_id, table_name, row_id, action, old_values, new_values)
    VALUES ((SELECT id FROM operations WHERE is_open = 1), 'transactions', NEW.id, 'update', json_object('id', OLD.id, 'wallet_id', OLD.wallet_id, 'kind', OLD.kind, 'occurred_on', OLD.occurred_on, 'description', OLD.description, 'created_at', OLD.created_at, 'import_hash', OLD.import_hash, 'to_complete', OLD.to_complete, 'uid', OLD.uid), json_object('id', NEW.id, 'wallet_id', NEW.wallet_id, 'kind', NEW.kind, 'occurred_on', NEW.occurred_on, 'description', NEW.description, 'created_at', NEW.created_at, 'import_hash', NEW.import_hash, 'to_complete', NEW.to_complete, 'uid', NEW.uid));
END;
CREATE TRIGGER log_transactions_delete AFTER DELETE ON transactions BEGIN
    INSERT INTO change_log (operation_id, table_name, row_id, action, old_values, new_values)
    VALUES ((SELECT id FROM operations WHERE is_open = 1), 'transactions', OLD.id, 'delete', json_object('id', OLD.id, 'wallet_id', OLD.wallet_id, 'kind', OLD.kind, 'occurred_on', OLD.occurred_on, 'description', OLD.description, 'created_at', OLD.created_at, 'import_hash', OLD.import_hash, 'to_complete', OLD.to_complete, 'uid', OLD.uid), NULL);
END;
