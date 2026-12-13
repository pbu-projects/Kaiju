#!/usr/bin/env python3
"""Gently paginate active projects from beta.justserve.org/graphql and upsert
US organizations, locations, projects, project_locations, and shifts into volunteer_db.
"""

import argparse
import gzip
import html
import json
import os
import re
import shutil
import subprocess
import sys
import time
import uuid
import urllib.request
from datetime import datetime, timezone

DEFAULT_FILE = "/data/justserve-projects.sql.gz"
GRAPHQL_URL = "https://beta.justserve.org/graphql"
US_MIN_LAT, US_MAX_LAT = 17.0, 72.0
US_MIN_LON, US_MAX_LON = -180.0, -64.0
SOLO_ORG_NAMESPACE = uuid.UUID("6f1c2d3e-0000-4000-8000-00000000f4ce")
FAKE_FIRST_NAMES = ["Patty", "Sam", "Alex", "Jordan", "Casey", "Riley", "Morgan", "Taylor"]
PAGE_SIZE = 100
SLEEP_BETWEEN_PAGES_SEC = 0.4

DB_HOST = os.environ.get("PGHOST", "")
DB_CONTAINER = os.environ.get("DB_CONTAINER", "volunteer_db")
DB_USERNAME = os.environ.get("DB_USERNAME", "jimmy")
DB_NAME = os.environ.get("DB_NAME", "volunteer_monster")

QUERY = """
query($page: Int!, $pageSize: Int!) {
  projectsCount(input: { activeOnly: true, excludeUnlisted: true })
  projects(input: { activeOnly: true, excludeUnlisted: true }, pageNumber: $page, pageSize: $pageSize, sort: ID) {
    id
    title
    shortDescription
    longDescription
    statusId
    locationType
    volunteerRemotely
    volunteerFromAnywhere
    countryCode
    organizations {
      id
      name
      website
      url
      isVerified
      statusId
      unlisted
    }
    projectEventLocation {
      id
      locationName
      displayAddress
      displayCity
      displayCounty
      displayState
      displayPostalCode
      displayCountryCode
      latitude
      longitude
      timezone
    }
    projectEvents {
      id
      start
      end
      startDateTimeOffset
      endDateTimeOffset
      totalVolunteersNeeded
      shiftTitle
      timezone
      statusId
      projectEventLocation {
        id
        locationName
        displayAddress
        displayCity
        displayCounty
        displayState
        displayPostalCode
        displayCountryCode
        latitude
        longitude
        timezone
      }
    }
  }
}
"""


def to_float(value) -> float | None:
    try:
        return float(value)
    except (TypeError, ValueError):
        return None


def in_united_states(lat: float | None, lon: float | None) -> bool:
    return lat is not None and lon is not None and US_MIN_LAT <= lat <= US_MAX_LAT and US_MIN_LON <= lon <= US_MAX_LON


def solo_org(project_id) -> tuple[str, str]:
    org_id = uuid.uuid5(SOLO_ORG_NAMESPACE, str(project_id))
    first_name = FAKE_FIRST_NAMES[org_id.int % len(FAKE_FIRST_NAMES)]
    return str(org_id), f"{first_name} McFakeName"


def fetch_page(page: int, retries: int = 4) -> dict:
    payload = json.dumps({"query": QUERY, "variables": {"page": page, "pageSize": PAGE_SIZE}}).encode("utf-8")
    for attempt in range(retries):
        req = urllib.request.Request(
            GRAPHQL_URL,
            data=payload,
            headers={
                "Content-Type": "application/json",
                "Accept": "application/json",
                "User-Agent": "Kaiju-POC-Client/1.0",
            },
        )
        try:
            with urllib.request.urlopen(req, timeout=30) as resp:
                return json.loads(resp.read().decode("utf-8"))
        except Exception as exc:
            if attempt == retries - 1:
                raise
            wait = 2 ** (attempt + 1)
            print(f"  Page {page} retry {attempt + 1} after {exc}; sleeping {wait}s", file=sys.stderr)
            time.sleep(wait)
    raise RuntimeError("Unreachable")


def clean_html(raw: str) -> str:
    text = re.sub(r"(?i)</(?:p|div|li|h[1-6])>|<br\s*/?>", "\n", raw)
    text = re.sub(r"<[^>]+>", "", text)
    text = html.unescape(text).replace("\xa0", " ")
    lines = [re.sub(r"[ \t]+", " ", line).strip() for line in text.splitlines()]
    return re.sub(r"\n{3,}", "\n\n", "\n".join(lines)).strip()


def sql_str(val: str | None, max_len: int | None = None) -> str:
    if val is None:
        return "NULL"
    s = val.replace("\x00", "").strip()
    if max_len is not None:
        s = s[:max_len]
    return "'" + s.replace("'", "''") + "'"


def is_us_project(proj: dict) -> bool:
    cc = (proj.get("countryCode") or "").strip().lower()
    if cc in {"us", "usa", "united states"}:
        return True
    loc = proj.get("projectEventLocation") or {}
    lcc = (loc.get("displayCountryCode") or "").strip().lower()
    return lcc in {"us", "usa"}


