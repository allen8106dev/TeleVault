"""Run the actual scoped People upload-evidence SQL against the exported Room schema."""
import json
import re
import sqlite3
from pathlib import Path

root = Path(__file__).resolve().parents[1]
schema = json.loads((root / "app/schemas/com.allen.televault.data.local.VaultDatabase/9.json").read_text(encoding="utf-8"))["database"]
source = (root / "app/src/main/java/com/allen/televault/data/local/VaultDatabase.kt").read_text(encoding="utf-8")
query = re.search(r'@Query\("([^"\n]+)"\)\s*suspend fun completedPeopleUploads', source).group(1)
db = sqlite3.connect(":memory:")
for entity in schema["entities"]:
    db.execute(entity["createSql"].replace("${TABLE_NAME}", entity["tableName"]))
    for index in entity.get("indices", []):
        db.execute(index["createSql"].replace("${TABLE_NAME}", entity["tableName"]))

def insert(table, **values):
    row = {}
    for _, name, kind, required, default, _ in db.execute(f"PRAGMA table_info({table})"):
        row[name] = values.get(name, None if not required else ("" if kind == "TEXT" else 0))
    columns = ",".join(f"`{name}`" for name in row)
    placeholders = ",".join("?" for _ in row)
    db.execute(f"INSERT INTO {table} ({columns}) VALUES ({placeholders})", list(row.values()))

insert("cloud_files", key="7:-100:123", id="photo", accountId=7, chatId=-100, messageId=123, size=42, sha256="ab" * 32)
base = dict(accountId=7, chatId=-100, direction="UPLOAD", state="COMPLETED", cloudKey="7:-100:123", sha256="ab" * 32, totalBytes=42)
insert("transfers", id="valid", **base)
for identity, overrides in {
    "queued": {"state": "QUEUED"}, "failed": {"state": "FAILED"},
    "download": {"direction": "DOWNLOAD"}, "account": {"accountId": 8},
    "chat": {"chatId": -200}, "size": {"totalBytes": 43}, "hash": {"sha256": "cd" * 32},
    "missing": {"cloudKey": "missing"},
}.items():
    insert("transfers", id=identity, **(base | overrides))
for account, chat, expected in [(7, -100, ["valid"]), (8, -100, []), (7, -200, [])]:
    result = db.execute(query, dict(account=account, chat=chat))
    names = [column[0] for column in result.description]
    ids = [row[names.index("id")] for row in result]
    assert ids == expected, (account, chat, ids)
print("People discovery SQL: matching completed uploads only; account, destination, hash, size, direction and state checks passed.")
