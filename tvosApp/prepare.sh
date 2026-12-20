#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"

# The port retains the Compose resource task's iOS name. The shared resources
# are identical in the two tvOS slices.
mkdir -p Frameworks
BUILT_PRODUCTS_DIR="$PWD/Frameworks" UNLOCALIZED_RESOURCES_FOLDER_PATH=. \
    PLATFORM_NAME=appletvsimulator ARCHS=arm64 \
    ../gradlew -p . --max-workers=1 -Pkotlin.native.disableCompilerDaemon=true \
        -Pkotlin.native.jvmArgs=-Xmx5g assembleSparrowTheaterDebugXCFramework syncComposeResourcesForIos
test -d Frameworks/compose-resources/composeResources
ditto build/XCFrameworks/debug/SparrowTheater.xcframework Frameworks/SparrowTheater.xcframework
xcodegen generate
