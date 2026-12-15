#!/bin/sh
set -eu

adb wait-for-device
boot_completed=""
for attempt in $(seq 1 60); do
  boot_completed="$(adb shell getprop sys.boot_completed | tr -d '\r')"
  if [ "$boot_completed" = "1" ]; then
    break
  fi
  sleep 5
done
if [ "$boot_completed" != "1" ]; then
  echo "Android 6 emulator did not finish booting."
  adb logcat -d -t 4000 > api23-logcat.txt || true
  exit 1
fi

adb install -r app/build/outputs/apk/debug/app-debug.apk
adb logcat -c
adb shell monkey -p com.peoplehub.app 1
sleep 15
adb logcat -d -t 6000 > api23-logcat.txt
adb shell dumpsys package com.peoplehub.app > api23-package.txt
adb shell dumpsys activity activities > api23-activities.txt

if grep -E 'FATAL EXCEPTION|NoClassDefFoundError|VerifyError|NoSuchMethodError|Unable to start.*com\.peoplehub\.app' api23-logcat.txt; then
  echo "Android 6 runtime crash detected."
  exit 1
fi
if ! grep -E 'mResumedActivity|topResumedActivity' api23-activities.txt | grep -F 'com.peoplehub.app/'; then
  echo "PeopleHub is not the resumed foreground activity after cold start."
  exit 1
fi
if ! grep -F 'com.google.firebase.provider.FirebaseInitProvider' api23-package.txt; then
  echo "Firebase initialization provider is not registered in the installed package."
  exit 1
fi

adb shell uiautomator dump /sdcard/peoplehub-ui.xml >/dev/null 2>&1
adb pull /sdcard/peoplehub-ui.xml api23-ui.xml >/dev/null 2>&1
if ! grep -E 'Log in|Email address|Create a new account' api23-ui.xml; then
  echo "Expected PeopleHub authentication UI was not visible after cold start."
  exit 1
fi
grep -E 'versionName|versionCode' api23-package.txt || true
