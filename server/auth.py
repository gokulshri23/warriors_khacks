"""Logins for TrackHER.

Staff (websites):  username + password, stored as PBKDF2 hashes. Session in an HttpOnly cookie.
                   Roles: "police" (Control Room) and "city" (City Administration).
                   Passwords come from server/.env (never from code or GitHub):
                       POLICE_USER=police      POLICE_PASSWORD=...
                       CITY_USER=city          CITY_PASSWORD=...
                   If a password is missing, a random one is generated and printed once in the terminal.
App (phone):       phone number + 6-digit one-time code sent by SMS through the gateway phone.
                   The app then sends "Authorization: Bearer <token>" with every request.
"""

import hashlib
import hmac
import os
import secrets
import time

from fastapi import HTTPException, Request

import sms

SESSION_COOKIE = "th_session"
SESSION_HOURS = 12
OTP_MINUTES = 5
MAX_OTP_TRIES = 5
LOCK_AFTER = 5          # wrong passwords
LOCK_SECONDS = 120

_db = None
_failed = {}            # ip -> (count, first_fail_time)


def setup(db_func):
    """Create tables and staff accounts. db_func() returns a sqlite connection."""
    global _db
    _db = db_func
    with _db() as c:
        c.executescript("""
        CREATE TABLE IF NOT EXISTS staff (username TEXT PRIMARY KEY, role TEXT, salt TEXT, pw_hash TEXT);
        CREATE TABLE IF NOT EXISTS sessions (token TEXT PRIMARY KEY, username TEXT, role TEXT, expires REAL);
        CREATE TABLE IF NOT EXISTS app_users (phone TEXT PRIMARY KEY, user_id TEXT, name TEXT, created REAL);
        CREATE TABLE IF NOT EXISTS app_tokens (token TEXT PRIMARY KEY, phone TEXT, user_id TEXT, created REAL);
        CREATE TABLE IF NOT EXISTS otps (phone TEXT PRIMARY KEY, code_hash TEXT, expires REAL, tries INTEGER);
        """)
    for role in ("police", "city"):
        user = os.environ.get(f"{role.upper()}_USER", role)
        pw = os.environ.get(f"{role.upper()}_PASSWORD", "")
        with _db() as c:
            exists = c.execute("SELECT 1 FROM staff WHERE username=?", (user,)).fetchone()
        if pw:
            set_password(user, role, pw)          # .env always wins
        elif not exists:
            pw = secrets.token_urlsafe(8)
            set_password(user, role, pw)
            print(f"\n*** New {role} login created: username '{user}', password '{pw}'"
                  f" (put {role.upper()}_PASSWORD=... in server/.env to choose your own) ***\n")


def _hash(pw: str, salt: str) -> str:
    return hashlib.pbkdf2_hmac("sha256", pw.encode(), bytes.fromhex(salt), 200_000).hex()


def set_password(username, role, pw):
    salt = secrets.token_hex(16)
    with _db() as c:
        c.execute("INSERT INTO staff (username, role, salt, pw_hash) VALUES (?,?,?,?) "
                  "ON CONFLICT(username) DO UPDATE SET role=excluded.role, salt=excluded.salt, pw_hash=excluded.pw_hash",
                  (username, role, salt, _hash(pw, salt)))


# ---------- staff login ----------

def staff_login(username: str, password: str, ip: str):
    count, first = _failed.get(ip, (0, 0))
    if count >= LOCK_AFTER and time.time() - first < LOCK_SECONDS:
        raise HTTPException(429, f"Too many wrong tries. Wait {LOCK_SECONDS // 60} minutes.")
    with _db() as c:
        row = c.execute("SELECT * FROM staff WHERE username=?", (username.strip(),)).fetchone()
    if not row or not hmac.compare_digest(row["pw_hash"], _hash(password, row["salt"])):
        if time.time() - first > LOCK_SECONDS:
            count, first = 0, time.time()
        _failed[ip] = (count + 1, first)
        raise HTTPException(401, "Wrong username or password")
    _failed.pop(ip, None)
    token = secrets.token_urlsafe(32)
    with _db() as c:
        c.execute("INSERT INTO sessions (token, username, role, expires) VALUES (?,?,?,?)",
                  (token, row["username"], row["role"], time.time() + SESSION_HOURS * 3600))
    return token, row["role"], row["username"]


