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
import getpass
import hashlib
import hmac
import ipaddress
import json
import logging
import math
import os
import random
import re
import secrets
import shutil
import signal
import sqlite3
import ssl
import subprocess
import sys
import tempfile
import threading
import time
import unicodedata
import uuid
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing
from typing import Any
from urllib.parse import quote

import aiohttp
from aiohttp import web
from yarl import URL

import folder_paths
from server import PromptServer

try:
    from .xhh import XhhError, XhhService, install_owner_key, local_owner_key, session_owner_key
except ImportError:  # 兼容直接作为普通模块加载
    from xhh import XhhError, XhhService, install_owner_key, local_owner_key, session_owner_key

try:
    from .tls_cert import certificate_spki_sha256, generate_self_signed_certificate
except ImportError:  # 兼容直接作为普通模块加载
    from tls_cert import certificate_spki_sha256, generate_self_signed_certificate

try:
    from .prompt_classifier import (
        PROMPT_CATEGORIES,
        CATEGORY_KEYS as PROMPT_CATEGORY_KEYS,
        CATEGORY_LABELS as PROMPT_CATEGORY_LABELS,
        CLASSIFIER_VERSION as _PROMPT_CLASSIFIER_VERSION,
        PROMPT_THEMES,
        PROMPT_THEME_LABELS,
        PROMPT_THEME_SET,
        PROMPT_THEME_KEY_TO_LABEL,
        PROMPT_THEME_DESCRIPTIONS,
        PROMPT_THEME_ALIASES,
        category_label as _prompt_category_label,
        split_positive_prompt as _split_positive_prompt,
    )
except ImportError:
    from prompt_classifier import (
        PROMPT_CATEGORIES,
        CATEGORY_KEYS as PROMPT_CATEGORY_KEYS,
        CATEGORY_LABELS as PROMPT_CATEGORY_LABELS,
        CLASSIFIER_VERSION as _PROMPT_CLASSIFIER_VERSION,
        PROMPT_THEMES,
        PROMPT_THEME_LABELS,
        PROMPT_THEME_SET,
        PROMPT_THEME_KEY_TO_LABEL,
        PROMPT_THEME_DESCRIPTIONS,
        PROMPT_THEME_ALIASES,
        category_label as _prompt_category_label,
        split_positive_prompt as _split_positive_prompt,
    )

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
MAX_ACTIVE_RUNS_PER_OWNER = 2
MAX_UPLOAD_CONCURRENCY = 2
HEAVY_RATE_WINDOW = 600.0
HEAVY_RATE_LIMITS = {
    "generate": 30,
    "upload": 40,
    "tagger": 20,
    "llm": 20,
}
_HEAVY_RATE_LOCK = threading.Lock()
_HEAVY_RATE_EVENTS: dict[str, list[float]] = {}
_HEAVY_RATE_MAX_BUCKETS = 4096
_UPLOAD_INFLIGHT = 0


class RunLimitError(Exception):
    """同一账号同时排队/执行中的生成任务过多。"""


def _heavy_rate_ok(bucket: str, owner: str, limit: int | None = None, window: float = HEAVY_RATE_WINDOW) -> bool:
    """按账号限制高资源接口调用频率；容量满时按时间清旧桶。"""
    cap = limit if limit is not None else HEAVY_RATE_LIMITS.get(bucket, 30)
    key = f"{bucket}:{owner or 'local'}"
    now = time.time()
    with _HEAVY_RATE_LOCK:
        if len(_HEAVY_RATE_EVENTS) >= _HEAVY_RATE_MAX_BUCKETS:
            for item in list(_HEAVY_RATE_EVENTS):
                fresh = [stamp for stamp in _HEAVY_RATE_EVENTS.get(item, []) if now - stamp < window]
                if fresh:
                    _HEAVY_RATE_EVENTS[item] = fresh
                else:
                    _HEAVY_RATE_EVENTS.pop(item, None)
        hits = [stamp for stamp in _HEAVY_RATE_EVENTS.get(key, []) if now - stamp < window]
        if len(hits) >= cap:
            _HEAVY_RATE_EVENTS[key] = hits
            return False
        hits.append(now)
        _HEAVY_RATE_EVENTS[key] = hits
        return True

_TASKS: set[asyncio.Task] = set()
# 当前进程里真正有 _run_batch 协程在跑的 run id；用于区分“活任务”和重启后残留记录。
_ACTIVE_RUNS: set[str] = set()
# 本进程内被删除的图片 key：活任务后续落库时过滤掉它们，避免把已删图写回 runs。
_DELETED_IMAGE_KEYS: set[str] = set()
WORKBENCH_CLIENT_ID = "comfyui-workbench"
# prompt_id -> {
#   "plan": {node_id: weight} | None,
#   "nodes": {node_id: {"status": "running|finished", "fraction": float}},
#   "current_node": str, "done": bool, "updated_at": float,
# }
_RUN_PROGRESS: dict[str, dict[str, Any]] = {}
_RUN_PROGRESS_LOCK = threading.Lock()
_THEME_SAVE_WAIT = 0.6
_THEME_BATCH_MAX_GROUPS = 6
_THEME_BATCH_MAX_CHARS = 2600
_THEME_JOB: dict[str, Any] = {
    "running": False,
    "scheduled": False,
    "force": False,
    "total_groups": 0,
    "done_groups": 0,
    "failed_groups": 0,
    "total_prompts": 0,
    "done_prompts": 0,
    "started_at": 0.0,
    "updated_at": 0.0,
    "error": "",
}
_THEME_JOB_LOCK = threading.Lock()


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
PBKDF2_ROUNDS = 600_000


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


_DUMMY_PASSWORD_HASH = _hash_password(secrets.token_urlsafe(16))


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
    return _parse_account_templates(row["templates"])


def _access_from_account(row: sqlite3.Row) -> dict:
    return {
        "admin": row["role"] == "admin",
        "templates": _account_templates(row),
        "account": _account_public(row),
    }


XHH_INSTALL_ID_HEADER = "X-Workbench-Install-Id"
XHH_INSTALL_KEY_HEADER = "X-Workbench-Install-Key"
_XHH_INSTALL_ID_RE = re.compile(r"^[0-9a-fA-F]{16,64}$")
_XHH_INSTALL_KEY_RE = re.compile(r"^[0-9a-fA-F]{32,128}$")
XHH_MAX_INSTALLS_PER_ACCOUNT = 8
XHH_INSTALL_TOUCH_SECONDS = 300.0
# 满额时只能淘汰长期不用的安装身份，避免一次会话批量注册新 install_id 挤掉活跃设备的小黑盒登录态。
XHH_INSTALL_STALE_SECONDS = 7 * 86400.0


def _xhh_install_secret_hash(secret: str) -> str:
    return hashlib.sha256(secret.encode("utf-8")).hexdigest()


def _xhh_install_owner(account_id: str, request: web.Request) -> str | None:
    """校验并登记 App 安装身份（随机 install_id + 随机 secret）。

    只有已通过工作台账号会话鉴权的请求才会走到这里；安装身份只决定使用哪份
    小黑盒浏览器档案，本身不是工作台登录凭据。没有携带/格式不对时返回 None，
    由调用方回退到按工作台会话隔离的旧版兼容档案，绝不共用账号级档案。
    """
    install_id = (request.headers.get(XHH_INSTALL_ID_HEADER) or "").strip()
    secret = (request.headers.get(XHH_INSTALL_KEY_HEADER) or "").strip()
    if not install_id or not secret:
        return None
    if not _XHH_INSTALL_ID_RE.fullmatch(install_id) or not _XHH_INSTALL_KEY_RE.fullmatch(secret):
        return None
    install_id = install_id.lower()
    secret = secret.lower()
    digest = _xhh_install_secret_hash(secret)
    now = time.time()
    evicted: list[str] = []
    try:
        with closing(_connect()) as conn:
            conn.execute("BEGIN IMMEDIATE")
            try:
                row = conn.execute(
                    "SELECT secret_hash, last_seen FROM xhh_installations"
                    " WHERE account_id=? AND install_id=?",
                    (account_id, install_id),
                ).fetchone()
                if row is None:
                    count = int(
                        conn.execute(
                            "SELECT COUNT(*) AS n FROM xhh_installations WHERE account_id=?",
                            (account_id,),
                        ).fetchone()["n"]
                    )
                    overflow = count - XHH_MAX_INSTALLS_PER_ACCOUNT + 1
                    if overflow > 0:
                        old_rows = conn.execute(
                            "SELECT install_id, last_seen FROM xhh_installations WHERE account_id=?"
                            " ORDER BY last_seen ASC LIMIT ?",
                            (account_id, overflow),
                        ).fetchall()
                        if any(now - float(r["last_seen"] or 0.0) < XHH_INSTALL_STALE_SECONDS for r in old_rows):
                            conn.rollback()
                            return None
                        evicted = [str(r["install_id"]) for r in old_rows]
                        for old_id in evicted:
                            conn.execute(
                                "DELETE FROM xhh_installations WHERE account_id=? AND install_id=?",
                                (account_id, old_id),
                            )
                    conn.execute(
                        "INSERT INTO xhh_installations"
                        " (account_id, install_id, secret_hash, created_at, last_seen)"
                        " VALUES(?,?,?,?,?)",
                        (account_id, install_id, digest, now, now),
                    )
                else:
                    if not hmac.compare_digest(str(row["secret_hash"] or ""), digest):
                        conn.rollback()
                        return None
                    if now - float(row["last_seen"] or 0.0) >= XHH_INSTALL_TOUCH_SECONDS:
                        conn.execute(
                            "UPDATE xhh_installations SET last_seen=?"
                            " WHERE account_id=? AND install_id=?",
                            (now, account_id, install_id),
                        )
                conn.commit()
            except Exception:
                conn.rollback()
                raise
    except Exception:  # noqa: BLE001 - 登记失败时退回会话隔离，不能落到账号共享档案
        LOGGER.warning("workbench: 登记小黑盒安装身份失败 account=%s", account_id, exc_info=True)
        return None
    for old_id in evicted:
        _forget_xhh_owner(install_owner_key(account_id, old_id))
    return install_owner_key(account_id, install_id)


def _session_account(token: str, request: web.Request | None = None) -> sqlite3.Row | None:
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
            # 滑动续期：只要会话仍在使用就顺延到 30 天后，实现「30 天无操作才过期」
            conn.execute(
                "UPDATE sessions SET last_seen=?, expires_at=? WHERE token=?",
                (now, now + SESSION_DAYS * 86400, token),
            )
            conn.commit()
            # 网页端 Cookie 的 Max-Age 也要跟着续，否则浏览器 30 天后仍会丢掉 Cookie。
            if request is not None:
                request["_wb_slide_session"] = True
    return row


def _session_create(account_id: str, verified_hash: str | None = None) -> str:
    """创建会话；传入 verified_hash 时在同一写事务里复核密码仍未被修改。

    初始管理员密码（password_is_initial=1）是一次性凭据：首次成功登录在事务内
    立即把它换成不可知的随机哈希并清标记，确保它不能再次用于登录。

    返回空字符串表示账号被删除、禁用或密码已变化，调用方应让用户重新登录。
    """
    token = uuid.uuid4().hex + uuid.uuid4().hex[:8]
    now = time.time()
    old_tokens: list[str] = []
    with closing(_connect()) as conn:
        conn.execute("BEGIN IMMEDIATE")
        try:
            row = conn.execute(
                "SELECT password_hash, disabled, password_is_initial FROM accounts WHERE id=?",
                (account_id,),
            ).fetchone()
            if (
                row is None
                or row["disabled"]
                or (
                    verified_hash is not None
                    and not hmac.compare_digest(str(row["password_hash"]), str(verified_hash))
                )
            ):
                conn.rollback()
                return ""
            if row["password_is_initial"]:
                # 初始密码仍是一次性凭据：立即换成不可知哈希；同时标记账号必须先设置新密码。
                conn.execute(
                    "UPDATE accounts SET password_hash=?, password_is_initial=0,"
                    " password_reset_required=1 WHERE id=?",
                    (_hash_password(secrets.token_urlsafe(32)), account_id),
                )
            # 单设备策略：同一账号只保留最新一个会话，旧设备/旧页面立刻失效
            old_tokens = [
                str(r["token"])
                for r in conn.execute("SELECT token FROM sessions WHERE account_id=?", (account_id,)).fetchall()
            ]
            conn.execute("DELETE FROM sessions WHERE account_id=?", (account_id,))
            conn.execute(
                "INSERT INTO sessions(token, account_id, created_at, last_seen, expires_at)"
                " VALUES(?,?,?,?,?)",
                (token, account_id, now, now, now + SESSION_DAYS * 86400),
            )
            conn.execute("UPDATE accounts SET last_login=? WHERE id=?", (now, account_id))
            conn.execute("DELETE FROM sessions WHERE expires_at < ?", (now,))
            conn.commit()
        except Exception:
            conn.rollback()
            raise
    # 只删旧版“按会话回退”的档案；按安装身份保存的小黑盒登录态不受会话顶号影响
    for old_token in old_tokens:
        _forget_xhh_owner(session_owner_key(account_id, old_token))
    return token


def _session_destroy(token: str) -> None:
    token = (token or "").strip()
    if not token:
        return
    account_id = ""
    with closing(_connect()) as conn:
        row = conn.execute("SELECT account_id FROM sessions WHERE token=?", (token,)).fetchone()
        if row is not None:
            account_id = str(row["account_id"] or "")
        conn.execute("DELETE FROM sessions WHERE token=?", (token,))
        conn.commit()
    if account_id:
        _forget_xhh_owner(session_owner_key(account_id, token))


def _find_account(username: str) -> sqlite3.Row | None:
    with closing(_connect()) as conn:
        return conn.execute(
            "SELECT * FROM accounts WHERE username=? COLLATE NOCASE", ((username or "").strip(),)
        ).fetchone()


def _login_account(username: str, password: str) -> sqlite3.Row | None:
    row = _find_account(username)
    if row is None:
        # 用户名不存在也做一次同轮数 PBKDF2，避免用响应时间枚举有效用户名
        _verify_password(password or "", _DUMMY_PASSWORD_HASH)
        return None
    if not _verify_password(password or "", row["password_hash"]):
        return None
    if row["disabled"]:
        return None
    return row


def _initial_password_path() -> str:
    return os.path.join(_DATA_DIR, "admin-initial-password.txt")


def _harden_private_file(path: str) -> None:
    """把初始密码文件收紧为仅当前用户可读（Windows 额外用 icacls 去继承 ACL）。"""
    try:
        os.chmod(path, 0o600)
    except OSError:
        pass
    if os.name != "nt":
        return
    try:
        user = (os.environ.get("USERNAME") or getpass.getuser() or "").strip()
        if not user:
            return
        domain = (os.environ.get("USERDOMAIN") or "").strip()
        principal = f"{domain}\\{user}" if domain and "\\" not in user else user
        subprocess.run(
            ["icacls", path, "/inheritance:r", "/grant:r", f"{principal}:F"],
            check=False,
            timeout=5,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
        )
    except (OSError, subprocess.SubprocessError):
        LOGGER.debug("workbench: 收紧初始密码文件 ACL 失败", exc_info=True)


def _write_initial_password(password: str) -> None:
    """把随机生成的初始管理员密码写入仅本机当前用户可读的文件（创建时即 0600）。"""
    path = _initial_password_path()
    tmp = path + "." + secrets.token_hex(4) + ".tmp"
    try:
        os.makedirs(_DATA_DIR, exist_ok=True)
        fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
        with os.fdopen(fd, "w", encoding="utf-8") as handle:
            handle.write(password + "\n")
        _harden_private_file(tmp)
        os.replace(tmp, path)
    except OSError:
        try:
            if os.path.exists(tmp):
                os.remove(tmp)
        except OSError:
            pass
        LOGGER.warning("workbench: 写入初始管理员密码文件失败", exc_info=True)
    LOGGER.warning("workbench: 已生成一次性管理员初始密码，请查看 %s", path)


def _retire_initial_password_file() -> None:
    """首次登录、改密、停用或删除账户后立刻擦除明文初始密码文件。"""
    path = _initial_password_path()
    try:
        with open(path, "wb") as handle:
            handle.write(os.urandom(64))
        os.remove(path)
    except FileNotFoundError:
        pass
    except OSError:
        # 至少覆盖内容，避免旧明文继续留在磁盘上
        try:
            with open(path, "wb") as handle:
                handle.write(b"\n")
        except OSError:
            pass
        LOGGER.warning("workbench: 清理初始管理员密码文件失败", exc_info=True)


def _seed_admin_account(conn: sqlite3.Connection) -> None:
    count = conn.execute("SELECT COUNT(*) AS n FROM accounts").fetchone()["n"]
    if count:
        return
    # 初始管理员密码必须是随机值，绝不能复用 config.json 里的访问口令（旧口令轮换后仍可登录）
    initial = secrets.token_urlsafe(12)
    conn.execute(
        "INSERT INTO accounts(id, username, password_hash, role, templates, created_at, disabled,"
        " password_source, password_is_initial) VALUES(?,?,?,?,NULL,?,0,'generated',1)",
        (uuid.uuid4().hex[:12], "admin", _hash_password(initial), "admin", time.time()),
    )
    _write_initial_password(initial)
    LOGGER.info("workbench: 已创建默认管理员账户 admin（一次性随机初始密码，非访问口令）")


def _mark_existing_initial_password(conn: sqlite3.Connection) -> None:
    """旧库如果还留着与 admin 哈希匹配的明文初始密码文件，把它标成一次性凭据。"""
    path = _initial_password_path()
    try:
        with open(path, encoding="utf-8") as handle:
            password = handle.read().strip()
    except OSError:
        return
    if not password:
        return
    rows = conn.execute(
        "SELECT id, password_hash FROM accounts"
        " WHERE lower(username)='admin' AND password_source='generated'"
    ).fetchall()
    for row in rows:
        if _verify_password(password, row["password_hash"]):
            conn.execute("UPDATE accounts SET password_is_initial=1 WHERE id=?", (row["id"],))


