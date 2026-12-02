"""Synchronizacja danych między urządzeniami przez pliki zmian.

Każde urządzenie zapisuje własne zmiany do plików `changes-…json`, a pliki innych urządzeń
wczytuje u siebie. Pliki przenosi transport, np. folder na Google Drive (gdrive.py).

- Wiersze mają globalny `uid`; klucze obce w plikach to uid wierszy, a nie lokalne id.
- Transakcja z produktami i tagami oraz transakcja cykliczna z produktami to jedna całość.
- Przy zmianie tego samego wiersza na dwóch urządzeniach wygrywa późniejsza zmiana
  (wersja to czas zmiany i urządzenie). Usunięcie też jest zmianą z wersją.
- Zmiany wczytane z innych urządzeń nie wracają do nich, bo ich operacja ma remote = 1.
- Drugie urządzenie zaczyna od kopii bazy pierwszego (`snapshot-…db`), a potem wczytuje
  tylko pliki zmian, których ta kopia jeszcze nie zawierała.

Ta sama logika jest w aplikacji na Androida (android/…/data/Sync.kt); zmiana formatu plików
wymaga zmiany w obu miejscach.
"""

import json
import re
import sqlite3
import uuid
from datetime import datetime, timezone
from importlib import resources
from pathlib import Path

from .errors import ValidationError

FORMAT = 1
CHANGES_NAME = re.compile(r"changes-([0-9]{8}T[0-9]{9})-([0-9a-f]{32})-([0-9]{6})\.json")
SNAPSHOT_NAME = re.compile(r"snapshot-([0-9]{8}T[0-9]{9})-([0-9a-f]{32})\.db")
MAX_PASSES = 5


class SyncError(Exception):
    """Błąd synchronizacji z opisem dla użytkownika."""


class MissingReference(Exception):
    """Wiersz odwołuje się do wiersza, którego jeszcze nie ma; spróbujemy później."""


def spec():
    text = resources.files(__package__).joinpath("sync_spec.json").read_text("utf-8")
    return json.loads(text)["tables"]


SPEC = spec()


def _now():
    """Czas w formacie wersji, zgodnym z sync_changes.changed_at."""
    return datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%S.%f")[:-3] + "Z"


def _stamp(now):
    """Znacznik czasu do nazw plików, np. 20261202T182118429 dla 2026-12-02T18:21:18.429Z."""
    return re.sub(r"[^0-9T]", "", now)[:18]


# Stan synchronizacji w bazie


def meta(db, key, default=None):
    row = db.execute("SELECT value FROM sync_meta WHERE key = ?", (key,)).fetchone()
    return row[0] if row else default


def set_meta(db, key, value):
    """Wywoływać wewnątrz `with db:`; None usuwa klucz."""
    if value is None:
        db.execute("DELETE FROM sync_meta WHERE key = ?", (key,))
    else:
        db.execute(
            "INSERT INTO sync_meta (key, value) VALUES (?, ?)"
            " ON CONFLICT (key) DO UPDATE SET value = excluded.value",
            (key, str(value)),
        )


def device_id(db):
    """Identyfikator tej bazy na tym urządzeniu; powstaje przy pierwszym użyciu."""
    value = meta(db, "device_id")
    if value is None:
        value = uuid.uuid4().hex
        with db:
            set_meta(db, "device_id", value)
    return value


def group(db):
    """Nazwa kopii bazy, od której zaczęła się synchronizacja tej bazy, albo None."""
    return meta(db, "group")


# Wiersze w postaci do pliku


def _columns(db, table):
    return [row[1] for row in db.execute(f"PRAGMA table_info({table})") if row[1] not in ("id", "uid")]


def _uid_of(db, table, row_id):
    if row_id is None:
        return None
    row = db.execute(f"SELECT uid FROM {table} WHERE id = ?", (row_id,)).fetchone()
    return row[0] if row else None


def _id_of(db, table, uid):
    if uid is None:
        return None
    row = db.execute(f"SELECT id FROM {table} WHERE uid = ?", (uid,)).fetchone()
    return row[0] if row else None


def _values(db, row, columns, refs):
    values = {}
    for column in columns:
        value = row[column]
        values[column] = _uid_of(db, refs[column], value) if column in refs else value
    return values


