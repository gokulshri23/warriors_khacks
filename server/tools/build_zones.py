"""Builds TrackHER's time-aware street safety map from REAL OpenStreetMap data.

Run on the laptop (needs internet), from the server folder:
    .venv\\Scripts\\python tools\\build_zones.py ceg        # streets around CEG / Anna University, Chennai
    .venv\\Scripts\\python tools\\build_zones.py trichy     # streets around Saranathan College, Trichy
    .venv\\Scripts\\python tools\\build_zones.py custom 13.0108 80.2354   # any centre point

Output: ../data/streets_<area>.json and ../data/projects_<area>.json (the server loads every file).

What it reads from OpenStreetMap, per street:
  - road type, lit=yes/no tag, street lamps nearby       → lighting
  - shops / restaurants / bus stops and their opening hours → crowd (Day / Evening / Night)
  - road type (open main road vs narrow lane)            → visibility
  - nearest police station / hospital / clinic           → distance to help
Every score is labelled "Estimated from OpenStreetMap - not audited, low confidence".
"""

import json
import math
import re
import sys
import time
import urllib.parse
import urllib.request
from pathlib import Path

OVERPASS = "https://overpass-api.de/api/interpreter"
DATA_DIR = Path(__file__).resolve().parent.parent.parent / "data"
HALF_SIZE = 0.012  # degrees around the centre (~1.3 km each way)

AREAS = {
    # Anna University / CEG Guindy campus, Chennai (venue)
    "ceg": (13.0108, 80.2354),
}

ROAD_TYPES = "trunk|primary|secondary|tertiary|unclassified|residential|living_street|service|pedestrian|footway"

BASE_CROWD = {"trunk": 8, "primary": 8, "secondary": 7, "tertiary": 6, "unclassified": 4,
              "residential": 4, "living_street": 3, "service": 3, "pedestrian": 4, "footway": 3}
BASE_LIGHT = {"trunk": 6, "primary": 6, "secondary": 5, "tertiary": 4, "unclassified": 3,
              "residential": 3, "living_street": 3, "service": 2, "pedestrian": 3, "footway": 2}
VISIBILITY = {"trunk": 8, "primary": 8, "secondary": 7, "tertiary": 6, "unclassified": 5,
              "residential": 5, "living_street": 5, "service": 4, "pedestrian": 6, "footway": 3}
HELP_AMENITIES = {"police", "hospital", "clinic"}
NIGHT_BY_DEFAULT = {"police", "hospital", "clinic", "fuel", "atm", "pharmacy", "bus_station"}

BANDS = ("day", "evening", "night")


# ---------- download ----------

def overpass(query: str) -> dict:
    body = urllib.parse.urlencode({"data": query}).encode()
    req = urllib.request.Request(OVERPASS, data=body, headers={"User-Agent": "TrackHER-hackathon/1.0"})
    for attempt in range(3):
        try:
            with urllib.request.urlopen(req, timeout=180) as r:
                return json.loads(r.read().decode())
        except Exception as e:
            print(f"  Overpass attempt {attempt + 1} failed: {e}")
            time.sleep(10)
    raise SystemExit("Could not reach OpenStreetMap (Overpass). Check internet and try again.")


def find_saranathan():
    q = '[out:json][timeout:60];nwr["name"~"Saranathan",i](10.55,78.45,11.0,78.95);out center 5;'
    for e in overpass(q).get("elements", []):
        c = e.get("center", e)
        if "lat" in c:
            print(f"  Found: {e.get('tags', {}).get('name')} at {c['lat']:.5f},{c['lon']:.5f}")
            return c["lat"], c["lon"]
    print("  Saranathan College not found in OpenStreetMap; using Trichy Central Bus Stand area.")
    return 10.7988, 78.6800


def download(lat, lon):
    s, w, n, e = lat - HALF_SIZE, lon - HALF_SIZE, lat + HALF_SIZE, lon + HALF_SIZE
    bbox = f"{s},{w},{n},{e}"
    q = f"""[out:json][timeout:150];
way["highway"~"^({ROAD_TYPES})$"]({bbox});
out geom tags;
node["highway"="street_lamp"]({bbox});
out;
(
  nwr["shop"]({bbox});
  nwr["amenity"~"^(restaurant|cafe|fast_food|fuel|pharmacy|bank|atm|hospital|clinic|police|bus_station|marketplace)$"]({bbox});
  node["highway"="bus_stop"]({bbox});
);
out center tags;"""
    return overpass(q)


