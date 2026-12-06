#!/usr/bin/env bash
# CW-E6: Geo list integrity gate (G1 type counts + G2 authority snapshot set-eq + G4 suffix length descending)
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$REPO_ROOT"

python -I - <<'PY'
import json, re, sys
from collections import Counter
from pathlib import Path

cities_path = Path("travel-common/src/main/resources/geo/cities-cn.json")
auth_path = Path("travel-common/src/main/resources/geo/authority/cities-prefecture.txt")
geo_props_path = Path("travel-common/src/main/java/com/travel/common/geo/GeoProperties.java")

errors = []

# G1: type counts = 4/2/293/30/7/3
data = json.loads(cities_path.read_text(encoding="utf-8"))
counts = Counter(c.get("type") for c in data.get("cities", []))
expected_g1 = {
    "直辖市": 4,
    "特别行政区": 2,
    "地级市": 293,
    "自治州": 30,
    "地区": 7,
    "盟": 3,
}
for k, exp in expected_g1.items():
    got = counts.get(k, 0)
    if got != exp:
        errors.append(f"G1 mismatch {k}: expected={exp} got={got}")

# G2: prefecture full names == authority snapshot
auth_names = set()
for raw in auth_path.read_text(encoding="utf-8").splitlines():
    line = raw.strip()
    if not line or line.startswith("#"):
        continue
    auth_names.add(line.split("\t")[0].strip())

pref_types = {"地级市", "地区", "自治州", "盟"}
cat_pref = {c["name"] for c in data.get("cities", []) if c.get("type") in pref_types}
only_auth = sorted(auth_names - cat_pref)
only_cat = sorted(cat_pref - auth_names)
if only_auth or only_cat:
    errors.append(f"G2 diff: missing={len(only_auth)} {only_auth[:5]}, extra={len(only_cat)} {only_cat[:5]}")

# G4: GeoProperties default citySuffixes length descending
src = geo_props_path.read_text(encoding="utf-8")
m = re.search(r"citySuffixes\s*=\s*List\.of\((.*?)\);", src, re.S)
if not m:
    errors.append("G4: citySuffixes default List.of(...) not found in GeoProperties.java")
else:
    suffixes = re.findall(r'"([^"]+)"', m.group(1))
    if not suffixes:
        errors.append("G4: empty citySuffixes")
    else:
        for i in range(len(suffixes) - 1):
            if len(suffixes[i]) < len(suffixes[i + 1]):
                errors.append(f"G4: suffix order not descending at index {i}: {suffixes[i]} < {suffixes[i+1]}")
                break

# G5 (CX-F7): city match blocklist classpath resource — non-empty, no duplicate/blank entry lines,
# every entry is a catalog shortName (single source shared by knowledge/chat/writeback faces)
blocklist_path = Path("travel-common/src/main/resources/geo/city-match-blocklist.txt")
blocklist = []
try:
    for raw in blocklist_path.read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if line and not line.startswith("#"):
            blocklist.append(line)
except FileNotFoundError:
    errors.append("G5: city-match-blocklist.txt missing")
if not blocklist:
    errors.append("G5: empty city-match-blocklist.txt")
bl_dups = sorted({e for e in blocklist if blocklist.count(e) > 1})
if bl_dups:
    errors.append(f"G5: duplicate blocklist entries: {len(bl_dups)} {bl_dups[:5]}")
short_names = {c.get("shortName") for c in data.get("cities", [])}
bl_unknown = [e for e in blocklist if e not in short_names]
if bl_unknown:
    errors.append(f"G5: blocklist entries not in catalog shortName: {len(bl_unknown)} {bl_unknown[:5]}")

if errors:
    for e in errors:
        print("FAIL:", e, file=sys.stderr)
    sys.exit(1)

print(f"GEO_LIST_CHECK = PASS (G1=OK G2=333/333 G4={len(suffixes)} suffixes G5={len(blocklist)} blocklist)")
PY