def row_payload(db, table, row_id):
    """Wiersz z uid zamiast kluczy obcych, razem z wierszami podrzędnymi; None, gdy go nie ma."""
    table_spec = SPEC[table]
    row = db.execute(f"SELECT * FROM {table} WHERE id = ?", (row_id,)).fetchone()
    if row is None:
        return None
    payload = _values(db, row, _columns(db, table), table_spec.get("refs", {}))
    for child, child_spec in table_spec.get("children", {}).items():
        columns = [c for c in _columns(db, child) if c != child_spec["parent"]]
        payload[child] = [
            _values(db, child_row, columns, child_spec.get("refs", {}))
            for child_row in db.execute(
                f"SELECT * FROM {child} WHERE {child_spec['parent']} = ?"
                f" ORDER BY {child_spec['order']}",
                (row_id,),
            )
        ]
    return payload


# Wysyłanie własnych zmian


def prepare_changes(db):
    """Zapisuje nowe lokalne zmiany jako plik w sync_outbox; zwraca jego nazwę albo None.

    Kolejność operacji w pliku to kolejność pierwszej zmiany wiersza, więc rodzic, np.
    portfel, jest przed transakcją, która do niego należy.
    """
    device = device_id(db)
    cursor = int(meta(db, "export_cursor", 0))
    changes = db.execute(
        "SELECT id, table_name, row_id, uid, deleted, remote, changed_at FROM sync_changes"
        " WHERE id > ? ORDER BY id",
        (cursor,),
    ).fetchall()
    if not changes:
        return None
    last_id = changes[-1]["id"]

    upserts = {}  # (tabela, id, pokolenie) -> [pozycja, czas]
    deletes = {}  # (tabela, uid) -> [pozycja, czas]
    generation = {}  # lokalne id po usunięciu może trafić do nowego wiersza
    for position, change in enumerate(changes):
        if change["remote"] or change["table_name"] not in SPEC:
            continue
        table, row_id = change["table_name"], change["row_id"]
        if change["deleted"]:
            if change["uid"]:
                deletes[(table, change["uid"])] = [position, change["changed_at"]]
            generation[(table, row_id)] = generation.get((table, row_id), 0) + 1
            continue
        key = (table, row_id, generation.get((table, row_id), 0))
        if key in upserts:
            upserts[key][1] = change["changed_at"]
        else:
            upserts[key] = [position, change["changed_at"]]

    ops = []
    for (table, row_id, gen), (position, changed_at) in upserts.items():
        if gen != generation.get((table, row_id), 0):
            continue  # ten wiersz potem usunięto
        uid = _uid_of(db, table, row_id)
        payload = row_payload(db, table, row_id)
        if uid is None or payload is None:
            continue
        ops.append((position, {"t": table, "uid": uid, "v": f"{changed_at}|{device}", "row": payload}))
    for (table, uid), (position, changed_at) in deletes.items():
        if _id_of(db, table, uid) is not None:
            continue  # wiersz wrócił, np. po cofnięciu przywróceniem
        ops.append((position, {"t": table, "uid": uid, "v": f"{changed_at}|{device}", "d": 1}))
    ops = [op for _position, op in sorted(ops, key=lambda item: item[0])]

    with db:
        if ops:
            now = _now()
            seq = int(meta(db, "seq", 0)) + 1
            name = f"changes-{_stamp(now)}-{device}-{seq:06d}.json"
            document = {
                "format": FORMAT,
                "device": device,
                "seq": seq,
                "schema": db.execute("PRAGMA user_version").fetchone()[0],
                "created_at": now,
                "ops": ops,
            }
            for op in ops:
                _set_version(db, op["t"], op["uid"], op["v"])
            db.execute(
                "INSERT INTO sync_outbox (name, payload) VALUES (?, ?)",
                (name, json.dumps(document, ensure_ascii=False, separators=(",", ":"))),
            )
            db.execute("INSERT OR IGNORE INTO sync_applied (name) VALUES (?)", (name,))
            set_meta(db, "seq", seq)
        else:
            name = None
        set_meta(db, "export_cursor", last_id)
        db.execute("DELETE FROM sync_changes WHERE id <= ?", (last_id,))
    return name


def outbox(db):
    return db.execute("SELECT name, payload FROM sync_outbox ORDER BY name").fetchall()


