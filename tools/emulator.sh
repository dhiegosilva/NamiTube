#!/usr/bin/env bash
# Creates (once) and starts an emulator, installs the debug APK and starts the app.
#   tools/emulator.sh            car unit look-alike: Android 10, 32-bit x86, 1280x720 landscape, 2 GB RAM
#   tools/emulator.sh --phone    phone: Android 14, 1080x2400 portrait (rotate it, use split screen and picture-in-picture)
#   add --no-install to only start it.  Only one emulator at a time (RAM); the emulator is addressed by its serial, so a connected TV does not matter.
set -eu
SDK="${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}"; DIR="$HOME/.android/avd"
PHONE=no; INSTALL=yes
for a in "$@"; do case "$a" in --phone) PHONE=yes;; --no-install) INSTALL=no;; esac; done
if [ $PHONE = yes ]; then
  AVD=NamiTube_Phone_API34; PKG="system-images;android-34;google_apis;x86_64"; SYS=system-images/android-34/google_apis/x86_64/
  ABI=x86_64; W=1080; H=2400; DPI=420; RAM=2048; TAG=google_apis; TARGET=android-34; SCALE=0.35
else
  AVD=CarUnit_API29; PKG="system-images;android-29;default;x86"; SYS=system-images/android-29/default/x86/
  ABI=x86; W=1280; H=720; DPI=160; RAM=2048; TAG=default; TARGET=android-29; SCALE=0.7
fi
if [ ! -d "$SDK/$SYS" ]; then yes | "$SDK/cmdline-tools/latest/bin/sdkmanager" --install "$PKG"; fi
if [ ! -d "$DIR/$AVD.avd" ]; then   # avdmanager is unreliable with a too new JDK, so the files are written directly
  mkdir -p "$DIR/$AVD.avd"
  printf 'avd.ini.encoding=UTF-8\npath=%s\npath.rel=avd/%s.avd\ntarget=%s\n' "$DIR/$AVD.avd" "$AVD" "$TARGET" > "$DIR/$AVD.ini"
  cat > "$DIR/$AVD.avd/config.ini" <<CFG
AvdId=$AVD
PlayStore.enabled=no
abi.type=$ABI
avd.ini.displayname=$AVD
disk.dataPartition.size=6G
hw.cpu.arch=$ABI
hw.cpu.ncore=4
hw.ramSize=$RAM
hw.lcd.width=$W
hw.lcd.height=$H
hw.lcd.density=$DPI
hw.gpu.enabled=yes
hw.gpu.mode=host
hw.keyboard=yes
hw.dPad=yes
hw.battery=no
hw.sdCard=no
hw.camera.back=none
hw.camera.front=none
image.sysdir.1=$SYS
showDeviceFrame=no
tag.id=$TAG
tag.display=Default Android System Image
vm.heapSize=256
CFG
fi
if ! adb devices | grep -q "^emulator-.*device$"; then
  # On Wayland the native Qt window can stay white and huge: run it through Xwayland (xcb), render on the GPU, window at 70 %
  QT_QPA_PLATFORM=xcb nohup "$SDK/emulator/emulator" -avd "$AVD" -no-snapshot -no-audio -no-boot-anim -gpu host -scale $SCALE >/tmp/namitube-emulator.log 2>&1 &
  until adb devices | grep -q "^emulator-.*device$"; do sleep 2; done
fi
# talk to the emulator by serial: "adb -e" also counts network devices (a Fire TV) as emulators
export ANDROID_SERIAL=$(adb devices | grep -o "^emulator-[0-9]*" | head -1)
until [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ]; do sleep 2; done
[ $INSTALL = no ] && exit 0
"$(dirname "$0")/../gradlew" -p "$(dirname "$0")/.." :app:assembleDebug -q
adb install -r "$(dirname "$0")/../app/build/outputs/apk/debug/app-debug.apk"
adb shell am start -n io.github.dhiegosilva.namitube/.ui.MainActivity
