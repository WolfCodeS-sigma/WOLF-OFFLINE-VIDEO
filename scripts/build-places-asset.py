#!/usr/bin/env python3
"""Builds the app's place asset from the approved catalog.

The approved file in docs/data/places-68.json is the source of truth and is never edited.
This script only reshapes it for the renderer: the fifty-five environments become records
the app reads, and the props, the alias and the wildcard stay in the approved file because
they are not environments.

Nothing is invented here. Every value on a record is copied from the approved file; the
only translation is the category name and the floor name into stable keys, and the wall
colour from the file's sRGB hex into the linear albedo the shot is graded at.
"""
import json
import pathlib

ROOT = pathlib.Path(__file__).resolve().parents[1]
SOURCE = ROOT / "docs/data/places-68.json"
TARGET = ROOT / "app/src/main/assets/story/places.json"

CATEGORY_KEYS = {
    "مغلق ضيق": "narrow-closed",
    "مغلق واسع": "wide-closed",
    "مفتوح زراعي/مائي": "open-agri-water",
    "مهجور/مظلم": "abandoned-dark",
}

FLOOR_KEYS = {
    "ترابي": "earth",
    "طيني": "clay",
    "حجري": "stone",
    "خرسانة": "concrete",
    "خشب": "wood",
    "بلاط": "tile",
    "رمل": "sand",
    "ماء": "water",
    "أسفلت": "asphalt",
    "رخام": "marble",
    "معدني": "metal",
    "حصى": "gravel",
}

# The wall colour in the approved file is a display colour. The room has to stay a black box,
# and the environment light alone lights a wall at 0.012 to a visible grey: the light channels
# already keep every punctual light off the walls and the wall still read as a lit backdrop.
# The hue is kept and the brightness is scaled down to 0.003, which leaves the wall as a
# shape in the dark rather than a surface.
WALL_ALBEDO_TARGET = 0.003


def srgb_to_linear(channel):
    value = channel / 255.0
    if value <= 0.04045:
        return value / 12.92
    return ((value + 0.055) / 1.055) ** 2.4


def wall_albedo(hex_colour):
    text = hex_colour.lstrip("#")
    channels = [int(text[i:i + 2], 16) for i in (0, 2, 4)]
    linear = [srgb_to_linear(c) for c in channels]
    luminance = 0.2126 * linear[0] + 0.7152 * linear[1] + 0.0722 * linear[2]
    if luminance <= 0.0:
        return [WALL_ALBEDO_TARGET] * 3
    scale = WALL_ALBEDO_TARGET / luminance
    return [round(min(1.0, c * scale), 5) for c in linear]


def main():
    source = json.loads(SOURCE.read_text(encoding="utf-8"))
    records = []
    for place in source["places"]:
        if place.get("status") != "env":
            continue
        records.append({
            "id": "place-%02d" % place["id"],
            "ar": place["ar"],
            "category": CATEGORY_KEYS[place["category"]],
            "radiusMeters": place["radius_m"],
            "ceilingMeters": place["height_m"],
            "heightBasis": place["height_basis"],
            "ceiling": place["ceiling"],
            "floorKind": FLOOR_KEYS[place["floor"]],
            "wallHex": place["wall"],
            "wallAlbedo": wall_albedo(place["wall"]),
            "fogDensity": place["fog"],
            "furnitureCount": place["furniture"],
            "light": place["light"],
        })
    payload = {
        "version": 2,
        "source": "docs/data/places-68.json (approved 13 December 2026, 5:00 PM)",
        "note": (
            "The fifty-five environments of the approved catalog, reshaped for the renderer. "
            "Props, the alias and the wildcard stay in the approved file: they are not "
            "environments. Nothing on these records is invented; see "
            "scripts/build-places-asset.py for the only translations applied."
        ),
        "countEnv": len(records),
        "places": records,
    }
    TARGET.write_text(json.dumps(payload, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print("wrote %d environments to %s" % (len(records), TARGET))


if __name__ == "__main__":
    main()
