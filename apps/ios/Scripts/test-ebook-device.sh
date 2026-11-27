#!/bin/sh
# Explicitly opt-in, isolated physical-device Release measurements.
set -eu
root="$(CDPATH= cd -- "$(dirname -- "$0")/../../.." && pwd)"
if [ "${1:-}" != --build-locked ]; then
    mkdir -p "$root/artifacts/.build"
    exec ruby "$root/scripts/with-build-lock.rb" "$root/artifacts/.build/ios-build.lock" sh "$0" --build-locked
fi
device="${XLIB_IOS_DEVICE_UDID:?Set the connected test iPhone UDID}"
team="${XLIB_IOS_DEVELOPMENT_TEAM:?Set the existing development team}"
output="${XLIB_EBOOK_DEVICE_OUTPUT:-$root/artifacts/ios-ebook-device}"
fixtures="${XLIB_EBOOK_DEVICE_FIXTURES:?Generate ebook stress fixtures first}"
derived="${XLIB_EBOOK_DERIVED_DATA:-$output/derived-data}"
mkdir -p "$output"
python3 "$root/apps/ios/Scripts/test-document-summary.py"
if [ "${XLIB_EBOOK_DEVICE_PREBUILT:-0}" != 1 ]; then
    sh "$root/scripts/prepare-build-version.sh" ios
    xcodebuild -project "$root/apps/ios/XLibReader.xcodeproj" -scheme XLibReader \
        -configuration Release -destination "platform=iOS,id=$device" \
        -derivedDataPath "$derived" -parallel-testing-enabled NO \
        -allowProvisioningUpdates DEVELOPMENT_TEAM="$team" ENABLE_TESTABILITY=YES \
        'OTHER_SWIFT_FLAGS=$(inherited) -D XLIB_DOCUMENT_DEVICE_PERFORMANCE' \
        -only-testing:XLibReaderTests/DocumentPerformanceTests build-for-testing > "$output/build.log" 2>&1
fi
xcrun devicectl device install app --device "$device" \
    "$derived/Build/Products/Release-iphoneos/XLibReader.app" > "$output/install.log"
TEST_RUNNER_XLIB_DOCUMENT_PERF_FIXTURES=device-cache TEST_RUNNER_XLIB_DOCUMENT_PERF_DEVICE=1 \
xcodebuild -project "$root/apps/ios/XLibReader.xcodeproj" -scheme XLibReader \
    -configuration Release -destination "platform=iOS,id=$device" -derivedDataPath "$derived" \
    -resultBundlePath "$output/FixtureCleanup.xcresult" -parallel-testing-enabled NO \
    -only-testing:XLibReaderTests/DocumentPerformanceTests/testRemoveTransferredPerformanceFixtures \
    DEVELOPMENT_TEAM="$team" ENABLE_TESTABILITY=YES test-without-building > "$output/FixtureCleanup.log" 2>&1
for name in pdf-large.pdf epub-long-chapter.epub; do
    cp "$root/artifacts/document-performance/fixtures/$name" "$fixtures/$name"
done
xcrun devicectl device copy to --device "$device" --source "$fixtures" \
    --destination Library/Caches/XLibDocumentPerformance \
    --domain-type appDataContainer --domain-identifier com.xlib.txtreader > "$output/transfer.log"
