from PIL import Image,ImageOps,ImageDraw,ImageFont
from pathlib import Path
import math,sys
root=Path('C:/Users/lswlc/AppData/Local/Temp/zeeho-mumu-acceptance')
font=ImageFont.truetype('C:/Windows/Fonts/arial.ttf',20)
patterns=sys.argv[1:] or ['pages-*.png','media-system-*.png']
files=sorted({p for pat in patterns for p in root.glob(pat)})
for start in range(0,len(files),6):
 group=files[start:start+6]; canvas=Image.new('RGB',(1080,1480),'#eeeeee');d=ImageDraw.Draw(canvas)
 for index,p in enumerate(group):
  image=Image.open(p).convert('RGB'); image.thumbnail((350,700)); x=(index%3)*360+(360-image.width)//2;y=(index//3)*740+35
  canvas.paste(image,(x,y));d.text(((index%3)*360+6,(index//3)*740+7),p.stem[:31],font=font,fill='#111111')
 out=root/f'contact-{start//6+1:02d}.jpg';canvas.save(out,quality=92);print(str(out))
