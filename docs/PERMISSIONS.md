# Permissions and Android settings

MY AI PHONE asks for things **one at a time, with an explanation**, in a setup wizard.
Nothing is requested at first launch without context, and everything can be revoked.

## Install-time permissions (normal, no prompt)

| Permission | Why | If missing |
| --- | --- | --- |
| `INTERNET`, `ACCESS_NETWORK_STATE` | talk to Supabase | app cannot sign in or chat (clear error shown) |
| `VIBRATE`, `MODIFY_AUDIO_SETTINGS` | volume/ringer tools | volume tools report failure |
| `ACCESS_WIFI_STATE` / `CHANGE_WIFI_STATE` | Wi-Fi state + toggling on Android 8–9 | on Android 10+ the app opens Wi-Fi settings instead |
| `BLUETOOTH` / `BLUETOOTH_ADMIN` (≤ API 30), `BLUETOOTH_CONNECT` (31+) | Bluetooth state and toggling | Android 13+ always opens Bluetooth settings |
| `FLASHLIGHT` | torch control | flashlight tool reports "no flashlight" |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MICROPHONE` | floating assistant + voice while another app is on screen | bubble cannot stay alive |
| `WRITE_SETTINGS` (declared, user-granted in Settings) | brightness tool | brightness tool tells you how to grant it |

## Runtime permissions (prompted when needed)

| Permission | Requested when | Used for |
| --- | --- | --- |
| `RECORD_AUDIO` | you tap the microphone (or in the wizard) | Google speech recognition, only while listening |
| `POST_NOTIFICATIONS` (Android 13+) | end of setup / first floating assistant start | the ongoing "assistant is on" notification |
| `CALL_PHONE` | you ask the assistant to call a number | placing a call **after** confirmation |
| `BLUETOOTH_CONNECT` (Android 12+) | Bluetooth tools | reading/toggling Bluetooth |

## Special access (Android Settings, never automatic)

### Display over other apps (`SYSTEM_ALERT_WINDOW`)
Needed for the floating bubble. The app opens
`Settings → Apps → Special app access → Display over other apps → MY AI PHONE`.
Without it the bubble cannot appear and Settings shows "Not granted".

### Accessibility service
Needed for screen reading and UI actions. Open
`Settings → Accessibility → Installed apps → MY AI PHONE screen assistance`.
The disclosure shown before opening Settings says exactly what it does:

> Reads on-screen text and performs UI actions only when you ask the assistant to.
> Password fields and secure windows are never read. You can switch this off at any time.

The service performs **no** network or audio work; it only serves content when a tool
is invoked.

### Modify system settings (`WRITE_SETTINGS`)
Only for the brightness tool. Prompted when you first use it.

## Foreground service behaviour

While the floating assistant is on, a low-importance notification states that MY AI PHONE
is active. It has a **Turn off** action. Android 8+ requires such a notification for a
foreground service; the bubble stops immediately when you turn it off in the app,
from the notification, or from the bubble's × button.

## Revoking everything

1. Bubble → **×**, or Settings → Floating assistant → off.
2. Android Settings → Accessibility → MY AI PHONE → off.
3. Android Settings → Apps → MY AI PHONE → Permissions → revoke Microphone/Phone.
4. Settings → Privacy → **Clear all conversations** removes local + cloud history.
5. Settings → Account → **Delete account** removes the auth user and all rows.

## What the app will never do

* Record audio without the microphone button being pressed.
* Read password fields, or type into them.
* Take screenshots (no MediaProjection flow is implemented).
* Bypass permission dialogs, banking-app protections or secure windows.
* Force-stop other apps, change mobile data/airplane mode/GPS directly (only settings pages).
