"""
Видео для MosaicFollowTest (app/src/androidTest/assets/follow): объект по известной траектории (её же считает тест).
python make_follow_videos.py <каталог> — кадры в <каталог>/plain и <каталог>/rot, затем:
ffmpeg -framerate 30 -i plain/%03d.png -c:v libx264 -pix_fmt yuv420p -g 30 -crf 20 -movflags +faststart follow_plain.mp4
ffmpeg -autorotate 0 -display_rotation:v:0 -90 -framerate 30 -i rot/%03d.png -c:v libx264 -pix_fmt yuv420p -g 30 -crf 20 \
  -movflags +faststart follow_rot.mp4
"""
import os
import numpy as np, cv2, sys
from PIL import Image
A=os.path.join(os.path.dirname(__file__), '..', '..', 'app', 'src', 'androidTest', 'assets', 'showcase') + '/'
D=sys.argv[1]
os.makedirs(D + '/plain', exist_ok=True)
os.makedirs(D + '/rot', exist_ok=True)
bg=np.asarray(Image.open(A+'rocket.png').convert('RGB'))
bg=np.concatenate([bg,bg[-1:]],0)  # 640x428
cat=np.asarray(Image.open(A+'chelsea.png').convert('RGB'))[60:200,120:300]
for t in range(90):
    k=0.8+0.4*t/89
    w,h=int(108*k),int(84*k)
    o=cv2.resize(cat,(w,h),interpolation=cv2.INTER_AREA)
    x=int(round(40+4.5*t)); y=int(round(150+60*np.sin(t/14)))
    f=bg.copy(); f[y:y+h,x:x+w]=o
    Image.fromarray(f).save(f'{D}/plain/{t:03d}.png')
    Image.fromarray(np.ascontiguousarray(np.rot90(f,1))).save(f'{D}/rot/{t:03d}.png')
