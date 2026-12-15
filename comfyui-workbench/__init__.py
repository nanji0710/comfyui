"""ComfyUI Workbench —— 极简手机出图页面（自用版）

用法：
  1. 在 ComfyUI 节点上右键，勾选「工作台可改：xxx」
  2. 点右上角「📱 发布到工作台」
  3. 手机打开 http://<电脑IP>:8188/workbench

数据保存在 ComfyUI/user/workbench/workbench.db，全部在本机，不需要账号。
"""

from __future__ import annotations

import asyncio
import atexit
import base64
import copy
import hashlib
import hmac
import json
import logging
import os
import random
import re
import shutil
import signal
import sqlite3
import subprocess
import sys
import threading
import time
import uuid
from contextlib import closing
from typing import Any
from urllib.parse import quote

import aiohttp
from aiohttp import web
from yarl import URL

import folder_paths
from server import PromptServer

try:
    import psutil as _psutil

    _psutil.cpu_percent(interval=None)  # 预热一次，否则第一次读数总是 0
except Exception:  # noqa: BLE001 - 没装 psutil 就退化成不显示 CPU
    _psutil = None

WEB_DIRECTORY = "./web"

NODE_CLASS_MAPPINGS: dict[str, Any] = {}
NODE_DISPLAY_NAME_MAPPINGS: dict[str, Any] = {}

LOGGER = logging.getLogger("workbench")

_HERE = os.path.dirname(os.path.abspath(__file__))
_MOBILE_DIR = os.path.join(_HERE, "mobile")
_DATA_DIR = os.path.join(folder_paths.get_user_directory(), "workbench")
_DB_PATH = os.path.join(_DATA_DIR, "workbench.db")
_THUMB_DIR = os.path.join(_DATA_DIR, "thumbs")

MAX_BATCH = 8
MAX_UPLOAD = 32 * 1024 * 1024
RUN_TIMEOUT = 1800
POLL_INTERVAL = 1.0

_TASKS: set[asyncio.Task] = set()


# --------------------------------------------------------------------------
# 存储
# --------------------------------------------------------------------------

def _connect() -> sqlite3.Connection:
    os.makedirs(_DATA_DIR, exist_ok=True)
    conn = sqlite3.connect(_DB_PATH, timeout=10)
    conn.row_factory = sqlite3.Row
    # 管理页 + 手机同时轮询时会出现并发写；NORMAL 配合 WAL 足够，别用 FULL
    conn.execute("PRAGMA synchronous=NORMAL")
    return conn


def _query(sql: str, params: tuple = ()) -> list[sqlite3.Row]:
    with closing(_connect()) as conn:
        return conn.execute(sql, params).fetchall()



# --------------------------------------------------------------------------
# 账户与会话（2026-12-14：从「设备身份」升级为「账户身份」，旧设备身份保留兼容）
# --------------------------------------------------------------------------

SESSION_COOKIE = "wb_session"
SESSION_DAYS = 30
PBKDF2_ROUNDS = 120_000


def _hash_password(password: str) -> str:
    salt = os.urandom(16)
    digest = hashlib.pbkdf2_hmac("sha256", password.encode("utf-8"), salt, PBKDF2_ROUNDS)
    return "pbkdf2_sha256${}${}${}".format(
        PBKDF2_ROUNDS,
        base64.b64encode(salt).decode("ascii"),
        base64.b64encode(digest).decode("ascii"),
    )


def _verify_password(password: str, stored: str) -> bool:
    try:
        algo, rounds, salt_b64, hash_b64 = stored.split("$")
        if algo != "pbkdf2_sha256":
            return False
        salt = base64.b64decode(salt_b64)
        expected = base64.b64decode(hash_b64)
        digest = hashlib.pbkdf2_hmac("sha256", password.encode("utf-8"), salt, int(rounds))
        return hmac.compare_digest(digest, expected)
    except (ValueError, TypeError):
        return False


def _account_public(row: sqlite3.Row) -> dict:
    return {
        "id": row["id"],
        "username": row["username"],
        "role": row["role"],
        "disabled": bool(row["disabled"]),
    }


def _account_templates(row: sqlite3.Row) -> set[str] | None:
    if row["role"] == "admin":
        return None
    return _parse_device_templates(row["templates"])


def _access_from_account(row: sqlite3.Row) -> dict:
    return {
        "admin": row["role"] == "admin",
        "templates": _account_templates(row),
        "account": _account_public(row),
    }


def _session_account(token: str) -> sqlite3.Row | None:
    token = (token or "").strip()
    if not token:
        return None
    now = time.time()
    with closing(_connect()) as conn:
        row = conn.execute(
            "SELECT a.*, s.expires_at, s.last_seen AS session_seen"
            " FROM sessions s JOIN accounts a ON a.id = s.account_id WHERE s.token=?",
            (token,),
        ).fetchone()
        if row is None:
            return None
        if row["expires_at"] < now or row["disabled"]:
            conn.execute("DELETE FROM sessions WHERE token=?", (token,))
            conn.commit()
            return None
        if now - (row["session_seen"] or 0) > 60:
            conn.execute("UPDATE sessions SET last_seen=? WHERE token=?", (now, token))
            conn.commit()
    return row


def _session_create(account_id: str) -> str:
    token = uuid.uuid4().hex + uuid.uuid4().hex[:8]
    now = time.time()
    with closing(_connect()) as conn:
        # 单设备策略：同一账号只保留最新一个会话，旧设备/旧页面立刻失效
        conn.execute("DELETE FROM sessions WHERE account_id=?", (account_id,))
        conn.execute(
            "INSERT INTO sessions(token, account_id, created_at, last_seen, expires_at)"
            " VALUES(?,?,?,?,?)",
            (token, account_id, now, now, now + SESSION_DAYS * 86400),
        )
        conn.execute("UPDATE accounts SET last_login=? WHERE id=?", (now, account_id))
        conn.execute("DELETE FROM sessions WHERE expires_at < ?", (now,))
        conn.commit()
    return token


def _session_destroy(token: str) -> None:
    with closing(_connect()) as conn:
        conn.execute("DELETE FROM sessions WHERE token=?", ((token or "").strip(),))
        conn.commit()


def _find_account(username: str) -> sqlite3.Row | None:
    with closing(_connect()) as conn:
        return conn.execute(
            "SELECT * FROM accounts WHERE username=? COLLATE NOCASE", ((username or "").strip(),)
        ).fetchone()


def _login_account(username: str, password: str) -> sqlite3.Row | None:
    row = _find_account(username)
    if row is None or row["disabled"]:
        return None
    if _verify_password(password or "", row["password_hash"]):
        return row
    # 兼容：admin 账号额外接受 config.json 里的访问口令（老口令当应急入口，改密码也不会把自己锁在外面）
    legacy = _workbench_token()
    if (
        _compat_devices_enabled()
        and legacy
        and password
        and str(row["username"]).lower() == "admin"
        and hmac.compare_digest(password.encode("utf-8"), legacy.encode("utf-8"))
    ):
        LOGGER.info("workbench: admin 用访问口令登录（兼容模式）")
        return row
    return None


def _seed_admin_account(conn: sqlite3.Connection) -> None:
    count = conn.execute("SELECT COUNT(*) AS n FROM accounts").fetchone()["n"]
    if count:
        return
    try:
        with open(os.path.join(_DATA_DIR, "config.json"), encoding="utf-8-sig") as handle:
            initial = str((json.load(handle) or {}).get("token") or "").strip()
    except (OSError, ValueError):
        initial = ""
    if not initial:
        initial = uuid.uuid4().hex[:12]
        LOGGER.warning("workbench: 初始管理员密码（随机生成，请尽快修改）: %s", initial)
    conn.execute(
        "INSERT INTO accounts(id, username, password_hash, role, templates, created_at, disabled)"
        " VALUES(?,?,?,?,NULL,?,0)",
        (uuid.uuid4().hex[:12], "admin", _hash_password(initial), "admin", time.time()),
    )
    LOGGER.info("workbench: 已创建默认管理员账户 admin（初始密码 = 访问口令）")


def _init_db() -> None:
    with closing(_connect()) as conn:
        conn.executescript(
            """
            CREATE TABLE IF NOT EXISTS templates (
                id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                prompt_json TEXT NOT NULL,
                manifest_json TEXT NOT NULL,
                created_at REAL NOT NULL,
                updated_at REAL NOT NULL
            );
            CREATE TABLE IF NOT EXISTS runs (
                id TEXT PRIMARY KEY,
                template_id TEXT NOT NULL,
                template_name TEXT NOT NULL,
                params_json TEXT NOT NULL,
                status TEXT NOT NULL,
                items_json TEXT NOT NULL,
                created_at REAL NOT NULL,
                finished_at REAL
            );
            CREATE TABLE IF NOT EXISTS devices (
                id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                ua TEXT,
                status TEXT NOT NULL,
                created_at REAL NOT NULL,
                approved_at REAL,
                last_seen REAL,
                last_addr TEXT
            );
            CREATE TABLE IF NOT EXISTS prompts (
                id TEXT PRIMARY KEY,
                text TEXT NOT NULL,
                label TEXT,
                created_at REAL NOT NULL
            );
            CREATE TABLE IF NOT EXISTS favorites (
                key TEXT PRIMARY KEY,
                created_at REAL NOT NULL
            );
            CREATE TABLE IF NOT EXISTS input_owners (
                key TEXT PRIMARY KEY,
                owner TEXT NOT NULL,
                created_at REAL NOT NULL
            );
            CREATE TABLE IF NOT EXISTS accounts (
                id TEXT PRIMARY KEY,
                username TEXT NOT NULL UNIQUE COLLATE NOCASE,
                password_hash TEXT NOT NULL,
                role TEXT NOT NULL DEFAULT 'user',
                templates TEXT,
                created_at REAL NOT NULL,
                last_login REAL,
                disabled INTEGER NOT NULL DEFAULT 0
            );
            CREATE TABLE IF NOT EXISTS sessions (
                token TEXT PRIMARY KEY,
                account_id TEXT NOT NULL,
                created_at REAL NOT NULL,
                last_seen REAL NOT NULL,
                expires_at REAL NOT NULL
            );
            CREATE TABLE IF NOT EXISTS access_tokens (
                id TEXT PRIMARY KEY,
                token TEXT NOT NULL UNIQUE,
                label TEXT,
                created_at REAL NOT NULL,
                last_used REAL,
                device_id TEXT
            );
            """
        )
        columns = [row[1] for row in conn.execute("PRAGMA table_info(templates)")]
        if "source" not in columns:
            conn.execute("ALTER TABLE templates ADD COLUMN source TEXT")
        if "sync_hash" not in columns:
            conn.execute("ALTER TABLE templates ADD COLUMN sync_hash TEXT")
        prompt_columns = [row[1] for row in conn.execute("PRAGMA table_info(prompts)")]
        if "template" not in prompt_columns:
            conn.execute("ALTER TABLE prompts ADD COLUMN template TEXT")
        if "owner" not in prompt_columns:
            conn.execute("ALTER TABLE prompts ADD COLUMN owner TEXT")
            # 升级前的提示词都是当时唯一那台已授权设备存的，归给它，免得手机看不到自己的提示词
            conn.execute(
                "UPDATE prompts SET owner=(SELECT id FROM devices"
                " WHERE status='approved' ORDER BY approved_at LIMIT 1) WHERE owner IS NULL"
            )
        if "kind" not in prompt_columns:
            # 提示词库分正向 / 反向；老数据没有这个概念，一律按正向
            conn.execute("ALTER TABLE prompts ADD COLUMN kind TEXT NOT NULL DEFAULT 'positive'")
        if "shared" not in prompt_columns:
            # 共享 = 所有账号、所有工作流都能取用（统一管理）；默认共享，老提示词升级后所有人可见
            conn.execute("ALTER TABLE prompts ADD COLUMN shared INTEGER NOT NULL DEFAULT 1")
        if "updated_at" not in prompt_columns:
            conn.execute("ALTER TABLE prompts ADD COLUMN updated_at REAL")
            conn.execute("UPDATE prompts SET updated_at=created_at WHERE updated_at IS NULL")
        device_columns = [row[1] for row in conn.execute("PRAGMA table_info(devices)")]
        if "last_addr" not in device_columns:
            conn.execute("ALTER TABLE devices ADD COLUMN last_addr TEXT")
        if "is_admin" not in device_columns:
            conn.execute("ALTER TABLE devices ADD COLUMN is_admin INTEGER NOT NULL DEFAULT 0")
        if "templates" not in device_columns:
            conn.execute("ALTER TABLE devices ADD COLUMN templates TEXT")
        run_columns = [row[1] for row in conn.execute("PRAGMA table_info(runs)")]
        if "owner" not in run_columns:
            conn.execute("ALTER TABLE runs ADD COLUMN owner TEXT")
        for column in ("addr", "token_id"):
            if column not in run_columns:
                conn.execute(f"ALTER TABLE runs ADD COLUMN {column} TEXT")
            # 升级前的图都是当时唯一那台已授权设备出的，归给它，免得手机看不到自己的图
            conn.execute(
                "UPDATE runs SET owner=(SELECT id FROM devices"
                " WHERE status='approved' ORDER BY approved_at LIMIT 1) WHERE owner IS NULL"
            )
        token_columns = [row[1] for row in conn.execute("PRAGMA table_info(access_tokens)")]
        if "link" not in token_columns:
            conn.execute("ALTER TABLE access_tokens ADD COLUMN link TEXT")
        if "expires_at" not in token_columns:
            conn.execute("ALTER TABLE access_tokens ADD COLUMN expires_at REAL")
        if "quota" not in token_columns:
            conn.execute("ALTER TABLE access_tokens ADD COLUMN quota INTEGER")
        if "used" not in token_columns:
            conn.execute("ALTER TABLE access_tokens ADD COLUMN used INTEGER NOT NULL DEFAULT 0")
        fav_columns = [row[1] for row in conn.execute("PRAGMA table_info(favorites)")]
        if "owner" not in fav_columns:
            conn.execute("ALTER TABLE favorites ADD COLUMN owner TEXT")
            # 老收藏是当时唯一那台已授权设备的
            conn.execute(
                "UPDATE favorites SET owner=(SELECT id FROM devices"
                " WHERE status='approved' ORDER BY approved_at LIMIT 1) WHERE owner IS NULL"
            )
        device_columns = [row[1] for row in conn.execute("PRAGMA table_info(devices)")]
        if "invite_token" not in device_columns:
            conn.execute("ALTER TABLE devices ADD COLUMN invite_token TEXT")
            # 老数据：当前绑定的令牌就是当初邀请它的那个
            conn.execute(
                "UPDATE devices SET invite_token = ("
                " SELECT id FROM access_tokens WHERE access_tokens.device_id = devices.id"
                ") WHERE invite_token IS NULL"
            )
        # 常用查询的索引（幂等）。owner 列来自上面的升级迁移，所以统一放在迁移之后建。
        conn.executescript(
            """
            CREATE INDEX IF NOT EXISTS idx_sessions_account ON sessions(account_id);
            CREATE INDEX IF NOT EXISTS idx_sessions_expires ON sessions(expires_at);
            CREATE INDEX IF NOT EXISTS idx_runs_owner ON runs(owner);
            CREATE INDEX IF NOT EXISTS idx_prompts_owner ON prompts(owner);
            CREATE INDEX IF NOT EXISTS idx_favorites_owner ON favorites(owner);
            """
        )
        # 启动时清掉过期会话：平时只在登录 / 使用会话时顺手清，长期不重启会攒一堆
        expired = conn.execute("DELETE FROM sessions WHERE expires_at < ?", (time.time(),)).rowcount
        if expired:
            LOGGER.info("workbench: 启动清理了 %s 个过期会话", expired)
        _seed_admin_account(conn)
        conn.commit()
        # WAL 是库级设置，写一次就持久生效；必须在事务外执行，否则 SQLite 会拒绝
        conn.execute("PRAGMA journal_mode=WAL")
        conn.commit()


_init_db()


def _normalize_param_labels(prompt: dict, params: list[dict]) -> None:
    """按图连接判断哪个文本框是正向/反向提示词，避免手机端两个框分不清。"""
    positive_ids: set[str] = set()
    negative_ids: set[str] = set()
    for node in prompt.values():
        if not isinstance(node, dict):
            continue
        inputs = node.get("inputs") or {}
        for key, bucket in (("positive", positive_ids), ("negative", negative_ids)):
            value = inputs.get(key)
            if isinstance(value, list) and len(value) == 2 and isinstance(value[0], str):
                bucket.add(value[0])

    wrappers = ("ZeroOut", "Combine", "SetArea", "ConditioningSetArea", "FluxGuidance", "SetTimestepRange")

    def unwrap(node_id: str) -> str:
        seen: set[str] = set()
        while node_id and node_id not in seen:
            seen.add(node_id)
            node = prompt.get(node_id)
            if not isinstance(node, dict):
                break
            class_type = str(node.get("class_type") or "")
            if not any(word in class_type for word in wrappers):
                break
            inputs = node.get("inputs") or {}
            nxt = None
            for key in ("conditioning", "conditioning_1", "conditioning_2", "conditioning_to"):
                value = inputs.get(key)
                if isinstance(value, list) and len(value) == 2 and isinstance(value[0], str):
                    nxt = value[0]
                    break
            if not nxt:
                break
            node_id = nxt
        return node_id

    positive_nodes = {unwrap(node_id) for node_id in positive_ids}
    negative_nodes = {unwrap(node_id) for node_id in negative_ids}

    for spec in params:
        if spec.get("type") != "text":
            continue
        node_id = str(spec.get("node"))
        key = str(spec.get("input") or "").lower()
        if node_id in positive_nodes or key in ("positive", "positive_prompt", "pos"):
            spec["label"] = "正向提示词"
        elif node_id in negative_nodes or key in ("negative", "negative_prompt", "neg"):
            spec["label"] = "反向提示词"


def _migrate_param_labels() -> None:
    """给已发布的模板补上正/反向标签（幂等，只在变化时写库）。"""
    with closing(_connect()) as conn:
        rows = conn.execute("SELECT id, name, manifest_json, prompt_json FROM templates").fetchall()
        for row in rows:
            try:
                manifest = json.loads(row["manifest_json"])
                prompt = json.loads(row["prompt_json"])
            except ValueError:
                continue
            params = manifest.get("params") or []
            before = [spec.get("label") for spec in params]
            _normalize_param_labels(prompt, params)
            after = [spec.get("label") for spec in params]
            if before != after:
                conn.execute(
                    "UPDATE templates SET manifest_json=? WHERE id=?",
                    (json.dumps(manifest, ensure_ascii=False), row["id"]),
                )
                LOGGER.info("workbench: relabeled text params for template %s", row["id"])
        conn.commit()


_migrate_param_labels()


def _prompt_hash(prompt: dict) -> str:
    payload = json.dumps(prompt, ensure_ascii=False, sort_keys=True)
    return hashlib.sha1(payload.encode("utf-8")).hexdigest()


def _save_template(
    name: str,
    prompt: dict,
    manifest: dict,
    template_id: str | None,
    source: str | None,
) -> tuple[str, bool]:
    """同一来源（工作流）再次发布会更新原模板，不再重复建新的。返回 (id, 是否新建)。"""
    now = time.time()
    with closing(_connect()) as conn:
        tid = template_id
        if not tid and source:
            existing = conn.execute("SELECT id FROM templates WHERE source=?", (source,)).fetchone()
            if existing is None:
                # 兼容早期没有 source 的模板：按模板名兜底匹配
                existing = conn.execute("SELECT id FROM templates WHERE name=?", (name,)).fetchone()
            if existing is not None:
                tid = existing["id"]
        created = False
        if not tid:
            tid = uuid.uuid4().hex[:12]
            created = True
        else:
            created = conn.execute("SELECT 1 FROM templates WHERE id=?", (tid,)).fetchone() is None
        conn.execute(
            """INSERT INTO templates(id, name, prompt_json, manifest_json, created_at, updated_at, source, sync_hash)
               VALUES(?,?,?,?,?,?,?,?)
               ON CONFLICT(id) DO UPDATE SET
                 name=excluded.name,
                 prompt_json=excluded.prompt_json,
                 manifest_json=excluded.manifest_json,
                 updated_at=excluded.updated_at,
                 source=excluded.source,
                 sync_hash=excluded.sync_hash""",
            (
                tid,
                name,
                json.dumps(prompt, ensure_ascii=False),
                json.dumps(manifest, ensure_ascii=False),
                now,
                now,
                source,
                _prompt_hash(prompt),
            ),
        )
        conn.commit()
    return tid, created


def _list_templates() -> list[dict]:
    with closing(_connect()) as conn:
        rows = conn.execute(
            "SELECT id, name, manifest_json, created_at, updated_at, source FROM templates ORDER BY updated_at DESC"
        ).fetchall()
    out = []
    for row in rows:
        try:
            count = len(json.loads(row["manifest_json"]).get("params") or [])
        except (ValueError, TypeError):
            count = 0
        out.append({
            "id": row["id"],
            "name": row["name"],
            "param_count": count,
            "created_at": row["created_at"],
            "updated_at": row["updated_at"],
            "source": row["source"],
        })
    return out


def _get_template(tid: str) -> sqlite3.Row | None:
    with closing(_connect()) as conn:
        return conn.execute("SELECT * FROM templates WHERE id=?", (tid,)).fetchone()


def _template_names(ids: set[str]) -> set[str]:
    with closing(_connect()) as conn:
        rows = conn.execute("SELECT id, name FROM templates").fetchall()
    return {row["name"] for row in rows if row["id"] in ids}


def _delete_template(tid: str) -> bool:
    with closing(_connect()) as conn:
        cur = conn.execute("DELETE FROM templates WHERE id=?", (tid,))
        conn.commit()
        return cur.rowcount > 0


def _create_run(
    template_id: str,
    template_name: str,
    params: dict,
    batch: int,
    owner: str = "",
    addr: str = "",
    token_id: str | None = None,
) -> str:
    rid = uuid.uuid4().hex[:12]
    items = [
        {"index": i, "status": "queued", "prompt_id": None, "images": [], "error": None}
        for i in range(batch)
    ]
    with closing(_connect()) as conn:
        conn.execute(
            "INSERT INTO runs(id, template_id, template_name, params_json, status, items_json, created_at,"
            " owner, addr, token_id) VALUES(?,?,?,?,?,?,?,?,?,?)",
            (rid, template_id, template_name, json.dumps(params, ensure_ascii=False), "queued",
             json.dumps(items, ensure_ascii=False), time.time(), owner or None, addr or None, token_id or None),
        )
        conn.commit()
    _bump_runs_version()
    return rid


def _update_run(rid: str, status: str, items: list, finished: bool = False) -> None:
    with closing(_connect()) as conn:
        conn.execute(
            "UPDATE runs SET status=?, items_json=?, finished_at=? WHERE id=?",
            (status, json.dumps(items, ensure_ascii=False), time.time() if finished else None, rid),
        )
        conn.commit()
    # 新图只在单条跑完时才出现，没必要每秒重建「图片→模板」索引
    if finished or any(item.get("images") for item in items):
        _bump_runs_version()


def _get_run(rid: str) -> sqlite3.Row | None:
    with closing(_connect()) as conn:
        return conn.execute("SELECT * FROM runs WHERE id=?", (rid,)).fetchone()


def _run_visible(row: sqlite3.Row | None, owner: str | None) -> bool:
    """owner=None 是管理员/本机，能看全部；普通设备只看自己提交的。"""
    if row is None:
        return False
    if owner is None:
        return True
    # 空 owner 是本机的记录，不能因为设备身份为空串就放行
    return bool(row["owner"]) and row["owner"] == owner


def _list_runs(limit: int = 20, owner: str | None = None) -> list[dict]:
    where = ""
    params: tuple = ()
    if owner is not None:
        where = " WHERE owner=?"
        params = (owner,)
    with closing(_connect()) as conn:
        rows = conn.execute(
            "SELECT id, template_id, template_name, status, items_json, created_at, finished_at, owner, addr, token_id"
            f" FROM runs{where} ORDER BY created_at DESC LIMIT ?",
            (*params, max(1, min(limit, 100))),
        ).fetchall()
        token_rows = conn.execute("SELECT id, token, label FROM access_tokens").fetchall()
        device_rows = conn.execute("SELECT id, name FROM devices").fetchall()
    tokens = {
        row["id"]: (row["label"] or "").strip() or _mask_token(row["token"])
        for row in token_rows
    }
    device_names = {row["id"]: (row["name"] or "").strip() for row in device_rows}
    out = []
    for row in rows:
        items = json.loads(row["items_json"])
        images = _dedupe_images([img for item in items for img in item.get("images") or []])
        error = next((str(item.get("error")) for item in items if item.get("error")), None)
        created = row["created_at"]
        finished = row["finished_at"]
        owner = row["owner"] or ""
        out.append({
            "id": row["id"],
            "template_id": row["template_id"] or "",
            "template_name": row["template_name"],
            "status": row["status"],
            "created_at": created,
            "finished_at": finished,
            "duration": round(finished - created, 1) if finished and created else None,
            "image_count": len(images),
            "error": (error or "")[:200] or None,
            "owner": owner,
            "owner_name": "本机" if not owner else device_names.get(owner, "已撤销的设备"),
            "addr": row["addr"] or "",
            "token": tokens.get(row["token_id"] or "", ""),
        })
    return out


