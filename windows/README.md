# TandemBuds

A Windows tray app that gives AirPods some of the conveniences they have on a Mac.

Run `dist\TandemBuds.exe` and click the earbuds icon in the tray (it may be under the `^` arrow).

| Feature | Notes |
|---|---|
| Battery for left, right and case | In 10% steps. The case only reports while a bud is inside it. After that the last known level is shown with its time. |
| Pause when a bud comes out, resume when it goes back | Works with apps that show in the Windows media controls. |
| Pop-up on connect, on opening the case, and at 20% and 10% | Can be turned off. |
| Connect, disconnect, volume, use for sound | If a paired phone runs TandemBuds, Connect asks it to let the AirPods go. |
| Switch sound here on connect | Off by default. |
| Keep mic off AirPods | Off by default. Avoids the drop to call-quality sound by using another mic. |
| Keyboard shortcuts | Ctrl+Alt+A connects or disconnects, Ctrl+Alt+B shows the battery. Click one in the panel to change it or turn it off. |
| Start with Windows | Off by default. |

## Not included

Noise Cancellation, Transparency and Adaptive cannot be switched from here. They need a Bluetooth channel that Windows only
opens to kernel drivers. Siri, automatic switching between Apple devices, and firmware updates need Apple's own software.

## Microphone quality

On Windows the AirPods mic runs at 16 kHz mono (phone-call quality), and using it lowers playback quality too. For calls,
turn on "Keep mic off AirPods" and set the call app's mic to Default or the laptop's Microphone Array. Set its speaker to
"Headphones (AirPods)", not "Headset (AirPods Hands-Free)".

## Build

`powershell -ExecutionPolicy Bypass -File build.ps1 -Test`

It uses the C# compiler included in Windows, so nothing needs installing. That compiler supports C# 5 only.
Quit TandemBuds before rebuilding. `dist\TandemBuds.Tests.exe probe` prints live readings from the AirPods.

The battery broadcast format is not published by Apple. The layout in `src\PodStatus.cs` comes from community research
([furiousMAC](https://github.com/furiousMAC/continuity), [AirPodsControlTool](https://github.com/faruwqx/AirPodsControlTool)),
so an AirPods firmware update could change it.
