// Loaded by the Sparrow Jenkins job after the player repository is checked out
// in source/sparrow-player. Both platforms build the same player and SDK revisions.

def prepareWorkspaces() {
    stage('Prepare platform workspaces') {
        dir('source/sparrow-sdk') {
            deleteDir()
            sh 'git clone --branch main https://github.com/Sidpatchy/sparrow-sdk.git .'
        }
        dir('artifacts') {
            deleteDir()
        }
        dir('android/sparrow-player') {
            deleteDir()
        }
        dir('android/sparrow-sdk') {
            deleteDir()
        }
        dir('ios') {
            deleteDir()
        }
        sh '''
            set -eu
            mkdir -p artifacts android ios
            for platform in android ios; do
                mkdir -p "$platform/sparrow-player" "$platform/sparrow-sdk"
                cp -a source/sparrow-player/. "$platform/sparrow-player/"
                cp -a source/sparrow-sdk/. "$platform/sparrow-sdk/"
            done
            echo "Player revision: $(git -C source/sparrow-player rev-parse HEAD)"
            echo "SDK revision: $(git -C source/sparrow-sdk rev-parse HEAD)"
        '''
    }
}

def buildAndroid() {
    withEnv(["ANDROID_HOME=${pwd()}/android/android-sdk"]) {
        stage('Android: Check signing key') {
            sh '''
                set +x
                set -eu
                KEY_DIR="$HOME/.local/share/sparrow/android-signing"
                if [ ! -s "$KEY_DIR/sparrow.p12" ] || [ ! -s "$KEY_DIR/password" ] || [ ! -s "$KEY_DIR/certificate.sha256" ]; then
                    echo "Restore the existing Sparrow Android signing key before releasing an APK." >&2
                    exit 1
                fi
                echo "Sparrow signing certificate SHA-256:"
                cat "$KEY_DIR/certificate.sha256"
            '''
        }

        stage('Android: Prepare SDK') {
            sh '''
                set -eu
                test -x "$JAVA_HOME/bin/java"
                mkdir -p "$ANDROID_HOME/cmdline-tools"
                SDK_MANAGER="$ANDROID_HOME/cmdline-tools/17093898/bin/sdkmanager"
                if [ ! -x "$SDK_MANAGER" ]; then
                    tmp=$(mktemp -d)
                    trap 'rm -rf "$tmp"' EXIT
                    curl --fail --location --retry 3 https://dl.google.com/android/repository/commandlinetools-linux-17093898_latest.zip -o "$tmp/tools.zip"
                    echo "004febf4fc1c08a429c3a8bb9811ce5b48c69652  $tmp/tools.zip" | sha1sum -c -
                    unzip -q "$tmp/tools.zip" -d "$tmp"
                    mv "$tmp/cmdline-tools" "$ANDROID_HOME/cmdline-tools/17093898"
                fi
                yes | "$SDK_MANAGER" --sdk_root="$ANDROID_HOME" --licenses >/dev/null
                "$SDK_MANAGER" --sdk_root="$ANDROID_HOME" "platforms;android-37.0" "build-tools;37.0.0"
            '''
        }

        stage('Android: Build APK') {
            dir('android/sparrow-player') {
                sh './gradlew --no-daemon :androidApp:assembleRelease'
            }
        }

        stage('Android: Sign and archive APK') {
            sh '''
                set +x
                set -eu
                KEY_DIR="$HOME/.local/share/sparrow/android-signing"
                TOOLS="$ANDROID_HOME/build-tools/37.0.0"
                APK=android/sparrow-player/androidApp/build/outputs/apk/release/androidApp-release-unsigned.apk
                SIGNED=artifacts/Sparrow-android-signed.apk
                test -s "$APK"
                "$TOOLS/zipalign" -c -P 16 4 "$APK"
                "$TOOLS/apksigner" sign \\
                    --ks "$KEY_DIR/sparrow.p12" --ks-type PKCS12 \\
                    --ks-key-alias sparrow-android \\
                    --ks-pass "file:$KEY_DIR/password" --key-pass "file:$KEY_DIR/password" \\
                    --v4-signing-enabled false --out "$SIGNED" "$APK"
                "$TOOLS/zipalign" -c -P 16 4 "$SIGNED"
                "$TOOLS/apksigner" verify --verbose --print-certs "$SIGNED" > android/signature.txt
                cat android/signature.txt
                actual=$(awk '/certificate SHA-256 digest:/ {print $NF}' android/signature.txt | sort -u)
                expected=$(cat "$KEY_DIR/certificate.sha256")
                test "$actual" = "$expected"
                "$TOOLS/aapt2" dump badging "$SIGNED" | sed -n '1p'
                sha256sum "$SIGNED"
            '''
            archiveArtifacts artifacts: 'artifacts/Sparrow-android-signed.apk', fingerprint: true
        }
    }
}