def _rotate_legacy_admin_password(conn: sqlite3.Connection) -> None:
    """旧版本把 config.json 的 token 哈希成 admin 密码：升级后一次性强制重置。

    即使运营者已经轮换/删除了旧 token，旧密码哈希仍可能有效，所以这里对所有标记为
    legacy 的 admin 账户重新生成随机密码、注销其会话并撤销已关联的旧设备。
    """
    rows = conn.execute(
        "SELECT id, username FROM accounts WHERE lower(username)='admin' AND password_source='legacy'"
    ).fetchall()
    if not rows:
        return
    initial = secrets.token_urlsafe(12)
    for row in rows:
        conn.execute(
            "UPDATE accounts SET password_hash=?, password_source='generated',"
            " password_is_initial=1, password_reset_required=0 WHERE id=?",
            (_hash_password(initial), row["id"]),
        )
        conn.execute("DELETE FROM sessions WHERE account_id=?", (row["id"],))
        # 旧凭据持有者可能也登录过小黑盒：一并清掉该账号的安装记录和浏览器档案
        conn.execute("DELETE FROM xhh_installations WHERE account_id=?", (row["id"],))
        try:
            profile = os.path.join(
                _DATA_DIR, "xhh-profiles", XhhService.profile_id(f"acct:{row['id']}")
            )
            shutil.rmtree(profile, ignore_errors=True)
            local_profile = os.path.join(
                _DATA_DIR, "xhh-profiles", XhhService.profile_id(local_owner_key(row["id"]))
            )
            shutil.rmtree(local_profile, ignore_errors=True)
        except Exception:  # noqa: BLE001
            pass
    _write_initial_password(initial)
    LOGGER.warning(
        "workbench: 检测到旧版由访问口令派生的管理员密码，已强制重置（%s 个账户）",
        len(rows),
    )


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
            CREATE TABLE IF NOT EXISTS prompts (
                id TEXT PRIMARY KEY,
                text TEXT NOT NULL,
                label TEXT,
                created_at REAL NOT NULL,
                category TEXT NOT NULL DEFAULT '',
                parent_id TEXT,
                disabled INTEGER NOT NULL DEFAULT 0,
                dedupe_key TEXT,
                dedupe_scope TEXT NOT NULL DEFAULT '',
                themes TEXT NOT NULL DEFAULT '[]',
                themed_at REAL NOT NULL DEFAULT 0,
                category_locked INTEGER NOT NULL DEFAULT 0
            );
            CREATE TABLE IF NOT EXISTS prompt_packs (
                id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                description TEXT NOT NULL DEFAULT '',
                template TEXT,
                owner TEXT,
                shared INTEGER NOT NULL DEFAULT 0,
                disabled INTEGER NOT NULL DEFAULT 0,
                slots_json TEXT NOT NULL,
                created_at REAL NOT NULL,
                updated_at REAL NOT NULL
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
                disabled INTEGER NOT NULL DEFAULT 0,
                password_source TEXT NOT NULL DEFAULT 'generated',
                password_reset_required INTEGER NOT NULL DEFAULT 0
            );
            CREATE TABLE IF NOT EXISTS sessions (
                token TEXT PRIMARY KEY,
                account_id TEXT NOT NULL,
                created_at REAL NOT NULL,
                last_seen REAL NOT NULL,
                expires_at REAL NOT NULL
            );
            CREATE TABLE IF NOT EXISTS xhh_installations (
                account_id TEXT NOT NULL,
                install_id TEXT NOT NULL,
                secret_hash TEXT NOT NULL,
                created_at REAL NOT NULL,
                last_seen REAL NOT NULL,
                PRIMARY KEY (account_id, install_id)
            );
            CREATE TABLE IF NOT EXISTS meta (
                key TEXT PRIMARY KEY,
                value TEXT NOT NULL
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
        if "kind" not in prompt_columns:
            # 提示词库分正向 / 反向；老数据没有这个概念，一律按正向
            conn.execute("ALTER TABLE prompts ADD COLUMN kind TEXT NOT NULL DEFAULT 'positive'")
        if "shared" not in prompt_columns:
            # 共享 = 所有账号、所有工作流都能取用（统一管理）；默认共享，老提示词升级后所有人可见
            conn.execute("ALTER TABLE prompts ADD COLUMN shared INTEGER NOT NULL DEFAULT 1")
        if "updated_at" not in prompt_columns:
            conn.execute("ALTER TABLE prompts ADD COLUMN updated_at REAL")
            conn.execute("UPDATE prompts SET updated_at=created_at WHERE updated_at IS NULL")
        if "category" not in prompt_columns:
            conn.execute("ALTER TABLE prompts ADD COLUMN category TEXT NOT NULL DEFAULT ''")
        if "parent_id" not in prompt_columns:
            conn.execute("ALTER TABLE prompts ADD COLUMN parent_id TEXT")
        if "disabled" not in prompt_columns:
            conn.execute("ALTER TABLE prompts ADD COLUMN disabled INTEGER NOT NULL DEFAULT 0")
        if "dedupe_key" not in prompt_columns:
            conn.execute("ALTER TABLE prompts ADD COLUMN dedupe_key TEXT")
        if "dedupe_scope" not in prompt_columns:
            conn.execute("ALTER TABLE prompts ADD COLUMN dedupe_scope TEXT NOT NULL DEFAULT ''")
        if "themes" not in prompt_columns:
            conn.execute("ALTER TABLE prompts ADD COLUMN themes TEXT NOT NULL DEFAULT '[]'")
        if "themed_at" not in prompt_columns:
            conn.execute("ALTER TABLE prompts ADD COLUMN themed_at REAL NOT NULL DEFAULT 0")
        if "category_locked" not in prompt_columns:
            conn.execute("ALTER TABLE prompts ADD COLUMN category_locked INTEGER NOT NULL DEFAULT 0")
        run_columns = [row[1] for row in conn.execute("PRAGMA table_info(runs)")]
        if "owner" not in run_columns:
            conn.execute("ALTER TABLE runs ADD COLUMN owner TEXT")
        if "addr" not in run_columns:
            conn.execute("ALTER TABLE runs ADD COLUMN addr TEXT")
        fav_columns = [row[1] for row in conn.execute("PRAGMA table_info(favorites)")]
        if "owner" not in fav_columns:
            conn.execute("ALTER TABLE favorites ADD COLUMN owner TEXT")
        account_columns = [row[1] for row in conn.execute("PRAGMA table_info(accounts)")]
        if "password_source" not in account_columns:
            # 迁移前已有的 admin 是由旧代码用 config token 哈希出来的，升级后必须强制重置。
            conn.execute(
                "ALTER TABLE accounts ADD COLUMN password_source TEXT NOT NULL DEFAULT 'legacy'"
            )
        if "password_is_initial" not in account_columns:
            conn.execute(
                "ALTER TABLE accounts ADD COLUMN password_is_initial INTEGER NOT NULL DEFAULT 0"
            )
        if "password_reset_required" not in account_columns:
            conn.execute(
                "ALTER TABLE accounts ADD COLUMN password_reset_required INTEGER NOT NULL DEFAULT 0"
            )
        # 常用查询的索引（幂等）。owner 列来自上面的升级迁移，所以统一放在迁移之后建。
        conn.executescript(
            """
            CREATE INDEX IF NOT EXISTS idx_sessions_account ON sessions(account_id);
            CREATE INDEX IF NOT EXISTS idx_sessions_expires ON sessions(expires_at);
            CREATE INDEX IF NOT EXISTS idx_runs_owner ON runs(owner);
            CREATE INDEX IF NOT EXISTS idx_prompts_owner ON prompts(owner);
            CREATE INDEX IF NOT EXISTS idx_prompts_parent ON prompts(parent_id);
            CREATE INDEX IF NOT EXISTS idx_favorites_owner ON favorites(owner);
            CREATE INDEX IF NOT EXISTS idx_xhh_installations_account ON xhh_installations(account_id, last_seen);
            CREATE INDEX IF NOT EXISTS idx_prompt_packs_owner ON prompt_packs(owner);
            CREATE INDEX IF NOT EXISTS idx_prompts_themed ON prompts(themed_at);
            """
        )
        # 启动时清掉过期会话：平时只在登录 / 使用会话时顺手清，长期不重启会攒一堆
        expired = conn.execute("DELETE FROM sessions WHERE expires_at < ?", (time.time(),)).rowcount
        if expired:
            LOGGER.info("workbench: 启动清理了 %s 个过期会话", expired)
        _seed_admin_account(conn)
        _rotate_legacy_admin_password(conn)
        _mark_existing_initial_password(conn)
        _migrate_legacy_inputs(conn)
        conn.commit()
        # WAL 是库级设置，写一次就持久生效；必须在事务外执行，否则 SQLite 会拒绝
        conn.execute("PRAGMA journal_mode=WAL")
        conn.commit()


def _load_run_items(raw: Any) -> list[dict]:
    """安全读取 runs.items_json：坏数据/非数组/非对象条目一律忽略，避免单条脏记录拖垮任务列表。"""
    try:
        items = json.loads(raw or "[]")
    except (TypeError, ValueError):
        return []
    if not isinstance(items, list):
        return []
    return [item for item in items if isinstance(item, dict)]


def _recover_interrupted_runs() -> None:
    """启动时收尾上次进程遗留的 queued/running：进程重启后内存协程已消失，不能让它们永久活跃。"""
    now = time.time()
    recovered = 0
    with closing(_connect()) as conn:
        rows = conn.execute(
            "SELECT id, items_json FROM runs WHERE status IN ('queued','running')"
        ).fetchall()
        for row in rows:
            items = _load_run_items(row["items_json"])
            for item in items:
                if item.get("status") in ("queued", "running"):
                    item["status"] = "error"
                    item["error"] = item.get("error") or "服务重启，任务已中断，请重新提交"
            statuses = [str(item.get("status") or "") for item in items]
            if statuses and all(status == "done" for status in statuses):
                run_status = "done"
            elif any(status == "done" for status in statuses):
                run_status = "partial"
            elif statuses and all(status == "cancelled" for status in statuses):
                run_status = "cancelled"
            else:
                run_status = "error"
            conn.execute(
                "UPDATE runs SET status=?, items_json=?, finished_at=? WHERE id=?",
                (run_status, json.dumps(items, ensure_ascii=False), now, row["id"]),
            )
            recovered += 1
        if recovered:
            conn.commit()
    if recovered:
        LOGGER.warning("workbench: 启动收尾 %s 个被重启中断的任务", recovered)


def _prune_stale_xhh_profiles() -> None:
    """启动时清掉已删除/停用账号和已撤销设备遗留的小黑盒浏览器档案。"""
    root = os.path.join(_DATA_DIR, "xhh-profiles")
    if not os.path.isdir(root):
        return
    try:
        with closing(_connect()) as conn:
            accounts = {
                row["id"] for row in conn.execute("SELECT id FROM accounts WHERE disabled=0")
            }
            sessions = conn.execute(
                "SELECT s.account_id AS account_id, s.token AS token"
                " FROM sessions s JOIN accounts a ON a.id=s.account_id"
                " WHERE a.disabled=0 AND s.expires_at > ?",
                (time.time(),),
            ).fetchall()
            # 清掉不存在/已停用账号的安装记录，并按最近使用保留每个账号最多 N 份安装档案
            conn.execute(
                "DELETE FROM xhh_installations WHERE account_id NOT IN"
                " (SELECT id FROM accounts WHERE disabled=0)"
            )
            for account_id in accounts:
                ids = conn.execute(
                    "SELECT install_id FROM xhh_installations WHERE account_id=?"
                    " ORDER BY last_seen ASC",
                    (account_id,),
                ).fetchall()
                if len(ids) > XHH_MAX_INSTALLS_PER_ACCOUNT:
                    for row in ids[: len(ids) - XHH_MAX_INSTALLS_PER_ACCOUNT]:
                        conn.execute(
                            "DELETE FROM xhh_installations WHERE account_id=? AND install_id=?",
                            (account_id, row["install_id"]),
                        )
            conn.commit()
            installs = conn.execute(
                "SELECT i.account_id AS account_id, i.install_id AS install_id"
                " FROM xhh_installations i JOIN accounts a ON a.id=i.account_id"
                " WHERE a.disabled=0"
            ).fetchall()
        # 保留：启用账号的本机管理员档案（按账号隔离）、当前会话回退档案、安装身份档案；
        # 旧版共享的 local 与账号共享 acct:<id> 档案不再保留，启动清理时删除。
        allowed = {XhhService.profile_id(local_owner_key(account_id)) for account_id in accounts}
        allowed.update(XhhService.profile_id(session_owner_key(row["account_id"], row["token"])) for row in sessions)
        allowed.update(XhhService.profile_id(install_owner_key(row["account_id"], row["install_id"])) for row in installs)
        for name in os.listdir(root):
            full = os.path.join(root, name)
            if os.path.isdir(full) and name not in allowed:
                shutil.rmtree(full, ignore_errors=True)
    except Exception:  # noqa: BLE001 - 清理失败不影响启动，访问仍由鉴权拦住
        LOGGER.debug("workbench: prune xhh profiles failed", exc_info=True)


def _meta_get(conn: sqlite3.Connection, key: str) -> str | None:
    row = conn.execute("SELECT value FROM meta WHERE key=?", (key,)).fetchone()
    return str(row["value"]) if row is not None else None


def _meta_set(conn: sqlite3.Connection, key: str, value: str) -> None:
    conn.execute(
        "INSERT INTO meta(key, value) VALUES(?,?)"
        " ON CONFLICT(key) DO UPDATE SET value=excluded.value",
        (key, value),
    )


def _migrate_legacy_inputs(conn: sqlite3.Connection) -> None:
    """把升级前已存在、但没有归属记录的 input 文件明确标成 legacy 共享资产。

    之后新上传/查询如果找不到归属记录就一律拒绝（fail closed），不再把任意缺失记录当共享。
    """
    if _meta_get(conn, "legacy_inputs_v1") is not None:
        return
    try:
        base = folder_paths.get_input_directory()
    except Exception:  # noqa: BLE001
        base = ""
    extensions = {".png", ".jpg", ".jpeg", ".webp", ".gif", ".bmp"}
    if base and os.path.isdir(base):
        for dirpath, _dirs, names in os.walk(base):
            for name in names:
                if os.path.splitext(name)[1].lower() not in extensions:
                    continue
                full = os.path.join(dirpath, name)
                rel = os.path.relpath(full, base).replace("\\", "/")
                parts = rel.split("/")
                if any(part.rstrip(" .") in ("", ".", "..") or part != part.rstrip(" .") for part in parts):
                    continue
                subfolder = "/".join(parts[:-1])
                key = f"input/{subfolder}/{parts[-1]}"
                conn.execute(
                    "INSERT OR IGNORE INTO input_owners(key, owner, created_at) VALUES(?,?,?)",
                    (key, "legacy", time.time()),
                )
    _meta_set(conn, "legacy_inputs_v1", "1")


_SERVER_ID_CACHE: dict[str, str | None] = {"value": None}


def _server_id() -> str:
    """稳定但不敏感的服务器标识：供客户端确认不同线路指向同一台服务。"""
    cached = _SERVER_ID_CACHE["value"]
    if cached:
        return cached
    with closing(_connect()) as conn:
        value = _meta_get(conn, "server_id")
        if not value:
            conn.execute("BEGIN IMMEDIATE")
            value = _meta_get(conn, "server_id")
            if not value:
                value = uuid.uuid4().hex[:24]
                _meta_set(conn, "server_id", value)
            conn.commit()
    _SERVER_ID_CACHE["value"] = value
    return value


_init_db()
_recover_interrupted_runs()
_prune_stale_xhh_profiles()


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

    text_param_nodes = {
        str(spec.get("node")) for spec in params
        if isinstance(spec, dict) and spec.get("type") == "text"
    }

    def resolve_text_nodes(start_id: str) -> set[str]:
        """沿正向/反向条件链路向上追溯，兼容任意条件处理节点（不硬编码节点类名）。"""
        found: set[str] = set()
        stack = [start_id]
        seen: set[str] = set()
        while stack:
            node_id = stack.pop()
            if not node_id or node_id in seen:
                continue
            seen.add(node_id)
            node = prompt.get(node_id)
            if not isinstance(node, dict):
                continue
            class_type = str(node.get("class_type") or "")
            lowered = class_type.lower()
            if node_id in text_param_nodes or "textencode" in lowered or "text_encode" in lowered:
                found.add(node_id)
                continue
            inputs = node.get("inputs") or {}
            if not isinstance(inputs, dict):
                continue
            keys = [
                key for key in inputs
                if any(word in str(key).lower() for word in ("condition", "positive", "negative", "prompt", "text", "cond"))
            ]
            if not keys:
                keys = list(inputs.keys())
            for key in keys:
                value = inputs.get(key)
                if isinstance(value, list) and len(value) == 2 and isinstance(value[0], str):
                    stack.append(value[0])
        return found

    positive_nodes: set[str] = set()
    negative_nodes: set[str] = set()
    for node_id in positive_ids:
        positive_nodes |= resolve_text_nodes(node_id)
    for node_id in negative_ids:
        negative_nodes |= resolve_text_nodes(node_id)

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
                if not isinstance(manifest, dict) or not isinstance(prompt, dict):
                    continue
                params = manifest.get("params") or []
                if not isinstance(params, list):
                    continue
                params = [spec for spec in params if isinstance(spec, dict)]
                before = [spec.get("label") for spec in params]
                _normalize_param_labels(prompt, params)
                after = [spec.get("label") for spec in params]
                if before != after:
                    conn.execute(
                        "UPDATE templates SET manifest_json=? WHERE id=?",
                        (json.dumps(manifest, ensure_ascii=False), row["id"]),
                    )
                    LOGGER.info("workbench: relabeled text params for template %s", row["id"])
            except (TypeError, ValueError, AttributeError):
                LOGGER.warning("workbench: skip relabeling malformed template %s", row["id"])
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
        conn.execute("BEGIN IMMEDIATE")
        try:
            tid = template_id
            if not tid and source:
                existing = conn.execute("SELECT id FROM templates WHERE source=?", (source,)).fetchone()
                if existing is None:
                    # 只兼容早期没有 source 的模板：按模板名兜底，绝不覆盖其他来源的工作流
                    existing = conn.execute(
                        "SELECT id FROM templates WHERE name=? AND (source IS NULL OR source='')",
                        (name,),
                    ).fetchone()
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
        except Exception:
            conn.rollback()
            raise
    return tid, created


_IMAGE_FILE_RE = re.compile(r"\.(?:png|jpe?g|webp|bmp|gif|tiff?|avif)$", re.IGNORECASE)
_IMAGE_NAME_TOKEN_RE = re.compile(r"^(?:image|images|img|photo|picture)\d*$")
_IMAGE_NAME_SUFFIXES = {"input", "name", "file", "filename", "path", "url", "src", "data"}


def _is_image_filename(value: Any) -> bool:
    if not isinstance(value, str):
        return False
    text = value.strip().split("?", 1)[0].split("#", 1)[0]
    return bool(_IMAGE_FILE_RE.search(text))


def _name_suggests_image(*values: Any) -> bool:
    """参数名/标签像不像参考图（支持 image1、image_1、ref_image、参考图 等常见命名）。"""
    for value in values:
        text = str(value or "").strip().lower()
        if not text:
            continue
        if re.search(r"(?:参考图|输入图|原始图|参考图片|输入图片|原始图片)$", text) or text in {"图片", "图像"}:
            return True
        compact = re.sub(r"[^a-z0-9]+", "_", text).strip("_")
        parts = [part for part in compact.split("_") if part]
        if not parts:
            continue
        last = parts[-1]
        if _IMAGE_NAME_TOKEN_RE.fullmatch(last):
            return True
        if last.isdigit() and len(parts) >= 2 and _IMAGE_NAME_TOKEN_RE.fullmatch(parts[-2]):
            return True
        if last in _IMAGE_NAME_SUFFIXES and any(_IMAGE_NAME_TOKEN_RE.fullmatch(part) for part in parts[:-1]):
            return True
    return False


def _looks_like_image_param(spec: dict) -> bool:
    """判断参数是否应作为参考图处理：图片下拉选项、或命名明确是图片输入。"""
    kind = spec.get("type")
    if kind == "image":
        return True
    if kind not in ("select", "text"):
        return False
    options = spec.get("options")
    values = (
        [item for item in options if isinstance(item, str) and item.strip()]
        if isinstance(options, list)
        else []
    )
    if values:
        return all(_is_image_filename(item) for item in values)
    return _name_suggests_image(spec.get("input"), spec.get("key"), spec.get("label"))


def _manifest_capabilities(manifest: Any) -> tuple[bool, bool]:
    params = manifest.get("params") if isinstance(manifest, dict) else None
    has_image = False
    has_text = False
    for spec in params if isinstance(params, list) else []:
        if not isinstance(spec, dict):
            continue
        kind = spec.get("type")
        if kind == "text":
            has_text = True
        if kind == "image" or (kind == "select" and _looks_like_image_param(spec)):
            has_image = True
    return has_image, has_text


def _list_templates() -> list[dict]:
    with closing(_connect()) as conn:
        rows = conn.execute(
            "SELECT id, name, manifest_json, created_at, updated_at, source, sync_hash FROM templates ORDER BY updated_at DESC"
        ).fetchall()
    out = []
    for row in rows:
        try:
            manifest = json.loads(row["manifest_json"])
            count = len(manifest.get("params") or []) if isinstance(manifest, dict) else 0
            has_image, has_text = _manifest_capabilities(manifest)
        except (ValueError, TypeError):
            count = 0
            has_image = False
            has_text = False
        out.append({
            "id": row["id"],
            "name": row["name"],
            "param_count": count,
            "has_image": has_image,
            "has_text": has_text,
            "created_at": row["created_at"],
            "updated_at": row["updated_at"],
            "source": row["source"],
            "sync_hash": row["sync_hash"] or "",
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
        conn.execute("BEGIN IMMEDIATE")
        try:
            cur = conn.execute("DELETE FROM templates WHERE id=?", (tid,))
            if cur.rowcount > 0:
                rows = conn.execute(
                    "SELECT id, templates FROM accounts WHERE templates IS NOT NULL"
                ).fetchall()
                for row in rows:
                    try:
                        allowed = json.loads(row["templates"])
                    except (TypeError, ValueError):
                        continue
                    if isinstance(allowed, list) and tid in allowed:
                        cleaned = [item for item in allowed if item != tid]
                        conn.execute(
                            "UPDATE accounts SET templates=? WHERE id=?",
                            (json.dumps(cleaned, ensure_ascii=False), row["id"]),
                        )
            conn.commit()
            return cur.rowcount > 0
        except Exception:
            conn.rollback()
            raise


def _create_run(
    template_id: str,
    template_name: str,
    params: dict,
    batch: int,
    owner: str = "",
    addr: str = "",
) -> str:
    rid = uuid.uuid4().hex[:12]
    items = [
        {"index": i, "status": "queued", "prompt_id": None, "images": [], "error": None}
        for i in range(batch)
    ]
    owner_value = owner or ""
    with closing(_connect()) as conn:
        conn.execute("BEGIN IMMEDIATE")
        try:
            if owner_value:
                active = int(
                    conn.execute(
                        "SELECT COUNT(*) AS n FROM runs WHERE owner=? AND status IN ('queued','running')",
                        (owner_value,),
                    ).fetchone()["n"]
                )
            else:
                active = int(
                    conn.execute(
                        "SELECT COUNT(*) AS n FROM runs WHERE owner IS NULL AND status IN ('queued','running')"
                    ).fetchone()["n"]
                )
            if active >= MAX_ACTIVE_RUNS_PER_OWNER:
                conn.rollback()
                raise RunLimitError("同时排队或进行中的生成任务过多，请等待现有任务完成后再试")
            conn.execute(
                "INSERT INTO runs(id, template_id, template_name, params_json, status, items_json, created_at,"
                " owner, addr) VALUES(?,?,?,?,?,?,?,?,?)",
                (rid, template_id, template_name, json.dumps(params, ensure_ascii=False), "queued",
                 json.dumps(items, ensure_ascii=False), time.time(), owner or None, addr or None),
            )
            conn.commit()
        except RunLimitError:
            raise
        except Exception:
            conn.rollback()
            raise
    return rid


def _update_run(rid: str, status: str, items: list, finished: bool = False) -> None:
    for item in items:
        if not isinstance(item, dict):
            continue
        images = item.get("images")
        if isinstance(images, list) and _DELETED_IMAGE_KEYS:
            item["images"] = [
                image for image in images
                if not isinstance(image, dict) or _fav_key(image) not in _DELETED_IMAGE_KEYS
            ]
    with closing(_connect()) as conn:
        conn.execute(
            "UPDATE runs SET status=?, items_json=?, finished_at=? WHERE id=?",
            (status, json.dumps(items, ensure_ascii=False), time.time() if finished else None, rid),
        )
        conn.commit()
    # 新图只在单条跑完时才出现，没必要每秒重建「图片→模板」索引
    if finished or any(item.get("images") for item in items if isinstance(item, dict)):
        with closing(_connect()) as conn:
            owner_row = conn.execute("SELECT owner FROM runs WHERE id=?", (rid,)).fetchone()
        owner_value = str(owner_row["owner"] or "") if owner_row is not None else ""
        _sync_run_image_index(rid, owner_value, items)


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


def _progress_node_weight(node: Any, prompt: dict) -> float:
    """给工作流节点估一个进度权重：采样节点按 steps 计，其余节点按 1 计。"""
    if not isinstance(node, dict):
        return 1.0
    inputs = node.get("inputs")
    if isinstance(inputs, dict):
        steps = inputs.get("steps")
        # steps 可能是数值，也可能是连到一个 Int 常量节点的 [node_id, slot] 引用
        if isinstance(steps, (list, tuple)) and len(steps) >= 1:
            ref = prompt.get(str(steps[0]))
            if isinstance(ref, dict) and isinstance(ref.get("inputs"), dict):
                steps = ref["inputs"].get("value", ref["inputs"].get("int"))
        if isinstance(steps, (int, float)) and not isinstance(steps, bool):
            try:
                value = float(steps)
            except (TypeError, ValueError):
                value = 0.0
            if value > 1.0:
                return min(value, 500.0)
    class_type = str(node.get("class_type") or "").lower()
    if "sampler" in class_type:
        return 8.0
    return 1.0


def _progress_state_locked(prompt_id: str) -> dict[str, Any]:
    now = time.time()
    state = _RUN_PROGRESS.get(prompt_id)
    if state is None:
        state = {"plan": None, "nodes": {}, "current_node": "", "done": False, "updated_at": now}
        _RUN_PROGRESS[prompt_id] = state
        if len(_RUN_PROGRESS) > 512:
            cutoff = now - 3600
            for key in [k for k, item in _RUN_PROGRESS.items() if item.get("updated_at", 0) < cutoff]:
                _RUN_PROGRESS.pop(key, None)
    state["updated_at"] = now
    return state


def _progress_mark_node_locked(
    state: dict[str, Any], node_id: str, status: str, fraction: float | None = None
) -> None:
    node_id = str(node_id or "")
    if not node_id:
        return
    node = state["nodes"].setdefault(node_id, {"status": "pending", "fraction": 0.0})
    if status == "finished":
        node["status"] = "finished"
        node["fraction"] = 1.0
        return
    if node.get("status") == "finished":
        return
    node["status"] = status
    if fraction is not None:
        try:
            value = float(fraction)
        except (TypeError, ValueError):
            value = 0.0
        node["fraction"] = max(0.0, min(1.0, value))


def _progress_fraction_locked(state: dict[str, Any]) -> float | None:
    if state.get("done"):
        return 1.0
    nodes = state.get("nodes") or {}
    if not nodes:
        return None
    plan = state.get("plan")
    if not isinstance(plan, dict) or not plan:
        # 未注册工作流计划（例如旧数据/测试直接造的 prompt_id）：按已知节点等权估算。
        weights = {node_id: 1.0 for node_id in nodes}
    else:
        weights = {str(node_id): float(weight) for node_id, weight in plan.items()}
    total = sum(weights.values()) or 1.0
    finished = 0.0
    running = 0.0
    for node_id, weight in weights.items():
        node = nodes.get(node_id)
        if not isinstance(node, dict):
            continue
        if node.get("status") == "finished":
            finished += weight
        elif node.get("status") == "running":
            try:
                fraction = float(node.get("fraction", 0.0))
            except (TypeError, ValueError):
                fraction = 0.0
            running += weight * max(0.0, min(1.0, fraction))
    return max(0.0, min(1.0, (finished + running) / total))


def _progress_register(prompt_id: str, prompt: dict) -> None:
    """生成开始时把工作流节点权重登记到对应 prompt_id，后续按阶段累计进度。"""
    if not prompt_id or not isinstance(prompt, dict):
        return
    plan = {
        str(node_id): _progress_node_weight(node, prompt)
        for node_id, node in prompt.items()
        if isinstance(node, dict)
    }
    if not plan:
        return
    with _RUN_PROGRESS_LOCK:
        state = _progress_state_locked(prompt_id)
        state["plan"] = plan
        for node_id in plan:
            state["nodes"].setdefault(node_id, {"status": "pending", "fraction": 1.0 if state.get("done") else 0.0})


def _progress_store(prompt_id: str, value: float, max_value: float) -> None:
    """兼容旧 ComfyUI 的 progress 事件：更新当前/指定节点的完成比例。"""
    if not prompt_id or max_value <= 0:
        return
    fraction = max(0.0, min(1.0, float(value) / float(max_value)))
    with _RUN_PROGRESS_LOCK:
        state = _progress_state_locked(prompt_id)
        node_id = str(state.get("current_node") or "__current__")
        _progress_mark_node_locked(state, node_id, "running", fraction)


def _progress_mark_done(prompt_id: str) -> None:
    if not prompt_id:
        return
    with _RUN_PROGRESS_LOCK:
        state = _progress_state_locked(prompt_id)
        state["done"] = True
        for node in state["nodes"].values():
            if isinstance(node, dict):
                node["status"] = "finished"
                node["fraction"] = 1.0


def _progress_get(prompt_id: str) -> dict | None:
    if not prompt_id:
        return None
    with _RUN_PROGRESS_LOCK:
        state = _RUN_PROGRESS.get(prompt_id)
        if state is None:
            return None
        fraction = _progress_fraction_locked(state)
        if fraction is None:
            return None
        return {"fraction": fraction, "percent": int(round(fraction * 100.0))}


def _progress_forget(prompt_id: str) -> None:
    if not prompt_id:
        return
    with _RUN_PROGRESS_LOCK:
        _RUN_PROGRESS.pop(prompt_id, None)


def _run_progress(status: str, items: list[dict]) -> int | None:
    """任务整体进度（0~100）；尚无有效进度返回 None。"""
    if status == "done":
        return 100
    if status not in ("queued", "running"):
        return None
    total = len(items)
    if total <= 0:
        return None
    done = sum(1 for item in items if item.get("status") == "done")
    current = None
    for item in items:
        if item.get("status") != "running":
            continue
        prompt_id = str(item.get("prompt_id") or "")
        rec = _progress_get(prompt_id)
        if rec is not None:
            current = rec
            break
    if current is not None:
        fraction = max(0.0, min(1.0, float(current.get("fraction", 0.0))))
        if fraction > 0.0:
            return max(0, min(100, int(round((done + fraction) * 100.0 / total))))
    if done > 0:
        return max(0, min(100, int(round(done * 100.0 / total))))
    return None


def _handle_run_progress_message(raw: str) -> None:
    try:
        message = json.loads(raw)
    except (TypeError, ValueError):
        return
    if not isinstance(message, dict):
        return
    event = str(message.get("type") or "")
    data = message.get("data")
    if not isinstance(data, dict):
        return
    if event == "progress_state":
        prompt_id = str(data.get("prompt_id") or "")
        nodes = data.get("nodes")
        if not prompt_id or not isinstance(nodes, dict):
            return
        with _RUN_PROGRESS_LOCK:
            state = _progress_state_locked(prompt_id)
            seen_nodes: set[str] = set()
            for raw_node_id, node in nodes.items():
                if not isinstance(node, dict):
                    continue
                node_id = str(node.get("node_id") or raw_node_id)
                node_state = str(node.get("state") or "").lower()
                if node_state == "finished":
                    seen_nodes.add(node_id)
                    _progress_mark_node_locked(state, node_id, "finished")
                    continue
                if node_state == "pending":
                    seen_nodes.add(node_id)
                    pending_node = state["nodes"].setdefault(
                        node_id, {"status": "pending", "fraction": 0.0}
                    )
                    pending_node["status"] = "pending"
                    pending_node["fraction"] = 0.0
                    continue
                if node_state != "running":
                    continue
                seen_nodes.add(node_id)
                try:
                    value = float(node.get("value") or 0)
                    max_value = float(node.get("max") or 0)
                except (TypeError, ValueError):
                    continue
                fraction = max(0.0, min(1.0, value / max_value)) if max_value > 0 else 0.0
                _progress_mark_node_locked(state, node_id, "running", fraction)
                state["current_node"] = node_id
            # ComfyUI 的 progress_state 只带非 pending 节点：上一轮 running 的节点如果本轮消失，
            # 说明已退回 pending，不能保留旧 fraction 继续按执行中累计。
            for node_id, item in state["nodes"].items():
                if node_id in seen_nodes or not isinstance(item, dict):
                    continue
                if item.get("status") == "running":
                    item["status"] = "pending"
                    item["fraction"] = 0.0
            current = str(state.get("current_node") or "")
            if current and (state["nodes"].get(current) or {}).get("status") != "running":
                running_nodes = [
                    node_id for node_id, item in state["nodes"].items()
                    if isinstance(item, dict) and item.get("status") == "running"
                ]
                state["current_node"] = running_nodes[-1] if running_nodes else ""
    elif event == "progress":
        prompt_id = str(data.get("prompt_id") or "")
        try:
            value = float(data.get("value") or 0)
            max_value = float(data.get("max") or 0)
        except (TypeError, ValueError):
            return
        if not prompt_id or max_value <= 0:
            return
        fraction = max(0.0, min(1.0, value / max_value))
        with _RUN_PROGRESS_LOCK:
            state = _progress_state_locked(prompt_id)
            node_id = str(data.get("node") or state.get("current_node") or "").strip()
            plan = state.get("plan") if isinstance(state.get("plan"), dict) else {}
            if node_id and node_id not in plan and plan:
                # 事件没带节点 id，但工作流计划已注册：落到一个尚未完成的节点，避免进度丢在计划外。
                pending_nodes = [
                    nid for nid in plan
                    if (state["nodes"].get(nid) or {}).get("status") != "finished"
                ]
                if pending_nodes:
                    node_id = max(pending_nodes, key=lambda nid: float(plan.get(nid) or 0.0))
            if not node_id:
                node_id = "__current__"
            state["current_node"] = node_id
            _progress_mark_node_locked(state, node_id, "running", fraction)
    elif event == "executing":
        prompt_id = str(data.get("prompt_id") or "")
        node_id = data.get("node")
        if not prompt_id:
            return
        with _RUN_PROGRESS_LOCK:
            state = _progress_state_locked(prompt_id)
            current = str(state.get("current_node") or "")
            if node_id is None or str(node_id) == "":
                if current:
                    _progress_mark_node_locked(state, current, "finished")
                state["current_node"] = ""
            else:
                node_key = str(node_id)
                if current and current != node_key:
                    _progress_mark_node_locked(state, current, "finished")
                state["current_node"] = node_key
                _progress_mark_node_locked(state, node_key, "running", 0.0)
    elif event == "execution_cached":
        prompt_id = str(data.get("prompt_id") or "")
        cached = data.get("nodes")
        if not prompt_id or not isinstance(cached, (list, tuple)):
            return
        with _RUN_PROGRESS_LOCK:
            state = _progress_state_locked(prompt_id)
            for node_id in cached:
                _progress_mark_node_locked(state, str(node_id), "finished")
    elif event == "execution_success":
        _progress_mark_done(str(data.get("prompt_id") or ""))
    elif event in ("execution_error", "execution_interrupted"):
        _progress_forget(str(data.get("prompt_id") or ""))


async def _progress_ws_loop() -> None:
    while True:
        try:
            port = getattr(PromptServer.instance, "port", None) or 8188
            ws_url = f"ws://127.0.0.1:{port}/ws?clientId={WORKBENCH_CLIENT_ID}"
            timeout = aiohttp.ClientTimeout(total=None, connect=5, sock_read=None)
            async with aiohttp.ClientSession(timeout=timeout) as session:
                async with session.ws_connect(ws_url, heartbeat=30, max_msg_size=4 * 1024 * 1024) as ws:
                    async for msg in ws:
                        if msg.type == aiohttp.WSMsgType.TEXT:
                            _handle_run_progress_message(msg.data)
                        elif msg.type in (aiohttp.WSMsgType.ERROR, aiohttp.WSMsgType.CLOSED):
                            break
        except asyncio.CancelledError:
            raise
        except Exception:  # noqa: BLE001 - ComfyUI 重启期间持续重连即可
            LOGGER.debug("workbench: progress websocket disconnected", exc_info=True)
        await asyncio.sleep(3)


def _start_progress_listener() -> None:
    def runner() -> None:
        loop = asyncio.new_event_loop()
        asyncio.set_event_loop(loop)
        try:
            loop.run_until_complete(_progress_ws_loop())
        except Exception:  # noqa: BLE001
            LOGGER.exception("workbench: progress listener stopped")

    threading.Thread(target=runner, name="workbench-progress", daemon=True).start()


def _list_runs(
    limit: int = 20,
    owner: str | None = None,
    running_prompts: set[str] | None = None,
    pending_prompts: set[str] | None = None,
    before: float | None = None,
    before_id: str | None = None,
) -> list[dict]:
    clauses: list[str] = []
    params: list = []
    if owner is not None:
        clauses.append("owner=?")
        params.append(owner)
    if before is not None:
        if before_id:
            clauses.append("(created_at<? OR (created_at=? AND id<?))")
            params.extend([before, before, before_id])
        else:
            clauses.append("created_at<?")
            params.append(before)
    where = (" WHERE " + " AND ".join(clauses)) if clauses else ""
    with closing(_connect()) as conn:
        rows = conn.execute(
            "SELECT id, template_id, template_name, status, items_json, created_at, finished_at, owner, addr"
            f" FROM runs{where} ORDER BY created_at DESC LIMIT ?",
            (*params, max(1, min(limit, 100))),
        ).fetchall()
        account_rows = conn.execute("SELECT id, username FROM accounts").fetchall()
    account_names = {f"acct:{row['id']}": row["username"] for row in account_rows}
    out = []
    for row in rows:
        items = _load_run_items(row["items_json"])
        images = _dedupe_images([img for item in items for img in item.get("images") or []])
        remaining = (
            sum(1 for item in items if item.get("status") in ("queued", "running"))
            if row["status"] in ("queued", "running")
            else 0
        )
        progress = _run_progress(row["status"], items)
        if row["status"] == "running":
            running_items = [item for item in items if item.get("status") == "running"]
            pending_ids = [
                str(item.get("prompt_id") or "") for item in running_items if item.get("prompt_id")
            ]
            if running_prompts is None:
                # 队列接口读不到时按运行中兜底，不能误报排队
                executing = True
                phase = "running"
            elif any(pid in running_prompts for pid in pending_ids):
                executing = True
                phase = "running"
            elif pending_prompts is not None and any(pid in pending_prompts for pid in pending_ids):
                # 本任务 prompt 还在 ComfyUI queue_pending 里等显卡
                executing = False
                phase = "queued"
            elif remaining == 0 or (progress is not None and progress >= 100):
                # 本批已跑完 / 进度到 100，正在保存结果与落库
                executing = False
                phase = "finishing"
            else:
                # prompt 刚离开队列、下一次轮询尚未拿到 history 的短暂间隙，仍按生成中展示
                executing = False
                phase = "running"
        elif row["status"] == "queued":
            executing = False
            phase = "queued"
        else:
            executing = False
            phase = row["status"]
        error = next((str(item.get("error")) for item in items if item.get("error")), None)
        created = row["created_at"]
        finished = row["finished_at"]
        run_owner = row["owner"] or ""
        if not run_owner:
            owner_name = "本机"
        elif run_owner in account_names:
            owner_name = account_names[run_owner]
        else:
            owner_name = "历史记录"
        out.append({
            "id": row["id"],
            "template_id": row["template_id"] or "",
            "template_name": row["template_name"],
            "status": row["status"],
            "created_at": created,
            "finished_at": finished,
            "duration": round(finished - created, 1) if finished and created else None,
            "image_count": len(images),
            "batch": len(items),
            "remaining": remaining,
            "executing": executing,
            "progress": progress,
            "phase": phase,
            "error": (error or "")[:200] or None,
            "owner": run_owner,
            "owner_name": owner_name,
            "addr": row["addr"] or "",
        })
    return out


# --------------------------------------------------------------------------
# 请求与归属辅助（账号会话为唯一身份，不再有设备配对/邀请令牌体系）
# --------------------------------------------------------------------------

def _is_loopback(address: str) -> bool:
    return (address or "").strip() in {"127.0.0.1", "::1", "localhost"}


def _public_client_addr(request: web.Request) -> str:
    """隧道后面的真实访客地址。

    只信任当前隧道服务商自己写入/追加的那个头：
    - Cloudflare Tunnel：CF-Connecting-IP（Cloudflare 设置）；
    - Tailscale Funnel / localhost.run 等标准反代：X-Forwarded-For 的**最后一项**
      （Go/常见反代把真实对端追加在末尾；第一项可能被客户端伪造）。
    非 IP 的值一律丢弃，解析失败返回统一 "公网" 桶，绝不接受客户端随意填的字符串。
    """
    def clean(candidate: str) -> str:
        value = (candidate or "").strip().strip('"').strip()
        if not value:
            return ""
        try:
            return str(ipaddress.ip_address(value))
        except ValueError:
            return ""

    snapshot = _remote_snapshot()
    provider = str(snapshot.get("provider") or "").strip().lower()
    if provider == "cloudflare":
        value = clean((request.headers.get("CF-Connecting-IP") or "").split(",")[-1])
        return value or "公网"
    forwarded = request.headers.get("X-Forwarded-For") or ""
    if forwarded:
        value = clean(forwarded.split(",")[-1])
        if value:
            return value
    return "公网"


def _forget_xhh_owner(owner_key: str) -> None:
    """注销外部小黑盒登录态：关闭内存上下文并删除磁盘上的持久化浏览器档案。

    不能阻塞 aiohttp 事件循环：xhh worker 忙时把服务清理丢到后台线程执行。
    """
    if not owner_key:
        return
    try:
        service = globals().get("_XHH_SERVICE")
        if service is not None:
            try:
                loop = asyncio.get_running_loop()
            except RuntimeError:
                loop = None
            if loop is not None and loop.is_running():
                loop.run_in_executor(None, service.forget, owner_key)
                return
            service.forget(owner_key)
        else:
            path = os.path.join(_DATA_DIR, "xhh-profiles", XhhService.profile_id(owner_key))
            shutil.rmtree(path, ignore_errors=True)
    except Exception:  # noqa: BLE001 - 外站清理失败不能阻断工作台撤销本地权限
        LOGGER.warning("workbench: 清理小黑盒档案失败 owner=%s", owner_key, exc_info=True)


def _parse_account_templates(raw: str | None) -> set[str] | None:
    """账号可见模板清单：库里的 NULL/空串 = 全部模板；'[]' = 一个都没有。

    损坏/非数组数据必须按空集处理（fail closed），绝不能因为类型异常扩大到“全部模板”。
    """
    if not raw:
        return None
    try:
        value = json.loads(raw)
    except ValueError:
        return set()
    if not isinstance(value, list):
        return set()
    return {str(item) for item in value}


def _local_admin_host_ok(request: web.Request) -> bool:
    """本机超管只信任 Host 为预期回环地址 + 核心端口，挡住 DNS rebinding。"""
    host_header = (request.headers.get("Host") or "").strip()
    if not host_header:
        return False
    try:
        parsed = URL("http://" + host_header)
        hostname = (parsed.host or "").lower().strip("[]")
        port = parsed.port
    except ValueError:
        return False
    if hostname not in {"127.0.0.1", "localhost", "::1"}:
        return False
    expected = int(getattr(PromptServer.instance, "port", None) or 8188)
    return port == expected


# 常见反向代理会附带这些头；本机超管免登录只适用于直接访问 127.0.0.1:8188，
# 带代理痕迹或跨站 Origin 的请求一律按普通远程请求走账号鉴权。
_LOCAL_ADMIN_PROXY_HEADERS = (
    "forwarded",
    "x-forwarded-for",
    "x-forwarded-host",
    "x-forwarded-proto",
    "x-forwarded-port",
    "x-real-ip",
    "via",
    "cf-connecting-ip",
    "true-client-ip",
    "x-original-forwarded-for",
    "x-workbench-addr",
    "x-workbench-public",
    "x-workbench-https",
)


def _is_local_direct(request: web.Request) -> bool:
    """电脑本机直连核心 8188（回环且 Host 为预期回环地址+端口，非代理转发、非跨站）。

    这个判断本身不授予任何权限：本机直连同样必须登录账号；它只决定
    “允许在本机回环上使用明文 HTTP 登录/下发非 Secure 会话 Cookie”以及
    本机管理员账号沿用旧的空 owner / local 小黑盒档案。
    """
    headers = request.headers
    if any(name in headers for name in _LOCAL_ADMIN_PROXY_HEADERS):
        return False
    return (
        _is_loopback(request.remote)
        and _local_admin_host_ok(request)
        and not headers.get("X-Workbench-Device")
        and not headers.get("X-Workbench-Proxied")
        and not _cross_site(request)
    )


def _is_public_entry(request: web.Request) -> bool:
    """请求是不是从公网入口（8186 / 隧道）转发进来的。"""
    return request.headers.get("X-Workbench-Public") == "1" or bool(request.get("_wb_public_listener"))


def _raise_session_invalid() -> None:
    """请求在闸门放行后、读完请求体前会话被撤销：必须 401，绝不降级成匿名/空 owner。"""
    raise web.HTTPUnauthorized(
        text=json.dumps({"ok": False, "error": "会话已失效，请重新登录"}, ensure_ascii=False),
        content_type="application/json",
    )


def _request_account(request: web.Request):
    """当前请求的账号行；每次读取都重新确认会话仍有效，失效立即 401 绝不降级成匿名/空 owner。"""
    cookie = request.cookies.get(SESSION_COOKIE, "")
    if "_wb_checked_account" in request:
        if cookie:
            live = _session_account(cookie, request)
            if live is None:
                _raise_session_invalid()
            request["_wb_checked_account"] = live
            return live
        return request.get("_wb_checked_account")
    account = _session_account(cookie, request) if cookie else None
    if cookie and account is None:
        _raise_session_invalid()
    request["_wb_checked_account"] = account
    return account


def _request_access(request: web.Request) -> dict:
    account = _request_account(request)
    if account is not None:
        access = _access_from_account(account)
    else:
        access = {"admin": False, "templates": set(), "account": None}
    # 管理权限只由账号角色决定：公网、局域网、Tailscale、本机直连对所有账号一视同仁。
    request["_wb_access"] = access
    return access


def _require_admin(request: web.Request) -> web.Response | None:
    if _request_access(request)["admin"]:
        return None
    return _json_error("需要管理员权限", 403)


def _request_owner(request: web.Request) -> str:
    """数据归属：本机直连管理员沿用空串，其余账号用 acct:<id>。"""
    account = _request_account(request)
    if account is not None:
        if account["role"] == "admin" and _is_local_direct(request):
            owner = ""
        else:
            owner = f"acct:{account['id']}"
    else:
        owner = ""
    request["_wb_owner"] = owner
    return owner


def _request_addr(request: web.Request) -> str:
    """队列页显示“从哪来”：本机 / 局域网 IP / Tailscale IP / 公网访客地址。"""
    if _is_public_entry(request):
        forwarded = (request.headers.get("X-Workbench-Addr") or "").strip()
        if forwarded and forwarded != "public":
            try:
                return str(ipaddress.ip_address(forwarded))
            except ValueError:
                pass
        return _public_client_addr(request)
    forwarded = (request.headers.get("X-Workbench-Addr") or "").strip()
    if (
        forwarded
        and not _is_loopback(forwarded)
        and _is_loopback(request.remote)
        and request.headers.get("X-Workbench-Proxied") == "1"
    ):
        try:
            return str(ipaddress.ip_address(forwarded))
        except ValueError:
            pass
    remote = (request.remote or "").strip()
    if _is_loopback(remote):
        return "本机"
    return remote


def _view_owner(request: web.Request) -> str | None:
    """看图 / 看运行的范围：None = 全部（管理员），否则只看自己出的。"""
    if _request_access(request)["admin"]:
        return None
    return _request_owner(request)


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


def _public_prompt_owner(owner: Any) -> str:
    """提示词归属标签：绝不把旧设备 id 这类 bearer 凭据原样回给前端。"""
    value = str(owner or "").strip()
    if not value:
        return ""
    if value.startswith("acct:"):
        return value
    return "旧设备"


def _prompt_themes(value: Any) -> list[str]:
    """解析/规范化提示词主题标签：只保留已知主题，最多 3 个且去重。"""
    if isinstance(value, str):
        try:
            value = json.loads(value or "[]")
        except (TypeError, ValueError):
            return []
    if not isinstance(value, (list, tuple)):
        return []
    out: list[str] = []
    for item in value:
        label = str(item or "").strip()
        if label in PROMPT_THEME_SET and label not in out:
            out.append(label)
        if len(out) >= 3:
            break
    return out


def _prompt_public(row: Any, viewer_owner: str | None = None) -> dict:
    category = str(row["category"] or "")
    keys = row.keys() if hasattr(row, "keys") else []
    themes = _prompt_themes(row["themes"]) if "themes" in keys else []
    themed_at = float(row["themed_at"] or 0.0) if "themed_at" in keys else 0.0
    return {
        "id": row["id"],
        "text": row["text"],
        "label": row["label"],
        "kind": _prompt_kind(row["kind"]),
        "template": row["template"],
        "owner": _public_prompt_owner(row["owner"]),
        "shared": bool(row["shared"]),
        "disabled": bool(row["disabled"]),
        "created_at": row["created_at"],
        "updated_at": row["updated_at"] or row["created_at"],
        "category": category,
        "category_label": _prompt_category_label(category),
        "parent_id": str(row["parent_id"] or ""),
        "themes": themes,
        "themed": themed_at > 0,
        "category_locked": bool(row["category_locked"]) if "category_locked" in keys else False,
        "can_manage": viewer_owner is None or str(row["owner"] or "") == viewer_owner,
    }


_PROMPT_COLUMNS = (
    "id, text, label, kind, template, owner, shared, disabled, created_at, updated_at,"
    " category, parent_id, dedupe_key, dedupe_scope, themes, themed_at, category_locked"
)


class PromptDuplicateError(Exception):
    def __init__(self, existing_id: str = ""):
        super().__init__("提示词已存在（重复）")
        self.existing_id = str(existing_id or "")


def _prompt_dedupe_scope(owner: Any, shared: bool) -> str:
    """唯一约束作用域：共享词全库唯一；私有词仅同一 owner 内唯一。"""
    if shared:
        return "shared"
    value = str(owner or "").strip()
    return "owner:" + (value or "local")


def _fragment_base_label(label: Any) -> str:
    base = str(label or "").strip()
    changed = True
    while changed:
        changed = False
        updated = re.sub(r"\s*[·・]\s*(?:正向|正向提示词)$", "", base).strip()
        # 兼容旧片段标签：旧「其他」分类已移除，但历史标签后缀仍需在重分类时剥掉。
        for category_label in (*PROMPT_CATEGORY_LABELS.values(), "其他"):
            updated = re.sub(r"\s*[·・]\s*" + re.escape(category_label) + r"$", "", updated).strip()
        if updated != base:
            base = updated
            changed = True
    return base or "正向提示词"


def _fragment_label(label: Any, category: str) -> str:
    base = _fragment_base_label(label)
    category_label = _prompt_category_label(category)
    suffix = (" · " + category_label) if category_label else ""
    if not suffix:
        return base[:60]
    return (base[: max(1, 60 - len(suffix))].rstrip() + suffix)[:60]


def _insert_prompt_fragments(
    conn: sqlite3.Connection,
    text: str,
    label: Any,
    template: Any,
    owner: Any,
    shared: bool,
    created_at: float,
    disabled: bool = False,
) -> list[str]:
    """只把正向提示词拆成分类片段入库；反向提示词不要调用。返回新片段 id 列表。"""
    ids: list[str] = []
    template_value = str(template or "").strip()[:60] or None
    owner_value = str(owner or "").strip() or None
    base_time = float(created_at or time.time())
    scope = _prompt_dedupe_scope(owner_value, shared)
    for index, (category, fragment) in enumerate(_split_positive_prompt(str(text or ""))):
        if not fragment.strip():
            continue
        pid = uuid.uuid4().hex[:12]
        dedupe_key = _prompt_dedupe_key(fragment) or None
        conn.execute(
            "INSERT OR IGNORE INTO prompts(id, text, label, kind, template, owner, shared, disabled,"
            " created_at, updated_at, category, parent_id, dedupe_key, dedupe_scope)"
            " VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
            (
                pid,
                fragment[:8000],
                _fragment_label(label, category),
                "positive",
                template_value,
                owner_value,
                1 if shared else 0,
                1 if disabled else 0,
                base_time + index * 0.000001,
                base_time,
                category,
                None,
                dedupe_key,
                scope,
            ),
        )
        if conn.execute("SELECT changes()").fetchone()[0]:
            ids.append(pid)
    return ids

def _get_prompt_row(pid: str) -> sqlite3.Row | None:
    with closing(_connect()) as conn:
        return conn.execute(f"SELECT {_PROMPT_COLUMNS} FROM prompts WHERE id=?", (pid,)).fetchone()


def _get_prompt(pid: str) -> dict | None:
    row = _get_prompt_row(pid)
    return _prompt_public(row) if row is not None else None


def _list_prompts(
    owner: str | None = None,
    kind: str | None = None,
    limit: int | None = None,
    offset: int = 0,
) -> list[dict]:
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
    if limit is not None:
        sql += " LIMIT ? OFFSET ?"
        params.extend([max(1, min(int(limit), 1000)), max(0, int(offset))])
    with closing(_connect()) as conn:
        rows = conn.execute(sql, tuple(params)).fetchall()
    return [_prompt_public(row, owner) for row in rows]


# --------------------------------------------------------------------------
# 提示词主题（本地 Ollama 自动划分）与主题搭配包
# --------------------------------------------------------------------------

def _theme_job_update(**fields: Any) -> None:
    with _THEME_JOB_LOCK:
        _THEME_JOB.update(fields)
        _THEME_JOB["updated_at"] = time.time()


def _theme_job_snapshot() -> dict:
    with _THEME_JOB_LOCK:
        return dict(_THEME_JOB)


def _theme_system_prompt() -> str:
    lines = [
        "你是AI绘画提示词的固定主题分类器。只能从下面固定标签中选择1~3个最贴切的标签，必须原样输出中文标签，禁止自造标签：",
    ]
    for _key, label, desc in PROMPT_THEMES:
        lines.append(f"- {label}：{desc}")
    lines.append(
        "规则：1) 主题是画面题材/整体场景/氛围的大类，不是人物/服装/姿势等片段分类；"
        "2) 优先选最具体的主题，可多选但最多3个且去重；"
        "3) 没有明显主题或只是质量/负面限制才选「通用」。"
        "只输出一个JSON对象，不要markdown、不要解释：{\"themes\":[\"标签1\",\"标签2\"]}"
    )
    return "\n".join(lines)


def _normalize_theme_labels(values: Any) -> list[str]:
    if isinstance(values, str):
        values = [values]
    if not isinstance(values, (list, tuple)):
        return []
    labels: list[str] = []
    for value in values:
        raw = str(value or "").strip().strip(" \t\r\n\"'“”‘’{}[]")
        if not raw:
            continue
        low = raw.lower()
        label = PROMPT_THEME_KEY_TO_LABEL.get(low, "")
        if not label:
            label = (
                raw
                if raw in PROMPT_THEME_SET
                else PROMPT_THEME_ALIASES.get(raw, PROMPT_THEME_ALIASES.get(low, ""))
            )
        if label and label not in labels:
            labels.append(label)
        if len(labels) >= 3:
            break
    if len(labels) > 1 and "通用" in labels:
        labels = [label for label in labels if label != "通用"]
    return labels


def _parse_theme_response(raw: str) -> list[str]:
    data = _extract_expand_json(raw)
    values: Any = None
    if isinstance(data, dict):
        for key in ("themes", "theme", "labels", "items", "result"):
            if key in data:
                values = data.get(key)
                break
        if values is None:
            values = data
    else:
        values = data
    if isinstance(values, dict):
        flattened: list[Any] = []
        for key, value in values.items():
            if isinstance(value, (list, tuple)):
                flattened.extend(value)
            elif isinstance(value, str):
                flattened.append(value)
            elif value is True:
                flattened.append(key)
        values = flattened
    return _normalize_theme_labels(values)


async def _ollama_theme_classify(
    items: list[tuple[str, str]],
    unload_after: bool = True,
) -> dict[str, list[str]]:
    """本地 Ollama 逐条给提示词/搭配分组打主题标签（小模型逐条比多项 JSON 稳）。

    主题分类一次可能连续推理多条，批内用 keep_alive="5m" 避免反复加载模型；
    批处理结束（含异常/取消）后释放显存，不让模型在无请求时继续常驻。
    """
    payload_items: list[tuple[str, str]] = []
    seen_keys: set[str] = set()
    for key, text in items:
        k = str(key)
        normalized = re.sub(r"\s+", " ", str(text or "").strip())[:1600]
        if not normalized or k in seen_keys:
            continue
        seen_keys.add(k)
        payload_items.append((k, normalized))
    if not payload_items:
        return {}
    if not await _ensure_ollama():
        raise RuntimeError("本地 Ollama 未启动")
    system_prompt = _theme_system_prompt()
    out: dict[str, list[str]] = {}
    try:
        for key, text in payload_items:
            labels: list[str] = []
            last_error = ""
            for attempt in range(2):
                messages = [
                    {"role": "system", "content": system_prompt},
                    {
                        "role": "user",
                        "content": (
                            "请重新输出：只能原样使用固定主题标签，格式 {\"themes\":[\"标签1\"]}。\n\n"
                            if attempt
                            else ""
                        ) + "提示词：\n" + text,
                    },
                ]
                try:
                    async with _EXPAND_LOCK:
                        raw = await asyncio.wait_for(
                            _ollama_chat(
                                messages,
                                num_predict=80,
                                temperature=0.1,
                                json_format=True,
                                keep_alive="5m",
                            ),
                            timeout=45.0,
                        )
                    labels = _parse_theme_response(raw)
                    if labels:
                        break
                    last_error = "主题分类结果为空"
                except asyncio.TimeoutError:
                    last_error = "主题分类超时"
                    break
                except Exception as exc:  # noqa: BLE001
                    last_error = str(exc)
                    if "未启动" in last_error:
                        raise
            if labels:
                out[key] = labels
            else:
                LOGGER.info("workbench: theme classify empty key=%s error=%s", key, last_error[:120])
        if payload_items and not out:
            raise RuntimeError("主题分类结果为空")
        return out
    finally:
        if unload_after:
            await _ollama_unload(wait_seconds=2.0)


def _mark_prompts_generic(ids: list[str]) -> None:
    ids = [str(pid) for pid in ids if str(pid or "").strip()]
    if not ids:
        return
    now = time.time()
    with closing(_connect()) as conn:
        conn.executemany(
            "UPDATE prompts SET themes=?, themed_at=? WHERE id=?",
            [('["通用"]', now, pid) for pid in ids],
        )
        conn.commit()


def _theme_stamps(ids: list[str]) -> list[tuple[str, float]]:
    ids = [str(pid) for pid in ids if str(pid or "").strip()]
    if not ids:
        return []
    placeholders = ",".join("?" for _ in ids)
    with closing(_connect()) as conn:
        rows = conn.execute(
            "SELECT id, updated_at, created_at FROM prompts"
            f" WHERE id IN ({placeholders}) AND COALESCE(kind, 'positive') != 'negative'",
            tuple(ids),
        ).fetchall()
    return [
        (str(row["id"]), float(row["updated_at"] or row["created_at"] or 0.0))
        for row in rows
    ]


async def _theme_classify_ids(
    ids: list[str],
    context_text: str,
    stamps: list[tuple[str, float]],
) -> None:
    context_text = re.sub(r"\s+", " ", str(context_text or "").strip())[:1600]
    if not stamps or not context_text:
        return
    try:
        mapping = await _ollama_theme_classify([("1", context_text)])
    except Exception as exc:  # noqa: BLE001 - 后台识别失败不阻断提示词保存
        LOGGER.info("workbench: prompt theme classify failed ids=%s: %s", len(stamps), exc)
        return
    themes = mapping.get("1")
    if not themes:
        return
    now = time.time()
    payload = json.dumps(themes, ensure_ascii=False)
    with closing(_connect()) as conn:
        conn.executemany(
            "UPDATE prompts SET themes=?, themed_at=?"
            " WHERE id=? AND COALESCE(updated_at, created_at)=?"
            " AND COALESCE(kind, 'positive') != 'negative'",
            [(payload, now, pid, stamp) for pid, stamp in stamps],
        )
        conn.commit()


def _spawn_theme_classification(ids: list[str], context_text: str):
    if not ids or not str(context_text or "").strip():
        return None
    stamps = _theme_stamps(list(ids))
    if not stamps:
        return None
    try:
        task = asyncio.create_task(
            _theme_classify_ids([pid for pid, _stamp in stamps], context_text, stamps)
        )
    except RuntimeError:
        return None
    _TASKS.add(task)
    task.add_done_callback(_TASKS.discard)
    return task


async def _wait_theme_task(task: Any, timeout: float) -> None:
    if task is None:
        return
    try:
        await asyncio.wait_for(asyncio.shield(task), timeout=timeout)
    except (asyncio.TimeoutError, Exception):  # noqa: BLE001 - 超时保留后台任务继续，不能拖住保存接口
        return


def _prompt_base_label(label: Any, kind: str) -> str:
    if kind == "negative":
        base = re.sub(r"\s*[·・]\s*反向$", "", str(label or "").strip()).strip()
        return base or "反向提示词"
    return _fragment_base_label(label)


def _theme_groups(force: bool = False) -> list[dict]:
    """把同一批保存/拆分的正向提示词片段聚成一组，用完整上下文做一次主题分类。"""
    where = " WHERE COALESCE(kind, 'positive') != 'negative'"
    if not force:
        where += " AND themed_at <= 0"
    with closing(_connect()) as conn:
        rows = conn.execute(
            "SELECT id, text, label, kind, template, owner, shared, category,"
            " created_at, updated_at, themed_at"
            f" FROM prompts{where}"
        ).fetchall()
    category_order = {key: index for index, (key, _label) in enumerate(PROMPT_CATEGORIES)}
    prepared: list[dict] = []
    for row in rows:
        kind = _prompt_kind(row["kind"])
        at = float(row["updated_at"] or row["created_at"] or 0.0)
        prepared.append({
            "id": str(row["id"]),
            "text": str(row["text"] or ""),
            "category": str(row["category"] or ""),
            "kind": kind,
            "sig": (
                kind,
                _prompt_base_label(row["label"], kind),
                str(row["template"] or ""),
                str(row["owner"] or ""),
                int(bool(row["shared"])),
            ),
            "at": at,
        })
    prepared.sort(key=lambda item: (item["sig"], item["at"], item["id"]))
    clusters: list[list[dict]] = []
    for item in prepared:
        if clusters:
            current = clusters[-1]
            last = current[-1]
            if last["sig"] == item["sig"] and abs(item["at"] - last["at"]) <= 0.08:
                current.append(item)
                continue
        clusters.append([item])
    groups: list[dict] = []
    for cluster in clusters:
        ordered = sorted(cluster, key=lambda item: (category_order.get(item["category"], 99), item["at"], item["id"]))
        parts: list[str] = []
        total = 0
        for item in ordered:
            text = re.sub(r"\s+", " ", item["text"]).strip()
            if not text:
                continue
            label = _prompt_category_label(item["category"]) if item["kind"] == "positive" else ""
            piece = f"{label}：{text}" if label else text
            if total + len(piece) > 1500:
                remain = max(0, 1500 - total)
                if remain > 20:
                    parts.append(piece[:remain])
                break
            parts.append(piece)
            total += len(piece) + 1
        context = "\n".join(parts).strip()
        if not context:
            continue
        groups.append({
            "ids": [item["id"] for item in ordered],
            "stamps": [item["at"] for item in ordered],
            "text": context,
            "kind": ordered[0]["kind"],
        })
    return groups


async def _run_theme_backfill(force: bool = False) -> bool:
    with _THEME_JOB_LOCK:
        if _THEME_JOB.get("running"):
            return False
        _THEME_JOB.update({
            "running": True,
            "scheduled": False,
            "force": bool(force),
            "total_groups": 0,
            "done_groups": 0,
            "failed_groups": 0,
            "total_prompts": 0,
            "done_prompts": 0,
            "started_at": time.time(),
            "updated_at": time.time(),
            "error": "",
        })
    try:
        # 反向提示词是“不要出现什么”，不承载画面主题；直接归为「通用」，不占用本地模型。
        with closing(_connect()) as conn:
            neg_where = "COALESCE(kind, 'positive') = 'negative'"
            if not force:
                neg_where += " AND themed_at <= 0"
            conn.execute(
                f"UPDATE prompts SET themes=?, themed_at=? WHERE {neg_where}",
                ('["通用"]', time.time()),
            )
            conn.commit()
        groups = _theme_groups(force=force)
        total_prompts = sum(len(group["ids"]) for group in groups)
        _theme_job_update(total_groups=len(groups), total_prompts=total_prompts)
        if not groups:
            _theme_job_update(running=False)
            return True
        LOGGER.info(
            "workbench: 开始提示词主题分类 groups=%s prompts=%s force=%s",
            len(groups), total_prompts, force,
        )
        index = 0
        done_groups = 0
        failed_groups = 0
        done_prompts = 0
        while index < len(groups):
            batch: list[dict] = []
            char_count = 0
            while index < len(groups) and len(batch) < _THEME_BATCH_MAX_GROUPS:
                group = groups[index]
                if batch and char_count + len(group["text"]) > _THEME_BATCH_MAX_CHARS:
                    break
                batch.append(group)
                char_count += len(group["text"]) + 20
                index += 1
            payload = [(str(i + 1), group["text"]) for i, group in enumerate(batch)]
            mapping: dict[str, list[str]] | None = None
            last_error = ""
            for attempt in range(2):
                try:
                    mapping = await _ollama_theme_classify(payload, unload_after=False)
                    break
                except Exception as exc:  # noqa: BLE001
                    last_error = str(exc)
                    if attempt == 0:
                        await asyncio.sleep(1.5)
            if mapping is None:
                failed_groups += len(batch)
                done_groups += len(batch)
                done_prompts += sum(len(group["ids"]) for group in batch)
                _theme_job_update(
                    done_groups=done_groups,
                    failed_groups=failed_groups,
                    done_prompts=done_prompts,
                    error=last_error[:200],
                )
                LOGGER.warning("workbench: 主题分类批次失败：%s", last_error)
                continue
            now = time.time()
            updates: list[tuple[str, float, str, float]] = []
            batch_done_prompts = 0
            for i, group in enumerate(batch):
                themes = mapping.get(str(i + 1))
                if not themes:
                    # 模型已经正常返回但漏了该条：标成通用并落 themed_at，避免无限重试。
                    themes = ["通用"]
                    failed_groups += 1
                payload = json.dumps(themes, ensure_ascii=False)
                stamps = group.get("stamps") or []
                for pid, stamp in zip(group["ids"], stamps):
                    updates.append((payload, now, pid, stamp))
                batch_done_prompts += len(group["ids"])
            with closing(_connect()) as conn:
                conn.executemany(
                    "UPDATE prompts SET themes=?, themed_at=?"
                    " WHERE id=? AND COALESCE(updated_at, created_at)=?"
                    " AND COALESCE(kind, 'positive') != 'negative'",
                    updates,
                )
                conn.commit()
            done_groups += len(batch)
            done_prompts += batch_done_prompts
            _theme_job_update(
                done_groups=done_groups,
                failed_groups=failed_groups,
                done_prompts=done_prompts,
                error=last_error[:200],
            )
            if done_groups == len(batch) or done_groups % 12 == 0:
                LOGGER.info(
                    "workbench: 提示词主题分类进度 %s/%s 组，%s/%s 条",
                    done_groups, len(groups), done_prompts, total_prompts,
                )
        _theme_job_update(
            running=False,
            done_groups=done_groups,
            failed_groups=failed_groups,
            done_prompts=done_prompts,
            error="",
        )
        LOGGER.info(
            "workbench: 提示词主题分类完成 groups=%s/%s failed=%s prompts=%s/%s",
            done_groups, len(groups), failed_groups, done_prompts, total_prompts,
        )
        return True
    except Exception as exc:  # noqa: BLE001
        _theme_job_update(running=False, error=str(exc)[:200])
        LOGGER.warning("workbench: 提示词主题分类任务异常：%s", exc, exc_info=True)
        return False
    finally:
        await _ollama_unload(wait_seconds=2.0)


def _pending_theme_count() -> int:
    with closing(_connect()) as conn:
        return int(
            conn.execute("SELECT COUNT(*) AS n FROM prompts WHERE themed_at <= 0").fetchone()["n"]
        )


def _schedule_theme_backfill_startup() -> None:
    try:
        pending = _pending_theme_count()
        if pending <= 0:
            return
        loop = getattr(PromptServer.instance, "loop", None)
        if loop is None or loop.is_closed():
            return

        async def kick() -> None:
            await asyncio.sleep(5.0)
            # 如果已有任务在跑（比如恢复备份时后台正在分类），等它结束后再补新增的待分类项。
            while True:
                snapshot = _theme_job_snapshot()
                if snapshot.get("running") or snapshot.get("scheduled"):
                    await asyncio.sleep(2.0)
                    continue
                break
            for _ in range(3):
                try:
                    if _pending_theme_count() <= 0:
                        return
                except Exception:  # noqa: BLE001
                    return
                started = await _run_theme_backfill(force=False)
                if not started:
                    return
                snapshot = _theme_job_snapshot()
                if int(snapshot.get("failed_groups") or 0) > 0:
                    return
                try:
                    if _pending_theme_count() <= 0:
                        return
                except Exception:  # noqa: BLE001
                    return
                await asyncio.sleep(1.0)

        asyncio.run_coroutine_threadsafe(kick(), loop)
        LOGGER.info("workbench: 已安排后台提示词主题分类 pending=%s", pending)
    except Exception:  # noqa: BLE001 - 后台任务失败不影响主服务
        LOGGER.debug("workbench: schedule theme backfill failed", exc_info=True)


_PACK_ID_RE = re.compile(r"^[A-Za-z0-9_-]{1,64}$")
_PACK_MAX_ITEMS = 20
_PACK_MAX_TEXT = 2000
_PACK_MAX_SUPPLEMENTS = 10


def _normalize_pack_slots(raw: Any) -> dict[str, list[dict]]:
    slots: dict[str, list[dict]] = {}
    if not isinstance(raw, dict):
        return slots
    for category, items in raw.items():
        category_key = str(category or "").strip().lower()
        if category_key not in PROMPT_CATEGORY_KEYS or not isinstance(items, list):
            continue
        cleaned: list[dict] = []
        seen: set[str] = set()
        for item in items[:_PACK_MAX_ITEMS]:
            if isinstance(item, str):
                text = item.strip()
                source_id = ""
            elif isinstance(item, dict):
                text = str(item.get("text") or "").strip()
                source_id = str(item.get("id") or "").strip()[:64]
            else:
                continue
            text = re.sub(r"\s+", " ", text).strip()[:_PACK_MAX_TEXT]
            if not text:
                continue
            key = _prompt_dedupe_key(text)
            if key and key in seen:
                continue
            if key:
                seen.add(key)
            entry: dict[str, Any] = {"text": text}
            if source_id and _PACK_ID_RE.fullmatch(source_id):
                entry["id"] = source_id
            cleaned.append(entry)
        if cleaned:
            slots[category_key] = cleaned
    return slots


def _normalize_pack_supplements(raw: Any) -> list[str]:
    if isinstance(raw, str):
        raw = [raw]
    if not isinstance(raw, (list, tuple)):
        return []
    out: list[str] = []
    seen: set[str] = set()
    for item in raw[:_PACK_MAX_SUPPLEMENTS]:
        text = re.sub(r"\s+", " ", str(item or "").strip())[:_PACK_MAX_TEXT]
        if not text or text in seen:
            continue
        seen.add(text)
        out.append(text)
    return out


def _pack_from_text(text: str) -> tuple[dict[str, list[dict]], list[str]]:
    raw = str(text or "").strip()[:16000]
    if not raw:
        return {}, []
    label_to_category = {label: key for key, label in PROMPT_CATEGORIES}
    labels_pattern = "|".join(re.escape(label) for _key, label in PROMPT_CATEGORIES)
    matches = list(re.finditer(r"【\s*(" + labels_pattern + r"|补充)\s*】", raw))
    if matches:
        slots: dict[str, list[dict]] = {}
        supplements: list[str] = []

        def add_supplement(line: str) -> None:
            cleaned = line.strip()
            if cleaned:
                supplements.append(cleaned[:_PACK_MAX_TEXT])

        prefix = raw[:matches[0].start()].strip()
        if prefix:
            prefix_parts = _split_positive_prompt(prefix[:8000])
            if prefix_parts:
                for category, fragment in prefix_parts:
                    cleaned = fragment.strip()
                    if cleaned:
                        slots.setdefault(category, []).append({"text": cleaned[:_PACK_MAX_TEXT]})
            else:
                for line in prefix.splitlines():
                    add_supplement(line)
        for index, match in enumerate(matches):
            end = matches[index + 1].start() if index + 1 < len(matches) else len(raw)
            piece = raw[match.end():end].strip()
            if not piece:
                continue
            label = match.group(1)
            lines = [line.strip() for line in piece.splitlines() if line.strip()]
            if not lines:
                continue
            if label == "补充":
                for line in lines:
                    add_supplement(line)
                continue
            category = label_to_category[label]
            is_last = index == len(matches) - 1
            if not is_last:
                slots.setdefault(category, []).append({"text": " ".join(lines)[:_PACK_MAX_TEXT]})
            else:
                # 抽卡输出在最后一个分类块之后会追加固定补充词（无标记换行）。
                slots.setdefault(category, []).append({"text": lines[0][:_PACK_MAX_TEXT]})
                for extra in lines[1:]:
                    add_supplement(extra)
        if slots or supplements:
            return _normalize_pack_slots(slots), _normalize_pack_supplements(supplements)
    parts = _split_positive_prompt(raw[:8000])
    if parts:
        slots = {}
        for category, fragment in parts:
            text = fragment.strip()
            if text:
                slots.setdefault(category, []).append({"text": text[:_PACK_MAX_TEXT]})
        return _normalize_pack_slots(slots), []
    return {}, _normalize_pack_supplements([raw])


def _pack_store_json(slots: dict[str, list[dict]], supplements: list[str]) -> str:
    return json.dumps(
        {"schema": 1, "slots": slots, "supplements": supplements},
        ensure_ascii=False,
    )


def _pack_load(row: Any) -> tuple[dict[str, list[dict]], list[str]]:
    raw = row["slots_json"] if isinstance(row, sqlite3.Row) else row
    try:
        data = json.loads(raw or "{}")
    except (TypeError, ValueError):
        return {}, []
    if not isinstance(data, dict):
        return {}, []
    slots = _normalize_pack_slots(data.get("slots"))
    supplements = _normalize_pack_supplements(data.get("supplements"))
    return slots, supplements


def _pack_public(row: Any, viewer_owner: str | None = None) -> dict:
    slots, supplements = _pack_load(row)
    return {
        "id": row["id"],
        "name": row["name"],
        "description": row["description"] or "",
        "template": row["template"],
        "owner": _public_prompt_owner(row["owner"]),
        "shared": bool(row["shared"]),
        "disabled": bool(row["disabled"]),
        "created_at": row["created_at"],
        "updated_at": row["updated_at"],
        "slots": [
            {"category": key, "label": label, "items": slots[key]}
            for key, label in PROMPT_CATEGORIES
            if key in slots
        ],
        "supplements": supplements,
        "can_manage": viewer_owner is None or str(row["owner"] or "") == viewer_owner,
    }


def _pack_visible(row: sqlite3.Row | None, viewer_owner: str | None) -> bool:
    if row is None:
        return False
    if bool(row["disabled"]) and viewer_owner is not None:
        return False
    if viewer_owner is None:
        return True
    return bool(row["shared"]) or str(row["owner"] or "") == viewer_owner


def _get_prompt_pack(pid: str) -> sqlite3.Row | None:
    with closing(_connect()) as conn:
        return conn.execute("SELECT * FROM prompt_packs WHERE id=?", (pid,)).fetchone()


def _list_prompt_packs(viewer_owner: str | None = None, template: str | None = None) -> list[sqlite3.Row]:
    where: list[str] = []
    params: list[Any] = []
    if viewer_owner is not None:
        where.append("disabled=0")
        where.append("(shared=1 OR owner=?)")
        params.append(viewer_owner)
    if template:
        where.append("(template=? OR template IS NULL OR template='')")
        params.append(template)
    sql = "SELECT * FROM prompt_packs"
    if where:
        sql += " WHERE " + " AND ".join(where)
    sql += " ORDER BY updated_at DESC, created_at DESC"
    with closing(_connect()) as conn:
        return conn.execute(sql, tuple(params)).fetchall()


def _check_pack_template(access: dict, template: str) -> bool:
    if not template:
        return True
    if template in ("小黑盒", "图片反推"):
        return True
    if access["templates"] is not None:
        allowed_names = {
            item["name"] for item in _list_templates() if item["id"] in access["templates"]
        }
        return template in allowed_names
    return True


def _library_theme_options(viewer_owner: str | None) -> list[dict]:
    """按当前账号可见的正向提示词统计可用主题（无需先手动保存搭配包）。"""
    with closing(_connect()) as conn:
        rows = conn.execute(
            "SELECT category, text, kind, owner, shared, disabled, themes FROM prompts"
        ).fetchall()
    counts: dict[str, int] = {label: 0 for label in PROMPT_THEME_LABELS}
    categories: dict[str, set[str]] = {label: set() for label in PROMPT_THEME_LABELS}
    for row in rows:
        if bool(row["disabled"]) or _prompt_kind(row["kind"]) != "positive":
            continue
        if viewer_owner is not None:
            if not bool(row["shared"]) and str(row["owner"] or "") != viewer_owner:
                continue
        category = str(row["category"] or "")
        if category not in PROMPT_CATEGORY_KEYS or not str(row["text"] or "").strip():
            continue
        for theme in _prompt_themes(row["themes"]):
            if theme in counts:
                counts[theme] += 1
                categories[theme].add(category)
    options: list[dict] = []
    for label in PROMPT_THEME_LABELS:
        if counts[label] <= 0:
            continue
        options.append({
            "label": label,
            "count": counts[label],
            "categories": [
                cat_label for key, cat_label in PROMPT_CATEGORIES
                if key in categories[label]
            ],
        })
    return options


def _library_theme_slots(viewer_owner: str | None, theme: str) -> dict[str, list[dict]]:
    """把词库里带指定主题的正向片段按九大分类聚成候选项。"""
    slots: dict[str, list[dict]] = {}
    with closing(_connect()) as conn:
        rows = conn.execute(
            "SELECT id, text, kind, owner, shared, disabled, category, themes FROM prompts"
        ).fetchall()
    for row in rows:
        if bool(row["disabled"]) or _prompt_kind(row["kind"]) != "positive":
            continue
        if viewer_owner is not None:
            if not bool(row["shared"]) and str(row["owner"] or "") != viewer_owner:
                continue
        category = str(row["category"] or "")
        if category not in PROMPT_CATEGORY_KEYS:
            continue
        text = str(row["text"] or "").strip()
        if not text or theme not in _prompt_themes(row["themes"]):
            continue
        slots.setdefault(category, []).append({"id": str(row["id"]), "text": text[:_PACK_MAX_TEXT]})
    return slots


def _pick_draw_items(slots: dict[str, list[dict]], exclude: set[str]) -> list[dict]:
    picked_items: list[dict] = []
    for key, label in PROMPT_CATEGORIES:
        choices = slots.get(key) or []
        if not choices:
            continue
        pool = [item for item in choices if item["text"] not in exclude] or choices
        item = random.choice(pool)
        picked = {"category": key, "label": label, "text": item["text"]}
        if item.get("id"):
            picked["id"] = item["id"]
        picked_items.append(picked)
    return picked_items


_PROMPT_DEDUPE_RE = re.compile(
    r"[\s\u3000，,。.、；;：:！!？?·・…\-—_/\\|~`'\"“”‘’（）()【】\[\]{}<>《》]+"
)


def _prompt_dedupe_key(text: Any) -> str:
    raw = unicodedata.normalize("NFKC", str(text or "")).lower()
    return _PROMPT_DEDUPE_RE.sub("", raw)


def _prompt_dedupe_map(
    conn: sqlite3.Connection,
    scope: str,
    kind: str,
    exclude_id: str | None = None,
) -> dict[str, str]:
    """目标作用域内同一 kind 的规范化正文 -> 已有提示词 id。

    共享词只在 shared 作用域查重；私有词只在同一 owner 作用域查重，
    不能拿其他账号的私有词或共享词误挡自己（唯一索引同样按 dedupe_scope 隔离）。
    """
    rows = conn.execute(
        "SELECT id, text, owner, shared FROM prompts WHERE kind=?",
        (kind,),
    ).fetchall()
    mapping: dict[str, str] = {}
    for row in rows:
        rid = str(row["id"] or "")
        if exclude_id and rid == exclude_id:
            continue
        if _prompt_dedupe_scope(row["owner"], bool(row["shared"])) != scope:
            continue
        key = _prompt_dedupe_key(row["text"])
        if key:
            mapping.setdefault(key, rid)
    return mapping


def _dedupe_prompts(owner: str | None = None) -> int:
    """清掉当前范围内同一作用域内规范化正文完全相同的提示词，保留最早一条。

    去重键必须带上 dedupe_scope：不同账号的私有词、或私有词与共享词允许同文共存，
    不能因为管理员执行全局清理 / 重启 / 恢复备份就把别人的私有词删掉。
    """
    with closing(_connect()) as conn:
        rows = conn.execute(
            f"SELECT {_PROMPT_COLUMNS} FROM prompts ORDER BY shared DESC, created_at ASC, id ASC"
        ).fetchall()
        seen: set[tuple[str, str, str]] = set()
        removed = 0
        for row in rows:
            if owner is not None:
                row_owner = str(row["owner"] or "")
                if not bool(row["shared"]) and (not row_owner or row_owner != owner):
                    continue
            kind = _prompt_kind(row["kind"])
            key = _prompt_dedupe_key(row["text"])
            if not key:
                continue
            ident = (kind, key, _prompt_dedupe_scope(row["owner"], bool(row["shared"])))
            if ident in seen:
                # 普通账号只能清理自己的提示词，不能借去重删除共享或他人的记录。
                if owner is not None and (
                    bool(row["shared"]) or str(row["owner"] or "") != owner
                ):
                    continue
                conn.execute("DELETE FROM prompts WHERE id=?", (row["id"],))
                removed += 1
            else:
                seen.add(ident)
        if removed:
            conn.commit()
            LOGGER.info("workbench: 提示词去重清理了 %s 条重复项", removed)
    return removed


def _save_prompt(
    text: str,
    label: str | None,
    template: str | None = None,
    owner: str = "",
    kind: str = "positive",
    shared: bool = False,
    category_fragments: list[tuple[str, str]] | None = None,
    disabled: bool = False,
) -> dict:
    """保存提示词；按目标 dedupe_scope 规范化查重，重复片段自动跳过。

    category_fragments 是调用方（如 Ollama 图片反推）已按九大分类整理好的
    (分类 key, 片段正文)，传入时不再走自动拆分与重新分类。
    返回 {"id": 首条/命中的已有 id, "saved": 新增条数, "skipped": 跳过重复条数, "duplicate": 是否全部重复}。
    """
    now = time.time()
    stored_text = text[:8000]
    normalized_kind = _prompt_kind(kind)
    owner_value = str(owner or "").strip() or None
    template_value = str(template or "").strip()[:60] or None
    if normalized_kind == "positive":
        if category_fragments is not None:
            order = {key: index for index, (key, _label) in enumerate(PROMPT_CATEGORIES)}
            fragments = []
            for raw_category, raw_fragment in category_fragments:
                category = str(raw_category or "").strip().lower()
                fragment = str(raw_fragment or "").strip()
                if category in PROMPT_CATEGORY_KEYS and fragment:
                    fragments.append((category, fragment[:8000]))
            fragments.sort(key=lambda item: order.get(item[0], len(order)))
        else:
            # 仅保存能归入 9 个分类的片段；无法归类的片段直接跳过，不再建「其他」分类。
            fragments = _split_positive_prompt(stored_text)
    else:
        fragments = [("", stored_text)]
    scope = _prompt_dedupe_scope(owner_value, shared)
    with closing(_connect()) as conn:
        # 写锁包住查重与插入，项目并发请求不会各自查到“不存在”再各插一份。
        conn.execute("BEGIN IMMEDIATE")
        inserted: list[str] = []
        duplicate_id: str | None = None
        skipped = 0
        try:
            dedupe_map = _prompt_dedupe_map(conn, scope, normalized_kind)
            for index, (category, fragment) in enumerate(fragments):
                if not str(fragment or "").strip():
                    continue
                key = _prompt_dedupe_key(fragment)
                existing = dedupe_map.get(key) if key else None
                if existing:
                    skipped += 1
                    duplicate_id = duplicate_id or existing
                    continue
                pid = uuid.uuid4().hex[:12]
                label_value = _fragment_label(label, category) if normalized_kind == "positive" else ((label or "")[:60] or None)
                try:
                    conn.execute(
                        "INSERT INTO prompts(id, text, label, kind, template, owner, shared, disabled,"
                        " created_at, updated_at, category, parent_id, dedupe_key, dedupe_scope)"
                        " VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                        (
                            pid,
                            str(fragment)[:8000],
                            label_value,
                            normalized_kind,
                            template_value,
                            owner_value,
                            1 if shared else 0,
                            1 if disabled else 0,
                            now + index * 0.000001,
                            now,
                            category if normalized_kind == "positive" else "",
                            None,
                            key or None,
                            scope,
                        ),
                    )
                except sqlite3.IntegrityError:
                    existing_row = conn.execute(
                        "SELECT id FROM prompts WHERE kind=? AND dedupe_key=? AND dedupe_scope=?",
                        (normalized_kind, key, scope),
                    ).fetchone()
                    skipped += 1
                    if existing_row is not None:
                        duplicate_id = duplicate_id or str(existing_row["id"])
                    continue
                inserted.append(pid)
                if key:
                    dedupe_map[key] = pid
            conn.commit()
        except Exception:
            conn.rollback()
            raise
    first_id = inserted[0] if inserted else (duplicate_id or "")
    return {
        "id": first_id,
        "saved": len(inserted),
        "skipped": skipped,
        "duplicate": not inserted and skipped > 0,
        "inserted_ids": inserted,
    }


def _update_prompt(pid: str, fields: dict, theme_ids: list[str] | None = None) -> dict | None:
    """只改白名单里的字段；正向修改正文/类型时自动重新拆分分类片段。

    查重与写入在同一个 BEGIN IMMEDIATE 事务内完成，避免并发/查重后写入竞态。
    """
    with closing(_connect()) as conn:
        conn.execute("BEGIN IMMEDIATE")
        try:
            row = conn.execute("SELECT * FROM prompts WHERE id=?", (pid,)).fetchone()
            if row is None:
                conn.rollback()
                return None
            old_kind = _prompt_kind(row["kind"])
            new_kind = _prompt_kind(fields.get("kind", row["kind"])) if "kind" in fields else old_kind
            old_text = str(row["text"] or "")
            new_text = str(fields.get("text") or "").strip() if "text" in fields else old_text
            label = fields["label"] if "label" in fields else row["label"]
            old_shared = bool(row["shared"])
            shared = bool(_as_flag(fields["shared"])) if "shared" in fields else old_shared
            scope = _prompt_dedupe_scope(row["owner"], shared)
            now = time.time()
            requested_category = str(fields.get("category") or "").strip().lower() if "category" in fields else ""
            if requested_category and requested_category not in PROMPT_CATEGORY_KEYS:
                conn.rollback()
                return None
            if requested_category and new_kind != "positive":
                conn.rollback()
                return None
            disabled = bool(_as_flag(fields["disabled"])) if "disabled" in fields else bool(row["disabled"])
            unlock_category = new_kind == "positive" and "category" in fields and not requested_category
            needs_split = new_kind == "positive" and (
                old_kind != "positive"
                or ("text" in fields and new_text != old_text)
                or unlock_category
            )
            fragments: list[tuple[str, str]] | None = None
            if needs_split:
                fragments = _split_positive_prompt(new_text)
                if not fragments:
                    conn.rollback()
                    return None
            text_or_kind_changed = ("text" in fields and new_text != old_text) or new_kind != old_kind
            shared_changed = shared != old_shared
            if text_or_kind_changed:
                check_fragments = (
                    fragments
                    if fragments is not None
                    else (_split_positive_prompt(new_text) if new_kind == "positive" else [("", new_text)])
                )
                if new_kind == "positive" and not check_fragments:
                    conn.rollback()
                    return None
                existing = _prompt_dedupe_map(conn, scope, new_kind, exclude_id=pid)
                for _category, fragment in check_fragments:
                    key = _prompt_dedupe_key(fragment)
                    if key and key in existing:
                        raise PromptDuplicateError(existing[key])
            elif shared_changed and shared:
                # 仅改为共享时按共享作用域查重，不能被别人同文的私有词挡住。
                key = _prompt_dedupe_key(new_text)
                if key:
                    existing_row = conn.execute(
                        "SELECT id FROM prompts WHERE shared=1 AND kind=? AND dedupe_key=?"
                        " AND dedupe_scope='shared' AND id<>?",
                        (new_kind, key, pid),
                    ).fetchone()
                    if existing_row is not None:
                        raise PromptDuplicateError(str(existing_row["id"]))
            elif shared_changed:
                # 仅取消共享时按自己的私有作用域查重，避免撞同账号已有的私有词。
                key = _prompt_dedupe_key(new_text)
                if key:
                    existing_row = conn.execute(
                        "SELECT id FROM prompts WHERE shared=0 AND kind=? AND dedupe_key=?"
                        " AND dedupe_scope=? AND id<>?",
                        (new_kind, key, scope, pid),
                    ).fetchone()
                    if existing_row is not None:
                        raise PromptDuplicateError(str(existing_row["id"]))
            if needs_split:
                assert fragments is not None
                first_category, first_text = fragments[0]
                conn.execute(
                    "UPDATE prompts SET text=?, label=?, kind='positive', shared=?, disabled=?, updated_at=?,"
                    " category=?, parent_id=NULL, dedupe_key=?, dedupe_scope=?,"
                    " themes='[]', themed_at=0, category_locked=0 WHERE id=?",
                    (
                        first_text[:8000],
                        _fragment_label(label, first_category),
                        1 if shared else 0,
                        1 if disabled else 0,
                        now,
                        first_category,
                        _prompt_dedupe_key(first_text) or None,
                        scope,
                        pid,
                    ),
                )
                if theme_ids is not None:
                    theme_ids.append(pid)
                for index, (category, fragment) in enumerate(fragments[1:], start=1):
                    new_pid = uuid.uuid4().hex[:12]
                    conn.execute(
                        "INSERT INTO prompts(id, text, label, kind, template, owner, shared, disabled,"
                        " created_at, updated_at, category, parent_id, dedupe_key, dedupe_scope,"
                        " themes, themed_at)"
                        " VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                        (
                            new_pid,
                            fragment[:8000],
                            _fragment_label(label, category),
                            "positive",
                            row["template"],
                            row["owner"],
                            1 if shared else 0,
                            1 if disabled else 0,
                            now + index * 0.000001,
                            now,
                            category,
                            None,
                            _prompt_dedupe_key(fragment) or None,
                            scope,
                            "[]",
                            0,
                        ),
                    )
                    if theme_ids is not None:
                        theme_ids.append(new_pid)
                conn.commit()
            else:
                sets: list[str] = []
                params: list = []
                if "text" in fields:
                    sets.append("text=?")
                    params.append(new_text[:8000])
                if "label" in fields:
                    sets.append("label=?")
                    params.append((str(fields.get("label") or "").strip())[:60] or None)
                if "kind" in fields:
                    sets.append("kind=?")
                    params.append(new_kind)
                if "shared" in fields:
                    sets.append("shared=?")
                    params.append(1 if shared else 0)
                if "disabled" in fields:
                    sets.append("disabled=?")
                    params.append(1 if _as_flag(fields.get("disabled")) else 0)
                if requested_category and new_kind == "positive" and not text_or_kind_changed:
                    sets.append("category=?")
                    params.append(requested_category)
                    sets.append("category_locked=1")
                    sets.append("label=?")
                    params.append(_fragment_label(label, requested_category))
                if new_kind != "positive":
                    sets.append("category=''")
                    sets.append("category_locked=0")
                if text_or_kind_changed or shared_changed:
                    sets.append("dedupe_key=?")
                    params.append(_prompt_dedupe_key(new_text) or None)
                    sets.append("dedupe_scope=?")
                    params.append(scope)
                if text_or_kind_changed:
                    sets.append("themes='[]'")
                    sets.append("themed_at=0")
                    if theme_ids is not None:
                        theme_ids.append(pid)
                if sets:
                    sets.append("updated_at=?")
                    params.append(now)
                    params.append(pid)
                    cur = conn.execute(f"UPDATE prompts SET {', '.join(sets)} WHERE id=?", tuple(params))
                    if cur.rowcount <= 0:
                        conn.rollback()
                        return None
                conn.commit()
        except PromptDuplicateError:
            conn.rollback()
            raise
        except sqlite3.IntegrityError:
            conn.rollback()
            raise PromptDuplicateError("")
        except Exception:
            conn.rollback()
            raise
    return _get_prompt(pid)
def _delete_prompt(pid: str, owner: str | None = None) -> bool:
    with closing(_connect()) as conn:
        if owner is None:
            cur = conn.execute("DELETE FROM prompts WHERE id=?", (pid,))
        else:
            cur = conn.execute("DELETE FROM prompts WHERE id=? AND owner=?", (pid, owner))
        conn.commit()
        return cur.rowcount > 0


def _reclassify_prompt_fragments(conn: sqlite3.Connection) -> bool:
    """按当前分类规则重组已入库的正向片段：保留首段 id，其余分类生成新片段。"""
    rows = conn.execute(
        f"SELECT {_PROMPT_COLUMNS} FROM prompts"
        " WHERE kind='positive' ORDER BY created_at ASC, id ASC"
    ).fetchall()
    changed = False
    for row in rows:
        category = str(row["category"] or "")
        if category not in PROMPT_CATEGORY_KEYS:
            continue
        if "category_locked" in row.keys() and bool(row["category_locked"]):
            # 用户手动纠正过分类的片段，自动重分类不得覆盖。
            continue
        text = str(row["text"] or "")
        parts = _split_positive_prompt(text)
        if not parts:
            # 无法按新规则拆分的旧片段保留原文与原分类，绝不因重分类丢数据。
            continue
        pid = str(row["id"])
        scope = _prompt_dedupe_scope(row["owner"], bool(row["shared"]))
        first_category, first_text = parts[0]
        first_label = _fragment_label(row["label"], first_category)
        first_key = _prompt_dedupe_key(first_text) or None
        has_extra = len(parts) > 1
        conflict = None
        if first_key:
            conflict = conn.execute(
                "SELECT id FROM prompts WHERE kind='positive' AND dedupe_key=?"
                " AND dedupe_scope=? AND id<>?",
                (first_key, scope, pid),
            ).fetchone()
        if conflict is not None:
            # 拆分后的首段与同作用域已有片段同文：保留已有行、补建其余片段后删除当前重复行，
            # 避免重分类启动迁移撞唯一索引导致整个插件导入失败。
            conn.execute("DELETE FROM prompts WHERE id=?", (pid,))
            changed = True
        elif (
            has_extra
            or first_category != category
            or first_text != text
            or first_label != str(row["label"] or "")
        ):
            conn.execute(
                "UPDATE prompts SET text=?, label=?, category=?, dedupe_key=?, dedupe_scope=?,"
                " themes='[]', themed_at=0 WHERE id=?",
                (
                    first_text[:8000],
                    first_label[:60],
                    first_category,
                    first_key,
                    scope,
                    pid,
                ),
            )
            changed = True
        base_time = float(row["created_at"] or time.time())
        for index, (part_category, part_text) in enumerate(parts[1:], start=1):
            cur = conn.execute(
                "INSERT OR IGNORE INTO prompts(id, text, label, kind, template, owner, shared, disabled,"
                " created_at, updated_at, category, parent_id, dedupe_key, dedupe_scope)"
                " VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                (
                    uuid.uuid4().hex[:12],
                    part_text[:8000],
                    _fragment_label(row["label"], part_category)[:60],
                    "positive",
                    row["template"],
                    row["owner"],
                    row["shared"],
                    row["disabled"],
                    base_time + index * 0.000001,
                    row["updated_at"] or base_time,
                    part_category,
                    None,
                    _prompt_dedupe_key(part_text) or None,
                    scope,
                ),
            )
            if cur.rowcount > 0:
                changed = True
    return changed
