#!/usr/bin/env bash
# Prepares the Android toolchain (JDK + SDK) when the sandbox lost it, then runs Gradle.
# Usage: bash tools/build.sh [gradle tasks...]   (default: assembleDebug)
set -u

SDK=${ANDROID_HOME:-/home/openhands/android-sdk}
JDK=/usr/lib/jvm/java-21-openjdk-amd64
SDK_PLATFORM=android-37.0
CMDLINE_URL=https://dl.google.com/android/repository/commandlinetools-linux-13114758_latest.zip

if [ ! -x "$JDK/bin/java" ]; then
    echo "== installing JDK 21"
    sudo -n apt-get update -qq
    sudo -n DEBIAN_FRONTEND=noninteractive apt-get install -y -qq openjdk-21-jdk-headless unzip
fi
export JAVA_HOME=$JDK

if [ ! -x "$SDK/cmdline-tools/latest/bin/sdkmanager" ]; then
    echo "== installing Android command line tools"
    mkdir -p "$SDK/cmdline-tools"
    curl -sS --max-time 600 -o /tmp/cmdline.zip "$CMDLINE_URL"
    unzip -q -o /tmp/cmdline.zip -d "$SDK/cmdline-tools"
    mv "$SDK/cmdline-tools/cmdline-tools" "$SDK/cmdline-tools/latest"
    yes | "$SDK/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$SDK" --licenses >/dev/null
fi

if [ ! -d "$SDK/platforms/$SDK_PLATFORM" ] || [ ! -d "$SDK/build-tools/37.0.0" ]; then
    echo "== installing platform $SDK_PLATFORM"
    "$SDK/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$SDK" \
        "platform-tools" "platforms;$SDK_PLATFORM" "build-tools;37.0.0"
fi
export ANDROID_HOME=$SDK

cd "$(dirname "$0")/.."
echo "sdk.dir=$SDK" > local.properties
tasks=${*:-assembleDebug}
echo "== gradle $tasks"
./gradlew --no-daemon $tasks