# --------------------------------------------------------------------------
# 设备配对
# --------------------------------------------------------------------------

def _compat_devices_enabled() -> bool:
    """兼容旧版 App：默认 true，旧设备/旧口令照旧能进；账户登录优先。

    想彻底只留账号登录，在 config.json 里写 {"compat_devices": false}。
    """
    config = _workbench_config()
    if "compat_devices" in config:
        return bool(config["compat_devices"])
    return True


def _pairing_enabled() -> bool:
    return bool(_workbench_config().get("pair", True))


def _is_tailscale_ip(address: str) -> bool:
    """Tailscale 给每个节点分配固定的 100.64.0.0/10（IPv4）或 fd7a:115c:a1e0::/48（IPv6）地址。"""
    address = (address or "").strip().lower()
    if address.startswith("fd7a:115c:a1e0:"):
        return True
    parts = address.split(".")
    if len(parts) != 4:
        return False
    try:
        first, second = int(parts[0]), int(parts[1])
    except ValueError:
        return False
    return first == 100 and 64 <= second <= 127


def _is_loopback(address: str) -> bool:
    return (address or "").strip() in {"127.0.0.1", "::1", "localhost"}


def _device_key(request: web.Request, public: bool = False) -> str:
    """Tailscale 地址就是设备身份：同一台手机换浏览器、换网络都还是这个地址。

    8189 / 公网入口转发到本机时来源变成回环地址，靠 X-Workbench-Device 头把真实身份带过来，
    否则代理看到的是 ts-xxx、后端看到的是 Cookie，两边会互相对不上。

    public=True 时只认 Cookie 里的 16 位 hex：公网访客能自己改 Cookie 和请求头，
    绝不能让他们拿 ts-<别人手机 IP> 冒充已授权设备。
    """
    address = (request.remote or "").strip()
    if public:
        cookie = request.cookies.get("wb_device", "")
        return cookie if re.fullmatch(r"[0-9a-f]{16}", cookie) else ""
    if _is_tailscale_ip(address):
        return "ts-" + address
    if _is_loopback(address):
        forwarded = (request.headers.get("X-Workbench-Device") or "").strip()
        if forwarded == "public":
            return ""
        if forwarded.startswith("ts-"):
            if _is_tailscale_ip(forwarded[3:]):
                return forwarded
        elif re.fullmatch(r"[0-9a-f]{16}", forwarded):
            return forwarded
    # 局域网 / 回环一律只认 16 位 hex 的设备 id。
    # 绝不能信任 Cookie 里的 "ts-<IP>"：Tailscale 设备 id 是可推算的（100.64/10），
    # 局域网里的人只要把 Cookie 改成 ts-100.x.x.x 就能冒充那台（可能是管理员的）设备。
    cookie = request.cookies.get("wb_device", "")
    return cookie if re.fullmatch(r"[0-9a-f]{16}", cookie) else ""


def _public_client_addr(request: web.Request) -> str:
    """隧道后面的真实访客地址，管理页用它区分是哪个人。"""
    for header in ("CF-Connecting-IP", "X-Forwarded-For", "X-Real-IP"):
        value = (request.headers.get(header) or "").strip()
        if value:
            return value.split(",")[0].strip()[:40]
    return "公网"


def _guess_device_name(ua: str) -> str:
    ua = ua or ""
    # 安卓 UA 里带着机型：Android 10; TEST-DEVICE Build/BUILD_ID; wv)
    match = re.search(r"Android[^;]*;\s*([^;)]*)", ua)
    if match:
        model = match.group(1).split(" Build/")[0].strip()
        if model and model not in {"K", "wv", "Mobile"}:
            return model[:40]
    for token, label in (("iPhone", "iPhone"), ("iPad", "iPad"), ("Android", "Android 手机"),
                         ("Windows", "Windows"), ("Macintosh", "Mac")):
        if token in ua:
            return label
    return "设备"


def _create_device(device_id: str, name: str, ua: str, invite: str = "") -> None:
    """新设备默认一个工作流都不给，管理页勾选后才可见（老库里已授权的设备是 NULL = 全部）。"""
    with closing(_connect()) as conn:
        conn.execute(
            "INSERT OR IGNORE INTO devices(id, name, ua, status, created_at, templates, invite_token)"
            " VALUES(?,?,?,?,?,?,?)",
            (device_id, name[:60], (ua or "")[:400], "pending", time.time(), "[]", invite or None),
        )
        conn.commit()
        cutoff = time.time() - 86400
        conn.execute(
            "UPDATE access_tokens SET device_id=NULL WHERE device_id IN ("
            " SELECT id FROM devices WHERE status='rejected' AND created_at < ?)",
            (cutoff,),
        )
        conn.execute("DELETE FROM devices WHERE status='rejected' AND created_at < ?", (cutoff,))
        conn.commit()


def _device_row(device_id: str) -> sqlite3.Row | None:
    if not device_id:
        return None
    with closing(_connect()) as conn:
        return conn.execute("SELECT * FROM devices WHERE id=?", (device_id,)).fetchone()


def _device_approved(device_id: str) -> bool:
    row = _device_row(device_id)
    return bool(row) and row["status"] == "approved"


def _touch_device(device_id: str) -> None:
    with closing(_connect()) as conn:
        conn.execute("UPDATE devices SET last_seen=? WHERE id=?", (time.time(), device_id))
        conn.commit()


_DEVICE_ADDR: dict[str, str] = {}


def _remember_device_addr(device_id: str, address: str) -> None:
    """记下设备最后一次从哪个地址来。只在变化时写库，避免每个请求都写。

    设备记录还没建出来时（配对页首次轮询）rowcount 为 0，此时不能进缓存，
    否则等记录建好后这个地址就再也补不上了。
    """
    if not device_id or not address or _DEVICE_ADDR.get(device_id) == address:
        return
    with closing(_connect()) as conn:
        cur = conn.execute("UPDATE devices SET last_addr=? WHERE id=?", (address, device_id))
        conn.commit()
    if cur.rowcount:
        _DEVICE_ADDR[device_id] = address


def _set_device_status(device_id: str, status: str) -> bool:
    with closing(_connect()) as conn:
        cur = conn.execute(
            "UPDATE devices SET status=?, approved_at=? WHERE id=?",
            (status, time.time() if status == "approved" else None, device_id),
        )
        conn.commit()
        return cur.rowcount > 0


def _unbind_tokens_for_device(device_id: str) -> None:
    """设备被拒绝/撤销时松开令牌，否则那枚令牌会一直显示「已经有人领用了」。"""
    with closing(_connect()) as conn:
        conn.execute("UPDATE access_tokens SET device_id=NULL WHERE device_id=?", (device_id,))
        conn.commit()


def _delete_device(device_id: str) -> bool:
    with closing(_connect()) as conn:
        cur = conn.execute("DELETE FROM devices WHERE id=?", (device_id,))
        # 撤销设备时把绑在它身上的邀请令牌松开，方便重新邀请或换人用
        conn.execute("UPDATE access_tokens SET device_id=NULL WHERE device_id=?", (device_id,))
        conn.commit()
        return cur.rowcount > 0


def _set_device_admin(device_id: str, admin: bool) -> bool:
    with closing(_connect()) as conn:
        cur = conn.execute("UPDATE devices SET is_admin=? WHERE id=?", (1 if admin else 0, device_id))
        conn.commit()
        return cur.rowcount > 0


def _set_device_templates(device_id: str, templates: list[str] | None) -> bool:
    """templates=None 表示全部；空列表表示一个都不给。"""
    raw = None if templates is None else json.dumps([str(item) for item in templates], ensure_ascii=False)
    with closing(_connect()) as conn:
        cur = conn.execute("UPDATE devices SET templates=? WHERE id=?", (raw, device_id))
        conn.commit()
        return cur.rowcount > 0


def _parse_device_templates(raw: str | None) -> set[str] | None:
    """库里的 NULL/空串 = 全部模板；'[]' = 一个都没有。"""
    if not raw:
        return None
    try:
        value = json.loads(raw)
    except ValueError:
        return None
    if not isinstance(value, list):
        return None
    return {str(item) for item in value}


def _device_access(device_id: str) -> dict:
    """设备能看什么：admin=True 全放行；templates=None 表示全部模板。"""
    row = _device_row(device_id)
    if row is None or row["status"] != "approved":
        return {"admin": False, "templates": set()}
    if row["is_admin"]:
        return {"admin": True, "templates": None}
    return {"admin": False, "templates": _parse_device_templates(row["templates"])}


def _is_local_admin(request: web.Request) -> bool:
    """电脑本机（127.0.0.1）且不是 8189 / 公网代理转发来的请求，等于超级管理员。

    代理转发一定会带 X-Workbench-Device（哪怕是个占位身份），带了这个头就说明是外部设备。
    X-Workbench-Proxied 是第二道保险：万一以后哪个代理忘了带设备头，也不会被当成超管。
    """
    return (
        _is_loopback(request.remote)
        and not request.headers.get("X-Workbench-Device")
        and not request.headers.get("X-Workbench-Proxied")
    )


def _is_public_entry(request: web.Request) -> bool:
    """请求是不是从公网入口（8186 / 隧道）转发进来的。

    `_public_proxy` 会加 `X-Workbench-Public: 1`，而 `_core_headers` 转发前会剥掉客户端自带的
    这个头，所以局域网/本机伪造不了。
    """
    return request.headers.get("X-Workbench-Public") == "1"


def _request_access(request: web.Request) -> dict:
    cached = request.get("_wb_access")
    if cached is not None:
        return cached
    if _is_local_admin(request):
        # 只有电脑本机（127.0.0.1，且不是代理转发）才是超级管理员：这是防锁死的兜底入口
        access = {"admin": True, "templates": None, "account": None}
    else:
        account = _session_account(request.cookies.get(SESSION_COOKIE, ""))
        if account is not None:
            access = _access_from_account(account)
        elif _compat_devices_enabled():
            # 兼容旧版 App：只恢复「能看到哪些模板 / 旧图」，绝不恢复管理权限。
            # 管理权限必须来自账号（本机回环除外，另走 _is_local_admin）。
            access = _device_access(_device_key(request))
            access["admin"] = False
            access["account"] = None
        else:
            access = {"admin": False, "templates": set(), "account": None}
    if access["admin"] and _is_public_entry(request):
        # 公网入口只给访客用：就算是管理员账户，也不在公网授予管理权限
        access = {"admin": False, "templates": access["templates"], "account": access.get("account")}
    request["_wb_access"] = access
    return access


def _require_admin(request: web.Request) -> web.Response | None:
    if _request_access(request)["admin"]:
        return None
    return _json_error("需要管理员权限", 403)


def _request_owner(request: web.Request) -> str:
    """数据归属：本机空串、账户 `acct:<id>`、旧设备用设备 id。"""
    cached = request.get("_wb_owner")
    if cached is not None:
        return cached
    if _is_local_admin(request):
        owner = ""
    else:
        account = _session_account(request.cookies.get(SESSION_COOKIE, ""))
        if account is not None:
            owner = f"acct:{account['id']}"
        elif _compat_devices_enabled():
            owner = _device_key(request)
        else:
            owner = ""
    request["_wb_owner"] = owner
    return owner


def _request_addr(request: web.Request) -> str:
    """队列页显示“从哪来”：本机 / 局域网 IP / Tailscale IP / 公网访客地址。"""
    if _is_public_entry(request):
        return _public_client_addr(request)
    forwarded = (request.headers.get("X-Workbench-Addr") or "").strip()
    if forwarded and not _is_loopback(forwarded):
        return forwarded
    remote = (request.remote or "").strip()
    if _is_loopback(remote):
        return "本机"
    return remote


def _mask_token(value: str) -> str:
    value = (value or "").strip()
    if not value:
        return ""
    if len(value) <= 4:
        return value
    return f"{value[:2]}…{value[-2:]}"


def _token_display(token_id: str | None) -> str:
    """令牌在队列里显示成「备注」或「前2位…后2位」，不暴露完整值。"""
    if not token_id:
        return ""
    with closing(_connect()) as conn:
        row = conn.execute(
            "SELECT token, label FROM access_tokens WHERE id=?", (token_id,)
        ).fetchone()
    if row is None:
        return ""
    return (row["label"] or "").strip() or _mask_token(row["token"])


def _view_owner(request: web.Request) -> str | None:
    """看图 / 看运行的范围：None = 全部（管理员、本机），否则只看自己出的。"""
    if _request_access(request)["admin"]:
        return None
    return _request_owner(request)


def _list_devices() -> list[dict]:
    with closing(_connect()) as conn:
        rows = conn.execute(
            "SELECT id, name, ua, status, created_at, approved_at, last_seen, last_addr, is_admin, templates"
            " FROM devices WHERE status != 'rejected' ORDER BY created_at DESC"
        ).fetchall()
        invites = {
            row["device_id"]: (row["label"] or row["token"])
            for row in conn.execute("SELECT device_id, token, label FROM access_tokens WHERE device_id IS NOT NULL")
        }
    out = []
    for row in rows:
        allowed = _parse_device_templates(row["templates"])
        out.append({
            "id": row["id"],
            "name": row["name"],
            "addr": row["id"][3:] if row["id"].startswith("ts-") else (row["last_addr"] or ""),
            "ua": row["ua"],
            "status": row["status"],
            "created_at": row["created_at"],
            "approved_at": row["approved_at"],
            "last_seen": row["last_seen"],
            "admin": bool(row["is_admin"]),
            "templates": None if allowed is None else sorted(allowed),
            "invite": invites.get(row["id"], ""),
        })
    return out


# --------------------------------------------------------------------------
# 公网邀请令牌（只有公网入口需要，且绑定到当前这条公网链接）
# --------------------------------------------------------------------------

def _current_public_link() -> str:
    """当前公网地址。Funnel 是固定地址，就算这次会话还没点「开启」，也按它算。"""
    state = _remote_snapshot()
    if state.get("status") == "running":
        return str(state.get("url") or "").strip()
    if str(_remote_config().get("provider") or "") == "tailscale":
        host = _tailnet_dns_name()
        if host:
            return f"https://{host}"
    return ""


def _link_host(link: str) -> str:
    host = str(link or "").strip()
    return host.split("://", 1)[-1].rstrip("/")


def _token_limits(row: sqlite3.Row | None) -> dict:
    """令牌的额度：有效期 + 张数上限（NULL 表示不限）。"""
    if row is None:
        return {"expires_at": None, "quota": None, "used": 0, "remaining": None, "expired": False, "exhausted": False}
    expires_at = row["expires_at"] if "expires_at" in row.keys() else None
    quota = row["quota"] if "quota" in row.keys() else None
    used = (row["used"] if "used" in row.keys() else 0) or 0
    expired = bool(expires_at) and time.time() > float(expires_at)
    remaining = None if quota is None else max(0, int(quota) - int(used))
    return {
        "expires_at": expires_at,
        "quota": quota,
        "used": int(used),
        "remaining": remaining,
        "expired": expired,
        "exhausted": remaining is not None and remaining <= 0,
    }


def _token_for_device(device_id: str) -> sqlite3.Row | None:
    """设备绑的令牌；「重置」解绑后仍然认当初邀请它的那个令牌（免得额度被绕开）。"""
    if not device_id:
        return None
    with closing(_connect()) as conn:
        row = conn.execute("SELECT * FROM access_tokens WHERE device_id=?", (device_id,)).fetchone()
        if row is None:
            device = conn.execute("SELECT invite_token FROM devices WHERE id=?", (device_id,)).fetchone()
            invite = (device["invite_token"] if device is not None else "") or ""
            if invite:
                row = conn.execute("SELECT * FROM access_tokens WHERE id=?", (invite,)).fetchone()
    return row


def _add_token_usage(token_id: str, count: int) -> None:
    with closing(_connect()) as conn:
        conn.execute(
            "UPDATE access_tokens SET used=COALESCE(used, 0) + ? WHERE id=?", (int(count), token_id)
        )
        conn.commit()


def _device_limit_reason(device_id: str) -> str:
    """设备绑的令牌到期/用完 → 返回原因；正常或不限额返回空字符串。"""
    row = _token_for_device(device_id)
    if row is None:
        return ""
    info = _token_limits(row)
    if info["expired"]:
        return "试用已过期，找管理员续期后才能继续用"
    if info["exhausted"]:
        return "试用张数已经用完，找管理员加额度"
    return ""


_GALLERY_EXACT = {
    "/workbench",
    "/workbench/",
    "/workbench/manifest.webmanifest",
    "/workbench/api/gallery",
    "/workbench/api/image",
    "/workbench/api/download",
    "/workbench/api/favorites",
    "/workbench/api/me",
    "/workbench/api/pair",
}
_GALLERY_PREFIXES = ("/workbench/static/", "/workbench/icon/", "/workbench/_pair")


def _gallery_only_path(path: str) -> bool:
    """试用失效后还放行的路径：只读自己的图库 + 页面必需资源。

    注意别用 "/workbench/api/image" 做前缀匹配——它会把 /api/images/delete 也放进来。
    """
    return path in _GALLERY_EXACT or path.startswith(_GALLERY_PREFIXES)


def _clear_token_usage(token_id: str) -> bool:
    with closing(_connect()) as conn:
        cur = conn.execute("UPDATE access_tokens SET used=0 WHERE id=?", (token_id,))
        conn.commit()
        return cur.rowcount > 0


def _update_token_limits(token_id: str, expires_at: float | None, quota: int | None) -> bool:
    with closing(_connect()) as conn:
        cur = conn.execute(
            "UPDATE access_tokens SET expires_at=?, quota=? WHERE id=?", (expires_at, quota, token_id)
        )
        conn.commit()
        return cur.rowcount > 0


def _list_tokens() -> list[dict]:
    current = _current_public_link()
    with closing(_connect()) as conn:
        rows = conn.execute(
            "SELECT id, token, label, link, created_at, last_used, device_id, expires_at, quota, used"
            " FROM access_tokens ORDER BY created_at DESC"
        ).fetchall()
        names = {row["id"]: row["name"] for row in conn.execute("SELECT id, name FROM devices")}
    out = []
    for row in rows:
        info = _token_limits(row)
        out.append({
            "id": row["id"],
            "token": row["token"],
            "label": row["label"],
            "link": row["link"] or "",
            "link_host": _link_host(row["link"] or ""),
            "active": bool(current) and (row["link"] or "") == current,
            "created_at": row["created_at"],
            "last_used": row["last_used"],
            "device_id": row["device_id"],
            "device_name": names.get(row["device_id"] or "", ""),
            "expires_at": info["expires_at"],
            "quota": info["quota"],
            "used": info["used"],
            "remaining": info["remaining"],
            "expired": info["expired"],
            "exhausted": info["exhausted"],
        })
    return out


def _create_token(
    token: str, label: str | None, link: str, expires_at: float | None = None, quota: int | None = None
) -> tuple[str, str]:
    """返回 (新令牌 id, 错误信息)；错误信息为空表示成功。"""
    token = (token or "").strip()
    if len(token) < 3 or len(token) > 60:
        return "", "令牌长度 3~60 个字符"
    if any(ch.isspace() for ch in token):
        return "", "令牌里不能有空格"
    with closing(_connect()) as conn:
        exists = conn.execute(
            "SELECT id FROM access_tokens WHERE lower(token)=lower(?)", (token,)
        ).fetchone()
        if exists is not None:
            return "", "这个令牌已经存在"
        tid = uuid.uuid4().hex[:12]
        conn.execute(
            "INSERT INTO access_tokens(id, token, label, link, created_at, expires_at, quota, used)"
            " VALUES(?,?,?,?,?,?,?,0)",
            (tid, token, (label or "").strip()[:40] or None, link, time.time(), expires_at, quota),
        )
        conn.commit()
    return tid, ""


def _find_token(value: str) -> sqlite3.Row | None:
    """按令牌原文找（大小写不敏感，方便手机输入）。"""
    value = (value or "").strip()
    if not value:
        return None
    with closing(_connect()) as conn:
        return conn.execute(
            "SELECT * FROM access_tokens WHERE lower(token)=lower(?)", (value,)
        ).fetchone()


def _bind_token(token_id: str, device_id: str) -> None:
    with closing(_connect()) as conn:
        conn.execute(
            "UPDATE access_tokens SET device_id=?, last_used=? WHERE id=?",
            (device_id, time.time(), token_id),
        )
        conn.commit()


def _touch_token(token_id: str) -> None:
    with closing(_connect()) as conn:
        conn.execute("UPDATE access_tokens SET last_used=? WHERE id=?", (time.time(), token_id))
        conn.commit()


def _reset_token(token_id: str) -> bool:
    with closing(_connect()) as conn:
        cur = conn.execute("UPDATE access_tokens SET device_id=NULL WHERE id=?", (token_id,))
        conn.commit()
        return cur.rowcount > 0


def _delete_token(token_id: str) -> bool:
    with closing(_connect()) as conn:
        cur = conn.execute("DELETE FROM access_tokens WHERE id=?", (token_id,))
        conn.commit()
        return cur.rowcount > 0


def _token_row(token_id: str) -> sqlite3.Row | None:
    with closing(_connect()) as conn:
        return conn.execute("SELECT * FROM access_tokens WHERE id=?", (token_id,)).fetchone()


_PAIR_FAILS: dict[str, list[float]] = {}


def _pair_throttled(key: str) -> bool:
    now = time.time()
    hits = [stamp for stamp in _PAIR_FAILS.get(key, []) if now - stamp < 600]
    if hits:
        _PAIR_FAILS[key] = hits
    else:
        _PAIR_FAILS.pop(key, None)
    return len(hits) >= 10


def _note_pair_failure(key: str) -> None:
    _PAIR_FAILS.setdefault(key, []).append(time.time())


# --------------------------------------------------------------------------
# 提示词库
# --------------------------------------------------------------------------

PROMPT_KINDS = ("positive", "negative")


def _prompt_kind(value: Any) -> str:
    """kind 只认 positive / negative；旧客户端不带或瞎填的一律按正向。"""
    kind = str(value or "").strip().lower()
    return "negative" if kind == "negative" else "positive"


def _as_flag(value: Any) -> bool:
    """前端可能传 true / 1 / "1" / "true"；其余按 false。"""
    if isinstance(value, str):
        return value.strip().lower() in ("1", "true", "yes", "on")
    return bool(value)


def _prompt_public(row: Any) -> dict:
    return {
        "id": row["id"],
        "text": row["text"],
        "label": row["label"],
        "kind": _prompt_kind(row["kind"]),
        "template": row["template"],
        "owner": row["owner"],
        "shared": bool(row["shared"]),
        "created_at": row["created_at"],
        "updated_at": row["updated_at"] or row["created_at"],
    }


_PROMPT_COLUMNS = "id, text, label, kind, template, owner, shared, created_at, updated_at"


def _get_prompt(pid: str) -> dict | None:
    with closing(_connect()) as conn:
        row = conn.execute(f"SELECT {_PROMPT_COLUMNS} FROM prompts WHERE id=?", (pid,)).fetchone()
    return _prompt_public(row) if row is not None else None


def _list_prompts(owner: str | None = None, kind: str | None = None) -> list[dict]:
    """提示词库统一管理：owner=None 是管理员（全部），否则给「所有共享的 + 自己存的」。"""
    sql = f"SELECT {_PROMPT_COLUMNS} FROM prompts"
    where: list[str] = []
    params: list = []
    if owner is not None:
        where.append("(shared=1 OR owner=?)")
        params.append(owner)
    normalized = str(kind or "").strip().lower()
    if normalized in PROMPT_KINDS:
        where.append("kind=?")
        params.append(normalized)
    if where:
        sql += " WHERE " + " AND ".join(where)
    sql += " ORDER BY created_at DESC"
    with closing(_connect()) as conn:
        rows = conn.execute(sql, tuple(params)).fetchall()
    return [_prompt_public(row) for row in rows]


def _save_prompt(
    text: str,
    label: str | None,
    template: str | None = None,
    owner: str = "",
    kind: str = "positive",
    shared: bool = False,
) -> str:
    pid = uuid.uuid4().hex[:12]
    now = time.time()
    with closing(_connect()) as conn:
        conn.execute(
            "INSERT INTO prompts(id, text, label, kind, template, owner, shared, created_at, updated_at)"
            " VALUES(?,?,?,?,?,?,?,?,?)",
            (
                pid,
                text[:8000],
                (label or "")[:60] or None,
                _prompt_kind(kind),
                (template or "")[:60] or None,
                owner or None,
                1 if shared else 0,
                now,
                now,
            ),
        )
        conn.commit()
    return pid


