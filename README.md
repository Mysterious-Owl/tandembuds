# TandemBuds

Use AirPods properly on a Windows laptop and an Android phone. Two small, free apps with no ads and no account.

| | [Windows](windows/) | [Android](android/) |
|---|---|---|
| Battery for left, right and case | In 10% steps | Exact |
| Case battery when both buds are out | Last known level and when | Last known level and when |
| Pause when a bud comes out, resume when it goes back | Yes | Yes |
| Low battery alerts at 20% and 10% | Yes | No |
| Noise Cancellation, Adaptive, Transparency | No | Yes |
| Conversation Awareness and equalizer | No | Yes, if the AirPods report them |
| Personalized volume, noise cancelling with one bud, tone volume | No | Yes, if the AirPods report them |
| Press speed, press and hold time, call presses | No | Yes, if the AirPods report them |
| Pause when you fall asleep | No | Yes, if the AirPods report it |
| Nod to answer a call, shake your head to decline | No | Yes, phone calls only |
| HD voice recorder | No | Yes, no extra setup |
| HD microphone for other apps | No | Experimental, needs [Shizuku](https://shizuku.rikka.app/) |
| Rename the AirPods | No | Yes |
| Bring the AirPods to this device | Yes (Connect) | Yes (Use on this phone) |
| Send the AirPods to the other device | No | Yes (Switch to laptop) |
| Disconnect, choose sound output | Yes | Use the phone's settings |
| Pop-up when the case opens | Yes | Yes, off by default |
| Quick access | Tray icon, keyboard shortcuts | Quick Settings tile, widget |
| Needs | Windows 11 | Android 17, no root |

![TandemBuds on Windows](windows/screenshot.png)

*Windows app with sample battery levels.*

## Status

Early version, made for AirPods 5, a Windows 11 laptop and a Galaxy S25. Other models may work but have not been tried.

- **Windows:** battery, connecting and disconnecting were checked with real AirPods. Auto-pause and the case pop-up have only
  been checked with automated tests. The "Show battery" shortcut was checked on the laptop, the connect one was not.
- **Android:** bud battery, in-ear status and all four noise modes were checked with AirPods 5 on the S25.
  So were press and hold time and call presses, which the AirPods kept after reconnecting. The AirPods send head motion, but
  nods and shakes have only been checked with recordings from other AirPods. Conversation Awareness, the equalizer, auto-pause,
  the case level, the case pop-up, sleep detection, renaming and the other AirPods settings have not been checked.
- **Voice recorder (Android):** a recording from AirPods 5 worked on the S25.
- **HD microphone (Android):** experimental. On the S25, the AirPods sent the sound, other apps recorded what the helper supplied,
  and the call channel closed and came back. These were checked separately, not yet together through Shizuku, and no real call
  app has been tried.
- **Switching between the two:** checked in both directions from the phone app. It takes about 4 to 5 seconds.

## Get started

There are no downloads yet, so build the app you want:

- [Windows instructions](windows/README.md). It uses the compiler included in Windows, so there is nothing to install.
- [Android instructions](android/README.md). You need Android Studio.

## Switching between laptop and phone

The apps talk to each other directly over Bluetooth, with no Wi-Fi, internet or account. Pair the phone and laptop with each
other once, in Bluetooth settings, and keep TandemBuds running on the laptop. When you bring the AirPods to one device, it asks
the other to let go. Only paired devices can send these requests.

## Microphone

On a call, AirPods 5 offer Android and Windows 16 kHz voice only. Apple devices use a private, higher-quality microphone stream.
The Android app can record that stream to a file with no extra setup. It can also offer it to other apps as their microphone. Android allows this only with debug (ADB)
rights, which the free Shizuku app can give without root. See the [Android notes](android/README.md#hd-microphone).
The Windows app cannot, because Windows does not let apps reach that Bluetooth channel.

## Why Windows cannot switch noise modes

AirPods take those commands over a Bluetooth channel that Windows only opens to kernel drivers. Android 17 can reach it
from a normal app, though on some phones only through a hidden system call.

## Credits

Apple does not document how AirPods talk to other devices, so an AirPods update could break either app. This project relies on
what these projects worked out: [CAPod](https://github.com/d4rken-org/capod),
[LibrePods](https://github.com/librepods-org/librepods), [furiousMAC](https://github.com/furiousMAC/continuity) and
[AirPodsControlTool](https://github.com/faruwqx/AirPodsControlTool).

## Licence

[GPL-3.0](LICENSE). TandemBuds is not made or endorsed by Apple. AirPods is a trademark of Apple Inc.
