"""Generate the wood-grain training dummy skin and spawn-egg sprite."""
import math
import random
import struct
import zlib
from pathlib import Path

ASSETS = Path(__file__).resolve().parents[1] / 'src/main/resources/assets/arcana'


def png(path, width, height, pixels):
    def chunk(kind, body):
        return struct.pack('>I', len(body)) + kind + body + struct.pack('>I', zlib.crc32(kind + body))

    pixels = [bytes(pixel) for pixel in pixels]
    rows = b''.join(b'\0' + b''.join(pixels[y:y + width]) for y in range(0, width * height, width))
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(b'\x89PNG\r\n\x1a\n' + chunk(b'IHDR', struct.pack('>IIBBBBB', width, height, 8, 6, 0, 0, 0))
                     + chunk(b'IDAT', zlib.compress(rows)) + chunk(b'IEND', b''))


def wood():
    rng = random.Random(36)
    bark = ((89, 49, 28), (109, 67, 36), (134, 83, 48), (76, 43, 27), (117, 68, 37))
    texture = []
    for y in range(64):
        for x in range(64):
            drift = int(1.2 * math.sin(y / 5 + x / 12))
            r, g, b = bark[(x + drift) % len(bark)]
            k = rng.randint(-8, 8)
            texture.append((r + k, g + k, b + k, 255))

    def pixel(x, y, color):
        texture[y * 64 + x] = color

    for x in range(7, 15):
        for y in range(7):
            ring = int(1.7 * math.hypot(x - 10.5, y - 3.3)) % 3
            pixel(x, y, ((203, 152, 90), (174, 119, 63), (215, 167, 105))[ring] + (255,))
    for x in (9, 12):
        pixel(x, 9, (48, 25, 19, 255))
        pixel(x, 10, (225, 165, 68, 255))
    for x in (10, 11):
        pixel(x, 12, (65, 35, 21, 255))
    for x in range(5, 12):
        for y in (24, 30):
            pixel(x, y, (79, 53, 36, 255))
    for x, y in ((7, 27), (8, 26), (9, 27), (8, 28)):
        pixel(x, y, (195, 149, 73, 255))
    return texture


def egg():
    pixels = []
    for y in range(16):
        for x in range(16):
            ellipse = ((x - 7.5) / (5.1 + (y - 8) * .18)) ** 2 + ((y - 8) / 6.2) ** 2
            if ellipse > 1:
                color = (0, 0, 0, 0)
            elif ellipse > .72:
                color = (72, 43, 29, 255)
            elif 5 <= y <= 10 and (x + y) % 5 == 0:
                color = (213, 159, 81, 255)
            else:
                shade = (x - y) % 3 * 10
                color = (138 + shade, 88 + shade, 47 + shade, 255)
            pixels.append(color)
    return pixels


if __name__ == '__main__':
    png(ASSETS / 'textures/entity/training_dummy.png', 64, 64, wood())
    png(ASSETS / 'textures/item/training_dummy_spawn_egg.png', 16, 16, egg())