def _update_prompt(pid: str, fields: dict) -> dict | None:
    """只改白名单里的字段；返回改完的提示词（不存在返回 None）。"""
    allowed = ("text", "label", "kind", "shared")
    sets: list[str] = []
    params: list = []
    for key in allowed:
        if key not in fields:
            continue
        sets.append(f"{key}=?")
        params.append(fields[key])
    if not sets:
        return _get_prompt(pid)
    sets.append("updated_at=?")
    params.append(time.time())
    params.append(pid)
    with closing(_connect()) as conn:
        cur = conn.execute(f"UPDATE prompts SET {', '.join(sets)} WHERE id=?", tuple(params))
        conn.commit()
        if cur.rowcount <= 0:
            return None
    return _get_prompt(pid)


def _delete_prompt(pid: str, owner: str | None = None) -> bool:
    with closing(_connect()) as conn:
        if owner is None:
            cur = conn.execute("DELETE FROM prompts WHERE id=?", (pid,))
        else:
            cur = conn.execute("DELETE FROM prompts WHERE id=? AND owner=?", (pid, owner))
        conn.commit()
        return cur.rowcount > 0


# --------------------------------------------------------------------------
# 生成
# --------------------------------------------------------------------------

def _base_url() -> str:
    port = getattr(PromptServer.instance, "port", None) or 8188
    return f"http://127.0.0.1:{port}"


def _coerce(spec: dict, value: Any) -> Any:
    kind = spec.get("type")
    label = spec.get("label") or spec.get("input")

    if kind == "number":
        if isinstance(value, bool):
            raise ValueError(f"{label}：需要数值")
        if spec.get("integer"):
            try:
                num = int(value)
            except (TypeError, ValueError):
                num = int(float(value))
        else:
            num = float(value)
        lo, hi = spec.get("min"), spec.get("max")
        # 数值越界不报错，直接夹到合法区间：种子这类默认值可能来自旧工作流，
        # 直接拒绝会让用户看到“种子不能大于…”然后整单失败
        if lo is not None and num < lo:
            num = lo
        if hi is not None and num > hi:
            num = hi
        return num

    if kind == "bool":
        return bool(value)

    if kind == "select":
        options = spec.get("options") or []
        if options and value not in options:
            raise ValueError(f"{label}：不在可选项里")
        return value

    if kind == "image":
        if not isinstance(value, str) or not value.strip():
            raise ValueError(f"{label}：请先上传图片")
        if ".." in value or value.startswith(("/", "\\")):
            raise ValueError(f"{label}：文件名非法")
        return value

    return str(value)


def _is_default_value(spec: dict, raw: Any) -> bool:
    """客户端把模板默认值原样回传时，当成「用户没动过这个参数」。"""
    default = spec.get("default")
    if default is None or raw is None:
        return False
    try:
        return float(raw) == float(default)
    except (TypeError, ValueError):
        return str(raw).strip() == str(default).strip()


def _values_for_item(
    specs: list[dict], values: dict, used_seeds: set[int], vary_seed: bool = False
) -> dict:
    """算一批生成用的参数。

    种子类参数在三种情况下重新随机：没填、回传的是模板默认值（老客户端就是原样回传）、
    或者客户端明确要求换种子（「按这条再来一张」）。同一批里不重复，避免 ComfyUI 命中缓存
    把同一张图返回给每一条 batch。
    """
    item = dict(values)
    for spec in specs:
        if not spec.get("random") or spec.get("type") != "number":
            continue
        key = spec.get("key") or f"{spec.get('node')}.{spec.get('input')}"
        raw = item.get(key)
        if not vary_seed and raw not in (None, "") and not _is_default_value(spec, raw):
            continue
        lo = int(spec.get("min") or 0)
        hi = int(spec.get("max") or 2147483647)
        lo, hi = min(lo, hi), max(lo, hi)
        value = random.randint(lo, hi)
        for _ in range(16):
            if value not in used_seeds:
                break
            value = random.randint(lo, hi)
        used_seeds.add(value)
        item[key] = value
    return item


def _apply_params(prompt: dict, specs: list[dict], values: dict) -> dict:
    for spec in specs:
        key = spec.get("key") or f"{spec.get('node')}.{spec.get('input')}"
        node_id = str(spec.get("node"))
        input_name = spec.get("input")

        if key in values and values[key] is not None and (values[key] != "" or spec.get("type") == "text"):
            raw = values[key]
        elif spec.get("random") and spec.get("type") == "number":
            lo = int(spec.get("min") or 0)
            hi = int(spec.get("max") or 2147483647)
            raw = random.randint(min(lo, hi), max(lo, hi))
        else:
            # 用户没填就沿用发布时的值，不要用 manifest 里的 default 覆盖
            continue

        node = prompt.get(node_id)
        if not isinstance(node, dict):
            raise ValueError(f"模板里没有节点 {node_id}")
        inputs = node.setdefault("inputs", {})
        if input_name not in inputs:
            raise ValueError(f"节点 {node_id} 没有输入 {input_name}")
        inputs[input_name] = _coerce(spec, raw)
    return prompt


def _guest_values(specs: list[dict], values: dict) -> dict:
    """普通设备只能改提示词和自己上传的参考图，其余参数一律用模板里的值（前端会锁，服务端也得认）。"""
    editable = {
        spec.get("key") or f"{spec.get('node')}.{spec.get('input')}"
        for spec in specs
        if spec.get("type") in ("text", "image")
    }
    return {key: value for key, value in values.items() if key in editable}


async def _submit(session: aiohttp.ClientSession, prompt: dict) -> str:
    async with session.post(f"{_base_url()}/prompt", json={"prompt": prompt, "client_id": "comfyui-workbench"}) as resp:
        text = await resp.text()
        if resp.status != 200:
            raise RuntimeError(f"提交失败（{resp.status}）：{text[:300]}")
        data = json.loads(text)
        if data.get("node_errors"):
            raise RuntimeError(f"节点错误：{json.dumps(data['node_errors'], ensure_ascii=False)[:300]}")
        return data["prompt_id"]


async def _history(session: aiohttp.ClientSession, prompt_id: str) -> dict | None:
    async with session.get(f"{_base_url()}/history/{prompt_id}") as resp:
        if resp.status != 200:
            return None
        data = await resp.json()
        return data.get(prompt_id)


def _extract_images(history: dict) -> list[dict]:
    images: list[dict] = []
    for node_output in (history.get("outputs") or {}).values():
        if not isinstance(node_output, dict):
            continue
        for key in ("images", "gifs", "videos"):
            for item in node_output.get(key) or []:
                if isinstance(item, dict) and item.get("filename"):
                    images.append({
                        "filename": item["filename"],
                        "subfolder": item.get("subfolder", ""),
                        "type": item.get("type", "output"),
                        "kind": key,
                    })
    return images


_ILLEGAL_PATH_CHARS = re.compile(r'[<>:"|?*]')
_DATE_TOKEN = re.compile(r"%date:([^%]+)%")


def _expand_filename_tokens(value: str) -> str:
    def replace(match: re.Match) -> str:
        fmt = match.group(1)
        for token, directive in (
            ("yyyy", "%Y"), ("yy", "%y"), ("MM", "%m"), ("dd", "%d"),
            ("HH", "%H"), ("hh", "%I"), ("mm", "%M"), ("ss", "%S"),
        ):
            fmt = fmt.replace(token, directive)
        try:
            return time.strftime(fmt)
        except ValueError:
            return time.strftime("%Y-%m-%d")

    return _DATE_TOKEN.sub(replace, value)


def _safe_filename_prefix(value: str) -> str:
    parts = []
    for part in _expand_filename_tokens(value).replace("\\", "/").split("/"):
        cleaned = _ILLEGAL_PATH_CHARS.sub("_", part.strip())
        if cleaned:
            parts.append(cleaned)
    return "/".join(parts) or "workbench"


def _safe_slug(value: str) -> str:
    text = re.sub(r"[^0-9A-Za-z._-]+", "-", (value or "").strip())
    return text.strip("-._")[:40] or "workbench"


def _apply_filename_policy(prompt: dict, template_name: str, run_id: str) -> None:
    """统一出图文件名：`image/<日期>/<时分秒>_<模板名>_<runid 前 6 位>`。

    ComfyUI 会在后面追加 `_00001_` 序号。这样：
    - 文件名里永远带时间戳，**删图之后再生成不会复用旧名字**（旧代码只对 zimage 做了，qwen / qwen-t2i
      还是固定前缀，删图后序号从 00001 重来，客户端的图片缓存就指向了历史图）；
    - runid 后缀保证同一秒内的两次提交也不会撞名；
    - 不管工作流自己写的是什么 prefix，这里统一覆盖，新模板也不会漏。
    """
    slug = _safe_slug(template_name)
    stamp = time.strftime("%Y-%m-%d")
    clock = time.strftime("%H%M%S")
    tail = (run_id or "")[:6]
    prefix = f"image/{stamp}/{clock}_{slug}_{tail}"
    for node in prompt.values():
        if not isinstance(node, dict):
            continue
        inputs = node.get("inputs")
        if isinstance(inputs, dict) and "filename_prefix" in inputs:
            inputs["filename_prefix"] = prefix


def _sanitize_prompt(prompt: dict) -> None:
    """把 filename_prefix 里的日期 token 展开、非法字符替换掉。

    工作流里常见 image/%date:yyyy-MM-dd%/%date:hhmmss% 这种写法，
    未经展开直接给 ComfyUI 会因 Windows 目录名含冒号而报 NotADirectoryError。
    """
    for node in prompt.values():
        if not isinstance(node, dict):
            continue
        inputs = node.get("inputs")
        if not isinstance(inputs, dict):
            continue
        prefix = inputs.get("filename_prefix")
        if isinstance(prefix, str) and ("%" in prefix or _ILLEGAL_PATH_CHARS.search(prefix)):
            fixed = _safe_filename_prefix(prefix)
            inputs["filename_prefix"] = fixed
            LOGGER.info("workbench: filename_prefix %r -> %r", prefix, fixed)


def _history_error(history: dict) -> str:
    status = history.get("status") or {}
    for entry in status.get("messages") or []:
        if not isinstance(entry, (list, tuple)) or len(entry) != 2:
            continue
        event, payload = entry
        if event == "execution_error" and isinstance(payload, dict):
            message = str(payload.get("exception_message") or payload.get("exception_type") or "").strip()
            node = str(payload.get("node_type") or payload.get("node_id") or "").strip()
            text = f"{node}: {message}".strip(": ").strip()
            return text[:300] or "执行出错"
    return "执行出错，详见 ComfyUI 控制台"


_CANCEL_RUNS: set[str] = set()


async def _run_batch(run_id: str, template: dict, values: dict, batch: int, vary_seed: bool = False) -> None:
    base_prompt = json.loads(template["prompt_json"])
    specs = json.loads(template["manifest_json"]).get("params") or []
    items: list[dict] = [
        {"index": i, "status": "queued", "prompt_id": None, "images": [], "error": None}
        for i in range(batch)
    ]
    final_status = "error"
    used_seeds: set[int] = set()
    LOGGER.info("workbench: run %s batch=%s vary_seed=%s", run_id, batch, vary_seed)

    try:
        timeout = aiohttp.ClientTimeout(total=None, connect=10, sock_read=120)
        async with aiohttp.ClientSession(timeout=timeout) as session:
            for i in range(batch):
                if run_id in _CANCEL_RUNS:
                    break
                prompt = copy.deepcopy(base_prompt)
                item_values = _values_for_item(specs, values, used_seeds, vary_seed)
                try:
                    _apply_params(prompt, specs, item_values)
                    _apply_filename_policy(prompt, template["name"], run_id)
                    _sanitize_prompt(prompt)
                    seed_keys = [key for key in item_values if "seed" in key.lower()]
                    if seed_keys:
                        LOGGER.info(
                            "workbench: item %s/%s seeds=%s",
                            i + 1, batch, {key: item_values[key] for key in seed_keys},
                        )
                except Exception as exc:  # noqa: BLE001 - 单条失败不应中断整批
                    items[i].update(status="error", error=str(exc))
                    _update_run(run_id, "running", items)
                    continue
                try:
                    items[i]["prompt_id"] = await _submit(session, prompt)
                    items[i]["status"] = "running"
                except Exception as exc:  # noqa: BLE001
                    items[i].update(status="error", error=str(exc))
                _update_run(run_id, "running", items)

            pending = [item for item in items if item["status"] == "running"]
            deadline = time.time() + RUN_TIMEOUT
            while pending and time.time() < deadline:
                if run_id in _CANCEL_RUNS:
                    for item in pending:
                        item["status"] = "cancelled"
                        item["error"] = "已取消"
                    pending.clear()
                    break
                for item in list(pending):
                    history = await _history(session, item["prompt_id"])
                    if not history:
                        continue
                    status = history.get("status") or {}
                    if status.get("status_str") == "error":
                        item["status"] = "error"
                        item["error"] = _history_error(history)
                        pending.remove(item)
                    elif status.get("completed"):
                        item["status"] = "done"
                        item["images"] = _extract_images(history)
                        pending.remove(item)
                _update_run(run_id, "running", items)
                await asyncio.sleep(POLL_INTERVAL)

            for item in pending:
                item["status"] = "timeout"
                item["error"] = "超时未完成"
            pending.clear()

        statuses = [item["status"] for item in items]
        if statuses and all(s == "done" for s in statuses):
            final_status = "done"
        elif statuses and all(s == "cancelled" for s in statuses):
            final_status = "cancelled"
        elif all(s in ("error", "timeout", "cancelled") for s in statuses):
            final_status = "error"
        else:
            final_status = "partial"
    except Exception as exc:  # noqa: BLE001
        LOGGER.exception("workbench run failed")
        final_status = "error"
        items.append({"index": -1, "status": "error", "prompt_id": None, "images": [], "error": str(exc)})
    finally:
        _CANCEL_RUNS.discard(run_id)
        _update_run(run_id, final_status, items, finished=True)
        if final_status in ("done", "partial"):
            warm = asyncio.create_task(_warm_thumbnails(items))
            _TASKS.add(warm)
            warm.add_done_callback(_TASKS.discard)


# --------------------------------------------------------------------------
# 路由
# --------------------------------------------------------------------------

routes = PromptServer.instance.routes


def _json_error(message: str, status: int = 400) -> web.Response:
    return web.json_response({"ok": False, "error": message}, status=status)


_NO_CACHE = {"Cache-Control": "no-cache, no-store, must-revalidate"}


def _template_allowed(access: dict, tid: str) -> bool:
    allowed = access["templates"]
    return allowed is None or tid in allowed


_RUNS_VERSION = 0
_RUN_IMAGE_INDEX: dict[str, str] = {}
_RUN_IMAGE_VERSION = -1


def _bump_runs_version() -> None:
    """runs 里的图片变了（新出图/删图）就让下面那张「图片→模板」的表过期。"""
    global _RUNS_VERSION
    _RUNS_VERSION += 1


def _run_image_index() -> dict[str, str]:
    """图片 key → 出这张图的设备身份，图库、取图、下载、收藏都按它判断归属。"""
    global _RUN_IMAGE_INDEX, _RUN_IMAGE_VERSION
    if _RUN_IMAGE_VERSION != _RUNS_VERSION:
        index: dict[str, str] = {}
        with closing(_connect()) as conn:
            rows = conn.execute("SELECT owner, items_json FROM runs").fetchall()
        for row in rows:
            owner = row["owner"] or ""
            if not owner:
                continue
            try:
                items = json.loads(row["items_json"])
            except ValueError:
                continue
            for item in items:
                for image in item.get("images") or []:
                    if isinstance(image, dict):
                        index[_fav_key(image)] = owner
        _RUN_IMAGE_INDEX = index
        _RUN_IMAGE_VERSION = _RUNS_VERSION
    return _RUN_IMAGE_INDEX


def _input_owner(key: str) -> str | None:
    """上传的参考图归谁。None = 升级前的老文件（没有记录），按共享资产处理。"""
    with closing(_connect()) as conn:
        row = conn.execute("SELECT owner FROM input_owners WHERE key=?", (key,)).fetchone()
    return row["owner"] if row else None


def _record_input_owner(key: str, owner: str) -> None:
    with closing(_connect()) as conn:
        conn.execute(
            "INSERT OR REPLACE INTO input_owners (key, owner, created_at) VALUES (?,?,?)",
            (key, owner or "", time.time()),
        )
        conn.commit()


def _image_allowed(owner: str | None, image: dict) -> bool:
    """owner=None 是管理员/本机，能看全部；普通设备只看自己出的图 / 自己上传的参考图。"""
    if owner is None:
        return True
    if (image.get("type") or "output") == "input":
        recorded = _input_owner(_fav_key(image))
        # 老文件（升级前上传、没有归属记录）仍按共享资产放行；新上传的只给上传者
        return recorded is None or recorded == owner
    return _run_image_index().get(_fav_key(image)) == owner


@routes.get("/workbench")
@routes.get("/workbench/")
async def workbench_page(request: web.Request) -> web.Response:
    return web.FileResponse(os.path.join(_MOBILE_DIR, "index.html"), headers=_NO_CACHE)


@routes.get("/workbench/admin")
async def workbench_admin(request: web.Request) -> web.Response:
    if _is_public_entry(request) or not _request_access(request)["admin"]:
        return web.Response(status=403, text=_ADMIN_DENIED_PAGE, content_type="text/html")
    return web.FileResponse(os.path.join(_MOBILE_DIR, "admin.html"), headers=_NO_CACHE)


@routes.get("/workbench/sw.js")
async def workbench_sw(request: web.Request) -> web.Response:
    """service worker 必须从 /workbench/ 下提供，scope 才能覆盖整个工作台。"""
    return web.FileResponse(
        os.path.join(_MOBILE_DIR, "sw.js"),
        headers={**_NO_CACHE, "Service-Worker-Allowed": "/workbench/", "Content-Type": "application/javascript"},
    )


@routes.get("/workbench/static/{name}")
async def workbench_static(request: web.Request) -> web.Response:
    name = request.match_info["name"]
    if name not in {"app.js", "style.css", "admin.js", "pair.js", "sw.js"}:
        raise web.HTTPNotFound()
    return web.FileResponse(os.path.join(_MOBILE_DIR, name), headers=_NO_CACHE)


def _make_icon(path: str, size: int) -> None:
    try:
        from PIL import Image, ImageDraw

        image = Image.new("RGBA", (size, size), (17, 17, 20, 255))
        draw = ImageDraw.Draw(image)
        pad = int(size * 0.14)
        draw.rounded_rectangle(
            [pad, pad, size - pad, size - pad],
            radius=int(size * 0.22),
            fill=(91, 140, 255, 255),
        )
        center = size // 2
        outer = int(size * 0.17)
        draw.ellipse(
            [center - outer, center - outer, center + outer, center + outer],
            fill=(255, 255, 255, 235),
        )
        inner = int(size * 0.07)
        draw.ellipse(
            [center - inner, center - inner, center + inner, center + inner],
            fill=(17, 17, 20, 255),
        )
        os.makedirs(os.path.dirname(path), exist_ok=True)
        image.save(path, "PNG")
    except Exception:  # noqa: BLE001 - 图标生成失败不影响主流程
        LOGGER.exception("workbench: 图标生成失败")


@routes.get("/workbench/icon/{size}")
async def workbench_icon(request: web.Request) -> web.Response:
    try:
        size = int(request.match_info["size"])
    except ValueError:
        raise web.HTTPNotFound()
    if size not in (180, 192, 512):
        raise web.HTTPNotFound()
    path = os.path.join(_DATA_DIR, "icons", f"icon-{size}.png")
    if not os.path.isfile(path):
        await asyncio.get_running_loop().run_in_executor(None, _make_icon, path, size)
    if not os.path.isfile(path):
        raise web.HTTPNotFound()
    return web.FileResponse(
        path, headers={"Content-Type": "image/png", "Cache-Control": "public, max-age=604800"}
    )


@routes.get("/workbench/manifest.webmanifest")
async def workbench_manifest(request: web.Request) -> web.Response:
    manifest = {
        "name": "ComfyUI 工作台",
        "short_name": "工作台",
        "start_url": "/workbench/",
        "scope": "/workbench/",
        "display": "standalone",
        "orientation": "portrait",
        "background_color": "#111114",
        "theme_color": "#111114",
        "icons": [
            {"src": "/workbench/icon/192", "sizes": "192x192", "type": "image/png"},
            {"src": "/workbench/icon/512", "sizes": "512x512", "type": "image/png"},
            {"src": "/workbench/icon/512", "sizes": "512x512", "type": "image/png", "purpose": "maskable"},
        ],
    }
    return web.Response(
        text=json.dumps(manifest, ensure_ascii=False),
        content_type="application/manifest+json",
        headers=_NO_CACHE,
    )


@routes.get("/workbench/_pair")
async def workbench_pair_page(request: web.Request) -> web.Response:
    return web.FileResponse(os.path.join(_MOBILE_DIR, "pair.html"), headers=_NO_CACHE)


@routes.get("/workbench/api/pair")
@routes.post("/workbench/api/pair")
async def api_pair(request: web.Request) -> web.Response:
    ua = request.headers.get("User-Agent", "")
    device_id = _device_key(request)
    public = request.headers.get("X-Workbench-Public") == "1"

    if not _pairing_enabled():
        return web.json_response({"ok": True, "approved": True, "pairing": False})

    row = _device_row(device_id) if device_id else None
    if row is not None:
        reason = _device_limit_reason(device_id)
        if reason:
            return web.json_response({
                "ok": True,
                "approved": False,
                "pairing": True,
                "blocked": reason,
                "blocked_title": "试用已结束",
                "device": device_id,
                "name": row["name"],
            })
        if row["status"] == "rejected":
            return web.json_response({
                "ok": True,
                "approved": False,
                "pairing": True,
                "blocked": "管理员拒绝了这台设备，请联系管理员重新授权",
                "blocked_title": "未获授权",
                "device": device_id,
                "name": row["name"],
                "reapply": True,
            })
        if row["status"] == "approved":
            _touch_device(device_id)
            return web.json_response({"ok": True, "approved": True, "pairing": True, "device": device_id, "name": row["name"]})
        return web.json_response({
            "ok": True,
            "approved": False,
            "pairing": True,
            "device": device_id,
            "name": row["name"],
            "status": row["status"],
        })

    # 公网来的新设备：先过邀请令牌（还要和当前公网链接对得上），不对连记录都不建
    if public:
        supplied = await _pair_access_value(request)
        if not supplied:
            return web.json_response({
                "ok": True, "approved": False, "pairing": True, "need_token": True,
            })
        key = _public_client_addr(request)
        if _pair_throttled(key):
            return web.json_response({"ok": False, "error": "尝试次数太多，请 10 分钟后再试"}, status=429)

        token_row = _find_token(supplied)
        link = _current_public_link()
        error = ""
        if token_row is None:
            error = "令牌不对，请核对大小写和空格"
        elif token_row["device_id"]:
            error = "这个令牌已经有人领用了，找管理员要一个新的"
        elif not link or (token_row["link"] or "") != link:
            error = "这个令牌不是这条公网链接的（链接变过），找管理员要新的"
        else:
            info = _token_limits(token_row)
            if info["expired"]:
                error = "这个令牌已经过期了，找管理员续期"
            elif info["exhausted"]:
                error = "这个令牌的试用张数已经用完了，找管理员加额度"
        if error:
            _note_pair_failure(key)
            return web.json_response({
                "ok": True, "approved": False, "pairing": True, "need_token": True,
                "error": error,
            })
        new_id = uuid.uuid4().hex[:16]
        name = _guess_device_name(ua)
        _create_device(new_id, name, ua, token_row["id"])
        _bind_token(token_row["id"], new_id)
        LOGGER.info("workbench: public device %s paired with token %s", new_id, token_row["id"])
        response = web.json_response({
            "ok": True,
            "approved": False,
            "pairing": True,
            "device": new_id,
            "name": name,
        })
        response.set_cookie("wb_device", new_id, max_age=365 * 24 * 3600, httponly=True, samesite="Lax")
        return response

    if not device_id:
        device_id = uuid.uuid4().hex[:16]
        name = _guess_device_name(ua)
        _create_device(device_id, name, ua)
        response = web.json_response({
            "ok": True,
            "approved": False,
            "pairing": True,
            "device": device_id,
            "name": name,
        })
        response.set_cookie("wb_device", device_id, max_age=365 * 24 * 3600, httponly=True, samesite="Lax")
        return response

    _create_device(device_id, _guess_device_name(ua), ua)
    return web.json_response({
        "ok": True, "approved": False, "pairing": True,
        "device": device_id, "name": _guess_device_name(ua),
    })


