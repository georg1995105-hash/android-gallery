"""System media permission changes outside instrumentation, on an isolated GitHub AVD."""
import hashlib
import importlib.util
import os
from pathlib import Path
import re
import subprocess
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
    signer = sdk / 'build-tools' / '35.0.0' / 'apksigner'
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


def wait_for_fixture(card):
    path = sh('readlink', '-f', FIXTURE)
    assert path.endswith('/Pictures/FocusQA/catalog-fixture.png'), path
    assert adb('exec-out', 'cat', path) == card, 'incomplete fixture push'
    # Ask MediaProvider to scan this one file. A broadcast receipt alone cannot
    # establish that Gallery's external Files collection already has the image.
    scan = sh('content', 'call', '--uri', 'content://media', '--method', 'scan_file', '--arg', path)
    ui.observed('fixture scan', scan)
    where = "volume_name='external_primary' AND relative_path='Pictures/FocusQA/' AND _display_name='catalog-fixture.png'"
    columns = '_id:media_type:mime_type:_size:width:height:is_pending:is_trashed'
    expected = dict(media_type='1', mime_type='image/png', _size=str(len(card)),
                    width='200', height='160', is_pending='0', is_trashed='0')
    deadline = time.monotonic() + 25
    while time.monotonic() < deadline:
        result = sh('content', 'query', '--uri', 'content://media/external/file',
                    '--projection', columns, '--where', '"' + where + '"')
        rows = [line for line in result.splitlines() if line.startswith('Row: ')]
        if len(rows) == 1:
            row = dict(re.findall(r'(\w+)=([^,\s]+)', rows[0]))
            if row.get('_id', '').isdigit() and expected.items() <= row.items():
                ui.observed('fixture ready in MediaStore', rows[0])
                return
        time.sleep(.5)
    raise AssertionError(('fixture not ready in MediaStore before launch', result))


def launch():
    result = sh('am', 'start', '-W', '--activity-single-top', '-a', 'android.intent.action.MAIN',
                '-c', 'android.intent.category.LAUNCHER', '-n', ui.P + '/io.personal.gallery.MainActivity')
    ui.observed('launch', ' '.join(result.splitlines()))
    assert 'Status: ok' in result and 'Error:' not in result, result
    time.sleep(.8)


def gallery_pids():
    result = subprocess.run(['adb', 'shell', 'pidof', ui.P], capture_output=True, timeout=10)
    if result.returncode == 1 and not result.stdout.strip() and not result.stderr.strip():
        return set()
    result.check_returncode()
    return {int(pid) for pid in result.stdout.split()}


def exits():
    # API 33/35 ApplicationExitInfo for the target process, excluding the previous install.
    report = sh('dumpsys', 'activity', 'exit-info', ui.P)
    pattern = r'\bpid=(\d+)[^\n]*\n\s*process=' + re.escape(ui.P) + r'\s+reason=(\d+)'
    return {(int(pid), int(reason)) for pid, reason in re.findall(pattern, report)}


def permission_exits(before):
    fresh = exits() - before
    # ApplicationExitInfo.REASON_PERMISSION_CHANGE = 8. Crashes, ANRs, signals
    # and unrelated exits cannot count as a successful permission transition.
    assert all(reason == 8 for _, reason in fresh), ('unexpected Gallery exit', sorted(fresh))
    return fresh


def wait_for_revocation(old_pid, before):
    # pm revoke can return before Android finishes removing the old task/process.
    deadline = time.monotonic() + 15
    while time.monotonic() < deadline:
        fresh = permission_exits(before)
        if (old_pid, 8) in fresh and old_pid not in gallery_pids():
            ui.observed('Android revoked media access', sorted(fresh))
            return before | fresh
        time.sleep(.25)
    raise AssertionError(('permission exit not confirmed', old_pid, sorted(exits() - before)))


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


