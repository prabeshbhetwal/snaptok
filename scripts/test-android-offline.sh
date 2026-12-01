#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
: "${ANDROID_SERIAL:?Select a disposable emulator explicitly; instrumentation replaces the installed app.}"
snaptok_sdk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$PWD/work/toolchain/android-sdk}}"
snaptok_adb="$snaptok_sdk/platform-tools/adb"
snaptok_shell() { "$snaptok_adb" -s "$ANDROID_SERIAL" shell "$@"; }
test "$(snaptok_shell getprop ro.kernel.qemu | tr -d '\r')" = 1 || {
    echo 'Offline integration tests require a disposable emulator.' >&2
    exit 1
}

snaptok_timeout=$(snaptok_shell settings --user current get system screen_off_timeout)
snaptok_timeout=$(printf '%s' "$snaptok_timeout" | tr -d '\r')
case "$snaptok_timeout" in
    null) ;;
    ''|*[!0-9]*) echo 'Could not read the emulator screen timeout.' >&2; exit 1 ;;
esac

snaptok_build_pid=
snaptok_restore_timeout() {
    snaptok_status=$?
    trap '' HUP INT TERM
    snaptok_restore_failed=0
    if [ "$snaptok_timeout" = null ]; then
        snaptok_shell settings --user current delete system screen_off_timeout >/dev/null || snaptok_restore_failed=1
    else
        snaptok_shell settings --user current put system screen_off_timeout "$snaptok_timeout" >/dev/null || snaptok_restore_failed=1
    fi
    if [ "$snaptok_restore_failed" -eq 1 ]; then
        echo 'Could not restore the emulator screen timeout.' >&2
        if [ "$snaptok_status" -eq 0 ]; then snaptok_status=1; fi
    fi
    exit "$snaptok_status"
}
snaptok_signal_exit() {
    if [ -n "$snaptok_build_pid" ]; then kill -TERM "$snaptok_build_pid" 2>/dev/null || :; fi
    exit "$1"
}
trap snaptok_restore_timeout 0
trap 'snaptok_signal_exit 129' HUP
trap 'snaptok_signal_exit 130' INT
trap 'snaptok_signal_exit 143' TERM

# Keep the display awake even while native tests simulate an unplugged battery.
if [ "$snaptok_timeout" = null ] || [ "$snaptok_timeout" -lt 1800000 ]; then
    snaptok_shell settings --user current put system screen_off_timeout 1800000
fi
snaptok_shell input keyevent KEYCODE_WAKEUP
snaptok_shell wm dismiss-keyguard

snaptok_classes='app.snaptok.data.MigrationTest,app.snaptok.data.UpgradeTest,app.snaptok.download.GalleryPublisherTest,app.snaptok.download.NativeEngineTest,app.snaptok.download.MediaPipelineTest,app.snaptok.ui.ManualInputTest,app.snaptok.ui.SavedMediaTest,app.snaptok.ui.LibraryFeatureTest,app.snaptok.download.PhotoPipelineTest#slideshowPreservesImagesAndLoopsSoundtrack,app.snaptok.download.PhotoPipelineTest#imageCandidatesAreValidatedBeforeKeepingTheAlbumsOriginalOrder,app.snaptok.download.PhotoPipelineTest#albumAndSoundtrackRequestsKeepTemporaryAndBlockedFailuresDistinct,app.snaptok.download.PhotoPipelineTest#tiktokVideoAliasHonoursAllThreePhotoModesAndUsesPlayableSoundtrack,app.snaptok.download.CustomFolderTest,app.snaptok.ui.ShareActivityTest,app.snaptok.download.ConstraintTest,app.snaptok.overlay.FloatingSaveTest#invalidClipboardReturnsToPreviousScreenWithoutAJob,app.snaptok.overlay.FloatingSaveTest#sizeDragAndLongPressHideWork,app.snaptok.ui.RecoveryFlowTest,app.snaptok.ui.DownloadNavigationTest,app.snaptok.ui.PublicImportFlowTest#sharedMediaMakesAnIndependentSavedCopy'
sh scripts/build-local.sh :app:connectedDebugAndroidTest \
    "-Pandroid.testInstrumentationRunnerArguments.class=$snaptok_classes" \
    --no-daemon --no-parallel --max-workers=1 \
    -Dorg.gradle.jvmargs='-Xmx1g -XX:+UseSerialGC' \
    -Pkotlin.compiler.execution.strategy=in-process &
snaptok_build_pid=$!
wait "$snaptok_build_pid"
snaptok_build_pid=
python3 - <<'PY'
from pathlib import Path
import xml.etree.ElementTree as ET

build = Path('work/build-directory.txt').read_text().strip()
cases = [case for path in Path(build, 'outputs/androidTest-results/connected').rglob('*.xml')
         for case in ET.parse(path).getroot().iter('testcase')]
assert len(cases) == 32, f'Expected 32 native tests, found {len(cases)}'
assert all(not any(case.find(tag) is not None for tag in ('failure', 'error', 'skipped'))
           for case in cases), 'Native tests failed, errored or skipped'
print('Offline Android integration: 32 passed; 0 failures/errors/skips')
PY