async def _pair_access_value(request: web.Request) -> str:
    """邀请令牌可以放在查询串（GET 轮询）或 JSON（表单提交）。"""
    value = str(request.query.get("access") or "").strip()
    if value:
        return value
    if request.method != "POST":
        return ""
    try:
        data = await request.json()
    except (ValueError, aiohttp.ContentTypeError):
        return ""
    if not isinstance(data, dict):
        return ""
    return str(data.get("access") or "").strip()


def _parse_days(value: Any) -> tuple[bool, float | None, str]:
    """有效期（天）：空/0 = 永久；返回 (合法, 到期时间戳, 错误)。老接口用。"""
    if value is None or value == "":
        return True, None, ""
    try:
        days = float(value)
    except (TypeError, ValueError):
        return False, None, "有效期要填天数"
    if days < 0:
        return False, None, "有效期不能是负数"
    if days == 0:
        return True, None, ""
    if days > 3650:
        return False, None, "有效期最长 3650 天"
    return True, time.time() + days * 86400, ""


_EXPIRY_FORMATS = (
    "%Y-%m-%dT%H:%M",
    "%Y-%m-%dT%H:%M:%S",
    "%Y-%m-%d %H:%M",
    "%Y-%m-%d %H:%M:%S",
    "%Y-%m-%d",
)


def _parse_expiry(value: Any) -> tuple[bool, float | None, str]:
    """有效期：datetime-local 字符串 / epoch 秒 / 空（永久）。"""
    if value is None or value == "":
        return True, None, ""
    if isinstance(value, (int, float)):
        stamp = float(value)
        return True, (stamp if stamp > 0 else None), ""

    text = str(value).strip()
    if not text:
        return True, None, ""
    try:
        stamp = float(text)
    except ValueError:
        stamp = 0.0
    else:
        return True, (stamp if stamp > 0 else None), ""

    for fmt in _EXPIRY_FORMATS:
        try:
            parsed = time.strptime(text, fmt)
        except ValueError:
            continue
        return True, time.mktime(parsed), ""
    return False, None, "有效期格式不对，请用时间选择器"


def _parse_quota(value: Any) -> tuple[bool, int | None, str]:
    """张数上限：空 = 不限。"""
    if value is None or value == "":
        return True, None, ""
    try:
        quota = int(value)
    except (TypeError, ValueError):
        return False, None, "张数要填整数"
    if quota < 0:
        return False, None, "张数不能是负数"
    if quota > 100000:
        return False, None, "张数上限太大"
    return True, quota, ""


@routes.get("/workbench/api/tokens")
async def api_tokens(request: web.Request) -> web.Response:
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    return web.json_response({
        "ok": True,
        "tokens": _list_tokens(),
        "link": _current_public_link(),
    })


@routes.post("/workbench/api/tokens")
async def api_token_create(request: web.Request) -> web.Response:
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    link = _current_public_link()
    if not link:
        return _json_error("先开启「公网试用」：令牌要绑定到当前这条公网链接")
    try:
        data = await request.json()
    except (ValueError, aiohttp.ContentTypeError):
        return _json_error("请求体不是合法 JSON")
    if not isinstance(data, dict):
        return _json_error("请求体必须是对象")

    ok, expires_at, error = _parse_expiry(data.get("expires_at")) if "expires_at" in data else _parse_days(data.get("days"))
    if not ok:
        return _json_error(error)
    ok, quota, error = _parse_quota(data.get("images"))
    if not ok:
        return _json_error(error)

    token_id, error = _create_token(
        str(data.get("token") or ""), str(data.get("label") or ""), link, expires_at, quota
    )
    if error:
        return _json_error(error)
    return web.json_response({"ok": True, "id": token_id, "link": link, "tokens": _list_tokens()})


@routes.patch("/workbench/api/tokens/{tid}")
async def api_token_update(request: web.Request) -> web.Response:
    """改令牌额度（有效期 / 张数上限），不动绑定关系。"""
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    token_id = request.match_info["tid"]
    row = _token_row(token_id)
    if row is None:
        return _json_error("令牌不存在", 404)
    try:
        data = await request.json()
    except (ValueError, aiohttp.ContentTypeError):
        return _json_error("请求体不是合法 JSON")
    if not isinstance(data, dict):
        return _json_error("请求体必须是对象")

    expires_at = row["expires_at"]
    quota = row["quota"]
    if "expires_at" in data:
        ok, expires_at, error = _parse_expiry(data.get("expires_at"))
        if not ok:
            return _json_error(error)
    elif "days" in data:
        ok, expires_at, error = _parse_days(data.get("days"))
        if not ok:
            return _json_error(error)
    if "images" in data:
        ok, quota, error = _parse_quota(data.get("images"))
        if not ok:
            return _json_error(error)

    _update_token_limits(token_id, expires_at, quota)
    return web.json_response({"ok": True, "tokens": _list_tokens()})


@routes.post("/workbench/api/tokens/{tid}/clear-usage")
async def api_token_clear_usage(request: web.Request) -> web.Response:
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    if not _clear_token_usage(request.match_info["tid"]):
        return _json_error("令牌不存在", 404)
    return web.json_response({"ok": True, "tokens": _list_tokens()})


@routes.post("/workbench/api/tokens/{tid}/reset")
async def api_token_reset(request: web.Request) -> web.Response:
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    if not _reset_token(request.match_info["tid"]):
        return _json_error("令牌不存在", 404)
    return web.json_response({"ok": True, "tokens": _list_tokens()})


@routes.delete("/workbench/api/tokens/{tid}")
async def api_token_delete(request: web.Request) -> web.Response:
    """删令牌 = 这个人失去访问权：绑定的设备 + 当初邀请进来但被「重置」解绑的设备一起撤销。"""
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    token_id = request.match_info["tid"]
    row = _token_row(token_id)
    if row is None:
        return _json_error("令牌不存在", 404)

    with closing(_connect()) as conn:
        targets = [
            item["id"]
            for item in conn.execute(
                "SELECT id FROM devices WHERE id=? OR invite_token=?",
                (row["device_id"] or "", token_id),
            )
        ]
    revoked: list[str] = []
    for device_id in targets:
        device = _device_row(device_id)
        if device is not None:
            revoked.append((device["name"] or device_id)[:60])
        _delete_device(device_id)
    _delete_token(token_id)
    LOGGER.info(
        "workbench: token deleted, revoked %s device(s): %s",
        len(revoked),
        ", ".join(revoked) or "-",
    )
    return web.json_response({"ok": True, "revoked": "、".join(revoked), "tokens": _list_tokens()})


@routes.post("/workbench/api/pair/reapply")
async def api_pair_reapply(request: web.Request) -> web.Response:
    """被拒绝过的设备重新排队：rejected -> pending，管理员会在「设备授权」里再看到它。

    注意：只对「被拒绝」生效；试用到期 / 张数用完 / 已被删除的设备不会因为点一下就恢复。
    """
    if not _pairing_enabled():
        return web.json_response({"ok": True, "approved": True, "pairing": False})
    device_id = _device_key(request)
    row = _device_row(device_id) if device_id else None
    if row is None:
        return web.json_response({
            "ok": True,
            "approved": False,
            "pairing": True,
            "reapply": True,
            "blocked_title": "需要重新配对",
            "blocked": "这台设备的记录不在了，请刷新页面重新配对",
        })
    reason = _device_limit_reason(device_id)
    if reason:
        return web.json_response({
            "ok": True,
            "approved": False,
            "pairing": True,
            "blocked": reason,
            "blocked_title": "试用已结束",
        })
    was = row["status"]
    if was == "rejected":
        with closing(_connect()) as conn:
            conn.execute(
                "UPDATE devices SET status='pending', last_seen=?, last_addr=? WHERE id=?",
                (time.time(), (request.remote or "").strip(), device_id),
            )
            conn.commit()
        LOGGER.info("workbench: device %s re-applied after rejection", device_id)
    return web.json_response({
        "ok": True,
        "approved": was == "approved",
        "pairing": True,
        "device": device_id,
        "name": row["name"],
        "status": "pending" if was == "rejected" else was,
        "reapplied": was == "rejected",
    })


@routes.get("/workbench/api/devices")
async def api_devices(request: web.Request) -> web.Response:
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    return web.json_response({"ok": True, "devices": _list_devices()})


@routes.patch("/workbench/api/devices/{did}")
async def api_device_access(request: web.Request) -> web.Response:
    """改单台设备能看到什么：管理员开关、可见工作流清单（null = 全部）。"""
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    device_id = request.match_info["did"]
    try:
        data = await request.json()
    except json.JSONDecodeError:
        return _json_error("请求体不是合法 JSON")
    if not isinstance(data, dict):
        return _json_error("请求体必须是对象")
    if _device_row(device_id) is None:
        return _json_error("设备不存在", 404)

    if "admin" in data:
        _set_device_admin(device_id, bool(data.get("admin")))
    if "templates" in data:
        templates = data.get("templates")
        if templates is not None and not isinstance(templates, list):
            return _json_error("templates 必须是数组或 null")
        _set_device_templates(device_id, None if templates is None else [str(item) for item in templates])

    device = next((item for item in _list_devices() if item["id"] == device_id), None)
    return web.json_response({"ok": True, "device": device})


@routes.post("/workbench/api/devices/{did}/{action}")
async def api_device_action(request: web.Request) -> web.Response:
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    device_id = request.match_info["did"]
    action = request.match_info["action"]
    if action == "approve":
        if not _set_device_status(device_id, "approved"):
            return _json_error("设备不存在", 404)
        LOGGER.info("workbench: approved device %s", device_id)
        return web.json_response({"ok": True})
    if action == "reject":
        if not _set_device_status(device_id, "rejected"):
            return _json_error("设备不存在", 404)
        _unbind_tokens_for_device(device_id)
        return web.json_response({"ok": True})
    return _json_error("未知操作", 400)


@routes.delete("/workbench/api/devices/{did}")
async def api_device_delete(request: web.Request) -> web.Response:
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    if not _delete_device(request.match_info["did"]):
        return _json_error("设备不存在", 404)
    return web.json_response({"ok": True})


@routes.get("/workbench/api/prompts")
async def api_prompts(request: web.Request) -> web.Response:
    """提示词库：管理员看全部；普通账号看「所有共享的 + 自己的」。

    `?kind=positive|negative|all`（缺省 all）按正/反向过滤；老客户端不带 kind 也能用。
    """
    access = _request_access(request)
    kind = str(request.query.get("kind") or "").strip().lower()
    prompts = _list_prompts(
        None if access["admin"] else _request_owner(request),
        kind if kind in PROMPT_KINDS else None,
    )
    return web.json_response({"ok": True, "prompts": prompts, "admin": access["admin"]})


@routes.post("/workbench/api/prompts")
async def api_prompt_save(request: web.Request) -> web.Response:
    try:
        data = await request.json()
    except json.JSONDecodeError:
        return _json_error("请求体不是合法 JSON")
    if not isinstance(data, dict):
        return _json_error("请求体必须是对象")
    text = str(data.get("text") or "").strip()
    if not text:
        return _json_error("提示词不能为空")
    access = _request_access(request)
    template = str(data.get("template") or "").strip()
    if template:
        if access["templates"] is not None:
            allowed_names = {
                item["name"] for item in _list_templates() if item["id"] in access["templates"]
            }
            if template not in allowed_names:
                return _json_error("没有这个工作流的权限", 403)
    # 共享只有管理员能开：普通账号存的一律只归自己
    shared = _as_flag(data.get("shared", True)) if access["admin"] else False
    pid = _save_prompt(
        text,
        str(data.get("label") or "").strip() or None,
        template or None,
        _request_owner(request),
        _prompt_kind(data.get("kind")),
        shared,
    )
    return web.json_response({"ok": True, "id": pid, "prompt": _get_prompt(pid)}, status=201)


@routes.patch("/workbench/api/prompts/{pid}")
async def api_prompt_update(request: web.Request) -> web.Response:
    """改提示词：只有 owner 或管理员能改；普通账号不能把 shared 改成 true。"""
    try:
        data = await request.json()
    except json.JSONDecodeError:
        return _json_error("请求体不是合法 JSON")
    if not isinstance(data, dict):
        return _json_error("请求体必须是对象")
    access = _request_access(request)
    pid = request.match_info["pid"]
    row = _get_prompt(pid)
    if row is None:
        return _json_error("提示词不存在", 404)
    owner = None if access["admin"] else _request_owner(request)
    if owner is not None and (row.get("owner") or "") != owner:
        return _json_error("只能改自己的提示词", 403)

    fields: dict = {}
    if "text" in data:
        text = str(data.get("text") or "").strip()
        if not text:
            return _json_error("提示词不能为空")
        fields["text"] = text[:8000]
    if "label" in data:
        fields["label"] = (str(data.get("label") or "").strip())[:60] or None
    if "kind" in data:
        fields["kind"] = _prompt_kind(data.get("kind"))
    if "shared" in data:
        shared = _as_flag(data.get("shared"))
        if shared and not access["admin"]:
            return _json_error("只有管理员能共享提示词", 403)
        fields["shared"] = 1 if shared else 0
    updated = _update_prompt(pid, fields)
    if updated is None:
        return _json_error("提示词不存在", 404)
    return web.json_response({"ok": True, "prompt": updated})


@routes.delete("/workbench/api/prompts/{pid}")
async def api_prompt_delete(request: web.Request) -> web.Response:
    access = _request_access(request)
    owner = None if access["admin"] else _request_owner(request)
    if not _delete_prompt(request.match_info["pid"], owner):
        return _json_error("提示词不存在", 404)
    return web.json_response({"ok": True})


@routes.post("/workbench/api/login")
async def api_login(request: web.Request) -> web.Response:
    """App / 网页用账号密码登录，成功后下发 wb_session Cookie。"""
    try:
        data = await request.json()
    except json.JSONDecodeError:
        return _json_error("请求体不是合法 JSON")
    username = str(data.get("username") or "").strip()
    password = str(data.get("password") or "")
    source = _auth_source(request)
    if _auth_blocked(source):
        return _too_many_attempts(False)
    row = _login_account(username, password) if username else None
    if row is None:
        _note_auth_failure(source)
        return _json_error("用户名或密码不对", 401)
    _clear_auth_failures(source)
    session = _session_create(row["id"])
    response = web.json_response({"ok": True, "account": _account_public(row)})
    response.set_cookie(
        SESSION_COOKIE, session, max_age=SESSION_DAYS * 86400, httponly=True, samesite="Lax"
    )
    LOGGER.info("workbench: 账号登录成功（API）user=%s", row["username"])
    return response


@routes.post("/workbench/api/logout")
async def api_logout(request: web.Request) -> web.Response:
    _session_destroy(request.cookies.get(SESSION_COOKIE, ""))
    response = web.json_response({"ok": True})
    response.del_cookie(SESSION_COOKIE)
    return response


def _account_row_by_id(account_id: str) -> sqlite3.Row | None:
    with closing(_connect()) as conn:
        return conn.execute("SELECT * FROM accounts WHERE id=?", (account_id,)).fetchone()


def _admin_accounts(exclude: str | None = None) -> int:
    sql = "SELECT COUNT(*) AS n FROM accounts WHERE role='admin' AND disabled=0"
    params: tuple = ()
    if exclude:
        sql += " AND id<>?"
        params = (exclude,)
    with closing(_connect()) as conn:
        return int(conn.execute(sql, params).fetchone()["n"])


_ACCOUNT_NAME_RE = re.compile(r"^[A-Za-z0-9_.\-\u4e00-\u9fa5]{2,32}$")


def _account_payload(row: sqlite3.Row) -> dict:
    templates = _parse_device_templates(row["templates"])
    return {
        "id": row["id"],
        "username": row["username"],
        "role": row["role"],
        "templates": None if templates is None else sorted(templates),
        "created_at": row["created_at"],
        "last_login": row["last_login"],
        "disabled": bool(row["disabled"]),
    }


@routes.get("/workbench/api/accounts")
async def api_accounts(request: web.Request) -> web.Response:
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    with closing(_connect()) as conn:
        rows = conn.execute(
            "SELECT * FROM accounts ORDER BY CASE role WHEN 'admin' THEN 0 ELSE 1 END, username"
        ).fetchall()
        counts = {
            row["account_id"]: row["n"]
            for row in conn.execute(
                "SELECT account_id, COUNT(*) AS n FROM sessions WHERE expires_at > ? GROUP BY account_id",
                (time.time(),),
            )
        }
    accounts = []
    for row in rows:
        item = _account_payload(row)
        item["sessions"] = int(counts.get(row["id"], 0))
        accounts.append(item)
    return web.json_response({"ok": True, "accounts": accounts})


@routes.post("/workbench/api/accounts")
async def api_account_create(request: web.Request) -> web.Response:
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    try:
        data = await request.json()
    except json.JSONDecodeError:
        return _json_error("请求体不是合法 JSON")
    username = str(data.get("username") or "").strip()
    password = str(data.get("password") or "")
    role = "admin" if str(data.get("role") or "") == "admin" else "user"
    if not _ACCOUNT_NAME_RE.match(username):
        return _json_error("用户名 2~32 位，只能用中英文、数字、下划线、点和横线")
    if len(password) < 4:
        return _json_error("密码至少 4 位")
    if _find_account(username) is not None:
        return _json_error("这个用户名已经有了")
    templates = None if role == "admin" else _parse_device_templates(json.dumps(data.get("templates") or []))
    account_id = uuid.uuid4().hex[:12]
    with closing(_connect()) as conn:
        conn.execute(
            "INSERT INTO accounts(id, username, password_hash, role, templates, created_at, disabled)"
            " VALUES(?,?,?,?,?,?,0)",
            (
                account_id,
                username,
                _hash_password(password),
                role,
                None if templates is None else json.dumps(sorted(templates)),
                time.time(),
            ),
        )
        conn.commit()
    LOGGER.info("workbench: 新建账户 %s (%s)", username, role)
    return web.json_response({"ok": True, "account": _account_payload(_account_row_by_id(account_id))})


@routes.patch("/workbench/api/accounts/{aid}")
async def api_account_update(request: web.Request) -> web.Response:
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    account_id = request.match_info["aid"]
    row = _account_row_by_id(account_id)
    if row is None:
        return _json_error("账户不存在", 404)
    try:
        data = await request.json()
    except json.JSONDecodeError:
        return _json_error("请求体不是合法 JSON")

    updates: list[str] = []
    params: list = []
    if "password" in data:
        password = str(data.get("password") or "")
        if len(password) < 4:
            return _json_error("密码至少 4 位")
        updates.append("password_hash=?")
        params.append(_hash_password(password))
    if "role" in data:
        role = "admin" if str(data.get("role")) == "admin" else "user"
        if role != "admin" and row["role"] == "admin" and _admin_accounts(exclude=account_id) == 0:
            return _json_error("至少要留一个管理员账户")
        updates.append("role=?")
        params.append(role)
    if "templates" in data:
        templates = data.get("templates")
        if templates is not None and not isinstance(templates, list):
            return _json_error("templates 必须是数组或 null")
        updates.append("templates=?")
        params.append(
            None if templates is None else json.dumps(sorted({str(item) for item in templates}))
        )
    if "disabled" in data:
        disabled = bool(data.get("disabled"))
        if disabled and row["role"] == "admin" and _admin_accounts(exclude=account_id) == 0:
            return _json_error("至少要留一个管理员账户")
        updates.append("disabled=?")
        params.append(1 if disabled else 0)
    if not updates:
        return _json_error("没有要改的字段")
    params.append(account_id)
    with closing(_connect()) as conn:
        conn.execute(f"UPDATE accounts SET {', '.join(updates)} WHERE id=?", tuple(params))
        if "password" in data or data.get("disabled"):
            conn.execute("DELETE FROM sessions WHERE account_id=?", (account_id,))
        conn.commit()
    return web.json_response({"ok": True, "account": _account_payload(_account_row_by_id(account_id))})


@routes.delete("/workbench/api/accounts/{aid}")
async def api_account_delete(request: web.Request) -> web.Response:
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    account_id = request.match_info["aid"]
    row = _account_row_by_id(account_id)
    if row is None:
        return _json_error("账户不存在", 404)
    if row["role"] == "admin" and _admin_accounts(exclude=account_id) == 0:
        return _json_error("至少要留一个管理员账户")
    with closing(_connect()) as conn:
        conn.execute("DELETE FROM sessions WHERE account_id=?", (account_id,))
        conn.execute("DELETE FROM accounts WHERE id=?", (account_id,))
        conn.commit()
    LOGGER.info("workbench: 删除账户 %s", row["username"])
    return web.json_response({"ok": True})


def _revoke_sessions(account_id: str | None = None, keep_token: str = "") -> int:
    """删会话：给 account_id 就只删这个账号的；为空则删全部（可保留 keep_token 那条）。

    返回删掉的条数，管理页用它在 toast 里报「撤销了几个会话」。
    """
    with closing(_connect()) as conn:
        if account_id is not None:
            keep = (keep_token or "").strip()
            if keep:
                # 本人「全部下线」：保留当前这条，别的都删
                cursor = conn.execute(
                    "DELETE FROM sessions WHERE account_id=? AND token<>?", (account_id, keep)
                )
            else:
                cursor = conn.execute("DELETE FROM sessions WHERE account_id=?", (account_id,))
        elif (keep_token or "").strip():
            cursor = conn.execute("DELETE FROM sessions WHERE token<>?", (keep_token.strip(),))
        else:
            cursor = conn.execute("DELETE FROM sessions")
        conn.commit()
        return int(cursor.rowcount or 0)


@routes.post("/workbench/api/accounts/{aid}/logout")
async def api_account_logout(request: web.Request) -> web.Response:
    """管理员把某个账号的所有会话踢下线（手机上那个账号需要重新登录）。"""
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    account_id = request.match_info["aid"]
    row = _account_row_by_id(account_id)
    if row is None:
        return _json_error("账户不存在", 404)
    revoked = _revoke_sessions(account_id)
    LOGGER.info("workbench: 管理员踢下线账号 %s（撤销 %s 个会话）", row["username"], revoked)
    return web.json_response({"ok": True, "revoked": revoked})


@routes.post("/workbench/api/accounts/logout-all")
async def api_accounts_logout_all(request: web.Request) -> web.Response:
    """管理员让除自己当前会话以外的所有会话失效（App 冷启动攒下的旧会话一次清掉）。"""
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    keep = (request.cookies.get(SESSION_COOKIE, "") or "").strip()
    revoked = _revoke_sessions(None, keep)
    LOGGER.info("workbench: 管理员全部下线（撤销 %s 个会话，保留当前会话）", revoked)
    return web.json_response({"ok": True, "revoked": revoked})


@routes.post("/workbench/api/sessions/logout-all")
async def api_sessions_logout_all(request: web.Request) -> web.Response:
    """本人让除当前会话以外的其他登录失效（配合单设备策略，用于清理历史会话）。"""
    access = _request_access(request)
    account = access.get("account")
    keep = (request.cookies.get(SESSION_COOKIE, "") or "").strip()
    if account is None:
        return _json_error("当前不是账号登录", 403)
    revoked = _revoke_sessions(account["id"], keep)
    LOGGER.info("workbench: 账号 %s 全部下线（撤销 %s）", account["username"], revoked)
    return web.json_response({"ok": True, "revoked": revoked})


@routes.get("/workbench/api/me")
async def api_me(request: web.Request) -> web.Response:
    """手机端用来显示额度/到期提醒：只回自己的情况。"""
    cookie = request.cookies.get(SESSION_COOKIE, "")
    if cookie and _session_account(cookie) is None:
        # 带着过期/被清的会话：明确告诉客户端该重新登录了
        return _json_error("会话已失效，请重新登录", 401)
    access = _request_access(request)
    limit = None
    if not access["admin"]:
        token_row = _token_for_device(_request_owner(request))
        if token_row is not None:
            info = _token_limits(token_row)
            limit = {
                "remaining": info["remaining"],
                "quota": info["quota"],
                "used": info["used"],
                "expires_at": info["expires_at"],
                "expired": info["expired"],
                "exhausted": info["exhausted"],
            }
    return web.json_response({
        "ok": True,
        "admin": access["admin"],
        "account": access.get("account"),
        "limit": limit,
    })


@routes.get("/workbench/api/templates")
async def api_templates(request: web.Request) -> web.Response:
    access = _request_access(request)
    templates = _list_templates()
    if access["templates"] is not None:
        templates = [item for item in templates if item["id"] in access["templates"]]
    limit = None
    if not access["admin"]:
        token_row = _token_for_device(_request_owner(request))
        if token_row is not None:
            info = _token_limits(token_row)
            limit = {
                "remaining": info["remaining"],
                "expires_at": info["expires_at"],
                "expired": info["expired"],
            }
    return web.json_response({
        "ok": True,
        "templates": templates,
        "admin": access["admin"],
        "restricted": access["templates"] is not None,
        "limit": limit,
    })


