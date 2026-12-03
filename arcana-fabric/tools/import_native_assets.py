"""Generate Arcana's native item/decor catalog. Run with python -IB (see --help).

Only reads the old source tree, saved-world NBT, and ZIP entries by name. It does
not extract either archive or run code from the input paths. Outputs are confined
to Arcana's namespaces, and --check verifies a byte-for-byte repeat.
"""

import argparse
from collections import Counter, defaultdict
from copy import deepcopy
import hashlib
from itertools import product
import json
import math
from pathlib import Path, PurePosixPath
import re
import sys
from zipfile import ZipFile

# Isolated Python omits the script directory; only this trusted tools directory
# contains our sibling module, never an archive or saved world directory.
sys.path.insert(0, str(Path(__file__).resolve().parent))
import legacy_world
import make_default_wand


HERE = Path(__file__).resolve().parents[1]
MANIFEST = "data/arcana/native_catalog/generated-files.txt"
# Explicit Fabric-only overrides keyed by legacy wand catalog row; named/decoration models still import as before.
NATIVE_WAND_OVERRIDES = {"default": make_default_wand.MODEL_ID}
RESOURCE_ID = re.compile(r"(?:[a-z0-9_.-]+:)?[a-z0-9_./-]+\Z")
FLOW = re.compile(r"([\w-]+):\s*(?:'((?:[^']|'')*)'|([^,}]+))")
LEGACY_FURNITURE = {"anvil", "cocoa", "piston_head", "gray_glazed_terracotta", "lime_glazed_terracotta",
                    "prismarine_brick_stairs", "dead_horn_coral"}
CORE_DECOR = ("chair", "bench1", "bench2", "small_table", "small_table_cloth", "dumbledore/dumbledorechair",
              "dumbledore/dumbledoredesk", "blackboard", "signs")
KNOWN_DECOR = {"chair": "木椅", "bench1": "长凳", "bench2": "带靠背长凳", "small_table": "小桌",
               "small_table_cloth": "铺布小桌", "blackboard": "黑板", "broom_rack": "魔法扫帚架",
               "dumbledorechair": "邓布利多的椅子", "dumbledorechair_90": "邓布利多的椅子（侧向款）",
               "dumbledoredesk": "邓布利多的书桌", "notice_board": "公告板", "notice_board_spew": "S.P.E.W. 公告板",
               "45_bench": "带长凳的斜向桌", "45_no_bench": "斜向桌", "45_no_bench_wooden_floor": "木地板款斜向桌",
               "daily_prophet_1": "预言家日报广告牌（侧向）", "daily_prophet_2": "预言家日报广告牌"}
CATEGORY_NAMES = {"signs": "标牌", "london_direction_signs": "伦敦路标", "notice_board": "公告板",
                  "blackboard": "黑板", "paintings": "画作", "statues": "雕像", "pottery": "陶器",
                  "vegetation": "植物", "crates": "木箱", "beds": "床", "candles": "蜡烛", "plaque": "铭牌",
                  "mainmenu": "标牌", "gameplay_element": "场景装饰", "custom": "装饰", "dumbledore": "邓布利多"}
WALL = re.compile(r"paintings?|blackboards?|notice_board|billboard|poster|plaque|advert|(?:^|/)signs/")
SOLID = re.compile(r"chair|bench|table|desk|couch|seat|cabinet|shel(?:f|ves)|bed|statue|school_desk|"
                   r"wardrobe|fence|railing|crate|boxes|notice_board|blackboard|billboard|door|toilet|broom_rack")


def canonical(value):
    return json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":"), allow_nan=False).encode("utf-8")


def pretty(value):
    return (json.dumps(value, ensure_ascii=False, sort_keys=True, indent=2, allow_nan=False) + "\n").encode("utf-8")


def identifier(value, default="minecraft"):
    if not isinstance(value, str):
        raise ValueError(f"invalid resource ID {value!r}")
    lower = value.lower()
    if not RESOURCE_ID.fullmatch(lower):
        raise ValueError(f"invalid resource ID {value!r}")
    namespace, _, path = lower.rpartition(":")
    if any(piece in {"", ".", ".."} for piece in path.split("/")):
        raise ValueError(f"unsafe resource ID {value!r}")
    return namespace or default, path


def asset_path(ref, kind, ext):
    ns, path = identifier(ref)
    return f"assets/{ns}/{kind}/{path}.{ext}"


def title(key):
    return key.replace("_", " ").replace("-", " ").title()