# ---------- helpers ----------

def dist_m(a, b):
    """Fast distance in metres between (lat, lon) points (fine for short distances)."""
    x = math.radians(b[1] - a[1]) * math.cos(math.radians((a[0] + b[0]) / 2))
    y = math.radians(b[0] - a[0])
    return 6371000 * math.hypot(x, y)


def length_m(coords):
    return sum(dist_m(coords[i], coords[i + 1]) for i in range(len(coords) - 1))


def closing_hour(hours: str):
    """Very rough opening_hours reader: returns latest closing hour (24 = all night), or None."""
    if not hours:
        return None
    if "24/7" in hours:
        return 24
    latest = None
    for start, end in re.findall(r"(\d{1,2}):\d{2}\s*-\s*(\d{1,2}):\d{2}", hours):
        s, e = int(start), int(end)
        e = e + 24 if e <= s else e
        latest = e if latest is None else max(latest, e)
    return latest


def poi_kind(tags):
    if tags.get("highway") == "bus_stop":
        return "bus_stop"
    return tags.get("amenity") or ("shop" if "shop" in tags else "other")


def clamp(v, lo=0.0, hi=10.0):
    return max(lo, min(hi, v))


def score_and_zone(lighting, crowd, visibility, help_km):
    help_score = clamp(10 - 2.5 * help_km)
    score = round(10 * (0.35 * lighting + 0.30 * crowd + 0.20 * visibility + 0.15 * help_score))
    zone = "secure" if score >= 70 else "caution" if score >= 40 else "high_risk"
    return score, zone


# ---------- build ----------

