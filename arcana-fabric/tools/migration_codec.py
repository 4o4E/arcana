"""Lossless typed NBT and checked Anvil I/O for the offline world migration."""

import os
import re
import struct
import tempfile
import zlib
from dataclasses import dataclass

from legacy_world import Nbt as NbtReader

SECTOR = 4096
HEADER = 2 * SECTOR
LIMIT = 32 * 1024 * 1024
REGION = re.compile(r"r\.(-?\d+)\.(-?\d+)\.mca\Z")
FORMATS = {1: '>b', 2: '>h', 3: '>i', 4: '>q', 5: '>f', 6: '>d'}
ARRAY_WIDTH = {7: 1, 11: 4, 12: 8}


def decode_mutf(raw):
    if raw.isascii():
        return raw.decode('ascii')
    # Java writes UTF-16 code units separately, including surrogate pairs.
    value = raw.replace(b'\xc0\x80', b'\0').decode('utf-8', 'surrogatepass')
    return value.encode('utf-16-be', 'surrogatepass').decode('utf-16-be', 'surrogatepass')


def encode_mutf(text):
    if text.isascii() and '\0' not in text:
        return text.encode('ascii')
    utf16 = text.encode('utf-16-be', 'surrogatepass')
    return ''.join(chr(unit) for (unit,) in struct.iter_unpack('>H', utf16)).encode(
        'utf-8', 'surrogatepass').replace(b'\0', b'\xc0\x80')


@dataclass(slots=True)
class Tag:
    kind: int
    data: object

    def value(self):
        if self.kind in FORMATS:
            return struct.unpack(FORMATS[self.kind], self.data)[0]
        if self.kind == 8:
            return decode_mutf(self.data)
        if self.kind == 11:
            return tuple(n for (n,) in struct.iter_unpack('>i', self.data))
        return self.data


def string(value):
    return Tag(8, encode_mutf(value))


def number(value, kind=3):
    return Tag(kind, struct.pack(FORMATS[kind], value))


def compound(data=None):
    return Tag(10, {} if data is None else data)


class Nbt(NbtReader):
    def raw_text(self):
        return bytes(self.take(self.unpack('>H')))

    def value(self, kind, depth=0):
        if depth > 64:
            raise ValueError('excessive NBT nesting')
        if kind in FORMATS:
            return Tag(kind, bytes(self.take(struct.calcsize(FORMATS[kind]))))
        if kind in ARRAY_WIDTH:
            return Tag(kind, bytes(self.take(self.unpack('>i') * ARRAY_WIDTH[kind])))
        if kind == 8:
            return Tag(kind, self.raw_text())
        if kind == 9:
            element, size = self.unpack('>B'), self.unpack('>i')
            if element > 12 or size < 0 or size > min(2_000_000, len(self.data) - self.i) or (size and not element):
                raise ValueError('invalid NBT list type or length')
            return Tag(kind, (element, [self.value(element, depth + 1) for _ in range(size)]))
        if kind == 10:
            result = {}
            while tag_kind := self.unpack('>B'):
                key = self.raw_text()
                if key in result:
                    raise ValueError(f'duplicate NBT key {key!r}')
                result[key] = self.value(tag_kind, depth + 1)
            return Tag(kind, result)
        raise ValueError(f'unknown NBT tag {kind}')

    def root(self):
        if self.unpack('>B') != 10:
            raise ValueError('NBT root is not a compound')
        name, value = self.raw_text(), self.value(10)
        if self.i != len(self.data):
            raise ValueError('trailing bytes after NBT root')
        return name, value