def yaml_groups(path):
    """Small parser for the legacy catalogs' map/scalar-only YAML subset."""
    groups = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        if not line.strip() or line.lstrip().startswith("#"):
            continue
        match = re.fullmatch(r"( *)([\w-]+):\s*(.*)", line)
        if not match:
            raise ValueError(f"unexpected catalog line: {path.name}: {line}")
        indent, key, value = match.groups()
        if not indent:
            group = groups.setdefault(key, {})
        elif indent == "  ":
            if value.startswith("{"):
                entry = {k: (quoted.replace("''", "'") if raw == "" else raw.strip())
                         for k, quoted, raw in FLOW.findall(value)}
            elif not value:
                entry = {}
            else:
                entry = value
            group[key] = entry
        elif indent == "    " and isinstance(entry, dict):
            entry[key] = value[1:-1].replace("''", "'") if value.startswith("'") and value.endswith("'") else value
        else:
            raise ValueError(f"unexpected catalog nesting: {path.name}: {line}")
    return groups


def legacy_rows(path):
    return [line.split("\t") for line in path.read_text(encoding="utf-8").splitlines() if line.strip()]


class Assets:
    def __init__(self, pack, vanilla):
        self.pack, self.vanilla = pack, vanilla
        self.entries = {name.lower(): name for name in pack.namelist()}
        self.vanilla_entries = set(vanilla.namelist())
        self.files = {}
        self.failures = set()
        self.model_cache = {}
        self.texture_cache = {}
        self.block_sprite_cache = {}
        self.models = {}
        self.retained_models = set()
        self.textures = {}
        self.adapted = Counter()

    def problem(self, kind, reference, error):
        self.failures.add((kind, reference, str(error)))

    def pack_bytes(self, path, limit=20_000_000):
        actual = self.entries.get(path.lower())
        if actual is None:
            raise ValueError(f"missing {path}")
        info = self.pack.getinfo(actual)
        if info.file_size > limit:
            raise ValueError(f"oversized ZIP entry {path}")
        return self.pack.read(info)

    def pack_json(self, path):
        return json.loads(self.pack_bytes(path, limit=4_000_000).decode("utf-8-sig"))

    def put(self, path, value):
        previous = self.files.setdefault(path, value)
        if previous != value:
            raise ValueError(f"conflicting generated output: {path}")

    def emit(self, path, value):
        self.put(path, pretty(value))

    def import_texture(self, ref):
        ns, path = identifier(ref)
        key = ns, path
        if key in self.texture_cache:
            return self.texture_cache[key]
        source = asset_path(f"{ns}:{path}", "textures", "png")
        alternatives = [source]
        if path.startswith(("blocks/", "items/")):
            prefix, suffix = path.split("/", 1)
            alternatives.append(asset_path(f"{ns}:{prefix[:-1]}/{suffix}", "textures", "png"))
        if path.startswith(("block/", "item/")):
            prefix, suffix = path.split("/", 1)
            alternatives.append(asset_path(f"{ns}:{prefix}s/{suffix}", "textures", "png"))
        png, metadata = None, None
        for candidate in alternatives:
            if candidate in self.entries:
                png = self.pack_bytes(candidate)
                if candidate + ".mcmeta" in self.entries:
                    metadata = self.pack_bytes(candidate + ".mcmeta", limit=100_000)
                    json.loads(metadata)
                break
        if png is None:
            for candidate in alternatives:
                if candidate in self.vanilla_entries:
                    _, _, _, *parts = candidate.split("/")
                    vanilla_id = f"{ns}:{'/'.join(parts)[:-4]}"
                    self.texture_cache[key] = vanilla_id
                    return vanilla_id
            raise ValueError(f"missing texture {ref}")
        result = self.store_block_sprite(ref, png, metadata)
        self.texture_cache[key] = result
        return result

    def store_block_sprite(self, ref, png, metadata):
        if png[:8] != b"\x89PNG\r\n\x1a\n":
            raise ValueError(f"invalid PNG signature for {ref}")
        digest = hashlib.sha256(png + b"\0" + (metadata or b"")).hexdigest()[:24]
        # Item models can reference block-atlas sprites (just like vanilla BlockItems),
        # but a placed block model cannot use sprites from the item atlas.
        result = f"arcana:block/legacy/{digest}"
        self.textures[result] = (png, metadata)
        return result

    def block_material(self, material):
        sprite = material["sprite"] if isinstance(material, dict) else material
        if sprite.startswith("#"):
            return material
        ns, path = identifier(sprite)
        if ns != "minecraft" or not path.startswith("item/"):
            return material
        sprite = f"{ns}:{path}"
        if sprite not in self.block_sprite_cache:
            source = asset_path(sprite, "textures", "png")
            if source not in self.vanilla_entries:
                raise ValueError(f"missing original client texture {sprite}")
            metadata_path = source + ".mcmeta"
            metadata = self.vanilla.read(metadata_path) if metadata_path in self.vanilla_entries else None
            self.block_sprite_cache[sprite] = self.store_block_sprite(sprite, self.vanilla.read(source), metadata)
            self.adapted["vanilla item-atlas sprites copied to the block atlas"] += 1
        relocated = self.block_sprite_cache[sprite]
        return dict(material, sprite=relocated) if isinstance(material, dict) else relocated

    def material(self, raw):
        if isinstance(raw, dict):
            sprite = raw.get("sprite")
            if not sprite:
                raise ValueError(f"unsupported material {raw}")
            return dict(raw, sprite=self.import_texture(sprite))
        if isinstance(raw, str) and raw.startswith("#"):
            return raw
        sprite = self.import_texture(raw)
        if re.search(r"(?:/|_)(?:glass|translucent)(?:$|/|_)", raw):
            return {"sprite": sprite, "force_translucent": True}
        return sprite

    def import_model(self, ref, chain=()):
        ns, path = identifier(ref)
        reference = f"{ns}:{path}"
        if reference in chain:
            raise ValueError(f"model parent cycle: {' -> '.join((*chain, reference))}")
        if reference in self.model_cache:
            return self.model_cache[reference]
        source = asset_path(reference, "models", "json")
        if ns == "minecraft" and path in {"item/generated", "item/handheld", "item/handheld_rod", "block/block"}:
            self.model_cache[reference] = reference
            return reference
        if source not in self.entries:
            if source in self.vanilla_entries:
                self.model_cache[reference] = reference
                return reference
            raise ValueError(f"missing model {reference}")
        model = self.pack_json(source)
        if not isinstance(model, dict):
            raise ValueError(f"model must be an object: {reference}")
        result = "arcana:legacy/" + ns + "/" + path
        parent = model.get("parent")
        if parent:
            model["parent"] = self.import_model(parent, (*chain, reference))
        textures = model.get("textures", {})
        if not isinstance(textures, dict):
            raise ValueError(f"invalid textures object in {reference}")
        model["textures"] = {key: self.material(value) for key, value in textures.items()}
        elements = model.get("elements", [])
        if model.get("loader") or model.get("overrides"):
            raise ValueError(f"legacy custom loader or model overrides in {reference}")
        if not isinstance(elements, list):
            raise ValueError(f"invalid elements array in {reference}")
        for element in elements:
            for field in ("from", "to"):
                value = element.get(field)
                if not isinstance(value, list) or len(value) != 3 or not all(isinstance(v, (int, float)) and math.isfinite(v) for v in value):
                    raise ValueError(f"invalid cuboid coordinates in {reference}")
            if not element.get("faces"):
                raise ValueError(f"empty cuboid faces in {reference}")
            for face in element["faces"].values():
                if not str(face.get("texture", "")).startswith("#"):
                    key = f"arcana_face_{len(model['textures'])}"
                    model["textures"][key] = self.material(face["texture"])
                    face["texture"] = "#" + key
        if elements:
            lo = min(v for e in elements for v in e["from"] + e["to"])
            hi = max(v for e in elements for v in e["from"] + e["to"])
            if lo < -16 or hi > 32:
                # Modern JSON enforces a three-block range on cuboid coordinates.
                # Scale uniformly about bottom-center and preserve UVs and pivots.
                scale = min(1, 24 / max(24, 8 - lo, hi - 8))
                for element in elements:
                    for field in ("from", "to"):
                        element[field] = [round(8 + (v - 8) * scale, 6) for v in element[field]]
                    if (rotation := element.get("rotation")) and "origin" in rotation:
                        rotation["origin"] = [round(8 + (v - 8) * scale, 6) for v in rotation["origin"]]
                self.adapted["out-of-range cuboid geometry uniformly scaled"] += 1
        self.models[result] = model
        self.model_cache[reference] = result
        return result

    def resolved(self, model_id, chain=()):
        if model_id in chain:
            raise ValueError(f"model parent cycle at {model_id}")
        model = self.models.get(model_id)
        if model is None:
            path = asset_path(model_id, "models", "json")
            if path not in self.vanilla_entries:
                return {}
            model = json.loads(self.vanilla.read(path))
        parent = self.resolved(model["parent"], (*chain, model_id)) if model.get("parent") else {}
        return parent | model | {"textures": parent.get("textures", {}) | model.get("textures", {})}

    def simple(self, ref):
        return {"type": "minecraft:model", "model": self.import_model(ref)}

    def item(self, key, model):
        self.emit(f"assets/arcana/items/{key}.json", {"model": model})

    def flush_closure(self):
        """Write only referenced geometry and sprites, not failed candidates' partial closure."""
        models, sprites = set(), set()

        def refs(node):
            if isinstance(node, str):
                if node in self.models:
                    save_model(node)
                if node in self.textures:
                    sprites.add(node)
            elif isinstance(node, dict):
                for value in node.values():
                    refs(value)
            elif isinstance(node, list):
                for value in node:
                    refs(value)

        def save_model(node):
            if node not in models:
                models.add(node)
                refs(self.models[node])

        for path, payload in self.files.items():
            if path.startswith(("assets/arcana/items/", "assets/arcana/blockstates/")):
                refs(json.loads(payload))
        for model_id in sorted(self.retained_models):
            save_model(model_id)
        for model_id in sorted(models):
            self.put(asset_path(model_id, "models", "json"), canonical(self.models[model_id]) + b"\n")
        for sprite in sorted(sprites):
            path = asset_path(sprite, "textures", "png")
            png, metadata = self.textures[sprite]
            self.put(path, png)
            if metadata:
                self.put(path + ".mcmeta", metadata)
        print(f"Closure: {len(models)} relocated models; {len(sprites)} unique imported PNG sprites")