def sent(db, name):
    with db:
        db.execute("DELETE FROM sync_outbox WHERE name = ?", (name,))


# Wczytywanie zmian innych urządzeń


def _version(db, table, uid):
    row = db.execute(
        "SELECT version FROM sync_versions WHERE table_name = ? AND uid = ?", (table, uid)
    ).fetchone()
    return row[0] if row else ""


def _set_version(db, table, uid, version):
    db.execute(
        "INSERT INTO sync_versions (table_name, uid, version) VALUES (?, ?, ?)"
        " ON CONFLICT (table_name, uid) DO UPDATE SET version = excluded.version",
        (table, uid, version),
    )


def _local_version(db, table, uid):
    """Wersja wiersza w tej bazie, z lokalnymi zmianami jeszcze niezapisanymi do pliku."""
    version = _version(db, table, uid)
    row_id = _id_of(db, table, uid)
    pending = db.execute(
        "SELECT MAX(changed_at) FROM sync_changes WHERE remote = 0 AND table_name = ?"
        " AND (row_id = ? OR uid = ?)",
        (table, row_id, uid),
    ).fetchone()[0]
    if pending:
        version = max(version, f"{pending}|{meta(db, 'device_id', '')}")
    return version


def _local_values(db, table, values, refs, notnull, strict=True):
    """Wartości z uid zamienionymi na lokalne id.

    Brak wymaganego wiersza zgłasza MissingReference, a bez `strict` zwraca None, np. dla
    tagu usuniętego na tym urządzeniu. Brak wiersza w kolumnie z NULL zostawia ją pustą.
    """
    local = {}
    for column, value in values.items():
        if column in refs and value is not None:
            row_id = _id_of(db, refs[column], value)
            if row_id is None and column in notnull:
                if strict:
                    raise MissingReference(f"{table}.{column}")
                return None
            value = row_id
        local[column] = value
    return local


def _table_info(db, table):
    info = list(db.execute(f"PRAGMA table_info({table})"))
    return {row[1] for row in info} - {"id", "uid"}, {row[1] for row in info if row[3]}


def _free_name(db, table, column, name):
    number = 2
    while db.execute(f"SELECT 1 FROM {table} WHERE {column} = ?", (f"{name} ({number})",)).fetchone():
        number += 1
    return f"{name} ({number})"


def _resolve_unique(db, table, uid, version, values):
    """Usuwa przeszkodę w unikalnej kolumnie; zwraca False, gdy przychodzący wiersz ma ustąpić.

    Te same reguły na obu urządzeniach dają ten sam wynik bez wysyłania dodatkowych zmian:
    przy nazwach numer dostaje wiersz o większym uid, w pozostałych zostaje nowsza wersja.
    """
    table_spec = SPEC[table]
    for columns in table_spec.get("unique", []):
        if any(values.get(column) is None for column in columns):
            continue
        where = " AND ".join(f"{column} = ?" for column in columns)
        other = db.execute(
            f"SELECT id, uid FROM {table} WHERE {where} AND uid IS NOT ?",
            (*(values[column] for column in columns), uid),
        ).fetchone()
        if other is None:
            continue
        rename = table_spec.get("rename")
        if rename and columns == [rename]:
            if uid > other["uid"]:
                values[rename] = _free_name(db, table, rename, values[rename])
            else:
                new_name = _free_name(db, table, rename, values[rename])
                db.execute(f"UPDATE {table} SET {rename} = ? WHERE id = ?", (new_name, other["id"]))
        elif version > _local_version(db, table, other["uid"]):
            db.execute(f"DELETE FROM {table} WHERE id = ?", (other["id"],))
        else:
            return False
    return True


