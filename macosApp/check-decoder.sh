#!/bin/bash
set -euo pipefail

app=$1
libraries="$app/Contents/app/resources"
work=$(mktemp -d)
trap 'rm -r "$work"' EXIT
test -f "$libraries/libjniavformat.dylib"
test -f "$libraries/libjnijavacpp.dylib"
test "$(lipo -archs "$libraries/libSparrowMac.dylib")" = "$(uname -m)"

python3 - "$work/audio.wav" <<'PY'
import sys
import wave

with wave.open(sys.argv[1], "wb") as audio:
    audio.setparams((1, 2, 8000, 0, "NONE", "not compressed"))
    audio.writeframes(bytes(16000))
PY

cat > "$work/CheckDecoder.java" <<'JAVA'
import java.nio.file.Path;
import com.sidpatchy.sparrow.player.MacPlatform;
import org.bytedeco.javacpp.Loader;
import org.bytedeco.javacv.FFmpegFrameGrabber;

class CheckDecoder {
    public static void main(String[] args) throws Exception {
        if (!MacPlatform.INSTANCE.getAvailable()) {
            throw new IllegalStateException("Sparrow's bundled macOS integration library could not load");
        }
        MacPlatform.INSTANCE.reduceMotion();
        System.out.println("Loaded Sparrow's macOS platform integration.");
        try (var decoder = new FFmpegFrameGrabber(args[0])) {
            decoder.start();
            if (decoder.getSampleRate() != 8000 || decoder.grabSamples() == null) {
                throw new IllegalStateException("Sparrow's packaged FFmpeg could not decode the test WAV");
            }
        }
        var libraryRoot = Path.of(args[1]).toRealPath();
        var loaded = Loader.getLoadedLibraries();
        if (loaded.isEmpty() || loaded.values().stream().map(Path::of).anyMatch(path -> !path.startsWith(libraryRoot))) {
            throw new IllegalStateException("The Mac decoder must load dylibs directly from the app bundle: " + loaded);
        }
        System.out.println("Decoded audio using Sparrow's bundled macOS libraries.");
    }
}
JAVA

"$JAVA_HOME/bin/java" --enable-native-access=ALL-UNNAMED \
    "-Dcompose.application.resources.dir=$libraries" "-Djava.library.path=$libraries" -Dorg.bytedeco.javacpp.pathsFirst=true \
    -Dorg.bytedeco.javacpp.cacheLibraries=false -Dorg.bytedeco.javacpp.canCreateSymbolicLink=false \
    -cp "$app/Contents/app/*" "$work/CheckDecoder.java" "$work/audio.wav" "$libraries"
