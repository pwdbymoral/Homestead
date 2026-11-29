#!/usr/bin/env python3
"""Fetches from TMDB what ForYou would, for a copy of the ratings, and writes it as TSV
for tools/ReplayForYou.java.

    TMDB_KEY=... python3 tools/replay_fetch.py taste.json out-dir

taste.json is {"data": {profile: {imdb: vote}}}, the "data" JSON string of the "taste" file in
settings-backup.json. Keep it and out-dir out of the repo.
"""
import json, os, pathlib, sys, time, urllib.error, urllib.request
from concurrent.futures import ThreadPoolExecutor

KEY = os.environ["TMDB_KEY"].strip()
taste = json.load(open(sys.argv[1]))
out = pathlib.Path(sys.argv[2])
cache = out / "cache"
cache.mkdir(parents=True, exist_ok=True)


def get(name, path):
    f = cache / (name + ".json")
    if f.exists():
        return json.loads(f.read_text())
    sep = "&" if "?" in path else "?"
    for attempt in range(4):
        try:
            with urllib.request.urlopen("https://api.themoviedb.org/3" + path + sep + "api_key=" + KEY, timeout=20) as r:
                o = json.load(r)
            f.write_text(json.dumps(o))
            return o
        except urllib.error.HTTPError as e:  # never print the URL: it holds the key
            if e.code == 404:
                return None
            time.sleep(1 + attempt)
        except OSError:
            time.sleep(1 + attempt)
    return None


def details(key, recs):
    extra = ",recommendations" if recs else ""
    return get(("seed-" if recs else "d-") + key.replace("/", "-"),
               "/%s?language=en-US&append_to_response=keywords,credits,external_ids%s" % (key, extra))


def seed(imdb):
    r = get("find-" + imdb, "/find/%s?external_source=imdb_id" % imdb)
    if not r:
        return imdb, None, None
    for field, kind in (("movie_results", "movie"), ("tv_results", "tv")):
        if r.get(field):
            key = "%s/%d" % (kind, r[field][0]["id"])
            return imdb, key, details(key, True)
    return imdb, None, None


# The same fields, in the same limits, as ForYou.details().
def row(key, o):
    tv = key.startswith("tv/")
    date = o.get("first_air_date" if tv else "release_date") or ""
    k = o.get("keywords") or {}
    credits = o.get("credits") or {}
    people = {}
    for p in o.get("created_by") or []:
        people[p["id"]] = 1
    for p in credits.get("crew") or []:
        if p.get("job") == "Director":
            people[p["id"]] = max(people.get(p["id"], 0), 0 if tv else 1)
        elif p.get("job") in ("Writer", "Screenplay"):
            people.setdefault(p["id"], 0)
    join = lambda xs: ",".join(str(x) for x in xs)
    return [key, (o.get("external_ids") or {}).get("imdb_id") or "", date[:4] if len(date) >= 4 else "",
            o.get("original_language") or "", str(o.get("vote_average") or 0),
            join(g["id"] for g in (o.get("genres") or [])[:10]),
            join(c["iso_3166_1"] for c in (o.get("production_countries") or [])[:3]),
            join(x["id"] for x in (k.get("results" if tv else "keywords") or [])[:30]),
            join(c["id"] for c in (credits.get("cast") or [])[:5]),
            join(people)]


ids = sorted({i for votes in taste["data"].values() for i in votes})
with ThreadPoolExecutor(6) as pool:
    seeds = list(pool.map(seed, ids))

titles, recs, wanted = {}, [], {}
for imdb, key, o in seeds:
    if not o:
        continue
    titles[key] = row(key, o)
    tv = key.startswith("tv/")
    for i, x in enumerate((o.get("recommendations") or {}).get("results") or []):
        k = "%s/%d" % (x.get("media_type") or ("tv" if tv else "movie"), x["id"])
        votes = x.get("vote_count") or 0
        recs.append([imdb, str(i), k, str(votes)])
        if votes >= 30:
            wanted[k] = 1

with ThreadPoolExecutor(6) as pool:
    for key, o in zip(wanted, pool.map(lambda k: details(k, False), wanted)):
        if o and key not in titles:
            titles[key] = row(key, o)


def tsv(name, rows):
    (out / name).write_text("".join("\t".join(str(c).replace("\t", " ") for c in r) + "\n" for r in rows))


tsv("titles.tsv", titles.values())
tsv("seeds.tsv", [[i, k] for i, k, o in seeds if o])
tsv("recs.tsv", recs)
tsv("votes.tsv", [[part, p, i, v.get("r", 0), v.get("at", 0)]
                  for part in ("data",) for p, votes in taste[part].items() for i, v in votes.items()])
print("rated: %d, found: %d, candidates: %d, titles: %d"
      % (len(ids), sum(1 for s in seeds if s[2]), len(wanted), len(titles)))