def _backfill_prompt_categories(force: bool = False) -> None:
    """把旧版完整正向提示词迁移为分类片段；无法归类的旧行保留不删。幂等且只跑一次。"""
    with closing(_connect()) as conn:
        changed = False
        backfill_needed = force or _meta_get(conn, "prompt_backfill_version") != "2"
        if backfill_needed:
            rows = conn.execute(
                "SELECT id, text, label, kind, template, owner, shared, disabled, created_at, updated_at,"
                " category, parent_id FROM prompts"
            ).fetchall()
            by_id = {str(row["id"]): row for row in rows}
            children_by_parent: dict[str, list[sqlite3.Row]] = {}
            for row in rows:
                parent_id = str(row["parent_id"] or "")
                if parent_id:
                    children_by_parent.setdefault(parent_id, []).append(row)
            valid_children_by_parent: dict[str, list[sqlite3.Row]] = {}
            for parent_id, children in children_by_parent.items():
                valid_children = []
                for child in children:
                    child_id = str(child["id"])
                    if _prompt_kind(child["kind"]) == "positive" and str(child["category"] or "") in PROMPT_CATEGORY_KEYS:
                        valid_children.append(child)
                        parent = by_id.get(parent_id)
                        new_label = _fragment_label(
                            parent["label"] if parent is not None else child["label"],
                            child["category"],
                        )
                        conn.execute(
                            "UPDATE prompts SET parent_id=NULL, label=? WHERE id=?",
                            (new_label, child_id),
                        )
                    else:
                        conn.execute("UPDATE prompts SET parent_id=NULL WHERE id=?", (child_id,))
                    changed = True
                if valid_children:
                    valid_children_by_parent[parent_id] = valid_children
            for row in rows:
                pid = str(row["id"])
                kind = _prompt_kind(row["kind"])
                if kind == "negative":
                    if row["category"] or str(row["parent_id"] or ""):
                        conn.execute("UPDATE prompts SET category='', parent_id=NULL WHERE id=?", (pid,))
                        changed = True
                    continue
                category = str(row["category"] or "")
                if category in PROMPT_CATEGORY_KEYS:
                    if str(row["parent_id"] or ""):
                        conn.execute("UPDATE prompts SET parent_id=NULL WHERE id=?", (pid,))
                        changed = True
                    continue
                if pid in valid_children_by_parent:
                    # 上一版已拆好的有效片段直接保留，完整父行不再保留。
                    conn.execute("DELETE FROM prompts WHERE id=?", (pid,))
                    changed = True
                    continue
                # 旧版完整正向提示词：只在新片段确实写入后才删除原行；完全无法归类的旧数据保留。
                text = str(row["text"] or "").strip()
                inserted = (
                    _insert_prompt_fragments(
                        conn,
                        text,
                        row["label"],
                        row["template"],
                        row["owner"] or "",
                        bool(row["shared"]),
                        float(row["created_at"] or time.time()),
                        disabled=bool(row["disabled"]),
                    )
                    if text
                    else []
                )
                if inserted:
                    conn.execute("DELETE FROM prompts WHERE id=?", (pid,))
                    changed = True
            _meta_set(conn, "prompt_backfill_version", "2")
            changed = True
        if _meta_get(conn, "prompt_classifier_version") != str(_PROMPT_CLASSIFIER_VERSION):
            if _reclassify_prompt_fragments(conn):
                LOGGER.info(
                    "workbench: reclassified prompt fragments with classifier v%s",
                    _PROMPT_CLASSIFIER_VERSION,
                )
                changed = True
            _meta_set(conn, "prompt_classifier_version", str(_PROMPT_CLASSIFIER_VERSION))
            changed = True
        if changed:
            conn.commit()


