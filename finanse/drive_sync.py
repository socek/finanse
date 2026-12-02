"""Synchronizacja przez Google Drive na osobnym połączeniu z bazą, do uruchamiania w tle."""

import tempfile

from . import gdrive
from .db import connect, restore_backup
from .sync import SyncError, group, join, latest_snapshot, leave, meta, start, synchronize


def _run(database, action):
    db = connect(str(database))
    try:
        return action(db)
    except SyncError as error:
        raise gdrive.DriveError(str(error)) from error
    finally:
        db.close()


def status(database):
    """(połączona z synchronizacją, czas ostatniej synchronizacji)."""
    return _run(database, lambda db: (group(db) is not None, meta(db, "last_sync")))


def sync_now(database, http=None):
    """Wysyła i wczytuje zmiany; zwraca (wysłane, wczytane, ostrzeżenia)."""
    def action(db):
        if group(db) is None:
            raise SyncError("Synchronizacja nie jest włączona.")
        folder = gdrive.SyncFolder.open(database, http)
        names = folder.list()
        if group(db) not in names:
            latest = latest_snapshot(names)
            raise SyncError(
                "Synchronizację na Dysku zaczęto od nowa na innym urządzeniu. Dołącz ponownie,"
                " żeby pobrać jej dane." if latest else
                "Na Dysku nie ma już danych synchronizacji. Włącz ją ponownie."
            )
        return synchronize(db, folder)

    return _run(database, action)


def start_now(database, http=None):
    """Zaczyna synchronizację od danych tej bazy; inne urządzenia muszą dołączyć."""
    def action(db):
        folder = gdrive.SyncFolder.open(database, http)
        with tempfile.TemporaryDirectory(prefix="finanse-sync-") as workdir:
            return start(db, folder, workdir)

    return _run(database, action)


def join_now(database, http=None):
    """Zastępuje dane tej bazy danymi z Dysku i od nich synchronizuje."""
    def action(db):
        folder = gdrive.SyncFolder.open(database, http)
        with tempfile.TemporaryDirectory(prefix="finanse-sync-") as workdir:
            name = join(db, folder, workdir, lambda path: restore_backup(db, path))
        synchronize(db, folder)
        return name

    return _run(database, action)


def stop(database):
    _run(database, leave)
