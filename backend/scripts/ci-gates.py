#!/usr/bin/env python3
"""012 O8 CI gates for mcp-rest-bridge.

Usage:
    python backend/scripts/ci-gates.py               # run every gate against the repo
    python backend/scripts/ci-gates.py --self-test   # prove every gate can fail on a bad sample
    python backend/scripts/ci-gates.py --root DIR    # run against another checkout

Gates:
  1. sql-migration-pairing   mysql/V*.sql and postgresql/V*.sql names/counts match
  2. mapper-dialect-tokens   dialect-only SQL in mapper XML requires a databaseId attribute
  3. ddl-forbidden           FOREIGN KEY/CHECK/CREATE INDEX ... WHERE/GENERATED ALWAYS/
                             AUTO_INCREMENT/SERIAL are forbidden in both migration sets
  4. forbidden-code          TaskDecorator / @TableLogic must not appear in backend/src
  5. shell-crlf              *.sh must not contain CR bytes
  6. secrets                 no changeme outside *.example; no hard-coded MCP_JWT_SECRET or
                             private key blocks in production sources/resources/deploy
  7. spec-skeleton           harness/check_spec.py must exit 0

Secret gate scope: backend/src/main, deploy/**, harness/**. Test fixtures under
backend/src/test are intentionally excluded (they use fixed test-only values),
and this script itself is excluded because it contains the detection regexes.
"""

from __future__ import annotations

import argparse
import re
import shutil
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]
SQL_DIALECTS = ("mysql", "postgresql")
STATEMENT_TAGS = {"select", "insert", "update", "delete"}

DIALECT_PATTERNS = [
    ("ON DUPLICATE KEY", re.compile(r"ON\s+DUPLICATE\s+KEY", re.IGNORECASE)),
    ("ON CONFLICT", re.compile(r"ON\s+CONFLICT", re.IGNORECASE)),
    ("INSERT IGNORE", re.compile(r"INSERT\s+IGNORE", re.IGNORECASE)),
    ("REPLACE INTO", re.compile(r"REPLACE\s+INTO", re.IGNORECASE)),
    ("DELETE ... LIMIT", re.compile(r"\bDELETE\b[^;]*?\bLIMIT\b", re.IGNORECASE | re.DOTALL)),
    ("GROUP_CONCAT", re.compile(r"GROUP_CONCAT\b", re.IGNORECASE)),
    ("DATE_FORMAT", re.compile(r"DATE_FORMAT\s*\(", re.IGNORECASE)),
    ("string_agg", re.compile(r"string_agg\s*\(", re.IGNORECASE)),
    ("to_char", re.compile(r"to_char\s*\(", re.IGNORECASE)),
    ("ILIKE", re.compile(r"\bILIKE\b", re.IGNORECASE)),
    ("JSON_EXTRACT", re.compile(r"JSON_EXTRACT\s*\(", re.IGNORECASE)),
    ("->>", re.compile(r"->>")),
    ("@>", re.compile(r"@>")),
    ("NULLS FIRST/LAST", re.compile(r"NULLS\s+(FIRST|LAST)\b", re.IGNORECASE)),
    ("RETURNING", re.compile(r"\bRETURNING\b", re.IGNORECASE)),
]

DDL_PATTERNS = [
    ("FOREIGN KEY", re.compile(r"FOREIGN\s+KEY", re.IGNORECASE)),
    ("CHECK (", re.compile(r"\bCHECK\s*\(", re.IGNORECASE)),
    ("CREATE INDEX ... WHERE", re.compile(r"CREATE\s+(UNIQUE\s+)?INDEX\b[^;]*\bWHERE\b",
                                          re.IGNORECASE | re.DOTALL)),
    ("GENERATED ALWAYS", re.compile(r"GENERATED\s+ALWAYS", re.IGNORECASE)),
    ("AUTO_INCREMENT", re.compile(r"\bAUTO_INCREMENT\b", re.IGNORECASE)),
    ("SERIAL", re.compile(r"\bSERIAL\b", re.IGNORECASE)),
]

FORBIDDEN_CODE = ("TaskDecorator", "@TableLogic")
SECRET_VALUE = re.compile(
    r"MCP_JWT_SECRET\s*[=:]\s*[\"']?([^\s\"'#]{8,})", re.IGNORECASE)
PRIVATE_KEY = re.compile(r"-----BEGIN (?:RSA |EC |DSA |OPENSSH )?PRIVATE KEY-----")

SKIP_DIRS = {".git", "target", "node_modules", "__pycache__", "_work", "sessions", "ui_design"}