def _apply_op(db, op, final=False):
    """Wczytuje jedną operację; zwraca False, gdy przegrała z nowszą zmianą w tej bazie.

    Brak wiersza, do którego odwołuje się wiersz podrzędny, np. tagu, odkłada operację na
    później; dopiero w ostatniej próbie (`final`) taki wiersz podrzędny jest pomijany.
    """
    table, uid, version = op["t"], op["uid"], op["v"]
    if table not in SPEC:
        return True
    if version <= _local_version(db, table, uid):
        return False
    row_id = _id_of(db, table, uid)
    if op.get("d"):
        if row_id is not None:
            db.execute(f"DELETE FROM {table} WHERE id = ?", (row_id,))
        _set_version(db, table, uid, version)
        return True

    table_spec = SPEC[table]
    columns, notnull = _table_info(db, table)
    payload = op["row"]
    values = _local_values(
        db, table, {key: value for key, value in payload.items() if key in columns},
        table_spec.get("refs", {}), notnull,
    )  # fmt: skip
    if not _resolve_unique(db, table, uid, version, values):
        _set_version(db, table, uid, version)
        if row_id is not None:
            db.execute(f"DELETE FROM {table} WHERE id = ?", (row_id,))
        return False
    names = list(values)
    if row_id is None:
        marks = ", ".join("?" * (len(names) + 1))
        row_id = db.execute(
            f"INSERT INTO {table} ({', '.join(names)}, uid) VALUES ({marks})",
            (*values.values(), uid),
        ).lastrowid
    elif names:
        assignments = ", ".join(f"{name} = ?" for name in names)
        db.execute(f"UPDATE {table} SET {assignments} WHERE id = ?", (*values.values(), row_id))

    for child, child_spec in table_spec.get("children", {}).items():
        if child not in payload:
            continue
        child_columns, child_notnull = _table_info(db, child)
        db.execute(f"DELETE FROM {child} WHERE {child_spec['parent']} = ?", (row_id,))
        for child_values in payload[child]:
            local = _local_values(
                db, child, {k: v for k, v in child_values.items() if k in child_columns},
                child_spec.get("refs", {}), child_notnull, strict=not final,
            )  # fmt: skip
            if local is None:
                continue  # np. tag usunięty na tym urządzeniu
            local[child_spec["parent"]] = row_id
            marks = ", ".join("?" * len(local))
            db.execute(
                f"INSERT OR IGNORE INTO {child} ({', '.join(local)}) VALUES ({marks})",
                tuple(local.values()),
            )
    _set_version(db, table, uid, version)
    return True


def apply_changes(db, document, name):
    """Wczytuje plik zmian innego urządzenia; zwraca listę ostrzeżeń dla użytkownika.

    Operację, której rodzic jeszcze nie istnieje, próbuje ponownie po pozostałych.
    """
    if document.get("format") != FORMAT:
        raise SyncError(f"Plik {name} ma nieznany format. Zaktualizuj aplikację.")
    schema = db.execute("PRAGMA user_version").fetchone()[0]
    if document.get("schema", 0) > schema:
        raise SyncError(
            f"Plik {name} pochodzi z nowszej wersji aplikacji. Zaktualizuj aplikację na tym urządzeniu."
        )
    warnings = []

    def run(ops, final):
        """Wczytuje operacje; zwraca te, które czekają na brakujące wiersze."""
        deferred = []
        for op in ops:
            db.execute("SAVEPOINT sync_op")
            try:
                _apply_op(db, op, final)
            except MissingReference:
                db.execute("ROLLBACK TO sync_op")
                deferred.append(op)
            except sqlite3.Error as error:
                db.execute("ROLLBACK TO sync_op")
                warnings.append(f"Pominięto zmianę w {op.get('t')}: {error}")
            db.execute("RELEASE sync_op")
        return deferred

    pending = list(document.get("ops", []))
    with db:
        db.execute("UPDATE operations SET remote = 1 WHERE is_open = 1")
        for _ in range(MAX_PASSES):
            deferred = run(pending, final=False)
            progress = len(deferred) < len(pending)
            pending = deferred
            if not pending or not progress:
                break
        for op in run(pending, final=True):
            warnings.append(
                f"Pominięto zmianę w {op.get('t')}: brakuje powiązanego wiersza,"
                " np. usuniętego portfela."
            )
        db.execute("INSERT OR IGNORE INTO sync_applied (name) VALUES (?)", (name,))
    return warnings


def is_applied(db, name):
    return db.execute("SELECT 1 FROM sync_applied WHERE name = ?", (name,)).fetchone() is not None


def pending_remote(db, names):
    """Nazwy plików zmian innych urządzeń do wczytania, w kolejności ich powstania."""
    own = device_id(db)
    files = []
    for name in names:
        match = CHANGES_NAME.fullmatch(name)
        if match and match.group(2) != own and not is_applied(db, name):
            files.append((match.group(1), match.group(2), match.group(3), name))
    return [item[3] for item in sorted(files)]


