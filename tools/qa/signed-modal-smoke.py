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
    assert 'versionCode=1000048 ' in sh('dumpsys','package',P)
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
    launch();named('Ещё',tries=12);oldscreen,_=check_sheet('before-home',False);back()
    # Persist a real Gallery favourite, not merely an OS permission, before upgrading.
    x,y=card_center();sh('input','tap',str(x),str(y));tap(named('В избранное'));back()
    tap(named('Избранное'));card_center();observed('old favourite present')
    adb('install','-r',new);assert u==uid_first(),'installation was replaced/reset';launch()
    tap(named('Избранное'));card_center();observed('same UID + firstInstallTime; real favourite preserved')
    tap(named('Фото'));f,ui=check_sheet('after-home');swipe_sheet(f,ui)
    f,ui=check_sheet('after-home-click')
    row=next(e for e in ui.iter('node') if e.get('text','').startswith('Сетка'))
    tap(row);dlg=named('Столбцы сетки');sf=screen('after-dialog');assert count(sf,box(dlg),bright)>24,'Dialog heading not painted'
    tap(named('Закрыть'))
    tap(named('Папки'));f,ui=check_sheet('after-folders');swipe_sheet(f,ui)
    folder=locate(lambda e: any('FocusQA' in s for s in words(e)));assert folder is not None
    tap(folder);f,ui=check_sheet('after-physical-folder');swipe_sheet(f,ui)
    x,y=card_center();sh('input','swipe',str(x),str(y),str(x),str(y),'750')
    se=named('Поделиться');de=named('В корзину');f=screen('after-select');rw,rh,_=f
    sb,db=box(se),box(de);assert center(se)[0]>rw*.58 and center(se)[1]<center(de)[1] and sb[3]<=db[1]
    white=count(f,sb,bright);red=count(f,db,lambda r,g,b:r>210 and r-g>40 and r-b>40)
    observed('selection share/trash bounds',sb,db,'painted glyph pixels',white,red)
    assert white>35 and red>35
    observed('PASS synthetic API',sh('getprop','ro.build.version.sdk'),'before/after package upgrade; actual bottom sheet, click, dismiss, actions')
if __name__=='__main__':
    try:do_test()
    except Exception:
        try:screen('error');(out/'error.xml').write_bytes(ET.tostring(tree()))
        except Exception:pass
        raise