_WORKFLOW_DIR = os.path.join(folder_paths.get_user_directory(), "default", "workflows")


@routes.get("/workbench/api/workflows")
async def api_workflows(request: web.Request) -> web.Response:
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    items: list[dict] = []
    if os.path.isdir(_WORKFLOW_DIR):
        for root, _dirs, files in os.walk(_WORKFLOW_DIR):
            for name in files:
                if not name.lower().endswith(".json"):
                    continue
                full = os.path.join(root, name)
                try:
                    stat = os.stat(full)
                except OSError:
                    continue
                items.append({
                    "name": os.path.relpath(full, _WORKFLOW_DIR).replace("\\", "/"),
                    "size": stat.st_size,
                    "mtime": stat.st_mtime,
                })
    items.sort(key=lambda item: item["mtime"], reverse=True)
    return web.json_response({"ok": True, "workflows": items})


@routes.get("/workbench/api/workflows/{name}")
async def api_workflow_get(request: web.Request) -> web.Response:
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    name = request.match_info["name"]
    base = os.path.abspath(_WORKFLOW_DIR)
    full = os.path.abspath(os.path.join(base, name.replace("/", os.sep)))
    if not full.startswith(base + os.sep) or not full.lower().endswith(".json") or not os.path.isfile(full):
        return _json_error("工作流不存在", 404)
    try:
        with open(full, encoding="utf-8") as handle:
            data = json.load(handle)
    except (OSError, ValueError) as exc:
        return _json_error(f"读取失败：{exc}")
    return web.json_response({"ok": True, "workflow": data})


@routes.get("/workbench/api/templates/{tid}")
async def api_template(request: web.Request) -> web.Response:
    row = _get_template(request.match_info["tid"])
    if row is None:
        return _json_error("模板不存在", 404)
    if not _template_allowed(_request_access(request), row["id"]):
        return _json_error("没有使用这个模板的权限", 403)
    return web.json_response({
        "ok": True,
        "template": {
            "id": row["id"],
            "name": row["name"],
            "manifest": json.loads(row["manifest_json"]),
            "source": row["source"],
            "created_at": row["created_at"],
            "updated_at": row["updated_at"],
            "admin": _request_access(request)["admin"],
        },
    })


@routes.post("/workbench/api/templates/{tid}/values")
async def api_template_save_values(request: web.Request) -> web.Response:
    """把手机端当前表单值写回模板，作为下次打开的默认值（只有管理员能改）。"""
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    row = _get_template(request.match_info["tid"])
    if row is None:
        return _json_error("模板不存在", 404)
    if not _template_allowed(_request_access(request), row["id"]):
        return _json_error("没有使用这个模板的权限", 403)
    try:
        data = await request.json()
    except json.JSONDecodeError:
        return _json_error("请求体不是合法 JSON")

    values = data.get("values")
    if not isinstance(values, dict):
        return _json_error("values 必须是对象")

    prompt = json.loads(row["prompt_json"])
    manifest = json.loads(row["manifest_json"])
    updated = 0
    for spec in manifest.get("params") or []:
        if spec.get("type") == "text":
            # 提示词默认始终空白，不保存默认值（靠提示词库复用）
            continue
        key = spec.get("key")
        if key not in values:
            continue
        raw = values[key]
        if raw is None or raw == "":
            continue
        try:
            value = _coerce(spec, raw)
        except ValueError as exc:
            return _json_error(str(exc))
        node = prompt.get(str(spec.get("node")))
        if not isinstance(node, dict) or not isinstance(node.get("inputs"), dict):
            continue
        node["inputs"][spec["input"]] = value
        spec["default"] = value
        updated += 1

    if updated == 0:
        return web.json_response({"ok": True, "updated": 0, "note": "提示词默认都是空白，不保存默认值"})

    with closing(_connect()) as conn:
        conn.execute(
            "UPDATE templates SET prompt_json=?, manifest_json=?, updated_at=?, sync_hash=? WHERE id=?",
            (
                json.dumps(prompt, ensure_ascii=False),
                json.dumps(manifest, ensure_ascii=False),
                time.time(),
                _prompt_hash(prompt),
                row["id"],
            ),
        )
        conn.commit()

    LOGGER.info("workbench: saved %s values into template %s", updated, row["id"])
    return web.json_response({"ok": True, "updated": updated})


def _blank_text_params(prompt: dict, params: list[dict]) -> int:
    """提示词一律留空：模板里不烘焙文本，手机上打开就是空的（填了才用）。"""
    changed = 0
    for spec in params:
        if spec.get("type") != "text":
            continue
        node = prompt.get(str(spec.get("node")))
        inputs = node.get("inputs") if isinstance(node, dict) else None
        if isinstance(inputs, dict) and spec.get("input") in inputs and inputs[spec["input"]] != "":
            inputs[spec["input"]] = ""
            changed += 1
        if spec.get("default") != "":
            spec["default"] = ""
            changed += 1
    return changed


def _blank_all_template_prompts() -> None:
    """老模板一次性清空提示词（迁移只跑一次，之后靠发布/同步保持空白）。"""
    if _workbench_config().get("blank_prompts"):
        return
    total = 0
    with closing(_connect()) as conn:
        rows = conn.execute("SELECT id, prompt_json, manifest_json FROM templates").fetchall()
        for row in rows:
            prompt = json.loads(row["prompt_json"])
            manifest = json.loads(row["manifest_json"])
            params = manifest.get("params") or []
            if not _blank_text_params(prompt, params):
                continue
            total += 1
            conn.execute(
                "UPDATE templates SET prompt_json=?, manifest_json=?, sync_hash=? WHERE id=?",
                (
                    json.dumps(prompt, ensure_ascii=False),
                    json.dumps(manifest, ensure_ascii=False),
                    _prompt_hash(prompt),
                    row["id"],
                ),
            )
        conn.commit()
    _save_config_key("blank_prompts", True)
    if total:
        LOGGER.info("workbench: blanked prompts of %s templates", total)


def _auto_sync_enabled() -> bool:
    return bool(_workbench_config().get("auto_sync", True))


@routes.post("/workbench/api/templates/{tid}/sync")
async def api_template_sync(request: web.Request) -> web.Response:
    """画布改动后自动刷新模板：保留原参数清单，只同步新的节点值。"""
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    row = _get_template(request.match_info["tid"])
    if row is None:
        return _json_error("模板不存在", 404)
    try:
        data = await request.json()
    except json.JSONDecodeError:
        return _json_error("请求体不是合法 JSON")

    prompt = data.get("prompt")
    if not isinstance(prompt, dict) or not prompt:
        return _json_error("缺少工作流")

    manifest = json.loads(row["manifest_json"])
    # 画布上的提示词不写进模板：手机上每次打开都是空白
    _blank_text_params(prompt, manifest.get("params") or [])

    new_hash = _prompt_hash(prompt)
    if row["sync_hash"] == new_hash:
        return web.json_response({
            "ok": True,
            "changed": False,
            "params": len(manifest.get("params") or []),
        })

    kept: list[dict] = []
    dropped: list[str] = []
    for spec in manifest.get("params") or []:
        node = prompt.get(str(spec.get("node")))
        inputs = node.get("inputs") if isinstance(node, dict) else None
        if isinstance(inputs, dict) and spec.get("input") in inputs:
            spec["default"] = inputs[spec["input"]]
            kept.append(spec)
        else:
            dropped.append(str(spec.get("key") or spec.get("input")))

    if not kept:
        return _json_error("新工作流里找不到任何已发布参数，请重新发布")

    manifest["params"] = kept
    with closing(_connect()) as conn:
        conn.execute(
            "UPDATE templates SET prompt_json=?, manifest_json=?, updated_at=?, sync_hash=? WHERE id=?",
            (
                json.dumps(prompt, ensure_ascii=False),
                json.dumps(manifest, ensure_ascii=False),
                time.time(),
                new_hash,
                row["id"],
            ),
        )
        conn.commit()

    LOGGER.info(
        "workbench: auto-synced template %s (%s params kept, %s dropped)",
        row["id"],
        len(kept),
        len(dropped),
    )
    return web.json_response({
        "ok": True,
        "changed": True,
        "params": len(kept),
        "dropped": dropped[:20],
    })


@routes.patch("/workbench/api/templates/{tid}")
async def api_template_rename(request: web.Request) -> web.Response:
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    try:
        data = await request.json()
    except json.JSONDecodeError:
        return _json_error("请求体不是合法 JSON")
    name = str(data.get("name") or "").strip()[:80]
    if not name:
        return _json_error("模板名不能为空")
    with closing(_connect()) as conn:
        cur = conn.execute("UPDATE templates SET name=?, updated_at=? WHERE id=?", (name, time.time(), request.match_info["tid"]))
        conn.commit()
        if cur.rowcount == 0:
            return _json_error("模板不存在", 404)
    return web.json_response({"ok": True, "name": name})


@routes.delete("/workbench/api/templates/{tid}")
async def api_template_delete(request: web.Request) -> web.Response:
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    if not _delete_template(request.match_info["tid"]):
        return _json_error("模板不存在", 404)
    return web.json_response({"ok": True})


@routes.post("/workbench/api/publish")
async def api_publish(request: web.Request) -> web.Response:
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    try:
        data = await request.json()
    except json.JSONDecodeError:
        return _json_error("请求体不是合法 JSON")

    name = str(data.get("name") or "未命名模板").strip()[:80] or "未命名模板"
    prompt = data.get("prompt")
    manifest = data.get("manifest") or {}
    params = manifest.get("params") if isinstance(manifest, dict) else None

    if not isinstance(prompt, dict) or not prompt:
        return _json_error("缺少工作流（API 格式）")
    if not isinstance(params, list) or not params:
        return _json_error("没有勾选任何参数")

    cleaned: list[dict] = []
    for spec in params:
        if not isinstance(spec, dict):
            return _json_error("参数清单格式不对")
        node_id = str(spec.get("node"))
        input_name = spec.get("input")
        node = prompt.get(node_id)
        if not isinstance(node, dict) or not isinstance(node.get("inputs"), dict):
            return _json_error(f"工作流里没有节点 {node_id}")
        if input_name not in node["inputs"]:
            return _json_error(f"节点 {node_id} 没有输入 {input_name}")

        kind = spec.get("type") or "text"
        if kind not in ("text", "number", "bool", "select", "image"):
            kind = "text"

        cleaned.append({
            "key": spec.get("key") or f"{node_id}.{input_name}",
            "node": node_id,
            "input": input_name,
            "label": str(spec.get("label") or input_name)[:60],
            "type": kind,
            "default": spec.get("default"),
            "min": spec.get("min"),
            "max": spec.get("max"),
            "step": spec.get("step"),
            "options": spec.get("options") if isinstance(spec.get("options"), list) else None,
            "multiline": bool(spec.get("multiline")),
            "integer": bool(spec.get("integer")),
            "random": bool(spec.get("random")),
        })

    source = str(data.get("source") or "").strip()[:200] or None
    _normalize_param_labels(prompt, cleaned)
    # 发布时也不带画布里的提示词，手机打开就是空白
    _blank_text_params(prompt, cleaned)
    tid, created = _save_template(name, prompt, {"version": 1, "params": cleaned}, data.get("id"), source)
    LOGGER.info("workbench: published template %s (%s params, source=%s, created=%s)", tid, len(cleaned), source, created)
    return web.json_response({
        "ok": True,
        "id": tid,
        "name": name,
        "params": len(cleaned),
        "source": source,
        "created": created,
    })


@routes.post("/workbench/api/generate")
async def api_generate(request: web.Request) -> web.Response:
    try:
        data = await request.json()
    except json.JSONDecodeError:
        return _json_error("请求体不是合法 JSON")

    row = _get_template(str(data.get("template_id") or ""))
    if row is None:
        return _json_error("模板不存在", 404)
    access = _request_access(request)
    if not _template_allowed(access, row["id"]):
        return _json_error("没有使用这个模板的权限", 403)

    values = data.get("params") or {}
    if not isinstance(values, dict):
        return _json_error("params 必须是对象")
    if not access["admin"]:
        values = _guest_values(json.loads(row["manifest_json"]).get("params") or [], values)
    try:
        batch = max(1, min(MAX_BATCH, int(data.get("batch") or 1)))
    except (TypeError, ValueError):
        batch = 1

    # 公网试用设备按令牌算额度：有效期 + 张数上限（提交时按张数扣）
    token_row = _token_for_device(_request_owner(request))
    if token_row is not None:
        info = _token_limits(token_row)
        if info["expired"]:
            return _json_error("试用已过期，找管理员续期", 403)
        if info["remaining"] is not None and batch > info["remaining"]:
            return _json_error(f"张数不够：还剩 {info['remaining']} 张，你选了 {batch} 张", 403)
        _add_token_usage(token_row["id"], batch)

    run_id = _create_run(
        row["id"], row["name"], values, batch, _request_owner(request),
        addr=_request_addr(request),
        token_id=(token_row["id"] if token_row is not None else None),
    )
    task = asyncio.create_task(
        _run_batch(run_id, dict(row), values, batch, bool(data.get("vary_seed")))
    )
    _TASKS.add(task)
    task.add_done_callback(_TASKS.discard)
    return web.json_response({"ok": True, "run_id": run_id, "batch": batch})


def _export_payload() -> dict:
    with closing(_connect()) as conn:
        rows = conn.execute("SELECT * FROM templates ORDER BY created_at").fetchall()
    templates = []
    for row in rows:
        templates.append({
            "id": row["id"],
            "name": row["name"],
            "source": row["source"],
            "prompt": json.loads(row["prompt_json"]),
            "manifest": json.loads(row["manifest_json"]),
            "created_at": row["created_at"],
            "updated_at": row["updated_at"],
        })
    payload = {
        "version": 2,
        "exported_at": time.time(),
        "templates": templates,
        "prompts": _list_prompts(),
        # 下面三块只做归档参考：恢复时不会自动写回（设备 id / 令牌绑定和本机环境强相关）
        "devices": [
            {
                "id": row["id"],
                "name": row["name"],
                "status": row["status"],
                "is_admin": bool(row["is_admin"]),
                "templates": row["templates"],
                "last_addr": row["last_addr"],
                "created_at": row["created_at"],
            }
            for row in _query("SELECT id,name,status,is_admin,templates,last_addr,created_at FROM devices")
        ],
        "tokens": [
            {
                "token": row["token"],
                "label": row["label"],
                "link": row["link"],
                "expires_at": row["expires_at"],
                "quota": row["quota"],
                "used": row["used"],
            }
            for row in _query("SELECT token,label,link,expires_at,quota,used FROM access_tokens")
        ],
        "favorites": [row["key"] for row in _query("SELECT key FROM favorites")],
    }
    return payload


def _pre_restore_backup() -> str:
    """导入前把当前模板 + 提示词存一份，恢复错了还能退回来。"""
    target_dir = os.path.join(_DATA_DIR, "backups")
    os.makedirs(target_dir, exist_ok=True)
    path = os.path.join(target_dir, "pre-restore-" + time.strftime("%Y%m%d-%H%M%S") + ".json")
    with open(path, "w", encoding="utf-8") as handle:
        json.dump(_export_payload(), handle, ensure_ascii=False, indent=2)
    stale = sorted(
        (name for name in os.listdir(target_dir) if name.startswith("pre-restore-")),
        reverse=True,
    )[5:]
    for name in stale:
        try:
            os.remove(os.path.join(target_dir, name))
        except OSError:
            pass
    return path


@routes.get("/workbench/api/backup")
async def api_backup(request: web.Request) -> web.Response:
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    payload = _export_payload()
    name = "workbench-backup-" + time.strftime("%Y%m%d-%H%M") + ".json"
    return web.Response(
        text=json.dumps(payload, ensure_ascii=False, indent=2),
        content_type="application/json",
        headers={"Content-Disposition": f'attachment; filename="{name}"'},
    )


@routes.post("/workbench/api/backup")
async def api_backup_restore(request: web.Request) -> web.Response:
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    try:
        data = await request.json()
    except json.JSONDecodeError:
        return _json_error("请求体不是合法 JSON")
    if not isinstance(data, dict):
        return _json_error("备份格式不对")

    try:
        pre_restore = _pre_restore_backup()
    except OSError as exc:
        return _json_error(f"导入前的自动备份失败：{exc}", 500)

    restored = 0
    skipped = 0
    now = time.time()
    with closing(_connect()) as conn:
        for template in data.get("templates") or []:
            if not isinstance(template, dict):
                skipped += 1
                continue
            name = str(template.get("name") or "").strip()[:80]
            prompt = template.get("prompt")
            if not name or not isinstance(prompt, dict) or not prompt:
                skipped += 1
                continue
            tid = str(template.get("id") or uuid.uuid4().hex[:12])
            manifest = template.get("manifest")
            if not isinstance(manifest, dict):
                manifest = {"version": 1, "params": []}
            conn.execute(
                """INSERT INTO templates(id,name,prompt_json,manifest_json,created_at,updated_at,source,sync_hash)
                   VALUES(?,?,?,?,?,?,?,?)
                   ON CONFLICT(id) DO UPDATE SET
                     name=excluded.name,
                     prompt_json=excluded.prompt_json,
                     manifest_json=excluded.manifest_json,
                     updated_at=excluded.updated_at,
                     source=excluded.source,
                     sync_hash=excluded.sync_hash""",
                (
                    tid,
                    name,
                    json.dumps(prompt, ensure_ascii=False),
                    json.dumps(manifest, ensure_ascii=False),
                    template.get("created_at") or now,
                    now,
                    template.get("source"),
                    _prompt_hash(prompt),
                ),
            )
            restored += 1
        for prompt in data.get("prompts") or []:
            if not isinstance(prompt, dict):
                skipped += 1
                continue
            text = str(prompt.get("text") or "").strip()
            if not text:
                skipped += 1
                continue
            conn.execute(
                "INSERT OR IGNORE INTO prompts"
                "(id, text, label, kind, template, owner, shared, created_at, updated_at)"
                " VALUES(?,?,?,?,?,?,?,?,?)",
                (
                    str(prompt.get("id") or uuid.uuid4().hex[:12]),
                    text[:8000],
                    (prompt.get("label") or "")[:60] or None,
                    _prompt_kind(prompt.get("kind")),
                    (prompt.get("template") or "")[:60] or None,
                    prompt.get("owner") or None,
                    1 if _as_flag(prompt.get("shared", True)) else 0,
                    prompt.get("created_at") or now,
                    prompt.get("updated_at") or prompt.get("created_at") or now,
                ),
            )
            restored += 1
        conn.commit()

    return web.json_response({"ok": True, "restored": restored, "skipped": skipped, "pre_restore": pre_restore})


_IMAGE_EXT = {".png", ".jpg", ".jpeg", ".webp", ".gif", ".bmp"}
_DISK_CACHE: dict[str, Any] = {"at": 0.0, "data": None}


def _output_root() -> str:
    return os.path.abspath(folder_paths.get_output_directory())


def _scan_output_groups() -> dict:
    """按「直接包含图片的目录」统计体积（如 image/2026-12-11），管理页用来清理磁盘。"""
    root = _output_root()
    result: dict = {
        "output_root": root,
        "groups": [],
        "root": {"files": 0, "bytes": 0},
        "scanned_at": int(time.time()),
    }
    try:
        usage = shutil.disk_usage(root)
        result["total"] = usage.total
        result["free"] = usage.free
    except OSError:
        pass

    buckets: dict[str, dict] = {}
    try:
        for dirpath, _dirs, names in os.walk(root):
            rel_dir = os.path.relpath(dirpath, root).replace("\\", "/")
            if rel_dir == ".":
                rel_dir = ""
            for name in names:
                if os.path.splitext(name)[1].lower() not in _IMAGE_EXT:
                    continue
                try:
                    stat = os.stat(os.path.join(dirpath, name))
                except OSError:
                    continue
                if not rel_dir:
                    result["root"]["files"] += 1
                    result["root"]["bytes"] += stat.st_size
                    continue
                bucket = buckets.setdefault(
                    rel_dir, {"path": rel_dir, "files": 0, "bytes": 0, "mtime": 0}
                )
                bucket["files"] += 1
                bucket["bytes"] += stat.st_size
                bucket["mtime"] = max(bucket["mtime"], int(stat.st_mtime))
    except OSError:
        return result

    result["groups"] = sorted(buckets.values(), key=lambda group: group["mtime"], reverse=True)
    return result


def _iter_image_files(base: str, recursive: bool):
    """列出目录里的图片文件；recursive=False 只看这一层（管理页按目录清理时用）。"""
    if recursive:
        for dirpath, _dirs, names in os.walk(base):
            for name in names:
                if os.path.splitext(name)[1].lower() in _IMAGE_EXT:
                    yield os.path.join(dirpath, name)
        return
    try:
        names = os.listdir(base)
    except OSError:
        return
    for name in names:
        if os.path.splitext(name)[1].lower() not in _IMAGE_EXT:
            continue
        full = os.path.join(base, name)
        if os.path.isfile(full):
            yield full


@routes.get("/workbench/api/disk")
async def api_disk(request: web.Request) -> web.Response:
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    if _DISK_CACHE["data"] is None or time.time() - _DISK_CACHE["at"] > 20:
        data = await asyncio.get_running_loop().run_in_executor(None, _scan_output_groups)
        _DISK_CACHE.update({"at": time.time(), "data": data})
    return web.json_response({"ok": True, **_DISK_CACHE["data"]})


@routes.post("/workbench/api/disk/cleanup")
async def api_disk_cleanup(request: web.Request) -> web.Response:
    """删除 output 下某个目录里的图（dry_run 只统计），或清理 N 天前的图。"""
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    try:
        data = await request.json()
    except json.JSONDecodeError:
        return _json_error("请求体不是合法 JSON")
    if not isinstance(data, dict):
        return _json_error("请求体格式不对")

    root = _output_root()
    dry_run = bool(data.get("dry_run"))
    rel = str(data.get("path") or "").replace("\\", "/").strip("/")
    older = data.get("older_than_days")
    cutoff = 0.0
    if rel:
        if ".." in rel.split("/") or re.match(r"^[A-Za-z]:", rel):
            return _json_error("路径不合法")
        target = os.path.abspath(os.path.join(root, rel))
        try:
            if os.path.commonpath([root, target]) != root or not os.path.isdir(target):
                return _json_error("目录不存在或不在输出目录里", 404)
        except ValueError:
            return _json_error("路径不合法")
        bases = [(target, False)]
    elif older is not None:
        try:
            days = int(older)
        except (TypeError, ValueError):
            return _json_error("天数不合法")
        if not 1 <= days <= 3650:
            return _json_error("天数需要在 1~3650 之间")
        cutoff = time.time() - days * 86400
        bases = [(root, True)]
    else:
        return _json_error("缺少 path 或 older_than_days")

    removed = 0
    freed = 0
    keys: set[str] = set()
    for base, recursive in bases:
        for full in _iter_image_files(base, recursive):
            dirpath = os.path.dirname(full)
            name = os.path.basename(full)
            try:
                stat = os.stat(full)
            except OSError:
                continue
            if cutoff and stat.st_mtime >= cutoff:
                continue
            if not dry_run:
                try:
                    os.remove(full)
                except OSError:
                    continue
            removed += 1
            freed += stat.st_size
            rel_dir = os.path.relpath(dirpath, root).replace("\\", "/")
            subfolder = "" if rel_dir == "." else rel_dir
            keys.add(f"output/{subfolder}/{name}")

    if not dry_run and keys:
        _prune_runs(keys)
        with closing(_connect()) as conn:
            conn.executemany("DELETE FROM favorites WHERE key=?", [(key,) for key in keys])
            conn.commit()
        _DISK_CACHE.update({"at": 0.0, "data": None})
        for base, recursive in bases:
            if not recursive:
                try:
                    os.rmdir(base)
                except OSError:
                    pass

    return web.json_response({
        "ok": True,
        "dry_run": dry_run,
        "removed": removed,
        "bytes": freed,
    })


@routes.get("/workbench/api/log")
async def api_log(request: web.Request) -> web.Response:
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    try:
        count = int(request.rel_url.query.get("lines", 200))
    except ValueError:
        count = 200
    count = max(20, min(count, 500))
    path = os.path.join(folder_paths.get_user_directory(), "comfyui.log")

    def read_tail() -> list[str]:
        if not os.path.isfile(path):
            return []
        with open(path, "rb") as handle:
            handle.seek(0, os.SEEK_END)
            size = handle.tell()
            handle.seek(max(0, size - 256 * 1024))
            text = handle.read().decode("utf-8", "replace")
        return text.splitlines()[-count:]

    try:
        lines = await asyncio.get_running_loop().run_in_executor(None, read_tail)
    except OSError as exc:
        return _json_error(f"读取日志失败：{exc}", 500)
    return web.json_response({"ok": True, "path": path, "lines": lines})


