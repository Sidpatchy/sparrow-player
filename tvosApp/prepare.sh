#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"

# Keep local development and simulator testing on the two-slice debug build.
# TestFlight needs only the optimized Apple TV device slice.
case "${1:-debug}" in
    debug) platform=appletvsimulator; task=assembleSparrowTheaterDebugXCFramework ;;
    release) platform=appletvos; task=linkReleaseFrameworkTvosArm64 ;;
    *) echo "Usage: bash tvosApp/prepare.sh [debug|release]" >&2; exit 2 ;;
esac

# The port retains the Compose resource task's iOS name.
mkdir -p Frameworks
BUILT_PRODUCTS_DIR="$PWD/Frameworks" UNLOCALIZED_RESOURCES_FOLDER_PATH=. \
    PLATFORM_NAME="$platform" ARCHS=arm64 \
    ../gradlew -p . --max-workers=1 -Pkotlin.native.disableCompilerDaemon=true \
        -Pkotlin.native.jvmArgs=-Xmx5g "$task" syncComposeResourcesForIos
test -d Frameworks/compose-resources/composeResources
output="$PWD/Frameworks/SparrowTheater.xcframework"
rm -rf "$output"
if [[ $platform == appletvos ]]; then
    xcodebuild -create-xcframework \
        -framework "$PWD/build/bin/tvosArm64/releaseFramework/SparrowTheater.framework" \
        -output "$output"
else
    ditto build/XCFrameworks/debug/SparrowTheater.xcframework "$output"
fi
xcodegen generate