def rel(root: Path, path: Path) -> str:
    try:
        return str(path.relative_to(root)).replace("\\", "/")
    except ValueError:
        return str(path)


def read_text(path: Path) -> str:
    return path.read_text(encoding="utf-8", errors="replace")


def strip_sql_comments(sql: str) -> str:
    sql = re.sub(r"/\*.*?\*/", " ", sql, flags=re.DOTALL)
    sql = re.sub(r"--[^\n]*", " ", sql)
    return sql


def check_migration_pairing(root: Path) -> list[tuple[str, str]]:
    violations: list[tuple[str, str]] = []
    base = root / "backend/src/main/resources/db/migration"
    by_dialect: dict[str, list[str]] = {}
    for dialect in SQL_DIALECTS:
        directory = base / dialect
        by_dialect[dialect] = sorted(p.name for p in directory.glob("V*.sql")) if directory.is_dir() else []
    mysql, postgres = set(by_dialect["mysql"]), set(by_dialect["postgresql"])
    for name in sorted(mysql - postgres):
        violations.append(("sql-migration-pairing", f"mysql-only migration: {name}"))
    for name in sorted(postgres - mysql):
        violations.append(("sql-migration-pairing", f"postgresql-only migration: {name}"))
    if len(by_dialect["mysql"]) != len(by_dialect["postgresql"]):
        violations.append((
            "sql-migration-pairing",
            f"count mismatch: mysql={len(by_dialect['mysql'])} postgresql={len(by_dialect['postgresql'])}"))
    return violations


def check_mapper_dialects(root: Path) -> list[tuple[str, str]]:
    violations: list[tuple[str, str]] = []
    mapper_dir = root / "backend/src/main/resources/mapper"
    if not mapper_dir.is_dir():
        return violations
    for xml_file in sorted(mapper_dir.rglob("*.xml")):
        try:
            tree = ET.parse(xml_file)
        except ET.ParseError as ex:
            violations.append(("mapper-dialect-tokens", f"{rel(root, xml_file)}: XML parse error: {ex}"))
            continue
        for element in tree.getroot().iter():
            if element.tag not in STATEMENT_TAGS:
                continue
            if element.attrib.get("databaseId", "").strip():
                continue
            text = "".join(element.itertext())
            ident = element.attrib.get("id", "?")
            for label, pattern in DIALECT_PATTERNS:
                if pattern.search(text):
                    violations.append((
                        "mapper-dialect-tokens",
                        f"{rel(root, xml_file)} statement id={ident}: '{label}' without databaseId"))
    return violations


def check_ddl_forbidden(root: Path) -> list[tuple[str, str]]:
    violations: list[tuple[str, str]] = []
    base = root / "backend/src/main/resources/db/migration"
    if not base.is_dir():
        return violations
    for sql_file in sorted(base.rglob("*.sql")):
        sql = strip_sql_comments(read_text(sql_file))
        for label, pattern in DDL_PATTERNS:
            if pattern.search(sql):
                violations.append(("ddl-forbidden", f"{rel(root, sql_file)}: forbidden '{label}'"))
    return violations


def check_forbidden_code(root: Path) -> list[tuple[str, str]]:
    violations: list[tuple[str, str]] = []
    source = root / "backend/src"
    if not source.is_dir():
        return violations
    for path in sorted(source.rglob("*")):
        if not path.is_file() or any(part in SKIP_DIRS for part in path.parts):
            continue
        text = read_text(path)
        for token in FORBIDDEN_CODE:
            if token in text:
                violations.append(("forbidden-code", f"{rel(root, path)}: contains '{token}'"))
    return violations


def check_shell_crlf(root: Path) -> list[tuple[str, str]]:
    violations: list[tuple[str, str]] = []
    for path in sorted(root.rglob("*.sh")):
        if not path.is_file() or any(part in SKIP_DIRS for part in path.parts):
            continue
        if b"\r" in path.read_bytes():
            violations.append(("shell-crlf", f"{rel(root, path)}: contains CR byte(s)"))
    return violations


def scan_files(root: Path) -> list[Path]:
    files: list[Path] = []
    main = root / "backend/src/main"
    if main.is_dir():
        files.extend(p for p in sorted(main.rglob("*")) if p.is_file())
    deploy = root / "deploy"
    if deploy.is_dir():
        files.extend(p for p in sorted(deploy.rglob("*")) if p.is_file())
    harness = root / "harness"
    if harness.is_dir():
        files.extend(p for p in sorted(harness.rglob("*")) if p.is_file())
    return files


