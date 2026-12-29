# TandemBuds for Android

Controls AirPods from an Android 17 phone without root. Made for a Galaxy S25 (One UI 9) and AirPods 5.

- Battery for each bud and the case, noise control modes, Adaptive strength, Conversation Awareness and equalizer.
  A control appears only if the AirPods report that setting.
- AirPods settings: personalized volume, noise cancelling with one bud, tone volume, press speed, press and hold time, what a
  press does during a call, and pausing when you fall asleep.
- Rename the AirPods with the pencil next to their name. Bluetooth settings can keep showing the old name.
- Nod to answer a phone call or shake your head to decline. Off by default because it needs the Phone permission. "Try it" tests
  your movements without a call. It does not work for calls in apps such as WhatsApp.
- A battery pop-up when the case opens. Off by default because it needs permission to show over other apps.
- Pauses when a bud comes out and plays again when it goes back.
- Lowers music while you talk.
- Voice recorder that uses the AirPods' HD sound. Recordings are M4A files in Recordings/TandemBuds, ready to share.
- HD microphone for other apps, including calls (experimental, see below).
- A home screen widget and a Quick Settings tile ("AirPods mode") to change mode or bring the AirPods here. They also show when
  Bluetooth is off or the AirPods are not connected. Add both from the app.
- "Switch to laptop" hands the AirPods to a paired laptop that runs TandemBuds.
- No notification. Android lists the app under active apps while the AirPods are connected.

"Use on this phone" brings the AirPods over from another device. It relies on a hidden Android call, so some phones may refuse it.

The app starts when the AirPods connect to the phone and stops when they disconnect. It has no internet permission.
Only one app can hold the AirPods control connection, so remove CAPod and LibrePods first.

## HD microphone

Off by default. It gives apps that record, or make calls over the internet, the 64 kHz sound that Apple devices use, instead of
16 kHz call sound. Normal phone calls are not changed.

1. Install [Shizuku](https://shizuku.rikka.app/) and start it with its wireless debugging steps. No root is needed, but it has to
   be started again after each restart of the phone.
2. Turn on "HD microphone" in TandemBuds, tap Allow, and put an AirPod in your ear.

While it is on:

- The AirPods send sound only while an app records or you are in an app call.
- App calls always play in the AirPods. The speaker button in the call app does not change that.
- During an app call, the AirPods' normal Bluetooth call channel is closed. It is opened again afterwards.
- Conversation Awareness is paused while the microphone is in use.

Shizuku needs USB or wireless debugging, and some bank apps refuse to open while that is on. The voice recorder does not need it.

Shizuku gives TandemBuds the same rights as a computer connected for debugging. TandemBuds uses them only for this.
It relies on hidden Android calls, so a system update could break it.

## Build and install

Set `JAVA_HOME` to Android Studio's `jbr` folder, then:

    gradlew.bat :app:testDebugUnitTest :app:assembleRelease
    adb install -r app\build\outputs\apk\release\app-release.apk

The APK is signed with this PC's debug key. A build from another PC needs the old app uninstalled first.

## Credits and licence

The nod and shake detection and its test recordings come from CAPod. The other code is new, but the protocol knowledge comes from [CAPod](https://github.com/d4rken-org/capod) and
[LibrePods](https://github.com/librepods-org/librepods), which are GPL-3.0. TandemBuds for Android is GPL-3.0 too (see [LICENSE](../LICENSE)).
The microphone stream format was worked out by LibrePods.
It uses [Shizuku-API](https://github.com/RikkaApps/Shizuku-API) (MIT) and [AndroidHiddenApiBypass](https://github.com/LSPosed/AndroidHiddenApiBypass) (Apache 2.0).
Apple does not document this protocol, so an AirPods firmware update could break it.
