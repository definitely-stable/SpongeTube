#!/usr/bin/env bash
set -euo pipefail

# Retry only SDK provisioning, never an Android test or acceptance oracle.
# sdkmanager remains responsible for downloading/verifying official packages.
sdk_install_with_retry() {
  local manager="$1" package="$2" output="$3"
  shift 3
  local attempt log label status
  label="$(printf '%s' "$package" | tr ';' '_')"
  mkdir -p "$output"
  if "$@"; then
    return 0
  fi
  for attempt in 1 2 3; do
    log="$output/sdk-install-$label-attempt-$attempt.log"
    status=0
    timeout --kill-after=10s 180s "$manager" "$package" > "$log" 2>&1 || status=$?
    cat "$log"
    if [[ "$status" -eq 0 ]] && "$@"; then
      return 0
    fi
    printf 'SDK package %s attempt %s/3 did not qualify (exit=%s)\n' "$package" "$attempt" "$status" >&2
    if [[ "$attempt" -lt 3 ]]; then
      sleep "$((attempt * 5))"
    fi
  done
  echo "::error::SDK package $package failed provisioning after 3 attempts" >&2
  return 1
}

sdk_image_ready() {
  local dir="$1"
  # A directory alone may survive an interrupted SDK download.
  [[ -s "$dir/system.img" && -s "$dir/source.properties" ]]
}

emulator_services_ready() {
  local adb="$1" boot packages setting
  boot="$(timeout 10s "$adb" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" || return 1
  [[ "$boot" == "1" ]] || return 1
  packages="$(timeout 10s "$adb" shell pm path android 2>/dev/null | tr -d '\r')" || return 1
  [[ "$packages" =~ ^package:/[^[:space:]]+$ ]] || return 1
  # Read-only query: system providers may still be unavailable after boot.
  setting="$(timeout 10s "$adb" shell settings get global device_provisioned 2>/dev/null | tr -d '\r')" || return 1
  [[ "$setting" == "0" || "$setting" == "1" || "$setting" == "null" ]]
}

wait_for_emulator_services() {
  local adb="$1" stable=0
  while true; do
    if emulator_services_ready "$adb"; then
      stable=$((stable + 1))
      printf 'emulator services ready %s/3\n' "$stable"
      if [[ "$stable" -eq 3 ]]; then
        return 0
      fi
    else
      stable=0
      echo "emulator services not ready"
    fi
    sleep 2
  done
}

# The same helpers are exercised with fake SDK/ADB commands in host CI.
if [[ "${BASH_SOURCE[0]}" != "$0" ]]; then
  return 0
fi

API_LEVEL="${1:?api level required}"
AVD_NAME="${2:?avd name required}"
OUTPUT_DIR="${3:?output directory required}"
BOOT_TIMEOUT_SECONDS="${4:-}"
if [[ -z "$BOOT_TIMEOUT_SECONDS" ]]; then
  if (( API_LEVEL <= 23 )); then
    BOOT_TIMEOUT_SECONDS=420
  else
    BOOT_TIMEOUT_SECONDS=240
  fi
fi

SDK_ROOT="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
if [[ -z "$SDK_ROOT" ]]; then
  echo "::error::ANDROID_SDK_ROOT/ANDROID_HOME is not set"
  exit 1
fi

SDKMANAGER="$SDK_ROOT/cmdline-tools/latest/bin/sdkmanager"
AVDMANAGER="$SDK_ROOT/cmdline-tools/latest/bin/avdmanager"
ADB="$SDK_ROOT/platform-tools/adb"
EMULATOR="$SDK_ROOT/emulator/emulator"
IMAGE="system-images;android-${API_LEVEL};google_apis;x86_64"
AVD_HOME="${RUNNER_TEMP:-/tmp}/spongetube-avd-${API_LEVEL}-${AVD_NAME}"

test -x "$SDKMANAGER"
test -x "$AVDMANAGER"
mkdir -p "$OUTPUT_DIR" "$AVD_HOME"

yes | "$SDKMANAGER" --licenses >/dev/null || true

