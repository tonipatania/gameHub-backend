#!/usr/bin/env python3
"""Aggiunge al catalogo di gameHub i giochi nuovi di Steam (gratis, pensato per GitHub Actions).

Come funziona, a ogni esecuzione:
  1. scarica l'elenco degli appid dei GIOCHI Steam (IStoreService/GetAppList, serve una chiave
     gratuita: https://steamcommunity.com/dev/apikey);
  2. toglie quelli gia' presenti (l'appid dei giochi del dataset si ricava dall'URL dell'immagine
     di copertina, `.../steam/apps/<appid>/...`) e quelli con lo stesso nome (il backend rifiuta
     due giochi con lo stesso nome: GameService.createGame);
  3. prende i --limit appid piu' recenti (appid piu' alto = piu' nuovo), legge i dettagli da
     `store.steampowered.com/api/appdetails` (senza chiave, ~200 richieste/5 minuti: da qui la
     pausa --delay) e inserisce solo i giochi gia' usciti;
  4. scrive come fa il backend: prima Mongo, poi il nodo GameNeo4j; se Neo4j fallisce il
     documento Mongo appena creato viene rimosso (stessa logica write-then-rollback).

Gli appid scartati (DLC, giochi non ancora usciti, pagine non disponibili, data non nel formato
del dataset) finiscono in `catalog_sync_skipped` con una data di ritentativo, cosi' non vengono
richiesti a ogni giro. La collezione non e' usata dal backend.

Variabili d'ambiente (gli stessi nomi di Render): MONGODB_URI, [MONGODB_DB=game], NEO4J_URI,
NEO4J_USERNAME, NEO4J_PASSWORD, STEAM_API_KEY.

Uso:
  python scripts/sync_steam_catalog.py --dry-run          # mostra cosa aggiungerebbe, non scrive
  python scripts/sync_steam_catalog.py --limit 150        # default
"""

import argparse
import os
import re
import sys
import time
from datetime import datetime, timedelta, timezone

import requests
from neo4j import GraphDatabase
from pymongo import MongoClient

APP_LIST_URL = "https://api.steampowered.com/IStoreService/GetAppList/v1/"
APP_DETAILS_URL = "https://store.steampowered.com/api/appdetails"
APPID_IN_URL = re.compile(r"/steam/apps/(\d+)/")
RELEASE_DATE_FORMAT = "%b %d, %Y"  # stesso formato del dataset, es. "Oct 21, 2008"
GAME_CLASS = "it.unipi.lsmsd.gamehub.model.Game"
# dopo quanti giorni si ritenta un appid scartato, a seconda del motivo
RETRY_DAYS = {"not_released": 14, "unavailable": 60, "not_a_game": 3650, "bad_date": 30}


def require_env(*names):
    missing = [n for n in names if not os.environ.get(n)]
    if missing:
        sys.exit(f"Variabili d'ambiente mancanti: {', '.join(missing)}")


def fetch_game_appids(api_key):
    """Tutti gli appid di tipo gioco, con nome (la lista e' paginata a blocchi da 50k)."""
    apps, last_appid = [], 0
    while True:
        resp = requests.get(
            APP_LIST_URL,
            params={
                "key": api_key,
                "include_games": "true",
                "include_dlc": "false",
                "include_software": "false",
                "include_videos": "false",
                "include_hardware": "false",
                "max_results": 50000,
                "last_appid": last_appid,
            },
            timeout=60,
        )
        resp.raise_for_status()
        body = resp.json().get("response", {})
        apps.extend(body.get("apps", []))
        if not body.get("have_more_results"):
            return apps
        last_appid = body["last_appid"]


def strip_html(text):
    return re.sub(r"<[^>]+>", "", text or "").strip()


def languages_as_dataset(raw):
    """Il dataset salva le lingue come repr di una lista Python: "['English', 'French']"."""
    langs = [strip_html(x).replace("*", "").strip() for x in (raw or "").split(",")]
    langs = [x for x in langs if x and "languages with full audio" not in x.lower()]
    return repr(langs)


def join_unique(items):
    """Steam ripete alcune voci (es. due volte "DualShock Controller Support"): si tiene la prima."""
    return ",".join(dict.fromkeys(items))


def to_game_document(data):
    """Dettagli Steam -> documento nello schema di model/Game.java (campi con @Field)."""
    price = data.get("price_overview")
    shots = [s["path_full"] for s in data.get("screenshots", []) if s.get("path_full")]
    support = data.get("support_info") or {}
    return {
        "name": data["name"].strip(),
        "genres": join_unique(g["description"] for g in data.get("genres", [])),
        "releaseDate": data["release_date"]["date"],
        "avgScore": 0,
        "Price": 0.0 if data.get("is_free") or not price else price["final"] / 100,
        "About the game": strip_html(data.get("about_the_game") or data.get("short_description")),
        "Supported languages": languages_as_dataset(data.get("supported_languages")),
        "Developers": ",".join(data.get("developers", [])),
        "Publishers": ",".join(data.get("publishers", [])),
        "Categories": join_unique(c["description"] for c in data.get("categories", [])),
        "URL": {
            "Website": data.get("website") or "",
            "Header image": data.get("header_image", ""),
            "Support url": support.get("url", ""),
            "Support email": support.get("email", ""),
            "Screenshots": ",".join(shots),
        },
        # lista vuota, non il segnaposto vuoto del dump (vedi GET /review/game): le recensioni
        # vere si leggono dalla collezione reviews
        "Reviews": [],
        "hasReviews": False,
        "_class": GAME_CLASS,
    }