def map_status(status_id: int | None) -> str:
    if status_id == 1:
        return "ACTIVE"
    if status_id == 2:
        return "PENDING"
    if status_id == 7:
        return "REJECTED"
    return "DRAFT"


def map_project_type(loc_type: str | None) -> str:
    if loc_type == "REGIONAL":
        return "REGIONAL"
    if loc_type == "REMOTE":
        return "OPEN_DOOR"
    return "STANDARD"


def psql_cmd() -> list[str]:
    if DB_HOST:
        return ["psql", "-h", DB_HOST, "-U", DB_USERNAME, "-d", DB_NAME, "-v", "ON_ERROR_STOP=1", "-q"]
    return ["docker", "exec", "-i", DB_CONTAINER, "psql", "-U", DB_USERNAME, "-d", DB_NAME, "-v", "ON_ERROR_STOP=1", "-q"]


def run_psql(sql: str) -> None:
    proc = subprocess.run(psql_cmd(), input=sql.encode("utf-8"), capture_output=True)
    if proc.returncode != 0:
        raise RuntimeError(f"psql failed: {proc.stderr.decode('utf-8')[:600]}")


def is_past(end_ts: str) -> bool:
    try:
        dt = datetime.fromisoformat(end_ts.replace("Z", "+00:00"))
        if dt.tzinfo is None:
            dt = dt.replace(tzinfo=timezone.utc)
        return dt < datetime.now(timezone.utc)
    except (ValueError, TypeError):
        return False


def build_batch_sql(projects: list[dict], include_past: bool = True) -> tuple[str, int, int, int, int]:
    stmts = ["BEGIN;"]
    org_count = 0
    loc_count = 0
    proj_count = 0
    shift_count = 0

    for p in projects:
        if not is_us_project(p):
            continue
        pid = p.get("id")
        title = (p.get("title") or "").strip()
        if not pid or not title:
            continue

        orgs = p.get("organizations") or []
        o = orgs[0] if orgs else {}
        oid = o.get("id")
        oname = (o.get("name") or "").strip()
        if oid and oname:
            website, is_pub = o.get("website"), "FALSE" if o.get("unlisted") else "TRUE"
        else:
            oid, oname = solo_org(pid)
            website, is_pub = None, "FALSE"
        org_id = oid
        stmts.append(
            f"INSERT INTO organizations (id, name, website_url, is_public, verification_status) "
            f"VALUES ({sql_str(oid)}::uuid, {sql_str(oname, 255)}, {sql_str(website, 255)}, {is_pub}, 'UNVERIFIED') "
            f"ON CONFLICT (id) DO NOTHING;"
        )
        org_count += 1

        loc_candidates = []
        if p.get("projectEventLocation"):
            loc_candidates.append(p["projectEventLocation"])
        for ev in p.get("projectEvents") or []:
            if ev.get("projectEventLocation"):
                loc_candidates.append(ev["projectEventLocation"])

        primary_loc_id = None
        seen_locs = set()
        for loc in loc_candidates:
            lid = loc.get("id")
            lat = to_float(loc.get("latitude"))
            lon = to_float(loc.get("longitude"))
            if not lid or lid in seen_locs or not in_united_states(lat, lon):
                continue
            seen_locs.add(lid)
            if primary_loc_id is None:
                primary_loc_id = lid
            lname = (loc.get("locationName") or loc.get("displayAddress") or loc.get("displayCity") or title)[:255]
            addr = (loc.get("displayAddress") or loc.get("displayCity") or "United States")[:255]
            city = (loc.get("displayCity") or "Unknown")[:100]
            state = loc.get("displayState")
            postal = loc.get("displayPostalCode")
            stmts.append(
                f"INSERT INTO locations (id, name, address_line, city, state_province, postal_code, country_code, geom, timezone) "
                f"VALUES ({sql_str(lid)}::uuid, {sql_str(lname, 255)}, {sql_str(addr, 255)}, {sql_str(city, 100)}, "
                f"{sql_str(state, 100)}, {sql_str(postal, 20)}, 'US', ST_SetSRID(ST_MakePoint({lon}, {lat}), 4326)::geography, "
                f"COALESCE((SELECT tzid FROM timezone_boundaries WHERE ST_Intersects(geom, ST_SetSRID(ST_MakePoint({lon}, {lat}), 4326)) ORDER BY ST_Area(geom::geography) ASC LIMIT 1), 'America/Denver')) "
                f"ON CONFLICT (id) DO NOTHING;"
            )
            loc_count += 1

        desc = clean_html(p.get("longDescription") or p.get("shortDescription") or "") or title
        ptype = map_project_type(p.get("locationType"))
        pstatus = map_status(p.get("statusId"))

        if primary_loc_id:
            region_expr = (
                f"(SELECT r.id FROM administrative_regions r, locations l "
                f"WHERE l.id = {sql_str(primary_loc_id)}::uuid AND r.level = 2 AND ST_Covers(r.geom, l.geom) "
                f"ORDER BY COALESCE(r.area_sq_m, ST_Area(r.geom)) ASC LIMIT 1)"
            )
        else:
            region_expr = "NULL"

        stmts.append(
            f"INSERT INTO projects (id, organization_id, managing_region_id, title, description, project_type, status) "
            f"VALUES ({sql_str(pid)}::uuid, {sql_str(org_id)}::uuid, {region_expr}, {sql_str(title, 255)}, {sql_str(desc)}, {sql_str(ptype)}, {sql_str(pstatus)}) "
            f"ON CONFLICT (id) DO UPDATE SET description = EXCLUDED.description;"
        )
        proj_count += 1

        for lid in seen_locs:
            stmts.append(
                f"INSERT INTO project_locations (project_id, location_id) "
                f"VALUES ({sql_str(pid)}::uuid, {sql_str(lid)}::uuid) ON CONFLICT DO NOTHING;"
            )

        is_virtual = bool(p.get("volunteerRemotely") or p.get("locationType") == "REMOTE")
        for ev in p.get("projectEvents") or []:
            eid = ev.get("id")
            start_ts = ev.get("startDateTimeOffset") or ev.get("start")
            end_ts = ev.get("endDateTimeOffset") or ev.get("end")
            if not eid or not start_ts or not end_ts:
                continue
            if not include_past and is_past(end_ts):
                continue
            ev_loc_id = (ev.get("projectEventLocation") or {}).get("id")
            if ev_loc_id not in seen_locs:
                ev_loc_id = primary_loc_id
            ev_virtual = is_virtual or (ev_loc_id is None)
            cap = ev.get("totalVolunteersNeeded")
            cap_expr = str(int(cap)) if isinstance(cap, int) and cap > 0 else "NULL"
            loc_expr = "NULL" if ev_virtual else f"{sql_str(ev_loc_id)}::uuid"
            stmts.append(
                f"INSERT INTO shifts (id, project_id, is_virtual, location_id, start_time, end_time, capacity) "
                f"VALUES ({sql_str(eid)}::uuid, {sql_str(pid)}::uuid, {'TRUE' if ev_virtual else 'FALSE'}, {loc_expr}, "
                f"{sql_str(start_ts)}::timestamptz, {sql_str(end_ts)}::timestamptz, {cap_expr}) "
                f"ON CONFLICT (id) DO NOTHING;"
            )
            shift_count += 1

    stmts.append("COMMIT;")
    return "\n".join(stmts), org_count, loc_count, proj_count, shift_count


