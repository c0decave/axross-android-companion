"""The store icon (fastlane/metadata/android/en-US/images/icon.png, 512 px)
from the launcher icon's shapes (android/app/src/main/res/drawable/
ic_launcher_foreground.xml on @color/ic_launcher_background): a speech
bubble with two lines, in the adaptive icon's 108-unit grid.

    uv run --with pillow python3 -I scripts/store/icon.py fastlane/metadata/android/en-US/images
"""
import os
import sys

from PIL import Image, ImageDraw

BG, WHITE, ACCENT = "#1F3A5F", "#FFFFFF", "#2E86C1"
SIZE, SS = 512, 4                      # output size, supersampling
X0, SPAN = 17, 74                      # the grid's visible square: 17..91
K = SIZE * SS / SPAN


def p(x, y):
    return ((x - X0) * K, (y - X0) * K)


out = sys.argv[1]
os.makedirs(out, exist_ok=True)
img = Image.new("RGB", (SIZE * SS, SIZE * SS), BG)
d = ImageDraw.Draw(img)
# the bubble: 26..82 x 34..68, corners of 6; its tail to (40,77)
d.rounded_rectangle([p(26, 34), p(82, 68)], radius=6 * K, fill=WHITE)
d.polygon([p(50, 67), p(40, 77), p(40, 67)], fill=WHITE)
# the two lines of text
d.rectangle([p(38, 46), p(70, 50)], fill=ACCENT)
d.rectangle([p(38, 54), p(60, 58)], fill=ACCENT)
img.resize((SIZE, SIZE), Image.LANCZOS).save(os.path.join(out, "icon.png"), optimize=True)
print("ok")