def buildIOS() {
    // The previous Sparrow-iOS job used 1000 + its build number.
    // Start a new range so App Store Connect accepts the consolidated builds.
    withEnv(["IOS_BUILD_NUMBER=${2000 + env.BUILD_NUMBER.toInteger()}"]) {
        stage('iOS: Configure version') {
            dir('ios/sparrow-player') {
                sh '''
                    set -eu
                    VERSION=$(awk '$1 == "MARKETING_VERSION:" {print $2; exit}' iosApp/project.yml)
                    test -n "$VERSION"
                    mkdir -p iosApp/Configuration
                    cat > iosApp/Configuration/Config.xcconfig <<EOF
PRODUCT_NAME = Sparrow
PRODUCT_BUNDLE_IDENTIFIER = com.sidpatchy.sparrow.player
MARKETING_VERSION = $VERSION
CURRENT_PROJECT_VERSION = $IOS_BUILD_NUMBER
IPHONEOS_DEPLOYMENT_TARGET = 17.0
INFOPLIST_FILE = Info.plist
TARGETED_DEVICE_FAMILY = 1,2
ASSETCATALOG_COMPILER_APPICON_NAME = AppIcon
EOF
                    echo "Sparrow version: $VERSION ($IOS_BUILD_NUMBER)"
                '''
            }
        }

        stage('iOS: Build unsigned IPA') {
            dir('ios/sparrow-player') {
                sh '''
                    set -eu
                    xcross compose build \\
                        --configuration release \\
                        --ios-app-dir iosApp/ \\
                        --entry swift \\
                        --bundle-id com.sidpatchy.sparrow.player \\
                        --app-name Sparrow \\
                        --ipa \\
                        --verbose
                    cp build/xcross-ios/Sparrow.ipa ../../artifacts/Sparrow-unsigned.ipa
                '''
            }
        }

        stage('iOS: Validate unsigned IPA') {
            sh '''
                set -eu
                python3 - artifacts/Sparrow-unsigned.ipa <<'PY'
import os
import plistlib
import sys
import tempfile
import zipfile
from pathlib import Path

ipa = Path(sys.argv[1])
build_number = os.environ["IOS_BUILD_NUMBER"]
app_plist = "Payload/Sparrow.app/Info.plist"
framework_plist = "Payload/Sparrow.app/Frameworks/SparrowPlayer.framework/Info.plist"
app_id = "com.sidpatchy.sparrow.player"
framework_id = app_id + ".framework"

with tempfile.NamedTemporaryFile(dir=ipa.parent, suffix=".ipa", delete=False) as temporary:
    repaired = Path(temporary.name)

try:
    with zipfile.ZipFile(ipa) as source, zipfile.ZipFile(repaired, "w") as target:
        assert source.testzip() is None, "Invalid unsigned IPA"
        app = plistlib.loads(source.read(app_plist))
        framework = plistlib.loads(source.read(framework_plist))
        assert app["CFBundleIdentifier"] == app_id
        assert app["CFBundlePackageType"] == "APPL"
        assert framework["CFBundlePackageType"] == "FMWK"
        app["CFBundleVersion"] = build_number
        framework["CFBundleIdentifier"] = framework_id
        replacements = {app_plist: app, framework_plist: framework}

        for entry in source.infolist():
            assert "_CodeSignature/" not in entry.filename, "Repair before signing"
            data = source.read(entry)
            if entry.filename in replacements:
                fmt = plistlib.FMT_BINARY if data.startswith(b"bplist") else plistlib.FMT_XML
                data = plistlib.dumps(replacements[entry.filename], fmt=fmt)
            target.writestr(entry, data)
        target.comment = source.comment

    with zipfile.ZipFile(repaired) as archive:
        assert archive.testzip() is None
        identifiers = {}
        for entry in archive.namelist():
            if entry.endswith("/Info.plist"):
                identity = plistlib.loads(archive.read(entry)).get("CFBundleIdentifier")
                if identity:
                    assert identity not in identifiers, f"Duplicate bundle identifier: {identity}"
                    identifiers[identity] = entry
                    print(f"{entry}: {identity}")
        assert identifiers[app_id] == app_plist
        assert identifiers[framework_id] == framework_plist
        assert plistlib.loads(archive.read(app_plist))["CFBundleVersion"] == build_number
    os.chmod(repaired, ipa.stat().st_mode & 0o777)
    os.replace(repaired, ipa)
    print(f"Validated unsigned IPA, build {build_number}")
finally:
    repaired.unlink(missing_ok=True)
PY
            '''
            archiveArtifacts artifacts: 'artifacts/Sparrow-unsigned.ipa', fingerprint: true
        }

        stage('iOS: Sign IPA') {
            withCredentials([
                file(credentialsId: 'asc-distribution-cert', variable: 'ASC_DIST_CERT'),
                file(credentialsId: 'asc-distribution-key', variable: 'ASC_DIST_KEY'),
                file(credentialsId: 'asc-provisioning-profile', variable: 'ASC_PROFILE')
            ]) {
                sh '''
                    set +x
                    set -eu
                    zsign \\
                        -k "$ASC_DIST_KEY" \\
                        -c "$ASC_DIST_CERT" \\
                        -m "$ASC_PROFILE" \\
                        -o artifacts/Sparrow-signed.ipa \\
                        artifacts/Sparrow-unsigned.ipa
                    test -s artifacts/Sparrow-signed.ipa
                    unzip -tq artifacts/Sparrow-signed.ipa
                '''
            }
        }

        if (params.ARCHIVE_SIGNED_IPA) {
            stage('iOS: Archive signed IPA') {
                archiveArtifacts artifacts: 'artifacts/Sparrow-signed.ipa', fingerprint: true
            }
        }

        if (params.UPLOAD_TO_TESTFLIGHT) {
            stage('iOS: Publish to TestFlight') {
                withCredentials([
                    string(credentialsId: 'asc-key-id', variable: 'ASC_KEY_ID'),
                    string(credentialsId: 'asc-issuer-id', variable: 'ASC_ISSUER_ID'),
                    file(credentialsId: 'asc-private-key', variable: 'ASC_PRIVATE_KEY')
                ]) {
                    sh '''
                        set +x
                        set -eu
                        xcross auth \\
                            --issuer-id "$ASC_ISSUER_ID" \\
                            --key-id "$ASC_KEY_ID" \\
                            --private-key "$ASC_PRIVATE_KEY"
                        xcross upload artifacts/Sparrow-signed.ipa
                    '''
                }
            }
        }
    }
}

withEnv([
    'JAVA_HOME=/usr/lib/jvm/java-25-openjdk-amd64',
    "PATH+SPARROW=${env.HOME}/.local/share/swiftly/bin:${env.HOME}/.local/bin:/usr/local/bin:/usr/lib/jvm/java-25-openjdk-amd64/bin"
]) {
    prepareWorkspaces()
    stage('Build Android and iOS') {
        parallel(
            'Android': { buildAndroid() },
            'iOS': { buildIOS() },
            failFast: false
        )
    }
}
