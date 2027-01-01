#!/bin/bash
# Runs the real app on an emulator, in all three themes and both modes, and saves pictures and the log.
P=com.limbu.nexaos
mkdir -p shots
shot() { adb exec-out screencap -p > "shots/$1.png"; }
adb install -r NexaOS.apk
adb logcat -c
adb shell pm grant $P android.permission.POST_NOTIFICATIONS
adb shell appops set $P WRITE_SETTINGS allow
adb shell cmd notification allow_listener $P/$P.NexaListener
adb shell cmd notification allow_dnd $P
adb shell cmd role add-role-holder android.app.role.HOME $P
adb shell cmd notification post -S bigtext -t "Maya" m1 "'Dinner at 7 tonight?'" >/dev/null
adb shell cmd notification post -t "Backup" m2 "'1,284 photos saved'" >/dev/null
S=$(adb shell wm size | grep -o '[0-9]*x[0-9]*' | tail -1); H=${S#*x}; W=${S%x*}
prefs() { # theme mode
  adb shell cmd statusbar collapse
  adb shell am force-stop $P
  printf '<?xml version="1.0" encoding="utf-8" standalone="yes" ?>\n<map><string name="theme">%s</string><int name="mode" value="%s" /><boolean name="lock" value="true" /></map>\n' "$1" "$2" > /tmp/nexa.xml
  adb push /tmp/nexa.xml /data/local/tmp/nexa.xml >/dev/null
  adb shell "run-as $P mkdir -p shared_prefs; run-as $P cp /data/local/tmp/nexa.xml shared_prefs/nexa.xml"
  # A force-stop switches the service off, so switch it on again.
  adb shell settings put secure enabled_accessibility_services '""'
  adb shell settings put secure enabled_accessibility_services $P/$P.NexaService
  adb shell settings put secure accessibility_enabled 1
  adb shell cmd notification disallow_listener $P/$P.NexaListener
  adb shell cmd notification allow_listener $P/$P.NexaListener
}
# The first start on a fresh emulator is slow, so warm up once.
prefs emerald 2; adb shell input keyevent HOME; sleep 15
for x in 5 5; do adb shell input swipe $((W/x)) 8 $((W/x)) $((H*6/10)) 350; sleep 6; adb shell input keyevent BACK; sleep 2; done
for t in emerald sunset ice; do for m in 2 1; do
  prefs $t $m
  n=${t}_$([ $m = 2 ] && echo dark || echo light)
  adb shell input keyevent HOME; sleep 10; shot ${n}_1home
  adb shell input swipe $((W/5)) 8 $((W/5)) $((H*6/10)) 350; sleep 2; shot ${n}_2notifications
  adb shell input keyevent BACK; sleep 1
  adb shell input swipe $((W*4/5)) 8 $((W*4/5)) $((H*6/10)) 350; sleep 2; shot ${n}_3control
  adb shell input keyevent BACK; sleep 1
done; done
adb shell input keyevent HOME; sleep 1; shot x0_afterunlock
adb shell input swipe $((W/2)) $((H*6/10)) $((W/2)) $((H*2/10)) 200; sleep 2; shot x1_library
adb shell input keyevent HOME; sleep 1
adb shell input swipe $((W/2)) $((H*4/10)) $((W/2)) $((H*7/10)) 200; sleep 2; shot x2_search
adb shell input keyevent BACK; sleep 1; adb shell input keyevent HOME; sleep 1
adb shell input swipe $((W/8)) $((H*33/100)) $((W/8)) $((H*33/100)) 900; sleep 1; shot x3_menu
adb shell input keyevent HOME; sleep 1
adb shell am start -n $P/.CustomiseActivity >/dev/null; sleep 4; shot x4_customise
for i in 5 6 7 8; do adb shell input swipe $((W/2)) $((H*8/10)) $((W/2)) $((H*2/10)) 300; sleep 2; shot x${i}_customise; done
# Lock screen with a real PIN: picture, swipe up to Android's own PIN screen, unlock.
adb shell locksettings set-disabled false
adb shell locksettings set-pin 1234
for t in emerald sunset ice; do
  prefs $t 2; adb shell input keyevent HOME; sleep 6
  adb shell input keyevent POWER; sleep 4; adb shell input keyevent POWER; sleep 3; shot y_${t}_lock
  adb shell input swipe $((W/2)) $((H*8/10)) $((W/2)) $((H*2/10)) 250; sleep 3; shot y_${t}_pin
  adb shell dumpsys window | grep -iE "mCurrentFocus|isKeyguardShowing|showing=" | head -4 >> shots/windows.txt
  adb shell input swipe $((W/2)) $((H*8/10)) $((W/2)) $((H*2/10)) 250; sleep 2
  adb shell input text 1234; adb shell input keyevent ENTER; sleep 3; shot y_${t}_unlocked
done
adb shell dumpsys window windows | grep -i "nexa" > shots/windows.txt
adb logcat -d -v brief AndroidRuntime:E '*:S' > shots/crashes.txt
adb logcat -d -v time | grep -i "nexa" | grep -v Transition | tail -700 > shots/log.txt
ls -la shots; echo "--- crashes"; cat shots/crashes.txt | head -60
exit 0