def _migrate_prompt_dedupe_keys() -> None:
    """补齐历史提示词的规范化查重列并建立作用域唯一索引（幂等）。"""
    with closing(_connect()) as conn:
        conn.execute("BEGIN IMMEDIATE")
        try:
            rows = conn.execute(
                "SELECT id, text, owner, shared, kind, dedupe_key, dedupe_scope FROM prompts"
            ).fetchall()
            for row in rows:
                key = _prompt_dedupe_key(row["text"]) or None
                scope = _prompt_dedupe_scope(row["owner"], bool(row["shared"]))
                if key != row["dedupe_key"] or scope != row["dedupe_scope"]:
                    conn.execute(
                        "UPDATE prompts SET dedupe_key=?, dedupe_scope=? WHERE id=?",
                        (key, scope, row["id"]),
                    )
            try:
                conn.execute(
                    "CREATE UNIQUE INDEX IF NOT EXISTS idx_prompts_dedupe"
                    " ON prompts(kind, dedupe_key, dedupe_scope)"
                    " WHERE dedupe_key IS NOT NULL AND dedupe_key<>''"
                )
            except sqlite3.IntegrityError:
                # 万一同作用域仍有重复：保留共享优先、最早的一条，其余清理后再建索引。
                all_rows = conn.execute(
                    "SELECT id, kind, dedupe_key, dedupe_scope, shared, created_at"
                    " FROM prompts WHERE dedupe_key IS NOT NULL AND dedupe_key<>''"
                    " ORDER BY shared DESC, created_at ASC, id ASC"
                ).fetchall()
                seen: set[tuple[str, str, str]] = set()
                for item in all_rows:
                    ident = (str(item["kind"]), str(item["dedupe_key"]), str(item["dedupe_scope"]))
                    if ident in seen:
                        conn.execute("DELETE FROM prompts WHERE id=?", (item["id"],))
                    else:
                        seen.add(ident)
                conn.execute(
                    "CREATE UNIQUE INDEX IF NOT EXISTS idx_prompts_dedupe"
                    " ON prompts(kind, dedupe_key, dedupe_scope)"
                    " WHERE dedupe_key IS NOT NULL AND dedupe_key<>''"
                )
            conn.commit()
        except Exception:
            conn.rollback()
            raise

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
        if isinstance(value, bool) or value is None:
            raise ValueError(f"{label}：需要数值")
        try:
            if spec.get("integer"):
                if isinstance(value, int):
                    num = value
                else:
                    num = int(float(value))
            else:
                num = float(value)
        except (TypeError, ValueError, OverflowError):
            raise ValueError(f"{label}：需要数值")
        if isinstance(num, float) and not math.isfinite(num):
            raise ValueError(f"{label}：需要数值")
        lo, hi = spec.get("min"), spec.get("max")
        if lo is not None and num < lo:
            num = lo
        if hi is not None and num > hi:
            num = hi
        return num

    if kind == "bool":
        if isinstance(value, bool):
            return value
        if isinstance(value, (int, float)):
            return bool(value)
        if isinstance(value, str):
            text = value.strip().lower()
            if text in ("true", "1", "yes", "on", "是"):
                return True
            if text in ("false", "0", "no", "off", "否", ""):
                return False
        raise ValueError(f"{label}：需要开关值")

    if kind == "select":
        options = spec.get("options") or []
        if options:
            if value in options:
                return value
            for option in options:
                if str(option) == str(value):
                    return option
            raise ValueError(f"{label}：不在可选项里")
        return value

    if kind == "image":
        if not isinstance(value, str) or not value.strip():
            raise ValueError(f"{label}：请先上传图片")
        if _safe_path_component(value) is None:
            raise ValueError(f"{label}：文件名非法")
        if os.path.splitext(value.strip())[1].lower() not in _IMAGE_EXTENSIONS:
            raise ValueError(f"{label}：只支持图片文件")
        return value

    return str(value)


def _spec_is_random(spec: dict) -> bool:
    """数值参数是否属于随机种子：显式 random 优先，旧模板缺字段时按 seed 命名兼容。"""
    if spec.get("type") != "number":
        return False
    if "random" in spec and spec.get("random") is not None:
        return bool(spec.get("random"))
    text = f"{spec.get('key') or ''} {spec.get('input') or ''}".lower()
    return "seed" in text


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
    specs: list[dict],
    values: dict,
    used_seeds: set[int],
    vary_seed: bool = False,
    random_seed_keys: set[str] | None = None,
) -> dict:
    """算一批生成用的参数。

    种子类参数：
    - 客户端显式传了 random_seeds 列表时，只有列表里的 key 随机；其他明确传值的种子原样保留
      （即使值恰好等于模板默认值，也绝不再误判成“用户没改”）。
    - 未传 random_seeds 的旧客户端仍按旧规则兼容：没填 / 等于模板默认值 / vary_seed 时随机。
    - 同一批里不重复，避免 ComfyUI 命中缓存把同一张图返回给每一条 batch。
    """
    item = dict(values)
    explicit_random = random_seed_keys is not None
    for spec in specs:
        if not _spec_is_random(spec):
            continue
        key = spec.get("key") or f"{spec.get('node')}.{spec.get('input')}"
        raw = item.get(key)
        if vary_seed:
            should_random = True
        elif explicit_random:
            if key in random_seed_keys:
                should_random = True
            elif raw in (None, ""):
                should_random = True
            else:
                should_random = False
        else:
            should_random = raw in (None, "") or _is_default_value(spec, raw)
        if not should_random:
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


def _final_run_status(items: list, cancelled_by_user: bool = False) -> str:
    statuses = [
        str(item.get("status") or "")
        for item in items
        if isinstance(item, dict)
    ]
    if not statuses:
        return "error"
    if all(s == "done" for s in statuses):
        return "done"
    if all(s == "cancelled" for s in statuses):
        return "cancelled"
    if any(s == "done" for s in statuses):
        return "partial"
    if any(s in ("error", "timeout") for s in statuses):
        return "error"
    if all(s in ("cancelled", "queued") for s in statuses):
        return "cancelled"
    return "partial"


def _finalize_cancelled_items(items: list) -> None:
    """用户取消后，所有尚未进入终态的项（含还没提交的 queued）统一记为 cancelled。"""
    for item in items:
        if not isinstance(item, dict):
            continue
        if item.get("status") in ("queued", "running"):
            item["status"] = "cancelled"
            item["error"] = item.get("error") or "已取消"


def _apply_params(prompt: dict, specs: list[dict], values: dict) -> dict:
    for spec in specs:
        key = spec.get("key") or f"{spec.get('node')}.{spec.get('input')}"
        node_id = str(spec.get("node"))
        input_name = spec.get("input")

        if key in values and values[key] is not None and (values[key] != "" or spec.get("type") == "text"):
            raw = values[key]
        elif _spec_is_random(spec):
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
    """普通账号可改提示词、参考图和随机种子（含固定种子），其余参数用模板默认值。"""
    editable = {
        spec.get("key") or f"{spec.get('node')}.{spec.get('input')}"
        for spec in specs
        if spec.get("type") in ("text", "image") or _spec_is_random(spec)
    }
    return {key: value for key, value in values.items() if key in editable}


async def _submit(session: aiohttp.ClientSession, prompt: dict) -> str:
    async with session.post(f"{_base_url()}/prompt", json={"prompt": prompt, "client_id": WORKBENCH_CLIENT_ID}) as resp:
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
    - 文件名里永远带时间戳，**删图之后再生成不会复用旧名字**（旧代码只对个别工作流做了特殊前缀，
      其他工作流删图后序号从 00001 重来，客户端的图片缓存就指向了历史图）；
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
_RUN_LOCKS: dict[str, asyncio.Lock] = {}


def _run_lock(run_id: str) -> asyncio.Lock:
    lock = _RUN_LOCKS.get(run_id)
    if lock is None:
        lock = asyncio.Lock()
        _RUN_LOCKS[run_id] = lock
        if len(_RUN_LOCKS) > 512:
            for key, item in list(_RUN_LOCKS.items()):
                if key != run_id and not item.locked():
                    _RUN_LOCKS.pop(key, None)
    return lock


def _cancel_runs_for_owner(owner: str | None) -> None:
    """账号/设备被撤销或停用时，把其仍在排队的 run 全标记为待取消。"""
    if not owner:
        return
    try:
        with closing(_connect()) as conn:
            rows = conn.execute(
                "SELECT id FROM runs WHERE owner=? AND status IN ('queued','running')", (owner,)
            ).fetchall()
        for row in rows:
            _CANCEL_RUNS.add(row["id"])
    except Exception:  # noqa: BLE001
        LOGGER.debug("workbench: cancel owner runs failed owner=%s", owner, exc_info=True)


def _owner_can_run(owner: str, template_id: str) -> bool:
    """轮询/提交前复核执行账号仍有权限（禁停用、删号、回收模板）。"""
    owner = owner or ""
    if not owner:
        return True  # 本机直连管理员/历史本机 run
    if owner.startswith("acct:"):
        row = _account_row_by_id(owner[5:])
        if row is None or row["disabled"]:
            return False
        return _template_allowed(_access_from_account(row), template_id)
    return False


async def _cancel_core_prompts(session: aiohttp.ClientSession, prompt_ids: list[str]) -> None:
    """按 prompt_id 取消 ComfyUI 任务：只对仍在 running 的本 run prompt 发定向 interrupt，
    绝不再发全局 /interrupt（避免竞态打断刚接手的别的用户的队列任务）。"""
    ids = [str(pid) for pid in dict.fromkeys(prompt_ids) if pid]
    if not ids:
        return
    running: set[str] = set()
    try:
        async with session.get(f"{_base_url()}/queue") as resp:
            queue = await resp.json()
        running = {str(entry[1]) for entry in queue.get("queue_running") or [] if len(entry) > 1}
    except Exception:  # noqa: BLE001 - 队列读不到就只尝试删除等待项
        LOGGER.exception("workbench: read queue failed")
    for pid in ids:
        if pid not in running:
            continue
        try:
            async with session.post(f"{_base_url()}/interrupt", json={"prompt_id": pid}) as resp:
                await resp.read()
        except Exception:  # noqa: BLE001
            LOGGER.exception("workbench: prompt interrupt failed pid=%s", pid)
    waiting = [pid for pid in ids if pid not in running]
    if waiting:
        try:
            async with session.post(f"{_base_url()}/queue", json={"delete": waiting}) as resp:
                await resp.read()
        except Exception:  # noqa: BLE001
            LOGGER.exception("workbench: queue delete failed")


async def _queue_prompt_ids(session: aiohttp.ClientSession) -> set[str] | None:
    """读取 ComfyUI 当前排队/执行中的 prompt_id；失败返回 None，调用方不要误判。"""
    try:
        async with session.get(f"{_base_url()}/queue") as resp:
            if resp.status != 200:
                return None
            queue = await resp.json()
    except Exception:  # noqa: BLE001 - 队列接口偶发失败时继续按 history 轮询
        return None
    ids: set[str] = set()
    for key in ("queue_running", "queue_pending"):
        for entry in queue.get(key) or []:
            if isinstance(entry, (list, tuple)) and len(entry) > 1:
                ids.add(str(entry[1]))
    return ids


async def _run_batch(
    run_id: str,
    template: dict,
    values: dict,
    batch: int,
    vary_seed: bool = False,
    owner: str = "",
    random_seed_keys: set[str] | None = None,
) -> None:
    template_id = str(template.get("id") or "")
    items: list[dict] = [
        {"index": i, "status": "queued", "prompt_id": None, "images": [], "error": None}
        for i in range(batch)
    ]
    final_status = "error"
    used_seeds: set[int] = set()
    LOGGER.info("workbench: run %s batch=%s vary_seed=%s", run_id, batch, vary_seed)

    try:
        base_prompt = json.loads(template["prompt_json"])
        if not isinstance(base_prompt, dict) or not base_prompt:
            raise ValueError("模板工作流数据损坏")
        manifest = json.loads(template["manifest_json"])
        if not isinstance(manifest, dict):
            raise ValueError("模板参数清单损坏")
        specs = manifest.get("params") or []
        if not isinstance(specs, list):
            raise ValueError("模板参数清单损坏")
        timeout = aiohttp.ClientTimeout(total=None, connect=10, sock_read=120)
        async with aiohttp.ClientSession(timeout=timeout) as session:
            for i in range(batch):
                # 与取消接口使用同一把 per-run 锁：取消请求拿锁时会看到所有已提交的 prompt_id
                async with _run_lock(run_id):
                    if not _owner_can_run(owner, template_id):
                        _CANCEL_RUNS.add(run_id)
                    if run_id in _CANCEL_RUNS:
                        break
                    prompt = copy.deepcopy(base_prompt)
                    item_values = _values_for_item(
                        specs, values, used_seeds, vary_seed, random_seed_keys
                    )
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
                        prompt_id = await _submit(session, prompt)
                        items[i]["prompt_id"] = prompt_id
                        items[i]["status"] = "running"
                        _progress_register(prompt_id, prompt)
                    except Exception as exc:  # noqa: BLE001
                        items[i].update(status="error", error=str(exc))
                    _update_run(run_id, "running", items)

            pending = [item for item in items if item["status"] == "running"]
            deadline = time.time() + RUN_TIMEOUT
            missing_polls: dict[str, int] = {}
            last_snapshot = json.dumps(items, ensure_ascii=False, sort_keys=True)
            while pending and time.time() < deadline:
                if not _owner_can_run(owner, template_id):
                    _CANCEL_RUNS.add(run_id)
                if run_id in _CANCEL_RUNS:
                    await _cancel_core_prompts(session, [item.get("prompt_id") for item in pending])
                    for item in pending:
                        item["status"] = "cancelled"
                        item["error"] = "已取消"
                    pending.clear()
                    break
                queue_ids = await _queue_prompt_ids(session)
                for item in list(pending):
                    prompt_id = str(item.get("prompt_id") or "")
                    try:
                        history = await _history(session, prompt_id)
                    except Exception:  # noqa: BLE001 - 单次轮询失败不应中断整批任务
                        LOGGER.debug("workbench: poll history failed pid=%s", prompt_id, exc_info=True)
                        continue
                    if not history:
                        # prompt 已从 ComfyUI 队列中消失但也没有 history：通常是任务被外部
                        # 删除/中断；连续几次仍查不到就直接失败，避免挂到 30 分钟超时。
                        if queue_ids is not None and prompt_id not in queue_ids:
                            polls = missing_polls.get(prompt_id, 0) + 1
                            missing_polls[prompt_id] = polls
                            if polls >= 5:
                                item["status"] = "error"
                                item["error"] = "任务已从 ComfyUI 队列中移除"
                                pending.remove(item)
                        else:
                            missing_polls.pop(prompt_id, None)
                        continue
                    missing_polls.pop(prompt_id, None)
                    status = history.get("status") or {}
                    if status.get("status_str") == "error":
                        item["status"] = "error"
                        item["error"] = _history_error(history)
                        pending.remove(item)
                    elif status.get("completed"):
                        item["status"] = "done"
                        item["images"] = _extract_images(history)
                        pending.remove(item)
                snapshot = json.dumps(items, ensure_ascii=False, sort_keys=True)
                if snapshot != last_snapshot:
                    _update_run(run_id, "running", items)
                    last_snapshot = snapshot
                await asyncio.sleep(POLL_INTERVAL)

            if pending:
                # 超时后必须取消仍在 ComfyUI 队列/执行中的任务，不能只改数据库状态。
                timeout_ids = [str(item.get("prompt_id")) for item in pending if item.get("prompt_id")]
                if timeout_ids:
                    await _cancel_core_prompts(session, timeout_ids)
                for item in pending:
                    item["status"] = "timeout"
                    item["error"] = "超时未完成"
                pending.clear()

        cancelled_by_user = run_id in _CANCEL_RUNS
        if cancelled_by_user:
            _finalize_cancelled_items(items)
        final_status = _final_run_status(items, cancelled_by_user=cancelled_by_user)
    except Exception as exc:  # noqa: BLE001
        LOGGER.exception("workbench run failed")
        final_status = "error"
        message = str(exc) or "执行失败"
        for item in items:
            if isinstance(item, dict) and item.get("status") in ("queued", "running"):
                item["status"] = "error"
                item["error"] = item.get("error") or message[:300]
        items.append({
            "index": -1, "status": "error", "prompt_id": None, "images": [],
            "error": message[:300],
        })
    finally:
        # 与取消接口共用同一把 per-run 锁：终态落库和“活跃任务”移除必须是一个原子动作，
        # 否则取消接口会把刚完成的任务误判成无协程残留并覆盖成 cancelled。
        async with _run_lock(run_id):
            _CANCEL_RUNS.discard(run_id)
            _update_run(run_id, final_status, items, finished=True)
            _ACTIVE_RUNS.discard(run_id)
        if final_status in ("done", "partial"):
            warm = asyncio.create_task(_warm_thumbnails(items))
            _TASKS.add(warm)
            warm.add_done_callback(_TASKS.discard)

# --------------------------------------------------------------------------
# 路由
# --------------------------------------------------------------------------

routes = PromptServer.instance.routes


def _json_error(message: str, status: int = 400, code: str = "") -> web.Response:
    body: dict[str, Any] = {"ok": False, "error": message}
    if code:
        body["code"] = code
    return web.json_response(body, status=status)


_NO_CACHE = {"Cache-Control": "no-cache, no-store, must-revalidate"}
_PRIVATE_NO_CACHE = {"Cache-Control": "private, no-store, no-cache, must-revalidate"}


def _template_allowed(access: dict, tid: str) -> bool:
    allowed = access["templates"]
    return allowed is None or tid in allowed


_RUN_IMAGE_LOCK = threading.Lock()
_RUN_IMAGE_LOADED = False
# 图片 key → 拥有这张图的 owner 集合；按 run 增量维护，避免每次出新图都全表重扫 JSON。
_RUN_IMAGE_INDEX: dict[str, set[str]] = {}
_RUN_IMAGE_BY_RUN: dict[str, dict[str, str]] = {}


def _bump_runs_version() -> None:
    """兼容旧调用：图片索引现在按 run 增量维护，这里只做一次安全失效。"""
    _invalidate_run_image_index()


def _invalidate_run_image_index() -> None:
    global _RUN_IMAGE_LOADED
    with _RUN_IMAGE_LOCK:
        _RUN_IMAGE_LOADED = False
        _RUN_IMAGE_INDEX.clear()
        _RUN_IMAGE_BY_RUN.clear()


def _run_image_index() -> dict[str, set[str]]:
    """图片 key → 拥有这张图的账号集合，图库、取图、下载、收藏都按它判断归属。"""
    global _RUN_IMAGE_LOADED
    with _RUN_IMAGE_LOCK:
        if not _RUN_IMAGE_LOADED:
            index: dict[str, set[str]] = {}
            by_run: dict[str, dict[str, str]] = {}
            with closing(_connect()) as conn:
                rows = conn.execute("SELECT id, owner, items_json FROM runs").fetchall()
            for row in rows:
                owner = row["owner"] or ""
                if not owner:
                    continue
                run_id = str(row["id"])
                run_keys: dict[str, str] = {}
                for item in _load_run_items(row["items_json"]):
                    for image in item.get("images") or []:
                        if isinstance(image, dict):
                            key = _fav_key(image)
                            if key:
                                run_keys[key] = owner
                                index.setdefault(key, set()).add(owner)
                by_run[run_id] = run_keys
            _RUN_IMAGE_INDEX.clear()
            _RUN_IMAGE_INDEX.update(index)
            _RUN_IMAGE_BY_RUN.clear()
            _RUN_IMAGE_BY_RUN.update(by_run)
            _RUN_IMAGE_LOADED = True
        return _RUN_IMAGE_INDEX


def _sync_run_image_index(run_id: str, owner: str, items: list) -> None:
    """单个 run 状态变化时增量更新图片归属索引；未初始化时等下次访问整表加载。"""
    with _RUN_IMAGE_LOCK:
        if not _RUN_IMAGE_LOADED:
            return
        old_keys = _RUN_IMAGE_BY_RUN.pop(run_id, {})
        new_keys: dict[str, str] = {}
        if owner:
            for item in items:
                if not isinstance(item, dict):
                    continue
                for image in item.get("images") or []:
                    if isinstance(image, dict):
                        key = _fav_key(image)
                        if key:
                            new_keys[key] = owner
        for key in old_keys:
            owners = _RUN_IMAGE_INDEX.get(key)
            if owners is None:
                continue
            # 其它 run 可能也引用了同一张图（缓存命中），重新计算剩余 owner
            still = set()
            for rid, keys in _RUN_IMAGE_BY_RUN.items():
                if key in keys:
                    still.add(keys[key])
            if still:
                _RUN_IMAGE_INDEX[key] = still
            else:
                _RUN_IMAGE_INDEX.pop(key, None)
        for key, key_owner in new_keys.items():
            _RUN_IMAGE_INDEX.setdefault(key, set()).add(key_owner)
        if new_keys:
            _RUN_IMAGE_BY_RUN[run_id] = new_keys


def _input_owner(key: str) -> str | None:
    """上传的参考图归谁。None = 升级前的老文件（没有记录），按共享资产处理。"""
    with closing(_connect()) as conn:
        row = conn.execute("SELECT owner FROM input_owners WHERE key=?", (key,)).fetchone()
    return row["owner"] if row else None


def _record_input_owner(key: str, owner: str) -> None:
    if not key:
        return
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
    key = _fav_key(image)
    if not key:
        return False
    if (image.get("type") or "output") == "input":
        recorded = _input_owner(key)
        # 升级前的老文件已在启动迁移中显式标记为 legacy 共享；缺失记录一律拒绝
        if recorded == "legacy":
            return True
        return recorded is not None and recorded == owner
    return owner in (_run_image_index().get(key) or set())


@routes.get("/workbench")
async def workbench_redirect(request: web.Request) -> web.Response:
    """统一到带斜杠的 /workbench/：Service Worker 的 scope 才能覆盖首页。"""
    location = "/workbench/"
    query = request.rel_url.query_string
    if query:
        location += "?" + query
    raise web.HTTPFound(location)


@routes.get("/workbench/")
async def workbench_page(request: web.Request) -> web.Response:
    return web.FileResponse(os.path.join(_MOBILE_DIR, "index.html"), headers=_NO_CACHE)


@routes.get("/workbench/admin")
async def workbench_admin(request: web.Request) -> web.Response:
    if not _request_access(request)["admin"]:
        return web.Response(status=403, text=_ADMIN_DENIED_PAGE, content_type="text/html")
    return web.FileResponse(os.path.join(_MOBILE_DIR, "admin", "admin.html"), headers=_NO_CACHE)


@routes.get("/workbench/sw.js")
async def workbench_sw(request: web.Request) -> web.Response:
    """service worker 必须从 /workbench/ 下提供，scope 才能覆盖整个工作台。"""
    return web.FileResponse(
        os.path.join(_MOBILE_DIR, "sw.js"),
        headers={**_NO_CACHE, "Service-Worker-Allowed": "/workbench/", "Content-Type": "application/javascript"},
    )


@routes.get("/workbench/static/{name:.*}")
async def workbench_static(request: web.Request) -> web.Response:
    """静态资源：根级 app.js / style.css / tokens.css / sw.js + admin/ 与 views/ 下的零构建 ES Modules。"""
    name = request.match_info["name"]
    if name in {"app.js", "style.css", "tokens.css", "sw.js"}:
        rel = name
    elif name.startswith(("admin/", "views/")):
        rel = name
    else:
        raise web.HTTPNotFound()
    parts = rel.replace("\\", "/").split("/")
    if any(part in {"", ".", ".."} for part in parts) or not rel.endswith((".js", ".css")):
        raise web.HTTPNotFound()
    root = os.path.normpath(_MOBILE_DIR)
    path = os.path.normpath(os.path.join(root, *parts))
    if not path.startswith(root + os.sep) or not os.path.isfile(path):
        raise web.HTTPNotFound()
    return web.FileResponse(path, headers=_NO_CACHE)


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


@routes.get("/workbench/api/prompts")
async def api_prompts(request: web.Request) -> web.Response:
    """提示词库：管理员看全部；普通账号看「所有共享的 + 自己的」。

    `?kind=positive|negative|all`（缺省 all）按正/反向过滤；老客户端不带 kind 也能用。
    """
    access = _request_access(request)
    kind = str(request.query.get("kind") or "").strip().lower()
    limit: int | None = None
    offset = 0
    raw_limit = request.query.get("limit")
    if raw_limit:
        try:
            limit = max(1, min(int(raw_limit), 1000))
        except ValueError:
            return _json_error("limit 参数不合法")
    raw_offset = request.query.get("offset")
    if raw_offset:
        try:
            offset = max(0, int(raw_offset))
        except ValueError:
            return _json_error("offset 参数不合法")
    prompts = _list_prompts(
        None if access["admin"] else _request_owner(request),
        kind if kind in PROMPT_KINDS else None,
        limit=limit,
        offset=offset,
    )
    return web.json_response({
        "ok": True,
        "prompts": prompts,
        "next_offset": (offset + len(prompts)) if limit is not None and len(prompts) >= limit else None,
        "admin": access["admin"],
        "categories": [{"key": key, "label": label} for key, label in PROMPT_CATEGORIES],
        "themes": [
            {"key": key, "label": label, "description": desc}
            for key, label, desc in PROMPT_THEMES
        ],
    })


@routes.post("/workbench/api/prompts")
async def api_prompt_save(request: web.Request) -> web.Response:
    try:
        data = await request.json()
    except json.JSONDecodeError:
        return _json_error("请求体不是合法 JSON")
    if not isinstance(data, dict):
        return _json_error("请求体必须是对象")
    # 图片反推等调用方可直接提交按九大分类整理好的片段，原样入库不再自动重分类。
    category_fragments: list[tuple[str, str]] = []
    raw_categories = data.get("categories")
    if isinstance(raw_categories, list):
        label_to_key = {label: key for key, label in PROMPT_CATEGORIES}
        merged: dict[str, list[str]] = {}
        for item in raw_categories[:20]:
            if not isinstance(item, dict):
                continue
            raw_key = str(item.get("key") or item.get("category") or "").strip()
            key = raw_key.lower() if raw_key.lower() in PROMPT_CATEGORY_KEYS else label_to_key.get(raw_key, "")
            if not key:
                continue
            fragment_text = str(item.get("text") or "").strip()[:8000]
            if fragment_text:
                merged.setdefault(key, []).append(fragment_text)
        for key, _label in PROMPT_CATEGORIES:
            if key in merged:
                category_fragments.append((key, "，".join(merged[key])[:8000]))
    text = str(data.get("text") or "").strip()
    if not text and category_fragments:
        text = "。".join(fragment.strip("。；;，, ") for _key, fragment in category_fragments) + "。"
    if not text:
        return _json_error("提示词不能为空")
    access = _request_access(request)
    template = str(data.get("template") or "").strip()
    # 「小黑盒」「图片反推」是外部来源标记，不是工作流名，普通账号也允许
    if template and template not in ("小黑盒", "图片反推"):
        if access["templates"] is not None:
            allowed_names = {
                item["name"] for item in _list_templates() if item["id"] in access["templates"]
            }
            if template not in allowed_names:
                return _json_error("没有这个工作流的权限", 403)
    # 共享只有管理员能开：普通账号存的一律只归自己；默认不共享，必须显式 opt-in
    shared = _as_flag(data.get("shared", False)) if access["admin"] else False
    disabled = _as_flag(data.get("disabled", False))
    request_owner = _request_owner(request)
    request_kind = _prompt_kind(data.get("kind"))
    if request_kind == "positive" and not category_fragments and not _split_positive_prompt(text[:8000]):
        return _json_error("正向提示词没有可归类的分类片段（提示词库已不含「其他」分类）")
    result = _save_prompt(
        text,
        str(data.get("label") or "").strip() or None,
        template or None,
        request_owner,
        request_kind,
        shared,
        category_fragments=category_fragments if request_kind == "positive" and category_fragments else None,
        disabled=disabled,
    )
    pid = str(result.get("id") or "")
    inserted_ids = list(result.get("inserted_ids") or [])
    theme_task = None
    if inserted_ids:
        if request_kind == "negative":
            _mark_prompts_generic(inserted_ids)
        else:
            if category_fragments:
                context_text = "；".join(fragment for _category, fragment in category_fragments)
            else:
                context_text = text
            theme_task = _spawn_theme_classification(inserted_ids, context_text)
    if theme_task is not None:
        await _wait_theme_task(theme_task, _THEME_SAVE_WAIT)
    return web.json_response({
        "ok": True,
        "id": pid,
        "prompt": _get_prompt(pid),
        "saved": int(result.get("saved") or 0),
        "skipped": int(result.get("skipped") or 0),
        "duplicate": bool(result.get("duplicate")),
    }, status=201 if int(result.get("saved") or 0) > 0 else 200)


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
    row = _get_prompt_row(pid)
    if row is None:
        return _json_error("提示词不存在", 404)
    owner = None if access["admin"] else _request_owner(request)
    if owner is not None:
        raw_owner = row["owner"]
        # 必须比较数据库原始 owner（区分 NULL / 空串），不能拿脱敏后的公开标签比较：
        # 否则空 owner 会匹配本机/旧版 owner IS NULL 的提示词。
        if raw_owner is None or str(raw_owner) == "" or str(raw_owner) != owner:
            return _json_error("只能改自己的提示词", 403)

    fields: dict = {}
    if "text" in data:
        text = str(data.get("text") or "").strip()
        if not text:
            return _json_error("提示词不能为空")
        fields["text"] = text[:8000]
    if "text" in fields or "kind" in fields:
        new_kind = _prompt_kind(data.get("kind")) if "kind" in data else _prompt_kind(row["kind"])
        new_text = fields.get("text", str(row["text"] or ""))
        if new_kind == "positive" and not _split_positive_prompt(new_text):
            return _json_error("正向提示词没有可归类的分类片段（提示词库已不含「其他」分类）")
    if "label" in data:
        fields["label"] = (str(data.get("label") or "").strip())[:60] or None
    if "kind" in data:
        fields["kind"] = _prompt_kind(data.get("kind"))
    if "category" in data:
        requested_category = str(data.get("category") or "").strip().lower()
        target_kind = fields.get("kind") or _prompt_kind(row["kind"])
        if target_kind != "positive":
            if requested_category:
                return _json_error("反向提示词没有分类")
        elif requested_category:
            if requested_category not in PROMPT_CATEGORY_KEYS:
                return _json_error("不支持的提示词分类")
            fields["category"] = requested_category
        else:
            # 空分类 = 解除手动锁定并按当前规则重新自动分类
            fields["category"] = ""
    if "shared" in data:
        shared = _as_flag(data.get("shared"))
        if shared and not access["admin"]:
            return _json_error("只有管理员能共享提示词", 403)
        fields["shared"] = 1 if shared else 0
    if "disabled" in data:
        fields["disabled"] = 1 if _as_flag(data.get("disabled")) else 0
    theme_ids: list[str] = []
    old_text = str(row["text"] or "")
    old_kind = _prompt_kind(row["kind"])
    try:
        updated = _update_prompt(pid, fields, theme_ids=theme_ids)
    except PromptDuplicateError as exc:
        return web.json_response({
            "ok": False,
            "error": "提示词已存在（重复）",
            "code": "duplicate",
            "existing_id": exc.existing_id,
        }, status=409)
    if updated is None:
        if "text" in fields or "kind" in fields:
            return _json_error("正向提示词没有可归类的分类片段（提示词库已不含「其他」分类）")
        return _json_error("提示词不存在", 404)
    if theme_ids:
        if _prompt_kind(fields.get("kind", old_kind)) == "negative":
            _mark_prompts_generic(theme_ids)
            updated = _get_prompt(pid) or updated
        else:
            updated_text = str(fields.get("text") or old_text)
            updated_text = "；".join(
                fragment for _category, fragment in _split_positive_prompt(updated_text)
            ) or updated_text
            theme_task = _spawn_theme_classification(theme_ids, updated_text)
            if theme_task is not None:
                await _wait_theme_task(theme_task, _THEME_SAVE_WAIT)
            updated = _get_prompt(pid) or updated
    return web.json_response({"ok": True, "prompt": updated})

@routes.delete("/workbench/api/prompts/{pid}")
async def api_prompt_delete(request: web.Request) -> web.Response:
    access = _request_access(request)
    owner = None if access["admin"] else _request_owner(request)
    if not _delete_prompt(request.match_info["pid"], owner):
        return _json_error("提示词不存在", 404)
    return web.json_response({"ok": True})


@routes.post("/workbench/api/prompts/dedupe")
async def api_prompt_dedupe(request: web.Request) -> web.Response:
    access = _request_access(request)
    owner = None if access["admin"] else _request_owner(request)
    removed = _dedupe_prompts(owner)
    return web.json_response({"ok": True, "removed": removed})


_BULK_PROMPT_ACTIONS = ("share", "unshare", "disable", "enable", "delete")


@routes.post("/workbench/api/prompts/bulk")
async def api_prompt_bulk(request: web.Request) -> web.Response:
    """提示词库批量操作：开启/取消共享（仅管理员）、禁用/启用、删除。"""
    try:
        data = await request.json()
    except json.JSONDecodeError:
        return _json_error("请求体不是合法 JSON")
    if not isinstance(data, dict):
        return _json_error("请求体必须是对象")
    action = str(data.get("action") or "").strip().lower()
    if action not in _BULK_PROMPT_ACTIONS:
        return _json_error("不支持的批量操作")
    raw_ids = data.get("ids")
    if not isinstance(raw_ids, list):
        return _json_error("请先选择提示词")
    ids: list[str] = []
    seen: set[str] = set()
    for item in raw_ids[:500]:
        pid = str(item or "").strip()
        if pid and pid not in seen:
            seen.add(pid)
            ids.append(pid)
    if not ids:
        return _json_error("请先选择提示词")
    access = _request_access(request)
    if action in ("share", "unshare") and not access["admin"]:
        return _json_error("只有管理员能共享提示词", 403)
    owner = None if access["admin"] else _request_owner(request)
    now = time.time()
    updated = 0
    skipped = 0
    with closing(_connect()) as conn:
        conn.execute("BEGIN IMMEDIATE")
        try:
            for pid in ids:
                row = conn.execute(
                    "SELECT id, owner, kind, text, shared, dedupe_key FROM prompts WHERE id=?",
                    (pid,),
                ).fetchone()
                if row is None:
                    skipped += 1
                    continue
                if owner is not None:
                    raw_owner = row["owner"]
                    if raw_owner is None or str(raw_owner) == "" or str(raw_owner) != owner:
                        skipped += 1
                        continue
                key = row["dedupe_key"] or _prompt_dedupe_key(row["text"]) or None
                if action == "share":
                    if key:
                        conflict = conn.execute(
                            "SELECT 1 FROM prompts WHERE shared=1 AND kind=? AND dedupe_key=? AND id<>?",
                            (row["kind"], key, pid),
                        ).fetchone()
                        if conflict is not None:
                            skipped += 1
                            continue
                    cur = conn.execute(
                        "UPDATE prompts SET shared=1, dedupe_key=?, dedupe_scope='shared', updated_at=?"
                        " WHERE id=?",
                        (key, now, pid),
                    )
                elif action == "unshare":
                    scope = _prompt_dedupe_scope(row["owner"], False)
                    if key:
                        conflict = conn.execute(
                            "SELECT 1 FROM prompts WHERE shared=0 AND kind=? AND dedupe_key=?"
                            " AND dedupe_scope=? AND id<>?",
                            (row["kind"], key, scope, pid),
                        ).fetchone()
                        if conflict is not None:
                            skipped += 1
                            continue
                    cur = conn.execute(
                        "UPDATE prompts SET shared=0, dedupe_key=?, dedupe_scope=?, updated_at=? WHERE id=?",
                        (key, scope, now, pid),
                    )
                elif action == "delete":
                    cur = conn.execute("DELETE FROM prompts WHERE id=?", (pid,))
                elif action == "disable":
                    cur = conn.execute("UPDATE prompts SET disabled=1, updated_at=? WHERE id=?", (now, pid))
                else:
                    cur = conn.execute("UPDATE prompts SET disabled=0, updated_at=? WHERE id=?", (now, pid))
                if cur.rowcount > 0:
                    updated += 1
                else:
                    skipped += 1
            if updated:
                conn.commit()
            else:
                conn.rollback()
        except Exception:
            conn.rollback()
            raise
    return web.json_response({
        "ok": True,
        "action": action,
        "updated": updated,
        "skipped": skipped,
    })


# --------------------------------------------------------------------------
# 提示词主题搭配包（方案 C）与主题分类状态
# --------------------------------------------------------------------------

@routes.get("/workbench/api/prompt-packs")
async def api_prompt_packs(request: web.Request) -> web.Response:
    access = _request_access(request)
    viewer_owner = None if access["admin"] else _request_owner(request)
    template = str(request.rel_url.query.get("template") or "").strip()[:80] or None
    rows = _list_prompt_packs(viewer_owner, template)
    return web.json_response({
        "ok": True,
        "packs": [_pack_public(row, viewer_owner) for row in rows],
        "themes": [label for _key, label, _desc in PROMPT_THEMES],
        "library_themes": _library_theme_options(viewer_owner),
    })


@routes.post("/workbench/api/prompt-packs")
async def api_prompt_pack_create(request: web.Request) -> web.Response:
    try:
        data = await request.json()
    except json.JSONDecodeError:
        return _json_error("请求体不是合法 JSON")
    if not isinstance(data, dict):
        return _json_error("请求体必须是对象")
    access = _request_access(request)
    name = str(data.get("name") or "").strip()[:60]
    if not name:
        return _json_error("搭配包名称不能为空")
    description = str(data.get("description") or "").strip()[:300]
    template = str(data.get("template") or "").strip()[:80] or None
    if not _check_pack_template(access, template or ""):
        return _json_error("没有这个工作流的权限", 403)
    shared = _as_flag(data.get("shared", False)) if access["admin"] else False
    if "slots" in data or "supplements" in data:
        slots = _normalize_pack_slots(data.get("slots"))
        supplements = _normalize_pack_supplements(data.get("supplements"))
    else:
        raw_text = str(data.get("positive_text") or data.get("text") or "").strip()
        if not raw_text:
            return _json_error("缺少搭配包提示词内容")
        slots, supplements = _pack_from_text(raw_text)
    if not slots and not supplements:
        return _json_error("搭配包至少需要一条正向提示词片段")
    request_owner = _request_owner(request)
    owner = request_owner or None
    pack_id = uuid.uuid4().hex[:12]
    now = time.time()
    with closing(_connect()) as conn:
        conn.execute(
            "INSERT INTO prompt_packs(id,name,description,template,owner,shared,disabled,slots_json,created_at,updated_at)"
            " VALUES(?,?,?,?,?,?,0,?,?,?)",
            (
                pack_id, name, description, template, owner, 1 if shared else 0,
                _pack_store_json(slots, supplements), now, now,
            ),
        )
        conn.commit()
    row = _get_prompt_pack(pack_id)
    viewer_owner = None if access["admin"] else _request_owner(request)
    return web.json_response({"ok": True, "pack": _pack_public(row, viewer_owner)}, status=201)