def staff_logout(token):
    with _db() as c:
        c.execute("DELETE FROM sessions WHERE token=?", (token,))


def current_staff(request: Request):
    token = request.cookies.get(SESSION_COOKIE, "")
    with _db() as c:
        row = c.execute("SELECT * FROM sessions WHERE token=? AND expires>?", (token, time.time())).fetchone()
    return dict(row) if row else None


def require(role):
    """FastAPI dependency: only a logged-in staff member with this role."""
    def dep(request: Request):
        s = current_staff(request)
        if not s:
            raise HTTPException(401, "Please log in")
        if s["role"] != role:
            raise HTTPException(403, f"This page is for {role} staff only")
        return s
    return dep


# ---------- app login (phone + OTP) ----------

def _norm_phone(phone: str) -> str:
    p = "".join(ch for ch in phone if ch.isdigit() or ch == "+")
    if not p.startswith("+"):
        p = "+91" + p[-10:]
    if len(p) < 12:
        raise HTTPException(400, "Enter a valid mobile number")
    return p


def request_otp(phone: str):
    phone = _norm_phone(phone)
    code = f"{secrets.randbelow(1_000_000):06d}"
    with _db() as c:
        c.execute("INSERT INTO otps (phone, code_hash, expires, tries) VALUES (?,?,?,0) "
                  "ON CONFLICT(phone) DO UPDATE SET code_hash=excluded.code_hash, expires=excluded.expires, tries=0",
                  (phone, hashlib.sha256(code.encode()).hexdigest(), time.time() + OTP_MINUTES * 60))
    result = sms.send([phone], f"Your TrackHER login code is {code}. It expires in {OTP_MINUTES} minutes. "
                               f"Do not share it.")
    if not result.startswith("sent"):
        # gateway off or failed: show the code in the server terminal so login never gets stuck
        print(f"[SMS NOT SENT: {result}] TrackHER login code for {phone}: {code}")
    return phone, result


def verify_otp(phone: str, code: str, name: str):
    phone = _norm_phone(phone)
    with _db() as c:
        row = c.execute("SELECT * FROM otps WHERE phone=?", (phone,)).fetchone()
        if not row or row["expires"] < time.time():
            raise HTTPException(400, "Code expired. Ask for a new code.")
        if row["tries"] >= MAX_OTP_TRIES:
            raise HTTPException(429, "Too many wrong codes. Ask for a new code.")
        if not hmac.compare_digest(row["code_hash"], hashlib.sha256(code.strip().encode()).hexdigest()):
            c.execute("UPDATE otps SET tries=tries+1 WHERE phone=?", (phone,))
            raise HTTPException(401, "Wrong code")
        c.execute("DELETE FROM otps WHERE phone=?", (phone,))
        user = c.execute("SELECT * FROM app_users WHERE phone=?", (phone,)).fetchone()
        user_id = user["user_id"] if user else "u_" + secrets.token_hex(6)
        c.execute("INSERT INTO app_users (phone, user_id, name, created) VALUES (?,?,?,?) "
                  "ON CONFLICT(phone) DO UPDATE SET name=excluded.name", (phone, user_id, name.strip(), time.time()))
        token = secrets.token_urlsafe(32)
        c.execute("INSERT INTO app_tokens (token, phone, user_id, created) VALUES (?,?,?,?)",
                  (token, phone, user_id, time.time()))
    return token, user_id, phone


def app_user(request: Request):
    """FastAPI dependency: the phone must send a valid login token."""
    auth = request.headers.get("Authorization", "")
    token = auth[7:] if auth.startswith("Bearer ") else ""
    with _db() as c:
        row = c.execute("SELECT * FROM app_tokens WHERE token=?", (token,)).fetchone()
    if not row:
        raise HTTPException(401, "Login required")
    return dict(row)