@routes.get("/workbench/api/config")
async def api_config(request: web.Request) -> web.Response:
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    config = _workbench_config()
    return web.json_response({
        "ok": True,
        "config": {
            "auto_sync": _auto_sync_enabled(),
            "pair": _pairing_enabled(),
            "lan": bool(config.get("lan", True)),
            "token_set": bool(_workbench_token()),
        },
    })


@routes.patch("/workbench/api/config")
async def api_config_update(request: web.Request) -> web.Response:
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    try:
        data = await request.json()
    except json.JSONDecodeError:
        return _json_error("请求体不是合法 JSON")
    if not isinstance(data, dict) or "auto_sync" not in data:
        return _json_error("只支持修改 auto_sync")
    value = bool(data["auto_sync"])
    _save_config_key("auto_sync", value)
    LOGGER.info("workbench: auto_sync -> %s", value)
    return web.json_response({"ok": True, "config": {"auto_sync": _auto_sync_enabled()}})


_TAILSCALE_EXE = r"C:\Program Files\Tailscale\tailscale.exe"
_SPEED_CACHE: dict[str, tuple[float, Any]] = {}


def _cached(key: str, ttl: float, producer):
    """便宜的进程内缓存：Tailscale / 模型目录扫描不适合每 3 秒跑一次。"""
    now = time.time()
    hit = _SPEED_CACHE.get(key)
    if hit and now - hit[0] < ttl:
        return hit[1]
    value = producer()
    _SPEED_CACHE[key] = (now, value)
    return value


def _system_load() -> dict:
    """CPU / 内存 / 显卡实时负载，手机端和 PC 管理页共用。"""
    out: dict = {"cpu": None, "ram": {}, "gpu": {}}
    if _psutil is not None:
        try:
            out["cpu"] = round(float(_psutil.cpu_percent(interval=None)), 1)
            mem = _psutil.virtual_memory()
            out["ram"] = {
                "total": mem.total,
                "used": mem.total - mem.available,
                "percent": round(float(mem.percent), 1),
            }
        except Exception:  # noqa: BLE001
            LOGGER.debug("workbench: 读取 CPU/内存失败", exc_info=True)
    try:
        output = subprocess.check_output(
            [
                "nvidia-smi",
                "--query-gpu=utilization.gpu,memory.used,memory.total,temperature.gpu,name",
                "--format=csv,noheader,nounits",
            ],
            text=True,
            errors="replace",
            timeout=4,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
            stderr=subprocess.DEVNULL,
        )
        first = next((line for line in output.splitlines() if line.strip()), "")
        parts = [part.strip() for part in first.split(",")]
        if len(parts) >= 4:
            out["gpu"] = {
                "name": parts[4] if len(parts) > 4 else "",
                "util": int(parts[0]) if parts[0].isdigit() else None,
                "mem_used": int(parts[1]) * 1024 * 1024 if parts[1].isdigit() else None,
                "mem_total": int(parts[2]) * 1024 * 1024 if parts[2].isdigit() else None,
                "temp": int(parts[3]) if parts[3].isdigit() else None,
            }
    except Exception:  # noqa: BLE001 - 没有 N 卡或没装驱动就留空
        LOGGER.debug("workbench: 读取显卡状态失败", exc_info=True)
    return out


def _tailscale_info() -> dict:
    installed = os.path.isfile(_TAILSCALE_EXE)
    info: dict = {"installed": installed, "online": False, "state": "", "ip": "", "name": "", "error": ""}
    exe = _TAILSCALE_EXE if installed else "tailscale"
    try:
        output = subprocess.check_output(
            [exe, "status", "--json"],
            text=True,
            errors="replace",
            timeout=8,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
            stderr=subprocess.DEVNULL,
        )
        data = json.loads(output)
        info["state"] = str(data.get("BackendState") or "")
        info["online"] = info["state"] == "Running"
        self_node = data.get("Self") or {}
        ips = self_node.get("TailscaleIPs") or []
        info["ip"] = next((ip for ip in ips if str(ip).startswith("100.")), ips[0] if ips else "")
        info["name"] = str(self_node.get("HostName") or "")
    except Exception as exc:  # noqa: BLE001 - Tailscale 没装/没登录都算正常情况
        info["error"] = str(exc)[:160]
    return info


def _model_folders() -> dict:
    out: dict = {}
    base = getattr(folder_paths, "models_dir", None)
    if not base or not os.path.isdir(base):
        return out
    for name in sorted(os.listdir(base)):
        path = os.path.join(base, name)
        if not os.path.isdir(path):
            continue
        total = 0
        count = 0
        for root, _dirs, files in os.walk(path):
            for fname in files:
                if fname.startswith("put_"):
                    continue
                try:
                    total += os.path.getsize(os.path.join(root, fname))
                    count += 1
                except OSError:
                    continue
        if count:
            out[name] = {"bytes": total, "files": count}
    return out


MODEL_INPUTS = {
    "unet_name",
    "ckpt_name",
    "lora_name",
    "vae_name",
    "clip_name",
    "clip_name1",
    "clip_name2",
    "clip_name3",
    "model_name",
    "control_net_name",
}


def _all_model_filenames() -> set[str]:
    """扫描模型目录里真实存在的文件。

    不能用 folder_paths.get_filename_list：它会按扩展名白名单过滤，.gguf 不在白名单里，
    结果所有 GGUF 模型都会被误判成缺失。
    """
    names: set[str] = set()
    registry = getattr(folder_paths, "folder_names_and_paths", {}) or {}
    skip = {"custom_nodes", "datasets", "configs"}
    for key, entry in registry.items():
        if key in skip:
            continue
        paths = entry[0] if isinstance(entry, (list, tuple)) and entry else []
        for base in paths:
            if not base or not os.path.isdir(base):
                continue
            for root, _dirs, files in os.walk(base):
                for fname in files:
                    if fname.startswith("put_"):
                        continue
                    names.add(fname)
                    rel = os.path.relpath(os.path.join(root, fname), base)
                    names.add(rel.replace("\\", "/"))
    return names


def _check_template_models() -> list[dict]:
    """检查模板引用的模型文件是否还在，换模型/删文件后最容易踩这个。"""
    available = _all_model_filenames()
    problems: list[dict] = []
    seen: set[tuple[str, str, str]] = set()
    with closing(_connect()) as conn:
        rows = conn.execute("SELECT id, name, prompt_json FROM templates").fetchall()
    for row in rows:
        try:
            prompt = json.loads(row["prompt_json"])
        except ValueError:
            continue
        for node in prompt.values():
            if not isinstance(node, dict):
                continue
            inputs = node.get("inputs") or {}
            for key, value in inputs.items():
                if key not in MODEL_INPUTS or not isinstance(value, str) or not value.strip():
                    continue
                if value in available:
                    continue
                mark = (row["name"], key, value)
                if mark in seen:
                    continue
                seen.add(mark)
                problems.append({
                    "template": row["name"],
                    "template_id": row["id"],
                    "input": key,
                    "value": value,
                })
    return problems


@routes.get("/workbench/api/models")
async def api_models(request: web.Request) -> web.Response:
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    folders = await asyncio.get_running_loop().run_in_executor(
        None, lambda: _cached("model_folders", 60.0, _model_folders)
    )
    missing = await asyncio.get_running_loop().run_in_executor(
        None, lambda: _cached("model_missing", 30.0, _check_template_models)
    )
    return web.json_response({"ok": True, "folders": folders, "missing": missing})


_STATUS_SNAPSHOT: dict[str, Any] = {"at": 0.0, "queue": {}, "system": {}}
_STATUS_SESSION: aiohttp.ClientSession | None = None
_STATUS_LOCK = asyncio.Lock()


def _status_session() -> aiohttp.ClientSession:
    """复用一条到 ComfyUI 本体的连接，别每 3 秒新建一次 ClientSession。"""
    global _STATUS_SESSION
    if _STATUS_SESSION is None or _STATUS_SESSION.closed:
        _STATUS_SESSION = aiohttp.ClientSession(
            timeout=aiohttp.ClientTimeout(total=8, connect=3),
            connector=aiohttp.TCPConnector(limit=4),
        )
    return _STATUS_SESSION


async def _status_core() -> tuple[dict, dict]:
    """队列 + system_stats：1.5 秒内复用，多开标签不会重复打核心。"""
    if time.time() - _STATUS_SNAPSHOT["at"] < 1.5:
        return _STATUS_SNAPSHOT["queue"], _STATUS_SNAPSHOT["system"]
    async with _STATUS_LOCK:
        if time.time() - _STATUS_SNAPSHOT["at"] < 1.5:
            return _STATUS_SNAPSHOT["queue"], _STATUS_SNAPSHOT["system"]
        session = _status_session()
        queue_out: dict = {}
        system_out: dict = {}
        try:
            async with session.get(f"{_base_url()}/queue") as resp:
                queue = await resp.json()
            queue_out = {
                "running": len(queue.get("queue_running") or []),
                "pending": len(queue.get("queue_pending") or []),
            }
        except Exception:  # noqa: BLE001 - 状态读取失败不影响页面其它部分
            LOGGER.debug("workbench: 读取队列失败", exc_info=True)
        try:
            async with session.get(f"{_base_url()}/system_stats") as resp:
                stats = await resp.json()
            system = stats.get("system") or {}
            device = (stats.get("devices") or [{}])[0] if stats.get("devices") else {}
            system_out = {
                "comfyui_version": system.get("comfyui_version"),
                "python_version": system.get("python_version"),
                "device": device.get("name"),
                "vram_total": device.get("vram_total"),
                "vram_free": device.get("vram_free"),
                "ram_total": system.get("ram_total"),
                "ram_free": system.get("ram_free"),
            }
        except Exception:  # noqa: BLE001
            LOGGER.debug("workbench: 读取 system_stats 失败", exc_info=True)
        _STATUS_SNAPSHOT.update({"at": time.time(), "queue": queue_out, "system": system_out})
        return queue_out, system_out


@routes.get("/workbench/api/status")
async def api_status(request: web.Request) -> web.Response:
    """管理页用的实时状态：队列、显存/内存、磁盘、版本。"""
    status: dict = {"ok": True, "queue": {}, "system": {}, "disk": {}, "ts": time.time()}
    queue, system = await _status_core()
    status["queue"] = dict(queue)
    status["system"] = dict(system)

    try:
        usage = shutil.disk_usage(folder_paths.get_output_directory())
        status["disk"] = {"total": usage.total, "free": usage.free}
    except Exception:  # noqa: BLE001
        LOGGER.debug("workbench: 读取磁盘失败", exc_info=True)

    status["tailscale"] = _cached("tailscale", 15.0, _tailscale_info)
    # nvidia-smi 是子进程（50~300ms，GPU 忙时更久），必须离开事件循环，并缓存 2.5 秒
    status["load"] = await asyncio.get_running_loop().run_in_executor(
        None, lambda: _cached("system_load", 2.5, _system_load)
    )
    if not _request_access(request)["admin"]:
        # 普通设备只给性能条需要的数据：隐藏主机指纹（Tailscale 节点名/IP、版本、显卡型号）
        status.pop("tailscale", None)
        system = status.get("system") or {}
        for key in ("comfyui_version", "python_version", "device"):
            system.pop(key, None)
        status["system"] = system
        load = status.get("load") or {}
        gpu = load.get("gpu") or {}
        gpu.pop("name", None)
        load["gpu"] = gpu
        status["load"] = load
    return web.json_response(status)


@routes.get("/workbench/api/runs")
async def api_runs(request: web.Request) -> web.Response:
    try:
        limit = int(request.rel_url.query.get("limit", 20))
    except ValueError:
        limit = 20
    return web.json_response({
        "ok": True,
        "runs": _list_runs(limit, _view_owner(request)),
    })


def _image_source_path(image: dict) -> str | None:
    """把 {filename, subfolder, type} 还原成磁盘路径，取不到返回 None。

    subfolder 是客户端给的，绝对路径 / UNC / .. 都必须在拼完后确认还落在这个目录里，
    否则 /api/images/delete 能被用来删机器上的任意文件。
    """
    filename = os.path.basename(str(image.get("filename") or ""))
    if not filename:
        return None
    subfolder = str(image.get("subfolder") or "")
    if ".." in subfolder.replace("\\", "/").split("/"):
        return None
    if os.path.isabs(subfolder) or subfolder.startswith(("/", "\\")):
        return None
    try:
        base = folder_paths.get_directory_by_type(str(image.get("type") or "output"))
    except Exception:
        return None
    if not base:
        return None
    base = os.path.abspath(base)
    path = os.path.abspath(os.path.join(base, subfolder, filename))
    try:
        if os.path.commonpath([base, path]) != base:
            return None
    except ValueError:
        return None
    return path


_FACT_CACHE: dict[str, tuple[int, dict]] = {}


def _image_facts(image: dict) -> dict:
    """读取一张输出图的宽高与字节数，手机端看图时显示。

    结果按 (路径, mtime) 缓存：图库每次轮询都重新解码头，60 张就是 60 次 Image.open。
    """
    path = _image_source_path(image)
    if path is None:
        return {}
    try:
        stat = os.stat(path)
    except OSError:
        return {}
    mtime = int(stat.st_mtime)
    cached = _FACT_CACHE.get(path)
    if cached and cached[0] == mtime:
        return cached[1]
    # mtime 同时充当缓存版本号：ComfyUI 删图后会重用文件名，只靠文件名会命中旧数据
    facts = {"bytes": stat.st_size, "mtime": mtime}
    try:
        from PIL import Image

        with Image.open(path) as handle:
            facts["width"], facts["height"] = handle.size
    except Exception:
        pass
    if len(_FACT_CACHE) > 512:
        _FACT_CACHE.clear()
    _FACT_CACHE[path] = (mtime, facts)
    return facts


def _attach_image_facts(images: list) -> None:
    for image in images:
        if isinstance(image, dict) and "width" not in image:
            image.update(_image_facts(image))


@routes.get("/workbench/api/gallery")
async def api_gallery(request: web.Request) -> web.Response:
    try:
        limit = int(request.rel_url.query.get("limit", 60))
    except ValueError:
        limit = 60
    limit = max(1, min(limit, 200))

    runs: list[dict] = []
    manifests: dict[str, list[dict]] = {}
    seen_images: set[str] = set()
    owner = _view_owner(request)
    where = ""
    where_params: tuple = ()
    if owner is not None:
        where = " WHERE owner=?"
        where_params = (owner,)
    with closing(_connect()) as conn:
        for row in conn.execute("SELECT id, manifest_json FROM templates"):
            try:
                manifests[row["id"]] = json.loads(row["manifest_json"]).get("params") or []
            except ValueError:
                manifests[row["id"]] = []

        rows = conn.execute(
            "SELECT id, template_id, template_name, status, items_json, params_json, created_at"
            f" FROM runs{where} ORDER BY created_at DESC LIMIT ?",
            (*where_params, limit),
        ).fetchall()

    def pick_text(params: dict, specs: list[dict], want_negative: bool) -> str:
        fallback = ""
        for spec in specs:
            if spec.get("type") != "text":
                continue
            value = params.get(spec.get("key"))
            if not isinstance(value, str) or not value.strip():
                continue
            label = str(spec.get("label") or "")
            is_negative = ("反向" in label) or ("negative" in label.lower())
            if want_negative:
                if is_negative:
                    return value
            else:
                if not is_negative:
                    return value
                if not fallback:
                    fallback = value
        return "" if want_negative else fallback

    for row in rows:
        try:
            run_items = json.loads(row["items_json"])
        except ValueError:
            continue
        # 同一张图在多个 batch 里被引用时只算一次（缓存命中会产生这种记录）
        images = _dedupe_images([image for item in run_items for image in (item.get("images") or [])])
        images = [image for image in images if _fav_key(image) not in seen_images]
        if not images:
            continue
        seen_images.update(_fav_key(image) for image in images)
        _attach_image_facts(images)

        try:
            params = json.loads(row["params_json"] or "{}")
            if not isinstance(params, dict):
                params = {}
        except ValueError:
            params = {}

        specs = manifests.get(row["template_id"]) or []
        prompt_text = pick_text(params, specs, False)
        negative_text = pick_text(params, specs, True)

        runs.append({
            "id": row["id"],
            "template_id": row["template_id"],
            "template_name": row["template_name"],
            "status": row["status"],
            "created_at": row["created_at"],
            "images": images,
            "prompt": prompt_text,
            "negative": negative_text,
            "params": params,
        })
    return web.json_response({"ok": True, "runs": runs})


def _download_name(raw: str | None, fallback: str) -> str:
    """把前端传来的期望文件名清洗成安全的下载名，扩展名沿用原图。"""
    name = os.path.basename(str(raw or "")).strip()
    name = re.sub(r'[\\/:*?"<>|\x00-\x1f]+', "-", name)
    name = re.sub(r"\s+", "-", name).strip("-. ")
    if not name:
        return fallback
    stem, ext = os.path.splitext(name)
    if not ext:
        stem, ext = name, os.path.splitext(fallback)[1] or ".png"
    return f"{stem[:100]}{ext.lower()}"


def _fav_key(image: dict) -> str:
    # ComfyUI 在 Windows 上返回的 subfolder 是 image\2026-12-08（反斜杠），
    # 客户端可能传 image/2026-12-08；统一成 / 再比对，避免同图两个 key
    subfolder = (image.get("subfolder") or "").replace("\\", "/")
    return f"{image.get('type') or 'output'}/{subfolder}/{image.get('filename') or ''}"


def _dedupe_images(images: list) -> list:
    """同一张图被多次引用时只保留一份。

    批量生成里如果种子没变，ComfyUI 会命中缓存把同一份输出返回给每一批，
    items 里就会出现 4 条指向同一个文件的记录；图库/计数按「文件」算才对。
    """
    seen: set[str] = set()
    out = []
    for image in images:
        if not isinstance(image, dict):
            continue
        key = _fav_key(image)
        if key in seen:
            continue
        seen.add(key)
        out.append(image)
    return out


@routes.get("/workbench/api/favorites")
async def api_favorites(request: web.Request) -> web.Response:
    owner = _view_owner(request)
    with closing(_connect()) as conn:
        if owner is None:
            rows = conn.execute("SELECT key FROM favorites ORDER BY created_at DESC").fetchall()
        else:
            # 老数据（迁移前）没有 owner，仍然让大家都能看到，避免收藏凭空消失
            rows = conn.execute(
                "SELECT key FROM favorites WHERE owner=? OR owner IS NULL ORDER BY created_at DESC",
                (owner,),
            ).fetchall()
    keys = [row["key"] for row in rows]
    if owner is not None:
        visible = {key for key, image_owner in _run_image_index().items() if image_owner == owner}
        keys = [key for key in keys if key in visible]
    return web.json_response({"ok": True, "favorites": keys})


@routes.post("/workbench/api/favorites")
async def api_favorite_toggle(request: web.Request) -> web.Response:
    try:
        data = await request.json()
    except json.JSONDecodeError:
        return _json_error("请求体不是合法 JSON")
    if not isinstance(data, dict) or not data.get("filename"):
        return _json_error("缺少 filename")
    if not _image_allowed(_view_owner(request), data):
        return _json_error("没有访问这张图片的权限", 403)
    key = _fav_key(data)
    on = bool(data.get("on"))
    admin = bool(_request_access(request)["admin"])
    owner = _request_owner(request)
    with closing(_connect()) as conn:
        if on:
            conn.execute(
                "INSERT OR IGNORE INTO favorites(key, created_at, owner) VALUES(?,?,?)",
                (key, time.time(), owner),
            )
        elif admin:
            conn.execute("DELETE FROM favorites WHERE key=?", (key,))
        else:
            conn.execute(
                "DELETE FROM favorites WHERE key=? AND (owner=? OR owner IS NULL)",
                (key, owner),
            )
        conn.commit()
    return web.json_response({"ok": True, "on": on, "key": key})


def _prune_runs(keys: set[str], owner: str | None = None) -> None:
    """删掉图片后同步清理 runs，避免图库里留下打不开的坏图。owner 非空时只动自己的记录。"""
    where = " WHERE owner=?" if owner is not None else ""
    params: tuple = (owner,) if owner is not None else ()
    with closing(_connect()) as conn:
        for row in conn.execute(f"SELECT id, items_json FROM runs{where}", params).fetchall():
            try:
                items = json.loads(row["items_json"])
            except ValueError:
                continue
            changed = False
            for item in items:
                images = item.get("images") or []
                kept = [image for image in images if _fav_key(image) not in keys]
                if len(kept) != len(images):
                    item["images"] = kept
                    changed = True
            if not changed:
                continue
            if any(item.get("images") for item in items):
                conn.execute(
                    "UPDATE runs SET items_json=? WHERE id=?",
                    (json.dumps(items, ensure_ascii=False), row["id"]),
                )
            else:
                conn.execute("DELETE FROM runs WHERE id=?", (row["id"],))
        conn.commit()
    _bump_runs_version()


@routes.post("/workbench/api/images/delete")
async def api_images_delete(request: web.Request) -> web.Response:
    try:
        data = await request.json()
    except json.JSONDecodeError:
        return _json_error("请求体不是合法 JSON")
    items = data.get("items") if isinstance(data, dict) else None
    if not isinstance(items, list) or not items:
        return _json_error("没有要删除的图片")

    owner = _view_owner(request)
    if any(not isinstance(item, dict) or not _image_allowed(owner, item) for item in items):
        return _json_error("没有删除这张图片的权限", 403)
    # 参考图（input）不在图库里显示，也不该被这个接口删掉
    if any(str(item.get("type") or "output") == "input" for item in items):
        return _json_error("不能删除上传的参考图", 403)

    removed = 0
    keys: set[str] = set()
    for item in items:
        if not isinstance(item, dict):
            continue
        path = _image_source_path(item)
        if path is None or not os.path.isfile(path):
            continue
        try:
            os.remove(path)
        except OSError:
            continue
        removed += 1
        keys.add(_fav_key(item))

    if keys:
        _prune_runs(keys, _view_owner(request))
        with closing(_connect()) as conn:
            conn.executemany("DELETE FROM favorites WHERE key=?", [(key,) for key in keys])
            conn.commit()
    return web.json_response({"ok": True, "removed": removed})


@routes.get("/workbench/api/download")
async def api_download(request: web.Request) -> web.Response:
    query = {
        key: request.rel_url.query[key]
        for key in ("filename", "subfolder", "type")
        if key in request.rel_url.query
    }
    if "filename" not in query:
        return _json_error("缺少 filename")
    if not _image_allowed(_view_owner(request), query):
        return _json_error("没有下载这张图片的权限", 403)

    name = _download_name(request.rel_url.query.get("as"), os.path.basename(query["filename"]))
    disposition = f"attachment; filename=\"{name}\"; filename*=UTF-8''{quote(name)}"
    timeout = aiohttp.ClientTimeout(total=300, connect=10)
    async with aiohttp.ClientSession(timeout=timeout) as session:
        async with session.get(f"{_base_url()}/view", params=query) as response:
            payload = await response.read()
            return web.Response(
                body=payload,
                status=response.status,
                headers={
                    "Content-Disposition": disposition,
                    "Content-Type": response.headers.get("Content-Type", "application/octet-stream"),
                },
            )


@routes.post("/workbench/api/runs/{rid}/cancel")
async def api_run_cancel(request: web.Request) -> web.Response:
    rid = request.match_info["rid"]
    row = _get_run(rid)
    if row is None:
        return _json_error("任务不存在", 404)
    if not _run_visible(row, _view_owner(request)):
        return _json_error("没有访问这个任务的权限", 403)
    if row["status"] not in ("queued", "running"):
        return web.json_response({"ok": True, "cancelled": False, "reason": "任务已经结束"})

    _CANCEL_RUNS.add(rid)
    try:
        items = json.loads(row["items_json"] or "[]")
    except ValueError:
        items = []
    prompt_ids = [item.get("prompt_id") for item in items if item.get("prompt_id")]

    timeout = aiohttp.ClientTimeout(total=15, connect=5)
    async with aiohttp.ClientSession(timeout=timeout) as session:
        running: set[str] = set()
        try:
            async with session.get(f"{_base_url()}/queue") as resp:
                queue = await resp.json()
            running = {entry[1] for entry in queue.get("queue_running") or [] if len(entry) > 1}
        except Exception:  # noqa: BLE001 - 队列读不到就只走本地取消
            LOGGER.exception("workbench: read queue failed")

        # 正在跑的打断它，还没开始的从队列里删掉
        if running & set(prompt_ids):
            try:
                async with session.post(f"{_base_url()}/interrupt") as resp:
                    await resp.read()
            except Exception:  # noqa: BLE001
                LOGGER.exception("workbench: interrupt failed")

        waiting = [pid for pid in prompt_ids if pid not in running]
        if waiting:
            try:
                async with session.post(f"{_base_url()}/queue", json={"delete": waiting}) as resp:
                    await resp.read()
            except Exception:  # noqa: BLE001
                LOGGER.exception("workbench: queue delete failed")

    return web.json_response({"ok": True, "cancelled": True})