def check_secrets(root: Path) -> list[tuple[str, str]]:
    violations: list[tuple[str, str]] = []
    for path in scan_files(root):
        name = path.name
        example = name.endswith(".example")
        text = read_text(path)
        # Markdown manuals may explain the placeholder convention; real config
        # files must never ship a changeme value outside *.example.
        if not example and not name.lower().endswith(".md") and "changeme" in text.lower():
            violations.append(("secrets", f"{rel(root, path)}: placeholder 'changeme' outside *.example"))
        if not example:
            for match in SECRET_VALUE.finditer(text):
                value = match.group(1)
                if value.lower().startswith("changeme") or value.startswith("${"):
                    continue
                violations.append((
                    "secrets", f"{rel(root, path)}: hard-coded MCP_JWT_SECRET value"))
        if example and name == ".env.example":
            for line in text.splitlines():
                stripped = line.strip()
                if stripped.startswith("#") or not stripped.startswith("MCP_JWT_SECRET="):
                    continue
                value = stripped.split("=", 1)[1].strip()
                if value and not value.lower().startswith("changeme"):
                    violations.append((
                        "secrets", f"{rel(root, path)}: MCP_JWT_SECRET must be a changeme placeholder"))
        if PRIVATE_KEY.search(text):
            violations.append(("secrets", f"{rel(root, path)}: private key block found"))
    return violations


def check_spec_skeleton(root: Path) -> list[tuple[str, str]]:
    checker = root / "harness/check_spec.py"
    if not checker.is_file():
        return [("spec-skeleton", "harness/check_spec.py is missing")]
    result = subprocess.run([sys.executable, str(checker)], cwd=root,
                            capture_output=True, text=True)
    if result.returncode != 0:
        detail = (result.stdout + result.stderr).strip().splitlines()
        return [("spec-skeleton", "harness/check_spec.py failed: " +
                 (detail[-1] if detail else f"exit {result.returncode}"))]
    return []


def run_gates(root: Path, include_spec: bool = True) -> list[tuple[str, str]]:
    violations: list[tuple[str, str]] = []
    violations.extend(check_migration_pairing(root))
    violations.extend(check_mapper_dialects(root))
    violations.extend(check_ddl_forbidden(root))
    violations.extend(check_forbidden_code(root))
    violations.extend(check_shell_crlf(root))
    violations.extend(check_secrets(root))
    if include_spec:
        violations.extend(check_spec_skeleton(root))
    return violations


# --------------------------------------------------------------------------
# Self-test: every rule must fail on a small synthetic violation and pass on
# the clean baseline. This is the "bad sample" proof required by T-O6.
# --------------------------------------------------------------------------

def make_clean_tree(root: Path) -> None:
    migrations = root / "backend/src/main/resources/db/migration"
    for dialect in SQL_DIALECTS:
        (migrations / dialect).mkdir(parents=True, exist_ok=True)
        (migrations / dialect / "V1__clean.sql").write_text(
            "CREATE TABLE demo (id BIGINT NOT NULL, PRIMARY KEY (id));\n", encoding="utf-8")
    mapper = root / "backend/src/main/resources/mapper"
    mapper.mkdir(parents=True, exist_ok=True)
    (mapper / "CleanMapper.xml").write_text(
        "<mapper namespace='x'><select id='clean' resultType='int'>SELECT 1</select></mapper>\n",
        encoding="utf-8")
    java = root / "backend/src/main/java/demo"
    java.mkdir(parents=True, exist_ok=True)
    (java / "Clean.java").write_text("class Clean {}\n", encoding="utf-8")
    (root / "deploy").mkdir(parents=True, exist_ok=True)
    (root / "deploy/.env.example").write_text(
        "MCP_JWT_SECRET=changeme-jwt-secret\nMYSQL_PASSWORD=changeme\n", encoding="utf-8")
    (root / "harness").mkdir(parents=True, exist_ok=True)
    # --self-test runs on Windows as well as Linux: write the synthetic shell
    # sample as bytes so the clean baseline stays LF-only (no CR byte).
    (root / "harness/clean.sh").write_bytes(b"#!/bin/sh\necho ok\n")


