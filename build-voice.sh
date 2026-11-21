#!/usr/bin/env bash
# Builds out/byd-assistant-songplus.apk with Docker only (no Android Studio, no GitHub).
# First run: downloads Gradle, the Android SDK parts and the libraries (~2 GB, 10-20 min). Later runs are quick.
# Keep the signing/ folder: every update must be signed with the same key or Android refuses to install it.
set -euo pipefail
cd "$(dirname "$0")"
mkdir -p signing out

docker build -q -f voice-builder.Dockerfile -t byd-voice-builder . >/dev/null

if [ ! -f signing/voice.keystore ]; then
  PW=$(openssl rand -hex 16)
  docker run --rm -v "$PWD/signing:/s" byd-voice-builder keytool -genkeypair -storetype PKCS12 -keystore /s/voice.keystore \
    -alias voice -keyalg RSA -keysize 2048 -validity 10000 -storepass "$PW" -keypass "$PW" \
    -dname "CN=BYD Assistant NG Song PLUS" >/dev/null 2>&1
  echo "$PW" > signing/voice.pass
  chmod 600 signing/*
  echo "Created a signing key in signing/ — back it up."
fi
PW=$(cat signing/voice.pass)
printf 'KEY_ALIAS=voice\nKEY_PASSWORD=%s\nSTORE_FILE=../signing/voice.keystore\n' "$PW" > app/signing.properties
chmod 600 app/signing.properties

# The project reads git tags for beta numbering; give it an empty repository.
[ -d .git ] || docker run --rm -v "$PWD:/src" byd-voice-builder git init -q /src

# Anything given to this script is handed to Gradle, which is how the update server is baked in:
#   ./build-voice.sh -Passistant.updateUrl=https://host/path/api/app/voice/releases -Passistant.updateToken=<token>
# The token is printed hidden, so a build line can be pasted into a terminal that is being watched.
if [ "$#" -gt 0 ]; then
  echo "Gradle arguments: $(printf '%s\n' "$@" | sed 's/\(-Passistant\.updateToken=\).*/\1<hidden>/' | tr '\n' ' ')"
fi

# Song PLUS 1.7.6: the update server's address and this car's token live beside the signing key, in signing/update.env
# (two lines, ASSISTANT_UPDATE_URL=... and ASSISTANT_UPDATE_TOKEN=..., never committed). Read here so that every build,
# including the plain ./build-voice.sh that publish.sh runs, can update itself: 1.7.5 was built without them and lost its
# Update button. Only these two names are read; the file is not run as a script. What is already in the environment wins.
if [ -f signing/update.env ]; then
  while IFS='=' read -r key value; do
    case "$key" in
      ASSISTANT_UPDATE_URL)   [ -n "${ASSISTANT_UPDATE_URL:-}" ]   || export ASSISTANT_UPDATE_URL="$value" ;;
      ASSISTANT_UPDATE_TOKEN) [ -n "${ASSISTANT_UPDATE_TOKEN:-}" ] || export ASSISTANT_UPDATE_TOKEN="$value" ;;
    esac
  done < signing/update.env
fi
case " $* " in *" -Passistant.updateUrl="*) HAS_UPDATE_URL=1 ;; *) HAS_UPDATE_URL=0 ;; esac
if [ -n "${ASSISTANT_UPDATE_URL:-}" ] || [ "$HAS_UPDATE_URL" = "1" ]; then
  echo "Update server: set (token: $([ -n "${ASSISTANT_UPDATE_TOKEN:-}" ] && echo present || case " $* " in *" -Passistant.updateToken="*) echo present ;; *) echo MISSING ;; esac))"
else
  echo "WARNING: no update server for this build (no signing/update.env, no -Passistant.updateUrl): the app will have NO Update button."
fi

# The unit tests run first, on the same compiled code: a failing test stops the build, so a broken command never
# reaches the car. SKIP_TESTS=1 ./build-voice.sh ... builds without them (for an emergency fix only).
if [ "${SKIP_TESTS:-0}" = "1" ]; then
  GRADLE_TASKS="assembleRelease"
  echo "Unit tests skipped (SKIP_TESTS=1)."
else
  GRADLE_TASKS="testDebugUnitTest assembleRelease"
  echo "Running the unit tests first, then building the APK."
fi

docker run --rm -v "$PWD:/src" -v byd-voice-gradle:/root/.gradle -v byd-voice-sdk:/opt/android-sdk \
  -e ASSISTANT_UPDATE_URL -e ASSISTANT_UPDATE_TOKEN -e GRADLE_TASKS="$GRADLE_TASKS" byd-voice-builder \
  bash -c 'chmod +x gradlew && ./gradlew --no-daemon --console=plain $GRADLE_TASKS "$@"' gradle "$@"

APK=$(ls -t app/build/outputs/apk/release/*.apk | head -n1)
cp "$APK" out/byd-assistant-songplus.apk
echo "APK: $PWD/out/byd-assistant-songplus.apk"
