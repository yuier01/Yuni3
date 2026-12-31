#!/usr/bin/env python3
"""Copy one Yuni3 SQLite snapshot into an already migrated MySQL database.

The target schema is owned by Flyway (V1__baseline.sql). This tool never
creates tables. It preserves explicit ids and sqlite_sequence watermarks, and
validates row counts, null counts, id ranges and full-field SHA-256 digests
inside one MySQL transaction.

This file is intended to run on the operator workstation. It prints only
aggregate metadata and stable digests, never message bodies or credentials.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import sqlite3
import sys
from pathlib import Path
from typing import Any, Iterable

try:
    import pymysql
except ImportError as exc:  # pragma: no cover - operator environment guard
    raise SystemExit("缺少 PyMySQL；请先安装 deploy/migration/requirements.txt") from exc


TABLES: dict[str, dict[str, str]] = {
    "daily_news_group_enable": {
        "id": "int",
        "groupId": "int",
        "black": "int",
        "white": "int",
    },
    "group_mc_server": {
        "id": "int",
        "group_id": "int",
        "server_name": "text",
        "server_addr": "text",
    },
    "group_plugin_ability": {
        "id": "int",
        "group_id": "int",
        "plugin_id": "text",
        "ability": "bool",
    },
    "group_user_plugin_permission": {
        "id": "int",
        "group_id": "int",
        "plugin_id": "text",
        "user_id": "int",
        "permission_level": "text",
    },
    "plugin_call": {
        "id": "int",
        "time_stamp": "int",
        "format_time": "text",
        "bot_id": "int",
        "message_id": "int",
        "to_log_str": "text",
        "sender_id": "int",
        "group_id": "int",
        "plugin_module": "text",
        "plugin_id": "text",
        "plugin_name": "text",
        "plugin_description": "text",
        "plugin_author": "text",
        "plugin_detector_type": "text",
        "plugin_function_type": "text",
        "icon": "text",
        "home_page": "text",
        "source_code_address": "text",
    },
    "receive_message": {
        "id": "int",
        "time_stamp": "int",
        "format_time": "text",
        "self_id": "int",
        "message_type": "text",
        "sub_type": "text",
        "message_id": "int",
        "sender_id": "int",
        "sender_name": "text",
        "role": "text",
        "to_log_str": "text",
        "raw_message": "text",
        "group_id": "int",
        "message_format": "text",
        "real_id": "int",
        "is_plain_text": "bool",
        "is_self_sent": "bool",
        "is_command": "bool",
        "message_segments": "text",
    },
    "user_steam_id": {
        "id": "int",
        "user_id": "int",
        "steam_id": "text",
    },
}


def quote_identifier(identifier: str) -> str:
    return "`" + identifier.replace("`", "``") + "`"


def encode_value(value: Any) -> bytes:
    if value is None:
        return b"N;"
    if isinstance(value, bool):
        raise ValueError("boolean value returned instead of MySQL integer")
    if isinstance(value, int):
        return b"I" + str(value).encode("ascii") + b";"
    if isinstance(value, str):
        encoded = value.encode("utf-8")
        return b"S" + str(len(encoded)).encode("ascii") + b":" + encoded + b";"
    if isinstance(value, (bytes, bytearray, memoryview)):
        encoded = bytes(value)
        return b"B" + str(len(encoded)).encode("ascii") + b":" + encoded + b";"
    raise ValueError(f"unsupported value type in digest: {type(value).__name__}")


def update_digest(digest: Any, row: tuple[Any, ...]) -> None:
    for value in row:
        digest.update(encode_value(value))
    digest.update(b"\x1e")


def normalize_row(row: Iterable[Any], kinds: list[str], table: str, row_id: Any) -> tuple[Any, ...]:
    normalized = []
    for value, kind in zip(row, kinds, strict=True):
        if value is None:
            normalized.append(None)
            continue
        if kind == "int" or kind == "bool":
            if isinstance(value, bool) or not isinstance(value, int):
                raise ValueError(
                    f"{table} id={row_id}: expected integer, got {type(value).__name__}"
                )
            if kind == "bool" and value not in (0, 1):
                raise ValueError(f"{table} id={row_id}: boolean column is not 0/1")
            normalized.append(int(value))
        elif kind == "text":
            if not isinstance(value, str):
                raise ValueError(
                    f"{table} id={row_id}: expected text, got {type(value).__name__}"
                )
            normalized.append(value)
        else:  # pragma: no cover - contract table above is static
            raise ValueError(f"unknown column kind {kind}")
    return tuple(normalized)


def open_source(path: Path) -> sqlite3.Connection:
    connection = sqlite3.connect(f"file:{path.resolve().as_posix()}?mode=ro", uri=True)
    connection.execute("PRAGMA query_only = ON")
    return connection


def open_target(args: argparse.Namespace) -> Any:
    if args.mysql_password_file:
        password = Path(args.mysql_password_file).read_text(encoding="utf-8").strip()
    else:
        password = os.environ.get("MYSQL_MIGRATOR_PASSWORD", "")
    if not password:
        raise SystemExit("缺少 MySQL 迁移密码：设置 MYSQL_MIGRATOR_PASSWORD 或传 --mysql-password-file")
    return pymysql.connect(
        host=args.mysql_host,
        port=args.mysql_port,
        user=args.mysql_user,
        password=password,
        database=args.mysql_database,
        charset="utf8mb4",
        autocommit=False,
        connect_timeout=10,
        read_timeout=120,
        write_timeout=120,
    )


def check_source_schema(source: sqlite3.Connection) -> None:
    for table, contract in TABLES.items():
        columns = [row[1] for row in source.execute(f"PRAGMA table_info({quote_identifier(table)})")]
        if columns != list(contract):
            raise SystemExit(
                f"SQLite 源表 {table} 的列与迁移契约不一致：源={columns}，期望={list(contract)}"
            )


def check_target_schema(target: Any) -> None:
    with target.cursor() as cursor:
        for table, contract in TABLES.items():
            cursor.execute(
                "SELECT column_name FROM information_schema.columns "
                "WHERE table_schema = DATABASE() AND table_name = %s "
                "ORDER BY ordinal_position",
                (table,),
            )
            columns = [row[0] for row in cursor.fetchall()]
            if [column.lower() for column in columns] != [column.lower() for column in contract]:
                raise SystemExit(
                    f"MySQL 目标表 {table} 的列与迁移契约不一致：目标={columns}，期望={list(contract)}"
                )
        cursor.execute(
            "SELECT COUNT(*) FROM flyway_schema_history WHERE success = 1"
        )
        if cursor.fetchone()[0] < 1:
            raise SystemExit("目标库没有成功的 Flyway 迁移记录，请先执行 V1__baseline.sql")


def read_source_stats(source: sqlite3.Connection) -> dict[str, dict[str, Any]]:
    stats: dict[str, dict[str, Any]] = {}
    for table, contract in TABLES.items():
        columns = list(contract)
        total, min_id, max_id = source.execute(
            f"SELECT COUNT(*), MIN({quote_identifier('id')}), MAX({quote_identifier('id')}) "
            f"FROM {quote_identifier(table)}"
        ).fetchone()
        null_counts = {}
        for column in columns:
            null_counts[column] = source.execute(
                f"SELECT COUNT(*) FROM {quote_identifier(table)} "
                f"WHERE {quote_identifier(column)} IS NULL"
            ).fetchone()[0]
        sequence_row = source.execute(
            "SELECT seq FROM sqlite_sequence WHERE name = ?", (table,)
        ).fetchone()
        sequence = sequence_row[0] if sequence_row else 0
        next_id = max((max_id or 0) + 1, sequence + 1, 1)
        stats[table] = {
            "rows": total,
            "min_id": min_id,
            "max_id": max_id,
            "sqlite_sequence": sequence,
            "next_auto_increment": next_id,
            "null_counts": null_counts,
        }
    return stats


def target_count(target: Any, table: str) -> int:
    with target.cursor() as cursor:
        cursor.execute(f"SELECT COUNT(*) FROM {quote_identifier(table)}")
        return int(cursor.fetchone()[0])


def read_target_digest_and_stats(target: Any, table: str, columns: list[str]) -> tuple[str, dict[str, int]]:
    digest = hashlib.sha256()
    selected = ", ".join(quote_identifier(column) for column in columns)
    count = 0
    null_counts = {column: 0 for column in columns}
    with target.cursor(pymysql.cursors.SSCursor) as cursor:
        cursor.execute(
            f"SELECT {selected} FROM {quote_identifier(table)} "
            f"ORDER BY {quote_identifier('id')}"
        )
        for row in cursor:
            update_digest(digest, row)
            count += 1
            for index, value in enumerate(row):
                if value is None:
                    null_counts[columns[index]] += 1
    return digest.hexdigest(), {"rows": count, "null_counts": null_counts}


def copy_source(
    source: sqlite3.Connection,
    target: Any,
    table: str,
    kinds: list[str],
    reset: bool,
    batch_size: int,
) -> tuple[str, dict[str, int]]:
    columns = list(TABLES[table])
    selected = ", ".join(quote_identifier(column) for column in columns)
    placeholders = ", ".join(["%s"] * len(columns))
    insert_sql = (
        f"INSERT INTO {quote_identifier(table)} ({selected}) VALUES ({placeholders})"
    )
    digest = hashlib.sha256()
    null_counts = {column: 0 for column in columns}
    row_count = 0
    with target.cursor() as cursor:
        if reset:
            cursor.execute(f"DELETE FROM {quote_identifier(table)}")
        elif target_count(target, table) > 0:
            raise SystemExit(
                f"目标表 {table} 非空；如需重建请明确传 --reset（会删除目标表现有数据）"
            )
    source_cursor = source.execute(
        f"SELECT {selected} FROM {quote_identifier(table)} "
        f"ORDER BY {quote_identifier('id')}"
    )
    with target.cursor() as cursor:
        while True:
            rows = source_cursor.fetchmany(batch_size)
            if not rows:
                break
            normalized = []
            for row in rows:
                row_id = row[columns.index("id")]
                normalized.append(normalize_row(row, kinds, table, row_id))
            for row in normalized:
                update_digest(digest, row)
                row_count += 1
                for index, value in enumerate(row):
                    if value is None:
                        null_counts[columns[index]] += 1
            cursor.executemany(insert_sql, normalized)
    return digest.hexdigest(), {"rows": row_count, "null_counts": null_counts}


def apply_auto_increment(target: Any, stats: dict[str, dict[str, Any]]) -> None:
    with target.cursor() as cursor:
        for table, table_stats in stats.items():
            cursor.execute(
                f"ALTER TABLE {quote_identifier(table)} AUTO_INCREMENT = "
                f"{int(table_stats['next_auto_increment'])}"
            )


def configured_batch_size(value: int) -> int:
    if value < 1 or value > 1000:
        raise SystemExit("--batch-size 必须在 1..1000 之间")
    return value


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--sqlite", required=True, type=Path, help="SQLite snapshot path")
    parser.add_argument("--mysql-host", default=os.environ.get("MYSQL_HOST", "127.0.0.1"))
    parser.add_argument("--mysql-port", type=int, default=int(os.environ.get("MYSQL_PORT", "3306")))
    parser.add_argument("--mysql-user", default=os.environ.get("MYSQL_MIGRATOR_USERNAME", "yuni3_migrator"))
    parser.add_argument("--mysql-password-file", help="Read password from a protected file")
    parser.add_argument("--mysql-database", default=os.environ.get("MYSQL_DATABASE", "yuni3"))
    parser.add_argument("--apply", action="store_true", help="Write to MySQL; without it only preflight")
    parser.add_argument("--reset", action="store_true", help="Delete target rows before a full import")
    parser.add_argument("--verify-only", action="store_true", help="Do not write; compare existing target with source")
    parser.add_argument("--batch-size", type=int, default=250)
    parser.add_argument("--expect-source-sha256", help="Fail unless the SQLite snapshot has this SHA-256")
    parser.add_argument("--json-report", type=Path, help="Optional aggregate-only report path")
    args = parser.parse_args()
    if args.apply and args.verify_only:
        parser.error("--apply 与 --verify-only 不能同时使用")
    if args.reset and not args.apply:
        parser.error("--reset 只能与 --apply 一起使用")
    return args


def main() -> int:
    args = parse_args()
    batch_size = configured_batch_size(args.batch_size)
    if not args.sqlite.is_file():
        raise SystemExit(f"SQLite 快照不存在: {args.sqlite}")
    snapshot_sha = hashlib.sha256(args.sqlite.read_bytes()).hexdigest()
    if args.expect_source_sha256 and snapshot_sha != args.expect_source_sha256.lower():
        raise SystemExit("SQLite 快照 SHA-256 与期望值不一致")

    source = open_source(args.sqlite)
    target = open_target(args)
    report: dict[str, Any] = {
        "mode": "verify" if args.verify_only else ("apply" if args.apply else "preflight"),
        "sqlite_snapshot_sha256": snapshot_sha,
        "tables": {},
    }
    try:
        check_source_schema(source)
        check_target_schema(target)
        stats = read_source_stats(source)

        if args.verify_only:
            for table, contract in TABLES.items():
                digest, target_stats = read_target_digest_and_stats(
                    target, table, list(contract)
                )
                source_digest = hashlib.sha256()
                source_cursor = source.execute(
                    f"SELECT {', '.join(quote_identifier(c) for c in contract)} "
                    f"FROM {quote_identifier(table)} ORDER BY {quote_identifier('id')}"
                )
                for row in source_cursor:
                    update_digest(source_digest, row)
                report["tables"][table] = {
                    **stats[table],
                    "target_rows": target_stats["rows"],
                    "target_null_counts": target_stats["null_counts"],
                    "source_digest": source_digest.hexdigest(),
                    "target_digest": digest,
                    "match": (
                        source_digest.hexdigest() == digest
                        and target_stats["rows"] == stats[table]["rows"]
                    ),
                }
                if not report["tables"][table]["match"]:
                    raise SystemExit(f"{table}: 源与目标校验不一致")
        else:
            if not args.apply:
                report["tables"] = stats
                report["preflight"] = "ok"
                print(json.dumps(report, ensure_ascii=False, indent=2))
                return 0

            for table, contract in TABLES.items():
                kinds = list(contract.values())
                source_digest, write_stats = copy_source(
                    source, target, table, kinds, args.reset, batch_size
                )
                report["tables"][table] = {
                    **stats[table],
                    "target_rows": write_stats["rows"],
                    "source_digest": source_digest,
                    "match": False,
                }
            for table, contract in TABLES.items():
                digest, target_stats = read_target_digest_and_stats(
                    target, table, list(contract)
                )
                row_report = report["tables"][table]
                row_report["target_digest"] = digest
                row_report["target_rows"] = target_stats["rows"]
                row_report["match"] = (
                    digest == row_report["source_digest"]
                    and target_stats["rows"] == stats[table]["rows"]
                )
                if not row_report["match"]:
                    raise SystemExit(f"{table}: 导入后校验不一致")
            target.commit()
            apply_auto_increment(target, stats)
        report["validation"] = "ok"
    except Exception:
        target.rollback()
        raise
    finally:
        target.close()
        source.close()

    if args.json_report:
        args.json_report.parent.mkdir(parents=True, exist_ok=True)
        args.json_report.write_text(
            json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
        )
    print(json.dumps(report, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    sys.exit(main())
