"""Check public Music Assistant metadata only. Never sign in or execute commands."""
import argparse
import json
from urllib.parse import urlsplit
from urllib.request import HTTPRedirectHandler, ProxyHandler, build_opener

# Names and arguments used by the TV client, including hardware media buttons.
COMMANDS = {
    "auth/token/create": {"name"},
    "auth/tokens": set(),
    "party/url": set(),
    "party/player": set(),
    "party/config": set(),
    "player_queues/get": {"queue_id"},
    "player_queues/items": {"queue_id", "offset", "limit"},
    "music/playlists/library_items": {"offset", "limit", "summary", "search"},
    "music/playlists/playlist_tracks": {"item_id", "provider_instance_id_or_domain",
                                       "limit", "offset", "force_refresh", "sort_field", "random_seed"},
    "music/playlists/create_playlist": {"name", "provider_instance_or_domain", "media_types"},
    "music/playlists/add_playlist_tracks": {"db_playlist_id", "uris"},
    "music/tracks/library_items": {"offset", "limit", "played_only", "summary", "sort_field",
                                   "sort_direction", "random_seed"},
    "music/recently_played_items": {"limit", "media_types", "played_after_timestamp"},
    "player_queues/play_media": {"queue_id", "media", "option"},
    "player_queues/move_item": {"queue_id", "queue_item_id", "pos_shift"},
    **{"player_queues/" + action: {"queue_id"} for action in
       ("play_pause", "play", "pause", "next", "previous")},
}


class NoRedirects(HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


def check(origin):
    parts = urlsplit(origin)
    if (parts.scheme not in ("http", "https") or not parts.hostname or parts.username is not None
            or parts.path not in ("", "/") or parts.query or parts.fragment):
        raise ValueError("Provide the direct server origin without credentials or a path")
    client = build_opener(ProxyHandler({}), NoRedirects())

    def read(path):
        with client.open(origin.rstrip("/") + path, timeout=12) as response:
            return json.load(response)

    info = read("/info")
    print("Music Assistant", info["server_version"], "schema", info["schema_version"])
    commands = {item["command"]: item for item in read("/api-docs/commands.json")}
    issues = []
    for name, used in COMMANDS.items():
        if name not in commands:
            issues.append(f"Missing command {name}")
            continue
        parameters = commands[name]["parameters"]
        declared = {p["name"] for p in parameters}
        required = {p["name"] for p in parameters if p["required"]}
        # MA 2.11.0 documents **kwargs: Any as required. Its parser accepts omitted Any.
        # https://github.com/music-assistant/server/blob/2.11.0/music_assistant/helpers/api.py#L355
        if (name in ("music/playlists/library_items", "music/tracks/library_items")
                and info["server_version"] == "2.11.0"
                and "kwargs" in required):
            required.remove("kwargs")
            print("Note: 2.11.0 documents the optional playlist **kwargs collector as required.")
        if not required <= used <= declared:
            issues.append(f"{name} has incompatible parameters. Required {required}, available {declared}")
        else:
            print("OK", name, commands[name].get("required_scope", ""))
    if issues:
        raise SystemExit("\n".join(issues))
    print(f"All {len(COMMANDS)} command signatures matched. No commands executed.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("server", help="Server origin, e.g. http://mass.local:8095")
    check(parser.parse_args().server)
