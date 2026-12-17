"""TrackHER server: receives phone heartbeats, runs the silence alarm,
and serves the Police Control Room website."""

import asyncio
import json
import sqlite3
import time
from contextlib import asynccontextmanager
from pathlib import Path

from fastapi import Depends, FastAPI, HTTPException, Request, Response
from fastapi.responses import RedirectResponse
from fastapi.staticfiles import StaticFiles
from pydantic import BaseModel

import sms
import auth

BASE = Path(__file__).parent
DB_PATH = BASE / "trackher.db"

# Seconds of silence before "Lost contact" (T24) = about 3 missed heartbeats.
# Phone heartbeat: every 20 s in High-Risk, every 60 s in Caution. Secure zone / saved place: never.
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
        CREATE TABLE IF NOT EXISTS reports (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            street_id TEXT, street_name TEXT, category TEXT, note TEXT,
            lat REAL, lon REAL, band TEXT, status TEXT, created REAL, updated REAL
        );
        CREATE TABLE IF NOT EXISTS report_events (
            id INTEGER PRIMARY KEY AUTOINCREMENT, report_id INTEGER, ts REAL, text TEXT
        );
        CREATE TABLE IF NOT EXISTS ratings (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            street_id TEXT, rating INTEGER, band TEXT, lat REAL, lon REAL, ts REAL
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
    auth.setup(db)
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
    simulated: bool = False  # demo: position chosen in the app, not real GPS


SIMULATED = set()  # users whose current position is a demo simulation


@app.post("/api/heartbeat")
def heartbeat(hb: Heartbeat, me: dict = Depends(auth.app_user)):
    hb.user_id = me["user_id"]  # identity comes from the login token, not from the phone
    now = time.time()
    (SIMULATED.add if hb.simulated else SIMULATED.discard)(hb.user_id)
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
        alert_open = c.execute(
            "SELECT 1 FROM incidents WHERE user_id=? AND type!='lost_contact' AND status!='resolved'",
            (hb.user_id,)).fetchone() is not None
    # The phone uses alert_open to clear its alert once the control room resolves it.
    return {"ok": True, "alert_open": alert_open}


@app.get("/api/live")
def live(_staff: dict = Depends(auth.require("police"))):
    now = time.time()
    with db() as c:
        rows = c.execute(
            "SELECT s.*, u.name FROM status s JOIN users u ON u.id = s.user_id").fetchall()
    return [dict(r) | {"seconds_ago": int(now - r["last_seen"]), "simulated": r["user_id"] in SIMULATED}
            for r in rows]


@app.get("/api/incidents")
def incidents(_staff: dict = Depends(auth.require("police"))):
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
def acknowledge(incident_id: int, _staff: dict = Depends(auth.require("police"))):
    return _set_status(incident_id, "acknowledged", "Acknowledged by control room.",
                       "TrackHER: The control room has seen the alert for {name} and is responding.")


@app.post("/api/incidents/{incident_id}/resolve")  # T22
def resolve(incident_id: int, _staff: dict = Depends(auth.require("police"))):
    return _set_status(incident_id, "resolved", "Resolved by control room.",
                       "TrackHER: The incident for {name} is resolved. She is safe.")


# ---------- alerts from her phone (T16-T19, T22) ----------

ALERT_LABEL = {
    "no_reply": "No reply to safety check",
    "duress": "Duress PIN entered (silent)",
    "high_risk_points": "Risk Points 70+ (silent)",
    "power_button": "Power-button pattern (silent)",
    "manual_sos": "Manual SOS (silent)",
}


class Alert(BaseModel):
    user_id: str
    name: str = ""
    type: str          # one of ALERT_LABEL keys
    stage: int         # 1 = amber, 2 = red
    lat: float
    lon: float
    zone: str = ""
    sms_sent: bool = True  # did her phone manage to send the SMS itself?
    contacts: str = ""


@app.post("/api/alert")
def alert(a: Alert, me: dict = Depends(auth.app_user)):
    a.user_id = me["user_id"]
    now = time.time()
    label = ALERT_LABEL.get(a.type, a.type)
    with db() as c:
        c.execute(
            "INSERT INTO users (id, name, contacts) VALUES (?,?,?) ON CONFLICT(id) DO UPDATE SET "
            "contacts=CASE WHEN excluded.contacts!='' THEN excluded.contacts ELSE users.contacts END",
            (a.user_id, a.name or "TrackHER user", a.contacts))
        inc = c.execute(
            "SELECT * FROM incidents WHERE user_id=? AND type!='lost_contact' AND status!='resolved' "
            "ORDER BY id DESC LIMIT 1", (a.user_id,)).fetchone()
        if inc:
            # same emergency getting worse: upgrade the existing card
            new_stage = max(inc["stage"], a.stage)
            c.execute("UPDATE incidents SET stage=?, type=?, lat=?, lon=?, status='open' WHERE id=?",
                      (new_stage, a.type if a.stage >= inc["stage"] else inc["type"], a.lat, a.lon, inc["id"]))
            inc_id = inc["id"]
            add_event(c, inc_id, f"Stage {a.stage}: {label}.")
        else:
            cur = c.execute(
                "INSERT INTO incidents (user_id, type, stage, status, lat, lon, zone, created, updated) "
                "VALUES (?,?,?,?,?,?,?,?,?)",
                (a.user_id, a.type, a.stage, "open", a.lat, a.lon, a.zone, now, now))
            inc_id = cur.lastrowid
            add_event(c, inc_id, f"Stage {a.stage}: {label}.")
        add_event(c, inc_id, "Her phone: SMS " + ("sent from her SIM." if a.sms_sent
                                                  else "could NOT be sent (no balance / blocked)."))
        # Second, independent path: the control-room gateway always sends its own copy,
        # so the family is informed even if her SIM failed.
        name = a.name or "TrackHER user"
        text = (f"TrackHER Control Room: {'EMERGENCY' if a.stage >= 2 else 'ALERT'} for {name}. "
                f"Location: {maps_link(a.lat, a.lon)} "
                f"at {time.strftime('%I:%M %p', time.localtime(now))}.")
        add_event(c, inc_id, "Gateway SMS: " + sms.send(contacts_of(c, a.user_id), text))
    return {"ok": True, "incident_id": inc_id}


class Cancel(BaseModel):
    user_id: str


@app.post("/api/alert/cancel")
def cancel_alert(x: Cancel, me: dict = Depends(auth.app_user)):
    x.user_id = me["user_id"]
    """She entered her NORMAL PIN: false alarm / she is safe. Her phone sends the SMS itself."""
    with db() as c:
        rows = c.execute("SELECT id FROM incidents WHERE user_id=? AND type!='lost_contact' "
                         "AND status!='resolved'", (x.user_id,)).fetchall()
        for r in rows:
            c.execute("UPDATE incidents SET status='resolved' WHERE id=?", (r["id"],))
            add_event(c, r["id"], "Cancelled by her with the normal PIN: she is safe.")
    return {"ok": True, "closed": len(rows)}


# ---------- time-aware street zones + city planning ----------

DATA_DIR = BASE.parent / "data"
BANDS = ("day", "evening", "night")


def current_band(hour=None):
    h = time.localtime().tm_hour if hour is None else hour
    return "day" if 6 <= h < 18 else "evening" if 18 <= h < 21 else "night"


def load_zones():
    """Every data/streets_*.json made by tools/build_zones.py (real OpenStreetMap estimates)."""
    streets, areas = [], []
    for f in sorted(DATA_DIR.glob("streets_*.json")):
        d = json.loads(f.read_text())
        areas.append({k: d.get(k) for k in ("area", "centre", "generated", "source", "bands")})
        streets += d.get("streets", [])
    return areas, streets


def load_projects():
    out = []
    for f in sorted(DATA_DIR.glob("projects_*.json")):
        area = f.stem.replace("projects_", "")
        for p in json.loads(f.read_text()):
            out.append(p | {"area": area, "project_id": f"{area.upper()}-{p['project_id']}"})
    return out


def score_of(lighting, crowd, visibility, help_km):
    help_score = max(0.0, min(10.0, 10 - 2.5 * help_km))
    return round(10 * (0.35 * lighting + 0.30 * crowd + 0.20 * visibility + 0.15 * help_score))


def nearest_street(lat, lon, streets, max_m=60):
    """Nearest mapped street to a point (metres), or None."""
    import math
    best, best_d = None, max_m
    kx = 111320 * math.cos(math.radians(lat))
    for st in streets:
        c = st["coords"]
        for i in range(len(c) - 1):
            ax, ay = (c[i][1] - lon) * kx, (c[i][0] - lat) * 110540
            bx, by = (c[i + 1][1] - lon) * kx, (c[i + 1][0] - lat) * 110540
            dx, dy = bx - ax, by - ay
            l2 = dx * dx + dy * dy
            t = 0 if l2 == 0 else max(0, min(1, -(ax * dx + ay * dy) / l2))
            d = math.hypot(ax + t * dx, ay + t * dy)
            if d < best_d:
                best, best_d = st, d
    return best


@app.get("/api/zones")
def zones():
    areas, streets = load_zones()
    with db() as c:
        reps = {r["street_id"]: r["n"] for r in c.execute(
            "SELECT street_id, COUNT(*) n FROM reports WHERE status NOT IN ('confirmed') GROUP BY street_id")}
        rates = {}
        for r in c.execute("SELECT street_id, band, COUNT(*) n, AVG(rating) a FROM ratings GROUP BY street_id, band"):
            rates.setdefault(r["street_id"], {})[r["band"]] = {"count": r["n"], "avg": round(r["a"], 2)}
    for st in streets:
        st["reports"] = reps.get(st["id"], 0)
        st["ratings"] = rates.get(st["id"], {})
    return {"current_band": current_band(), "areas": areas, "streets": streets}


# ---------- fastest vs SAFER walking route ----------
# The street network comes from the same OpenStreetMap data: streets that meet share a point.
# Safer route = distance where High-Risk streets "cost" 5x and Caution 1.8x for the current time band.

ROUTE_PENALTY = {"secure": 1.0, "caution": 1.8, "high_risk": 5.0, "unverified": 2.0}
WALK_M_PER_MIN = 75  # ~4.5 km/h
_graph = {"key": None, "adj": None, "streets": None}


def _dist_m(a, b):
    import math
    x = math.radians(b[1] - a[1]) * math.cos(math.radians((a[0] + b[0]) / 2))
    y = math.radians(b[0] - a[0])
    return 6371000 * math.hypot(x, y)


def street_graph():
    files = sorted(DATA_DIR.glob("streets_*.json"))
    key = tuple((f.name, f.stat().st_mtime) for f in files)
    if _graph["key"] != key:
        _, streets = load_zones()
        adj = {}
        for idx, st in enumerate(streets):
            pts = [(round(p[0], 6), round(p[1], 6)) for p in st["coords"]]
            for a, b in zip(pts, pts[1:]):
                d = _dist_m(a, b)
                adj.setdefault(a, []).append((b, d, idx))
                adj.setdefault(b, []).append((a, d, idx))
        _bridge_gaps(adj)
        _graph.update(key=key, adj=adj, streets=streets)
    return _graph["adj"], _graph["streets"]


BRIDGE_M = 40  # join street ends closer than this (small gaps in OpenStreetMap data)


def _bridge_gaps(adj):
    """Streets that should meet but do not share a point in the data are joined if their
    points are within 40 m and they belong to different connected pieces of the network."""
    # connected pieces (union-find)
    parent = {n: n for n in adj}

    def find(n):
        while parent[n] != n:
            parent[n] = parent[parent[n]]
            n = parent[n]
        return n
    for a in adj:
        for b, _, _ in adj[a]:
            ra, rb = find(a), find(b)
            if ra != rb:
                parent[ra] = rb
    cell = 0.0004  # about 44 m
    grid = {}
    for n in adj:
        grid.setdefault((int(n[0] / cell), int(n[1] / cell)), []).append(n)
    added = 0
    for n in list(adj):
        cx, cy = int(n[0] / cell), int(n[1] / cell)
        for dx in (-1, 0, 1):
            for dy in (-1, 0, 1):
                for m in grid.get((cx + dx, cy + dy), []):
                    if m <= n:
                        continue
                    rn, rm = find(n), find(m)
                    if rn == rm:
                        continue
                    d = _dist_m(n, m)
                    if d <= BRIDGE_M:
                        idx = adj[n][0][2]   # treat the short link like the street it starts from
                        adj[n].append((m, d, idx))
                        adj[m].append((n, d, idx))
                        parent[rn] = rm
                        added += 1
    if added:
        print(f"Route network: joined {added} small gaps between streets")


def _reachable(adj, start):
    seen, stack = {start}, [start]
    while stack:
        n = stack.pop()
        for m, _, _ in adj[n]:
            if m not in seen:
                seen.add(m)
                stack.append(m)
    return seen


def _nearest_node(adj, pt, max_m=400):
    best, best_d = None, max_m
    for n in adj:
        d = _dist_m(pt, n)
        if d < best_d:
            best, best_d = n, d
    return best


def _shortest(adj, streets, start, goal, band, safer):
    import heapq
    dist, prev = {start: 0.0}, {}
    heap = [(0.0, start)]
    while heap:
        d, n = heapq.heappop(heap)
        if n == goal:
            break
        if d > dist.get(n, float("inf")):
            continue
        for m, length, idx in adj[n]:
            w = length * (ROUTE_PENALTY.get(streets[idx]["bands"][band]["zone"], 2.0) if safer else 1.0)
            nd = d + w
            if nd < dist.get(m, float("inf")):
                dist[m], prev[m] = nd, (n, length, idx)
                heapq.heappush(heap, (nd, m))
    if goal not in dist:
        return None
    path, edges, n = [goal], [], goal
    while n != start:
        p, length, idx = prev[n]
        edges.append((length, idx))
        path.append(p)
        n = p
    path.reverse()
    total = sum(l for l, _ in edges) or 1
    share = {"secure": 0.0, "caution": 0.0, "high_risk": 0.0}
    score = 0.0
    names = []
    for length, idx in reversed(edges):
        b = streets[idx]["bands"][band]
        share[b["zone"]] = share.get(b["zone"], 0) + length
        score += b["score"] * length
        nm = streets[idx]["name"]
        if not names or names[-1] != nm:
            names.append(nm)
    return {"coords": [[p[0], p[1]] for p in path], "length_m": round(total),
            "minutes": round(total / WALK_M_PER_MIN), "avg_score": round(score / total),
            "percent": {z: round(100 * v / total) for z, v in share.items()},
            "streets": [n for n in names if not n.startswith("Unnamed")][:8]}


@app.get("/api/route")
def route(from_lat: float, from_lon: float, to_lat: float, to_lon: float, band: str = ""):
    band = band if band in BANDS else current_band()
    adj, streets = street_graph()
    if not adj:
        raise HTTPException(404, "No street data loaded")
    a = _nearest_node(adj, (from_lat, from_lon))
    b = _nearest_node(adj, (to_lat, to_lon))
    if not a or not b:
        raise HTTPException(404, "Start or destination is outside the mapped streets")
    gap_m = 0
    if b not in _reachable(adj, a):
        # destination is on a separate piece of the map: go to the closest point we CAN reach
        reach = _reachable(adj, a)
        b2 = min(reach, key=lambda n: _dist_m(n, (to_lat, to_lon)))
        gap_m = round(_dist_m(b2, (to_lat, to_lon)))
        if gap_m > 600:
            raise HTTPException(404, "No connected route: the destination is too far from the mapped streets")
        b = b2
    fastest = _shortest(adj, streets, a, b, band, safer=False)
    safer = _shortest(adj, streets, a, b, band, safer=True)
    if not fastest or not safer:
        raise HTTPException(404, "No connected route between these points in the mapped streets")
    for r in (fastest, safer):
        r["coords"].append([to_lat, to_lon]) if gap_m else None
        r["minutes"] += round(gap_m / WALK_M_PER_MIN)
        r["length_m"] += gap_m
    return {"band": band, "fastest": fastest, "safer": safer,
            "same": fastest["coords"] == safer["coords"], "gap_m": gap_m,
            "note": (f"The last {gap_m} m are not on mapped streets. " if gap_m else "") +
                    "Walking routes on OpenStreetMap streets. Safety scores are estimates, not guarantees."}


# ---------- street reports → tickets (T28-T32) and 1-tap ratings ----------

REPORT_STATUSES = ["submitted", "flagged", "reviewed", "in_repair", "fixed", "confirmed", "reopened"]


class Report(BaseModel):
    lat: float
    lon: float
    category: str
    note: str = ""
    photo: str = ""  # optional JPEG, base64 (resized on the phone)


PHOTO_DIR = BASE / "photos"


@app.post("/api/reports")
def new_report(r: Report, me: dict = Depends(auth.app_user)):
    """No name or phone number is stored: reports are anonymous."""
    _, streets = load_zones()
    st = nearest_street(r.lat, r.lon, streets)
    now = time.time()
    band = current_band()
    with db() as c:
        cur = c.execute(
            "INSERT INTO reports (street_id, street_name, category, note, lat, lon, band, status, created, updated) "
            "VALUES (?,?,?,?,?,?,?,?,?,?)",
            (st["id"] if st else "", st["name"] if st else "Unmapped place", r.category, r.note[:300],
             r.lat, r.lon, band, "submitted", now, now))
        rid = cur.lastrowid
        c.execute("INSERT INTO report_events (report_id, ts, text) VALUES (?,?,?)",
                  (rid, now, f"Submitted ({band}): {r.category}"))
        if r.photo:
            import base64
            try:
                data = base64.b64decode(r.photo, validate=True)
                if len(data) <= 3_000_000 and data[:3] == b"\xff\xd8\xff":   # small JPEG only
                    PHOTO_DIR.mkdir(exist_ok=True)
                    (PHOTO_DIR / f"{rid}.jpg").write_bytes(data)
                    c.execute("INSERT INTO report_events (report_id, ts, text) VALUES (?,?,?)",
                              (rid, now, "Photo attached"))
            except Exception:
                pass
        # T29: 3 or more open reports on the same street → flag for review
        if st:
            n = c.execute("SELECT COUNT(*) FROM reports WHERE street_id=? AND status IN "
                          "('submitted','flagged','reopened')", (st["id"],)).fetchone()[0]
            if n >= 3:
                for row in c.execute("SELECT id FROM reports WHERE street_id=? AND status='submitted'",
                                     (st["id"],)).fetchall():
                    c.execute("UPDATE reports SET status='flagged', updated=? WHERE id=?", (now, row["id"]))
                    c.execute("INSERT INTO report_events (report_id, ts, text) VALUES (?,?,?)",
                              (row["id"], now, f"Flagged for review: {n} reports on this street"))
    return {"ok": True, "ticket": f"TKT-{rid:04d}", "street": st["name"] if st else None}


@app.get("/api/reports")
def list_reports(_staff: dict = Depends(auth.require("city"))):
    with db() as c:
        rows = c.execute("SELECT * FROM reports ORDER BY (status='confirmed'), updated DESC LIMIT 100").fetchall()
        out = []
        for r in rows:
            ev = c.execute("SELECT ts, text FROM report_events WHERE report_id=? ORDER BY ts", (r["id"],)).fetchall()
            out.append(dict(r) | {"ticket": f"TKT-{r['id']:04d}", "events": [dict(e) for e in ev]})
    return out


@app.get("/api/reports/{rid}/photo")
def report_photo(rid: int, _staff: dict = Depends(auth.require("city"))):
    from fastapi.responses import FileResponse
    f = PHOTO_DIR / f"{rid}.jpg"
    if not f.exists():
        raise HTTPException(404, "no photo")
    return FileResponse(f, media_type="image/jpeg")


class StatusChange(BaseModel):
    status: str


@app.post("/api/reports/{rid}/status")
def report_status(rid: int, x: StatusChange, _staff: dict = Depends(auth.require("city"))):
    if x.status not in REPORT_STATUSES:
        raise HTTPException(400, "unknown status")
    now = time.time()
    labels = {"reviewed": "Reviewed by city officer", "in_repair": "Repair started",
              "fixed": "Marked fixed, waiting for residents to confirm",
              "confirmed": "Residents confirmed the fix", "reopened": "Reopened: residents say it is not fixed"}
    with db() as c:
        if not c.execute("SELECT 1 FROM reports WHERE id=?", (rid,)).fetchone():
            raise HTTPException(404, "report not found")
        c.execute("UPDATE reports SET status=?, updated=? WHERE id=?", (x.status, now, rid))
        c.execute("INSERT INTO report_events (report_id, ts, text) VALUES (?,?,?)",
                  (rid, now, labels.get(x.status, x.status)))
    return {"ok": True}


class Rating(BaseModel):
    lat: float
    lon: float
    rating: int  # 1 = felt unsafe, 2 = okay, 3 = felt safe


@app.post("/api/ratings")
def new_rating(r: Rating, me: dict = Depends(auth.app_user)):
    _, streets = load_zones()
    st = nearest_street(r.lat, r.lon, streets)
    with db() as c:
        c.execute("INSERT INTO ratings (street_id, rating, band, lat, lon, ts) VALUES (?,?,?,?,?,?)",
                  (st["id"] if st else "", max(1, min(3, r.rating)), current_band(), r.lat, r.lon, time.time()))
    return {"ok": True, "street": st["name"] if st else None}


@app.get("/api/zones/compact")
def zones_compact():
    """Small version for the phone:
    [id, day zone, evening zone, night zone, [[lat,lon],...], day score, evening score, night score, name]"""
    _, streets = load_zones()
    return [[s["id"], s["bands"]["day"]["zone"], s["bands"]["evening"]["zone"],
             s["bands"]["night"]["zone"], s["coords"],
             s["bands"]["day"]["score"], s["bands"]["evening"]["score"], s["bands"]["night"]["score"],
             s["name"]] for s in streets]


@app.get("/api/projects")
def projects(_staff: dict = Depends(auth.require("city"))):
    """Repair options with their effect on the street's night score."""
    _, streets = load_zones()
    by_id = {s["id"]: s for s in streets}
    out = []
    for p in load_projects():
        s = by_id.get(p["street_id"])
        if not s:
            continue
        b = s["bands"][p.get("band", "night")]
        before = b["score"]
        f = dict(lighting=b["lighting"], crowd=b["crowd"], visibility=b["visibility"], help_km=b["help_km"])
        f[p["improves"]] = p["to_value"]
        after = score_of(**f)
        out.append(p | {"street_name": s["name"], "score_before": before, "score_after": after,
                        "gain": after - before, "coords": s["coords"]})
    return out


# ---------- logins ----------

class StaffLogin(BaseModel):
    username: str
    password: str


@app.post("/api/staff/login")
def staff_login(x: StaffLogin, request: Request, response: Response):
    token, role, user = auth.staff_login(x.username, x.password, request.client.host if request.client else "")
    response.set_cookie(auth.SESSION_COOKIE, token, httponly=True, samesite="strict",
                        max_age=auth.SESSION_HOURS * 3600)
    return {"ok": True, "role": role, "username": user}


@app.post("/api/staff/logout")
def staff_logout(request: Request, response: Response):
    auth.staff_logout(request.cookies.get(auth.SESSION_COOKIE, ""))
    response.delete_cookie(auth.SESSION_COOKIE)
    return {"ok": True}


class PasswordChange(BaseModel):
    old_password: str
    new_password: str


@app.post("/api/staff/password")
def staff_password(x: PasswordChange, request: Request):
    """Change your own password (Settings page)."""
    s = auth.current_staff(request)
    if not s:
        raise HTTPException(401, "Please log in")
    if len(x.new_password) < 8:
        raise HTTPException(400, "New password must be at least 8 characters")
    try:
        auth.staff_login(s["username"], x.old_password, request.client.host if request.client else "")
    except HTTPException:
        raise HTTPException(400, "Current password is wrong")
    auth.set_password(s["username"], s["role"], x.new_password)
    return {"ok": True}


@app.get("/api/heat")
def heat(request: Request):
    """Heatmap points: police see alert/incident locations, city sees reports + low-score streets."""
    s = auth.current_staff(request)
    if not s:
        raise HTTPException(401, "Please log in")
    pts = []
    with db() as c:
        if s["role"] == "police":
            for r in c.execute("SELECT lat, lon, stage, type FROM incidents"):
                pts.append([r["lat"], r["lon"], 1.0 if r["stage"] >= 2 else 0.6])
        else:
            for r in c.execute("SELECT lat, lon FROM reports WHERE status!='confirmed'"):
                pts.append([r["lat"], r["lon"], 0.8])
    _, streets = load_zones()
    band = current_band()
    for st in streets:
        sc = st["bands"][band]["score"]
        if sc < 40:
            m = st["coords"][len(st["coords"]) // 2]
            pts.append([m[0], m[1], round((40 - sc) / 40 * 0.7, 2)])
    return {"band": band, "points": pts}


@app.get("/api/staff/me")
def staff_me(request: Request):
    s = auth.current_staff(request)
    if not s:
        raise HTTPException(401, "Please log in")
    return {"username": s["username"], "role": s["role"]}


class OtpRequest(BaseModel):
    phone: str


class OtpVerify(BaseModel):
    phone: str
    code: str
    name: str = ""


@app.post("/api/app/request_otp")
def app_request_otp(x: OtpRequest):
    phone, result = auth.request_otp(x.phone)
    return {"ok": True, "phone": phone, "sent": not result.startswith(("FAILED", "test mode")),
            "note": "Code sent by SMS" if not result.startswith(("FAILED", "test mode"))
            else "SMS gateway not reachable: the code is shown in the server terminal (demo)"}


@app.post("/api/app/verify_otp")
def app_verify_otp(x: OtpVerify):
    token, user_id, phone = auth.verify_otp(x.phone, x.code, x.name)
    return {"ok": True, "token": token, "user_id": user_id, "phone": phone}


@app.get("/api/app/tickets")
def app_tickets(ids: str, me: dict = Depends(auth.app_user)):
    """Status of the tickets this phone reported (ids it got back when reporting)."""
    wanted = [int(i) for i in ids.split(",") if i.strip().isdigit()][:50]
    if not wanted:
        return []
    with db() as c:
        q = ",".join("?" * len(wanted))
        rows = c.execute(f"SELECT * FROM reports WHERE id IN ({q})", wanted).fetchall()
        out = []
        for r in rows:
            ev = c.execute("SELECT ts, text FROM report_events WHERE report_id=? ORDER BY ts", (r["id"],)).fetchall()
            out.append(dict(r) | {"ticket": f"TKT-{r['id']:04d}", "events": [dict(e) for e in ev]})
    return out


# ---------- websites ----------

app.mount("/police", StaticFiles(directory=BASE / "static" / "police", html=True), name="police")
app.mount("/city", StaticFiles(directory=BASE / "static" / "city", html=True), name="city")
app.mount("/lib", StaticFiles(directory=BASE / "static" / "lib"), name="lib")
app.mount("/login", StaticFiles(directory=BASE / "static" / "login", html=True), name="login")


@app.get("/")
def home():
    return RedirectResponse("/police/")