@routes.get("/workbench/api/runs/{rid}")
async def api_run(request: web.Request) -> web.Response:
    row = _get_run(request.match_info["rid"])
    if row is None:
        return _json_error("任务不存在", 404)
    if not _run_visible(row, _view_owner(request)):
        return _json_error("没有访问这个任务的权限", 403)
    items = json.loads(row["items_json"])
    for item in items:
        item["images"] = _dedupe_images(item.get("images") or [])
        _attach_image_facts(item["images"])
    return web.json_response({
        "ok": True,
        "run": {
            "id": row["id"],
            "template_name": row["template_name"],
            "status": row["status"],
            "items": items,
            "created_at": row["created_at"],
            "finished_at": row["finished_at"],
            "addr": row["addr"] or "",
            "token": _token_display(row["token_id"]),
        },
    })


_MAX_UPLOAD = 32 * 1024 * 1024
_IMAGE_EXTENSIONS = {".png", ".jpg", ".jpeg", ".webp", ".gif", ".bmp"}


@routes.post("/workbench/api/upload")
async def api_upload(request: web.Request) -> web.Response:
    """上传参考图：只收图片、限制 32MB、服务端重命名并记录归属。

    原来的实现把客户端 multipart 原样转给 ComfyUI：谁都能覆盖别人的 input 文件，
    上传后也没有归属记录，导致任何设备都能按文件名读到别人的参考图。这里改成自己重建
    multipart：丢掉客户端的 overwrite/subfolder/type，文件名由服务端生成。
    """
    if request.content_length and request.content_length > _MAX_UPLOAD:
        return _json_error("文件太大（上限 32 MB）", 413)
    try:
        reader = await request.multipart()
    except Exception:  # noqa: BLE001 - 不是 multipart
        return _json_error("需要 multipart/form-data 上传")
    data: bytes | None = None
    filename = ""
    content_type = "application/octet-stream"
    async for part in reader:
        if part.name == "image":
            filename = part.filename or ""
            content_type = part.headers.get("Content-Type") or "application/octet-stream"
            data = await part.read()
        else:
            await part.read()
    if not data:
        return _json_error("缺少 image 文件")
    if len(data) > _MAX_UPLOAD:
        return _json_error("文件太大（上限 32 MB）", 413)
    ext = os.path.splitext(filename)[1].lower()
    if ext not in _IMAGE_EXTENSIONS:
        return _json_error("只支持 png / jpg / webp / gif / bmp", 400)

    owner = _request_owner(request)
    safe_name = f"{(owner or 'local')[:8]}_{uuid.uuid4().hex[:10]}{ext}"
    form = aiohttp.FormData()
    form.add_field("image", data, filename=safe_name, content_type=content_type)
    form.add_field("type", "input")
    form.add_field("overwrite", "false")

    timeout = aiohttp.ClientTimeout(total=120, connect=10)
    async with aiohttp.ClientSession(timeout=timeout) as session:
        async with session.post(f"{_base_url()}/upload/image", data=form) as resp:
            payload = await resp.read()
            if resp.status == 200:
                try:
                    info = json.loads(payload)
                    name = str(info.get("name") or "")
                    subfolder = str(info.get("subfolder") or "")
                    kind = str(info.get("type") or "input")
                    if name:
                        _record_input_owner(f"{kind}/{subfolder}/{name}", owner)
                except (ValueError, TypeError):
                    LOGGER.debug("workbench: record input owner failed", exc_info=True)
            return web.Response(body=payload, status=resp.status, content_type="application/json")


@routes.get("/workbench/api/image")
async def api_image(request: web.Request) -> web.Response:
    query = {
        key: request.rel_url.query[key]
        for key in ("filename", "subfolder", "type", "v")
        if key in request.rel_url.query
    }
    if "filename" not in query:
        return _json_error("缺少 filename")
    if not _image_allowed(_view_owner(request), query):
        return _json_error("没有访问这张图片的权限", 403)

    # 缩略图：图库/结果网格用，体积只有原图的几十分之一
    width_param = request.rel_url.query.get("w", "")
    if width_param.isdigit():
        width = max(32, min(2048, int(width_param)))
        thumb = await _ensure_thumbnail(query, width)
        if thumb:
            return web.FileResponse(thumb, headers={"Cache-Control": "public, max-age=604800"})

    timeout = aiohttp.ClientTimeout(total=300, connect=10)
    async with aiohttp.ClientSession(timeout=timeout) as session:
        async with session.get(f"{_base_url()}/view", params=query) as upstream:
            response = web.StreamResponse(
                status=upstream.status,
                headers={"Cache-Control": "public, max-age=3600"},
            )
            response.content_type = upstream.headers.get("Content-Type", "application/octet-stream")
            if upstream.content_length:
                response.content_length = upstream.content_length
            await response.prepare(request)
            async for chunk in upstream.content.iter_chunked(65536):
                await response.write(chunk)
            await response.write_eof()
            return response


_THUMB_FORMAT: str | None = None


def _thumb_format() -> str:
    """预览图格式：优先 WebP（同尺寸比 JPEG 小 25~40%），Pillow 不支持时退回 JPEG。"""
    global _THUMB_FORMAT
    if _THUMB_FORMAT is None:
        try:
            from PIL import Image

            Image.init()
            _THUMB_FORMAT = "webp" if "WEBP" in Image.SAVE else "jpg"
        except Exception:  # noqa: BLE001
            _THUMB_FORMAT = "jpg"
    return _THUMB_FORMAT


def _thumbnail_path(query: dict, width: int) -> str:
    # 版本号用**源图真实的 mtime**（服务端自己 stat），不依赖客户端传的 v：
    # 同名文件被重写时（删图后 ComfyUI 会复用文件名）缓存自然失效，也不会因为客户端不传 v 而吃到旧图。
    stamp = ""
    source = _image_source_path(query)
    if source:
        try:
            stamp = str(int(os.path.getmtime(source)))
        except OSError:
            stamp = ""
    key = (
        f"{query.get('type', 'output')}/{query.get('subfolder', '')}/"
        f"{query['filename']}@{width}@{stamp}@{_thumb_format()}"
    )
    digest = hashlib.sha1(key.encode("utf-8")).hexdigest()[:20]
    return os.path.join(_THUMB_DIR, f"{digest}.{_thumb_format()}")


def _render_thumbnail(data: bytes, path: str, width: int) -> bool:
    try:
        import io

        from PIL import Image

        with Image.open(io.BytesIO(data)) as image:
            image = image.convert("RGB")
            # 不要放大小图：960 宽的图请求 1280 只会糊，不会更清楚
            width = min(width, image.width)
            ratio = width / max(1, image.width)
            height = max(1, int(round(image.height * ratio)))
            image = image.resize((width, height), Image.LANCZOS)
            os.makedirs(os.path.dirname(path), exist_ok=True)
            if _thumb_format() == "webp":
                # method=2：编码快 5 倍，体积只差一点点
                image.save(path, "WEBP", quality=75, method=2)
            else:
                image.save(path, "JPEG", quality=80 if width >= 1024 else 78, optimize=True)
        return True
    except Exception:  # noqa: BLE001 - 缩略图失败就回退原图
        LOGGER.exception("workbench: thumbnail failed")
        return False


def _read_file(path: str) -> bytes | None:
    try:
        with open(path, "rb") as handle:
            return handle.read()
    except OSError:
        return None


async def _ensure_thumbnail(query: dict, width: int) -> str | None:
    path = _thumbnail_path(query, width)
    source = _image_source_path(query)
    if os.path.isfile(path):
        # 源图比缓存新（同名文件被重写过）就重新生成，避免预览和大图对不上
        try:
            stale = source is None or os.path.getmtime(path) < os.path.getmtime(source)
        except OSError:
            stale = False
        if not stale:
            return path

    loop = asyncio.get_running_loop()
    # 本地文件直接读：省掉一次到 ComfyUI /view 的 HTTP 往返，也让并发缩略图快很多
    data = await loop.run_in_executor(None, _read_file, source) if source else None
    if data is None:
        params = {k: v for k, v in query.items() if k in ("filename", "subfolder", "type")}
        timeout = aiohttp.ClientTimeout(total=120, connect=10)
        async with aiohttp.ClientSession(timeout=timeout) as session:
            async with session.get(f"{_base_url()}/view", params=params) as response:
                if response.status != 200:
                    return None
                data = await response.read()

    ok = await loop.run_in_executor(None, _render_thumbnail, data, path, width)
    return path if ok and os.path.isfile(path) else None


async def _warm_thumbnails(items: list[dict]) -> None:
    """出图后顺手把图库用的 360 缩略图生成好，之后打开图库不用再等生成。"""
    for item in items:
        for image in item.get("images") or []:
            query = {
                "filename": image.get("filename"),
                "subfolder": image.get("subfolder"),
                "type": image.get("type") or "output",
            }
            if not query["filename"]:
                continue
            try:
                await _ensure_thumbnail(query, 360)
            except Exception:  # noqa: BLE001 - 预热失败不影响出图结果
                LOGGER.debug("workbench: warm thumbnail failed", exc_info=True)


@routes.get("/workbench/api/health")
async def api_health(request: web.Request) -> web.Response:
    return web.json_response({"ok": True, "version": 1})


def _lan_ip() -> str:
    import socket

    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        sock.connect(("8.8.8.8", 80))
        return sock.getsockname()[0]
    except OSError:
        return ""
    finally:
        sock.close()


def _detect_tailscale_ip() -> str:
    exe = r"C:\Program Files\Tailscale\tailscale.exe"
    if not os.path.isfile(exe):
        exe = "tailscale"
    try:
        output = subprocess.check_output(
            [exe, "ip", "-4"],
            text=True,
            errors="replace",
            timeout=6,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
            stderr=subprocess.DEVNULL,
        )
    except (OSError, subprocess.SubprocessError):
        return ""
    for line in output.splitlines():
        line = line.strip()
        if line.startswith("100."):
            return line
    return ""


_TAILSCALE_CACHE: dict[str, str] = {}


def _tailscale_ip() -> str:
    if "ip" not in _TAILSCALE_CACHE:
        _TAILSCALE_CACHE["ip"] = _detect_tailscale_ip()
    return _TAILSCALE_CACHE["ip"]


@routes.get("/workbench/api/info")
async def api_info(request: web.Request) -> web.Response:
    # 局域网发现要用：已登录的账号也能读（只是 IP/端口，不含敏感数据）
    access = _request_access(request)
    if not access["admin"] and access.get("account") is None:
        return _json_error("需要登录", 403)
    return web.json_response({
        "ok": True,
        "lan_ip": _lan_ip(),
        "lan_port": LAN_PORT,
        "comfy_port": getattr(PromptServer.instance, "port", None) or 8188,
        "token_enabled": bool(_workbench_token()),
        "auto_sync": _auto_sync_enabled(),
        "tailscale_ip": _tailscale_ip(),
    })


# --------------------------------------------------------------------------
# 局域网入口：只转发 /workbench*，不暴露 ComfyUI 本体
# --------------------------------------------------------------------------

LAN_PORT = int(os.environ.get("COMFYUI_WORKBENCH_LAN_PORT", "8189"))


def _workbench_config() -> dict:
    config_path = os.path.join(_DATA_DIR, "config.json")
    try:
        with open(config_path, encoding="utf-8-sig") as handle:
            data = json.load(handle)
            return data if isinstance(data, dict) else {}
    except (OSError, ValueError):
        return {}


def _lan_enabled() -> bool:
    """默认开启；在 user/workbench/config.json 里写 {"lan": false} 可关闭。"""
    config = _workbench_config()
    if "lan" in config:
        return bool(config["lan"])
    try:
        os.makedirs(_DATA_DIR, exist_ok=True)
        with open(os.path.join(_DATA_DIR, "config.json"), "w", encoding="utf-8") as handle:
            json.dump({"lan": True, "lan_port": LAN_PORT, "token": ""}, handle, ensure_ascii=False, indent=2)
    except OSError:
        pass
    return True


def _workbench_token() -> str:
    return str(_workbench_config().get("token") or "").strip()


def _public_port() -> int:
    """公网入口端口：只监听 127.0.0.1，云隧道把流量打到这儿。"""
    raw = os.environ.get("COMFYUI_WORKBENCH_PUBLIC_PORT") or _workbench_config().get("public_port") or 8186
    try:
        port = int(raw)
    except (TypeError, ValueError):
        return 8186
    return port if 1 <= port <= 65535 else 8186


_LOGIN_PAGE_HEAD = """<!doctype html>
<html lang="zh-CN"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>工作台 · 登录</title>
<style>
*{box-sizing:border-box}
body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;padding:20px;background:#111114;color:#ececf1;font:15px/1.6 -apple-system,"Segoe UI","Microsoft YaHei",sans-serif}
form{width:min(92vw,320px);max-width:320px;background:#1d1d22;border:1px solid #2b2b33;border-radius:14px;padding:22px}
h1{font-size:16px;margin:0 0 4px}
.sub{color:#8a8a96;font-size:12px;margin:0 0 14px}
label{display:block;color:#9a9aa6;font-size:12px;margin:10px 0 4px}
input{width:100%;box-sizing:border-box;padding:11px 12px;border:1px solid #2b2b33;border-radius:10px;background:#17171b;color:#ececf1;font:inherit}
button{width:100%;margin-top:14px;padding:11px;border:none;border-radius:10px;background:#5b8cff;color:#fff;font:inherit;font-weight:600}
p.err{color:#ff9d9d;font-size:12px;margin:10px 0 0}
p.tip{color:#9a9aa6;font-size:12px;margin:12px 0 0}
</style></head><body>
<form method="post" action="/workbench/_auth">
<h1>工作台</h1>
<p class="sub">用账号登录；没有账号请找管理员开一个</p>
<label>用户名</label>
<input name="username" autocomplete="username" autocapitalize="off" spellcheck="false" autofocus />
<label>密码</label>
<input name="password" type="password" autocomplete="current-password" />
<button type="submit">登录</button>
{error}
<p class="tip">管理员在电脑上：/workbench/admin →「账户」里新建账号、分配工作流</p>
</form></body></html>"""


def _login_page(message: str = "") -> str:
    error = f'<p class="err">{message}</p>' if message else ""
    return _LOGIN_PAGE_HEAD.replace("{error}", error)


async def _handle_login_form(request: web.Request) -> web.Response:
    source = _auth_source(request)
    if _auth_blocked(source):
        return _too_many_attempts(True)
    try:
        form = await request.post()
    except Exception:  # noqa: BLE001
        return web.Response(status=400, text=_login_page("表单格式不对"), content_type="text/html")
    username = str(form.get("username") or "").strip()
    password = str(form.get("password") or "")
    row = _login_account(username, password) if username else None
    if row is None:
        _note_auth_failure(source)
        return web.Response(status=401, text=_login_page("用户名或密码不对"), content_type="text/html")
    _clear_auth_failures(source)
    session = _session_create(row["id"])
    response = _redirect("/workbench")
    response.set_cookie(
        SESSION_COOKIE, session, max_age=SESSION_DAYS * 86400, httponly=True, samesite="Lax"
    )
    LOGGER.info("workbench: 账号登录成功 user=%s", row["username"])
    return response


_ADMIN_DENIED_PAGE = """<!doctype html>
<html lang="zh-CN"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>工作台 · 没有管理权限</title>
<style>
*{box-sizing:border-box}
body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;padding:20px;background:#111114;color:#ececf1;font:15px/1.6 -apple-system,"Segoe UI","Microsoft YaHei",sans-serif}
div{width:min(86vw,340px);background:#1d1d22;border:1px solid #2b2b33;border-radius:14px;padding:22px}
h1{font-size:16px;margin:0 0 10px}
p{color:#9a9aa6;font-size:13px;margin:0}
</style></head><body><div>
<h1>这台设备没有管理权限</h1>
<p>管理页只能在电脑上打开：http://127.0.0.1:8188/workbench/admin 。在那里可以把本设备设为管理员。</p>
</div></body></html>"""


def _redirect(location: str, token: str = "") -> web.Response:
    response = web.Response(status=302, headers={"Location": location})
    if token:
        response.set_cookie("wb_token", token, max_age=30 * 24 * 3600, httponly=True, samesite="Lax")
    return response


# 口令门限流：同一来源 5 分钟内错 5 次就锁 5 分钟，防止局域网里慢速爆破
AUTH_MAX_FAILS = 5
AUTH_FAIL_WINDOW = 300.0
_AUTH_FAILS: dict[str, list[float]] = {}
_AUTH_LOCK = threading.Lock()


def _auth_source(request: web.Request) -> str:
    """限流的来源键。经 8189 / 公网入口转发后 request.remote 都是回环，
    必须换成代理带过来的真实客户端地址，否则一个人错 5 次就锁死所有人。
    """
    addr = (request.remote or "").strip()
    if _is_loopback(addr):
        forwarded = (request.headers.get("X-Workbench-Addr") or "").strip()
        if forwarded and not _is_loopback(forwarded):
            return forwarded
        public = _public_client_addr(request)
        if public and not _is_loopback(public):
            return public
    return addr or "unknown"


def _auth_blocked(source: str) -> bool:
    now = time.time()
    with _AUTH_LOCK:
        hits = [stamp for stamp in _AUTH_FAILS.get(source, []) if now - stamp < AUTH_FAIL_WINDOW]
        if hits:
            _AUTH_FAILS[source] = hits
        else:
            _AUTH_FAILS.pop(source, None)
        return len(hits) >= AUTH_MAX_FAILS


def _note_auth_failure(source: str) -> None:
    with _AUTH_LOCK:
        _AUTH_FAILS.setdefault(source, []).append(time.time())


def _clear_auth_failures(source: str) -> None:
    with _AUTH_LOCK:
        _AUTH_FAILS.pop(source, None)


def _secret_matches(supplied: str, expected: str) -> bool:
    return hmac.compare_digest(supplied.encode("utf-8"), expected.encode("utf-8"))


def _too_many_attempts(is_page: bool) -> web.Response:
    message = "口令尝试次数过多，请 5 分钟后再试"
    if is_page:
        return web.Response(status=429, text=message, content_type="text/html", headers={"Retry-After": "300"})
    return web.json_response({"ok": False, "error": message}, status=429, headers={"Retry-After": "300"})


_UNSAFE_METHODS = {"POST", "PUT", "PATCH", "DELETE"}


def _cross_site(request: web.Request) -> bool:
    """跨站表单/脚本不能盲打「批准设备」「开关公网」这类接口。

    只在 8189 / 8186 这两个入口判断（那里看得到浏览器原始的 Host 和 Origin）；
    转发到 8188 之后 Host 已经变成 127.0.0.1，再比会全部误杀。
    没有 Origin 的请求（App、curl、手机原生客户端）照常放行。
    """
    if (request.headers.get("Sec-Fetch-Site") or "").lower() == "cross-site":
        return True
    origin = (request.headers.get("Origin") or "").strip()
    if not origin:
        return False
    host = (request.headers.get("Host") or "").strip().lower()
    if not host:
        return False
    try:
        parsed = URL(origin)
    except ValueError:
        return True
    return parsed.authority.lower() != host


async def _workbench_gate(
    request: web.Request, trust_loopback: bool, public: bool = False
) -> web.Response | None:
    """口令 + 设备授权。返回响应表示拦下，None 表示放行。

    8189 代理即使来自本机也照样要口令；8188 是本机端口，loopback 全放行。
    public=True 是公网隧道的入口：来源必然是回环地址，但必须当外部设备处理。
    """
    loopback = (not public) and _is_loopback(request.remote)
    if trust_loopback and loopback:
        return None

    # 账户登录表单：不管有没有配访问口令，都要能走这条路
    if request.path == "/workbench/_auth" and request.method == "POST":
        return await _handle_login_form(request)

    account = _session_account(request.cookies.get(SESSION_COOKIE, ""))
    compat = _compat_devices_enabled()
    device_id = _device_key(request, public=public)
    legacy_ok = False
    if compat:
        legacy_ok = bool(device_id) and _device_approved(device_id)
        if not legacy_ok:
            legacy_token = _workbench_token()
            supplied = (
                request.query.get("token")
                or request.headers.get("X-Workbench-Token")
                or request.cookies.get("wb_token")
            )
            legacy_ok = bool(legacy_token) and _secret_matches(str(supplied or ""), legacy_token)
    device_ok = account is not None or legacy_ok
    limit_reason = _device_limit_reason(device_id) if (compat and account is None and device_ok) else ""
    if limit_reason:
        device_ok = False
    is_api = request.path.startswith("/workbench/api/")
    is_static = request.path.startswith("/workbench/static/")
    is_page = request.method == "GET" and not is_api

    # 公网入口凭「邀请令牌 + 电脑点允许」两道门，不再要访问口令；
    # 但如果把设备授权关了（config.json 的 pair=false），就退回要求口令，免得公网完全裸奔。
    is_login_api = request.path in ("/workbench/api/login", "/workbench/api/logout")
    # 账户是唯一的远程通行证：没有有效会话就只给登录页 / 登录接口。
    # （8188 本机回环仍是超级管理员，作为防锁死的兜底入口。）
    if not request.path.startswith("/workbench") or device_ok:
        return None

    allow_unpaired = (
        is_static
        or request.path == "/workbench/_pair"
        or request.path.startswith("/workbench/api/pair")
        or request.path.startswith("/workbench/api/me")
        or is_login_api
    )
    if allow_unpaired or loopback:
        return None
    if is_page:
        return web.Response(status=401, text=_login_page("请先登录"), content_type="text/html")
    return web.json_response({"ok": False, "error": "请先登录（没有有效会话）"}, status=401)
    return None


@web.middleware
async def _workbench_middleware(request: web.Request, handler):
    blocked = await _workbench_gate(request, trust_loopback=True)
    if blocked is not None:
        return blocked
    return await handler(request)


if getattr(PromptServer.instance, "app", None) is not None:
    PromptServer.instance.app.middlewares.append(_workbench_middleware)


def _core_headers(request: web.Request, device: str) -> dict:
    """转发给 ComfyUI 本体的请求头：清掉客户端自带的身份，必要时补上真实设备身份。"""
    headers = {
        key: value
        for key, value in request.headers.items()
        if key.lower()
        not in (
            "host", "content-length", "x-workbench-device", "x-workbench-public",
            "x-workbench-proxied", "x-workbench-addr",
        )
    }
    # ComfyUI 的 origin 中间件会比对 Host 与 Origin；这里统一改写成回环地址，
    # 否则手机从局域网 IP 发 POST 会被判 403。
    loopback = f"http://127.0.0.1:{getattr(PromptServer.instance, 'port', None) or 8188}"
    if "Origin" in headers:
        headers["Origin"] = loopback
    if "Referer" in headers:
        headers["Referer"] = f"{loopback}/"
    if device:
        headers["X-Workbench-Device"] = device
    # 代理转发的来源永远是回环，把真实客户端地址带给核心（队列页要显示）
    headers["X-Workbench-Addr"] = (request.remote or "").strip()
    return headers


async def _forward_to_core(request: web.Request, headers: dict) -> web.Response:
    body = await request.read()
    timeout = aiohttp.ClientTimeout(total=600, connect=10)
    # 用 raw_path + encoded=True 转发：raw_path 已经包含 query（aiohttp 语义），
    # 绝不能再拼一次 query，也绝不能让 yarl 重新规范化点段。
    raw = request.raw_path or ""
    target = URL(f"{_base_url()}{raw}", encoded=True)
    async with aiohttp.ClientSession(timeout=timeout) as session:
        async with session.request(
            request.method,
            target,
            data=body or None,
            headers=headers,
        ) as upstream:
            out_headers = {
                key: value
                for key, value in upstream.headers.items()
                if key.lower() not in ("content-length", "transfer-encoding", "content-encoding", "content-type")
            }
            stream = web.StreamResponse(status=upstream.status, headers=out_headers)
            if upstream.content_type:
                stream.content_type = upstream.content_type
            if upstream.content_length:
                stream.content_length = upstream.content_length
            await stream.prepare(request)
            try:
                async for chunk in upstream.content.iter_chunked(65536):
                    await stream.write(chunk)
                await stream.write_eof()
            except ConnectionError:
                # 手机弱网 / 用户退出看图时很常见：客户端先断开，不是服务端错误，别刷 traceback
                LOGGER.debug("workbench: client left while streaming %s", request.path)
            return stream


