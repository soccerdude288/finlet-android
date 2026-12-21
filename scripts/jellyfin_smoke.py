#!/usr/bin/env python3
"""Contract smoke test: replay the app's main GET calls against a real server.

Ported from the Swift repo's scripts/jellyfin_smoke.py (N-16). Server changes
reach the app without a failing test: Items/Filters going empty,
includeSegmentTypes as one comma value, HasPassword, api_key -> ApiKey. The
fakes answer the old shapes, so only the real server can catch drift. This
sends the same GETs the app sends (core/.../JellyfinClient.kt) and flags:

  FAIL   a non-2xx answer, or a body that isn't the JSON shape the app decodes
  EMPTY  a list that should not be empty on a real library
  ok     everything else (lists that may legitimately be empty, e.g. Resume)

It is READ-ONLY: GETs, plus PlaybackInfo (a POST that only answers), plus the
sign-in and sign-out of its own session. No favorites, watch state, playback
reports or preference writes. Media is only asked for its first bytes.

Usage:
    python3 scripts/jellyfin_smoke.py [--url URL] --user NAME [--user NAME ...]

    --url   server base (default $JELLYFIN_URL or http://localhost:8096)
    --user  user NAME to replay as; repeatable

Signs in with an empty password, or $JELLYFIN_PASSWORD when set.
Exit status: 0 when nothing FAILed or came back EMPTY, 1 otherwise.
"""

import argparse
import json
import os
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

# Must match JellyfinClient.DEFAULT_FIELDS.
DEFAULT_FIELDS = ("Overview,Genres,Tags,OfficialRating,RunTimeTicks,UserData,"
                  "PrimaryImageAspectRatio,ChildCount,RecursiveItemCount,DateCreated,Taglines")
SEGMENT_TYPES = ["Intro", "Outro", "Recap", "Preview", "Commercial"]
TYPES_FOR_COLLECTION = {"movies": "Movie", "tvshows": "Series", "homevideos": "Video",
                        "boxsets": "BoxSet"}


class Smoke:
    def __init__(self, base):
        self.base = base.rstrip("/")
        self.key = ""
        self.results = []  # (status, user, label, detail)

    def auth_header(self):
        value = 'MediaBrowser Client="FinletSmoke", Device="smoke", DeviceId="finlet-smoke", Version="1"'
        return value + ', Token="%s"' % self.key if self.key else value

    def post(self, path, body=None, params=()):
        """POST for sign-in, sign-out and PlaybackInfo only: (status, body)."""
        url = "%s/%s?%s" % (self.base, path, urllib.parse.urlencode(list(params)))
        request = urllib.request.Request(
            url, data=json.dumps(body or {}).encode(), method="POST",
            headers={"Authorization": self.auth_header(), "Content-Type": "application/json"})
        try:
            with urllib.request.urlopen(request, timeout=60) as response:
                data = response.read()
                return response.status, json.loads(data) if data else None
        except urllib.error.HTTPError as error:
            return error.code, None
        except (urllib.error.URLError, OSError) as error:
            return None, str(error)

    def url_status(self, url):
        """Status of a URL fetched the way a player does: no header, first bytes."""
        request = urllib.request.Request(url, headers={"Range": "bytes=0-99"})
        try:
            with urllib.request.urlopen(request, timeout=60) as response:
                response.read(100)
                return response.status
        except urllib.error.HTTPError as error:
            return error.code
        except (urllib.error.URLError, OSError):
            return None

    def check_url(self, user, label, url, optional=False):
        status = self.url_status(url)
        good = status in (200, 206)
        word = "ok" if good else ("info" if optional and status == 404 else "FAIL")
        self.results.append((word, user, label, str(status)))

    def get(self, path, params=()):
        query = urllib.parse.urlencode(list(params), doseq=True)
        url = "%s/%s%s" % (self.base, path, "?" + query if query else "")
        request = urllib.request.Request(url, headers={
            "Authorization": self.auth_header(),
            "Accept": "application/json",
        })
        started = time.time()
        try:
            with urllib.request.urlopen(request, timeout=60) as response:
                body, status = response.read(), response.status
        except urllib.error.HTTPError as error:
            body, status = error.read(), error.code
        except (urllib.error.URLError, OSError) as error:
            return None, None, time.time() - started, str(error)
        elapsed = time.time() - started
        if not 200 <= status < 300:
            return status, None, elapsed, body[:200].decode("utf-8", "replace")
        try:
            return status, json.loads(body) if body else None, elapsed, ""
        except ValueError:
            return status, None, elapsed, "not JSON"

    def check(self, user, label, path, params=(), shape="items", must_have=False):
        """shape: items (ItemsResult) | array | object | filters2 | filters | any."""
        status, body, elapsed, error = self.get(path, params)
        ms = "%5.0fms" % (elapsed * 1000)
        if status is None or not 200 <= status < 300:
            self.results.append(("FAIL", user, label, "%s %s %s" % (status, ms, error)))
            return None
        count = None
        if shape == "items":
            if not isinstance(body, dict) or not isinstance(body.get("Items"), list):
                self.results.append(("FAIL", user, label, "%s no Items list" % ms))
                return None
            count = len(body["Items"])
        elif shape == "array":
            if not isinstance(body, list):
                self.results.append(("FAIL", user, label, "%s not an array" % ms))
                return None
            count = len(body)
        elif shape in ("filters2", "filters"):
            genres = body.get("Genres") if isinstance(body, dict) else None
            if not isinstance(genres, list):
                self.results.append(("FAIL", user, label, "%s no Genres list" % ms))
                return None
            count = len(genres)
        elif shape == "object" and not isinstance(body, dict):
            self.results.append(("FAIL", user, label, "%s not an object" % ms))
            return None
        detail = ms if count is None else "%s %d" % (ms, count)
        status_word = "EMPTY" if (must_have and count == 0) else "ok"
        self.results.append((status_word, user, label, detail))
        return body

    def image_status(self, path, params=()):
        """Status of an image fetch (not JSON, so not through `get`)."""
        query = urllib.parse.urlencode(list(params))
        url = "%s/%s?%s" % (self.base, path, query)
        request = urllib.request.Request(url, headers={
            "Authorization": 'MediaBrowser Token="%s"' % self.key})
        try:
            with urllib.request.urlopen(request, timeout=60) as response:
                return response.status
        except urllib.error.HTTPError as error:
            return error.code
        except (urllib.error.URLError, OSError):
            return None

    def info(self, user, label, detail):
        self.results.append(("info", user, label, detail))