def build(raw):
    roads, lamps, pois = [], [], []
    for el in raw.get("elements", []):
        tags = el.get("tags", {})
        if el["type"] == "way" and "geometry" in el and "highway" in tags:
            roads.append(el)
        elif el["type"] == "node" and tags.get("highway") == "street_lamp":
            lamps.append((el["lat"], el["lon"]))
        else:
            c = el.get("center", el)
            if "lat" in c:
                kind = poi_kind(tags)
                close = closing_hour(tags.get("opening_hours", ""))
                evening = close >= 20 if close is not None else True
                night = (close >= 23 if close is not None else kind in NIGHT_BY_DEFAULT)
                pois.append({"pt": (c["lat"], c["lon"]), "kind": kind,
                             "evening": evening, "night": night})

    helps = [p["pt"] for p in pois if p["kind"] in HELP_AMENITIES]
    streets = []
    for r in roads:
        tags = r["tags"]
        cls = tags["highway"]
        name = tags.get("name") or tags.get("name:en")
        if not name and cls in ("service", "footway"):
            continue  # skip thousands of unnamed driveways / paths
        coords = [(p["lat"], p["lon"]) for p in r["geometry"]]
        if len(coords) < 2:
            continue
        mid = coords[len(coords) // 2]
        near = lambda pt, m: any(dist_m(pt, c) <= m for c in coords[::max(1, len(coords) // 12)] + [coords[-1]])
        n_lamps = sum(1 for l in lamps if dist_m(l, mid) < 400 and near(l, 30))
        near_pois = [p for p in pois if dist_m(p["pt"], mid) < 500 and near(p["pt"], 60)]
        help_km = min((dist_m(mid, h) for h in helps), default=3000) / 1000

        lit = tags.get("lit", "unknown")
        if lit == "yes":
            night_light = 8 + min(2, n_lamps * 0.5)
        elif lit == "no":
            night_light = 1 + min(2, n_lamps * 0.5)
        else:
            night_light = BASE_LIGHT.get(cls, 3) + min(3, n_lamps * 0.5)
        night_light = clamp(night_light)
        base = BASE_CROWD.get(cls, 4)
        n_day = len(near_pois)
        n_eve = sum(p["evening"] for p in near_pois)
        n_night = sum(p["night"] for p in near_pois)
        vis = VISIBILITY.get(cls, 5)

        factors = {
            "day": (10.0, clamp(base + 0.5 * n_day)),
            "evening": (clamp(night_light + 0.3 * n_eve), clamp(0.8 * base + 0.5 * n_eve)),
            "night": (night_light, clamp(0.4 * base + 1.0 * n_night)),
        }
        bands = {}
        for band in BANDS:
            light, crowd = factors[band]
            score, zone = score_and_zone(light, crowd, vis, help_km)
            bands[band] = {"score": score, "zone": zone, "lighting": round(light, 1),
                           "crowd": round(crowd, 1), "visibility": vis, "help_km": round(help_km, 2)}
        streets.append({
            "id": f"w{r['id']}", "name": name or f"Unnamed {cls} road", "class": cls,
            "coords": [[round(a, 6), round(b, 6)] for a, b in coords],
            "length_m": round(length_m(coords)), "lit_tag": lit, "lamps": n_lamps,
            "places_nearby": n_day, "bands": bands,
            "source": "Estimated from OpenStreetMap (not audited)", "confidence": "low", "reports": 0,
        })
    return streets


def make_projects(streets, area):
    """Illustrative repair options for the budget planner (costs are sample estimates)."""
    named = [s for s in streets if not s["name"].startswith("Unnamed") and s["length_m"] >= 80]
    by_night = sorted(named, key=lambda s: s["bands"]["night"]["score"])
    projects, used = [], set()
    # (title, factor, how much it adds, Rs per metre of street; 0 = fixed Rs 25,000) - sample costs
    templates = [
        ("Repair / add streetlights", "lighting", 6.0, 120),
        ("Clear obstruction, trim trees, open sightlines", "visibility", 3.0, 60),
        ("Add streetlights", "lighting", 5.0, 110),
        ("Night-time kiosk / lit bus shelter", "crowd", 3.0, 0),
        ("Repair footpath and lighting", "lighting", 4.0, 100),
    ]
    for i, (title, factor, add, per_m) in enumerate(templates):
        street = next((s for s in by_night if s["id"] not in used), None)
        if not street:
            break
        used.add(street["id"])
        current = street["bands"]["night"][factor]
        cost = 25000 if per_m == 0 else int(round(max(15000, min(60000, street["length_m"] * per_m)), -3))
        projects.append({"project_id": chr(65 + i), "name": f"{title}: {street['name']}",
                         "street_id": street["id"], "cost_rupees": cost, "improves": factor,
                         "from_value": current, "to_value": round(min(10.0, current + add), 1),
                         "band": "night", "note": "Sample cost estimate for planning demo"})
    return projects


def main():
    if len(sys.argv) < 2:
        print(__doc__)
        return
    area = sys.argv[1].lower()
    if area == "trichy":
        print("Finding Saranathan College, Trichy in OpenStreetMap...")
        lat, lon = find_saranathan()
    elif area == "custom" and len(sys.argv) >= 4:
        lat, lon = float(sys.argv[2]), float(sys.argv[3])
    elif area in AREAS:
        lat, lon = AREAS[area]
    else:
        print(__doc__)
        return
    print(f"Downloading OpenStreetMap data around {lat:.4f},{lon:.4f} (may take 1-2 minutes)...")
    raw = download(lat, lon)
    streets = build(raw)
    projects = make_projects(streets, area)
    DATA_DIR.mkdir(exist_ok=True)
    meta = {"area": area, "centre": [lat, lon], "generated": time.strftime("%Y-%m-%d %H:%M"),
            "source": "OpenStreetMap contributors (ODbL)", "bands": {
                "day": "06:00-18:00", "evening": "18:00-21:00", "night": "21:00-06:00"}}
    (DATA_DIR / f"streets_{area}.json").write_text(json.dumps(meta | {"streets": streets}))
    (DATA_DIR / f"projects_{area}.json").write_text(json.dumps(projects, indent=1))
    zones = {b: {} for b in BANDS}
    for s in streets:
        for b in BANDS:
            z = s["bands"][b]["zone"]
            zones[b][z] = zones[b].get(z, 0) + 1
    print(f"Done: {len(streets)} streets, {len(projects)} repair options -> {DATA_DIR}")
    for b in BANDS:
        print(f"  {b:8}: {zones[b]}")


if __name__ == "__main__":
    main()
