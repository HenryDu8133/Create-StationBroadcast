import struct
import zlib
import os
import random

def make_png(pixels, width, height):
    png = b'\x89PNG\r\n\x1a\n'
    ihdr_data = struct.pack("!IIBBBBB", width, height, 8, 6, 0, 0, 0)
    png += struct.pack("!I", len(ihdr_data)) + b'IHDR' + ihdr_data + struct.pack("!I", zlib.crc32(b'IHDR' + ihdr_data) & 0xffffffff)
    
    idat_data = bytearray()
    for y in range(height):
        idat_data.append(0) # filter type 0
        for x in range(width):
            r, g, b, a = pixels[y * width + x]
            idat_data.extend([r, g, b, a])
    
    compressed = zlib.compress(idat_data)
    png += struct.pack("!I", len(compressed)) + b'IDAT' + compressed + struct.pack("!I", zlib.crc32(b'IDAT' + compressed) & 0xffffffff)
    png += struct.pack("!I", 0) + b'IEND' + struct.pack("!I", zlib.crc32(b'IEND') & 0xffffffff)
    return png

def save_tex(name, pixels):
    path = f'src/main/resources/assets/trainbroadcast/textures/block/{name}.png'
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, 'wb') as f:
        f.write(make_png(pixels, 16, 16))

# 1. Casing (Metallic outer shell)
pixels = []
for y in range(16):
    for x in range(16):
        if x == 0 or y == 0: p = (220, 220, 225, 255)
        elif x == 15 or y == 15: p = (100, 100, 105, 255)
        elif x == 1 or y == 1: p = (180, 180, 185, 255)
        elif x == 14 or y == 14: p = (120, 120, 125, 255)
        else:
            base = 150 + (x * y % 10)
            p = (base, base, base+5, 255)
        pixels.append(p)
save_tex('server_casing', pixels)

# 2. Panel (Dark inner rack panels with vents)
pixels = []
for y in range(16):
    for x in range(16):
        if y % 4 == 0 or y % 4 == 1:
            p = (15, 15, 15, 255) # dark vent
        else:
            p = (45, 45, 50, 255) # metal ridge
            if x % 8 == 0: p = (30, 30, 35, 255)
        pixels.append(p)
save_tex('server_panel', pixels)

# 3. Screen (Cyan data monitor)
pixels = []
random.seed(101)
for y in range(16):
    for x in range(16):
        if x == 0 or x == 15 or y == 0 or y == 15:
            p = (20, 25, 30, 255) # frame
        else:
            p = (10, 30, 40, 255) # screen bg
            if y % 3 == 1 and x < 14 and random.random() > 0.4:
                p = (0, 255, 200, 255) # cyan code
            if x == 13 and y > 6:
                p = (0, 255, 50, 255) # green bar
        pixels.append(p)
save_tex('server_screen', pixels)

# 4. LEDs (Full 16x16 glowing colors, so UV clipping always hits color)
def make_led(r, g, b, dr, dg, db):
    px = []
    for y in range(16):
        for x in range(16):
            if x < 2 or x > 13 or y < 2 or y > 13:
                px.append((dr, dg, db, 255))
            elif x < 4 or x > 11 or y < 4 or y > 11:
                px.append((int((r+dr)/2), int((g+dg)/2), int((b+db)/2), 255))
            else:
                px.append((r, g, b, 255))
    return px

save_tex('speaker_led_green', make_led(100, 255, 100, 20, 100, 20))
save_tex('speaker_led_red', make_led(255, 100, 100, 100, 20, 20))
save_tex('server_led_yellow', make_led(255, 255, 100, 120, 120, 20))

print("Textures generated.")
