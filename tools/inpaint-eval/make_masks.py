import sys
from PIL import Image, ImageDraw, ImageFilter
out = sys.argv[1]
def save(name, size, draw_fn):
    m = Image.new('L', size, 0); d = ImageDraw.Draw(m); draw_fn(d); m.save(f'{out}/{name}_mask.png')
cases = {
 # (файл изображения, имя кейса, функция маски)
 'astronaut_shuttle': ('astronaut', lambda d: d.polygon([(338,0),(468,0),(470,250),(448,292),(352,292),(330,250)], fill=255)),
 'astronaut_patch':   ('astronaut', lambda d: d.ellipse([124,342,214,430], fill=255)),
 'coffee_spoon':      ('coffee', lambda d: (d.line([(410,70),(380,240)], fill=255, width=34), d.ellipse([318,240,415,335], fill=255))),
 'chelsea_scribble':  ('chelsea', lambda d: (d.line([(40,60),(160,140),(120,250)], fill=255, width=26), d.line([(300,30),(420,120)], fill=255, width=22), d.line([(330,220),(440,270)], fill=255, width=30))),
 'rocket_rocket':     ('rocket', lambda d: d.rectangle([294,118,344,412], fill=255)),
 'rocket_tower':      ('rocket', lambda d: d.rectangle([0,0,96,428], fill=255)),
}
for name,(img,fn) in cases.items():
    im = Image.open(f'{img}.png'); save(name, im.size, fn)
    print(name, img)
