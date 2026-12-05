"""Check generated Room 7 schema and preservation of Room 6 data with SQLite.

This is a host-side structural check, not an Android instrumentation test.
Run from the repository root after Room generated app/schemas/.../7.json.
"""

import json
import sqlite3
from pathlib import Path


def check():
    schemas = Path("app/schemas/io.nekohasekai.sagernet.database.SagerDatabase")
    old = json.loads((schemas / "6.json").read_text(encoding="utf-8"))["database"]
    new = json.loads((schemas / "7.json").read_text(encoding="utf-8"))["database"]
    assert old["version"] == 6 and new["version"] == 7
    old_tables = {e["tableName"]: e for e in old["entities"]}
    new_tables = {e["tableName"]: e for e in new["entities"]}
    assert old_tables.keys() == new_tables.keys(), "Existing tables changed"
    expected = {
        "fieldPath": "tunnelBean",
        "columnName": "tunnelBean",
        "affinity": "BLOB",
        "notNull": False,
    }
    for name, before in old_tables.items():
        after = new_tables[name]
        fields = [f for f in after["fields"] if f["columnName"] != "tunnelBean"]
        assert fields == before["fields"], f"Existing columns changed: {name}"
        additions = [f for f in after["fields"] if f["columnName"] == "tunnelBean"]
        assert additions == ([expected] if name == "proxy_entities" else [])
        for key in ("primaryKey", "indices", "foreignKeys"):
            assert before[key] == after[key], f"{name}: {key} changed"

    with sqlite3.connect(":memory:") as database:
        for name, entity in old_tables.items():
            database.execute(entity["createSql"].replace("${TABLE_NAME}", name))
            values = []
            for field in entity["fields"]:
                affinity = field["affinity"]
                values.append(
                    1 if affinity == "INTEGER"
                    else b"\x00\xffexisting-profile\x80" if affinity == "BLOB"
                    else "existing user value"
                )
            database.execute(
                f'INSERT INTO "{name}" VALUES ({",".join("?" for _ in values)})',
                values,
            )
        snapshots = {
            name: database.execute(f'SELECT * FROM "{name}"').fetchall()
            for name in old_tables
        }
        database.execute("ALTER TABLE `proxy_entities` ADD COLUMN `tunnelBean` BLOB")
        for name, entity in old_tables.items():
            columns = ",".join(f'"{f["columnName"]}"' for f in entity["fields"])
            assert database.execute(
                f'SELECT {columns} FROM "{name}"'
            ).fetchall() == snapshots[name], f"Data changed: {name}"
        assert database.execute(
            "SELECT tunnelBean FROM proxy_entities"
        ).fetchone() == (None,)

        # Compare the migrated table layout against a freshly created v7 DB.
        with sqlite3.connect(":memory:") as fresh:
            for name, entity in new_tables.items():
                fresh.execute(entity["createSql"].replace("${TABLE_NAME}", name))
                assert database.execute(
                    f'PRAGMA table_info("{name}")'
                ).fetchall() == fresh.execute(
                    f'PRAGMA table_info("{name}")'
                ).fetchall(), f"Migration layout differs from v7: {name}"
    print("Room 6->7: only nullable tunnelBean added; existing data preserved")


def check_route_profiles():
    schemas = Path("app/schemas/io.nekohasekai.sagernet.database.SagerDatabase")
    old, new = (
        {entity["tableName"]: entity for entity in json.loads(
            (schemas / f"{version}.json").read_text(encoding="utf-8")
        )["database"]["entities"]}
        for version in (7, 8)
    )
    assert new.keys() == old.keys() | {"route_profiles"}
    for name in old.keys() - {"rules"}:
        assert old[name] == new[name]
    with sqlite3.connect(":memory:") as migrated, sqlite3.connect(":memory:") as fresh:
        migrated.execute(old["rules"]["createSql"].replace("${TABLE_NAME}", "rules"))
        row = tuple(
            17 if field["affinity"] == "INTEGER" else "existing rule"
            for field in old["rules"]["fields"]
        )
        placeholders = ",".join("?" for _ in row)
        migrated.execute(f"INSERT INTO rules VALUES ({placeholders})", row)
        migrated.execute("ALTER TABLE rules ADD COLUMN routeProfileId INTEGER NOT NULL DEFAULT 1")
        migrated.execute(new["route_profiles"]["createSql"].replace("${TABLE_NAME}", "route_profiles"))
        for name in ("rules", "route_profiles"):
            fresh.execute(new[name]["createSql"].replace("${TABLE_NAME}", name))
            assert migrated.execute(f"PRAGMA table_info({name})").fetchall() == (
                fresh.execute(f"PRAGMA table_info({name})").fetchall()
            )
        assert migrated.execute("SELECT * FROM rules WHERE routeProfileId = 1").fetchone() == row + (1,)
        assert migrated.execute("SELECT * FROM rules WHERE routeProfileId <> 1").fetchall() == []
    print("Room 7->8: existing rules preserved under the default routing profile")


if __name__ == "__main__":
    check()
    check_route_profiles()