def first(items, predicate=lambda _: True):
    return next((item for item in items if predicate(item)), None)


def replay_user(smoke, user):
    uid, name = user["Id"], user["Name"]
    scope = [("userId", uid)]

    views = smoke.check(name, "Views", "Users/%s/Views" % uid, must_have=True)
    facet_params = scope + [("IncludeItemTypes", "Movie,Series,Video"), ("Recursive", "true")]
    modern = smoke.check(name, "Items/Filters2 genres", "Items/Filters2", facet_params,
                         shape="filters2", must_have=True)
    legacy = smoke.check(name, "Items/Filters (legacy fallback)", "Items/Filters",
                         facet_params, shape="filters")
    if legacy is not None and modern is not None and not legacy.get("Genres") and modern.get("Genres"):
        smoke.info(name, "Items/Filters", "legacy route empty while Filters2 is not (expected on 12.4)")
    smoke.check(name, "Resume", "Users/%s/Items/Resume" % uid, [("Fields", DEFAULT_FIELDS)])
    smoke.check(name, "Latest", "Users/%s/Items/Latest" % uid,
                [("Limit", "16"), ("IncludeItemTypes", "Movie,Series"), ("Fields", DEFAULT_FIELDS)],
                shape="array", must_have=True)
    smoke.check(name, "NextUp", "Shows/NextUp", scope + [("Fields", DEFAULT_FIELDS)])
    smoke.check(name, "Favorites (IsFavorite=true)", "Items", scope + [
        ("Recursive", "true"), ("IncludeItemTypes", "Movie,Series,Episode,Video,BoxSet"),
        ("SortBy", "SortName"), ("IsFavorite", "true"),
        ("CollapseBoxSetItems", "false"), ("Fields", DEFAULT_FIELDS)])

    movie = series = None
    for view in (views or {}).get("Items", []):
        types = TYPES_FOR_COLLECTION.get(view.get("CollectionType"))
        if not types:
            continue
        rows = smoke.check(name, "Home row: New in %s" % view["Name"], "Items", [
            ("ParentId", view["Id"]), ("userId", uid), ("Recursive", "true"),
            ("IncludeItemTypes", types), ("SortBy", "DateCreated,SortName"),
            ("SortOrder", "Descending,Ascending"), ("Limit", "20"),
            ("CollapseBoxSetItems", "false"), ("Fields", DEFAULT_FIELDS)])
        items = (rows or {}).get("Items", [])
        if rows is not None and not items:
            # A library can genuinely hold nothing of its type (a folder-only
            # "Streams" library on a real server); the app drops empty rows.
            smoke.info(name, "Home row: New in %s" % view["Name"], "library has no %s items" % types)
        movie = movie or first(items, lambda i: i.get("Type") == "Movie")
        series = series or first(items, lambda i: i.get("Type") == "Series")

    genres = [g.get("Name") if isinstance(g, dict) else g for g in (modern or {}).get("Genres", [])]
    if genres:
        smoke.check(name, "Genre row: %s" % genres[0], "Items", scope + [
            ("Recursive", "true"), ("IncludeItemTypes", "Movie,Series,Video"),
            ("Genres", genres[0]), ("SortBy", "SortName"), ("Limit", "20"),
            ("CollapseBoxSetItems", "false"), ("Fields", DEFAULT_FIELDS)], must_have=True)
    smoke.check(name, "Search 'the'", "Items", scope + [
        ("Recursive", "true"), ("IncludeItemTypes", "Movie,Series,Video"),
        ("SortBy", "SortName"), ("searchTerm", "the"),
        ("CollapseBoxSetItems", "false"), ("Fields", DEFAULT_FIELDS)], must_have=True)

    if movie:
        mid = movie["Id"]
        full = smoke.check(name, "Item (full dto)", "Users/%s/Items/%s" % (uid, mid), shape="object")
        smoke.check(name, "Similar", "Items/%s/Similar" % mid,
                    scope + [("limit", "12"), ("Fields", DEFAULT_FIELDS)])
        smoke.check(name, "SpecialFeatures", "Items/%s/SpecialFeatures" % mid, scope, shape="array")
        smoke.check(name, "LocalTrailers", "Items/%s/LocalTrailers" % mid, scope, shape="array")
        smoke.check(name, "ThemeMedia", "Items/%s/ThemeMedia" % mid,
                    scope + [("InheritFromParent", "true")], shape="object")
        if full:
            people = full.get("People") or []
            studios = full.get("Studios") or []
            if people:
                smoke.check(name, "Person page (PersonIds)", "Items", scope + [
                    ("Recursive", "true"), ("IncludeItemTypes", "Movie,Series,Video"),
                    ("SortBy", "PremiereDate,SortName"), ("SortOrder", "Descending,Ascending"),
                    ("PersonIds", people[0]["Id"]), ("CollapseBoxSetItems", "false"),
                    ("Fields", DEFAULT_FIELDS)], must_have=True)
            if studios:
                smoke.check(name, "Studio page (StudioIds)", "Items", scope + [
                    ("Recursive", "true"), ("IncludeItemTypes", "Movie,Series,Video"),
                    ("SortBy", "PremiereDate,SortName"), ("SortOrder", "Descending,Ascending"),
                    ("StudioIds", studios[0]["Id"]), ("CollapseBoxSetItems", "false"),
                    ("Fields", DEFAULT_FIELDS)], must_have=True)
            missing = [f for f in ("Taglines", "CommunityRating", "Studios", "RemoteTrailers",
                                   "LocalTrailerCount") if f not in full]
            if missing:
                smoke.info(name, "Item (full dto)", "fields absent on %s: %s"
                           % (movie.get("Name"), ", ".join(missing)))
        status = smoke.image_status("Items/%s/Images/Primary" % mid, [("fillWidth", "300")])
        verdict = "ok" if status == 200 else ("info" if status == 404 else "FAIL")
        smoke.results.append((verdict, name, "Image (Primary)", str(status)))

    if series:
        episodes = smoke.check(name, "Episodes of %s" % series["Name"], "Shows/%s/Episodes" % series["Id"],
                               scope + [("Fields", "Overview,RunTimeTicks,UserData")], must_have=True)
        episode = first((episodes or {}).get("Items", []))
        if episode:
            smoke.check(name, "MediaSegments (repeated types)", "MediaSegments/%s" % episode["Id"],
                        [("includeSegmentTypes", t) for t in SEGMENT_TYPES])
            # The kid gate's lookup: unrated episodes are judged by this.
            found = smoke.check(name, "Series rating lookup (Ids=)", "Items", scope + [
                ("Recursive", "true"), ("Ids", episode.get("SeriesId", series["Id"])),
                ("CollapseBoxSetItems", "false"), ("Fields", DEFAULT_FIELDS)], must_have=True)
            for item in (found or {}).get("Items", []):
                smoke.info(name, "Series rating lookup (Ids=)",
                           "%s rated %s" % (item.get("Name"), item.get("OfficialRating")))

    sets = smoke.check(name, "Box sets", "Items", scope + [
        ("Recursive", "true"), ("IncludeItemTypes", "BoxSet"), ("SortBy", "DateCreated,SortName"),
        ("SortOrder", "Descending,Ascending"), ("Limit", "20"), ("Fields", DEFAULT_FIELDS)])
    box = first((sets or {}).get("Items", []))
    if box:
        smoke.check(name, "Box set members", "Items", scope + [
            ("ParentId", box["Id"]), ("Recursive", "false"),
            ("IncludeItemTypes", "Movie,Series,Video"), ("Fields", DEFAULT_FIELDS)], must_have=True)

    if movie:
        replay_playback(smoke, name, uid, movie["Id"])

    smoke.check(name, "DisplayPreferences", "DisplayPreferences/usersettings",
                [("userId", uid), ("client", "MovieTime")], shape="object")