def encode_nbt(root):
    output = bytearray(b'\x0a')

    def text(raw):
        output.extend(struct.pack('>H', len(raw)))
        output.extend(raw)

    def write(tag):
        kind, data = tag.kind, tag.data
        if kind in FORMATS:
            output.extend(data)
        elif kind in ARRAY_WIDTH:
            output.extend(struct.pack('>i', len(data) // ARRAY_WIDTH[kind]))
            output.extend(data)
        elif kind == 8:
            text(data)
        elif kind == 9:
            element, values = data
            output.extend(struct.pack('>Bi', element, len(values)))
            for item in values:
                if item.kind != element:
                    raise ValueError('heterogeneous NBT list')
                write(item)
        elif kind == 10:
            for key, item in data.items():
                output.append(item.kind)
                text(key)
                write(item)
            output.append(0)
        else:
            raise ValueError(f'cannot write NBT tag {kind}')

    text(root[0])
    write(root[1])
    return bytes(output)


@dataclass(slots=True)
class Chunk:
    slot: int
    position: tuple
    compression: int
    sectors: bytes

    @property
    def external(self):
        return bool(self.compression & 128)

    def payload(self, region):
        size = struct.unpack_from('>I', self.sectors)[0]
        method = self.compression & 127
        if self.external:
            external = region.with_name(f'c.{self.position[0]}.{self.position[1]}.mcc')
            with external.open('rb') as stream:
                payload = stream.read(LIMIT + 1)
        else:
            payload = self.sectors[5:4 + size]
        if len(payload) > LIMIT:
            raise ValueError('oversized Anvil payload')
        if method == 3:
            return payload
        if method not in (1, 2):
            raise ValueError(f'unsupported Anvil compression {method}')
        decoder = zlib.decompressobj(31 if method == 1 else zlib.MAX_WBITS)
        result = decoder.decompress(payload, LIMIT + 1)
        if len(result) > LIMIT or not decoder.eof or decoder.unused_data or decoder.unconsumed_tail:
            raise ValueError('truncated, trailing or oversized compressed Anvil payload')
        return result


def crc(data):
    return f'{zlib.crc32(data):08x}'


class Region:
    def __init__(self, path, *, staged=None, raw=None):
        self.path = path
        self.data = (staged or path).read_bytes() if raw is None else raw
        self.chunks = {}
        self.errors = []
        match = REGION.fullmatch(path.name)
        if match is None:
            raise ValueError('invalid region name')
        rx, rz = map(int, match.groups())
        if not self.data:
            return  # The live save has legitimate zero-byte, unallocated regions.
        if len(self.data) < HEADER:
            raise ValueError(f'truncated Anvil header: {len(self.data)} bytes')
        # Some imported Anvil files end after the last payload, before sector padding.
        # Permit only missing padding in the physical final sector; validate the payload
        # against actual bytes before padding the in-memory allocation.
        available_sectors = (len(self.data) + SECTOR - 1) // SECTOR
        occupied = {0, 1}
        for slot, (location,) in enumerate(struct.iter_unpack('>I', self.data[:SECTOR])):
            if location == 0:
                continue
            offset, count = location >> 8, location & 255
            position = rx * 32 + slot % 32, rz * 32 + slot // 32
            try:
                if offset < 2 or count == 0 or offset + count > available_sectors:
                    raise ValueError('location outside region or reserved header')
                sectors = set(range(offset, offset + count))
                if sectors & occupied:
                    raise ValueError('overlapping chunk sectors')
                occupied.update(sectors)
                data = self.data[offset * SECTOR:(offset + count) * SECTOR]
                if len(data) < 5:
                    raise ValueError('truncated chunk header')
                length, method = struct.unpack_from('>IB', data)
                if not 1 <= length <= len(data) - 4 or (method & 128 and length != 1):
                    raise ValueError('invalid or truncated chunk length or external stub')
                self.chunks[slot] = Chunk(slot, position, method, data.ljust(count * SECTOR, b'\0'))
            except ValueError as error:
                self.errors.append((position, str(error)))

    def rebuild(self, changed):
        if self.errors or not changed or changed.keys() - self.chunks.keys():
            raise ValueError('cannot rebuild invalid, unchanged or unknown Anvil slots')
        result = bytearray(HEADER)
        result[SECTOR:HEADER] = self.data[SECTOR:HEADER]
        for slot, chunk in self.chunks.items():
            sectors = chunk.sectors
            if slot in changed:
                if chunk.external:
                    raise ValueError(f'changed external chunk {chunk.position} cannot be atomically rebuilt')
                payload = changed[slot]
                if chunk.compression in (1, 2):
                    encoder = zlib.compressobj(wbits=31 if chunk.compression == 1 else zlib.MAX_WBITS)
                    payload = encoder.compress(payload) + encoder.flush()
                elif chunk.compression != 3:
                    raise ValueError(f'unsupported changed compression {chunk.compression}')
                sectors = struct.pack('>IB', len(payload) + 1, chunk.compression) + payload
                sectors += bytes(-len(sectors) % SECTOR)
            offset, count = len(result) // SECTOR, len(sectors) // SECTOR
            if offset >= 1 << 24 or count > 255:
                raise ValueError('replacement exceeds inline Anvil allocation')
            struct.pack_into('>I', result, slot * 4, (offset << 8) | count)
            result.extend(sectors)
        return bytes(result)

    def stage(self, changed):
        result = self.rebuild(changed)
        temp = tempfile.NamedTemporaryFile(dir=self.path.parent, delete=False, prefix='.arcana-migration-')
        try:
            with temp:
                temp.write(result)
                temp.flush()
                os.fsync(temp.fileno())
            return temp.name, crc(self.data), crc(result)
        except BaseException:
            os.unlink(temp.name)
            raise

    def verify_replacement(self, after, changed):
        if after.errors or self.chunks.keys() != after.chunks.keys():
            raise ValueError('rebuilt Anvil chunk locations do not match')
        if self.data[SECTOR:HEADER] != after.data[SECTOR:HEADER]:
            raise ValueError('rebuilt Anvil timestamps do not match')
        for slot, previous in self.chunks.items():
            current = after.chunks[slot]
            if current.compression != previous.compression:
                raise ValueError(f'compression changed at {current.position}')
            if slot in changed:
                if current.payload(after.path) != changed[slot]:
                    raise ValueError(f'changed chunk verification failed at {current.position}')
            elif current.sectors != previous.sectors:
                raise ValueError(f'unchanged chunk bytes differ at {current.position}')
