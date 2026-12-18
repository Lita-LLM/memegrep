#!/usr/bin/env bash
set -euo pipefail
mkdir -p /workspace/tooling
cd /workspace/tooling
fetch() {
    local url="$1" file="$2" checksum="$3"
    if [[ ! -f "$file" ]]; then
        curl --retry 2 -fsSL "$url" -o "$file.part"
        mv "$file.part" "$file"
    fi
    echo "$checksum  $file" | sha256sum -c -
}
if [[ ! -x jdk/bin/javac ]]; then
    fetch https://github.com/adoptium/temurin17-binaries/releases/download/jdk-17.0.14%2B7/OpenJDK17U-jdk_x64_linux_hotspot_17.0.14_7.tar.gz jdk.tar.gz a3af83983fb94dd7d11b13ba2dba0fb6819dc2caaf87e6937afd22ad4680ae9a
    mkdir -p jdk
    tar xf jdk.tar.gz -C jdk --strip-components=1
fi
base=https://dl.google.com/android/repository
if [[ ! -f sdk/platforms/android-36/android.jar ]]; then
    fetch "$base/platform-36_r02.zip" platform-36_r02.zip 37607369a28c5b640b3a7998868d45898ebcb777565a0e85f9acf36f29631d2e
    mkdir -p sdk/platforms
    unzip -qo platform-36_r02.zip -d sdk/platforms
fi
if [[ ! -x sdk/build-tools/35.0.0/aapt ]]; then
    fetch "$base/build-tools_r35_linux.zip" build-tools_r35_linux.zip bd3a4966912eb8b30ed0d00b0cda6b6543b949d5ffe00bea54c04c81e1561d88
    mkdir -p sdk/build-tools
    unzip -qo build-tools_r35_linux.zip -d sdk/build-tools
    mv sdk/build-tools/android-15 sdk/build-tools/35.0.0
fi
if [[ ! -x sdk/platform-tools/adb ]]; then
    fetch "$base/platform-tools_r37.0.3-linux.zip" platform-tools_r37.0.3-linux.zip 214548146cadb2ca3508143d8a1d4be4c59de5bb837253e3ede89ed74cf450d1
    unzip -qo platform-tools_r37.0.3-linux.zip -d sdk
fi
cat > /workspace/tooling/env <<'ENV'
export JAVA_HOME=/workspace/tooling/jdk ANDROID_HOME=/workspace/tooling/sdk GRADLE_USER_HOME=/workspace/tooling/gradle-home
export ANDROID_USER_HOME=/workspace/tooling/android-user
export ANDROID_AVD_HOME=$ANDROID_USER_HOME/avd ANDROID_EMULATOR_HOME=$ANDROID_USER_HOME
export HOME=/workspace/tooling/home
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/emulator:$ANDROID_HOME/platform-tools:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH"
export GRADLE_OPTS="-Djavax.net.ssl.trustStore=/etc/ssl/certs/java/cacerts"
if [[ -n "${HTTPS_PROXY:-}" ]]; then
    export GRADLE_OPTS="$GRADLE_OPTS $(python3 -c 'import os,urllib.parse as u;p=u.urlparse(os.environ["HTTPS_PROXY"]);print("-Dhttps.proxyHost=%s -Dhttps.proxyPort=%s"%(p.hostname,p.port or 80))')"
fi
ENV
source /workspace/tooling/env
mkdir -p "$ANDROID_AVD_HOME" "$HOME/.android"
cd /workspace/memegrep
python3 server/models.py clip ocr
