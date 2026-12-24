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
# Her phone's whole log, kept on this side too: if the emulator itself stops, its last lines are still here.
mkdir -p testphone-out
adb logcat -v threadtime > testphone-out/logcat.txt 2>/dev/null &
LOGCAT=$!
alive() { [ "$(adb get-state 2>/dev/null)" = device ]; }
gone() {
  echo "The test phone itself stopped (the emulator is gone). Its last log lines:"
  tail -n 80 testphone-out/logcat.txt | cut -c1-240
}
# ONLY_GLASSES=true leaves hers out, for another try at the rest. Her phone's checks, then Josh's Glasses' (the sermon reader, then the glasses); all run, and any failing fails the job.
status=0
[ "${ONLY_GLASSES:-}" = true ] || OLD=out/old.apk NEW=out/super-twila-9.0.1.apk HELPER=out/helper.apk OUT=testphone-out "${PY:-python3}" testphone/e2e.py || status=1
if alive; then
  OUT=testphone-out "${PY:-python3}" testphone/rehearse_e2e.py || status=1
  OLD_GLASSES=out/glasses.apk NEW_GLASSES=out/joshs-glasses-9.0.1.apk OUT=testphone-out "${PY:-python3}" testphone/glasses_e2e.py || status=1
fi
alive || { status=1; gone; }
kill $LOGCAT 2>/dev/null || true
exit $status