# Kopia bazy na początek synchronizacji


def snapshot_name(db):
    return f"snapshot-{_stamp(_now())}-{device_id(db)}.db"


def make_snapshot(db, target, name):
    """Kopia bazy, od której zaczyna synchronizacja; zawiera wszystkie dotychczasowe zmiany.

    Niewysłane pliki zmian są już w kopii, więc nie trzeba ich wysyłać.
    """
    prepare_changes(db)
    with db:
        set_meta(db, "group", name)
        db.execute("DELETE FROM sync_outbox")
    db.execute("VACUUM INTO ?", (str(target),))
    copy = sqlite3.connect(target)
    try:
        with copy:
            copy.execute("DELETE FROM sync_outbox")
    finally:
        copy.close()


def joined_snapshot(db):
    """Po wczytaniu kopii innego urządzenia: nowe urządzenie z czystym stanem wysyłki.

    Kopia zawiera listę plików, które urządzenie źródłowe już miało, więc te pliki się
    nie powtórzą. Wywoływać na bazie, która właśnie zastąpiła się kopią.
    """
    with db:
        set_meta(db, "device_id", uuid.uuid4().hex)
        set_meta(db, "seq", 0)
        last = db.execute("SELECT COALESCE(MAX(id), 0) FROM sync_changes").fetchone()[0]
        set_meta(db, "export_cursor", last)
        db.execute("DELETE FROM sync_changes")
        db.execute("DELETE FROM sync_outbox")


def leave(db):
    """Kończy synchronizację tej bazy; dane zostają."""
    with db:
        set_meta(db, "group", None)
        db.execute("DELETE FROM sync_outbox")


# Cała synchronizacja z transportem


def synchronize(db, transport):
    """Wysyła własne zmiany i wczytuje cudze. Zwraca (wysłane, wczytane, ostrzeżenia).

    `transport` ma metody: list() -> nazwy plików, download(name) -> bytes,
    upload(name, bytes) i delete(name). Bez dołączenia do synchronizacji zgłasza SyncError.
    """
    names = transport.list()
    current = group(db)
    if current is None or current not in names:
        raise SyncError("Ta baza nie jest połączona z synchronizacją na Dysku.")
    prepare_changes(db)
    sent_count = 0
    for name, payload in outbox(db):
        transport.upload(name, payload.encode("utf-8"))
        sent(db, name)
        sent_count += 1
    warnings = []
    received = 0
    for name in pending_remote(db, names):
        try:
            document = json.loads(transport.download(name).decode("utf-8"))
        except ValueError as error:
            raise SyncError(f"Plik {name} jest uszkodzony: {error}") from error
        warnings += apply_changes(db, document, name)
        received += 1
    with db:
        set_meta(db, "last_sync", datetime.now().strftime("%Y-%m-%d %H:%M"))
    return sent_count, received, warnings


def latest_snapshot(names):
    snapshots = sorted(name for name in names if SNAPSHOT_NAME.fullmatch(name))
    return snapshots[-1] if snapshots else None


def start(db, transport, workdir):
    """Pierwsze urządzenie: wysyła kopię bazy, od której zaczną inne. Zwraca jej nazwę."""
    # Pliki poprzedniej synchronizacji nie pasują do nowej kopii.
    for old in transport.list():
        if CHANGES_NAME.fullmatch(old) or SNAPSHOT_NAME.fullmatch(old):
            transport.delete(old)
    name = snapshot_name(db)
    target = Path(workdir) / name
    make_snapshot(db, target, name)
    transport.upload(name, target.read_bytes())
    return name


def join(db, transport, workdir, restore):
    """Kolejne urządzenie: zastępuje bazę najnowszą kopią z Dysku i od niej synchronizuje.

    `restore(path)` podmienia zawartość bazy plikiem (db.restore_backup na komputerze).
    """
    name = latest_snapshot(transport.list())
    if name is None:
        raise SyncError("Na Dysku nie ma jeszcze kopii do synchronizacji.")
    target = Path(workdir) / name
    target.write_bytes(transport.download(name))
    try:
        restore(target)
    except ValidationError as error:
        raise SyncError("; ".join(error.errors)) from error
    joined_snapshot(db)
    return name