def strip_comments(node):
    if isinstance(node, dict):
        for key in tuple(node):
            if key.startswith("__comment") or key == "credit":
                del node[key]
            else:
                strip_comments(node[key])
    elif isinstance(node, list):
        for value in node:
            strip_comments(value)


def label(zh, en, key, zh_value, en_value):
    zh[key], en[key] = zh_value, en_value


def catalog_items(assets, source, zh, en):
    model_groups = yaml_groups(source / "models.yml")
    spell_definitions = yaml_groups(source / "spells.yml")["spells"]
    gear = yaml_groups(source / "gear.yml")
    rows = []
    item_name = "item.arcana."
    wand_names = {"default": "Starlight Wand", "harry_holly": "Harry's Holly Wand", "harry_blackthorn": "Harry's Blackthorn Wand",
                  "elder": "Elder Wand", "ron_ash": "Ron's Ash Wand", "ron_willow": "Ron's Willow Wand"}
    for key, spec in model_groups["wands"].items():
        item = "wand" if key == "default" else "wand_" + key
        model = assets.simple("arcana:item/wands/" + key)
        if key in NATIVE_WAND_OVERRIDES:
            assets.retained_models.add(model["model"])  # keep legacy artwork available to existing decorations/packs
            for path, data in make_default_wand.resources().items():
                assets.put(path, data)
            model["model"] = NATIVE_WAND_OVERRIDES[key]
        assets.item(item, model)
        if key != "default":
            rows.append(("wand", item, key))
        label(zh, en, item_name + item, spec["name"], wand_names.get(key, title(key) + "'s Wand"))
        for field, label_zh, label_en in [("origin", "来源", "Origin"), ("wood", "杖木", "Wood"), ("length", "杖长", "Length"), ("core", "杖芯", "Core")]:
            label(zh, en, item_name + item + "." + field, f"{label_zh}：{spec[field]}", f"{label_en}: {spec[field]}")
    for key in model_groups["spells"]:
        spec = spell_definitions[key]
        item = "scroll_" + key
        assets.item(item, assets.simple("arcana:item/spells/" + key))
        rows.append(("scroll", item, key))
        label(zh, en, item_name + item, "技能卷轴 · " + spec["name"], title(key) + " Scroll")
        label(zh, en, item_name + item + ".description", spec["description"], "Use to learn " + title(key) + ".")
    pieces = {"hat": "帽子", "robe": "长袍", "trousers": "长裤", "boots": "靴子"}
    for house, spec in gear["houses"].items():
        equipment_path = f"assets/arcana/equipment/house_{house}.json"
        equipment = assets.pack_json(equipment_path)
        for layer, definitions in equipment["layers"].items():
            for entry in definitions:
                ns, tp = identifier(entry["texture"])
                png_source = f"assets/{ns}/textures/entity/equipment/{layer}/{tp}.png"
                entry["texture"] = f"arcana:legacy/{tp}"
                assets.put(f"assets/arcana/textures/entity/equipment/{layer}/legacy/{tp}.png", assets.pack_bytes(png_source))
        assets.emit(equipment_path, equipment)
        for piece, piece_zh in pieces.items():
            item = house + "_" + piece
            model = assets.simple("arcana:item/gear/" + item)
            if piece == "hat":
                model = {"type": "minecraft:select", "property": "minecraft:display_context", "fallback": model,
                         "cases": [{"when": ["head", "fixed"], "model": assets.simple("arcana:item/gear/" + item + "_worn")}]}
            assets.item(item, model)
            rows.append(("uniform", item, house, piece))
            label(zh, en, item_name + item, spec["name"] + " · " + piece_zh, title(house) + " " + title(piece))
    for category, group in (("broom", gear["brooms"]), ("gear", gear["utility"])):
        for item, spec in group.items():
            if item == "broom_rack":
                continue  # handled by native BlockItem; also shown in the primary tab
            assets.item(item, assets.simple("arcana:item/gear/" + item))
            rows.append((category, item, spec.get("speed", "")))
            label(zh, en, item_name + item, spec["name"], title(item))
    ui_labels = {"divider": "分隔板", "empty-preset": "空预设", "next-preset": "下一预设", "previous-library": "上一技能页",
                 "next-library": "下一技能页", "library-index": "技能书", "spell-fallback": "未知技能", "empty-cast": "空技能槽"}
    for key, spec in model_groups["ui"].items():
        item = "library_" + key.replace("-", "_")
        ref = "minecraft:item/stick" if key == "empty-cast" else "arcana:item/ui/" + key
        assets.item(item, assets.simple(ref))
        rows.append(("library", item, ""))
        label(zh, en, item_name + item, ui_labels[key], title(key))
    emit_rows(assets, "items", "type\tid\tdetail\toptional slot", rows)
    print(f"Items: {len(model_groups['wands'])} wands, {len(model_groups['spells'])} scrolls, "
          f"{len(gear['houses']) * 4} uniform pieces, {len(gear['brooms'])} brooms, {len(gear['utility'])} gear, "
          f"{len(model_groups['ui'])} item-library props")