def export_file(path: str, include_past: bool) -> None:
    os.makedirs(os.path.dirname(path) or ".", exist_ok=True)
    temp_path = path + ".part"
    page = 1
    total_projects = 0
    total_shifts = 0

    try:
        with gzip.open(temp_path, "wt", encoding="utf-8") as out:
            while True:
                data = fetch_page(page)
                if data.get("errors"):
                    print(f"Page {page} GraphQL errors: {data['errors']}", file=sys.stderr)
                projs = (data.get("data") or {}).get("projects") or []
                if page == 1:
                    print(f"Total active projects reported by beta.justserve.org: {(data.get('data') or {}).get('projectsCount')}")
                if not projs:
                    break

                sql, _, _, project_count, shift_count = build_batch_sql(projs, include_past)
                if project_count > 0:
                    out.write(sql + "\n")
                total_projects += project_count
                total_shifts += shift_count

                if page % 10 == 0 or len(projs) < PAGE_SIZE:
                    print(f"  Page {page}: saved projects={total_projects}, shifts={total_shifts}")
                if len(projs) < PAGE_SIZE:
                    break
                page += 1
                time.sleep(SLEEP_BETWEEN_PAGES_SEC)

        os.replace(temp_path, path)
    except BaseException:
        if os.path.exists(temp_path):
            os.remove(temp_path)
        raise
    print(f"Saved {total_projects} projects and {total_shifts} shifts to {path}")


def load_file(path: str) -> None:
    proc = subprocess.Popen(psql_cmd(), stdin=subprocess.PIPE, stderr=subprocess.PIPE)
    assert proc.stdin is not None and proc.stderr is not None
    try:
        with gzip.open(path, "rb") as source:
            shutil.copyfileobj(source, proc.stdin)
    finally:
        proc.stdin.close()
    stderr = proc.stderr.read()
    if proc.wait() != 0:
        raise RuntimeError(f"psql failed: {stderr.decode('utf-8', errors='replace')[:600]}")
    print(f"Loaded {path}")


def main() -> None:
    parser = argparse.ArgumentParser(description="Save or load JustServe seed data.")
    parser.add_argument("action", choices=["export", "load"])
    parser.add_argument("--file", default=DEFAULT_FILE)
    parser.add_argument("--include-past", action="store_true", help="keep shifts that already ended")
    args = parser.parse_args()

    if args.action == "export":
        export_file(args.file, args.include_past)
    else:
        load_file(args.file)


if __name__ == "__main__":
    main()
