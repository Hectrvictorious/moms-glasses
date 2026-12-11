#!/usr/bin/env bash
# Runs inside the emulator job of .github/workflows/test-phone.yml.
set -euo pipefail
PKG=com.hectrvictorious.momsglasses
adb wait-for-device
adb shell 'while [ "$(getprop sys.boot_completed)" != 1 ]; do sleep 2; done'
adb logcat -G 16M || true
adb install -r -g out/old.apk
# As on her phone: allowed to run in the background, and to install its own updates.
adb shell cmd deviceidle whitelist +$PKG
adb shell appops set $PKG REQUEST_INSTALL_PACKAGES allow
OLD=out/old.apk NEW=out/super-twila-9.0.1.apk OUT=testphone-out "${PY:-python3}" testphone/e2e.py
