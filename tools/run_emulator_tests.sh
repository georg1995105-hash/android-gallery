#!/usr/bin/env bash
set -uo pipefail
args=()
case "${GITHUB_REF_NAME:-}" in
  gesture-check-*)
    args+=('-Pandroid.testInstrumentationRunnerArguments.class=io.personal.gallery.PhotoEraserUiTest#twoFingersZoomAndPanWithoutPaintingAndBrushCoordinatesStayAccurate') ;;
  migration-check-*)
    args+=('-Pandroid.testInstrumentationRunnerArguments.class=io.personal.gallery.LocalDataBackupTest') ;;
esac
status=0
./gradlew --no-daemon -PgallerySigning=test :app:connectedDebugAndroidTest "${args[@]}" || status=$?
if [ "$status" -ne 0 ]; then
  python3 - <<'PY'
from pathlib import Path
import xml.etree.ElementTree as ET
for path in Path('app/build/outputs/androidTest-results').rglob('*.xml'):
    try:
        root = ET.parse(path).getroot()
    except ET.ParseError:
        continue
    for case in root.iter('testcase'):
        for failure in list(case.findall('failure')) + list(case.findall('error')):
            print(case.get('classname'), case.get('name'), failure.text or failure.get('message', ''))
PY
fi
mkdir -p app/build/quality-evidence
adb pull /sdcard/Android/data/io.personal.gallery/files/quality-evidence/. app/build/quality-evidence/ || true
adb logcat -d -s InpaintTest:I PhotoEraserUiTest:I PhotoQualityTest:I
exit "$status"
