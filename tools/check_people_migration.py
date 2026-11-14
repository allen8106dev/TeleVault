"""Compare the executed 8->9 migration with Room's exported v9 schema on host SQLite."""
import json
from pathlib import Path
import re
import sqlite3

root = Path(__file__).resolve().parents[1]
schemas = root / "app/schemas/com.allen.televault.data.local.VaultDatabase"

def create(version):
    database = sqlite3.connect(":memory:")
    schema = json.loads((schemas / f"{version}.json").read_text())["database"]
    for entity in schema["entities"]:
        database.execute(entity["createSql"].replace("${TABLE_NAME}", entity["tableName"]))
        for index in entity.get("indices", []):
            database.execute(index["createSql"].replace("${TABLE_NAME}", entity["tableName"]))
    return database, schema

old, _ = create(8)
fresh, schema = create(9)
old.execute("INSERT INTO cloud_files (`key`,id,accountId,chatId,messageId,telegramFileId,name,mimeType,size,createdAt,uploadedAt,sha256,folder,indexGeneration) VALUES ('7:-100:123','old',7,-100,123,1,'old.jpg','image/jpeg',42,100,200,NULL,'','old')")
old.execute("INSERT INTO transfers (id,accountId,chatId,direction,state,name,sourceUri,mimeType,totalBytes,transferredBytes,createdAt,originalCreatedAt) VALUES ('transfer',7,-100,'UPLOAD','COMPLETED','old.jpg','content://media/1','image/jpeg',42,42,200,100)")
source = (root / "app/src/main/java/com/allen/televault/data/local/VaultDatabase.kt").read_text(encoding="utf-8")
body = source.split("val MIGRATION_8_9", 1)[1].split("val MIGRATION_1_2", 1)[0]
statements = re.findall(r'db\.execSQL\("([^"]+)"\)', body)
assert len(statements) == 7
for statement in statements:
    old.execute(statement)
for entity in schema["entities"]:
    table = entity["tableName"]
    for pragma in ("table_info", "index_list", "foreign_key_list"):
        assert old.execute(f"PRAGMA {pragma}('{table}')").fetchall() == fresh.execute(f"PRAGMA {pragma}('{table}')").fetchall(), (table, pragma)
assert old.execute("SELECT id,name FROM cloud_files").fetchall() == [("old", "old.jpg")]
assert old.execute("SELECT state,transferredBytes FROM transfers").fetchall() == [("COMPLETED",42)]
assert old.execute("SELECT count(*) FROM face_samples").fetchone()[0] == 0
print("8->9 SQL migration matches all Room v9 tables and preserves existing file/transfer records.")
