# TandemBuds for Android

Controls AirPods from an Android 17 phone without root. Made for a Galaxy S25 (One UI 9) and AirPods 5.

- Battery for each bud and the case, noise control modes, Adaptive strength, Conversation Awareness and equalizer.
  A control appears only if the AirPods report that setting.
- Pauses when a bud comes out and plays again when it goes back.
- Lowers music while you talk, and warns at 20% and 10% battery.
- Notification with battery and mode buttons, a Quick Settings tile ("AirPods mode") and a home screen widget.

"Use on this phone" brings the AirPods over from another device. It relies on a hidden Android call, so some phones may refuse it.

The app starts when the AirPods connect to the phone and stops when they disconnect. It has no internet permission.
Only one app can hold the AirPods control connection, so remove CAPod and LibrePods first.

It does not improve the call microphone, and it does not show a pop-up when the case opens.

## Build and install

Set `JAVA_HOME` to Android Studio's `jbr` folder, then:

    gradlew.bat :app:testDebugUnitTest :app:assembleRelease
    adb install -r app\build\outputs\apk\release\app-release.apk

The APK is signed with this PC's debug key. A build from another PC needs the old app uninstalled first.

## Credits and licence

The code is new, but the protocol knowledge comes from [CAPod](https://github.com/d4rken-org/capod) and
[LibrePods](https://github.com/librepods-org/librepods), which are GPL-3.0. TandemBuds for Android is GPL-3.0 too (see [LICENSE](../LICENSE)).
It uses [AndroidHiddenApiBypass](https://github.com/LSPosed/AndroidHiddenApiBypass) (Apache 2.0).
Apple does not document this protocol, so an AirPods firmware update could break it.