def emit_rows(assets, name, header, rows):
    data = f"# {header}\n" + "".join("\t".join(str(cell) for cell in row) + "\n" for row in rows)
    assets.put(f"data/arcana/native_catalog/{name}.tsv", data.encode("utf-8"))


def variants(root):
    if isinstance(root, dict):
        if "model" in root and isinstance(root["model"], str):
            yield root["model"]
        elif "apply" in root:
            yield from variants(root["apply"])
        else:
            for value in root.values():
                yield from variants(value)
    elif isinstance(root, list):
        for value in root:
            yield from variants(value)


def floo_geometry(assets, key):
    asset = assets.pack_json(asset_path(key, "items", "json"))["model"]
    if asset.get("type") in {"minecraft:model", "model"}:
        ns, path = identifier(asset["model"])
        return f"{ns}:{path}"
    if asset.get("type") in {"minecraft:empty", "empty"}:
        return None
    raise ValueError("unsupported legacy item-model dispatch " + str(asset.get("type")))


def candidates(assets, source, world, verified):
    known_chunks = set()
    for name in ("hub-decor-chunks.tsv", "hub-decor-item-chunks.tsv"):
        known_chunks.update(tuple(map(int, row)) for row in legacy_rows(source / name))
    world_blocks, world_items = legacy_world.scan(world, known_chunks, assets.problem)
    sources = defaultdict(set)

    def add(ref, why):
        ns, path = identifier(ref)
        sources[f"{ns}:{path}"].add(why)

    def add_floo(ref, why):
        try:
            if ref.startswith(("arcana:floo/npc/", "arcana:floo/creatures/", "arcana:floo/rr/")):
                return
            if model := floo_geometry(assets, ref):
                add(model, why)
        except (ValueError, KeyError, TypeError) as error:
            assets.problem("legacy item definition", ref, error)

    worlds = defaultdict(dict)
    for (state, properties), count in world_blocks.items():
        worlds[state][properties] = count
    for state in sorted(set(worlds) | {"minecraft:" + name for name in LEGACY_FURNITURE}):
        path = asset_path(state, "blockstates", "json")
        if path not in assets.entries:
            if state in worlds:
                assets.problem("BlockDisplay", state, "no legacy blockstate asset; no distinct custom replacement")
            continue
        definitions = assets.pack_json(path)
        for ref in variants(definitions):
            if ref.removeprefix("minecraft:").startswith("custom/"):
                add(ref, f"blockstate:{state}")
        observed = Counter()
        for pairs, count in worlds[state].items():
            settings = dict(pairs)
            for variant, value in definitions.get("variants", {}).items():
                predicates = [part.split("=", 1) for part in variant.split(",") if "=" in part]
                if all(settings.get(name) in expected.split("|") for name, expected in predicates):
                    observed.update({ref: count for ref in set(variants(value))})
        for ref, count in observed.items():
            if ref.removeprefix("minecraft:").startswith("custom/"):
                add(ref, f"world_block:{state}({count})")
    for key, count in sorted(world_items.items()):
        add_floo(key, f"world_item:{count}")
    verified_sites = defaultdict(set)
    for x, y, z, branch, model_id, raw, key in legacy_rows(verified):
        if not raw.startswith(("npc/", "creatures/", "rr/")):
            verified_sites[(raw, key)].add((x, y, z))
    for (raw, key), sites in sorted(verified_sites.items()):
        sample = "/".join(",".join(map(str, point)) for point in sorted(sites, key=lambda p: tuple(map(int, p)))[:5])
        evidence = f"verified_spawner:{len(sites)}@{sample}"
        add("minecraft:" + raw, evidence)
        add_floo(key, evidence)
    for name in ("hub-decor-items.tsv", "hub-decor-profiles.tsv"):
        for row in legacy_rows(source / name):
            raw = row[2] if name == "hub-decor-items.tsv" else row[-1]
            if raw.startswith(("custom/", "gameplay_element/")):
                add_floo("arcana:floo/" + raw, "legacy_profile")
    direct = "assets/minecraft/models/custom/"
    floo = "assets/arcana/items/floo/"
    for path in sorted(assets.entries):
        if path.startswith(direct) and path.endswith(".json"):
            add("minecraft:custom/" + path[len(direct):-5], "legacy_custom")
        elif path.startswith((floo + "custom/", floo + "gameplay_element/")) and path.endswith(".json"):
            add_floo("arcana:" + path[len("assets/arcana/items/"):-5], "legacy_floo")
    add("arcana:item/gear/broom_rack", "legacy_gear")
    print(f"Sources: {len(sources)} decor geometries, {len(verified_sites)} verified spawner model pairs "
          f"from {len(set.union(set(), *verified_sites.values()))} distinct coordinates")
    return sources