@routes.patch("/workbench/api/prompt-packs/{pack_id}")
async def api_prompt_pack_update(request: web.Request) -> web.Response:
    try:
        data = await request.json()
    except json.JSONDecodeError:
        return _json_error("请求体不是合法 JSON")
    if not isinstance(data, dict):
        return _json_error("请求体必须是对象")
    access = _request_access(request)
    pack_id = request.match_info["pack_id"]
    row = _get_prompt_pack(pack_id)
    viewer_owner = None if access["admin"] else _request_owner(request)
    if row is None or not _pack_visible(row, viewer_owner):
        return _json_error("搭配包不存在", 404)
    if viewer_owner is not None and str(row["owner"] or "") != viewer_owner:
        return _json_error("只能修改自己的搭配包", 403)
    slots, supplements = _pack_load(row)
    name = row["name"]
    description = row["description"] or ""
    template = row["template"]
    shared = bool(row["shared"])
    disabled = bool(row["disabled"])
    if "name" in data:
        name = str(data.get("name") or "").strip()[:60]
    if "description" in data:
        description = str(data.get("description") or "").strip()[:300]
    if "template" in data:
        template = str(data.get("template") or "").strip()[:80] or None
    if "shared" in data:
        if not access["admin"]:
            return _json_error("只有管理员能共享搭配包", 403)
        shared = _as_flag(data.get("shared"))
    if "disabled" in data:
        if not access["admin"]:
            return _json_error("只有管理员能禁用搭配包", 403)
        disabled = _as_flag(data.get("disabled"))
    if "positive_text" in data or "text" in data:
        slots, supplements = _pack_from_text(str(data.get("positive_text") or data.get("text") or ""))
    else:
        if "slots" in data:
            slots = _normalize_pack_slots(data.get("slots"))
        if "supplements" in data:
            supplements = _normalize_pack_supplements(data.get("supplements"))
    if not name:
        return _json_error("搭配包名称不能为空")
    if not _check_pack_template(access, template or ""):
        return _json_error("没有这个工作流的权限", 403)
    if not slots and not supplements:
        return _json_error("搭配包至少需要一条正向提示词片段")
    with closing(_connect()) as conn:
        conn.execute(
            "UPDATE prompt_packs SET name=?, description=?, template=?, shared=?, disabled=?, slots_json=?, updated_at=? WHERE id=?",
            (
                name, description, template, 1 if shared else 0, 1 if disabled else 0,
                _pack_store_json(slots, supplements), time.time(), pack_id,
            ),
        )
        conn.commit()
    return web.json_response({"ok": True, "pack": _pack_public(_get_prompt_pack(pack_id), viewer_owner)})


@routes.delete("/workbench/api/prompt-packs/{pack_id}")
async def api_prompt_pack_delete(request: web.Request) -> web.Response:
    access = _request_access(request)
    pack_id = request.match_info["pack_id"]
    row = _get_prompt_pack(pack_id)
    viewer_owner = None if access["admin"] else _request_owner(request)
    if row is None or not _pack_visible(row, viewer_owner):
        return _json_error("搭配包不存在", 404)
    if viewer_owner is not None and str(row["owner"] or "") != viewer_owner:
        return _json_error("只能删除自己的搭配包", 403)
    with closing(_connect()) as conn:
        conn.execute("DELETE FROM prompt_packs WHERE id=?", (pack_id,))
        conn.commit()
    return web.json_response({"ok": True})


@routes.post("/workbench/api/prompt-packs/draw")
async def api_prompt_pack_draw(request: web.Request) -> web.Response:
    try:
        data = await request.json()
    except json.JSONDecodeError:
        return _json_error("请求体不是合法 JSON")
    if not isinstance(data, dict):
        data = {}
    access = _request_access(request)
    viewer_owner = None if access["admin"] else _request_owner(request)
    template_name = str(data.get("template") or "").strip()[:80]
    template_id = str(data.get("template_id") or "").strip()
    if not template_name and template_id:
        trow = _get_template(template_id)
        if trow is not None:
            template_name = str(trow["name"] or "")
    pack_id = str(data.get("pack_id") or "").strip()
    theme = str(data.get("theme") or "").strip()[:40]
    raw_exclude = data.get("exclude")
    exclude = {
        str(item).strip()[:2000]
        for item in (raw_exclude if isinstance(raw_exclude, list) else [])[:20]
        if str(item or "").strip()
    }

    def draw_from_pack(row: sqlite3.Row) -> web.Response:
        slots, supplements = _pack_load(row)
        picked_items = _pick_draw_items(slots, exclude)
        if not picked_items and not supplements:
            return _json_error("这个搭配包还没有内容", 409)
        lines = [f"【{item['label']}】{item['text']}" for item in picked_items]
        lines.extend(supplements)
        return web.json_response({
            "ok": True,
            "pack": _pack_public(row, viewer_owner),
            "theme": "",
            "items": picked_items,
            "supplements": supplements,
            "positive": "\n".join(lines),
        })

    def draw_from_theme(theme_label: str) -> web.Response:
        slots = _library_theme_slots(viewer_owner, theme_label)
        picked_items = _pick_draw_items(slots, exclude)
        if not picked_items:
            return _json_error("这个主题还没有可用的正向提示词", 409, "theme_empty")
        lines = [f"【{item['label']}】{item['text']}" for item in picked_items]
        return web.json_response({
            "ok": True,
            "pack": None,
            "theme": theme_label,
            "items": picked_items,
            "supplements": [],
            "positive": "\n".join(lines),
        })

    if pack_id:
        row = _get_prompt_pack(pack_id)
        if row is None:
            return _json_error("搭配包不存在", 404)
        if not _pack_visible(row, viewer_owner):
            return _json_error("没有访问这个搭配包的权限", 403)
        return draw_from_pack(row)
    if theme:
        if theme not in PROMPT_THEME_SET:
            return _json_error("主题不存在", 404)
        return draw_from_theme(theme)
    rows = _list_prompt_packs(viewer_owner, template_name or None)
    if rows:
        return draw_from_pack(random.choice(rows))
    theme_options = _library_theme_options(viewer_owner)
    if theme_options:
        return draw_from_theme(random.choice(theme_options)["label"])
    return _json_error("还没有可用的主题或搭配，请先保存搭配或往词库存入正向提示词", 409, "no_prompt_packs")


@routes.get("/workbench/api/prompts/themes/status")
async def api_prompt_themes_status(request: web.Request) -> web.Response:
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    with closing(_connect()) as conn:
        pending = int(
            conn.execute("SELECT COUNT(*) AS n FROM prompts WHERE themed_at <= 0").fetchone()["n"]
        )
        total = int(conn.execute("SELECT COUNT(*) AS n FROM prompts").fetchone()["n"])
    return web.json_response({
        "ok": True,
        "job": _theme_job_snapshot(),
        "pending": pending,
        "total": total,
        "themes": [label for _key, label, _desc in PROMPT_THEMES],
        "model": _ollama_model(),
    })


@routes.post("/workbench/api/prompts/themes/classify")
async def api_prompt_themes_classify(request: web.Request) -> web.Response:
    try:
        data = await request.json()
    except (json.JSONDecodeError, ValueError, aiohttp.ContentTypeError):
        data = {}
    if not isinstance(data, dict):
        data = {}
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    force = _as_flag(data.get("force", False))
    with _THEME_JOB_LOCK:
        if _THEME_JOB.get("running") or _THEME_JOB.get("scheduled"):
            return web.json_response({"ok": True, "started": False, "job": dict(_THEME_JOB)})
        _THEME_JOB["scheduled"] = True
    try:
        task = asyncio.create_task(_run_theme_backfill(force=force))
    except Exception:
        _theme_job_update(scheduled=False)
        raise
    _TASKS.add(task)
    task.add_done_callback(_TASKS.discard)
    return web.json_response({"ok": True, "started": True, "job": _theme_job_snapshot()})

# --------------------------------------------------------------------------
# 小黑盒帖子提示词导入
# --------------------------------------------------------------------------

_XHH_SERVICE: XhhService | None = None
_XHH_LOCK = threading.Lock()
_XHH_EXECUTOR = ThreadPoolExecutor(max_workers=4, thread_name_prefix="workbench-xhh")
_XHH_LIMIT = threading.BoundedSemaphore(8)


def _xhh_service() -> XhhService:
    global _XHH_SERVICE
    with _XHH_LOCK:
        if _XHH_SERVICE is None:
            _XHH_SERVICE = XhhService(_DATA_DIR)
        return _XHH_SERVICE


def _xhh_owner(request: web.Request) -> str | None:
    """小黑盒浏览器配置归属：必须有有效账号或显式开启且已批准的旧设备身份。"""
    account = _request_account(request)
    if account is not None:
        # 本机直连管理员继续使用旧的 local 档案，避免升级后丢失已登录的小黑盒状态
        if account["role"] == "admin" and _is_local_direct(request):
            return local_owner_key(account["id"])
        install_owner = _xhh_install_owner(account["id"], request)
        if install_owner is not None:
            return install_owner
        # 旧版 App 没带安装身份（或凭据异常）：只按当前会话临时隔离，绝不落到账号共享档案
        return session_owner_key(account["id"], request.cookies.get(SESSION_COOKIE, ""))
    return None


async def _xhh_run(method: str, *args: Any) -> Any:
    if not _XHH_LIMIT.acquire(blocking=False):
        raise XhhError("小黑盒服务繁忙，请稍后重试", "busy", 429)
    try:
        service = _xhh_service()
        loop = asyncio.get_running_loop()
        return await loop.run_in_executor(_XHH_EXECUTOR, getattr(service, method), *args)
    finally:
        _XHH_LIMIT.release()


@routes.get("/workbench/api/xhh/status")
async def api_xhh_status(request: web.Request) -> web.Response:
    owner = _xhh_owner(request)
    if owner is None:
        return _json_error("请先登录工作台", 401)
    try:
        logged_in = await _xhh_run("status", owner)
    except XhhError as exc:
        return _json_error(exc.message, exc.status, exc.code)
    return web.json_response({"ok": True, "logged_in": bool(logged_in)})


@routes.post("/workbench/api/xhh/extract")
async def api_xhh_extract(request: web.Request) -> web.Response:
    try:
        data = await request.json()
    except json.JSONDecodeError:
        return _json_error("请求体不是合法 JSON")
    if not isinstance(data, dict):
        return _json_error("请求体必须是对象")
    owner = _xhh_owner(request)
    if owner is None:
        return _json_error("请先登录工作台", 401)
    raw = data.get("input") or data.get("url") or data.get("text") or ""
    try:
        result = await _xhh_run("extract", owner, str(raw))
    except XhhError as exc:
        LOGGER.info("workbench: xhh extract failed code=%s msg=%s", exc.code, exc.message)
        return _json_error(exc.message, exc.status, exc.code)
    return web.json_response({"ok": True, **result})


@routes.get("/workbench/api/xhh/feed")
async def api_xhh_feed(request: web.Request) -> web.Response:
    owner = _xhh_owner(request)
    if owner is None:
        return _json_error("请先登录工作台", 401)
    cursor = str(request.query.get("cursor") or "").strip()[:64]
    try:
        limit = int(request.query.get("limit") or 12)
    except ValueError:
        limit = 12
    try:
        result = await _xhh_run("feed", owner, cursor, limit)
    except XhhError as exc:
        return _json_error(exc.message, exc.status, exc.code)
    return web.json_response({"ok": True, **result})


@routes.post("/workbench/api/xhh/login/qr")
async def api_xhh_qr_start(request: web.Request) -> web.Response:
    force = False
    if request.can_read_body:
        try:
            data = await request.json()
            if isinstance(data, dict):
                force = bool(_as_flag(data.get("force", False)))
        except Exception:  # noqa: BLE001 - 无请求体/非 JSON 时按普通登录处理
            force = False
    owner = _xhh_owner(request)
    if owner is None:
        return _json_error("请先登录工作台", 401)
    try:
        result = await _xhh_run("qr_start", owner, force)
    except XhhError as exc:
        return _json_error(exc.message, exc.status, exc.code)
    return web.json_response({"ok": True, **result})


@routes.get("/workbench/api/xhh/login/qr/{qr_id}")
async def api_xhh_qr_poll(request: web.Request) -> web.Response:
    owner = _xhh_owner(request)
    if owner is None:
        return _json_error("请先登录工作台", 401)
    try:
        result = await _xhh_run("qr_poll", owner, request.match_info["qr_id"])
    except XhhError as exc:
        return _json_error(exc.message, exc.status, exc.code)
    return web.json_response({"ok": True, **result})


@routes.post("/workbench/api/xhh/login/send_code")
async def api_xhh_send_code(request: web.Request) -> web.Response:
    try:
        data = await request.json()
    except json.JSONDecodeError:
        return _json_error("请求体不是合法 JSON")
    if not isinstance(data, dict):
        return _json_error("请求体必须是对象")
    owner = _xhh_owner(request)
    if owner is None:
        return _json_error("请先登录工作台", 401)
    try:
        result = await _xhh_run(
            "send_code", owner, str(data.get("phone") or ""), bool(_as_flag(data.get("force", False)))
        )
    except XhhError as exc:
        return _json_error(exc.message, exc.status, exc.code)
    return web.json_response({"ok": True, **result})


@routes.post("/workbench/api/xhh/login/code")
async def api_xhh_verify_code(request: web.Request) -> web.Response:
    try:
        data = await request.json()
    except json.JSONDecodeError:
        return _json_error("请求体不是合法 JSON")
    if not isinstance(data, dict):
        return _json_error("请求体必须是对象")
    owner = _xhh_owner(request)
    if owner is None:
        return _json_error("请先登录工作台", 401)
    try:
        result = await _xhh_run(
            "verify_code",
            owner,
            str(data.get("phone") or ""),
            str(data.get("code") or ""),
            bool(_as_flag(data.get("force", False))),
        )
    except XhhError as exc:
        return _json_error(exc.message, exc.status, exc.code)
    return web.json_response({"ok": True, **result})


@routes.post("/workbench/api/login")
async def api_login(request: web.Request) -> web.Response:
    """App / 网页用账号密码登录，成功后下发 wb_session Cookie。"""
    if not _request_is_https(request):
        return _json_error("必须使用 HTTPS 登录", 403)
    try:
        data = await request.json()
    except json.JSONDecodeError:
        return _json_error("请求体不是合法 JSON")
    if not isinstance(data, dict):
        return _json_error("请求体必须是对象")
    username = str(data.get("username") or "").strip()
    password = str(data.get("password") or "")
    source = _auth_source(request)
    account_exists = bool(username) and _find_account(username) is not None
    ticket = _auth_begin(source, username, account_exists)
    if ticket is None:
        return _too_many_attempts(False)
    try:
        await _auth_pace_account(username)
        row = (
            await asyncio.get_running_loop().run_in_executor(None, _login_account, username, password)
            if username else None
        )
        if row is None:
            _auth_finish(ticket, False)
            return _json_error("用户名或密码不对", 401)
        initial_password = bool(row["password_is_initial"])
        session = _session_create(row["id"], row["password_hash"])
        if not session:
            _auth_finish(ticket, False)
            return _json_error("账号状态或密码已变化，请重试", 409)
        _auth_finish(ticket, True)
    except Exception:
        _auth_finish(ticket, False)
        raise
    if session and _session_account(session) is not None:
        if initial_password:
            _retire_initial_password_file()
            LOGGER.warning("workbench: 管理员初始密码已使用并作废，请立即设置新密码 user=%s", row["username"])
    response = web.json_response({
        "ok": True,
        "account": _account_public(row),
        "server_id": _server_id(),
        "password_change_required": bool(initial_password),
    })
    response.set_cookie(
        SESSION_COOKIE,
        session,
        max_age=SESSION_DAYS * 86400,
        httponly=True,
        samesite="Lax",
        secure=_login_cookie_secure(request),
    )
    LOGGER.info("workbench: 账号登录成功（API）user=%s", row["username"])
    return response


@routes.post("/workbench/api/logout")
async def api_logout(request: web.Request) -> web.Response:
    _session_destroy(request.cookies.get(SESSION_COOKIE, ""))
    response = web.json_response({"ok": True})
    response.del_cookie(
        SESSION_COOKIE, secure=_login_cookie_secure(request), httponly=True, samesite="Lax"
    )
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
    templates = _parse_account_templates(row["templates"])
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
    try:
        data = await request.json()
    except json.JSONDecodeError:
        return _json_error("请求体不是合法 JSON")
    if not isinstance(data, dict):
        return _json_error("请求体必须是对象")
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    username = str(data.get("username") or "").strip()
    password = str(data.get("password") or "")
    role = "admin" if str(data.get("role") or "") == "admin" else "user"
    if not _ACCOUNT_NAME_RE.match(username):
        return _json_error("用户名 2~32 位，只能用中英文、数字、下划线、点和横线")
    if len(password) < 8:
        return _json_error("密码至少 8 位")
    raw_templates = data.get("templates")
    if role != "admin" and raw_templates is not None and not isinstance(raw_templates, list):
        return _json_error("templates 必须是数组或 null")
    if _find_account(username) is not None:
        return _json_error("这个用户名已经有了")
    templates = None if role == "admin" else _parse_account_templates(
        json.dumps(raw_templates or [])
    )
    account_id = uuid.uuid4().hex[:12]
    try:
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
    except sqlite3.IntegrityError:
        return _json_error("这个用户名已经有了")
    LOGGER.info("workbench: 新建账户 %s (%s)", username, role)
    return web.json_response({"ok": True, "account": _account_payload(_account_row_by_id(account_id))})


@routes.patch("/workbench/api/accounts/{aid}")
async def api_account_update(request: web.Request) -> web.Response:
    account_id = request.match_info["aid"]
    try:
        data = await request.json()
    except json.JSONDecodeError:
        return _json_error("请求体不是合法 JSON")
    if not isinstance(data, dict):
        return _json_error("请求体必须是对象")
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    row = _account_row_by_id(account_id)
    if row is None:
        return _json_error("账户不存在", 404)

    updates: list[str] = []
    params: list = []
    password_changed = False
    role_changed = False
    disabled_changed = False
    templates_changed = False
    templates_raw: str | None = None
    if "password" in data:
        password = str(data.get("password") or "")
        if len(password) < 8:
            return _json_error("密码至少 8 位")
        updates.append("password_hash=?")
        params.append(_hash_password(password))
        updates.append("password_is_initial=0")
        updates.append("password_reset_required=0")
        password_changed = True
    new_role = str(row["role"])
    if "role" in data:
        role = "admin" if str(data.get("role")) == "admin" else "user"
        if role != "admin" and row["role"] == "admin" and _admin_accounts(exclude=account_id) == 0:
            return _json_error("至少要留一个管理员账户")
        updates.append("role=?")
        params.append(role)
        new_role = role
        role_changed = role != str(row["role"])
    if "templates" in data:
        templates = data.get("templates")
        if templates is not None and not isinstance(templates, list):
            return _json_error("templates 必须是数组或 null")
        templates_raw = (
            None if templates is None else json.dumps(sorted({str(item) for item in templates}))
        )
        updates.append("templates=?")
        params.append(templates_raw)
        templates_changed = True
    elif role_changed and new_role != "admin":
        # 管理员降级为普通账号时，NULL 会被解释为“全部模板”；未显式给 templates 就收紧为空集。
        templates_raw = "[]"
        updates.append("templates=?")
        params.append(templates_raw)
        templates_changed = True
    if "disabled" in data:
        disabled = _as_flag(data.get("disabled"))
        if disabled and row["role"] == "admin" and _admin_accounts(exclude=account_id) == 0:
            return _json_error("至少要留一个管理员账户")
        updates.append("disabled=?")
        params.append(1 if disabled else 0)
        disabled_changed = disabled != bool(row["disabled"])
    if not updates:
        return _json_error("没有要改的字段")
    params.append(account_id)
    old_sessions: list[tuple[str, str]] = []
    old_installs: list[str] = []
    with closing(_connect()) as conn:
        conn.execute(f"UPDATE accounts SET {', '.join(updates)} WHERE id=?", tuple(params))
        if password_changed or disabled_changed or role_changed:
            old_sessions = [
                (str(r["account_id"]), str(r["token"]))
                for r in conn.execute(
                    "SELECT account_id, token FROM sessions WHERE account_id=?", (account_id,)
                ).fetchall()
            ]
            old_installs = [
                str(r["install_id"])
                for r in conn.execute(
                    "SELECT install_id FROM xhh_installations WHERE account_id=?", (account_id,)
                ).fetchall()
            ]
            conn.execute("DELETE FROM sessions WHERE account_id=?", (account_id,))
            conn.execute("DELETE FROM xhh_installations WHERE account_id=?", (account_id,))
        conn.commit()
    if password_changed or disabled_changed or role_changed:
        _cancel_runs_for_owner(f"acct:{account_id}")
        _forget_xhh_owner(f"acct:{account_id}")
        _forget_xhh_owner(local_owner_key(account_id))
        for install_id in old_installs:
            _forget_xhh_owner(install_owner_key(account_id, install_id))
        for aid, token in old_sessions:
            _forget_xhh_owner(session_owner_key(aid, token))
        _retire_initial_password_file()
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
    old_sessions: list[tuple[str, str]] = []
    old_installs: list[str] = []
    with closing(_connect()) as conn:
        old_sessions = [
            (str(r["account_id"]), str(r["token"]))
            for r in conn.execute(
                "SELECT account_id, token FROM sessions WHERE account_id=?", (account_id,)
            ).fetchall()
        ]
        old_installs = [
            str(r["install_id"])
            for r in conn.execute(
                "SELECT install_id FROM xhh_installations WHERE account_id=?", (account_id,)
            ).fetchall()
        ]
        conn.execute("DELETE FROM sessions WHERE account_id=?", (account_id,))
        conn.execute("DELETE FROM xhh_installations WHERE account_id=?", (account_id,))
        conn.execute("DELETE FROM accounts WHERE id=?", (account_id,))
        conn.commit()
    _cancel_runs_for_owner(f"acct:{account_id}")
    _forget_xhh_owner(f"acct:{account_id}")
    _forget_xhh_owner(local_owner_key(account_id))
    for install_id in old_installs:
        _forget_xhh_owner(install_owner_key(account_id, install_id))
    for aid, token in old_sessions:
        _forget_xhh_owner(session_owner_key(aid, token))
    _retire_initial_password_file()
    LOGGER.info("workbench: 删除账户 %s", row["username"])
    return web.json_response({"ok": True})


def _revoke_sessions(account_id: str | None = None, keep_token: str = "") -> int:
    """删会话：给 account_id 就只删这个账号的；为空则删全部（可保留 keep_token 那条）。

    返回删掉的条数，管理页用它在 toast 里报「撤销了几个会话」。
    """
    removed: list[tuple[str, str]] = []
    with closing(_connect()) as conn:
        if account_id is not None:
            keep = (keep_token or "").strip()
            if keep:
                # 本人「全部下线」：保留当前这条，别的都删
                rows = conn.execute(
                    "SELECT account_id, token FROM sessions WHERE account_id=? AND token<>?",
                    (account_id, keep),
                ).fetchall()
                cursor = conn.execute(
                    "DELETE FROM sessions WHERE account_id=? AND token<>?", (account_id, keep)
                )
            else:
                rows = conn.execute(
                    "SELECT account_id, token FROM sessions WHERE account_id=?", (account_id,)
                ).fetchall()
                cursor = conn.execute("DELETE FROM sessions WHERE account_id=?", (account_id,))
        elif (keep_token or "").strip():
            rows = conn.execute(
                "SELECT account_id, token FROM sessions WHERE token<>?", (keep_token.strip(),)
            ).fetchall()
            cursor = conn.execute("DELETE FROM sessions WHERE token<>?", (keep_token.strip(),))
        else:
            rows = conn.execute("SELECT account_id, token FROM sessions").fetchall()
            cursor = conn.execute("DELETE FROM sessions")
        removed = [(str(row["account_id"]), str(row["token"])) for row in rows]
        conn.commit()
    # 只清旧版按会话回退档案，不影响按安装身份保存的小黑盒登录态
    for aid, token in removed:
        _forget_xhh_owner(session_owner_key(aid, token))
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
    access = _request_access(request)
    account_row = _request_account(request) if access.get("account") is not None else None
    return web.json_response({
        "ok": True,
        "admin": access["admin"],
        "account": access.get("account"),
        "limit": None,
        "password_change_required": bool(account_row and account_row["password_reset_required"]),
    })


@routes.post("/workbench/api/me/password")
async def api_me_password(request: web.Request) -> web.Response:
    """当前会话修改自己的密码；初始密码登录后的强制改密不需要旧密码。"""
    account = _request_account(request)
    if account is None:
        return _json_error("请先登录", 401)
    try:
        data = await request.json()
    except (ValueError, aiohttp.ContentTypeError):
        return _json_error("请求体不是合法 JSON")
    if not isinstance(data, dict):
        return _json_error("请求体必须是对象")
    password = str(data.get("password") or "")
    if len(password) < 8:
        return _json_error("密码至少 8 位")
    # 读完请求体后再确认会话仍然有效：防止请求体传输期间被踢下线/改密后仍用旧会话改密。
    live_account = _session_account(request.cookies.get(SESSION_COOKIE, ""), request)
    if live_account is None or str(live_account["id"]) != str(account["id"]):
        return _json_error("会话已失效，请重新登录", 401)
    row = _account_row_by_id(account["id"])
    if row is None or row["disabled"]:
        return _json_error("账号不可用", 401)
    reset_required = bool(row["password_reset_required"])
    current_password = str(data.get("current_password") or "")
    if not reset_required:
        if not current_password or not _verify_password(current_password, row["password_hash"]):
            return _json_error("当前密码不对", 403)
    token = request.cookies.get(SESSION_COOKIE, "")
    old_sessions: list[tuple[str, str]] = []
    with closing(_connect()) as conn:
        conn.execute("BEGIN IMMEDIATE")
        try:
            conn.execute(
                "UPDATE accounts SET password_hash=?, password_reset_required=0,"
                " password_is_initial=0 WHERE id=?",
                (_hash_password(password), row["id"]),
            )
            if token:
                old_sessions = [
                    (str(item["account_id"]), str(item["token"]))
                    for item in conn.execute(
                        "SELECT account_id, token FROM sessions WHERE account_id=? AND token<>?",
                        (row["id"], token),
                    ).fetchall()
                ]
                conn.execute(
                    "DELETE FROM sessions WHERE account_id=? AND token<>?",
                    (row["id"], token),
                )
            conn.commit()
        except Exception:
            conn.rollback()
            raise
    for account_id, old_token in old_sessions:
        _forget_xhh_owner(session_owner_key(account_id, old_token))
    if reset_required:
        _retire_initial_password_file()
    LOGGER.info("workbench: 账号 %s 已自行修改密码", row["username"])
    return web.json_response({"ok": True})


