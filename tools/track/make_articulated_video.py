"""Synthetic regression: selected wrist moves independently of a larger connected body.
No owner media. Rebuild with python tools/track/make_articulated_video.py /tmp/articulated
then ffmpeg -framerate 30 -i /tmp/articulated/%03d.png -c:v libx264 -crf 18 -pix_fmt yuv420p -movflags +faststart app/src/androidTest/assets/follow/follow_wrist.mp4
"""
import math
import os
import sys
from PIL import Image, ImageDraw

os.makedirs(sys.argv[1], exist_ok=True)
for t in range(120):
    im = Image.new('RGB', (640, 428), (115, 103, 82))
    d = ImageDraw.Draw(im)
    for y in range(300, 428, 12):
        for x in range(0, 640, 23):
            d.ellipse((x, y, x+3, y+2), fill=(90, 80, 65))
    body = int(300 + 10 * math.sin(t / 25))
    cx = round(320 + 120 * math.sin(t / 18))
    cy = round(190 - 95 * math.cos(t / 20))
    d.rectangle((body-65, 180, body+65, 390), fill=(90, 53, 31))
    d.ellipse((body-40, 100, body+40, 190), fill=(161, 119, 79))
    d.line([(body+45, 230), (body+70, 260), (cx, cy)], fill=(148, 102, 57), width=28)
    d.ellipse((cx-13, cy-25, cx+13, cy+4), fill=(190, 150, 103))
    d.rectangle((cx-18, cy-15, cx+18, cy+15), fill=(225, 170, 32))
    for x in range(cx-16, cx+18, 6):
        d.line((x, cy-14, x, cy+14), fill=(65, 49, 24), width=2)
    d.ellipse((cx-9, cy-10, cx+9, cy+10), fill=(230, 222, 192), outline=(40, 38, 31), width=2)
    d.line((cx, cy-6, cx, cy+1, cx+5, cy+5), fill=(25, 25, 24), width=2)
    im.save(f'{sys.argv[1]}/{t:03d}.png')