def rotated_box(element):
    points = list(product(*zip(element["from"], element["to"])))
    if rotation := element.get("rotation"):
        pivot = rotation.get("origin", [8, 8, 8])
        angles = [rotation.get(axis, 0) for axis in "xyz"]
        if rotation.get("axis") in ("x", "y", "z"):
            angles["xyz".index(rotation["axis"])] = rotation.get("angle", 0)
        for axis, degrees in reversed(tuple(enumerate(angles))):
            if not degrees:
                continue
            theta = math.radians(degrees)
            cosine, sine = math.cos(theta), math.sin(theta)
            a, b = (axis + 1) % 3, (axis + 2) % 3
            scale = 1 / abs(cosine) if rotation.get("rescale") and abs(cosine) > 0.7 else 1
            updated = []
            for point in points:
                x, y = point[a] - pivot[a], point[b] - pivot[b]
                vec = list(point)
                vec[a] = pivot[a] + scale * (x * cosine - y * sine)
                vec[b] = pivot[b] + scale * (x * sine + y * cosine)
                updated.append(vec)
            points = updated
    cols = list(zip(*points))
    return tuple(min(v) for v in cols) + tuple(max(v) for v in cols)


def bounds(boxes):
    return tuple(min(box[k] for box in boxes) for k in range(3)) + tuple(max(box[k] for box in boxes) for k in range(3, 6))


