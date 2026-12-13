#!/usr/bin/env bash
# Runs inside the emulator job of .github/workflows/test-phone.yml.
set -euo pipefail
PKG=com.hectrvictorious.momsglasses
adb wait-for-device
adb shell 'while [ "$(getprop sys.boot_completed)" != 1 ]; do sleep 2; done'
adb logcat -G 16M || true
adb install -r -g out/old.apk
# Josh's app, Josh's Glasses, with the microphone and notifications allowed, and the pretend Visor it connects to.
adb install -r -g out/glasses.apk
adb install -r -g out/pretendvisor.apk
# As on her phone: allowed to run in the background. Installing apps it is not allowed yet, and the screen helper
# isn't there: her home screen's card sets both up at the start of e2e.py, as it will on her phone.
adb shell cmd deviceidle whitelist +$PKG
# Awake and unlocked for the whole run, as her phone is while Josh looks at it.
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard || true
adb shell svc power stayon true
adb shell settings put system screen_off_timeout 1800000
# Her phone's checks, then Josh's Glasses' (the sermon reader, then the glasses); all run, and any failing fails the job.
status=0
OLD=out/old.apk NEW=out/super-twila-9.0.1.apk HELPER=out/helper.apk OUT=testphone-out "${PY:-python3}" testphone/e2e.py || status=1
OUT=testphone-out "${PY:-python3}" testphone/rehearse_e2e.py || status=1
OUT=testphone-out "${PY:-python3}" testphone/glasses_e2e.py || status=1
exit $status