@routes.get("/workbench/api/templates")
async def api_templates(request: web.Request) -> web.Response:
    access = _request_access(request)
    templates = _list_templates()
    if access["templates"] is not None:
        templates = [item for item in templates if item["id"] in access["templates"]]
    return web.json_response({
        "ok": True,
        "server_id": _server_id(),
        "templates": templates,
        "admin": access["admin"],
        "restricted": access["templates"] is not None,
        "limit": None,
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
    if "\\" in name or name.startswith("/") or re.match(r"^[A-Za-z]:", name):
        return _json_error("工作流不存在", 404)
    parts = name.split("/")
    if not parts or any(_safe_path_component(part) is None for part in parts):
        return _json_error("工作流不存在", 404)
    base = os.path.realpath(_WORKFLOW_DIR)
    full = os.path.realpath(os.path.join(base, *parts))
    try:
        inside = os.path.commonpath([base, full]) == base and full != base
    except ValueError:
        inside = False
    if not inside or not full.lower().endswith(".json") or not os.path.isfile(full):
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
    try:
        manifest = json.loads(row["manifest_json"])
    except (TypeError, ValueError):
        return _json_error("模板数据损坏，请重新发布这个工作流", 500)
    _apply_option_catalog_notes(manifest)
    return web.json_response({
        "ok": True,
        "template": {
            "id": row["id"],
            "name": row["name"],
            "manifest": manifest,
            "source": row["source"],
            "created_at": row["created_at"],
            "updated_at": row["updated_at"],
            "admin": _request_access(request)["admin"],
        },
    })


@routes.post("/workbench/api/templates/{tid}/values")
async def api_template_save_values(request: web.Request) -> web.Response:
    """把手机端当前表单值写回模板，作为下次打开的默认值（只有管理员能改）。"""
    try:
        data = await request.json()
    except json.JSONDecodeError:
        return _json_error("请求体不是合法 JSON")
    if not isinstance(data, dict):
        return _json_error("请求体必须是对象")
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    row = _get_template(request.match_info["tid"])
    if row is None:
        return _json_error("模板不存在", 404)
    if not _template_allowed(_request_access(request), row["id"]):
        return _json_error("没有使用这个模板的权限", 403)

    values = data.get("values")
    if not isinstance(values, dict):
        return _json_error("values 必须是对象")

    try:
        prompt = json.loads(row["prompt_json"])
        manifest = json.loads(row["manifest_json"])
    except (TypeError, ValueError):
        return _json_error("模板数据损坏，请重新发布这个工作流", 500)
    if not isinstance(prompt, dict) or not isinstance(manifest, dict):
        return _json_error("模板数据损坏，请重新发布这个工作流", 500)
    updated = 0
    for spec in manifest.get("params") or []:
        if spec.get("type") in ("text", "image"):
            # 提示词和参考图每次填写，不保存默认值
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

    cleared = _blank_text_params(prompt, manifest.get("params") or [])
    if updated == 0 and not cleared:
        return web.json_response({"ok": True, "updated": 0, "note": "提示词和参考图默认留空，不保存默认值"})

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
    """提示词和参考图都在手机上每次填写：模板里不烘焙文本/默认图，打开就是空的。"""
    changed = 0
    for spec in params:
        if spec.get("type") not in ("text", "image"):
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
            try:
                prompt = json.loads(row["prompt_json"])
                manifest = json.loads(row["manifest_json"])
                if not isinstance(prompt, dict) or not isinstance(manifest, dict):
                    continue
                raw_params = manifest.get("params") or []
                if not isinstance(raw_params, list):
                    continue
                params = [spec for spec in raw_params if isinstance(spec, dict)]
            except (TypeError, ValueError):
                LOGGER.warning("workbench: skip blanking malformed template %s", row["id"])
                continue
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


def _migrate_image_params() -> None:
    """历史模板里被识别成下拉的图片参数升级为 image，并清掉烘焙的提示词/参考图默认值（幂等）。"""
    total = 0
    with closing(_connect()) as conn:
        rows = conn.execute("SELECT id, prompt_json, manifest_json FROM templates").fetchall()
        for row in rows:
            try:
                prompt = json.loads(row["prompt_json"])
                manifest = json.loads(row["manifest_json"])
                if not isinstance(prompt, dict) or not isinstance(manifest, dict):
                    continue
                raw_params = manifest.get("params") or []
                if not isinstance(raw_params, list):
                    continue
                params = [spec for spec in raw_params if isinstance(spec, dict)]
                changed = False
                for spec in params:
                    if spec.get("type") == "select" and _looks_like_image_param(spec):
                        spec["type"] = "image"
                        spec["default"] = ""
                        spec["options"] = None
                        changed = True
                    if spec.get("type") == "image":
                        if spec.get("default") != "":
                            spec["default"] = ""
                            changed = True
                        if spec.get("options") is not None:
                            spec["options"] = None
                            changed = True
                if _blank_text_params(prompt, params):
                    changed = True
                if not changed:
                    continue
                conn.execute(
                    "UPDATE templates SET prompt_json=?, manifest_json=?, sync_hash=? WHERE id=?",
                    (
                        json.dumps(prompt, ensure_ascii=False),
                        json.dumps(manifest, ensure_ascii=False),
                        _prompt_hash(prompt),
                        row["id"],
                    ),
                )
                total += 1
            except (TypeError, ValueError, AttributeError):
                LOGGER.warning("workbench: skip image-param migration for malformed template %s", row["id"])
        conn.commit()
    if total:
        LOGGER.info("workbench: normalized image params for %s templates", total)


def _auto_sync_enabled() -> bool:
    return bool(_workbench_config().get("auto_sync", True))


@routes.post("/workbench/api/templates/{tid}/sync")
async def api_template_sync(request: web.Request) -> web.Response:
    """画布改动后自动刷新模板：保留原参数清单，只同步新的节点值。"""
    try:
        data = await request.json()
    except json.JSONDecodeError:
        return _json_error("请求体不是合法 JSON")
    if not isinstance(data, dict):
        return _json_error("请求体必须是对象")
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    row = _get_template(request.match_info["tid"])
    if row is None:
        return _json_error("模板不存在", 404)

    prompt = data.get("prompt")
    if not isinstance(prompt, dict) or not prompt:
        return _json_error("缺少工作流")

    try:
        manifest = _sanitize_manifest(json.loads(row["manifest_json"]))
    except (TypeError, ValueError):
        return _json_error("模板数据损坏，请重新发布这个工作流", 500)
    _apply_option_catalog_notes(manifest)
    # 画布上的提示词/参考图不写进模板：手机上每次打开都是空白
    _blank_text_params(prompt, manifest.get("params") or [])

    new_hash = _prompt_hash(prompt)
    # 乐观并发：客户端带上它看到的模板版本，若期间已被其它窗口/发布更新，拒绝覆盖并提示冲突。
    base_hash = str(data.get("base_hash") or "").strip()
    if base_hash and base_hash != (row["sync_hash"] or ""):
        return web.json_response({
            "ok": False,
            "code": "conflict",
            "error": "模板已被其它窗口或手动发布修改，本次未覆盖；请刷新画布后重试",
            "sync_hash": row["sync_hash"],
        }, status=409)
    if row["sync_hash"] == new_hash:
        return web.json_response({
            "ok": True,
            "changed": False,
            "params": len(manifest.get("params") or []),
            "sync_hash": new_hash,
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
    _normalize_param_labels(prompt, kept)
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
        "sync_hash": new_hash,
    })


@routes.patch("/workbench/api/templates/{tid}")
async def api_template_rename(request: web.Request) -> web.Response:
    try:
        data = await request.json()
    except json.JSONDecodeError:
        return _json_error("请求体不是合法 JSON")
    if not isinstance(data, dict):
        return _json_error("请求体必须是对象")
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    name = str(data.get("name") or "").strip()[:80]
    if not name:
        return _json_error("模板名不能为空")
    tid = request.match_info["tid"]
    with closing(_connect()) as conn:
        conn.execute("BEGIN IMMEDIATE")
        try:
            row = conn.execute("SELECT name FROM templates WHERE id=?", (tid,)).fetchone()
            if row is None:
                conn.rollback()
                return _json_error("模板不存在", 404)
            old_name = str(row["name"] or "")
            conn.execute(
                "UPDATE templates SET name=?, updated_at=? WHERE id=?",
                (name, time.time(), tid),
            )
            if old_name and old_name != name:
                conn.execute("UPDATE runs SET template_name=? WHERE template_id=?", (name, tid))
                conn.execute("UPDATE prompts SET template=? WHERE template=?", (name, old_name))
                conn.execute("UPDATE prompt_packs SET template=? WHERE template=?", (name, old_name))
            conn.commit()
        except Exception:
            conn.rollback()
            raise
    return web.json_response({"ok": True, "name": name})


@routes.delete("/workbench/api/templates/{tid}")
async def api_template_delete(request: web.Request) -> web.Response:
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    if not _delete_template(request.match_info["tid"]):
        return _json_error("模板不存在", 404)
    return web.json_response({"ok": True})


_TEMPLATE_ID_RE = re.compile(r"^[A-Za-z0-9_-]{1,64}$")


def _sanitize_manifest(manifest: Any) -> dict:
    """校验/清洗模板 manifest：min/max/step 只允许合法数字（step 额外允许 'any'）。"""
    base = manifest if isinstance(manifest, dict) else {}
    params = base.get("params")
    if not isinstance(params, list):
        params = []
    cleaned: list[dict] = []
    for spec in params:
        if not isinstance(spec, dict):
            continue
        item = dict(spec)
        if item.get("type") == "select" and _looks_like_image_param(item):
            item["type"] = "image"
            item["default"] = ""
            item["options"] = None
            item.pop("option_notes", None)
        elif item.get("type") == "image":
            item["default"] = ""
            item["options"] = None
            item.pop("option_notes", None)
        options = item.get("options")
        notes = item.get("option_notes")
        if item.get("type") == "select" and isinstance(options, list) and isinstance(notes, dict):
            valid = {
                str(value) for value in options
                if isinstance(value, (str, int, float, bool)) and not (isinstance(value, float) and not math.isfinite(value))
            }
            clean_notes: dict[str, str] = {}
            for key, value in list(notes.items())[:500]:
                if not isinstance(key, str) or not isinstance(value, str):
                    continue
                clean_key = key.strip()[:120]
                clean_value = value.strip()[:160]
                if clean_key in valid and clean_key not in clean_notes and clean_value:
                    clean_notes[clean_key] = clean_value
            if clean_notes:
                item["option_notes"] = clean_notes
            else:
                item.pop("option_notes", None)
        else:
            item.pop("option_notes", None)
        for field in ("min", "max", "step"):
            value = item.get(field)
            if field == "step" and isinstance(value, str) and value.strip().lower() == "any":
                item[field] = "any"
                continue
            if value is None or value == "":
                item[field] = None
                continue
            if isinstance(value, bool):
                item[field] = None
                continue
            try:
                number = float(value)
            except (TypeError, ValueError):
                item[field] = None
                continue
            if not math.isfinite(number):
                item[field] = None
                continue
            item[field] = int(number) if number.is_integer() else number
        cleaned.append(item)
    result = dict(base)
    result["params"] = cleaned
    result.setdefault("version", 1)
    return result


_LORA_NOTES_CACHE: dict[str, Any] = {"sig": None, "notes": {}}


def _lora_notes_catalog() -> dict[str, str]:
    """通用选项释义目录（workbench/lora_notes.json：文件名 -> 中文释义）。

    不绑定具体工作流；任何模板的 select 选项只要命中目录里的文件名就会自动带中文释义。
    """
    path = os.path.join(_DATA_DIR, "lora_notes.json")
    try:
        st = os.stat(path)
        sig = (st.st_mtime_ns, st.st_size)
    except OSError:
        return {}
    if _LORA_NOTES_CACHE.get("sig") == sig:
        return _LORA_NOTES_CACHE.get("notes") or {}
    notes: dict[str, str] = {}
    try:
        with open(path, "r", encoding="utf-8") as handle:
            raw = json.load(handle)
        if isinstance(raw, dict):
            for key, value in raw.items():
                if isinstance(key, str) and isinstance(value, str):
                    clean_key = key.strip()
                    clean_value = value.strip()[:160]
                    if clean_key and clean_value:
                        notes[clean_key] = clean_value
    except (OSError, ValueError):
        notes = {}
    _LORA_NOTES_CACHE["sig"] = sig
    _LORA_NOTES_CACHE["notes"] = notes
    return notes


def _apply_option_catalog_notes(manifest: dict) -> None:
    """给任意模板的 select 参数补充目录中的中文释义；模板里已有显式释义优先保留。"""
    if not isinstance(manifest, dict):
        return
    catalog = _lora_notes_catalog()
    if not catalog:
        return
    for spec in manifest.get("params") or []:
        if not isinstance(spec, dict) or spec.get("type") != "select":
            continue
        options = spec.get("options")
        if not isinstance(options, list) or not options:
            continue
        existing = spec.get("option_notes")
        existing_map = existing if isinstance(existing, dict) else {}
        merged: dict[str, str] = {}
        for option in options:
            key = str(option)
            note = existing_map.get(key)
            if not (isinstance(note, str) and note.strip()):
                note = catalog.get(key)
            if isinstance(note, str) and note.strip():
                merged[key] = note.strip()[:160]
        if merged:
            spec["option_notes"] = merged


def _clean_manifest_params(prompt: dict, raw_params: Any) -> list[dict]:
    """校验发布/恢复的参数清单：节点/输入必须存在，类型/key 合法且唯一，保留数值范围。"""
    if not isinstance(raw_params, list):
        raise ValueError("参数清单格式不对")
    cleaned: list[dict] = []
    seen_keys: set[str] = set()
    for spec in raw_params:
        if not isinstance(spec, dict):
            raise ValueError("参数清单格式不对")
        node_id = spec.get("node")
        input_name = spec.get("input")
        if isinstance(node_id, bool) or not isinstance(node_id, (str, int)) or str(node_id) == "":
            raise ValueError("参数清单格式不对")
        node_id = str(node_id)
        if not isinstance(input_name, str) or not input_name:
            raise ValueError("参数清单格式不对")
        node = prompt.get(node_id)
        if not isinstance(node, dict) or not isinstance(node.get("inputs"), dict):
            raise ValueError(f"工作流里没有节点 {node_id}")
        if input_name not in node["inputs"]:
            raise ValueError(f"节点 {node_id} 没有输入 {input_name}")

        kind = spec.get("type") or "text"
        if kind not in ("text", "number", "bool", "select", "image"):
            kind = "text"
        raw_key = spec.get("key")
        if raw_key is not None and not isinstance(raw_key, str):
            raise ValueError("参数 key 格式不对")
        if isinstance(raw_key, str) and raw_key.strip():
            key = raw_key.strip()
        else:
            key = f"{node_id}.{input_name}"
        if len(key) > 120:
            raise ValueError("参数 key 太长")
        if key in seen_keys:
            raise ValueError(f"参数 key 重复：{key}")
        seen_keys.add(key)
        options = spec.get("options")
        if isinstance(options, list):
            options = [
                item for item in options
                if isinstance(item, (str, int, float, bool)) and not (isinstance(item, float) and not math.isfinite(item))
            ][:500]
        else:
            options = None
        cleaned.append({
            "key": key,
            "node": node_id,
            "input": input_name,
            "label": str(spec.get("label") or input_name)[:60],
            "type": kind,
            "default": spec.get("default"),
            "options": options,
            "option_notes": spec.get("option_notes"),
            "min": spec.get("min"),
            "max": spec.get("max"),
            "step": spec.get("step"),
            "multiline": bool(spec.get("multiline")),
            "integer": bool(spec.get("integer")),
            "random": bool(spec.get("random")) if "random" in spec else (
                kind == "number" and "seed" in f"{key} {input_name}".lower()
            ),
        })
    if not cleaned:
        raise ValueError("没有勾选任何参数")
    return _sanitize_manifest({"params": cleaned})["params"]


@routes.post("/workbench/api/publish")
async def api_publish(request: web.Request) -> web.Response:
    try:
        data = await request.json()
    except json.JSONDecodeError:
        return _json_error("请求体不是合法 JSON")
    if not isinstance(data, dict):
        return _json_error("请求体必须是对象")
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked

    name = str(data.get("name") or "未命名模板").strip()[:80] or "未命名模板"
    prompt = data.get("prompt")
    manifest = data.get("manifest") or {}
    params = manifest.get("params") if isinstance(manifest, dict) else None
    requested_id = data.get("id")
    if requested_id not in (None, "") and not _TEMPLATE_ID_RE.fullmatch(str(requested_id)):
        return _json_error("模板 id 格式不合法")

    if not isinstance(prompt, dict) or not prompt:
        return _json_error("缺少工作流（API 格式）")
    if not isinstance(params, list) or not params:
        return _json_error("没有勾选任何参数")
    try:
        cleaned = _clean_manifest_params(prompt, params)
    except ValueError as exc:
        return _json_error(str(exc))

    source = str(data.get("source") or "").strip()[:200] or None
    _normalize_param_labels(prompt, cleaned)
    _apply_option_catalog_notes({"params": cleaned})
    # 发布时也不带画布里的提示词，手机打开就是空白
    _blank_text_params(prompt, cleaned)
    tid, created = _save_template(
        name, prompt, {"version": 1, "params": cleaned}, requested_id or None, source
    )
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
    if not isinstance(data, dict):
        return _json_error("请求体必须是对象")

    row = _get_template(str(data.get("template_id") or ""))
    if row is None:
        return _json_error("模板不存在", 404)
    access = _request_access(request)
    if not _template_allowed(access, row["id"]):
        return _json_error("没有使用这个模板的权限", 403)

    values = data.get("params") or {}
    if not isinstance(values, dict):
        return _json_error("params 必须是对象")
    try:
        template_prompt = json.loads(row["prompt_json"])
        template_manifest = json.loads(row["manifest_json"] or "{}")
    except (TypeError, ValueError):
        return _json_error("模板数据损坏，请重新发布这个工作流", 500)
    if (
        not isinstance(template_prompt, dict)
        or not template_prompt
        or not isinstance(template_manifest, dict)
        or not isinstance(template_manifest.get("params", []), list)
    ):
        return _json_error("模板数据损坏，请重新发布这个工作流", 500)
    specs = [spec for spec in (template_manifest.get("params") or []) if isinstance(spec, dict)]
    if not access["admin"]:
        values = _guest_values(specs, values)
    # 参考图参数必须是服务端已知归属的 input 文件名，拒绝路径和别人的文件
    viewer_owner = _view_owner(request)
    for spec in specs:
        if spec.get("type") != "image":
            continue
        key = spec.get("key") or f"{spec.get('node')}.{spec.get('input')}"
        raw_value = values.get(key)
        if raw_value in (None, ""):
            # 客户端没传时校验模板里实际会用的烘焙值，避免旧备份/脏数据绕过归属检查
            node = template_prompt.get(str(spec.get("node")))
            node_inputs = node.get("inputs") if isinstance(node, dict) else None
            raw_value = node_inputs.get(spec.get("input")) if isinstance(node_inputs, dict) else None
        if raw_value in (None, ""):
            continue
        if not isinstance(raw_value, str) or _safe_path_component(raw_value) is None:
            return _json_error(f"{spec.get('label') or '图片'}：文件名非法")
        if viewer_owner is not None and not _image_allowed(
            viewer_owner, {"type": "input", "filename": raw_value}
        ):
            return _json_error(f"{spec.get('label') or '图片'}：没有这张参考图的权限", 403)
    try:
        batch = max(1, min(MAX_BATCH, int(data.get("batch") or 1)))
    except (TypeError, ValueError):
        batch = 1

    raw_random_seeds = data.get("random_seeds")
    random_seed_keys: set[str] | None = None
    if isinstance(raw_random_seeds, list):
        random_seed_keys = {
            str(item or "").strip()
            for item in raw_random_seeds
            if str(item or "").strip()
        }

    owner = _request_owner(request)
    if not _heavy_rate_ok("generate", owner):
        return _json_error("提交生成过于频繁，请稍后再试", 429)

    # 扩写模型可能还占着显存：提交生成前先释放，避免和 ComfyUI 争 8G 显存
    await _ollama_unload()

    try:
        run_id = _create_run(
            row["id"], row["name"], values, batch, owner,
            addr=_request_addr(request),
        )
    except RunLimitError as exc:
        return _json_error(str(exc), 429)
    _ACTIVE_RUNS.add(run_id)
    try:
        task = asyncio.create_task(
            _run_batch(
                run_id,
                dict(row),
                values,
                batch,
                bool(data.get("vary_seed")),
                owner,
                random_seed_keys=random_seed_keys,
            )
        )
    except Exception:
        _ACTIVE_RUNS.discard(run_id)
        _CANCEL_RUNS.discard(run_id)
        raise
    _TASKS.add(task)

    def _finished_task(done_task: asyncio.Task) -> None:
        _TASKS.discard(done_task)
        _ACTIVE_RUNS.discard(run_id)

    task.add_done_callback(_finished_task)
    return web.json_response({"ok": True, "run_id": run_id, "batch": batch})


def _backup_timestamp(value: Any, default: float) -> float:
    if value is None or isinstance(value, bool):
        return default
    try:
        number = float(value)
    except (TypeError, ValueError):
        return default
    if not math.isfinite(number) or number < 0 or number > 4102444800:
        return default
    return number


def _export_payload() -> dict:
    """导出完整备份：模板 + 提示词全部字段（含 disabled/owner/分类）+ 收藏。

    不导出任何登录凭据、访问令牌或设备身份；旧版本备份里的相关字段恢复时直接忽略。
    """
    with closing(_connect()) as conn:
        # 显式只读事务：四张表必须来自同一个快照，避免导出到一半有写入导致跨表不一致。
        conn.execute("BEGIN")
        template_rows = conn.execute("SELECT * FROM templates ORDER BY created_at").fetchall()
        prompt_rows = conn.execute(
            "SELECT id, text, label, kind, template, owner, shared, disabled, created_at,"
            " updated_at, category, parent_id, themes, themed_at, category_locked"
            " FROM prompts ORDER BY created_at ASC, id ASC"
        ).fetchall()
        favorite_rows = conn.execute(
            "SELECT key, owner, created_at FROM favorites ORDER BY created_at ASC, key ASC"
        ).fetchall()
        pack_rows = conn.execute(
            "SELECT * FROM prompt_packs ORDER BY created_at ASC, id ASC"
        ).fetchall()
        conn.commit()
    templates = []
    for row in template_rows:
        try:
            prompt = json.loads(row["prompt_json"])
            manifest = json.loads(row["manifest_json"])
            if not isinstance(prompt, dict) or not prompt or not isinstance(manifest, dict):
                raise ValueError("template json is not an object")
        except (TypeError, ValueError):
            LOGGER.warning("workbench: skip malformed template %s while exporting backup", row["id"])
            continue
        templates.append({
            "id": row["id"],
            "name": row["name"],
            "source": row["source"],
            "prompt": prompt,
            "manifest": manifest,
            "created_at": row["created_at"],
            "updated_at": row["updated_at"],
        })
    prompts = []
    for row in prompt_rows:
        prompts.append({
            "id": row["id"],
            "text": row["text"],
            "label": row["label"],
            "kind": _prompt_kind(row["kind"]),
            "template": row["template"],
            "owner": row["owner"] if row["owner"] is not None else None,
            "shared": bool(row["shared"]),
            "disabled": bool(row["disabled"]),
            "created_at": row["created_at"],
            "updated_at": row["updated_at"] or row["created_at"],
            "category": str(row["category"] or ""),
            "parent_id": str(row["parent_id"] or ""),
            "themes": _prompt_themes(row["themes"]),
            "themed_at": float(row["themed_at"] or 0.0),
            "category_locked": bool(row["category_locked"]) if "category_locked" in row.keys() else False,
        })
    favorites = [
        {"key": str(row["key"] or ""), "owner": row["owner"] if row["owner"] is not None else "", "created_at": row["created_at"]}
        for row in favorite_rows
        if str(row["key"] or "").strip()
    ]
    packs = []
    for row in pack_rows:
        slots, supplements = _pack_load(row)
        if not slots and not supplements:
            continue
        packs.append({
            "id": row["id"],
            "name": row["name"],
            "description": row["description"] or "",
            "template": row["template"],
            "owner": row["owner"] if row["owner"] is not None else None,
            "shared": bool(row["shared"]),
            "disabled": bool(row["disabled"]),
            "slots": slots,
            "supplements": supplements,
            "created_at": row["created_at"],
            "updated_at": row["updated_at"],
        })
    return {
        "version": 4,
        "exported_at": time.time(),
        "templates": templates,
        "prompts": prompts,
        "favorites": favorites,
        "packs": packs,
    }


def _pre_restore_backup() -> str:
    """导入前把当前模板 + 提示词存一份，恢复错了还能退回来。"""
    payload = _export_payload()
    target_dir = os.path.join(_DATA_DIR, "backups")
    os.makedirs(target_dir, exist_ok=True)
    path = os.path.join(
        target_dir,
        "pre-restore-" + time.strftime("%Y%m%d-%H%M%S") + "-" + uuid.uuid4().hex[:6] + ".json",
    )
    tmp = path + "." + uuid.uuid4().hex[:6] + ".tmp"
    try:
        with open(tmp, "w", encoding="utf-8") as handle:
            json.dump(payload, handle, ensure_ascii=False, indent=2)
        os.replace(tmp, path)
    except Exception:
        try:
            os.remove(tmp)
        except OSError:
            pass
        raise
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


async def _restore_backup_data(data: dict, request: web.Request) -> web.Response:
    raw_version = data.get("version")
    if raw_version in (None, ""):
        payload_version = 2
    else:
        try:
            payload_version = int(raw_version)
        except (TypeError, ValueError):
            return _json_error("备份版本号不合法")
    for field in ("templates", "prompts", "favorites", "packs"):
        value = data.get(field)
        if value is not None and not isinstance(value, list):
            return _json_error(f"备份字段 {field} 必须是数组")
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked

    try:
        pre_restore = _pre_restore_backup()
    except (OSError, ValueError, sqlite3.Error) as exc:
        return _json_error(f"导入前的自动备份失败：{exc}", 500)

    restored = 0
    skipped = 0
    now = time.time()
    legacy_shared_default = payload_version < 3
    with closing(_connect()) as conn:
        conn.execute("BEGIN IMMEDIATE")
        try:
            for template in data.get("templates") or []:
                if not isinstance(template, dict):
                    skipped += 1
                    continue
                name = str(template.get("name") or "").strip()[:80]
                prompt = template.get("prompt")
                if not name or not isinstance(prompt, dict) or not prompt:
                    skipped += 1
                    continue
                tid_candidate = str(template.get("id") or "")
                tid = tid_candidate if _TEMPLATE_ID_RE.fullmatch(tid_candidate) else uuid.uuid4().hex[:12]
                raw_manifest = template.get("manifest")
                if not isinstance(raw_manifest, dict):
                    skipped += 1
                    continue
                try:
                    cleaned_params = _clean_manifest_params(prompt, raw_manifest.get("params"))
                except ValueError:
                    skipped += 1
                    continue
                manifest = _sanitize_manifest(raw_manifest)
                manifest["params"] = cleaned_params
                _normalize_param_labels(prompt, cleaned_params)
                _blank_text_params(prompt, cleaned_params)
                source_value = str(template.get("source") or "").strip()[:200] or None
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
                        _backup_timestamp(template.get("created_at"), now),
                        now,
                        source_value,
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
                prompt_id_candidate = str(prompt.get("id") or "")
                raw_owner = prompt.get("owner")
                if raw_owner is None or str(raw_owner).strip() in ("", "旧设备"):
                    owner_value = None
                else:
                    owner_value = str(raw_owner).strip()[:80]
                shared = _as_flag(prompt.get("shared", legacy_shared_default))
                kind = _prompt_kind(prompt.get("kind"))
                disabled = _as_flag(prompt.get("disabled", False))
                dedupe_key = _prompt_dedupe_key(text) or None
                scope = _prompt_dedupe_scope(owner_value, shared)
                prompt_created = _backup_timestamp(prompt.get("created_at"), now)
                prompt_updated = _backup_timestamp(prompt.get("updated_at"), prompt_created)
                prompt_themes = _prompt_themes(prompt.get("themes"))
                prompt_themed_at = (
                    _backup_timestamp(prompt.get("themed_at"), prompt_updated)
                    if prompt_themes
                    else 0.0
                )
                cur = conn.execute(
                    "INSERT OR IGNORE INTO prompts"
                    "(id, text, label, kind, template, owner, shared, disabled, created_at,"
                    " updated_at, category, parent_id, dedupe_key, dedupe_scope, themes, themed_at,"
                    " category_locked)"
                    " VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    (
                        prompt_id_candidate
                        if _TEMPLATE_ID_RE.fullmatch(prompt_id_candidate)
                        else uuid.uuid4().hex[:12],
                        text[:8000],
                        str(prompt.get("label") or "").strip()[:60] or None,
                        kind,
                        str(prompt.get("template") or "").strip()[:60] or None,
                        owner_value,
                        1 if shared else 0,
                        1 if disabled else 0,
                        prompt_created,
                        prompt_updated,
                        str(prompt.get("category") or "")[:32] if kind == "positive" else "",
                        str(prompt.get("parent_id") or "")[:32] or None,
                        dedupe_key,
                        scope,
                        json.dumps(prompt_themes, ensure_ascii=False),
                        prompt_themed_at,
                        1 if _as_flag(prompt.get("category_locked")) else 0,
                    ),
                )
                if cur.rowcount > 0:
                    restored += 1
                else:
                    skipped += 1
            for favorite in data.get("favorites") or []:
                if isinstance(favorite, str):
                    key = favorite.strip()
                    owner_value = None
                    created_at = now
                elif isinstance(favorite, dict):
                    key = str(favorite.get("key") or "").strip()
                    raw_owner = favorite.get("owner")
                    owner_value = None if raw_owner in (None, "") else str(raw_owner).strip()[:80]
                    created_at = _backup_timestamp(favorite.get("created_at"), now)
                else:
                    skipped += 1
                    continue
                if not key:
                    skipped += 1
                    continue
                conn.execute(
                    "INSERT OR IGNORE INTO favorites(key, created_at, owner) VALUES(?,?,?)",
                    (key, created_at, owner_value),
                )
            for pack in data.get("packs") or []:
                if not isinstance(pack, dict):
                    skipped += 1
                    continue
                pack_name = str(pack.get("name") or "").strip()[:60]
                pack_id_candidate = str(pack.get("id") or "")
                pack_id = (
                    pack_id_candidate
                    if _PACK_ID_RE.fullmatch(pack_id_candidate)
                    else uuid.uuid4().hex[:12]
                )
                slots = _normalize_pack_slots(pack.get("slots"))
                supplements = _normalize_pack_supplements(pack.get("supplements"))
                if not pack_name or (not slots and not supplements):
                    skipped += 1
                    continue
                raw_owner = pack.get("owner")
                if raw_owner is None or str(raw_owner).strip() in ("", "旧设备"):
                    pack_owner = None
                else:
                    pack_owner = str(raw_owner).strip()[:80]
                pack_created = _backup_timestamp(pack.get("created_at"), now)
                pack_updated = _backup_timestamp(pack.get("updated_at"), pack_created)
                cur = conn.execute(
                    """INSERT OR IGNORE INTO prompt_packs(id,name,description,template,owner,shared,disabled,slots_json,created_at,updated_at)
                       VALUES(?,?,?,?,?,?,?,?,?,?)""",
                    (
                        pack_id,
                        pack_name,
                        str(pack.get("description") or "").strip()[:300],
                        str(pack.get("template") or "").strip()[:80] or None,
                        pack_owner,
                        1 if _as_flag(pack.get("shared", False)) else 0,
                        1 if _as_flag(pack.get("disabled", False)) else 0,
                        _pack_store_json(slots, supplements),
                        pack_created,
                        pack_updated,
                    ),
                )
                if cur.rowcount > 0:
                    restored += 1
                else:
                    skipped += 1
            conn.commit()
        except Exception:
            conn.rollback()
            raise
    # 旧备份里可能是完整正向提示词，按新版规则迁移一次；_backfill 现在不会删除无法归类的旧行。
    _backfill_prompt_categories(force=True)
    _migrate_prompt_dedupe_keys()
    _dedupe_prompts(None)
    _migrate_prompt_dedupe_keys()
    _schedule_theme_backfill_startup()

    return web.json_response({"ok": True, "restored": restored, "skipped": skipped, "pre_restore": pre_restore})


@routes.post("/workbench/api/backup")
async def api_backup_restore(request: web.Request) -> web.Response:
    try:
        data = await request.json()
    except json.JSONDecodeError:
        return _json_error("请求体不是合法 JSON")
    if not isinstance(data, dict):
        return _json_error("备份格式不对")
    return await _restore_backup_data(data, request)


@routes.get("/workbench/api/backup/pre-restore")
async def api_pre_restore_list(request: web.Request) -> web.Response:
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    return web.json_response({"ok": True, "items": _list_pre_restore_backups()})


_PRE_RESTORE_RE = re.compile(r"^pre-restore-[0-9]{8}-[0-9]{6}-[0-9a-f]{6}\.json$")


def _pre_restore_path(name: str) -> str | None:
    if not _PRE_RESTORE_RE.fullmatch(str(name or "")):
        return None
    target_dir = os.path.join(_DATA_DIR, "backups")
    path = os.path.join(target_dir, name)
    try:
        if os.path.dirname(os.path.abspath(path)) != os.path.abspath(target_dir) or not os.path.isfile(path):
            return None
    except OSError:
        return None
    return path


@routes.get("/workbench/api/backup/pre-restore/{name}")
async def api_pre_restore_download(request: web.Request) -> web.Response:
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    path = _pre_restore_path(request.match_info["name"])
    if path is None:
        return _json_error("备份不存在", 404)
    try:
        with open(path, "r", encoding="utf-8") as handle:
            text = handle.read()
    except OSError:
        return _json_error("读取备份失败", 500)
    return web.Response(
        text=text,
        content_type="application/json",
        headers={"Content-Disposition": f'attachment; filename="{os.path.basename(path)}"'},
    )


@routes.post("/workbench/api/backup/pre-restore/{name}/restore")
async def api_pre_restore_restore(request: web.Request) -> web.Response:
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    path = _pre_restore_path(request.match_info["name"])
    if path is None:
        return _json_error("备份不存在", 404)
    try:
        with open(path, "r", encoding="utf-8") as handle:
            payload = json.load(handle)
    except (OSError, ValueError):
        return _json_error("备份文件损坏，无法读取", 400)
    if not isinstance(payload, dict):
        return _json_error("备份格式不对")
    return await _restore_backup_data(payload, request)


def _list_pre_restore_backups() -> list[dict]:
    target_dir = os.path.join(_DATA_DIR, "backups")
    items: list[dict] = []
    try:
        names = os.listdir(target_dir)
    except OSError:
        return items
    for name in sorted(names, reverse=True):
        if not _PRE_RESTORE_RE.fullmatch(name):
            continue
        full = os.path.join(target_dir, name)
        try:
            stat = os.stat(full)
        except OSError:
            continue
        if not os.path.isfile(full):
            continue
        items.append({
            "name": name,
            "size": stat.st_size,
            "created_at": stat.st_mtime,
            "download_url": f"/workbench/api/backup/pre-restore/{name}",
            "restore_url": f"/workbench/api/backup/pre-restore/{name}/restore",
        })
    return items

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


def _clear_thumbnail_cache() -> None:
    """清掉服务端缩略图缓存文件；源图删除/磁盘清理后调用，避免孤立缩略图长期占盘。"""
    try:
        if not os.path.isdir(_THUMB_DIR):
            return
        for name in os.listdir(_THUMB_DIR):
            path = os.path.join(_THUMB_DIR, name)
            if os.path.isfile(path):
                try:
                    os.remove(path)
                except OSError:
                    pass
    except OSError:
        LOGGER.debug("workbench: clear thumbnail cache failed", exc_info=True)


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
    try:
        data = await request.json()
    except json.JSONDecodeError:
        return _json_error("请求体不是合法 JSON")
    if not isinstance(data, dict):
        return _json_error("请求体格式不对")
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked

    root = os.path.realpath(_output_root())
    dry_run = bool(data.get("dry_run"))
    rel_raw = str(data.get("path") or "").replace("\\", "/")
    older = data.get("older_than_days")
    cutoff = 0.0
    if rel_raw.strip("/"):
        rel = rel_raw.strip("/")
        if rel.startswith("/") or re.match(r"^[A-Za-z]:", rel):
            return _json_error("路径不合法")
        parts = rel.split("/")
        if any(_safe_path_component(part) is None for part in parts):
            return _json_error("路径不合法")
        target = os.path.realpath(os.path.join(root, *parts))
        try:
            if os.path.commonpath([root, target]) != root or target == root or not os.path.isdir(target):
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
        _DELETED_IMAGE_KEYS.update(keys)
        _prune_runs(keys)
        with closing(_connect()) as conn:
            conn.executemany("DELETE FROM favorites WHERE key=?", [(key,) for key in keys])
            conn.commit()
        _DISK_CACHE.update({"at": 0.0, "data": None})
        _clear_thumbnail_cache()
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
            "lan": bool(config.get("lan", True)),
        },
    })


@routes.patch("/workbench/api/config")
async def api_config_update(request: web.Request) -> web.Response:
    try:
        data = await request.json()
    except json.JSONDecodeError:
        return _json_error("请求体不是合法 JSON")
    if not isinstance(data, dict) or "auto_sync" not in data:
        return _json_error("只支持修改 auto_sync")
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    value = bool(data["auto_sync"])
    if not _save_config_key("auto_sync", value):
        return _json_error("配置文件损坏或无法写入，未修改配置", 500)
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
        except (TypeError, ValueError):
            continue
        if not isinstance(prompt, dict):
            continue
        for node in prompt.values():
            if not isinstance(node, dict):
                continue
            inputs = node.get("inputs") or {}
            if not isinstance(inputs, dict):
                continue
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

    loop = asyncio.get_running_loop()
    admin = _request_access(request)["admin"]
    if admin:
        # Tailscale CLI 是子进程且可能卡 8 秒，必须离开事件循环；普通账号根本不需要这项数据
        status["tailscale"] = await loop.run_in_executor(
            None, lambda: _cached("tailscale", 15.0, _tailscale_info)
        )
    # nvidia-smi 是子进程（50~300ms，GPU 忙时更久），必须离开事件循环，并缓存 2.5 秒
    status["load"] = await loop.run_in_executor(
        None, lambda: _cached("system_load", 2.5, _system_load)
    )
    if not admin:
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


async def _queue_prompt_sets() -> tuple[set[str] | None, set[str] | None]:
    """读取 ComfyUI 当前 queue_running / queue_pending 的 prompt_id；读不到返回 (None, None) 走兼容兜底。"""
    timeout = aiohttp.ClientTimeout(total=3, connect=2, sock_read=2)
    try:
        async with aiohttp.ClientSession(timeout=timeout) as session:
            async with session.get(f"{_base_url()}/queue") as resp:
                if resp.status != 200:
                    return None, None
                data = await resp.json()
    except Exception:  # noqa: BLE001 - 队列读取失败不能拖垮任务列表
        LOGGER.debug("workbench: read queue state failed", exc_info=True)
        return None, None

    def ids(key: str) -> set[str]:
        out: set[str] = set()
        for entry in data.get(key) or []:
            if isinstance(entry, (list, tuple)) and len(entry) > 1 and entry[1]:
                out.add(str(entry[1]))
        return out

    return ids("queue_running"), ids("queue_pending")


async def _queue_running_prompts() -> set[str] | None:
    """兼容旧调用：只返回 queue_running 中的 prompt_id。"""
    running, _ = await _queue_prompt_sets()
    return running


@routes.get("/workbench/api/runs")
async def api_runs(request: web.Request) -> web.Response:
    try:
        limit = int(request.rel_url.query.get("limit", 20))
    except ValueError:
        limit = 20
    limit = max(1, min(limit, 100))
    before: float | None = None
    raw_before = request.rel_url.query.get("before")
    if raw_before:
        try:
            before = float(raw_before)
        except ValueError:
            return _json_error("before 参数不合法")
    before_id = str(request.rel_url.query.get("before_id") or "").strip() or None
    running_prompts, pending_prompts = await _queue_prompt_sets()
    runs = _list_runs(
        limit, _view_owner(request), running_prompts,
        pending_prompts=pending_prompts, before=before, before_id=before_id,
    )
    next_before = runs[-1]["created_at"] if len(runs) >= limit and runs else None
    next_before_id = runs[-1]["id"] if len(runs) >= limit and runs else None
    return web.json_response({
        "ok": True,
        "runs": runs,
        "next_before": next_before,
        "next_before_id": next_before_id,
    })


_WINDOWS_RESERVED_NAMES = {
    "CON", "PRN", "AUX", "NUL",
    *(f"COM{i}" for i in range(1, 10)),
    *(f"LPT{i}" for i in range(1, 10)),
}


def _safe_path_component(raw: Any) -> str | None:
    """单个路径分量：拒绝分隔符、盘符/ADS、NUL/控制字符、Windows 保留名与尾部空格/点。"""
    if not isinstance(raw, str) or not raw:
        return None
    if any(ord(ch) < 32 for ch in raw):
        return None
    if "/" in raw or "\\" in raw or ":" in raw:
        return None
    trimmed = raw.rstrip(" .")
    if trimmed in ("", ".", "..") or trimmed != raw:
        return None
    if trimmed.split(".", 1)[0].upper() in _WINDOWS_RESERVED_NAMES:
        return None
    return raw


def _canonical_subfolder(raw: Any) -> str | None:
    text = str(raw or "").replace("\\", "/")
    if text.startswith("/") or re.match(r"^[A-Za-z]:", text):
        return None
    if not text:
        return ""
    parts: list[str] = []
    for part in text.split("/"):
        comp = _safe_path_component(part)
        if comp is None:
            return None
        parts.append(comp)
    return "/".join(parts)


def _canonical_image_key(image: dict) -> str | None:
    if not isinstance(image, dict):
        return None
    kind = str(image.get("type") or "output").strip().lower()
    if not re.fullmatch(r"[a-z][a-z0-9_-]{0,31}", kind):
        return None
    filename = _safe_path_component(str(image.get("filename") or ""))
    if filename is None:
        return None
    subfolder = _canonical_subfolder(image.get("subfolder"))
    if subfolder is None:
        return None
    return f"{kind}/{subfolder}/{filename}"


def _image_source_path(image: dict) -> str | None:
    """把 {filename, subfolder, type} 还原成磁盘路径，取不到返回 None。"""
    filename = _safe_path_component(str(image.get("filename") or ""))
    if filename is None:
        return None
    subfolder = _canonical_subfolder(image.get("subfolder"))
    if subfolder is None:
        return None
    kind = str(image.get("type") or "output").strip().lower()
    try:
        base = folder_paths.get_directory_by_type(kind)
    except Exception:
        return None
    if not base:
        return None
    base = os.path.realpath(base)
    parts = subfolder.split("/") if subfolder else []
    target = os.path.realpath(os.path.join(base, *parts, filename))
    try:
        if os.path.commonpath([base, target]) != base:
            return None
    except ValueError:
        return None
    return target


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


def _gallery_images(items: list) -> list:
    """批量生成按新图在前排列：后提交的 item、单条内后出的图优先，再去重。"""
    images: list = []
    for item in reversed(items):
        if not isinstance(item, dict):
            continue
        item_images = item.get("images") or []
        if isinstance(item_images, list):
            images.extend(reversed(item_images))
    return _dedupe_images(images)


@routes.get("/workbench/api/gallery")
async def api_gallery(request: web.Request) -> web.Response:
    try:
        limit = int(request.rel_url.query.get("limit", 60))
    except ValueError:
        limit = 60
    limit = max(1, min(limit, 200))
    before: float | None = None
    raw_before = request.rel_url.query.get("before")
    if raw_before:
        try:
            before = float(raw_before)
        except ValueError:
            return _json_error("before 参数不合法")

    runs: list[dict] = []
    manifests: dict[str, list[dict]] = {}
    seen_images: set[str] = set()
    owner = _view_owner(request)
    clauses: list[str] = []
    where_params: list = []
    if owner is not None:
        clauses.append("owner=?")
        where_params.append(owner)
    before_id = str(request.rel_url.query.get("before_id") or "").strip() or None
    if before is not None:
        if before_id:
            clauses.append("(created_at<? OR (created_at=? AND id<?))")
            where_params.extend([before, before, before_id])
        else:
            clauses.append("created_at<?")
            where_params.append(before)
    where = (" WHERE " + " AND ".join(clauses)) if clauses else ""
    with closing(_connect()) as conn:
        for row in conn.execute("SELECT id, manifest_json FROM templates"):
            try:
                manifest = json.loads(row["manifest_json"])
                params = manifest.get("params") if isinstance(manifest, dict) else []
                manifests[row["id"]] = [spec for spec in (params or []) if isinstance(spec, dict)]
            except (TypeError, ValueError):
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
        run_items = _load_run_items(row["items_json"])
        # 同一张图在多个 batch 里被引用时只算一次（缓存命中会产生这种记录）
        images = _gallery_images(run_items)
        images = [image for image in images if _fav_key(image) not in seen_images]
        if not images:
            continue
        seen_images.update(_fav_key(image) for image in images)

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
    all_images = [image for run in runs for image in run["images"]]
    if all_images:
        await asyncio.get_running_loop().run_in_executor(None, _attach_image_facts, all_images)
    next_before = rows[-1]["created_at"] if len(rows) >= limit and rows else None
    next_before_id = rows[-1]["id"] if len(rows) >= limit and rows else None
    return web.json_response({
        "ok": True,
        "runs": runs,
        "next_before": next_before,
        "next_before_id": next_before_id,
    })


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
    # 客户端可能传 image/2026-12-08；统一规范化成唯一 key，非法路径返回空串。
    return _canonical_image_key(image) or ""


def _dedupe_images(images: list) -> list:
    """同一张图被多次引用时只保留一份。

    批量生成里如果种子没变，ComfyUI 会命中缓存把同一份输出返回给每一批，
    items 里就会出现 4 条指向同一个文件的记录；图库/计数按「文件」算才对。
    """
    if not isinstance(images, (list, tuple)):
        return []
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
        visible = {key for key, owners in _run_image_index().items() if owner in owners}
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


@routes.post("/workbench/api/favorites/bulk")
async def api_favorite_bulk(request: web.Request) -> web.Response:
    """批量收藏/取消收藏，避免手机端逐张发几十个请求。"""
    try:
        data = await request.json()
    except json.JSONDecodeError:
        return _json_error("请求体不是合法 JSON")
    if not isinstance(data, dict):
        return _json_error("请求体必须是对象")
    raw_items = data.get("items")
    if not isinstance(raw_items, list) or not raw_items:
        return _json_error("缺少要处理的图片")
    items = raw_items[:500]
    viewer_owner = _view_owner(request)
    admin = bool(_request_access(request)["admin"])
    owner = _request_owner(request)
    on = bool(data.get("on"))
    keys: list[str] = []
    for item in items:
        if not isinstance(item, dict) or not item.get("filename"):
            return _json_error("图片参数不合法")
        if not _image_allowed(viewer_owner, item):
            return _json_error("没有访问这张图片的权限", 403)
        key = _fav_key(item)
        if key and key not in keys:
            keys.append(key)
    if not keys:
        return _json_error("缺少要处理的图片")
    now = time.time()
    with closing(_connect()) as conn:
        if on:
            conn.executemany(
                "INSERT OR IGNORE INTO favorites(key, created_at, owner) VALUES(?,?,?)",
                [(key, now, owner) for key in keys],
            )
        elif admin:
            conn.executemany("DELETE FROM favorites WHERE key=?", [(key,) for key in keys])
        else:
            conn.executemany(
                "DELETE FROM favorites WHERE key=? AND (owner=? OR owner IS NULL)",
                [(key, owner) for key in keys],
            )
        conn.commit()
    return web.json_response({"ok": True, "on": on, "updated": len(keys)})


def _prune_runs(keys: set[str], owner: str | None = None) -> None:
    """删掉图片后同步清理 runs，避免图库里留下打不开的坏图。owner 非空时只动自己的记录。"""
    where = " WHERE owner=?" if owner is not None else ""
    params: tuple = (owner,) if owner is not None else ()
    with closing(_connect()) as conn:
        for row in conn.execute(f"SELECT id, status, items_json FROM runs{where}", params).fetchall():
            items = _load_run_items(row["items_json"])
            changed = False
            for item in items:
                images = item.get("images") or []
                kept = [image for image in images if _fav_key(image) not in keys]
                if len(kept) != len(images):
                    item["images"] = kept
                    changed = True
            if not changed:
                continue
            if row["status"] in ("queued", "running") or row["id"] in _ACTIVE_RUNS:
                conn.execute(
                    "UPDATE runs SET items_json=? WHERE id=?",
                    (json.dumps(items, ensure_ascii=False), row["id"]),
                )
            elif any(item.get("images") for item in items):
                conn.execute(
                    "UPDATE runs SET items_json=? WHERE id=?",
                    (json.dumps(items, ensure_ascii=False), row["id"]),
                )
            else:
                conn.execute("DELETE FROM runs WHERE id=?", (row["id"],))
        conn.commit()
    _invalidate_run_image_index()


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
    # 参考图（input）和临时文件不在图库里显示；只允许删除 output 下的图片文件
    for item in items:
        kind = str(item.get("type") or "output").strip().lower()
        filename = str(item.get("filename") or "")
        if kind == "input":
            return _json_error("不能删除上传的参考图", 403)
        if kind != "output" or os.path.splitext(filename)[1].lower() not in _IMAGE_EXT:
            return _json_error("只能删除作品输出目录里的图片文件", 400)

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
        _DELETED_IMAGE_KEYS.update(keys)
        _prune_runs(keys, _view_owner(request))
        # 缩略图文件名带源图 mtime，删图后旧缓存不会再被命中；不要清空全局缩略图，
        # 否则删一张图会让所有人的图库缩略图重新生成。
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
            stream = web.StreamResponse(
                status=response.status,
                headers={
                    **_PRIVATE_NO_CACHE,
                    "Content-Disposition": disposition,
                    "Content-Type": response.headers.get("Content-Type", "application/octet-stream"),
                },
            )
            if response.content_length:
                stream.content_length = response.content_length
            await stream.prepare(request)
            try:
                async for chunk in response.content.iter_chunked(65536):
                    await stream.write(chunk)
                await stream.write_eof()
            except ConnectionError:
                LOGGER.debug("workbench: client left while downloading %s", query.get("filename"))
            return stream


