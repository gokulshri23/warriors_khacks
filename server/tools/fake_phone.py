"""Pretends to be her phone, so the server and police site can be tested
before the Android app is ready.

Run (from the server folder, with the server already running):
    python tools/fake_phone.py               # walks and sends heartbeats
    python tools/fake_phone.py --stop-after 5  # goes silent after 5 heartbeats (tests Lost contact)
"""

import argparse
import json
import time
import urllib.request

SERVER = "http://127.0.0.1:8000"

# A short walk in Trichy (sample points), with the zone at each point.
ROUTE = [
    (10.8050, 78.6856, "secure"),
    (10.8058, 78.6866, "secure"),
    (10.8066, 78.6877, "caution"),
    (10.8073, 78.6889, "caution"),
    (10.8080, 78.6901, "high_risk"),
    (10.8086, 78.6913, "high_risk"),
    (10.8092, 78.6925, "high_risk"),
]


def send(point, battery, contacts):
    lat, lon, zone = point
    data = {"user_id": "demo-priya", "name": "Priya (test)", "lat": lat, "lon": lon,
            "battery": battery, "zone": zone, "contacts": contacts}
    req = urllib.request.Request(SERVER + "/api/heartbeat", data=json.dumps(data).encode(),
                                 headers={"Content-Type": "application/json"}, method="POST")
    urllib.request.urlopen(req, timeout=5).read()
    print(f"heartbeat sent: {zone:10} {lat:.4f},{lon:.4f} battery {battery}%")


if __name__ == "__main__":
    p = argparse.ArgumentParser()
    p.add_argument("--every", type=float, default=5, help="seconds between heartbeats")
    p.add_argument("--stop-after", type=int, default=0, help="go silent after N heartbeats")
    p.add_argument("--contacts", default="", help="test numbers, comma-separated, e.g. +9198xxxxxxxx")
    a = p.parse_args()

    battery, n = 80, 0
    while True:
        for point in ROUTE:
            send(point, battery, a.contacts)
            n += 1
            battery = max(1, battery - 1)
            if a.stop_after and n >= a.stop_after:
                print("Phone goes silent now. Watch the police site for 'Lost contact'.")
                raise SystemExit
            time.sleep(a.every)