def self_test() -> int:
    failures: list[str] = []
    base = Path(tempfile.mkdtemp(prefix="ci-gates-clean-"))
    try:
        make_clean_tree(base)
        clean = run_gates(base, include_spec=False)
        if clean:
            failures.append(f"clean baseline produced violations: {clean}")
        else:
            print("[PASS] clean baseline: 0 violations")

        def sample(label: str, mutate) -> None:
            directory = Path(tempfile.mkdtemp(prefix=f"ci-gates-{label}-"))
            try:
                shutil.copytree(base, directory, dirs_exist_ok=True)
                mutate(directory)
                found = run_gates(directory, include_spec=False)
                if not any(rule == label for rule, _ in found):
                    failures.append(f"sample '{label}' was not rejected; got {found}")
                else:
                    print(f"[PASS] {label}: rejected ({found[0][1]})")
            finally:
                shutil.rmtree(directory, ignore_errors=True)

        def add_mysql_only(root: Path) -> None:
            (root / "backend/src/main/resources/db/migration/mysql/V2__missing_pair.sql"
             ).write_text("SELECT 1;\n", encoding="utf-8")

        def add_bad_mapper(root: Path) -> None:
            (root / "backend/src/main/resources/mapper/BadMapper.xml").write_text(
                "<mapper namespace='x'><insert id='bad'>INSERT INTO t VALUES (1) "
                "ON DUPLICATE KEY UPDATE v = 1</insert></mapper>\n", encoding="utf-8")

        def add_database_id_mapper(root: Path) -> None:
            (root / "backend/src/main/resources/mapper/BadMapper.xml").write_text(
                "<mapper namespace='x'><insert id='ok' databaseId='mysql'>INSERT INTO t VALUES (1) "
                "ON DUPLICATE KEY UPDATE v = 1</insert></mapper>\n", encoding="utf-8")

        def add_bad_ddl(root: Path) -> None:
            for dialect in SQL_DIALECTS:
                (root / f"backend/src/main/resources/db/migration/{dialect}/V2__bad.sql").write_text(
                    "CREATE TABLE bad (id BIGINT NOT NULL AUTO_INCREMENT, PRIMARY KEY (id));\n",
                    encoding="utf-8")

        def add_bad_code(root: Path) -> None:
            (root / "backend/src/main/java/demo/Bad.java").write_text(
                "class Bad implements TaskDecorator {}\n", encoding="utf-8")

        def add_bad_shell(root: Path) -> None:
            (root / "harness/bad.sh").write_bytes(b"#!/bin/sh\r\necho bad\r\n")

        def add_bad_secret(root: Path) -> None:
            (root / "deploy/prod.env").write_text(
                "MCP_JWT_SECRET=super-secret-production-value\n", encoding="utf-8")

        def add_changeme(root: Path) -> None:
            (root / "deploy/values.yaml").write_text("password: changeme\n", encoding="utf-8")

        sample("sql-migration-pairing", add_mysql_only)
        sample("mapper-dialect-tokens", add_bad_mapper)
        sample("ddl-forbidden", add_bad_ddl)
        sample("forbidden-code", add_bad_code)
        sample("shell-crlf", add_bad_shell)
        sample("secrets", add_bad_secret)
        sample("secrets", add_changeme)

        # A databaseId-stamped dialect branch must be accepted (no false positive).
        allowed_dir = Path(tempfile.mkdtemp(prefix="ci-gates-databaseid-"))
        try:
            shutil.copytree(base, allowed_dir, dirs_exist_ok=True)
            add_database_id_mapper(allowed_dir)
            found = run_gates(allowed_dir, include_spec=False)
            if found:
                failures.append(f"databaseId branch was falsely rejected: {found}")
            else:
                print("[PASS] mapper with databaseId: accepted")
        finally:
            shutil.rmtree(allowed_dir, ignore_errors=True)
    finally:
        shutil.rmtree(base, ignore_errors=True)

    if failures:
        print("\nSELF-TEST FAILED:")
        for failure in failures:
            print(f"  - {failure}")
        return 1
    print("OK: ci-gates self-test passed (every rule rejected a bad sample; clean baseline accepted)")
    return 0


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description="mcp-rest-bridge CI gates (012 O8)")
    parser.add_argument("--root", default=str(REPO_ROOT), help="repository root")
    parser.add_argument("--self-test", action="store_true", help="verify every gate rejects a bad sample")
    args = parser.parse_args(argv)
    if args.self_test:
        return self_test()
    root = Path(args.root).resolve()
    violations = run_gates(root, include_spec=True)
    if violations:
        print(f"CI GATES FAILED: {len(violations)} violation(s)")
        for rule, message in violations:
            print(f"[FAIL] {rule}: {message}")
        return 1
    print("OK: all CI gates passed "
          "(migration pairing, mapper dialect, DDL, forbidden code, shell CR, secrets, spec skeleton)")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
