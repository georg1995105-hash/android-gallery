"""System media permission changes outside instrumentation, on an isolated GitHub AVD."""
import hashlib
import importlib.util
import os
from pathlib import Path
import re
import sys
import time
import xml.etree.ElementTree as ET

# Reuse the same handset controls and screenshot format as the .48 check.
spec = importlib.util.spec_from_file_location('modal', Path(__file__).with_name('signed-modal-smoke.py'))
ui = importlib.util.module_from_spec(spec)
spec.loader.exec_module(ui)
adb, sh, tap, named = ui.adb, ui.sh, ui.tap, ui.named
OWNER = '16c5bf1e6e070eee472e3963239552c23079efe46b7b87d5ea6bd16859f53bcc'
OLD_SHA = '9051a94ced162443c39f05f4ce1992d5ed3003688bca9769f257012953b456b3'
FIXTURE = '/sdcard/Pictures/FocusQA/catalog-fixture.png'
PROMPT = 'Нужен доступ к фото и видео'
READ = ['READ_MEDIA_IMAGES', 'READ_MEDIA_VIDEO']


def sha256(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def verify(apk, number, expected):
    sdk = Path(os.environ.get('ANDROID_HOME') or os.environ['ANDROID_SDK_ROOT'])
    signer = sorted((sdk / 'build-tools').glob('*/apksigner'))[-1]
    certs = ui.cmd(signer, 'verify', '--print-certs', apk).decode()
    assert re.findall(r'(?m)^Signer #\d+ certificate SHA-256 digest: ([0-9a-f]{64})$', certs) == [OWNER]
    badging = ui.cmd(signer.with_name('aapt2'), 'dump', 'badging', apk).decode()
    package = re.search(r"package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", badging)
    assert package and package.groups() == (ui.P, str(1000000 + number), f'0.1.{number}')
    assert sha256(apk) == expected
    ui.observed('verified', package.groups(), apk.stat().st_size, expected, 'owner signer matched')


def installed(expected):
    path = sh('pm', 'path', ui.P).removeprefix('package:')
    assert path.endswith('/base.apk') and '\n' not in path, path
    assert sh('sha256sum', path).split()[0] == expected, 'installed APK differs from artifact'


def launch():
    sh('am', 'start', '-W', '--activity-single-top', '-n', ui.P + '/io.personal.gallery.MainActivity')
    time.sleep(.8)


def marker(name):
    w, h, pixels = ui.screen(name)
    points = []
    for y in range(int(.10 * h), int(.82 * h), 6):
        for x in range(18, w - 18, 6):
            i = (w * y + x) * 4
            if pixels[i] > 180 and pixels[i + 1] < 65 and pixels[i + 2] > 130:
                points.append((x, y))
    if len(points) < 70:
        return None
    return tuple(sum(axis) // len(points) for axis in zip(*points))


def open_fixture(name):
    for _ in range(10):
        point = marker(name)
        if point:
            sh('input', 'tap', *map(str, point))
            return
        time.sleep(.4)
    raise AssertionError('The fixture did not render on ' + name)


def favourite(name):
    tap(named('Избранное'))
    open_fixture(name)
    named('Убрать из избранного')
    ui.back()
    ui.observed(name, 'fixture still marked as favourite')


def grants(keys):
    state = sh('dumpsys', 'package', ui.P)
    assert 'runtime permissions:' in state
    return {key for key in keys if 'android.permission.' + key + ': granted=true' in state}


def denied_screen():
    # A grant made by adb at install may have skipped the first-launch permission dialog.
    for _ in range(6):
        nodes = list(ui.tree().iter('node'))
        deny = next((e for e in nodes if e.get('resource-id', '').endswith((
            '/permission_deny_button', '/permission_deny_and_dont_ask_again_button',
            '/permission_no_upgrade_button'))), None)
        if deny is not None:
            tap(deny)
        elif any(PROMPT in ui.words(e) for e in nodes):
            assert marker('denied') is None, 'fixture remains visible without permission'
            return
        else:
            time.sleep(.5)
    raise AssertionError('Permission screen is missing or covered by stale catalog UI')


def exercise(signed):
    api = int(sh('getprop', 'ro.build.version.sdk'))
    assert api in (33, 35)
    keys = READ + (['READ_MEDIA_VISUAL_USER_SELECTED'] if api >= 34 else [])
    temp = Path(os.environ['RUNNER_TEMP'])
    if signed:
        old = temp / 'old/gallery-stable.apk'
        assert old.stat().st_size == 290040478
        number = int(os.environ['CANDIDATE_NUMBER'])
        assert number > 77
        new = temp / 'new' / f'gallery-personal-{number}.apk'
        digest, filename = (new.parent / 'apk-sha256.txt').read_text().split()
        assert filename == new.name
        verify(old, 77, OLD_SHA)
        verify(new, number, digest)
        adb('install', '-g', old)
        installed(OLD_SHA)
    else:
        debug = Path('app/build/outputs/apk/debug/app-debug.apk')
        adb('install', '-r', '-t', '-g', debug)
        installed(sha256(debug))
    identity = ui.uid_first()
    assert set(READ) <= grants(keys)
    card = ui.png(200, 160, (b'\0' + bytes([226, 26, 181]) * 200) * 160)
    seed = temp / 'catalog-fixture.png'
    seed.write_bytes(card)
    sh('mkdir', '-p', '/sdcard/Pictures/FocusQA')
    adb('push', seed, FIXTURE)
    sh('am', 'broadcast', '-a', 'android.intent.action.MEDIA_SCANNER_SCAN_FILE', '-d', 'file://' + FIXTURE)
    launch()
    tap(named('Фото'))
    open_fixture('before')
    tap(named('В избранное'))
    named('Убрать из избранного')
    ui.back()
    favourite('saved')
    if signed:
        adb('install', '-r', new)
        installed(digest)
        assert ui.uid_first() == identity, 'installation was replaced or reset'
        launch()
        favourite('upgraded')
    tap(named('Папки'))
    tool = ui.locate(lambda e: any('Крупные файлы' in s for s in ui.words(e)))
    assert tool is not None
    tap(tool)
    named('Крупные файлы')
    assert marker('accessible') is not None
    sh('input', 'keyevent', 'HOME')
    time.sleep(.6)
    for key in keys:
        if key in grants(keys):
            sh('pm', 'revoke', ui.P, 'android.permission.' + key)
    assert not grants(keys), 'a MediaStore grant is still active'
    launch()
    denied_screen()
    assert not grants(keys)
    ui.observed('permission screen visible, media grants revoked by Android')
    sh('input', 'keyevent', 'HOME')
    time.sleep(.6)
    for key in READ:
        sh('pm', 'grant', ui.P, 'android.permission.' + key)
    assert set(READ) <= grants(keys)
    launch()
    favourite('restored')
    assert adb('exec-out', 'cat', FIXTURE) == card, 'fixture bytes changed'
    assert ui.uid_first() == identity
    ui.observed('PASS', ui.P, 'API', api, 'same UID and firstInstallTime, grants restored, original unchanged')


if __name__ == '__main__':
    if not __debug__ or sys.argv[1:] not in (['signed'], ['debug']):
        raise SystemExit('Run python3 catalog-smoke.py signed|debug with assertions enabled')
    if not (adb('get-serialno').decode().strip().startswith('emulator-') and
            '1' in (sh('getprop', 'ro.kernel.qemu'), sh('getprop', 'ro.boot.qemu'))):
        raise SystemExit('Disposable emulator required')
    signed = sys.argv[1] == 'signed'
    if not signed:
        ui.P += '.debug'
        ui.out = Path('app/build/quality-evidence/catalog')
        ui.out.mkdir(parents=True, exist_ok=True)
    try:
        exercise(signed)
    except Exception:
        ui.screen('error')
        (ui.out / 'error.xml').write_bytes(ET.tostring(ui.tree()))
        raise
