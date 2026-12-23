"""Scoped owner-signed .48 -> candidate compatibility and rendered UI proof on a disposable AVD."""
import os, re, time, zlib, struct, hashlib, subprocess, xml.etree.ElementTree as ET
from pathlib import Path
from tempfile import gettempdir

P = 'io.personal.gallery'
out = Path('build/modal-proof')
out.mkdir(parents=True, exist_ok=True)
def cmd(*args):
    return subprocess.check_output(list(map(str, args)), timeout=65)
def adb(*args): return cmd('adb', *args)
def sh(*args): return adb('shell', *args).decode().strip()
def observed(*msg):
    print(*msg, flush=True)
    with (out / 'results.txt').open('a') as f: print(*msg, file=f)
def tree():
    sh('uiautomator','dump','/sdcard/gallery-modal-ui.xml')
    return ET.fromstring(adb('exec-out','cat','/sdcard/gallery-modal-ui.xml'))
def box(e): return list(map(int,re.findall(r'\d+',e.get('bounds',''))))
def words(e): return (e.get('text',''),e.get('content-desc',''))
def locate(test,tries=3):
    for i in range(tries):
        node=next((e for e in tree().iter('node') if test(e)),None)
        if node is not None: return node
    return None
def named(label, tries=3):
    e=locate(lambda x: label in words(x),tries)
    if e is None: raise AssertionError('Visible control missing: '+label)
    return e
def center(e):
    x,y,r,b=box(e)
    assert r>x and b>y,(x,y,r,b)
    return (x+r)//2,(y+b)//2
def tap(e): sh('input','tap',*map(str,center(e)));time.sleep(.4)
def back(): sh('input','keyevent','4');time.sleep(.45)
def png(w,h,rows):
    def chunk(t,data): return struct.pack('>I',len(data))+t+data+struct.pack('>I',zlib.crc32(t+data))
    return b'\x89PNG\r\n\x1a\n'+chunk(b'IHDR',struct.pack('>IIBBBBB',w,h,8,2,0,0,0))+chunk(b'IDAT',zlib.compress(rows))+chunk(b'IEND',b'')
def screen(name):
    (out/(name+'.png')).write_bytes(adb('exec-out','screencap','-p'))
    data=adb('exec-out','screencap')
    w,h,kind=struct.unpack_from('<III',data);assert kind in (1,2),(kind,w,h)
    return w,h,memoryview(data)[-4*w*h:]
def count(frame,rect,pred):
    w,h,p=frame;x,y,r,b=rect;cnt=0
    for yy in range(max(y,0),min(h,b)):
        for xx in range(max(x,0),min(w,r)):
            i=4*(yy*w+xx)
            if pred(*p[i:i+3]):cnt+=1
    return cnt
def bright(r,g,b):return min(r,g,b)>168
def uid_first():
    d=sh('dumpsys','package',P)
    return (re.search(r'\b(?:userId|appId)=(\d+)',d)[1],re.search(r'firstInstallTime=([^\r\n]+)',d)[1].strip())
def launch():
    sh('am','force-stop',P);sh('am','start','-W','-n',P+'/.MainActivity');time.sleep(.7)
def fixture():
    # A saturated magenta test card has no white action icons of its own.
    return locate(lambda e: any(('Фото' in s or 'modal-fixture' in s) and s not in ('Фото','Все фото') for s in words(e)) and e.get('clickable')=='true') or locate(lambda e: 'media_' in e.get('resource-id','') and 'grid' not in e.get('resource-id',''))
def card_center():
    e=fixture()
    if e is not None:return center(e)
    f=screen('fixture-location');w,h,p=f
    for yy in range(int(.10*h),int(.77*h),8):
        for xx in range(25,int(.9*w),8):
            i=(yy*w+xx)*4
            if p[i]>180 and p[i+1]<65 and p[i+2]>130:
                return min(w-30,xx+70),min(h-80,yy+55)
    raise AssertionError('Synthetic card is not displayed')