def shape_boxes(elements, solid):
    boxes = [rotated_box(e) for e in elements]
    def clipped(box, outline=False):
        values = []
        for low, high in zip(box[:3], box[3:]):
            if high < -0.125 or low > 16.125:
                return None
            if outline and high - low < 1:
                low, high = (low + high) / 2 - 0.5, (low + high) / 2 + 0.5
            values.append((max(0, min(16, math.floor(low * 4) / 4)), max(0, min(16, math.ceil(high * 4) / 4))))
        if any(b - a < 0.25 for a, b in values):
            return None
        return tuple(a for a, b in values) + tuple(b for a, b in values)
    outline = [clipped(bounds(boxes), True) or (5, 0, 5, 11, 6, 11)]
    collision = []
    if solid:
        raw = sorted(set(filter(None, (clipped(box) for box in boxes))),
                     key=lambda box: (-math.prod(box[k + 3] - box[k] for k in range(3)), box))
        for box in raw:
            if min(box[k + 3] - box[k] for k in range(3)) < .45:
                continue
            if not any(all(parent[k] <= box[k] and parent[k + 3] >= box[k + 3] for k in range(3)) for parent in collision):
                collision.append(box)
                if len(collision) >= 8:
                    break
        if not collision:
            collision = outline
    return encode_boxes(outline), encode_boxes(collision)


def encode_boxes(boxes):
    return ";".join(",".join(f"{v:g}" for v in box) for box in boxes)


def decor_model(assets, ref, model_id, key, wall):
    resolved = assets.resolved(model_id)
    elements = resolved.get("elements", [])
    if not elements:
        # A flat legacy item can still be a placeable wall panel, using both faces.
        if "layer0" not in resolved.get("textures", {}):
            raise ValueError("not a placeable cuboid or textured flat model")
        placed = f"arcana:legacy/placed/{key}"
        z = 15.5 if wall else 8
        elements = [{"from": [2, 2, z], "to": [14, 14, z + .125], "faces": {
            "north": {"texture": "#surface"}, "south": {"texture": "#surface"}}}]
        textures = resolved["textures"]
        surface = assets.block_material(resolve_slot("#layer0", textures))
        assets.models[placed] = {"ambientocclusion": False, "textures": {"surface": surface, "particle": "#surface"}, "elements": elements}
        assets.adapted["flat assets converted into placeable panels"] += 1
        return placed, elements
    textures = resolved["textures"]
    overrides = {}
    # Shadow inherited item-atlas slots for placed blocks without changing item-only models.
    for slot, material in textures.items():
        supported = assets.block_material(material)
        if supported != material:
            overrides[slot] = supported
    for element in elements:
        for face in element["faces"].values():
            resolve_slot(face["texture"], textures)
    # Old displays don't need an explicit particle sprite, but native broken blocks do.
    try:
        resolve_slot("#particle", textures)
    except ValueError:
        first_face = next(iter(elements[0]["faces"].values()))
        overrides["particle"] = first_face["texture"]
    if overrides:
        placed = f"arcana:legacy/placed/{key}"
        assets.models[placed] = {"parent": model_id, "textures": overrides}
        return placed, elements
    return model_id, elements


