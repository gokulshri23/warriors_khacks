"""TrackHER server: receives phone heartbeats, runs the silence alarm,
and serves the Police Control Room website."""

import asyncio
import sqlite3
import time
from contextlib import asynccontextmanager
from pathlib import Path

from fastapi import FastAPI, HTTPException
from fastapi.responses import RedirectResponse
from fastapi.staticfiles import StaticFiles
from pydantic import BaseModel

import sms

BASE = Path(__file__).parent
DB_PATH = BASE / "trackher.db"

# Seconds of silence before "Lost contact" (T24). Secure zone / saved place: never.
SILENCE_LIMIT = {"high_risk": 60, "caution": 300, "unverified": 300}
CHECK_EVERY = 10  # seconds between silence checks


# ---------- database ----------

def db():
    conn = sqlite3.connect(DB_PATH)
    conn.row_factory = sqlite3.Row
    return conn


def init_db():
    with db() as c:
        c.executescript("""
        CREATE TABLE IF NOT EXISTS users (
            id TEXT PRIMARY KEY,
            name TEXT NOT NULL,
            contacts TEXT DEFAULT ''          -- comma-separated phone numbers
        );
        CREATE TABLE IF NOT EXISTS status (
            user_id TEXT PRIMARY KEY,
            last_seen REAL, lat REAL, lon REAL, battery INTEGER,
            zone TEXT,                        -- secure / caution / high_risk / unverified / saved_place
            state TEXT                        -- normal / lost_contact
        );
        CREATE TABLE IF NOT EXISTS heartbeats (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            user_id TEXT, ts REAL, lat REAL, lon REAL, battery INTEGER, zone TEXT
        );
        CREATE TABLE IF NOT EXISTS incidents (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            user_id TEXT, type TEXT,          -- lost_contact (later: alert types)
            stage INTEGER,                    -- 1 = amber, 2 = red
            status TEXT,                      -- open / acknowledged / resolved
            lat REAL, lon REAL, zone TEXT,
            created REAL, updated REAL
        );
        CREATE TABLE IF NOT EXISTS events (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            incident_id INTEGER, ts REAL, text TEXT
        );
        """)


def add_event(c, incident_id, text):
    now = time.time()
    c.execute("INSERT INTO events (incident_id, ts, text) VALUES (?,?,?)", (incident_id, now, text))
    c.execute("UPDATE incidents SET updated=? WHERE id=?", (now, incident_id))


def open_incident(c, user_id, kind):
    return c.execute(
        "SELECT * FROM incidents WHERE user_id=? AND type=? AND status!='resolved'",
        (user_id, kind)).fetchone()


def maps_link(lat, lon):
    return f"https://maps.google.com/?q={lat:.6f},{lon:.6f}"


def contacts_of(c, user_id):
    row = c.execute("SELECT contacts FROM users WHERE id=?", (user_id,)).fetchone()
    return [n.strip() for n in (row["contacts"] if row else "").split(",") if n.strip()]


# ---------- silence alarm (T24) ----------

