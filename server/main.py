"""
GhostLocation 服务端试用计数 (按 ANDROID_ID 计数, 抗卸载重装)
================================================================

部署:
    1) pip install -r requirements.txt
    2) 设置环境变量 TRIAL_HMAC_SECRET (必须与服务端/客户端一致, 用强随机值)
       可选: TRIAL_BASE_URL / TRIAL_FREE_LIMIT / TRIAL_BONUS_LIMIT / TRIAL_DB_PATH
    3) uvicorn main:app --host 0.0.0.0 --port 8000
    4) 在 App 的 DeviceTrialStore.kt 里把 REMOTE_TRIAL_BASE_URL 改为
       "https://你的域名/ghostlocation" (结尾不要带 /api/trial, 代码会自动拼)

接口:
    GET  /api/trial?android_id=X&ts=秒&sig=HMAC     -> 查询状态
    POST /api/trial  {android_id, op, ts, sig}        -> 执行操作
         op = consume_free | consume_bonus | grant_bonus | reconcile
    GET  /healthz                                    -> 健康检查

安全:
    - 每个请求带 HMAC-SHA256(SECRET, "android_id|op|ts"), 服务端校验 + 防重放(±300s)
    - 这是"提高门槛"级别, 密钥在客户端可被反编译拿到; 对免费试用是合理的权衡
    - 要做到更强防刷需要设备硬件指纹 + 风控, 超出本服务范围
"""
import os
import time
import sqlite3
import hmac
import hashlib
import json
from datetime import datetime, timezone

from fastapi import FastAPI, Request, HTTPException
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import JSONResponse

SECRET = os.environ.get("TRIAL_HMAC_SECRET", "CHANGE_ME_GHOSTLOCATION_SECRET_2026")
FREE_LIMIT = int(os.environ.get("TRIAL_FREE_LIMIT", "5"))
BONUS_LIMIT = int(os.environ.get("TRIAL_BONUS_LIMIT", "5"))
DB_PATH = os.environ.get("TRIAL_DB_PATH", os.path.join(os.path.dirname(__file__), "trial.db"))
REPLAY_WINDOW = 300  # 秒

app = FastAPI(title="GhostLocation Trial Server")
app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_methods=["*"],
    allow_headers=["*"],
)


def now_iso() -> str:
    return datetime.now(timezone.utc).isoformat()


def get_db() -> sqlite3.Connection:
    conn = sqlite3.connect(DB_PATH)
    conn.row_factory = sqlite3.Row
    conn.execute(
        """CREATE TABLE IF NOT EXISTS devices(
            android_id  TEXT PRIMARY KEY,
            free_used   INTEGER NOT NULL DEFAULT 0,
            bonus_used  INTEGER NOT NULL DEFAULT 0,
            bonus_given INTEGER NOT NULL DEFAULT 0,
            created_at  TEXT NOT NULL,
            updated_at  TEXT NOT NULL
        )"""
    )
    return conn


def sign(android_id: str, op: str, ts: int) -> str:
    msg = f"{android_id}|{op}|{ts}".encode("utf-8")
    return hmac.new(SECRET.encode("utf-8"), msg, hashlib.sha256).hexdigest()


def verify_sig(android_id: str, op: str, ts_raw, sig) -> bool:
    try:
        ts = int(ts_raw)
    except (TypeError, ValueError):
        return False
    if abs(time.time() - ts) > REPLAY_WINDOW:
        return False
    expected = sign(android_id, op, ts)
    return hmac.compare_digest(expected, sig or "")


def get_or_create(conn: sqlite3.Connection, android_id: str):
    row = conn.execute("SELECT * FROM devices WHERE android_id=?", (android_id,)).fetchone()
    if row is None:
        t = now_iso()
        conn.execute(
            "INSERT INTO devices(android_id, free_used, bonus_used, bonus_given, created_at, updated_at) VALUES (?,0,0,0,?,?)",
            (android_id, t, t),
        )
        conn.commit()
        row = conn.execute("SELECT * FROM devices WHERE android_id=?", (android_id,)).fetchone()
    return row


def to_state(row) -> dict:
    return {
        "android_id": row["android_id"],
        "free_used": row["free_used"],
        "bonus_used": row["bonus_used"],
        "bonus_given": bool(row["bonus_given"]),
        "free_limit": FREE_LIMIT,
        "bonus_limit": BONUS_LIMIT,
    }


@app.get("/api/trial")
def trial_status(android_id: str, ts: str = "", sig: str = ""):
    if not android_id:
        raise HTTPException(400, "android_id required")
    if not verify_sig(android_id, "status", ts, sig):
        raise HTTPException(403, "bad signature")
    conn = get_db()
    try:
        return to_state(get_or_create(conn, android_id))
    finally:
        conn.close()


@app.post("/api/trial")
async def trial_op(request: Request):
    try:
        body = await request.json()
    except Exception:
        raise HTTPException(400, "invalid json")
    android_id = body.get("android_id", "")
    op = body.get("op", "")
    ts = body.get("ts", "")
    sig = body.get("sig", "")
    if not android_id or op not in ("consume_free", "consume_bonus", "grant_bonus", "reconcile"):
        raise HTTPException(400, "invalid params")
    if not verify_sig(android_id, op, ts, sig):
        raise HTTPException(403, "bad signature")
    conn = get_db()
    try:
        row = get_or_create(conn, android_id)
        if op == "consume_free":
            if row["free_used"] < FREE_LIMIT:
                conn.execute(
                    "UPDATE devices SET free_used=free_used+1, updated_at=? WHERE android_id=?",
                    (now_iso(), android_id),
                )
        elif op == "consume_bonus":
            if row["bonus_given"] and row["bonus_used"] < BONUS_LIMIT:
                conn.execute(
                    "UPDATE devices SET bonus_used=bonus_used+1, updated_at=? WHERE android_id=?",
                    (now_iso(), android_id),
                )
        elif op == "grant_bonus":
            if not row["bonus_given"]:
                conn.execute(
                    "UPDATE devices SET bonus_given=1, updated_at=? WHERE android_id=?",
                    (now_iso(), android_id),
                )
        elif op == "reconcile":
            # 离线期间本地多消耗的, 用 max 合并回服务端, 保证不丢计数
            fu = max(row["free_used"], int(body.get("free_used", 0) or 0))
            bu = max(row["bonus_used"], int(body.get("bonus_used", 0) or 0))
            bg = 1 if (row["bonus_given"] or bool(body.get("bonus_given", False))) else 0
            conn.execute(
                "UPDATE devices SET free_used=?, bonus_used=?, bonus_given=?, updated_at=? WHERE android_id=?",
                (fu, bu, bg, now_iso(), android_id),
            )
        conn.commit()
        row = conn.execute("SELECT * FROM devices WHERE android_id=?", (android_id,)).fetchone()
        return to_state(row)
    finally:
        conn.close()


@app.get("/healthz")
def health():
    return {"ok": True}