@routes.post("/workbench/api/runs/{rid}/cancel")
async def api_run_cancel(request: web.Request) -> web.Response:
    rid = request.match_info["rid"]
    # 与 _run_batch 的「检查取消 → 提交 → 持久化 prompt_id」临界区互斥：
    # 拿到锁后重新读数据库，绝不会漏掉刚提交的 prompt_id。
    async with _run_lock(rid):
        row = _get_run(rid)
        if row is None:
            return _json_error("任务不存在", 404)
        if not _run_visible(row, _view_owner(request)):
            return _json_error("没有访问这个任务的权限", 403)
        if row["status"] not in ("queued", "running"):
            return web.json_response({"ok": True, "cancelled": False, "reason": "任务已经结束"})
        items = _load_run_items(row["items_json"])
        if rid not in _ACTIVE_RUNS:
            # 没有活跃协程（典型是服务重启后残留的幽灵任务）：直接落库终态，不再等不存在的轮询。
            _finalize_cancelled_items(items)
            final_status = _final_run_status(items, cancelled_by_user=True)
            _CANCEL_RUNS.discard(rid)
            _update_run(rid, final_status, items, finished=True)
            LOGGER.info("workbench: cancelled stale run %s -> %s", rid, final_status)
            return web.json_response({"ok": True, "cancelled": True, "stale": True})
        _CANCEL_RUNS.add(rid)
        prompt_ids = [
            item.get("prompt_id")
            for item in items
            if isinstance(item, dict) and item.get("prompt_id")
        ]

    timeout = aiohttp.ClientTimeout(total=15, connect=5)
    async with aiohttp.ClientSession(timeout=timeout) as session:
        await _cancel_core_prompts(session, prompt_ids)
    return web.json_response({"ok": True, "cancelled": True})


@routes.get("/workbench/api/runs/{rid}")
async def api_run(request: web.Request) -> web.Response:
    row = _get_run(request.match_info["rid"])
    if row is None:
        return _json_error("任务不存在", 404)
    if not _run_visible(row, _view_owner(request)):
        return _json_error("没有访问这个任务的权限", 403)
    items = _load_run_items(row["items_json"])
    for item in items:
        item["images"] = _dedupe_images(item.get("images") or [])
    all_images = [image for item in items for image in item.get("images") or []]
    if all_images:
        await asyncio.get_running_loop().run_in_executor(None, _attach_image_facts, all_images)
    try:
        params = json.loads(row["params_json"] or "{}")
    except (TypeError, ValueError):
        params = {}
    if not isinstance(params, dict):
        params = {}
    return web.json_response({
        "ok": True,
        "run": {
            "id": row["id"],
            "template_id": row["template_id"] or "",
            "template_name": row["template_name"],
            "status": row["status"],
            "items": items,
            "batch": len(items),
            "progress": _run_progress(row["status"], items),
            "params": params,
            "created_at": row["created_at"],
            "finished_at": row["finished_at"],
            "addr": row["addr"] or "",
        },
    })


_MAX_UPLOAD = 32 * 1024 * 1024
_IMAGE_EXTENSIONS = {".png", ".jpg", ".jpeg", ".webp", ".gif", ".bmp"}


async def _read_part_limited(part: Any, limit: int) -> bytes:
    """流式读取 multipart 分段，超过剩余字节额度立即拒绝，避免 chunked 绕过 Content-Length。"""
    buffer = bytearray()
    while True:
        chunk = await part.read_chunk(65536)
        if not chunk:
            break
        if len(buffer) + len(chunk) > limit:
            raise ValueError("too large")
        buffer.extend(chunk)
    return bytes(buffer)


@routes.post("/workbench/api/upload")
async def api_upload(request: web.Request) -> web.Response:
    """上传参考图：只收图片、限制 32MB、服务端重命名并记录归属。

    原来的实现把客户端 multipart 原样转给 ComfyUI：谁都能覆盖别人的 input 文件，
    上传后也没有归属记录，导致任何设备都能按文件名读到别人的参考图。这里改成自己重建
    multipart：丢掉客户端的 overwrite/subfolder/type，文件名由服务端生成。
    """
    owner = _request_owner(request)
    if not _heavy_rate_ok("upload", owner):
        return _json_error("上传过于频繁，请稍后再试", 429)
    global _UPLOAD_INFLIGHT
    with _HEAVY_RATE_LOCK:
        if _UPLOAD_INFLIGHT >= MAX_UPLOAD_CONCURRENCY:
            return _json_error("当前上传人数较多，请稍后重试", 429)
        _UPLOAD_INFLIGHT += 1
    try:
        return await _api_upload_impl(request, owner)
    finally:
        with _HEAVY_RATE_LOCK:
            _UPLOAD_INFLIGHT = max(0, _UPLOAD_INFLIGHT - 1)


async def _api_upload_impl(request: web.Request, owner: str) -> web.Response:
    if request.content_length and request.content_length > _MAX_UPLOAD:
        return _json_error("文件太大（上限 32 MB）", 413)
    try:
        reader = await request.multipart()
    except Exception:  # noqa: BLE001 - 不是 multipart
        return _json_error("需要 multipart/form-data 上传")
    data: bytes | None = None
    filename = ""
    content_type = "application/octet-stream"
    used = 0
    try:
        async for part in reader:
            remaining = _MAX_UPLOAD - used
            if part.name == "image":
                if data is not None:
                    return _json_error("只能上传一张图片", 400)
                filename = part.filename or ""
                content_type = part.headers.get("Content-Type") or "application/octet-stream"
                chunk = await _read_part_limited(part, remaining)
                used += len(chunk)
                data = chunk
            else:
                chunk = await _read_part_limited(part, remaining)
                used += len(chunk)
    except ValueError:
        return _json_error("文件太大（上限 32 MB）", 413)
    if not data:
        return _json_error("缺少 image 文件")
    if len(data) > _MAX_UPLOAD:
        return _json_error("文件太大（上限 32 MB）", 413)
    ext = os.path.splitext(filename)[1].lower()
    if ext not in _IMAGE_EXTENSIONS:
        return _json_error("只支持 png / jpg / webp / gif / bmp", 400)

    owner_tag = re.sub(r"[^A-Za-z0-9_]", "_", owner or "local")[:8] or "local"
    safe_name = f"{owner_tag}_{uuid.uuid4().hex[:10]}{ext}"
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
                    key = _canonical_image_key({
                        "type": kind,
                        "subfolder": subfolder,
                        "filename": name,
                    })
                    if key:
                        _record_input_owner(key, owner)
                except (ValueError, TypeError):
                    LOGGER.debug("workbench: record input owner failed", exc_info=True)
            return web.Response(body=payload, status=resp.status, content_type="application/json")


@routes.post("/workbench/api/tagger")
async def api_tagger(request: web.Request) -> web.Response:
    """WD14 图片反推：把已上传到 input 的图片交给本机 WD14 Tagger 输出标签。"""
    try:
        data = await request.json()
    except json.JSONDecodeError:
        return _json_error("请求体不是合法 JSON")
    if not isinstance(data, dict):
        return _json_error("请求体格式不对")
    owner_key = _request_owner(request)
    if not _heavy_rate_ok("tagger", owner_key):
        return _json_error("图片反推过于频繁，请稍后再试", 429)
    filename = _safe_path_component(data.get("filename"))
    if not filename:
        return _json_error("缺少图片文件名")
    if os.path.splitext(filename)[1].lower() not in _IMAGE_EXTENSIONS:
        return _json_error("只支持 png / jpg / webp / gif / bmp 图片", 400)
    viewer_owner = _view_owner(request)
    if viewer_owner is not None and not _image_allowed(viewer_owner, {"type": "input", "filename": filename}):
        return _json_error("没有这张图片的权限", 403)
    try:
        input_dir = folder_paths.get_input_directory()
    except Exception:  # noqa: BLE001
        input_dir = ""
    if input_dir and not os.path.isfile(os.path.join(input_dir, filename)):
        return _json_error("图片不存在，请重新上传", 404)
    timeout = aiohttp.ClientTimeout(total=180, connect=10)
    try:
        async with aiohttp.ClientSession(timeout=timeout) as session:
            async with session.get(
                f"{_base_url()}/pysssss/wd14tagger/tag",
                params={"filename": filename, "type": "input"},
            ) as resp:
                body = await resp.text()
                if resp.status != 200:
                    LOGGER.warning("workbench: wd14 tagger returned %s: %s", resp.status, body[:200])
                    return _json_error("WD14 反推不可用：请确认 WD14 Tagger 节点已加载且模型已就位", 502)
                try:
                    tags = json.loads(body)
                except ValueError:
                    return _json_error("WD14 返回格式异常", 502)
    except asyncio.TimeoutError:
        return _json_error("WD14 反推超时，请稍后重试", 504)
    except aiohttp.ClientError:
        LOGGER.exception("workbench: wd14 tagger request failed")
        return _json_error("连接 WD14 反推服务失败", 502)
    if not isinstance(tags, str):
        tags = "" if tags is None else json.dumps(tags, ensure_ascii=False)
    return web.json_response({
        "ok": True,
        "tags": tags.strip(),
        "filename": filename,
        "server_id": _server_id(),
    })


_OLLAMA_DEFAULT_URL = "http://127.0.0.1:11434"
_OLLAMA_DEFAULT_MODEL = "local-chat-model"
_OLLAMA_LAST_START = 0.0
_OLLAMA_LOADED_UNTIL = 0.0
_EXPAND_LOCK = asyncio.Lock()
_EXPAND_SYSTEM_PROMPT = (
    "你是资深 AI 绘画提示词扩写专家。根据一组 WD14 英文标签，把画面按九个固定分类扩写成细节丰富、可直接用于文生图模型的中文提示词。\n"
    "九个分类（JSON key 必须完全一致）：\n"
    "- character（人物）：人数、性别、年龄感、发型发色、五官眼神、肤色肤质、体型气质、妆容；\n"
    "- clothing（服装配饰）：服装款式、领口袖口、版型长度、颜色配色、材质纹理、鞋袜、首饰与随身配饰；\n"
    "- pose（姿势）：站坐卧跪倚靠、身体朝向、重心、肩颈与头部角度、手臂腿部摆放、手部动作；\n"
    "- action（动作）：人物正在进行的动作、互动关系或动态趋势；\n"
    "- expression（表情）：情绪、眼神方向、嘴角与眉眼细节、脸红/泪/汗等神态；\n"
    "- scene（场景环境）：室内外地点、陈设、道具、背景元素、季节天气与远景层次；\n"
    "- camera（镜头构图）：视角平视/仰视/俯视、景别全身/半身/特写、焦距与虚化、主体位置与占比、构图方式；\n"
    "- lighting（光线氛围）：光源方向与类型、光质软硬、明暗对比、色温色调与整体氛围；\n"
    "- style（画质风格）：画风、细节质感、清晰度、景深与成片质感。\n"
    "常见标签对应：1girl=一位女性，1boy=一位男性，solo=独自一人，full body=全身景别，upper body=半身景别，"
    "close-up=特写，cowboy shot=七分身，from below=仰视低机位，from above=俯视高机位，from side=侧面视角，"
    "looking at viewer=看向镜头，standing=站立，sitting=坐着，hand on hip=单手叉腰。\n"
    "输出要求：\n"
    "- 只输出一个合法 JSON 对象，包含且仅包含上述 9 个 key；每个 key 的值是一段中文描述字符串，不要 Markdown、不要解释。\n"
    "- 每个分类写 55~100 字、至少 2 句的具体画面描述，句子通顺、细节丰富、可直接拼进绘画提示词；总共约 550~800 字。\n"
    "- 每个分类只写本分类维度的内容，不要把服装、姿势、表情、场景写进 character，也不要把人物外貌写进 clothing、pose 等；各分类之间不要重复。\n"
    "- 严格保留标签里的颜色、款式、材质、数量与画风，不得改色或替换（silver hair=银白色头发，绝不能写成黑发；1girl=只有一位女性）；"
    "标签没写颜色时不要出现具体颜色词（例如 pleated skirt 不要写成白色百褶裙）；标签没写出的鞋袜款式、额外动作或道具不要凭空新增，用中性描述或省略。\n"
    "- 视角、景别和动作严格按标签：from below 必须写仰视/低机位（镜头从下往上拍），不能写俯视；from above 写俯视；"
    "full body 必须写全身景别，不能写中景或半身；hand on hip 写单手叉腰，不能写成双手叉腰。\n"
    "- 标签没提到的维度按画面合理补全；可以补充与标签一致的材质、光影、镜头与氛围，但不要编造主要人物、核心道具或改变场景类型，前后不能矛盾。\n"
    "- 只写画面里有什么，禁止出现「未提及」「没有」「无明显」「不明」「可能是」「也许」「似乎」「仿佛」「宛如」「如同一幅」「堪称」「艺术作品」「令人赞叹」"
    "等否定、空缺、猜测、比喻或评价性说法，也不要写「仿佛一幅精美的艺术品」这类比喻。\n"
    "- 只写正向描述，不写负面提示词；若图片没有人物，character/clothing/pose/action/expression 输出空字符串。\n"
    "- 如果标签涉及未成年人的不当或色情内容，只输出 error 键为「无法扩写」的 JSON 对象。"
)
_EXPAND_EXAMPLE = {
    "character": "一位年轻女性独自坐在窗台上，柔顺的黑色长发自然垂落肩头与胸前、发尾微卷，一双清澈的红色眼眸望向前方，五官清秀柔和，肤色白皙，体态纤细，气质安静温柔",
    "clothing": "身着一袭白色露肩连衣裙，一字领口露出纤细的锁骨与圆润肩线，裙身采用轻薄柔软的棉麻面料，带着细密褶皱与自然纹理，腰间收束出柔和腰线，裙摆垂至膝下，耳畔点缀一对细小的珍珠耳饰",
    "pose": "侧身坐在窗台边缘，身体微微朝向镜头，一只手捧着一本翻开的书，另一只手轻搭在书页上，双腿并拢自然垂下，头部微侧，肩颈放松，姿态安静而舒展",
    "action": "安静地捧着一本翻开的书停在膝头，视线从书页缓缓抬起望向前方，像刚从阅读中抬起头来，动作轻柔而带有停顿感，整个人沉浸在傍晚的安静时光里",
    "expression": "嘴角带着浅浅笑意，眉眼舒展，眼神专注而温柔，脸颊透着自然的红润，神情柔和沉静，带着几分惬意与放松，目光与镜头轻轻相接，情绪平静而温暖",
    "scene": "窗外是落日时分的城市天际线，高低错落的楼宇在暖橙色天空下逐渐虚化，几缕晚霞映在窗玻璃上，窗台边放着一只简约的陶瓷杯，远处楼群笼罩在淡淡的暮色薄雾中",
    "camera": "镜头以侧面中景取景，平视略偏的角度把人物与窗外景色一并纳入画面，主体位于画面中央偏左，前景窗框形成自然的框架构图，背景适度虚化，人物与景色层次分明",
    "lighting": "暖色夕阳从窗外斜照进来，在她的轮廓与发丝边缘勾出柔和的金边，室内阴影被压得较暗，明暗对比自然，色调偏暖，整体氛围温暖静谧而带一点电影感，光线柔和通透",
    "style": "画面呈写实人像摄影风格，肤色与发丝质感细腻真实，布料纹理与窗外光斑清晰可见，浅景深虚化柔和，细节丰富，色彩过渡自然，整体色调干净通透而富有层次",
}
_EXPAND_FEW_SHOT = (
    {
        "role": "user",
        "content": (
            "图片反推标签：\n"
            "1girl, solo, long black hair, red eyes, white off-shoulder dress, sitting on windowsill, "
            "holding a book, looking at viewer, gentle smile, sunset, cityscape, from side, medium shot, "
            "warm lighting, cinematic lighting, depth of field, masterpiece, best quality, ultra detailed\n\n"
            "请按九个分类扩写并只输出 JSON。"
        ),
    },
    {
        "role": "assistant",
        "content": json.dumps(_EXPAND_EXAMPLE, ensure_ascii=False),
    },
)


def _ollama_base() -> str:
    return os.environ.get("COMFYUI_OLLAMA_URL", _OLLAMA_DEFAULT_URL).rstrip("/")


def _ollama_model() -> str:
    env_model = os.environ.get("COMFYUI_OLLAMA_MODEL", "").strip()
    if env_model:
        return env_model
    configured = str(_workbench_config().get("ollama_model") or "").strip()
    return configured or _OLLAMA_DEFAULT_MODEL


def _ollama_root() -> str:
    env_dir = os.environ.get("COMFYUI_OLLAMA_DIR", "").strip()
    if env_dir:
        return env_dir
    try:
        base = folder_paths.base_path
    except Exception:  # noqa: BLE001
        base = ""
    candidates = []
    if base:
        candidates.append(os.path.join(os.path.dirname(os.path.abspath(base)), "ollama"))
        candidates.append(os.path.join(os.path.abspath(base), "ollama"))
    for path in candidates:
        if os.path.isfile(os.path.join(path, "ollama.exe")):
            return path
    return candidates[0] if candidates else ""


async def _ollama_ready(session: aiohttp.ClientSession) -> bool:
    try:
        async with session.get(f"{_ollama_base()}/api/tags", timeout=aiohttp.ClientTimeout(total=2)) as resp:
            return resp.status == 200
    except Exception:  # noqa: BLE001
        return False


_OLLAMA_START_FAILED_UNTIL = 0.0


async def _ensure_ollama() -> bool:
    global _OLLAMA_LAST_START, _OLLAMA_START_FAILED_UNTIL
    now = time.time()
    if now < _OLLAMA_START_FAILED_UNTIL:
        return False
    timeout = aiohttp.ClientTimeout(total=3)
    async with aiohttp.ClientSession(timeout=timeout) as session:
        if await _ollama_ready(session):
            return True
    root = _ollama_root()
    exe = os.path.join(root, "ollama.exe") if root else ""
    if not exe or not os.path.isfile(exe):
        return False
    now = time.time()
    if now - _OLLAMA_LAST_START > 15:
        _OLLAMA_LAST_START = now
        env = os.environ.copy()
        env["OLLAMA_MODELS"] = os.path.join(root, "models")
        env["OLLAMA_HOST"] = "127.0.0.1:11434"
        env["OLLAMA_KEEP_ALIVE"] = "0"
        env["OLLAMA_MAX_LOADED_MODELS"] = "1"
        env["OLLAMA_NUM_PARALLEL"] = "1"
        flags = getattr(subprocess, "CREATE_NO_WINDOW", 0)
        try:
            log_path = os.path.join(root, "ollama-serve.log")
            with open(log_path, "ab") as log:
                subprocess.Popen(
                    [exe, "serve"],
                    cwd=root,
                    env=env,
                    stdout=log,
                    stderr=subprocess.STDOUT,
                    stdin=subprocess.DEVNULL,
                    creationflags=flags,
                    close_fds=True,
                )
        except Exception:  # noqa: BLE001
            LOGGER.exception("workbench: start ollama failed")
    deadline = time.time() + 12
    timeout = aiohttp.ClientTimeout(total=2)
    async with aiohttp.ClientSession(timeout=timeout) as session:
        while time.time() < deadline:
            if await _ollama_ready(session):
                return True
            await asyncio.sleep(0.5)
    # 启动失败后冷却 30 秒，避免 Ollama 不可用时每个请求都卡十几秒等待。
    _OLLAMA_START_FAILED_UNTIL = time.time() + 30
    return False


async def _ollama_chat(
    messages: list[dict],
    num_predict: int,
    temperature: float,
    json_format: bool = False,
    keep_alive: str | int = 0,
) -> str:
    """单次 Ollama 对话请求，限制生成长度，避免长时间占用本机显存与算力。

    默认 keep_alive=0：单次请求（扩写 / 标题）结束后立即释放显存，不把模型留在卡上。
    只有主题分类这类需要连续多次推理的批处理才显式传 keep_alive="5m" 并在批末卸载。
    """
    global _OLLAMA_LOADED_UNTIL
    payload = {
        "model": _ollama_model(),
        "messages": messages,
        "stream": False,
        "keep_alive": keep_alive,
        "options": {
            "num_ctx": 4096,
            "num_predict": num_predict,
            "temperature": temperature,
            "top_p": 0.9,
            "repeat_penalty": 1.05,
        },
    }
    if json_format:
        payload["format"] = "json"
    # 请求进行期间先标记为已占用：若客户端超时/取消，后续收尾仍能发送 keep_alive=0 清理。
    _OLLAMA_LOADED_UNTIL = time.time() + 300
    timeout = aiohttp.ClientTimeout(total=210, connect=5)
    async with aiohttp.ClientSession(timeout=timeout) as session:
        async with session.post(f"{_ollama_base()}/api/chat", json=payload) as resp:
            text = await resp.text()
            if resp.status != 200:
                raise RuntimeError(f"Ollama HTTP {resp.status}: {text[:300]}")
            try:
                data = json.loads(text)
            except ValueError as exc:
                raise RuntimeError("Ollama 返回格式异常") from exc
    message = data.get("message") if isinstance(data, dict) else None
    content = message.get("content") if isinstance(message, dict) else data.get("response")
    # keep_alive=0 的请求返回时 Ollama 已卸载模型；非 0 才记录驻留窗口供后续兜底卸载。
    keep_text = str(keep_alive).strip().lower()
    retains_model = keep_alive not in (0, 0.0) and keep_text not in ("", "0", "0s", "0m", "0h")
    _OLLAMA_LOADED_UNTIL = time.time() + 300 if retains_model else 0.0
    return str(content or "").strip()


def _extract_expand_json(text: str) -> dict:
    raw = re.sub(r"^```[a-zA-Z]*\s*|\s*```$", "", str(text or "").strip()).strip()
    try:
        data = json.loads(raw)
    except ValueError:
        start = raw.find("{")
        end = raw.rfind("}")
        if start < 0 or end <= start:
            raise RuntimeError("本地扩写返回格式异常")
        try:
            data = json.loads(raw[start:end + 1])
        except ValueError as exc:
            raise RuntimeError("本地扩写返回格式异常") from exc
    if not isinstance(data, dict):
        raise RuntimeError("本地扩写返回格式异常")
    return data


def _normalize_expand_categories(payload: dict) -> list[dict]:
    """把模型返回的 JSON 归一成固定 9 个分类，兼容 key 或中文分类名。"""
    label_to_key = {label: key for key, label in PROMPT_CATEGORIES}
    by_key: dict[str, str] = {}
    for raw_key, raw_value in payload.items():
        if not isinstance(raw_value, str):
            continue
        key_text = str(raw_key or "").strip()
        lowered = key_text.lower()
        category = ""
        if lowered in PROMPT_CATEGORY_KEYS:
            category = lowered
        elif key_text in label_to_key:
            category = label_to_key[key_text]
        if not category:
            continue
        text = re.sub(r"\s+", " ", str(raw_value)).strip()
        text = re.sub(
            r"^(人物|服装配饰|姿势|动作|表情|场景环境|镜头构图|光线氛围|画质风格|character|clothing|pose|action|expression|scene|camera|lighting|style)\s*[:：]\s*",
            "",
            text,
            flags=re.IGNORECASE,
        ).strip()
        if text:
            by_key[category] = text[:400]
    categories: list[dict] = []
    for key, label in PROMPT_CATEGORIES:
        text = by_key.get(key, "").strip()
        if text:
            categories.append({"key": key, "label": label, "text": text})
    return categories


def _compose_expand_prompt(categories: list[dict]) -> str:
    parts: list[str] = []
    for item in categories:
        text = str(item.get("text") or "").strip().strip("。；;，, ")
        if text:
            parts.append(text)
    return ("。".join(parts) + "。") if parts else ""


async def _ollama_expand(tags: str) -> dict:
    """一次 Ollama 调用：把 WD14 标签扩写成按提示词库九大分类组织的中文提示词。"""
    messages = [
        {"role": "system", "content": _EXPAND_SYSTEM_PROMPT},
        *_EXPAND_FEW_SHOT,
        {"role": "user", "content": f"图片反推标签：\n{tags}\n\n请按九个分类扩写并只输出 JSON。"},
    ]
    raw = await _ollama_chat(
        messages,
        num_predict=900,
        temperature=0.65,
        json_format=True,
        keep_alive=0,
    )
    data = _extract_expand_json(raw)
    if str(data.get("error") or "").strip() == "无法扩写":
        raise ValueError("无法扩写")
    categories = _normalize_expand_categories(data)
    if not categories:
        raise RuntimeError("本地扩写没有返回分类结果")
    return {"prompt": _compose_expand_prompt(categories), "categories": categories}


async def _post_ollama_unload() -> None:
    """在持有 _EXPAND_LOCK 时真正发送 keep_alive=0。"""
    global _OLLAMA_LOADED_UNTIL
    if time.time() > _OLLAMA_LOADED_UNTIL:
        return
    _OLLAMA_LOADED_UNTIL = 0.0
    try:
        timeout = aiohttp.ClientTimeout(total=4)
        async with aiohttp.ClientSession(timeout=timeout) as session:
            await session.post(
                f"{_ollama_base()}/api/generate",
                json={"model": _ollama_model(), "keep_alive": 0, "stream": False},
            )
    except Exception:  # noqa: BLE001
        LOGGER.debug("workbench: unload ollama failed", exc_info=True)


async def _deferred_ollama_unload() -> None:
    async with _EXPAND_LOCK:
        await _post_ollama_unload()


class LocalModelBusy(Exception):
    """本地 Ollama 队列已满或等待超时。"""


class _TimedExpandLock:
    def __init__(self, timeout: float = 15.0):
        self.timeout = timeout

    async def __aenter__(self):
        try:
            await asyncio.wait_for(_EXPAND_LOCK.acquire(), timeout=self.timeout)
        except asyncio.TimeoutError as exc:
            raise LocalModelBusy() from exc

    async def __aexit__(self, exc_type, exc, tb):
        _EXPAND_LOCK.release()
        return False


async def _ollama_unload(wait_seconds: float = 8.0) -> None:
    """生成前释放 Ollama 占用的显存：模型已加载时发送 keep_alive=0。

    和扩写 / 标题 / 主题分类共用 _EXPAND_LOCK，避免卸载打断进行中的推理或推理结束后
    又把“已加载”写回来。生成请求最多等一小段时间；推理仍在跑时改为后台排队卸载，
    不能把生成提交无限期卡在 Ollama 推理后面。
    """
    if time.time() > _OLLAMA_LOADED_UNTIL:
        return
    try:
        await asyncio.wait_for(_EXPAND_LOCK.acquire(), timeout=wait_seconds)
    except asyncio.TimeoutError:
        LOGGER.info("workbench: ollama busy, defer unload until current inference finishes")
        task = asyncio.create_task(_deferred_ollama_unload())
        _TASKS.add(task)
        task.add_done_callback(_TASKS.discard)
        return
    try:
        await _post_ollama_unload()
    finally:
        _EXPAND_LOCK.release()


@routes.post("/workbench/api/expand")
async def api_expand(request: web.Request) -> web.Response:
    """把 WD14 标签交给本机 Ollama 按提示词库九大分类扩写成中文提示词。"""
    try:
        data = await request.json()
    except json.JSONDecodeError:
        return _json_error("请求体不是合法 JSON")
    if not isinstance(data, dict):
        return _json_error("请求体格式不对")
    tags = str(data.get("tags") or "").strip()
    if not tags:
        return _json_error("缺少图片反推标签")
    if len(tags) > 4000:
        return _json_error("标签太长，最多 4000 字符")
    owner_key = _request_owner(request)
    if not _heavy_rate_ok("llm", owner_key):
        return _json_error("本地模型调用过于频繁，请稍后再试", 429)
    if not await _ensure_ollama():
        return _json_error(
            "本地扩写服务 Ollama 未启动：请运行 D 盘 ollama 目录的 start-ollama.bat（ComfyUI 同级的 ollama 目录）",
            502,
        )
    locked = False
    try:
        async with _TimedExpandLock():
            locked = True
            result = await _ollama_expand(tags)
    except LocalModelBusy:
        return _json_error("本地模型繁忙，请稍后重试", 503)
    except ValueError:
        return _json_error("无法扩写", 422)
    except asyncio.TimeoutError:
        return _json_error("扩写超时，请稍后重试", 504)
    except aiohttp.ClientError:
        LOGGER.exception("workbench: ollama expand request failed")
        return _json_error("连接本地扩写服务失败", 502)
    except RuntimeError as exc:
        detail = str(exc)
        if "not found" in detail.lower() or "model" in detail.lower() and "pull" in detail.lower():
            return _json_error(f"本地扩写模型未安装：{_ollama_model()}", 502)
        LOGGER.warning("workbench: ollama expand failed: %s", detail)
        return _json_error("本地扩写失败，请确认 Ollama 已启动并已导入模型", 502)
    finally:
        if locked:
            await _ollama_unload(wait_seconds=2.0)
    prompt = str(result.get("prompt") or "").strip()[:4000]
    categories = result.get("categories") or []
    if not prompt or not categories:
        return _json_error("扩写结果为空，请重试", 502)
    return web.json_response({
        "ok": True,
        "prompt": prompt,
        "categories": categories,
        "model": _ollama_model(),
        "server_id": _server_id(),
    })


_TITLE_SYSTEM_PROMPT = (
    "你是提示词库命名助手。根据用户给的提示词内容，生成一个简洁、具体的中文标题，"
    "6~16 个字，概括画面主体、风格或用途；不要引号、书名号、序号、解释、换行或句号，只输出标题本身。"
)
_TITLE_SYSTEM_PROMPT_NEGATIVE = (
    "你是提示词库命名助手。用户给的是反向提示词（画面要避免的缺陷），只输出一个 6~16 字的中文名词短语标题，"
    "概括规避的问题或适用场景，格式参考：\n"
    "高分辨率，模糊，噪点，水印 -> 通用画质反向词\n"
    "多余手指，肢体畸形，塑料皮肤，过度磨皮 -> 人像手部防崩坏\n"
    "霓虹溢出，过曝死白，肤色发紫 -> 夜景光影反向词\n"
    "水印，文字，Logo，界面UI -> 文字水印反向词\n"
    "lowres, blurry, extra fingers, watermark, text -> 英文人像反向词\n"
    "不要写正面画面描述，不要用「无/避免」造句，不要复述词条，不要引号、书名号、标点或解释。"
)


def _title_system_prompt(kind: str) -> str:
    return _TITLE_SYSTEM_PROMPT_NEGATIVE if str(kind).strip().lower() == "negative" else _TITLE_SYSTEM_PROMPT


def _sanitize_generated_title(raw: Any) -> str:
    text = re.sub(r"^```[a-zA-Z]*\s*|\s*```$", "", str(raw or "").strip()).strip()
    text = text.splitlines()[0].strip() if text else ""
    text = re.sub(r"^(?:标题|名称)\s*[:：]\s*", "", text).strip()
    text = text.strip(" \t\r\n\"'“”‘’《》「」『』【】[]()（）")
    text = re.sub(r"[。.!！?？，,；;]+$", "", text).strip()
    return text[:28].rstrip()


async def _ollama_title(text: str, kind: str = "positive") -> str:
    normalized_kind = "negative" if str(kind).strip().lower() == "negative" else "positive"
    kind_label = "反向提示词" if normalized_kind == "negative" else "正向提示词"
    messages = [
        {"role": "system", "content": _title_system_prompt(normalized_kind)},
        {"role": "user", "content": f"类型：{kind_label}\n内容：\n{text[:1800]}\n\n请生成标题。"},
    ]
    raw = await asyncio.wait_for(
        _ollama_chat(messages, num_predict=48, temperature=0.35, keep_alive=0),
        timeout=60.0,
    )
    title = _sanitize_generated_title(raw)
    if not title:
        raise RuntimeError("标题生成结果为空")
    return title


