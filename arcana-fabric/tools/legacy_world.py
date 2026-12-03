"""Read decoration provenance from saved Anvil entity chunks without loading Minecraft."""

import struct
import zlib
from collections import Counter


class Nbt:
    def __init__(self, data):
        self.data = memoryview(data)
        self.i = 0

    def take(self, n):
        if n < 0 or self.i + n > len(self.data):
            raise ValueError("truncated or invalid NBT")
        previous = self.i
        self.i += n
        return self.data[previous:self.i]

    def unpack(self, fmt):
        return struct.unpack(fmt, self.take(struct.calcsize(fmt)))[0]

    def text(self):
        # The relevant keys and resource IDs are ASCII. Replacement is only needed for
        # Java's modified-UTF-8 in unrelated names/lore and cannot create matching IDs.
        return bytes(self.take(self.unpack(">H"))).decode("utf-8", errors="replace")

    def value(self, kind, depth=0):
        if depth > 64:
            raise ValueError("excessive NBT nesting")
        if kind in (1, 2, 3, 4, 5, 6):
            return self.unpack((None, ">b", ">h", ">i", ">q", ">f", ">d")[kind])
        if kind in (7, 11, 12):
            self.take(self.unpack(">i") * {7: 1, 11: 4, 12: 8}[kind])
            return None
        if kind == 8:
            return self.text()
        if kind == 9:
            tag_type, size = self.unpack(">B"), self.unpack(">i")
            if size < 0 or size > min(1_000_000, len(self.data) - self.i):
                raise ValueError("invalid NBT list length")
            return [self.value(tag_type, depth + 1) for _ in range(size)]
        if kind == 10:
            value = {}
            while tag_type := self.unpack(">B"):
                key = self.text()
                value[key] = self.value(tag_type, depth + 1)
            return value
        raise ValueError(f"unknown NBT tag {kind}")

    def root(self):
        if self.unpack(">B") != 10:
            raise ValueError("NBT root is not a compound")
        self.text()
        return self.value(10)


def chunks(region, problem):
    _, rx, rz, _ = region.name.split(".")
    with region.open("rb") as stream:
        header = stream.read(4096)
        if not header:
            return
        if len(header) != 4096:
            problem("region", region.name, "truncated Anvil header")
            return
        for i, (location,) in enumerate(struct.iter_unpack(">I", header)):
            sector, length = location >> 8, location & 255
            if sector < 2 or not length:
                continue
            cx, cz = int(rx) * 32 + i % 32, int(rz) * 32 + i // 32
            try:
                stream.seek(sector * 4096)
                size, compression = struct.unpack(">IB", stream.read(5))
                if not 1 <= size <= length * 4096 - 4:
                    raise ValueError("invalid chunk size")
                if compression & 128:
                    external = region.with_name(f"c.{cx}.{cz}.mcc")
                    if external.stat().st_size > 16 * 1024 * 1024:
                        raise ValueError("external chunk exceeds size limit")
                    payload = external.read_bytes()
                    compression &= 127
                else:
                    payload = stream.read(size - 1)
                if compression in (1, 2):
                    decoder = zlib.decompressobj(31 if compression == 1 else zlib.MAX_WBITS)
                    payload = decoder.decompress(payload, 16 * 1024 * 1024)
                    if not decoder.eof:
                        raise ValueError("invalid or oversized compressed chunk")
                elif compression != 3:
                    raise ValueError(f"unsupported Anvil compression {compression}")
                # Read full NBT only in entity chunks with one of the Arcana display markers.
                if not any(tag in payload for tag in (b"arcana_hub_display", b"arcana_floo_block", b"arcana_floo_item", b"arcana:floo_decor_source")):
                    continue
                yield (cx, cz), Nbt(payload).root().get("Entities", [])
            except (OSError, ValueError, struct.error, zlib.error) as error:
                problem("chunk", f"{region.name}:{cx},{cz}", str(error))


def all_entities(entities):
    for entity in entities:
        yield entity
        yield from all_entities(entity.get("Passengers", []))


def scan(world, known_chunks, problem):
    blocks, items = Counter(), Counter()
    if world.is_dir():
        directories = sorted(world.glob("dimensions/**/entities"))
        if (world / "entities").is_dir():
            directories.insert(0, world / "entities")
    else:
        directories = []
    if not directories:
        problem("world", world.name, "no existing entity regions")
    marked_chunks = 0
    for directory in directories:
        for region in sorted(directory.glob("r.*.*.mca")):
            for position, entities in chunks(region, problem):
                if position in known_chunks and directory.parent.name == "witchcraft_and_wizardry":
                    marked_chunks += 1
                for entity in all_entities(entities):
                    tags = entity.get("Tags", ())
                    persistent = entity.get("BukkitValues", entity.get("PublicBukkitValues", {}))
                    if entity.get("id") == "minecraft:block_display" and (
                        "arcana_hub_display" in tags or "arcana_floo_block" in tags or "arcana:hub_furniture_original" in persistent
                    ):
                        state = entity.get("block_state", {})
                        if isinstance(state, str):
                            name, _, settings = state.partition("[")
                            properties = dict(value.split("=", 1) for value in settings.removesuffix("]").split(",") if "=" in value)
                        else:
                            name = state.get("Name", state.get("name", state.get("id")))
                            properties = state.get("Properties", state.get("properties", {}))
                        if name:
                            blocks[(name, tuple(sorted(properties.items())))] += 1
                        else:
                            problem("BlockDisplay", str(position), "missing saved block_state identifier")
                    if entity.get("id") == "minecraft:item_display" and (
                        "arcana_floo_item" in tags or "arcana:floo_decor_source" in persistent
                    ):
                        stack = entity.get("item", {})
                        model = stack.get("components", {}).get("minecraft:item_model")
                        if model and model.startswith("arcana:floo/"):
                            items[model] += 1
                        else:
                            problem("ItemDisplay", str(position), "missing arcana:floo item-model component")
    print(f"World: {sum(blocks.values())} tagged BlockDisplays ({len(blocks)} states), "
          f"{sum(items.values())} tagged ItemDisplays ({len(items)} models), {marked_chunks} old listed chunks with markers")
    return blocks, items