def replay_playback(smoke, name, uid, mid):
    """PlaybackInfo, and the URLs a player opens with only ApiKey= to prove itself."""
    key = [("ApiKey", smoke.key)]
    status, info = smoke.post("Items/%s/PlaybackInfo" % mid, {}, [("userId", uid)])
    sources = (info or {}).get("MediaSources") or []
    smoke.results.append(("ok" if status == 200 and sources else "FAIL", name, "PlaybackInfo",
                          "%s, %d source(s)" % (status, len(sources))))
    if not sources:
        return
    source = sources[0]
    static = [("static", "true"), ("mediaSourceId", source["Id"])] + key
    smoke.check_url(name, "Static stream (ApiKey)", "%s/Videos/%s/stream?%s" % (
        smoke.base, mid, urllib.parse.urlencode(static)))
    status, gone = smoke.post("Items/%s/PlaybackInfo" % mid, {},
                              [("userId", uid), ("MediaSourceId", "0" * 32)])
    smoke.info(name, "PlaybackInfo, unknown version",
               "%s, %d source(s); the app falls back to the default" % (
                   status, len((gone or {}).get("MediaSources") or [])))
    _, full, _, _ = smoke.get("Users/%s/Items/%s" % (uid, mid))
    for by_width in ((full or {}).get("Trickplay") or {}).values():
        width = sorted(by_width)[0]
        smoke.check_url(name, "Trickplay tile (ApiKey)", "%s/Videos/%s/Trickplay/%s/0.jpg?%s" % (
            smoke.base, mid, width, urllib.parse.urlencode(key)), optional=True)
        break
    else:
        smoke.info(name, "Trickplay tile (ApiKey)", "this title has none")


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--url", default=os.environ.get("JELLYFIN_URL", "http://localhost:8096"))
    parser.add_argument("--user", action="append", required=True)
    args = parser.parse_args()

    smoke = Smoke(args.url)
    status, info, _, error = smoke.get("System/Info/Public")
    if status != 200:
        sys.exit("server did not answer System/Info/Public: %s %s" % (status, error))
    print("Server %s, Jellyfin %s" % (info.get("ServerName"), info.get("Version")))
    smoke.check("-", "QuickConnect/Enabled", "QuickConnect/Enabled", shape="any")
    smoke.check("-", "Users/Public", "Users/Public", shape="array")

    for wanted in args.user:
        smoke.key = ""
        status, signed_in = smoke.post("Users/AuthenticateByName", {
            "Username": wanted, "Pw": os.environ.get("JELLYFIN_PASSWORD", "")})
        if status != 200:
            smoke.results.append(("FAIL", wanted, "Sign in", str(status)))
            continue
        smoke.key = signed_in["AccessToken"]
        try:
            user = signed_in["User"]
            policy = user.get("Policy") or {}
            kid = not policy.get("IsAdministrator") and policy.get("MaxParentalRating") is not None
            smoke.info(wanted, "Sign in", "HasPassword %s, cap %s: the app says %s" % (
                user.get("HasPassword"), policy.get("MaxParentalRating"),
                "kid" if kid else ("grown-up" if policy.get("IsAdministrator") or user.get("HasPassword") else "kid")))
            smoke.check(wanted, "Users/Me", "Users/Me", shape="object")
            replay_user(smoke, user)
        finally:
            smoke.post("Sessions/Logout")

    width = max(len(label) for _, _, label, _ in smoke.results)
    for status_word, user, label, detail in smoke.results:
        print("%-5s  %-10s  %-*s  %s" % (status_word, user, width, label, detail))
    bad = [r for r in smoke.results if r[0] in ("FAIL", "EMPTY")]
    print("\n%d checks, %d FAIL, %d EMPTY" % (
        len(smoke.results),
        sum(1 for r in bad if r[0] == "FAIL"), sum(1 for r in bad if r[0] == "EMPTY")))
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main())