def check_silence():
    now = time.time()
    with db() as c:
        rows = c.execute(
            "SELECT s.*, u.name FROM status s JOIN users u ON u.id = s.user_id "
            "WHERE s.state='normal'").fetchall()
        for s in rows:
            limit = SILENCE_LIMIT.get(s["zone"])
            if limit is None or now - s["last_seen"] < limit:
                continue
            c.execute("UPDATE status SET state='lost_contact' WHERE user_id=?", (s["user_id"],))
            cur = c.execute(
                "INSERT INTO incidents (user_id, type, stage, status, lat, lon, zone, created, updated) "
                "VALUES (?,?,?,?,?,?,?,?,?)",
                (s["user_id"], "lost_contact", 1, "open", s["lat"], s["lon"], s["zone"], now, now))
            mins = int((now - s["last_seen"]) // 60)
            add_event(c, cur.lastrowid, f"No heartbeat for {mins} min in {s['zone']} zone. Lost contact.")
            text = (f"TrackHER: Lost contact with {s['name']}. "
                    f"Last location: {maps_link(s['lat'], s['lon'])} "
                    f"at {time.strftime('%I:%M %p', time.localtime(s['last_seen']))}. Trying to reach her.")
            result = sms.send(contacts_of(c, s["user_id"]), text)
            add_event(c, cur.lastrowid, f"Gateway SMS: {result}")


async def silence_loop():
    while True:
        try:
            check_silence()
        except Exception as e:  # keep the loop alive whatever happens
            print("silence check error:", e)
        await asyncio.sleep(CHECK_EVERY)


@asynccontextmanager
async def lifespan(app):
    init_db()
    task = asyncio.create_task(silence_loop())
    yield
    task.cancel()


app = FastAPI(title="TrackHER server", lifespan=lifespan)


# ---------- API ----------

class Heartbeat(BaseModel):
    user_id: str
    name: str
    lat: float
    lon: float
    battery: int
    zone: str  # secure / caution / high_risk / unverified / saved_place
    contacts: str = ""  # comma-separated numbers (sent once at setup, kept updated)


@app.post("/api/heartbeat")
def heartbeat(hb: Heartbeat):
    now = time.time()
    with db() as c:
        c.execute(
            "INSERT INTO users (id, name, contacts) VALUES (?,?,?) "
            "ON CONFLICT(id) DO UPDATE SET name=excluded.name, "
            "contacts=CASE WHEN excluded.contacts!='' THEN excluded.contacts ELSE users.contacts END",
            (hb.user_id, hb.name, hb.contacts))
        c.execute("INSERT INTO heartbeats (user_id, ts, lat, lon, battery, zone) VALUES (?,?,?,?,?,?)",
                  (hb.user_id, now, hb.lat, hb.lon, hb.battery, hb.zone))
        prev = c.execute("SELECT state FROM status WHERE user_id=?", (hb.user_id,)).fetchone()
        c.execute(
            "INSERT INTO status (user_id, last_seen, lat, lon, battery, zone, state) "
            "VALUES (?,?,?,?,?,?,'normal') ON CONFLICT(user_id) DO UPDATE SET "
            "last_seen=excluded.last_seen, lat=excluded.lat, lon=excluded.lon, "
            "battery=excluded.battery, zone=excluded.zone, state='normal'",
            (hb.user_id, now, hb.lat, hb.lon, hb.battery, hb.zone))
        # T25: back online after lost contact
        if prev and prev["state"] == "lost_contact":
            inc = open_incident(c, hb.user_id, "lost_contact")
            if inc:
                add_event(c, inc["id"], "Phone back online. Heartbeat received again.")
                sms.send(contacts_of(c, hb.user_id),
                         f"TrackHER: {hb.name}'s phone is back online. "
                         f"Location: {maps_link(hb.lat, hb.lon)}")
    return {"ok": True}


@app.get("/api/live")
def live():
    now = time.time()
    with db() as c:
        rows = c.execute(
            "SELECT s.*, u.name FROM status s JOIN users u ON u.id = s.user_id").fetchall()
    return [dict(r) | {"seconds_ago": int(now - r["last_seen"])} for r in rows]


@app.get("/api/incidents")
def incidents():
    with db() as c:
        incs = c.execute(
            "SELECT i.*, u.name FROM incidents i JOIN users u ON u.id = i.user_id "
            "ORDER BY (i.status='resolved'), i.stage DESC, i.created DESC LIMIT 50").fetchall()
        out = []
        for i in incs:
            ev = c.execute("SELECT ts, text FROM events WHERE incident_id=? ORDER BY ts",
                           (i["id"],)).fetchall()
            out.append(dict(i) | {"events": [dict(e) for e in ev]})
    return out


def _set_status(incident_id, new_status, event_text, sms_text):
    with db() as c:
        inc = c.execute("SELECT i.*, u.name FROM incidents i JOIN users u ON u.id=i.user_id "
                        "WHERE i.id=?", (incident_id,)).fetchone()
        if not inc:
            raise HTTPException(404, "incident not found")
        c.execute("UPDATE incidents SET status=? WHERE id=?", (new_status, incident_id))
        add_event(c, incident_id, event_text)
        sms.send(contacts_of(c, inc["user_id"]), sms_text.format(name=inc["name"]))
    return {"ok": True}


@app.post("/api/incidents/{incident_id}/ack")  # T20
def acknowledge(incident_id: int):
    return _set_status(incident_id, "acknowledged", "Acknowledged by control room.",
                       "TrackHER: The control room has seen the alert for {name} and is responding.")


@app.post("/api/incidents/{incident_id}/resolve")  # T22
def resolve(incident_id: int):
    return _set_status(incident_id, "resolved", "Resolved by control room.",
                       "TrackHER: The incident for {name} is resolved. She is safe.")


# ---------- websites ----------

app.mount("/police", StaticFiles(directory=BASE / "static" / "police", html=True), name="police")


@app.get("/")
def home():
    return RedirectResponse("/police/")
