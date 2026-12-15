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

# G4 (CY-E3 op5): city-suffixes single source moved to committed yml — parse planning yml,
# assert 12 suffixes length-descending (same assertion as before, new source).
planning_geo_path = Path("travel-planning/src/main/resources/application.yml")
src = planning_geo_path.read_text(encoding="utf-8")
m = re.search(r"city-suffixes:\s*\[([^\]]+)\]", src)
if not m:
    errors.append("G4: city-suffixes not found in planning application.yml")
else:
    suffixes = [x.strip() for x in m.group(1).split(",") if x.strip()]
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

# G10 (CY-E2): county region dataset — count >= 2500, parentName in city short names,
# unique short names disjoint from city ∪ county-level-city short names, no duplicate
# unique short names, exactly 28 duplicated full names.
counties_path = Path("travel-common/src/main/resources/geo/counties-cn.json")
counties = json.loads(counties_path.read_text(encoding="utf-8")).get("counties", [])
g10_count = len(counties)
if g10_count < 2500:
    errors.append(f"G10 counties count {g10_count} < 2500")
city_short_names = {c.get("shortName") or c.get("name") for c in data.get("cities", [])}
county_city_names = set()
county_cities_path = Path("travel-common/src/main/resources/geo/cities-cn-county.json")
county_cities = json.loads(county_cities_path.read_text(encoding="utf-8")).get("countyLevelCities", [])
county_city_names = {c.get("name") for c in county_cities}
full_name_counter = Counter(c.get("name") for c in counties)
dup_full = [n for n, k in full_name_counter.items() if k > 1]
if len(dup_full) != 28:
    errors.append(f"G10 duplicated full names {len(dup_full)} != 28 (update this gate when dataset changes)")
uniq_short = [c.get("shortName") for c in counties if c.get("unique") and c.get("shortName")]
overlap = set(uniq_short) & (city_short_names | county_city_names)
if overlap:
    errors.append(f"G10 unique short names overlap city/county-city names: {sorted(overlap)[:5]}")
short_counter = Counter(uniq_short)
dup_short = [n for n, k in short_counter.items() if k > 1]
if dup_short:
    errors.append(f"G10 duplicate unique short names: {sorted(dup_short)[:5]}")
bad_parent = sorted({c.get("parentName") for c in counties
                     if c.get("parentName") not in city_short_names})
if bad_parent:
    errors.append(f"G10 parentName not in city short names: {bad_parent[:5]}")

# G11 (CY-E3): city-aliases dual-carrier parity — chat yml set == knowledge yml set (79 = 79).
# Both are inline-flow lists spanning continuation lines: capture everything between the
# `city-aliases: [` opener and its closing `]` (multi-line), split on commas.
def _parse_alias_entries(path):
    text = Path(path).read_text(encoding="utf-8")
    m = re.search(r"city-aliases:\s*\[(.*?)\]", text, re.S)
    if not m:
        return set()
    entries = set()
    for token in m.group(1).split(","):
        token = token.strip().strip('"').strip("'")
        if token:
            entries.add(token)
    return entries

chat_aliases = _parse_alias_entries("travel-chat-domain/src/main/resources/application-chat.yml")
knowledge_aliases = _parse_alias_entries("travel-knowledge/src/main/resources/application.yml")
if len(chat_aliases) != 79:
    errors.append(f"G11 chat city-aliases count {len(chat_aliases)} != 79")
if chat_aliases != knowledge_aliases:
    only_chat = sorted(chat_aliases - knowledge_aliases)[:5]
    only_know = sorted(knowledge_aliases - chat_aliases)[:5]
    errors.append(f"G11 city-alias parity broken: chat-only={only_chat} knowledge-only={only_know} counts={len(chat_aliases)}/{len(knowledge_aliases)}")

if errors:
    for e in errors:
        print("FAIL:", e, file=sys.stderr)
    sys.exit(1)

print(f"GEO_LIST_CHECK = PASS (G1=OK G2=333/333 G4={len(suffixes)} suffixes G5={len(blocklist)} blocklist G10={g10_count} counties G11={len(chat_aliases)} aliases)")
PY