def check_sheet(name,require=True):
    tap(named('Ещё'));time.sleep(.6)
    ui=tree();(out/(name+'.xml')).write_bytes(ET.tostring(ui))
    f=screen(name);w,h,_=f
    title=next((e for e in ui.iter('node') if 'Действия' in words(e)),None)
    rows=[e for e in ui.iter('node') if e.get('text','') and e is not title and box(e) and box(e)[1]>h*.25]
    geom=False;ink=0;loc=None
    if title is not None:
        loc=box(title);ink=count(f,loc,bright)
        geom=loc[1]>h*.34 and loc[3]<h*.96 and any(box(a)[1]>loc[3] and box(a)[1]>h*.68 for a in rows)
    visual=geom and ink>24
    observed(name,'lower-menu-geometry:',geom,'heading:',loc,'bright-text-pixels:',ink,'visible:',visual)
    if require:assert visual,'No visible bottom action sheet on '+name
    return f,ui
def swipe_sheet(f,ui):
    h=f[1];w=f[0]; title=next(e for e in ui.iter('node') if 'Действия' in words(e))
    y=max(10,box(title)[1]-20)
    sh('input','swipe',str(w//2),str(y),str(w//2),str(h-5),'260');time.sleep(.5)
    assert locate(lambda e:'Действия' in words(e),1) is None,'Swipe down did not close the sheet'
def card_rect(ui,title):
    candidates=[]
    for e in ui.iter('node'):
        a,b=words(e);desc=b.strip()
        if desc.startswith(title+',') or desc==title:
            q=box(e)
            if q[2]>q[0] and q[3]>q[1]:candidates.append(q)
    assert candidates,'No card with accessible label '+title
    return max(candidates,key=lambda q:(q[2]-q[0])*(q[3]-q[1]))
def label_rect(ui,title):
    nodes=[box(e) for e in ui.iter('node') if e.get('text','')==title and box(e)]
    assert nodes,('visible text missing',title)
    return min(nodes,key=lambda q:(q[2]-q[0])*(q[3]-q[1]))
def gradient_range(frame,q):
    w,h,p=frame;x,y,r,b=q
    # Compare upper/lower portions of the rendered *surface*. Exclude bright glyphs,
    # rim, background and any saturated photograph; use quantiles, not a single pixel.
    rgb=[]
    for yy in range(y+max(6,(b-y)//6),b-max(6,(b-y)//6),3):
        for xx in range(x+max(8,(r-x)//12),r-max(8,(r-x)//12),4):
            i=(yy*w+xx)*4;R,G,B=p[i:i+3]
            if 35<R<100 and 35<G<112 and 38<B<144 and B>=R and (R,G,B)!=(32,33,36):
                rgb.append((R+2*G+B)//4)
    assert len(rgb)>200,('insufficient rendered surface samples',q,len(rgb))
    rgb.sort();return rgb[int(.92*len(rgb))]-rgb[int(.08*len(rgb))]
def settings_ui(scale):
    tap(named('Настройки'));u=tree();f=screen('bento-settings-'+scale)
    a=label_rect(u,'Предпросмотр');b=label_rect(u,'Группировать фото')
    observed('setting tile headings',scale,a,b)
    if scale=='default':
        assert abs(a[1]-b[1])<f[1]*.08 and b[0]>a[0]+f[0]*.25,'Default phone should have two cards'
    else:
        assert b[1]>a[3] and abs(a[0]-b[0])<f[0]*.08,'Large fonts should flow into one column'
    for title in ['Предпросмотр','Группировать фото']:
        assert count(f,label_rect(u,title),bright)>25,('not painted',title)
def bento_checks():
    tap(named('Папки'));ui=tree();f=screen('bento-folders')
    hero=card_rect(ui,'Поиск по фото');left=card_rect(ui,'Разобрать');right=card_rect(ui,'Крупные файлы')
    observed('rendered folder tools',hero,left,right)
    assert hero[1]<left[1] and right[0]>=left[2] and abs(left[1]-right[1])<12 and (hero[2]-hero[0])>1.8*(left[2]-left[0])
    diffs=[gradient_range(f,a) for a in [hero,left,right]];observed('matte surface luminance spans',diffs)
    assert min(diffs)>=4
    # Bottom sheet moved in .49; .50 changes only its visual tokens.
    st,ui=check_sheet('bento-menu');swipe_sheet(st,ui)
    settings_ui('default')
    u=tree()
    for _ in range(2):
        if any('Сохранить' in words(e) for e in u.iter('node')) and any('Восстановить' in words(e) for e in u.iter('node')):break
        sh('input','swipe','500','1970','500','850','355');time.sleep(.45);u=tree()
    assert any('Сохранить' in words(e) for e in u.iter('node')) and any('Восстановить' in words(e) for e in u.iter('node')),'Data actions must be present directly in settings'
    screen('bento-data')
    sh('settings','put','system','font_scale','1.65');launch()
    # Saved navigation may return either the grid or Settings after the restart.
    if locate(lambda e:'Настройки'==e.get('content-desc',''),1) is None:
        back()
    settings_ui('large');observed('PASS adaptive matte visual, direct data actions, actual lower menu and signed update API',sh('getprop','ro.build.version.sdk'))

def do_test():
    serial=adb('get-serialno').decode().strip()
    assert serial.startswith('emulator-') and ('1' in [sh('getprop','ro.kernel.qemu'),sh('getprop','ro.boot.qemu')]),'Synthetic AVD only'
    t=Path(os.environ['RUNNER_TEMP']);old,=list((t/'old').rglob('*.apk'));new,=list((t/'new').rglob('*.apk'))
    sdk=Path(os.environ.get('ANDROID_HOME') or os.environ['ANDROID_SDK_ROOT'])
    signer=sorted((sdk/'build-tools').glob('*/apksigner'))[-1]
    expected='16c5bf1e6e070eee472e3963239552c23079efe46b7b87d5ea6bd16859f53bcc'
    for apk in (old,new):
        cert=cmd(signer,'verify','--print-certs',apk).decode()
        assert 'SHA-256 digest: '+expected in cert,'Signer differs from owner'
        observed('verified',apk.name,hashlib.sha256(apk.read_bytes()).hexdigest())
    adb('install','-g',old);u=uid_first()
    assert 'versionCode=1000049 ' in sh('dumpsys','package',P)
    # A broadcast only schedules an async media scan and may not index the blank AVD
    # before Gallery queries it. Insert into the same primary MediaStore table Gallery reads.
    import shlex
    def content(*args):return sh(shlex.join(['content',*args]))
    sh('pm','grant',P,'android.permission.READ_MEDIA_IMAGES')
    sh('pm','grant',P,'android.permission.READ_MEDIA_VIDEO')
    table='content://media/external_primary/images/media'
    for n,color in enumerate([(226,26,181),(213,32,175)]):
        name='modal-fixture-'+str(n)+'.png'
        payload=png(200,160,(b'\0'+bytes(color)*200)*160)
        content('insert','--uri',table,'--bind','_display_name:s:'+name,'--bind','mime_type:s:image/png',
                '--bind','relative_path:s:Pictures/FocusQA/','--bind','datetaken:l:'+str(int(time.time()*1000)))
        row=content('query','--uri',table,'--projection','_id:_display_name','--where',"_display_name='"+name+"'")
        ids=re.findall(r'_id=(\d+)',row);assert len(ids)==1,('Fixture not in MediaStore',row)
        uri=table+'/'+ids[0]
        subprocess.run(['adb','shell','-T','content','write','--uri',uri],input=payload,check=True,timeout=25)
        assert adb('exec-out','content','read','--uri',uri)==payload,'Incomplete synthetic media'
        evidence=content('query','--uri',uri,'--projection','_id:_display_name:is_pending:is_trashed:_size')
        observed('fixture row',evidence)
        assert 'is_pending=0' in evidence and 'is_trashed=0' in evidence
    launch();named('Ещё',tries=12);x,y=card_center();sh('input','tap',str(x),str(y));tap(named('В избранное'));back()
    tap(named('Избранное'));card_center()
    tap(named('Папки'));screen('before-49-folders')
    adb('install','-r',new);assert u==uid_first(),'installation was replaced/reset';launch()
    assert 'versionCode=1000050 ' in sh('dumpsys','package',P)
    tap(named('Избранное'));card_center();observed('same UID + firstInstallTime; real favourite preserved')
    bento_checks()
if __name__=='__main__':
    try:do_test()
    except Exception:
        try:screen('error');(out/'error.xml').write_bytes(ET.tostring(tree()))
        except Exception:pass
        raise