for sample in ${XLIB_EBOOK_DEVICE_SAMPLES:-ComicSmall ComicRAR5 ComicLarge ComicSolidLarge ComicGiant KindleLong KindleImages KindleIllustrated KindleHuff KindleKF8 KindleMixed}; do
    TEST_RUNNER_XLIB_DOCUMENT_PERF_FIXTURES=device-cache \
    TEST_RUNNER_XLIB_DOCUMENT_PERF_DEVICE=1 \
    TEST_RUNNER_XLIB_DOCUMENT_PERF_EXTENDED=1 \
    TEST_RUNNER_XLIB_DOCUMENT_PERF_RUNS="${XLIB_DOCUMENT_PERF_RUNS:-3}" \
    xcodebuild -project "$root/apps/ios/XLibReader.xcodeproj" -scheme XLibReader \
        -configuration Release -destination "platform=iOS,id=$device" \
        -derivedDataPath "$derived" -resultBundlePath "$output/$sample.xcresult" \
        -parallel-testing-enabled NO -only-testing:"XLibReaderTests/DocumentPerformanceTests/test$sample" \
        DEVELOPMENT_TEAM="$team" ENABLE_TESTABILITY=YES test-without-building > "$output/$sample.log" 2>&1
    python3 - "$output/$sample.log" "${XLIB_DOCUMENT_PERF_RUNS:-3}" <<'PY'
import json, sys
from pathlib import Path
log = Path(sys.argv[1]).read_text(errors="replace")
rows = [json.loads(line.split("XLIB_DOC_PERF ", 1)[1]) for line in log.splitlines() if "XLIB_DOC_PERF " in line]
if len(rows) != int(sys.argv[2]) or "** TEST EXECUTE SUCCEEDED **" not in log:
    raise SystemExit("Missing successful, non-skipped physical measurements: " + sys.argv[1])
PY
    printf 'Completed physical-device sample: %s\n' "$sample"
done
TEST_RUNNER_XLIB_DOCUMENT_PERF_FIXTURES=device-cache TEST_RUNNER_XLIB_DOCUMENT_PERF_DEVICE=1 \
xcodebuild -project "$root/apps/ios/XLibReader.xcodeproj" -scheme XLibReader \
    -configuration Release -destination "platform=iOS,id=$device" -derivedDataPath "$derived" \
    -resultBundlePath "$output/KindleBoundary.xcresult" -parallel-testing-enabled NO \
    -only-testing:XLibReaderTests/DocumentPerformanceTests/testKindleResourceBoundary \
    DEVELOPMENT_TEAM="$team" ENABLE_TESTABILITY=YES test-without-building > "$output/KindleBoundary.log" 2>&1
if [ "${XLIB_EBOOK_DEVICE_CHURN:-1}" = 1 ]; then
    TEST_RUNNER_XLIB_DOCUMENT_PERF_FIXTURES=device-cache \
    TEST_RUNNER_XLIB_DOCUMENT_PERF_DEVICE=1 \
    TEST_RUNNER_XLIB_DOCUMENT_PERF_EXTENDED=1 \
    xcodebuild -project "$root/apps/ios/XLibReader.xcodeproj" -scheme XLibReader \
        -configuration Release -destination "platform=iOS,id=$device" \
        -derivedDataPath "$derived" -resultBundlePath "$output/MixedSessions.xcresult" \
        -parallel-testing-enabled NO -only-testing:XLibReaderTests/DocumentPerformanceTests/testRepeatedMixedDocumentSessions \
        DEVELOPMENT_TEAM="$team" ENABLE_TESTABILITY=YES test-without-building > "$output/MixedSessions.log" 2>&1
fi
if [ -z "${XLIB_EBOOK_DEVICE_SAMPLES:-}" ] && [ "${XLIB_EBOOK_DEVICE_CHURN:-1}" = 1 ]; then
    manifest="${XLIB_EBOOK_DEVICE_MANIFEST:-$(dirname "$fixtures")/manifest.json}"
    if [ -n "${XLIB_DOCUMENT_DEVICE_BUDGET:-}" ]; then
        python3 "$root/apps/ios/Scripts/summarize-document-device.py" "$output" --ebook-manifest "$manifest" --budget "$XLIB_DOCUMENT_DEVICE_BUDGET"
    else
        python3 "$root/apps/ios/Scripts/summarize-document-device.py" "$output" --ebook-manifest "$manifest" --require-display-capture
    fi
fi
printf 'Physical-device results: %s\n' "$output"