def resolve_slot(slot, textures):
    visited = set()
    while isinstance(slot, str) and slot.startswith("#"):
        key = slot[1:]
        if key in visited or key not in textures:
            raise ValueError(f"unresolved model texture slot #{key}")
        visited.add(key)
        slot = textures[key]
    if not isinstance(slot, (str, dict)):
        raise ValueError(f"invalid texture {slot!r}")
    return slot


def priority(candidate):
    ref, sources = candidate
    raw = ref.split(":", 1)[1].removeprefix("custom/")
    if raw in CORE_DECOR:
        return (0, CORE_DECOR.index(raw), ref)
    if any(name.startswith(("verified_spawner", "world_item", "blockstate")) for name in sources):
        return (1, 0, ref)
    return (2, 0, ref)


def catalog_decor(assets, source, world, verified, zh, en):
    rows = []
    seen = {}
    used_ids = set()
    for ref, evidence in sorted(candidates(assets, source, world, verified).items(), key=priority):
        ns, path = identifier(ref)
        raw = path.removeprefix("custom/")
        key = "broom_rack" if path == "item/gear/broom_rack" else "decor/" + raw
        if key in used_ids:
            updated = "decor/" + ns + "/" + path
            if updated in used_ids:
                assets.problem("decor", ref, f"native ID collision {updated}")
                continue
            key = updated
        wall = bool(WALL.search(raw)) and "direction_signs" not in raw
        solid = bool(SOLID.search(raw))
        try:
            model_id = assets.import_model(ref)
            placed_id, elements = decor_model(assets, ref, model_id, key, wall)
            appearance = assets.resolved(placed_id)
            # Ignore display transforms and unused texture aliases when grouping
            # equivalent scenery. Store aliases on the one persistent block ID.
            visual = deepcopy(elements)
            strip_comments(visual)
            for element in visual:
                for face in element["faces"].values():
                    face["texture"] = resolve_slot(face["texture"], appearance["textures"])
            digest = hashlib.sha256(canonical((visual, appearance.get("ambientocclusion", True)))).digest()
            if digest in seen:
                row = seen[digest]
                row[4].add(ref)
                row[5].update(evidence)
                continue
            outline, collision = shape_boxes(elements, solid)
        except (TypeError, ValueError, KeyError, AttributeError) as error:
            assets.problem("decor", ref, error)
            continue
        native_name = "block.arcana." + key.replace("/", ".")
        name = raw.split("/")[-1]
        category = next((CATEGORY_NAMES[part] for part in reversed(raw.split("/")[:-1]) if part in CATEGORY_NAMES), "装饰")
        label(zh, en, native_name, KNOWN_DECOR.get(name, category + " · " + title(name)), title(name))
        assets.emit(f"assets/arcana/blockstates/{key}.json", {"variants": {
            "facing=" + state: {"model": placed_id, **({"y": angle} if angle else {})}
            for state, angle in zip(("north", "east", "south", "west"), (0, 90, 180, 270))}})
        if key == "broom_rack":
            item_model = model_id
        else:
            # Fit large scenery on the inventory icon without changing placed size.
            box = bounds([rotated_box(element) for element in elements])
            d = max(16, *(box[k + 3] - box[k] for k in range(3)))
            scale = round(min(.68, 13 / d), 5)
            item_model = "arcana:legacy/icon/" + key
            assets.models[item_model] = {"parent": placed_id, "gui_light": "side", "display": {
                "gui": {"rotation": [25, 225, 0], "scale": [scale] * 3},
                "ground": {"translation": [0, 3, 0], "scale": [.3] * 3},
                "fixed": {"scale": [.5] * 3},
                "thirdperson_righthand": {"rotation": [0, 45, 0], "translation": [0, 2.5, 0], "scale": [.35] * 3},
                "firstperson_righthand": {"rotation": [0, 45, 0], "scale": [.35] * 3}}}
        assets.item(key, {"type": "minecraft:model", "model": item_model})
        assets.emit(f"data/arcana/loot_table/blocks/{key}.json", {"type": "minecraft:block", "pools": [{
            "rolls": 1, "conditions": [{"condition": "minecraft:survives_explosion"}],
            "entries": [{"type": "minecraft:item", "name": "arcana:" + key}]}]})
        row = [key, "wall" if wall else "wood" if solid else "prop", outline, collision, {ref}, set(evidence)]
        seen[digest] = row
        used_ids.add(key)
        rows.append(row)
    emit_rows(assets, "decorations", "id\tprofile\toutline\tcollision\tlegacy models\tprovenance", (
        (*row[:4], ",".join(sorted(row[4])), ";".join(sorted(row[5]))) for row in rows))
    print(f"Decorations: {len(rows)} persisted block/item pairs; {sum(len(row[4])-1 for row in rows)} identical geometry aliases; "
          f"{sum(bool(row[3]) for row in rows)} solid collision profiles")


