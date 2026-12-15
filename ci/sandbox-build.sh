# Build recipes-android's unsigned release APK on a free Vercel sandbox, for when GitHub Actions won't run
# (2026-12-15: Ari-Zerner's private repos refused for billing). Signing stays on the box: publish.sh --apk.
# Run from the box with ci/build.sh N (it uploads a git archive and runs this with VERSION_CODE=N).
set -euo pipefail
cd /vercel/work
if ! java -version 2>&1 | grep -q '"17'; then
  if command -v apt-get >/dev/null; then sudo apt-get update -qq && sudo apt-get install -y -qq openjdk-17-jdk-headless unzip >/dev/null
  else sudo dnf install -y -q java-17-amazon-corretto-devel unzip >/dev/null; fi
fi
export ANDROID_HOME=$PWD/sdk; mkdir -p $ANDROID_HOME/cmdline-tools
curl -sSLo ct.zip https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip
unzip -q ct.zip -d $ANDROID_HOME/cmdline-tools && mv $ANDROID_HOME/cmdline-tools/cmdline-tools $ANDROID_HOME/cmdline-tools/latest
yes | $ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager --licenses >/dev/null 2>&1 || true
$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager "platforms;android-35" "build-tools;35.0.0" >/dev/null
curl -sSLo g.zip https://services.gradle.org/distributions/gradle-8.10.2-bin.zip && unzip -q g.zip
cd recipes-android
export VERSION_NAME=0.1.$VERSION_CODE
../gradle-8.10.2/bin/gradle --no-daemon -q :app:assembleRelease 2>&1 | tail -40
mkdir -p ../out && cp app/build/outputs/apk/release/*.apk ../out/recipes-unsigned.apk
ls -la ../out