sdk_install_with_retry "$SDKMANAGER" "platform-tools" "$OUTPUT_DIR" test -x "$ADB"
sdk_install_with_retry "$SDKMANAGER" "emulator" "$OUTPUT_DIR" test -x "$EMULATOR"
sdk_install_with_retry "$SDKMANAGER" "$IMAGE" "$OUTPUT_DIR" sdk_image_ready \
  "$SDK_ROOT/system-images/android-${API_LEVEL}/google_apis/x86_64"

export ANDROID_AVD_HOME="$AVD_HOME"
export PATH="$SDK_ROOT/platform-tools:$SDK_ROOT/emulator:$PATH"

if [[ -n "${GITHUB_PATH:-}" ]]; then
  echo "$SDK_ROOT/platform-tools" >> "$GITHUB_PATH"
  echo "$SDK_ROOT/emulator" >> "$GITHUB_PATH"
fi
if [[ -n "${GITHUB_ENV:-}" ]]; then
  echo "ANDROID_AVD_HOME=$AVD_HOME" >> "$GITHUB_ENV"
fi

echo "no" | "$AVDMANAGER" create avd \
  --force \
  --name "$AVD_NAME" \
  --package "$IMAGE" \
  --device "pixel_5" \
  --path "$AVD_HOME/$AVD_NAME.avd"

test -f "$AVD_HOME/$AVD_NAME.ini"

if [[ -e /dev/kvm ]]; then
  sudo chmod 666 /dev/kvm
fi

"$ADB" start-server
"$EMULATOR" \
  -avd "$AVD_NAME" \
  -no-window \
  -no-audio \
  -no-boot-anim \
  -no-snapshot \
  -accel on \
  -cores 2 \
  -memory 2048 \
  -gpu swiftshader_indirect \
  > "$OUTPUT_DIR/emulator.log" 2>&1 &
EMULATOR_PID=$!
echo "$EMULATOR_PID" > "$OUTPUT_DIR/emulator.pid"

for attempt in {1..90}; do
  if ! kill -0 "$EMULATOR_PID" 2>/dev/null; then
    cat "$OUTPUT_DIR/emulator.log"
    exit 1
  fi
  if "$ADB" devices | grep -Eq '^emulator-[0-9]+[[:space:]]+device$'; then
    break
  fi
  sleep 1
done

export -f emulator_services_ready wait_for_emulator_services
if ! timeout "$BOOT_TIMEOUT_SECONDS" bash -o pipefail -c \
  'wait_for_emulator_services "$1"' _ "$ADB" \
  > "$OUTPUT_DIR/service-readiness.log" 2>&1; then
  echo "::error::emulator API $API_LEVEL did not reach stable service readiness within ${BOOT_TIMEOUT_SECONDS}s"
  cat "$OUTPUT_DIR/service-readiness.log" || true
  timeout 10s "$ADB" devices -l || true
  timeout 15s "$ADB" shell getprop > "$OUTPUT_DIR/getprop-timeout.txt" 2>&1 || true
  timeout 15s "$ADB" logcat -d -v threadtime > "$OUTPUT_DIR/logcat-timeout.txt" 2>&1 || true
  tail -n 200 "$OUTPUT_DIR/emulator.log" || true
  exit 124
fi
cat "$OUTPUT_DIR/service-readiness.log"

"$ADB" shell settings put global window_animation_scale 0
"$ADB" shell settings put global transition_animation_scale 0
"$ADB" shell settings put global animator_duration_scale 0

"$ADB" shell getprop ro.build.version.sdk | tr -d '\r' > "$OUTPUT_DIR/device-api.txt"
"$ADB" shell getprop ro.build.fingerprint | tr -d '\r' > "$OUTPUT_DIR/device-fingerprint.txt"
"$ADB" shell getprop ro.product.model | tr -d '\r' > "$OUTPUT_DIR/device-model.txt"
"$ADB" shell getprop ro.product.cpu.abi | tr -d '\r' > "$OUTPUT_DIR/device-abi.txt"

ACTUAL_API="$(cat "$OUTPUT_DIR/device-api.txt")"
if [[ "$ACTUAL_API" != "$API_LEVEL" ]]; then
  echo "::error::expected API $API_LEVEL, emulator reports $ACTUAL_API"
  exit 1
fi