# 代理只允许转发这些路径；同时拒绝任何点段（. / .. / %2e / %2f / 反斜杠）。
# 不加这一层的话 /workbench/static/../api/devices 会被闸门当“静态资源”放行，
# 转发时 yarl 把 .. 归一化成 /workbench/api/devices，直接变成管理员接口。
_WORKBENCH_EXACT_PATHS = {
    "/workbench",
    "/workbench/",
    "/workbench/admin",
    "/workbench/sw.js",
    "/workbench/manifest.webmanifest",
    "/workbench/_pair",
    "/workbench/_auth",
}
_WORKBENCH_PATH_PREFIXES = ("/workbench/api/", "/workbench/static/", "/workbench/icon/")


def _safe_proxy_path(request: web.Request) -> bool:
    # raw_path 会带上 query 字符串；图片请求的 subfolder 正常就会编码成 %5C / %2F，
    # 只能对「路径部分」做点段检查，否则所有带子目录的图都会被误杀成 404
    raw = (request.raw_path or "").split("?", 1)[0]
    path = (request.path or "")
    low = raw.lower()
    if "\\" in raw or "\\" in path:
        return False
    if "%2e" in low or "%2f" in low or "%5c" in low:
        return False
    if re.search(r"(^|/)\.{1,2}(/|$)", path):
        return False
    if path in _WORKBENCH_EXACT_PATHS:
        return True
    return any(path.startswith(prefix) for prefix in _WORKBENCH_PATH_PREFIXES)


async def _lan_proxy(request: web.Request) -> web.Response:
    """局域网 / Tailscale 入口（8189）：过闸后转发给 ComfyUI 本体的 /workbench*。"""
    if not _safe_proxy_path(request):
        raise web.HTTPNotFound()
    if request.method in _UNSAFE_METHODS and _cross_site(request):
        return web.json_response({"ok": False, "error": "跨站请求被拒绝"}, status=403)

    blocked = await _workbench_gate(request, trust_loopback=False)
    if blocked is not None:
        return blocked
    if _is_loopback(request.remote):
        # 本机浏览器访问 8189：按本机超管处理（不转发任何设备身份）
        return await _forward_to_core(request, _core_headers(request, ""))
    # 外部设备（局域网 / Tailscale）：必须带非空身份 + 代理标记，
    # 免得核心把这次转发当成本机超管
    device = _device_key(request) or "anon"
    headers = _core_headers(request, device)
    headers["X-Workbench-Proxied"] = "1"
    return await _forward_to_core(request, headers)


async def _public_proxy(request: web.Request) -> web.Response:
    """公网隧道入口（只监听 127.0.0.1）：来访一律当外部设备，不做本机放行。"""
    if not _safe_proxy_path(request):
        raise web.HTTPNotFound()
    if request.method in _UNSAFE_METHODS and _cross_site(request):
        return web.json_response({"ok": False, "error": "跨站请求被拒绝"}, status=403)

    blocked = await _workbench_gate(request, trust_loopback=False, public=True)
    if blocked is not None:
        return blocked

    # 访客能自己改 Cookie 和请求头，身份只认 16 位 hex；没有身份就显式标 public，
    # 免得后端把这次请求当成本机超管
    device = _device_key(request, public=True) or "public"
    headers = _core_headers(request, device)
    headers["X-Workbench-Proxied"] = "1"
    headers["X-Workbench-Public"] = "1"
    return await _forward_to_core(request, headers)


# --------------------------------------------------------------------------
# 任意网络：Cloudflare Quick Tunnel
# 思路参考 copylee711/dsh-remote-control：免账号、临时公网地址，
# 电脑连不上 Cloudflare 时可走系统代理。
# --------------------------------------------------------------------------

_REMOTE_LOCK = threading.Lock()
_REMOTE_STATE: dict[str, Any] = {
    "status": "off", "url": "", "provider": "", "error": "", "pid": None, "enable_url": "",
}
_REMOTE_STOP = threading.Event()
_REMOTE_PROC: subprocess.Popen | None = None

_REMOTE_PROCS: list[subprocess.Popen] = []
_PROCS_LOCK = threading.Lock()
_TUNNEL_PID_FILE = os.path.join(_DATA_DIR, "tunnels.json")
_NO_WINDOW = getattr(subprocess, "CREATE_NO_WINDOW", 0)


def _read_tunnel_pids() -> list[int]:
    try:
        with open(_TUNNEL_PID_FILE, encoding="utf-8") as handle:
            data = json.load(handle)
        return [int(item) for item in data if isinstance(item, (int, float))]
    except (OSError, ValueError):
        return []


def _write_tunnel_pids(pids: list[int]) -> None:
    try:
        os.makedirs(_DATA_DIR, exist_ok=True)
        with open(_TUNNEL_PID_FILE, "w", encoding="utf-8") as handle:
            json.dump(pids, handle)
    except OSError:
        pass


def _remember_tunnel_pid(pid: int) -> None:
    pids = [item for item in _read_tunnel_pids() if item != pid]
    pids.append(pid)
    _write_tunnel_pids(pids)


def _forget_tunnel_pid(pid: int) -> None:
    _write_tunnel_pids([item for item in _read_tunnel_pids() if item != pid])


def _image_name(pid: int) -> str:
    try:
        output = subprocess.check_output(
            ["tasklist", "/FI", f"PID eq {pid}", "/FO", "CSV", "/NH"],
            text=True,
            errors="replace",
            creationflags=_NO_WINDOW,
        )
    except (OSError, subprocess.SubprocessError):
        return ""
    for line in output.splitlines():
        if line.startswith('"'):
            return line.split('","')[0].strip('"').lower()
    return ""


def _kill_stale_tunnels() -> None:
    """清理上次运行残留的隧道进程：ComfyUI 被强杀时子进程不会被自动回收。"""
    for pid in _read_tunnel_pids():
        if pid == os.getpid():
            continue
        name = _image_name(pid)
        if name not in ("cloudflared.exe", "ssh.exe"):
            continue
        try:
            os.kill(pid, signal.SIGTERM)
            LOGGER.info("workbench: killed stale tunnel pid %s (%s)", pid, name)
        except OSError:
            pass
    _write_tunnel_pids([])


def _kill_tracked_tunnels() -> None:
    with _PROCS_LOCK:
        procs = list(_REMOTE_PROCS)
        _REMOTE_PROCS.clear()
    for proc in procs:
        try:
            if proc.poll() is None:
                proc.terminate()
                LOGGER.info("workbench: terminated previous tunnel pid %s", proc.pid)
        except OSError:
            pass
        _forget_tunnel_pid(proc.pid)


def _track_tunnel(proc: subprocess.Popen) -> None:
    with _PROCS_LOCK:
        _REMOTE_PROCS.append(proc)
    _remember_tunnel_pid(proc.pid)


def _untrack_tunnel(proc: subprocess.Popen) -> None:
    with _PROCS_LOCK:
        if proc in _REMOTE_PROCS:
            _REMOTE_PROCS.remove(proc)
    _forget_tunnel_pid(proc.pid)


def _detect_system_proxy() -> str:
    try:
        import winreg

        with winreg.OpenKey(
            winreg.HKEY_CURRENT_USER,
            r"Software\Microsoft\Windows\CurrentVersion\Internet Settings",
        ) as key:
            enabled, _ = winreg.QueryValueEx(key, "ProxyEnable")
            server, _ = winreg.QueryValueEx(key, "ProxyServer")
        if enabled and server:
            if "=" in server:
                parts = dict(item.split("=", 1) for item in server.split(";") if "=" in item)
                server = parts.get("https") or parts.get("http") or ""
            if server:
                return server if server.startswith("http") else f"http://{server}"
    except (OSError, ValueError, ImportError):
        pass
    return ""


def _remote_config() -> dict:
    config = _workbench_config().get("remote")
    return config if isinstance(config, dict) else {}


def _set_remote(
    status: str, url: str = "", error: str = "", provider: str = "", pid: int | None = None,
    enable_url: str = "",
) -> None:
    with _REMOTE_LOCK:
        _REMOTE_STATE.update(
            status=status, url=url, provider=provider, error=error, pid=pid, enable_url=enable_url
        )


def _remote_snapshot() -> dict:
    with _REMOTE_LOCK:
        return dict(_REMOTE_STATE)


def _save_config_key(key: str, value: Any) -> None:
    path = os.path.join(_DATA_DIR, "config.json")
    data = _workbench_config()
    data[key] = value
    try:
        os.makedirs(_DATA_DIR, exist_ok=True)
        with open(path, "w", encoding="utf-8") as handle:
            json.dump(data, handle, ensure_ascii=False, indent=2)
    except OSError:
        LOGGER.warning("workbench: 保存 config 失败", exc_info=True)


def _set_remote_provider(provider: str) -> None:
    """把线路选择写进 config.json（保留其它字段，无 BOM）。"""
    path = os.path.join(_DATA_DIR, "config.json")
    data = _workbench_config()
    remote = data.get("remote")
    if not isinstance(remote, dict):
        remote = {}
    remote["provider"] = provider
    data["remote"] = remote
    try:
        os.makedirs(_DATA_DIR, exist_ok=True)
        with open(path, "w", encoding="utf-8") as handle:
            json.dump(data, handle, ensure_ascii=False, indent=2)
    except OSError:
        LOGGER.warning("workbench: 保存 remote.provider 失败", exc_info=True)


def _tailscale_exe() -> str:
    exe = r"C:\Program Files\Tailscale\tailscale.exe"
    return exe if os.path.isfile(exe) else "tailscale"


def _tailnet_status() -> dict:
    try:
        output = subprocess.check_output(
            [_tailscale_exe(), "status", "--json"],
            text=True,
            errors="replace",
            timeout=8,
            creationflags=_NO_WINDOW,
            stderr=subprocess.DEVNULL,
        )
        data = json.loads(output)
    except (OSError, subprocess.SubprocessError, ValueError):
        return {}
    return data if isinstance(data, dict) else {}


def _tailnet_dns_name() -> str:
    """comfyui-host.tailxxxx.ts.net（Funnel 的固定域名）。"""
    return str((_tailnet_status().get("Self") or {}).get("DNSName") or "").rstrip(".")


def _tailnet_node_id() -> str:
    return str((_tailnet_status().get("Self") or {}).get("ID") or "")


def _funnel_enable_url() -> str:
    node = _tailnet_node_id()
    return f"https://login.tailscale.com/f/funnel?node={node}" if node else ""


def _funnel_configured() -> bool:
    """tailscaled 里是否真的挂着 funnel 配置（CLI 卡住超时的时候不能瞎猜）。"""
    try:
        output = subprocess.check_output(
            [_tailscale_exe(), "funnel", "status"],
            text=True,
            errors="replace",
            timeout=8,
            creationflags=_NO_WINDOW,
            stderr=subprocess.STDOUT,
        )
    except (OSError, subprocess.SubprocessError):
        return False
    return "No serve config" not in output and "https://" in output


def _run_tailscale_funnel() -> int:
    """Tailscale Funnel：把公网入口挂到固定的 https://<节点>.<tailnet>.ts.net。"""
    try:
        proc = subprocess.Popen(
            [_tailscale_exe(), "funnel", "--bg", str(_public_port())],
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            text=True,
            encoding="utf-8",
            errors="replace",
            creationflags=_NO_WINDOW,
        )
    except OSError as exc:
        _set_remote("error", error=f"启动 tailscale 失败：{exc}", provider="tailscale")
        return 1

    _track_tunnel(proc)
    _set_remote("starting", provider="tailscale", pid=proc.pid)
    try:
        try:
            output, _ = proc.communicate(timeout=10)
        except subprocess.TimeoutExpired as exc:
            proc.kill()
            raw = exc.output or b""
            output = raw if isinstance(raw, str) else raw.decode("utf-8", "replace")

        text = output or ""
        enable = re.search(r"https://login\.tailscale\.com/\S+", text)
        if not _funnel_configured():
            _set_remote(
                "error",
                error="Tailscale Funnel 还没开启：点下面的链接去后台开启（只需一次），再回来点「开启」",
                provider="tailscale",
                enable_url=enable.group(0) if enable else _funnel_enable_url(),
            )
            return 1

        host = _tailnet_dns_name()
        if not host:
            _set_remote(
                "error",
                error="拿不到 Tailscale 域名：先确认 Tailscale 已登录、MagicDNS 已开启",
                provider="tailscale",
            )
            return 1

        _set_remote("running", url=f"https://{host}", provider="tailscale")
        LOGGER.info("workbench: tailscale funnel %s -> %s", _public_port(), host)
        return 0
    finally:
        _untrack_tunnel(proc)


def _stop_tailscale_funnel() -> None:
    try:
        subprocess.run(
            [_tailscale_exe(), "funnel", "reset"],
            timeout=20,
            creationflags=_NO_WINDOW,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
        )
    except (OSError, subprocess.SubprocessError):
        LOGGER.warning("workbench: 关闭 tailscale funnel 失败", exc_info=True)


def _find_cloudflared(cfg: dict) -> str:
    root = os.path.dirname(os.path.dirname(os.path.dirname(_HERE)))
    candidates = [
        str(cfg.get("cloudflared") or "").strip(),
        os.path.join(root, "tools", "cloudflared.exe"),
        os.path.join(_HERE, "cloudflared.exe"),
    ]
    for candidate in candidates:
        if candidate and os.path.isfile(candidate):
            return candidate
    return ""


def _resolve_proxy(cfg: dict) -> str:
    mode = str(cfg.get("proxy") or "auto")
    if mode == "manual":
        return str(cfg.get("proxy_url") or "").strip()
    if mode in ("auto", "system"):
        return _detect_system_proxy()
    return ""


def _run_cloudflared(exe: str, proxy: str) -> int:
    global _REMOTE_PROC
    _kill_tracked_tunnels()
    command = [exe, "tunnel", "--url", f"http://127.0.0.1:{_public_port()}", "--no-autoupdate"]
    environment = os.environ.copy()
    if proxy:
        environment["HTTPS_PROXY"] = proxy
        environment["HTTP_PROXY"] = proxy
    flags = getattr(subprocess, "CREATE_NO_WINDOW", 0)
    try:
        proc = subprocess.Popen(
            command,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            text=True,
            encoding="utf-8",
            errors="replace",
            env=environment,
            creationflags=flags,
        )
    except OSError as exc:
        _set_remote("error", error=f"启动 cloudflared 失败：{exc}", provider="cloudflare")
        return 1

    _REMOTE_PROC = proc
    _track_tunnel(proc)
    _set_remote("starting", provider="cloudflare", pid=proc.pid)
    LOGGER.info("workbench: starting Cloudflare tunnel (proxy=%s)", proxy or "off")
    try:
        assert proc.stdout is not None
        for line in proc.stdout:
            match = re.search(r"https://(?!api\.)[a-z0-9][a-z0-9-]{5,}\.trycloudflare\.com", line)
            if match:
                _set_remote("running", url=match.group(0), provider="cloudflare", pid=proc.pid)
                LOGGER.info("workbench: public URL %s", match.group(0))
            elif "failed with status" in line or "ERR" in line:
                LOGGER.warning("workbench: %s", line.strip())
        code = proc.wait()
        if _REMOTE_STOP.is_set():
            return code
        if code == 0:
            _set_remote("stopped", provider="cloudflare")
        else:
            _set_remote("error", error=f"cloudflared 退出码 {code}", provider="cloudflare")
        return code
    except Exception:  # noqa: BLE001
        LOGGER.exception("workbench: cloudflare tunnel crashed")
        _set_remote("error", error="Cloudflare 隧道异常", provider="cloudflare")
        return 1
    finally:
        _untrack_tunnel(proc)
        _REMOTE_PROC = None


def _find_ssh() -> str:
    return shutil.which("ssh") or r"C:\Windows\System32\OpenSSH\ssh.exe"


def _run_localhost_run(cfg: dict) -> int:
    global _REMOTE_PROC
    _kill_tracked_tunnels()
    ssh = str(cfg.get("ssh") or "") or _find_ssh()
    command = [
        ssh,
        "-T",
        "-o", "StrictHostKeyChecking=no",
        "-o", "UserKnownHostsFile=NUL",
        "-o", "ExitOnForwardFailure=yes",
        "-o", "ServerAliveInterval=15",
        "-o", "ServerAliveCountMax=3",
        "-o", "TCPKeepAlive=yes",
        "-R", f"80:127.0.0.1:{_public_port()}",
        "nokey@localhost.run",
    ]
    flags = getattr(subprocess, "CREATE_NO_WINDOW", 0)
    try:
        proc = subprocess.Popen(
            command,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            text=True,
            encoding="utf-8",
            errors="replace",
            creationflags=flags,
        )
    except OSError as exc:
        _set_remote("error", error=f"启动 ssh 失败：{exc}", provider="localhost.run")
        return 1

    _REMOTE_PROC = proc
    _track_tunnel(proc)
    _set_remote("starting", provider="localhost.run", pid=proc.pid)
    LOGGER.info("workbench: starting localhost.run tunnel")
    try:
        assert proc.stdout is not None
        for line in proc.stdout:
            match = re.search(r"https://[a-z0-9-]+\.(?:app\.)?lhr\.life", line)
            if match:
                _set_remote("running", url=match.group(0), provider="localhost.run", pid=proc.pid)
                LOGGER.info("workbench: public URL %s", match.group(0))
        code = proc.wait()
        if _REMOTE_STOP.is_set():
            return code
        if code == 0:
            _set_remote("stopped", provider="localhost.run")
        else:
            _set_remote("error", error=f"ssh 退出码 {code}", provider="localhost.run")
        return code
    except Exception:  # noqa: BLE001
        LOGGER.exception("workbench: localhost.run tunnel crashed")
        _set_remote("error", error="localhost.run 隧道异常", provider="localhost.run")
        return 1
    finally:
        _untrack_tunnel(proc)
        _REMOTE_PROC = None


def _remote_worker(cfg: dict, providers: list[str]) -> None:
    for provider in providers:
        # tailscale 要么直接成功，要么要人工去后台开启，重试没意义
        attempts = 1 if provider == "tailscale" else 2
        for attempt in range(attempts):
            if _REMOTE_STOP.is_set():
                return
            if provider == "cloudflare":
                exe = _find_cloudflared(cfg)
                if not exe:
                    LOGGER.warning("workbench: cloudflared not found, skip")
                    break
                code = _run_cloudflared(exe, _resolve_proxy(cfg))
            elif provider == "localhost-run":
                code = _run_localhost_run(cfg)
            elif provider == "tailscale":
                code = _run_tailscale_funnel()
            else:
                code = 1
                break
            if _REMOTE_STOP.is_set():
                return
            if code == 0:
                return
            LOGGER.warning("workbench: provider %s failed (attempt %s)", provider, attempt + 1)
            if provider == "tailscale":
                break
            time.sleep(3)
    if not _REMOTE_STOP.is_set():
        _set_remote("error", error="所有线路都连接失败")


_REMOTE_THREAD: threading.Thread | None = None


def _remote_providers(provider: str) -> list[str]:
    if provider == "auto":
        return ["cloudflare", "localhost-run"]
    if provider in ("tailscale", "cloudflare", "localhost-run"):
        return [provider]
    return ["cloudflare", "localhost-run"]


def _start_remote(force: bool = False) -> bool:
    """开公网隧道。force=True 是管理页/画布按钮点开的，只对本次会话生效，不写 config。"""
    global _REMOTE_THREAD
    cfg = _remote_config()
    if not force and not cfg.get("enabled"):
        return False
    if _REMOTE_THREAD is not None and _REMOTE_THREAD.is_alive():
        return False
    providers = _remote_providers(str(cfg.get("provider") or "auto"))
    _REMOTE_STOP.clear()
    _set_remote("starting", provider="")
    _REMOTE_THREAD = threading.Thread(
        target=_remote_worker, args=(cfg, providers), name="workbench-tunnel", daemon=True
    )
    _REMOTE_THREAD.start()
    return True


def _wait_remote_thread(timeout: float) -> None:
    thread = _REMOTE_THREAD
    if thread is not None and thread.is_alive():
        thread.join(timeout)


def _stop_remote() -> None:
    state_provider = _remote_snapshot().get("provider")
    configured = str(_remote_config().get("provider") or "auto")
    _REMOTE_STOP.set()
    _kill_tracked_tunnels()
    # 重启 ComfyUI 后 state 是空的，但 funnel 可能还挂着，按配置也顺手 reset 一次
    if state_provider == "tailscale" or configured == "tailscale":
        _stop_tailscale_funnel()
    _set_remote("off")


# 退出时只清理自己起的隧道子进程；Tailscale Funnel 是 tailscaled 的配置，留着，
# 这样重启 ComfyUI 后固定地址还在（不需要重新开启）
atexit.register(_kill_tracked_tunnels)


@routes.get("/workbench/api/remote")
async def api_remote(request: web.Request) -> web.Response:
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    return web.json_response({
        "ok": True,
        "remote": _remote_snapshot(),
        "public_port": _public_port(),
        "provider": str(_remote_config().get("provider") or "auto"),
        "tailnet_host": _tailnet_dns_name(),
    })


@routes.post("/workbench/api/remote/start")
async def api_remote_start(request: web.Request) -> web.Response:
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    provider = ""
    try:
        data = await request.json()
    except (ValueError, aiohttp.ContentTypeError):
        data = {}
    if isinstance(data, dict):
        provider = str(data.get("provider") or "").strip()
    if provider in ("auto", "tailscale", "cloudflare", "localhost-run"):
        _set_remote_provider(provider)
    else:
        provider = str(_remote_config().get("provider") or "auto")

    loop = asyncio.get_running_loop()
    # 换线路前先把旧的关干净（tailscale 要 reset funnel，cloudflare/ssh 要杀进程）
    await loop.run_in_executor(None, _stop_remote)
    await loop.run_in_executor(None, _wait_remote_thread, 6.0)
    started = _start_remote(force=True)
    return web.json_response({
        "ok": True,
        "provider": provider,
        "started": started,
        "remote": _remote_snapshot(),
    })


@routes.post("/workbench/api/remote/stop")
async def api_remote_stop(request: web.Request) -> web.Response:
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    await asyncio.get_running_loop().run_in_executor(None, _stop_remote)
    return web.json_response({"ok": True, "remote": _remote_snapshot()})


def _restore_tailscale_state() -> None:
    """启动时如果配置是 tailscale 且 funnel 还挂着，直接把状态标成运行（地址没变、令牌继续有效）。"""
    if str(_remote_config().get("provider") or "") != "tailscale":
        return
    if not _funnel_configured():
        return
    host = _tailnet_dns_name()
    if host:
        _set_remote("running", url=f"https://{host}", provider="tailscale")


def _start_lan_server() -> None:
    if not _lan_enabled():
        LOGGER.info("workbench: LAN entry disabled by config")
        return

    import threading

    def runner() -> None:
        loop = asyncio.new_event_loop()
        asyncio.set_event_loop(loop)
        app = web.Application(client_max_size=MAX_UPLOAD)
        app.router.add_route("*", "/{tail:.*}", _lan_proxy)
        app_runner = web.AppRunner(app)
        try:
            loop.run_until_complete(app_runner.setup())
            site = web.TCPSite(app_runner, "0.0.0.0", LAN_PORT)
            loop.run_until_complete(site.start())
            LOGGER.info("workbench: LAN entry http://0.0.0.0:%s/workbench", LAN_PORT)
            loop.run_forever()
        except OSError as exc:
            LOGGER.warning("workbench: LAN entry unavailable on port %s (%s)", LAN_PORT, exc)
        except Exception:  # noqa: BLE001
            LOGGER.exception("workbench: LAN entry crashed")

    threading.Thread(target=runner, name="workbench-lan", daemon=True).start()


def _start_public_server() -> None:
    """公网入口：只绑回环地址，云隧道把流量打到这儿，永远当外部请求处理。"""
    port = _public_port()

    def runner() -> None:
        loop = asyncio.new_event_loop()
        asyncio.set_event_loop(loop)
        app = web.Application(client_max_size=MAX_UPLOAD)
        app.router.add_route("*", "/{tail:.*}", _public_proxy)
        app_runner = web.AppRunner(app)
        try:
            loop.run_until_complete(app_runner.setup())
            site = web.TCPSite(app_runner, "127.0.0.1", port)
            loop.run_until_complete(site.start())
            LOGGER.info("workbench: public entry ready on 127.0.0.1:%s (tunnel only)", port)
            loop.run_forever()
        except OSError as exc:
            LOGGER.warning("workbench: public entry unavailable on port %s (%s)", port, exc)
        except Exception:  # noqa: BLE001
            LOGGER.exception("workbench: public entry crashed")

    threading.Thread(target=runner, name="workbench-public", daemon=True).start()


_kill_stale_tunnels()
_start_lan_server()
_start_public_server()
_blank_all_template_prompts()
_restore_tailscale_state()
_start_remote()

LOGGER.info("ComfyUI Workbench ready: /workbench")