def allowed(path):
    parsed = PurePosixPath(path)
    return (not parsed.is_absolute() and all(piece not in {".", ".."} for piece in parsed.parts)
            and (path.startswith("assets/arcana/") or path.startswith("data/arcana/")))


def sync(assets, out, check):
    manifest = out / MANIFEST
    old = set(manifest.read_text(encoding="utf-8").splitlines()) if manifest.is_file() else set()
    if not all(allowed(path) for path in old | set(assets.files)):
        raise ValueError("refusing path outside the Arcana namespace")
    assets.put(MANIFEST, "".join(path + "\n" for path in sorted(assets.files)).encode("utf-8"))
    changed = []
    root = out.resolve()
    for path in sorted(old | set(assets.files)):
        target = out / path
        if not target.resolve().is_relative_to(root):
            raise ValueError(f"refusing symlink outside {root}: {path}")
        wanted = assets.files.get(path)
        current = target.read_bytes() if target.is_file() else None
        if current != wanted:
            changed.append(path)
            if not check:
                if wanted is None:
                    target.unlink(missing_ok=True)
                else:
                    if current is not None and path not in old and path != MANIFEST:
                        raise ValueError(f"refusing to overwrite an existing unowned file: {path}")
                    target.parent.mkdir(parents=True, exist_ok=True)
                    target.write_bytes(wanted)
    if check and changed:
        print("Out of date: " + ", ".join(changed[:12]))
        raise SystemExit(1)
    print(f"{len(assets.files)} owned resources; {len(changed)} {'mismatches' if check else 'writes or removals'}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--legacy", type=Path, default=HERE.parent / "arcana")
    parser.add_argument("--pack", type=Path, help="defaults to <legacy>/build/Arcana-Resources-1.13.3.zip")
    parser.add_argument("--world", type=Path, default=HERE.parent / "paper/world", help="read-only saved Paper world")
    parser.add_argument("--vanilla-client-jar", type=Path,
                        default=Path.home() / ".gradle/caches/fabric-loom/26.3/minecraft-client.jar")
    parser.add_argument("--out", type=Path, default=HERE / "src/main/resources")
    parser.add_argument("--check", action="store_true", help="validate existing output without changing files")
    args = parser.parse_args()
    source = args.legacy / "src/main/resources"
    with ZipFile(args.pack or args.legacy / "build/Arcana-Resources-1.13.3.zip") as pack, ZipFile(args.vanilla_client_jar) as vanilla:
        assets = Assets(pack, vanilla)
        zh, en = {}, {}
        for key, chinese, english in [
            ("itemGroup.arcana.items", "Arcana", "Arcana"), ("itemGroup.arcana.decorations", "Arcana 装饰", "Arcana Decorations"),
            ("message.arcana.scroll.learned", "已通过 %s 学会技能。", "Learned a spell from %s."),
            ("message.arcana.scroll.unlearned", "无法学习这个技能；卷轴未消耗。", "Cannot learn this spell. The scroll was not consumed."),
            ("entity.arcana.training_dummy", "训练假人", "Training Dummy"),
            ("item.arcana.training_dummy_spawn_egg", "训练假人刷怪蛋", "Training Dummy Spawn Egg"),
            ("item.arcana.spellbook", "奥术法术书", "Arcana Spellbook"),
            ("commands.arcana.pages.set", "已将 %s 的法术书备用页数设为 %s（当前生效：%s）。",
             "%s's spellbook fallback is now %s pages (effective: %s)."),
        ]:
            label(zh, en, key, chinese, english)
        catalog_items(assets, source, zh, en)
        catalog_decor(assets, source, args.world, args.legacy / "build/hub-decor-spawners-verified.tsv", zh, en)
        assets.emit("assets/arcana/lang/zh_cn.json", zh)
        assets.emit("assets/arcana/lang/en_us.json", en)
        assets.flush_closure()
        for change, count in sorted(assets.adapted.items()):
            print(f"Adapted: {count} {change}")
        print(f"Unresolved source entries: {len(assets.failures)}")
        for kind, ref, reason in sorted(assets.failures):
            print(f"  {kind}\t{ref}\t{reason}")
        sync(assets, args.out, args.check)


if __name__ == "__main__":
    main()
