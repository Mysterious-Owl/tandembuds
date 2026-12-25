# TandemBuds

Use AirPods properly on a Windows laptop and an Android phone. Two small, free apps with no ads and no account.

| | [Windows](windows/) | [Android](android/) |
|---|---|---|
| Battery for left, right and case | In 10% steps | Exact |
| Pause when a bud comes out, resume when it goes back | Yes | Yes |
| Low battery alerts at 20% and 10% | Yes | Yes |
| Noise Cancellation, Adaptive, Transparency | No | Yes |
| Conversation Awareness and equalizer | No | Yes, if the AirPods report them |
| Bring the AirPods to this device | Yes (Connect) | Yes (Use on this phone), not yet tested |
| Disconnect, choose sound output | Yes | Use the phone's settings |
| Pop-up when the case opens | Yes | No |
| Quick access | Tray icon | Notification, Quick Settings tile, widget |
| Needs | Windows 11 | Android 17, no root |

![TandemBuds on Windows](windows/screenshot.png)

*Windows app with sample battery levels.*

## Status

Early version, made for AirPods 5, a Windows 11 laptop and a Galaxy S25. Other models may work but have not been tried.

- **Windows:** battery, connecting and disconnecting were checked with real AirPods. Auto-pause and the case pop-up have only
  been checked with automated tests.
- **Android:** it opens on the S25 and its automated tests pass. The AirPods connection has not been confirmed to work yet.

## Get started

There are no downloads yet, so build the app you want:

- [Windows instructions](windows/README.md). It uses the compiler included in Windows, so there is nothing to install.
- [Android instructions](android/README.md). You need Android Studio.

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