@routes.post("/workbench/api/title")
async def api_title(request: web.Request) -> web.Response:
    """根据提示词内容让本机 Ollama 生成简洁中文标题；调用方失败时回退原命名策略。"""
    try:
        data = await request.json()
    except json.JSONDecodeError:
        return _json_error("请求体不是合法 JSON")
    if not isinstance(data, dict):
        return _json_error("请求体格式不对")
    text = str(data.get("text") or "").strip()
    if not text:
        return _json_error("缺少提示词内容")
    if len(text) > 8000:
        text = text[:8000]
    owner_key = _request_owner(request)
    if not _heavy_rate_ok("llm", owner_key):
        return _json_error("本地模型调用过于频繁，请稍后再试", 429)
    if not await _ensure_ollama():
        return _json_error("本地 Ollama 未启动，无法生成标题", 502)
    locked = False
    try:
        async with _TimedExpandLock():
            locked = True
            title = await _ollama_title(text, str(data.get("kind") or "positive"))
    except LocalModelBusy:
        return _json_error("本地模型繁忙，请稍后重试", 503)
    except asyncio.TimeoutError:
        return _json_error("标题生成超时，请稍后重试", 504)
    except aiohttp.ClientError:
        LOGGER.exception("workbench: ollama title request failed")
        return _json_error("连接本地 Ollama 失败", 502)
    except RuntimeError as exc:
        detail = str(exc)
        if "not found" in detail.lower() or ("model" in detail.lower() and "pull" in detail.lower()):
            return _json_error(f"本地模型未安装：{_ollama_model()}", 502)
        LOGGER.warning("workbench: ollama title failed: %s", detail)
        return _json_error("本地标题生成失败", 502)
    finally:
        if locked:
            await _ollama_unload(wait_seconds=2.0)
    return web.json_response({
        "ok": True,
        "title": title,
        "model": _ollama_model(),
        "server_id": _server_id(),
    })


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
        width = _canonical_thumb_width(int(width_param))
        thumb = await _ensure_thumbnail(query, width)
        if thumb:
            return web.FileResponse(thumb, headers=_PRIVATE_NO_CACHE)

    timeout = aiohttp.ClientTimeout(total=300, connect=10)
    async with aiohttp.ClientSession(timeout=timeout) as session:
        async with session.get(f"{_base_url()}/view", params=query) as upstream:
            response = web.StreamResponse(
                status=upstream.status,
                headers=_PRIVATE_NO_CACHE,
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
_THUMB_MAX_PIXELS = 16_000_000
_THUMB_MAX_SIDE = 8192
_THUMB_RENDER_LIMIT = asyncio.Semaphore(2)


_THUMB_WIDTHS = (96, 160, 240, 360, 480, 720, 960, 1280)


def _canonical_thumb_width(width: int) -> int:
    """只允许有限的尺寸档位，避免任意 w 参数生成无限多缓存文件。"""
    try:
        value = int(width)
    except (TypeError, ValueError):
        return 360
    return min(_THUMB_WIDTHS, key=lambda item: (abs(item - value), -item))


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


def _render_thumbnail(data: bytes | str, path: str, width: int) -> bool:
    tmp = f"{path}.{uuid.uuid4().hex}.tmp"
    try:
        import io

        from PIL import Image

        source_arg = data if isinstance(data, str) else io.BytesIO(data)
        with Image.open(source_arg) as image:
            source_w, source_h = image.size
            # 先看文件头里的尺寸，超限直接拒绝，绝不让 convert()/resize() 解码巨量像素。
            if (
                source_w <= 0
                or source_h <= 0
                or source_w > _THUMB_MAX_SIDE
                or source_h > _THUMB_MAX_SIDE
                or source_w * source_h > _THUMB_MAX_PIXELS
            ):
                LOGGER.warning(
                    "workbench: refuse oversized thumbnail source %sx%s", source_w, source_h
                )
                return False
            image = image.convert("RGB")
            # 不要放大小图：960 宽的图请求 1280 只会糊，不会更清楚
            width = min(width, image.width)
            ratio = width / max(1, image.width)
            height = max(1, int(round(image.height * ratio)))
            image = image.resize((width, height), Image.LANCZOS)
            os.makedirs(os.path.dirname(path), exist_ok=True)
            if _thumb_format() == "webp":
                # method=2：编码快 5 倍，体积只差一点点
                image.save(tmp, "WEBP", quality=75, method=2)
            else:
                image.save(tmp, "JPEG", quality=80 if width >= 1024 else 78, optimize=True)
        # 先写唯一临时文件再原子替换：并发请求不会读/写半截缓存，也不会互相覆盖。
        os.replace(tmp, path)
        return True
    except Exception:  # noqa: BLE001 - 缩略图失败就回退原图
        LOGGER.exception("workbench: thumbnail failed")
        try:
            if os.path.exists(tmp):
                os.remove(tmp)
        except OSError:
            pass
        return False


def _thumbnail_is_current(path: str, source: str | None) -> bool:
    if not os.path.isfile(path):
        return False
    try:
        return source is None or os.path.getmtime(path) >= os.path.getmtime(source)
    except OSError:
        return False


def _read_file(path: str) -> bytes | None:
    try:
        with open(path, "rb") as handle:
            return handle.read()
    except OSError:
        return None


async def _ensure_thumbnail(query: dict, width: int) -> str | None:
    width = _canonical_thumb_width(width)
    path = _thumbnail_path(query, width)
    source = _image_source_path(query)
    if _thumbnail_is_current(path, source):
        return path

    loop = asyncio.get_running_loop()
    # 本地文件直接交给 Pillow 打开，不把整张原图读进内存；HTTP 回退时才读字节。
    data: bytes | str | None = source
    if data is None or not os.path.isfile(source):
        params = {k: v for k, v in query.items() if k in ("filename", "subfolder", "type")}
        timeout = aiohttp.ClientTimeout(total=120, connect=10)
        async with aiohttp.ClientSession(timeout=timeout) as session:
            async with session.get(f"{_base_url()}/view", params=params) as response:
                if response.status != 200:
                    return None
                data = await response.read()
        if data is None:
            return None

    # 同时最多渲染 2 张缩略图，避免并发上传+请求把内存/CPU 打满
    async with _THUMB_RENDER_LIMIT:
        if _thumbnail_is_current(path, source):
            return path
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
    return web.json_response({
        "ok": True,
        "version": 1,
        "server_id": _server_id(),
        # 局域网/Tailscale HTTPS 监听证书的公钥指纹：客户端只有在已受信任的
        # 线路上取到该值后，才用它绑定同一 server_id 的其它私网线路。
        "tls_spki": _lan_cert_spki(),
    })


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


_TAILSCALE_CACHE: dict[str, Any] = {"at": 0.0, "ip": ""}
_TAILSCALE_CACHE_TTL = 30.0


def _tailscale_ip(force: bool = False) -> str:
    now = time.time()
    if not force and now - float(_TAILSCALE_CACHE.get("at") or 0.0) < _TAILSCALE_CACHE_TTL:
        return str(_TAILSCALE_CACHE.get("ip") or "")
    ip = _detect_tailscale_ip()
    _TAILSCALE_CACHE.update(at=now, ip=ip)
    return ip


@routes.get("/workbench/api/info")
async def api_info(request: web.Request) -> web.Response:
    # 局域网发现要用：已登录的账号也能读（只是 IP/端口，不含敏感数据）
    access = _request_access(request)
    if not access["admin"] and access.get("account") is None:
        return _json_error("需要登录", 403)
    loop = asyncio.get_running_loop()
    tailscale_ip = await loop.run_in_executor(None, _tailscale_ip)
    return web.json_response({
        "ok": True,
        "server_id": _server_id(),
        "lan_ip": _lan_ip(),
        "lan_port": LAN_PORT,
        "lan_scheme": "https",
        "comfy_port": getattr(PromptServer.instance, "port", None) or 8188,
        "auto_sync": _auto_sync_enabled(),
        "tailscale_ip": tailscale_ip,
    })


# --------------------------------------------------------------------------
# 局域网入口：只转发 /workbench*，不暴露 ComfyUI 本体
# --------------------------------------------------------------------------

LAN_PORT = int(os.environ.get("COMFYUI_WORKBENCH_LAN_PORT", "8189"))


def _workbench_config_checked() -> tuple[dict, bool]:
    """返回 (配置字典, 文件是否有效)；文件不存在视为有效空配置，损坏返回 False。"""
    config_path = os.path.join(_DATA_DIR, "config.json")
    if not os.path.exists(config_path):
        return {}, True
    try:
        with open(config_path, encoding="utf-8-sig") as handle:
            data = json.load(handle)
        if not isinstance(data, dict):
            raise ValueError("config root is not an object")
        return data, True
    except (OSError, ValueError):
        LOGGER.error("workbench: config.json 无法读取或格式损坏，保留原文件不覆盖")
        return {}, False


def _workbench_config() -> dict:
    data, ok = _workbench_config_checked()
    return data if ok else {}


def _lan_enabled() -> bool:
    """默认开启；在 user/workbench/config.json 里写 {"lan": false} 可关闭。

    已有配置只合并 lan/lan_port，绝不能用默认模板覆盖 token 等其它安全设置；
    配置文件损坏时视为错误并关闭入口（不覆盖原文件）。
    """
    path = os.path.join(_DATA_DIR, "config.json")
    if not os.path.exists(path):
        try:
            os.makedirs(_DATA_DIR, exist_ok=True)
            _atomic_write_json(path, {"lan": True, "lan_port": LAN_PORT})
        except OSError:
            LOGGER.warning("workbench: 创建默认 config.json 失败", exc_info=True)
        return True
    data, valid = _workbench_config_checked()
    if not valid:
        return False
    changed = False
    if "lan" not in data:
        data["lan"] = True
        changed = True
    if "lan_port" not in data:
        data["lan_port"] = LAN_PORT
        changed = True
    if changed:
        try:
            _atomic_write_json(path, data)
        except OSError:
            LOGGER.warning("workbench: 合并 config.json 失败", exc_info=True)
    return bool(data.get("lan", True))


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


def _safe_login_next_path(value: str | None) -> str:
    raw = (value or "").strip()
    if raw == "/workbench":
        raw = "/workbench/"
    if re.fullmatch(r"/workbench(?:[/?#][^\r\n\\]*)?", raw or ""):
        return raw
    return "/workbench/"


def _login_page(message: str = "", next_path: str = "") -> str:
    error = f'<p class="err">{message}</p>' if message else ""
    html = _LOGIN_PAGE_HEAD.replace("{error}", error)
    safe_next = _safe_login_next_path(next_path)
    if safe_next != "/workbench/":
        html = html.replace(
            'action="/workbench/_auth"',
            f'action="/workbench/_auth?next={quote(safe_next, safe="/")}"',
        )
    return html


async def _handle_login_form(request: web.Request) -> web.Response:
    next_path = _safe_login_next_path(request.query.get("next"))
    if not _request_is_https(request):
        return web.Response(
            status=403,
            text=_login_page("必须使用 HTTPS 登录", next_path),
            content_type="text/html",
        )
    try:
        form = await request.post()
    except Exception:  # noqa: BLE001
        return web.Response(
            status=400, text=_login_page("表单格式不对", next_path), content_type="text/html"
        )
    username = str(form.get("username") or "").strip()
    password = str(form.get("password") or "")
    source = _auth_source(request)
    account_exists = bool(username) and _find_account(username) is not None
    ticket = _auth_begin(source, username, account_exists)
    if ticket is None:
        return _too_many_attempts(True)
    try:
        await _auth_pace_account(username)
        row = (
            await asyncio.get_running_loop().run_in_executor(None, _login_account, username, password)
            if username else None
        )
        if row is None:
            _auth_finish(ticket, False)
            return web.Response(
                status=401,
                text=_login_page("用户名或密码不对", next_path),
                content_type="text/html",
            )
        initial_password = bool(row["password_is_initial"])
        session = _session_create(row["id"], row["password_hash"])
        if not session:
            _auth_finish(ticket, False)
            return web.Response(
                status=409,
                text=_login_page("账号状态或密码已变化，请重试", next_path),
                content_type="text/html",
            )
        _auth_finish(ticket, True)
    except Exception:
        _auth_finish(ticket, False)
        raise
    if _session_account(session) is not None:
        if initial_password:
            _retire_initial_password_file()
            LOGGER.warning("workbench: 管理员初始密码已使用并作废，请立即设置新密码 user=%s", row["username"])
    cookie_secure = _login_cookie_secure(request)
    response = _redirect(next_path, secure=cookie_secure)
    response.set_cookie(
        SESSION_COOKIE,
        session,
        max_age=SESSION_DAYS * 86400,
        httponly=True,
        samesite="Lax",
        secure=cookie_secure,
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
<h1>当前账号没有管理权限</h1>
<p>管理权限只由账号角色决定。请退出后用管理员账号登录；或在电脑本机 http://127.0.0.1:8188/workbench/admin 用管理员账号调整角色。</p>
</div></body></html>"""


def _redirect(location: str, secure: bool = False) -> web.Response:
    return web.Response(status=302, headers={"Location": location})


# 口令门限流：失败按 (来源, 用户名) 与用户名独立计数，成功只清当前用户名对应桶。
AUTH_MAX_FAILS = 5
AUTH_ACCOUNT_MAX_FAILS = 10
AUTH_SOURCE_MAX_FAILS = 60
AUTH_FAIL_WINDOW = 300.0
AUTH_ACCOUNT_WINDOW = 900.0
_AUTH_FAILS: dict[str, list[float]] = {}
_AUTH_INFLIGHT: dict[str, int] = {}
_AUTH_LOCK = threading.Lock()
_AUTH_MAX_BUCKETS = 4096
# 不存在的用户名只能占用 3/4 表容量，为真实账号的正常登录保留空间。
_AUTH_UNKNOWN_BUCKET_LIMIT = (_AUTH_MAX_BUCKETS * 3) // 4
_AUTH_ACCOUNT_LOCKS: dict[str, asyncio.Lock] = {}
_AUTH_ACCOUNT_LAST: dict[str, float] = {}


def _source_bucket(raw: str) -> str:
    return "src:" + hashlib.sha256((raw or "unknown").encode("utf-8")).hexdigest()[:16]


def _username_bucket(username: str) -> str:
    return hashlib.sha256((username or "").strip().lower().encode("utf-8")).hexdigest()[:20]


def _auth_source(request: web.Request) -> str:
    """限流来源键：只使用服务端看到的连接地址 / 本服务代理写入的可信头。"""
    addr = (request.remote or "").strip()
    if not _is_loopback(addr):
        return _source_bucket(addr)
    if _is_public_entry(request):
        # 公网入口后面每个访客必须落到独立桶，不能所有公网客户端共享一个 "public" 桶。
        # 到达核心的请求使用公网代理写入的可信 X-Workbench-Addr（客户端原头已被剥掉）；
        # 公网监听器上的表单登录则由 _public_client_addr 按隧道类型解析可信头。
        if request.get("_wb_public_listener"):
            client = _public_client_addr(request)
        else:
            trusted = (request.headers.get("X-Workbench-Addr") or "").strip()
            client = trusted if trusted and trusted != "public" else _public_client_addr(request)
        return _source_bucket("public:" + (client or "公网"))
    forwarded = (request.headers.get("X-Workbench-Addr") or "").strip()
    if forwarded and not _is_loopback(forwarded):
        return _source_bucket(forwarded)
    return "local"


def _request_is_https(request: web.Request) -> bool:
    if request.secure or bool(request.get("_wb_https")):
        return True
    # 只信任本机代理（LAN/公网入口）写入的 HTTPS 标记；直接连核心监听器的客户端
    # 伪造 X-Workbench-Https 不能把明文 HTTP 变成 HTTPS。
    if (
        _is_loopback(request.remote or "")
        and request.headers.get("X-Workbench-Proxied") == "1"
        and request.headers.get("X-Workbench-Https") == "1"
    ):
        return True
    # 仅本机直连回环允许明文 HTTP 登录：流量不出网卡，且 Host 必须是预期回环地址+端口。
    return _is_local_direct(request)


def _login_cookie_secure(request: web.Request) -> bool:
    """本机直连 HTTP 下发的会话 Cookie 不标 Secure（否则浏览器在 http://127.0.0.1 不会回传）；
    其余入口（HTTPS 局域网/公网/Tailscale）一律 Secure。"""
    if request.secure or bool(request.get("_wb_https")):
        return True
    return not _is_local_direct(request)


def _sweep_auth_locked(now: float) -> None:
    for key, hits in list(_AUTH_FAILS.items()):
        window = (
            AUTH_FAIL_WINDOW
            if key.startswith("pair:") or key.startswith("source:")
            else AUTH_ACCOUNT_WINDOW
        )
        fresh = [stamp for stamp in hits if now - stamp < window]
        if fresh:
            _AUTH_FAILS[key] = fresh
        else:
            _AUTH_FAILS.pop(key, None)
    # 不淘汰仍未过期的失败桶：满容量后由 _auth_begin 拒绝新桶（fail closed），
    # 否则攻击者可以刷 4096 个不存在用户名把目标账户的失败计数挤掉。
    for key in list(_AUTH_INFLIGHT):
        if _AUTH_INFLIGHT.get(key, 0) <= 0:
            _AUTH_INFLIGHT.pop(key, None)


def _prune_auth_bucket_locked(key: str, now: float, window: float) -> list[float]:
    hits = [stamp for stamp in _AUTH_FAILS.get(key, []) if now - stamp < window]
    if hits:
        _AUTH_FAILS[key] = hits
    else:
        _AUTH_FAILS.pop(key, None)
    return hits


def _auth_key_specs(
    source: str, username: str, account_exists: bool = True
) -> list[tuple[str, int, float, bool]]:
    """返回 (key, limit, window, hard_block)。

    - source 桶限制单个来源跨用户名的总失败量，防止随机用户名刷满全局表；
    - pair 桶是「来源+用户名」的硬限制；
    - acct 桶对每个非空用户名都记录（无论账号是否存在），用来做分布式失败观察/退避；
      如果只给存在的账号记，攻击者就能靠「10 次失败后是否变慢」枚举真实用户名；
      该桶不在验密前硬拦正确密码。
    """
    user = (username or "").strip().lower()
    specs: list[tuple[str, int, float, bool]] = [
        (f"source:{source}", AUTH_SOURCE_MAX_FAILS, AUTH_FAIL_WINDOW, True),
        (f"pair:{source}:{_username_bucket(user)}", AUTH_MAX_FAILS, AUTH_FAIL_WINDOW, True),
    ]
    if user:
        specs.append(
            (f"acct:{_username_bucket(user)}", AUTH_ACCOUNT_MAX_FAILS, AUTH_ACCOUNT_WINDOW, False)
        )
    return specs


def _auth_begin(
    source: str, username: str, account_exists: bool = True
) -> tuple[list[tuple[str, float, bool]], str] | None:
    """原子检查并预占一次尝试名额（并发请求不会一起越过阈值）。"""
    now = time.time()
    user = (username or "").strip().lower()
    with _AUTH_LOCK:
        _sweep_auth_locked(now)
        specs = _auth_key_specs(source, user, account_exists)
        new_keys: set[str] = set()
        for key, _limit, window, _hard in specs:
            _prune_auth_bucket_locked(key, now, window)
            if key not in _AUTH_FAILS:
                new_keys.add(key)
        # 容量满时拒绝会创建新桶的请求，绝不删除已有未过期失败记录。
        # 不存在用户名更早触发上限，保证攻击者无法用随机用户名挤占真实账号的登录桶。
        cap = _AUTH_MAX_BUCKETS if account_exists else _AUTH_UNKNOWN_BUCKET_LIMIT
        if len(_AUTH_FAILS) + len(new_keys) > cap:
            return None
        for key, limit, _window, hard in specs:
            if not hard:
                continue
            hits = _AUTH_FAILS.get(key, [])
            if len(hits) + _AUTH_INFLIGHT.get(key, 0) >= limit:
                return None
        issued: list[tuple[str, float, bool]] = []
        for key, _limit, window, hard in specs:
            if hard:
                _AUTH_INFLIGHT[key] = _AUTH_INFLIGHT.get(key, 0) + 1
            issued.append((key, window, hard))
        return issued, user


async def _auth_pace_account(username: str) -> None:
    """账户级分布式失败退避：超过阈值后按账户串行并逐步延迟，但不阻断正确密码。"""
    user = (username or "").strip().lower()
    if not user:
        return
    user_hash = _username_bucket(user)
    key = f"acct:{user_hash}"
    now = time.time()
    with _AUTH_LOCK:
        fresh = [stamp for stamp in _AUTH_FAILS.get(key, []) if now - stamp < AUTH_ACCOUNT_WINDOW]
        if fresh:
            _AUTH_FAILS[key] = fresh
        else:
            _AUTH_FAILS.pop(key, None)
        if len(fresh) < AUTH_ACCOUNT_MAX_FAILS:
            return
        overflow = min(6, len(fresh) - AUTH_ACCOUNT_MAX_FAILS + 1)
        delay = min(10.0, 0.5 * (2 ** overflow))
    lock = _AUTH_ACCOUNT_LOCKS.get(user_hash)
    if lock is None:
        lock = asyncio.Lock()
        if len(_AUTH_ACCOUNT_LOCKS) > 512:
            for name, item in list(_AUTH_ACCOUNT_LOCKS.items()):
                if not item.locked():
                    _AUTH_ACCOUNT_LOCKS.pop(name, None)
        _AUTH_ACCOUNT_LOCKS[user_hash] = lock
    async with lock:
        now_mono = time.monotonic()
        last = _AUTH_ACCOUNT_LAST.get(user_hash)
        # 首次进入退避必须完整等待一个延迟；不能拿 monotonic() 和 0 比较（否则首轮永远不等）。
        wait = delay if last is None else delay - (now_mono - last)
        if wait > 0:
            await asyncio.sleep(wait)
        _AUTH_ACCOUNT_LAST[user_hash] = time.monotonic()
        if len(_AUTH_ACCOUNT_LAST) > 1024:
            cutoff = time.monotonic() - 300.0
            for name, stamp in list(_AUTH_ACCOUNT_LAST.items()):
                if stamp < cutoff:
                    _AUTH_ACCOUNT_LAST.pop(name, None)


def _auth_finish(
    ticket: tuple[list[tuple[str, float, bool]], str] | None, success: bool
) -> None:
    if ticket is None:
        return
    keys, user = ticket
    now = time.time()
    with _AUTH_LOCK:
        for key, _window, hard in keys:
            if not hard:
                continue
            remaining = _AUTH_INFLIGHT.get(key, 0) - 1
            if remaining > 0:
                _AUTH_INFLIGHT[key] = remaining
            else:
                _AUTH_INFLIGHT.pop(key, None)
        if success:
            # 密码验证成功后清掉该用户名的来源失败桶与账户级桶，正确凭据永远能登录；
            # 但绝不清源级桶（source:...），否则一个有效账号可反复重置同源失败上限。
            for key, _window, _hard in keys:
                if not key.startswith("source:"):
                    _AUTH_FAILS.pop(key, None)
            user_hash = _username_bucket(user)
            if user_hash:
                suffix = f":{user_hash}"
                for key in list(_AUTH_FAILS):
                    if key == f"acct:{user_hash}" or (
                        key.startswith("pair:") and key.endswith(suffix)
                    ):
                        _AUTH_FAILS.pop(key, None)
        else:
            for key, _window, _hard in keys:
                if key not in _AUTH_FAILS and len(_AUTH_FAILS) >= _AUTH_MAX_BUCKETS:
                    continue
                _AUTH_FAILS.setdefault(key, []).append(now)
        _sweep_auth_locked(now)


def _auth_blocked(source: str, username: str = "") -> bool:
    now = time.time()
    with _AUTH_LOCK:
        _sweep_auth_locked(now)
        for key, limit, window, hard in _auth_key_specs(source, username):
            if not hard:
                continue
            hits = _prune_auth_bucket_locked(key, now, window)
            if len(hits) + _AUTH_INFLIGHT.get(key, 0) >= limit:
                return True
    return False


def _note_auth_failure(source: str, username: str = "") -> None:
    now = time.time()
    with _AUTH_LOCK:
        _sweep_auth_locked(now)
        for key, _limit, _window, _hard in _auth_key_specs(source, username):
            if key not in _AUTH_FAILS and len(_AUTH_FAILS) >= _AUTH_MAX_BUCKETS:
                continue
            _AUTH_FAILS.setdefault(key, []).append(now)
        _sweep_auth_locked(now)


def _clear_auth_failures(source: str, username: str = "") -> None:
    with _AUTH_LOCK:
        for key, _limit, _window, _hard in _auth_key_specs(source, username):
            _AUTH_FAILS.pop(key, None)


def _too_many_attempts(is_page: bool) -> web.Response:
    message = "口令尝试次数过多，请稍后再试"
    if is_page:
        return web.Response(status=429, text=message, content_type="text/html", headers={"Retry-After": "300"})
    return web.json_response({"ok": False, "error": message}, status=429, headers={"Retry-After": "300"})


def _atomic_write_json(path: str, data: dict) -> None:
    directory = os.path.dirname(path) or "."
    os.makedirs(directory, exist_ok=True)
    fd, tmp = tempfile.mkstemp(prefix=".config-", suffix=".tmp", dir=directory)
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as handle:
            json.dump(data, handle, ensure_ascii=False, indent=2)
        os.replace(tmp, path)
    except Exception:
        try:
            os.remove(tmp)
        except OSError:
            pass
        raise


_UNSAFE_METHODS = {"POST", "PUT", "PATCH", "DELETE"}


def _cross_site(request: web.Request) -> bool:
    """跨站表单/脚本不能盲打工作台的登录态/管理/公网开关等接口。

    只在 8189 / 8186 这两个入口判断（那里看得到浏览器原始的 Host 和 Origin）；
    转发到 8188 之后 Host 已经变成 127.0.0.1，再比会全部误杀。
    没有 Origin 的请求（App、curl、手机原生客户端）照常放行。
    """
    if (request.headers.get("Sec-Fetch-Site") or "").lower() == "cross-site":
        return True
    origin = (request.headers.get("Origin") or "").strip()
    if not origin:
        return False
    if origin.lower() == "null":
        # 少数浏览器在表单提交时会给出不透明来源 null；只有明确同源导航才放行，
        # 缺省或跨站一率拒绝，避免被第三方沙箱表单绕过。
        site = (request.headers.get("Sec-Fetch-Site") or "").strip().lower()
        return site not in {"same-origin", "none"}
    host = (request.headers.get("Host") or "").strip().lower()
    if not host:
        return False
    try:
        parsed = URL(origin)
    except ValueError:
        return True
    return parsed.authority.lower() != host


async def _workbench_gate(request: web.Request) -> web.Response | None:
    """账号会话闸门；返回响应表示拦下，None 表示放行。"""
    # 账户登录表单：必须走 HTTPS（本机直连回环允许 HTTP）
    if request.path == "/workbench/_auth" and request.method == "POST":
        return await _handle_login_form(request)

    session_cookie = request.cookies.get(SESSION_COOKIE, "")
    account = _session_account(session_cookie, request)
    is_api = request.path.startswith("/workbench/api/")
    is_static = request.path.startswith("/workbench/static/") or request.path.startswith("/workbench/icon/")
    is_page = request.method == "GET" and not is_api
    is_login_api = request.path in ("/workbench/api/login", "/workbench/api/logout")

    if not request.path.startswith("/workbench"):
        return None
    if account is not None:
        if is_api and bool(account["password_reset_required"]):
            allowed_reset = {
                "/workbench/api/me",
                "/workbench/api/me/password",
                "/workbench/api/logout",
                "/workbench/api/health",
            }
            if request.path not in allowed_reset:
                return web.json_response(
                    {"ok": False, "error": "请先设置新密码", "code": "password_change_required"},
                    status=403,
                )
        return None

    allow_unpaired = (
        is_static
        or request.path in ("/workbench/sw.js", "/workbench/manifest.webmanifest")
        or request.path == "/workbench/api/health"
        or request.path.startswith("/workbench/api/me")
        or is_login_api
    )
    if allow_unpaired:
        return None
    if is_page:
        return web.Response(
            status=401, text=_login_page("请先登录", request.path), content_type="text/html"
        )
    return web.json_response({"ok": False, "error": "请先登录（没有有效会话）"}, status=401)


def _apply_security_headers(response: Any) -> None:
    # 基础安全响应头（管理页 / 手机网页 / API / 登录页 / 拦截响应都走这里）：
    # 禁止 MIME 嗅探；允许同源 iframe（手机网页内置管理页），拒绝第三方嵌入；
    # 收紧脚本与外部连接来源。
    if not isinstance(response, web.StreamResponse):
        return
    response.headers.setdefault("X-Content-Type-Options", "nosniff")
    response.headers.setdefault("X-Frame-Options", "SAMEORIGIN")
    # 用 same-origin 而不是 no-referrer：no-referrer 会让浏览器在登录表单 POST 时
    # 发送 `Origin: null`，被 _cross_site 当成跨站请求拒绝；same-origin 只在同源请求
    # 保留来源，跨站仍不泄露。
    response.headers.setdefault("Referrer-Policy", "same-origin")
    response.headers.setdefault("Permissions-Policy", "camera=(), microphone=(), geolocation=()")
    response.headers.setdefault(
        "Content-Security-Policy",
        "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; "
        "img-src 'self' data: blob:; media-src 'self' blob:; connect-src 'self'; "
        "font-src 'self' data:; frame-ancestors 'self'; base-uri 'self'; form-action 'self'",
    )


@web.middleware
async def _workbench_middleware(request: web.Request, handler):
    # 只治理工作台路由：不要影响 ComfyUI 自身的 API/扩展请求
    if not request.path.startswith("/workbench"):
        return await handler(request)
    if request.method in _UNSAFE_METHODS and _cross_site(request):
        resp = web.json_response({"ok": False, "error": "跨站请求被拒绝"}, status=403)
        _apply_security_headers(resp)
        return resp
    blocked = await _workbench_gate(request)
    if blocked is not None:
        _apply_security_headers(blocked)
        return blocked
    try:
        response = await handler(request)
    except UnicodeDecodeError:
        response = _json_error("请求体不是合法 JSON")
    if (
        request.path.startswith("/workbench/api/")
        and isinstance(response, web.StreamResponse)
        and "Cache-Control" not in response.headers
    ):
        response.headers["Cache-Control"] = "private, no-store, no-cache, must-revalidate"
    _apply_security_headers(response)
    # 滑动续期时同步刷新浏览器 Cookie 的 Max-Age；登录/登出自己会设置或清除 Cookie，不能覆盖。
    if (
        request.get("_wb_slide_session")
        and isinstance(response, web.StreamResponse)
        and request.cookies.get(SESSION_COOKIE)
        and SESSION_COOKIE not in response.cookies
    ):
        response.set_cookie(
            SESSION_COOKIE,
            request.cookies.get(SESSION_COOKIE, ""),
            max_age=SESSION_DAYS * 86400,
            httponly=True,
            samesite="Lax",
            secure=_login_cookie_secure(request),
        )
    return response


if getattr(PromptServer.instance, "app", None) is not None:
    PromptServer.instance.app.middlewares.append(_workbench_middleware)


def _core_headers(request: web.Request, addr: str | None = None) -> dict:
    """转发给 ComfyUI 本体的请求头：清掉客户端自带的身份头，补上真实客户端地址。"""
    headers = {
        key: value
        for key, value in request.headers.items()
        if key.lower()
        not in (
            "host", "content-length", "x-workbench-device", "x-workbench-public",
            "x-workbench-proxied", "x-workbench-addr", "x-workbench-https",
            "x-forwarded-proto",
        )
    }
    # ComfyUI 的 origin 中间件会比对 Host 与 Origin；这里统一改写成回环地址，
    # 否则手机从局域网 IP 发 POST 会被判 403。
    loopback = f"http://127.0.0.1:{getattr(PromptServer.instance, 'port', None) or 8188}"
    if "Origin" in headers:
        headers["Origin"] = loopback
    if "Referer" in headers:
        headers["Referer"] = f"{loopback}/"
    # 代理转发的来源永远是回环，把真实客户端地址带给核心（队列页要显示/限流）
    headers["X-Workbench-Addr"] = (addr if addr is not None else (request.remote or "")).strip()
    if getattr(request, "secure", False) or bool(request.get("_wb_https")):
        headers["X-Workbench-Https"] = "1"
    return headers


def _slide_cookie_header(request: web.Request) -> str:
    """给 LAN/公网代理响应补一条续期后的 wb_session Cookie（与核心入口 middleware 行为一致）。"""
    token = request.cookies.get(SESSION_COOKIE, "")
    if not token:
        return ""
    probe = web.Response()
    probe.set_cookie(
        SESSION_COOKIE,
        token,
        max_age=SESSION_DAYS * 86400,
        httponly=True,
        samesite="Lax",
        secure=_login_cookie_secure(request),
    )
    morsel = probe.cookies.get(SESSION_COOKIE)
    return morsel.OutputString() if morsel is not None else ""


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
            if (
                request.get("_wb_slide_session")
                and request.cookies.get(SESSION_COOKIE)
                and SESSION_COOKIE not in (upstream.headers.get("Set-Cookie", "") or "")
            ):
                line = _slide_cookie_header(request)
                if line:
                    existing = out_headers.pop("Set-Cookie", None)
                    out_headers["Set-Cookie"] = f"{existing}, {line}" if existing else line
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
    """局域网 / Tailscale 入口（8189，HTTPS）：过闸后转发给 ComfyUI 本体的 /workbench*。"""
    request["_wb_lan_listener"] = True
    if not _safe_proxy_path(request):
        raise web.HTTPNotFound()
    if request.method in _UNSAFE_METHODS and _cross_site(request):
        resp = web.json_response({"ok": False, "error": "跨站请求被拒绝"}, status=403)
        _apply_security_headers(resp)
        return resp

    blocked = await _workbench_gate(request)
    if blocked is not None:
        _apply_security_headers(blocked)
        return blocked
    # 8189 来的所有请求（含本机浏览器）都显式标记为代理，绝不让核心当成本机超管
    headers = _core_headers(request)
    headers["X-Workbench-Proxied"] = "1"
    return await _forward_to_core(request, headers)


async def _public_proxy(request: web.Request) -> web.Response:
    """公网隧道入口（只监听 127.0.0.1）：来访一律当外部设备，不做本机放行。"""
    request["_wb_public_listener"] = True
    request["_wb_https"] = True
    if not _safe_proxy_path(request):
        raise web.HTTPNotFound()
    if request.method in _UNSAFE_METHODS and _cross_site(request):
        resp = web.json_response({"ok": False, "error": "跨站请求被拒绝"}, status=403)
        _apply_security_headers(resp)
        return resp

    blocked = await _workbench_gate(request)
    if blocked is not None:
        _apply_security_headers(blocked)
        return blocked

    client_addr = _public_client_addr(request)
    headers = _core_headers(request, addr=client_addr)
    headers["X-Workbench-Proxied"] = "1"
    headers["X-Workbench-Public"] = "1"
    headers["X-Workbench-Https"] = "1"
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


def _save_config_key(key: str, value: Any) -> bool:
    path = os.path.join(_DATA_DIR, "config.json")
    data, valid = _workbench_config_checked()
    if not valid:
        LOGGER.warning("workbench: config.json 已损坏，拒绝写入 %s 以免覆盖原配置", key)
        return False
    data[key] = value
    try:
        _atomic_write_json(path, data)
        return True
    except OSError:
        LOGGER.warning("workbench: 保存 config 失败", exc_info=True)
        return False


def _set_remote_provider(provider: str) -> bool:
    """把线路选择写进 config.json（保留其它字段，无 BOM）。"""
    path = os.path.join(_DATA_DIR, "config.json")
    data, valid = _workbench_config_checked()
    if not valid:
        LOGGER.warning("workbench: config.json 已损坏，拒绝写入 remote.provider")
        return False
    remote = data.get("remote")
    if not isinstance(remote, dict):
        remote = {}
    remote["provider"] = provider
    data["remote"] = remote
    try:
        _atomic_write_json(path, data)
        return True
    except OSError:
        LOGGER.warning("workbench: 保存 remote.provider 失败", exc_info=True)
        return False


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


def _stop_tailscale_funnel() -> bool:
    """重置 Tailscale Funnel 并确认结果；返回 False 表示没确认关干净。"""
    exe = _tailscale_exe()
    if not os.path.isfile(exe) and shutil.which(exe) is None:
        # 未安装 Tailscale 时不存在 Funnel 配置，视为已关闭
        return not _funnel_configured()
    try:
        result = subprocess.run(
            [exe, "funnel", "reset"],
            timeout=20,
            creationflags=_NO_WINDOW,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
        )
        if result.returncode != 0:
            LOGGER.warning("workbench: tailscale funnel reset 退出码 %s", result.returncode)
            return False
    except (OSError, subprocess.SubprocessError):
        LOGGER.warning("workbench: 关闭 tailscale funnel 失败", exc_info=True)
        return False
    return not _funnel_configured()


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
    known_hosts = str(cfg.get("ssh_known_hosts") or "").strip()
    command = [
        ssh,
        "-T",
        "-o", "StrictHostKeyChecking=yes",
        "-o", "ExitOnForwardFailure=yes",
        "-o", "ServerAliveInterval=15",
        "-o", "ServerAliveCountMax=3",
        "-o", "TCPKeepAlive=yes",
    ]
    if known_hosts:
        command += ["-o", f"UserKnownHostsFile={known_hosts}"]
    command += [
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
    _REMOTE_STOP.set()
    _kill_tracked_tunnels()
    # 无论当前记录的 provider 是什么都重置 Funnel，确保远程入口真的关干净
    funnel_ok = _stop_tailscale_funnel()
    if not funnel_ok:
        _set_remote(
            "error",
            error="关闭 Tailscale Funnel 失败，请手动执行 tailscale funnel reset 检查",
            provider=state_provider or "tailscale",
        )
        return
    _set_remote("off")


# 退出时只清理自己起的隧道子进程；Tailscale Funnel 是 tailscaled 的配置，留着，
# 这样重启 ComfyUI 后固定地址还在（不需要重新开启）
atexit.register(_kill_tracked_tunnels)


@routes.get("/workbench/api/remote")
async def api_remote(request: web.Request) -> web.Response:
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    tailnet_host = await asyncio.get_running_loop().run_in_executor(
        None, lambda: _cached("tailnet_dns", 15.0, _tailnet_dns_name)
    )
    return web.json_response({
        "ok": True,
        "remote": _remote_snapshot(),
        "public_port": _public_port(),
        "provider": str(_remote_config().get("provider") or "auto"),
        "tailnet_host": tailnet_host,
    })


@routes.post("/workbench/api/remote/start")
async def api_remote_start(request: web.Request) -> web.Response:
    provider = ""
    try:
        data = await request.json()
    except (ValueError, aiohttp.ContentTypeError):
        data = {}
    if isinstance(data, dict):
        provider = str(data.get("provider") or "").strip()
    blocked = _require_admin(request)
    if blocked is not None:
        return blocked
    if provider in ("auto", "tailscale", "cloudflare", "localhost-run"):
        if not _set_remote_provider(provider):
            return _json_error("配置文件损坏或写入失败，未切换线路", 500)
    else:
        _cfg, _cfg_valid = _workbench_config_checked()
        if not _cfg_valid:
            return _json_error("配置文件损坏，无法读取线路设置", 500)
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


def _lan_tls_paths() -> tuple[str, str]:
    config = _workbench_config()
    cert = str(config.get("tls_cert") or "").strip() or os.path.join(_DATA_DIR, "lan-cert.pem")
    key = str(config.get("tls_key") or "").strip() or os.path.join(_DATA_DIR, "lan-key.pem")
    return cert, key


_LAN_SPKI_CACHE: dict[str, Any] = {"path": "", "mtime_ns": 0, "spki": ""}


def _lan_cert_spki() -> str:
    """当前局域网/Tailscale 监听证书的 SPKI SHA-256；证书不存在/不可解析返回空串。"""
    cert_path, _key_path = _lan_tls_paths()
    try:
        stat = os.stat(cert_path)
    except OSError:
        return ""
    if (
        _LAN_SPKI_CACHE.get("path") == cert_path
        and _LAN_SPKI_CACHE.get("mtime_ns") == stat.st_mtime_ns
    ):
        return str(_LAN_SPKI_CACHE.get("spki") or "")
    try:
        spki = certificate_spki_sha256(cert_path)
    except Exception:  # noqa: BLE001 - 健康检查不能因为证书解析失败整体 500
        LOGGER.debug("workbench: read LAN cert SPKI failed", exc_info=True)
        spki = ""
    _LAN_SPKI_CACHE.update(path=cert_path, mtime_ns=stat.st_mtime_ns, spki=spki)
    return spki


def _lan_tls_names() -> tuple[list[str], list[str]]:
    dns: list[str] = ["localhost"]
    ips: list[str] = ["127.0.0.1", "::1"]
    for getter in (_lan_ip, _tailscale_ip):
        try:
            value = str(getter() or "").strip()
        except Exception:  # noqa: BLE001
            value = ""
        if value and value not in ips:
            ips.append(value)
    extra = _workbench_config().get("tls_hosts")
    if isinstance(extra, list):
        for item in extra:
            text = str(item or "").strip()
            if not text:
                continue
            try:
                ipaddress.ip_address(text)
                if _canonical_ip_text(text) not in {_canonical_ip_text(v) for v in ips}:
                    ips.append(text)
            except ValueError:
                if text.lower() not in {v.lower() for v in dns}:
                    dns.append(text)
    return dns, ips


def _generate_lan_certificate(cert_path: str, key_path: str) -> None:
    """生成自签证书；LAN/Tailscale 地址变化重签时复用已有私钥，保持服务器身份稳定。"""
    dns, ips = _lan_tls_names()
    generate_self_signed_certificate(cert_path, key_path, dns, ips)


def _canonical_ip_text(value: str) -> str:
    """把 IP 文本规范成可比较的形式（OpenSSL 会把 ::1 解码成 0:0:0:0:0:0:0:1）。"""
    text = str(value or "").strip().strip("[]")
    try:
        return str(ipaddress.ip_address(text))
    except ValueError:
        return text.lower()


def _lan_certificate_needs_rotation(cert_path: str, key_path: str) -> bool:
    """证书缺失、临近过期（30 天内）或 SAN 已不覆盖当前 LAN/Tailscale 地址时需要重签。

    注意：同一地址在证书 SAN 里的文本形式可能不同（IPv6 压缩/展开），必须先规范化再比较，
    否则每次启动都会误判 SAN 缺失并重签，导致已固定证书的客户端全部连不上。
    """
    if not (os.path.isfile(cert_path) and os.path.isfile(key_path)):
        return True
    try:
        info = ssl._ssl._test_decode_cert(cert_path)  # type: ignore[attr-defined]
        not_after = ssl.cert_time_to_seconds(str(info.get("notAfter") or ""))
        if not_after <= time.time() + 30 * 86400:
            return True
        san = info.get("subjectAltName") or ()
        have_dns = {str(value).lower() for kind, value in san if str(kind).lower() == "dns"}
        have_ip = {
            _canonical_ip_text(value)
            for kind, value in san
            if str(kind).lower() in ("ip address", "ip")
        }
        dns, ips = _lan_tls_names()
        if any(item.lower() not in have_dns for item in dns):
            return True
        if any(_canonical_ip_text(item) not in have_ip for item in ips):
            return True
        return False
    except Exception:  # noqa: BLE001 - 解析失败按需要重签处理
        return True


def _lan_ssl_context() -> ssl.SSLContext | None:
    cert_path, key_path = _lan_tls_paths()
    if _lan_certificate_needs_rotation(cert_path, key_path):
        try:
            LOGGER.info("workbench: LAN TLS 证书缺失/过期或 SAN 变化，重新生成证书")
            _generate_lan_certificate(cert_path, key_path)
        except Exception:  # noqa: BLE001
            LOGGER.exception("workbench: 生成/轮换 LAN TLS 证书失败，拒绝启动明文 LAN 入口")
            return None
    try:
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        context.minimum_version = ssl.TLSVersion.TLSv1_2
        context.load_cert_chain(cert_path, key_path)
        return context
    except (OSError, ssl.SSLError):
        LOGGER.exception("workbench: 加载 LAN TLS 证书失败，拒绝启动明文 LAN 入口")
        return None


def _start_lan_server() -> None:
    if not _lan_enabled():
        LOGGER.info("workbench: LAN entry disabled by config")
        return
    ssl_context = _lan_ssl_context()
    if ssl_context is None:
        LOGGER.error("workbench: LAN entry 未启动（HTTPS 配置失败）")
        return

    def runner() -> None:
        loop = asyncio.new_event_loop()
        asyncio.set_event_loop(loop)

        async def make_site(ctx: ssl.SSLContext):
            app = web.Application(client_max_size=MAX_UPLOAD)
            app.router.add_route("*", "/{tail:.*}", _lan_proxy)
            app_runner = web.AppRunner(app)
            await app_runner.setup()
            site = web.TCPSite(app_runner, "0.0.0.0", LAN_PORT, ssl_context=ctx)
            await site.start()
            return app_runner, site

        async def serve() -> None:
            nonlocal ssl_context
            app_runner, site = await make_site(ssl_context)
            LOGGER.info("workbench: LAN entry https://0.0.0.0:%s/workbench", LAN_PORT)
            while True:
                await asyncio.sleep(60)
                cert_path, key_path = _lan_tls_paths()
                if not _lan_certificate_needs_rotation(cert_path, key_path):
                    continue
                new_ctx = _lan_ssl_context()
                if new_ctx is None:
                    continue
                LOGGER.info("workbench: LAN TLS 证书 SAN/有效期已变化，重启 LAN 监听加载新证书")
                try:
                    await site.stop()
                    await app_runner.cleanup()
                except Exception:  # noqa: BLE001
                    LOGGER.debug("workbench: stop old LAN listener failed", exc_info=True)
                ssl_context = new_ctx
                while True:
                    try:
                        app_runner, site = await make_site(ssl_context)
                        LOGGER.info("workbench: LAN listener reloaded with new certificate")
                        break
                    except Exception:  # noqa: BLE001
                        LOGGER.exception("workbench: reload LAN listener failed; retrying in 5s")
                        await asyncio.sleep(5)
                        cert_path, key_path = _lan_tls_paths()
                        if _lan_certificate_needs_rotation(cert_path, key_path):
                            refreshed = _lan_ssl_context()
                            if refreshed is not None:
                                ssl_context = refreshed

        try:
            loop.run_until_complete(serve())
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


def _run_startup_maintenance(name: str, fn: Any) -> None:
    """启动数据迁移单步失败只记录日志，不能连带让整个插件导入失败导致全部路由消失。"""
    try:
        fn()
    except Exception:  # noqa: BLE001
        LOGGER.exception("workbench: startup maintenance %s failed; plugin continues", name)


_kill_stale_tunnels()
_start_lan_server()
_start_public_server()
_start_progress_listener()
_run_startup_maintenance("backfill_prompt_categories", _backfill_prompt_categories)
_run_startup_maintenance("dedupe_prompts", lambda: _dedupe_prompts(None))
_run_startup_maintenance("migrate_prompt_dedupe_keys", _migrate_prompt_dedupe_keys)
_run_startup_maintenance("blank_all_template_prompts", _blank_all_template_prompts)
_run_startup_maintenance("migrate_image_params", _migrate_image_params)
_run_startup_maintenance("restore_tailscale_state", _restore_tailscale_state)
_run_startup_maintenance("start_remote", _start_remote)
_run_startup_maintenance("schedule_theme_backfill_startup", _schedule_theme_backfill_startup)


def _bootstrap_ollama_bg() -> None:
    try:
        asyncio.run(_ensure_ollama())
    except Exception:  # noqa: BLE001
        LOGGER.debug("workbench: ollama bootstrap failed", exc_info=True)


threading.Thread(target=_bootstrap_ollama_bg, name="workbench-ollama", daemon=True).start()

LOGGER.info("ComfyUI Workbench ready: /workbench")
