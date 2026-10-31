#!/usr/bin/env bash
set -uo pipefail
args=()
case "${GITHUB_REF_NAME:-}" in
  quality-pixel-*)
    args+=('-Pandroid.testInstrumentationRunnerArguments.class=io.personal.gallery.PhotoQualityTest#fullResolutionPngKeepsEveryPixelOutsideModelHoleAndIdentityAvoidsResampling') ;;
  quality-ui-*)
    args+=('-Pandroid.testInstrumentationRunnerArguments.class=io.personal.gallery.GalleryUiTest,io.personal.gallery.PhotoQualityTest#wideColorPngRetainsProfileAndPixels') ;;
  gesture-check-*)
    args+=('-Pandroid.testInstrumentationRunnerArguments.class=io.personal.gallery.PhotoEraserUiTest#twoFingersZoomAndPanWithoutPaintingAndBrushCoordinatesStayAccurate') ;;
  touch-check-*)
    args+=('-Pandroid.testInstrumentationRunnerArguments.class=io.personal.gallery.EditorTouchIsolationUiTest') ;;
  migration-check-*)
    args+=('-Pandroid.testInstrumentationRunnerArguments.class=io.personal.gallery.LocalDataBackupTest') ;;
esac
if [ -n "${TESTS_FILTER:-}" ]; then
  args=("-Pandroid.testInstrumentationRunnerArguments.class=${TESTS_FILTER}")
fi
# Снимки экрана тестов идут в журнал (тег UiShot): буфер побольше, чтобы они не вытеснялись.
adb logcat -G 16M || true
adb logcat -c || true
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
adb pull /sdcard/Download/GalleryQualityEvidence/. app/build/quality-evidence/ || true
adb logcat -d -s InpaintTest:I ObjectSegmenterTest:I EraserShowcase:I EraserGlowTest:I FlatEraserTest:I MosaicFollowTest:I PhotoEraserUiTest:I PhotoQualityTest:I EditorTouchIsolationUiTest:I VideoAudioExtractTest:I \
  PhotoTextCanvasUiTest:I VideoComposerExportTest:I VideoEditorUiTest:I VideoSurfaceBaseline:I VideoEditor:W UiShot:I \
  EraserOutlineTest:I EraserGuardTest:I ZoomedEraserUiTest:I PatchToneTest:I CloudEraserTest:I CleanupUiTest:I GalleryPerfTest:I StartupUiTest:I EnhanceTest:I SearchTest:I AdjustTest:I
exit "$status"