class RateLimited(Exception):
    pass


def fetch_details(session, appid):
    """Ritorna (documento, None) oppure (None, motivo di scarto)."""
    resp = session.get(
        APP_DETAILS_URL, params={"appids": appid, "cc": "us", "l": "english"}, timeout=30
    )
    if resp.status_code in (403, 429):
        raise RateLimited()
    resp.raise_for_status()
    entry = resp.json().get(str(appid), {})
    if not entry.get("success"):
        return None, "unavailable"
    data = entry["data"]
    if data.get("type") != "game":
        return None, "not_a_game"
    if data.get("release_date", {}).get("coming_soon"):
        return None, "not_released"
    try:
        datetime.strptime(data["release_date"]["date"], RELEASE_DATE_FORMAT)
    except (KeyError, ValueError):
        return None, "bad_date"
    if not data.get("name", "").strip():
        return None, "unavailable"
    return to_game_document(data), None


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--limit", type=int, default=150, help="giochi massimi per esecuzione")
    parser.add_argument("--delay", type=float, default=1.6, help="secondi tra due richieste")
    parser.add_argument("--dry-run", action="store_true", help="non scrive nulla")
    args = parser.parse_args()

    require_env("MONGODB_URI", "NEO4J_URI", "NEO4J_USERNAME", "NEO4J_PASSWORD", "STEAM_API_KEY")
    mongo = MongoClient(os.environ["MONGODB_URI"])[os.environ.get("MONGODB_DB", "game")]
    neo = GraphDatabase.driver(
        os.environ["NEO4J_URI"],
        auth=(os.environ["NEO4J_USERNAME"], os.environ["NEO4J_PASSWORD"]),
    )

    known_appids, known_names = set(), set()
    for doc in mongo.games.find({}, {"name": 1, "URL.Header image": 1}):
        # alcuni giochi del dataset hanno il nome numerico (es. "1943") e Mongo lo restituisce
        # come int: senza str() il confronto per nome andrebbe in errore
        known_names.add(str(doc.get("name") or "").strip().lower())
        match = APPID_IN_URL.search(((doc.get("URL") or {}).get("Header image")) or "")
        if match:
            known_appids.add(int(match.group(1)))
    now = datetime.now(timezone.utc)
    skipped = {
        d["_id"]
        for d in mongo.catalog_sync_skipped.find({"retryAfter": {"$gt": now}}, {"_id": 1})
    }
    print(f"Catalogo attuale: {len(known_names)} nomi, {len(known_appids)} appid riconosciuti")

    candidates = [
        a
        for a in fetch_game_appids(os.environ["STEAM_API_KEY"])
        if a["appid"] not in known_appids
        and a["appid"] not in skipped
        and (a.get("name") or "").strip().lower() not in known_names
    ]
    candidates.sort(key=lambda a: a["appid"], reverse=True)  # i piu' nuovi per primi
    print(f"Candidati nuovi: {len(candidates)} (se ne esaminano al massimo {args.limit})")

    session = requests.Session()
    added = discarded = 0
    for app in candidates[: args.limit]:
        appid = app["appid"]
        try:
            doc, reason = fetch_details(session, appid)
        except RateLimited:
            print("Steam ha limitato le richieste: mi fermo, si riprende alla prossima esecuzione")
            break
        except (requests.RequestException, ValueError) as exc:
            print(f"  {appid}: errore di rete ({exc}), salto")
            time.sleep(args.delay)
            continue

        if doc is None:
            discarded += 1
            if not args.dry_run:
                retry = now + timedelta(days=RETRY_DAYS[reason])
                mongo.catalog_sync_skipped.replace_one(
                    {"_id": appid},
                    {"_id": appid, "name": app.get("name"), "reason": reason, "retryAfter": retry},
                    upsert=True,
                )
        elif doc["name"].lower() in known_names:
            discarded += 1  # stesso nome di un gioco con appid diverso (es. dopo il rename)
        elif args.dry_run:
            added += 1
            print(f"  [dry-run] aggiungerei {appid}: {doc['name']} ({doc['releaseDate']})")
        else:
            inserted_id = mongo.games.insert_one(doc).inserted_id
            try:
                with neo.session() as s:
                    s.run(
                        "MERGE (g:GameNeo4j {id: $id}) SET g.name = $name",
                        id=str(inserted_id),
                        name=doc["name"],
                    ).consume()
            except Exception as exc:  # write-then-rollback, come LoginController/GameController
                mongo.games.delete_one({"_id": inserted_id})
                print(f"  {appid}: Neo4j fallito ({exc}), rollback del documento Mongo")
                continue
            known_names.add(doc["name"].lower())
            added += 1
            print(f"  + {appid}: {doc['name']}")
        time.sleep(args.delay)

    print(f"Fatto: {added} giochi {'da aggiungere' if args.dry_run else 'aggiunti'}, "
          f"{discarded} scartati")
    neo.close()


if __name__ == "__main__":
    main()