def viewer_control(label):
    # ViewerScreen hides controls after 3s. Restore them only on the exact
    # fullscreen test image, never on a grid cell or on the toggle itself.
    for _ in range(5):
        nodes = [n for n in ui.tree().iter('node') if n.get('package') == ui.P]
        target = next((n for n in nodes if label in ui.words(n)), None)
        if target is not None:
            return target
        if not any(('Убрать из избранного' in ui.words(n) or 'В избранное' in ui.words(n)) for n in nodes):
            image = next((n for n in nodes if 'catalog-fixture.png' in ui.words(n)
                          and ui.box(n)[:2] == [0, 0]), None)
            if image is not None:
                tap(image)
    raise AssertionError('Viewer did not show ' + label)


def favourite(name):
    tap(named('Избранное'))
    open_fixture(name)
    viewer_control('Убрать из избранного')
    ui.back()
    ui.observed(name, 'fixture still marked as favourite')


def grants(keys):
    state = sh('dumpsys', 'package', ui.P)
    assert 'runtime permissions:' in state
    return {key for key in keys if 'android.permission.' + key + ': granted=true' in state}


def denied_screen(before, keys):
    # A grant made by adb at install may have skipped the first-launch permission dialog.
    relaunched = False
    for _ in range(10):
        nodes = list(ui.tree().iter('node'))
        deny = next((e for e in nodes if e.get('resource-id', '').endswith((
            '/permission_deny_button', '/permission_deny_and_dont_ask_again_button',
            '/permission_no_upgrade_button'))), None)
        if deny is not None:
            tap(deny)
        elif any(e.get('package') == ui.P and PROMPT in ui.words(e) for e in nodes):
            assert marker('denied') is None, 'fixture remains visible without permission'
            assert gallery_pids(), 'permission UI exited'
            permission_exits(before)
            return
        elif not gallery_pids():
            # A second permission change (including decline in the system dialog)
            # can kill the newly launched process. Never retry a missing UI by itself.
            fresh = permission_exits(before)
            if fresh and not relaunched:
                assert not grants(keys)
                ui.observed('one relaunch after confirmed additional permission exit', sorted(fresh))
                relaunched = True
                before |= fresh
                launch()
            else:
                time.sleep(.5)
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
    wait_for_fixture(card)
    launch()
    tap(named('Фото'))
    open_fixture('before')
    # Android 15 teaches full-screen navigation on first entry. The prompt
    # can appear after the viewer has already exposed the favourite button.
    for _ in range(2):
        nodes = list(ui.tree().iter('node'))
        if any('Viewing full screen' in ui.words(node) for node in nodes):
            notice = next(node for node in nodes if 'Got it' in ui.words(node)
                          and node.get('package') in ('android', 'com.android.systemui'))
            tap(notice)
            ui.observed('Acknowledged Android full-screen tutorial')
            break
        time.sleep(.6)
    tap(viewer_control('В избранное'))
    viewer_control('Убрать из избранного')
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
    # The folder tool also has this title and can display a matching cover.
    # Require both filter chips on the actual collection in the same frame.
    for _ in range(4):
        labels = {word for node in ui.tree().iter('node') if node.get('package') == ui.P
                  for word in ui.words(node)}
        if {'Крупные файлы', 'Все', 'Видео'} <= labels:
            break
    else:
        raise AssertionError('Large files collection with All and Video filters did not open')
    assert marker('accessible') is not None
    previous_exits = exits()
    old_pid, = gallery_pids()
    sh('input', 'keyevent', 'HOME')
    time.sleep(.6)
    for key in keys:
        if key in grants(keys):
            sh('pm', 'revoke', ui.P, 'android.permission.' + key)
    assert not grants(keys), 'a MediaStore grant is still active'
    revoked = wait_for_revocation(old_pid, previous_exits)
    launch()
    denied_screen(revoked, keys)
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
        try:
            ui.observed('failure pids', sorted(gallery_pids()), 'exit reasons', sorted(exits()))
            ui.screen('error')
            (ui.out / 'error.xml').write_bytes(ET.tostring(ui.tree()))
        except Exception as diagnostic:
            print('Diagnostic failed', diagnostic, flush=True)
        raise
