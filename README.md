# PTT Walkie

Push-to-talk walkie-talkie for two Android phones in the same room. Uses Google
**Nearby Connections** (`P2P_POINT_TO_POINT`) so the phones talk directly over
Bluetooth / Wi-Fi Direct, with no shared Wi-Fi or internet required for audio.
Audio is 16 kHz, mono, PCM 16-bit, sent in 40 ms (1280-byte) chunks.

## Build

1. Open the folder in Android Studio (Koala or newer, JDK 17). It syncs Gradle and
   generates the wrapper for you. From a terminal instead: `gradle wrapper --gradle-version 8.9`
   once, then `./gradlew :app:assembleDebug`.
2. APK: `app/build/outputs/apk/debug/app-debug.apk`. Install on both phones
   (`adb install -r app-debug.apk`).
3. GitHub: push the repo. `.github/workflows/build.yml` builds the debug APK and
   uploads it as a workflow artifact.

## Use

1. Install on two physical phones (emulators don't support Nearby well).
2. Open the app on both and allow the permissions.
3. Phone A: enter a nickname, tap **Host / Advertise**.
4. Phone B: enter a nickname, tap **Scan / Discover**, then tap **Connect** next to Phone A.
5. When the status turns **Connected**, hold the big button to talk and release to stop.

On Android 12 and older, turn on **Location** in quick settings; Nearby needs it for scanning.
Google Play services must be present and up to date. Bluetooth is toggled on by Nearby if needed
(Wi-Fi radio should be on too, but it does not need to join any network).

## Permissions by Android version

| Android | Runtime permissions requested |
|---|---|
| 7-11 (API 24-30) | RECORD_AUDIO, ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION |
| 12-12L (API 31-32) | RECORD_AUDIO, BLUETOOTH_SCAN / ADVERTISE / CONNECT, fine + coarse location |
| 13+ (API 33+) | RECORD_AUDIO, BLUETOOTH_SCAN / ADVERTISE / CONNECT, NEARBY_WIFI_DEVICES |

## Files

- `NearbyPtt.kt`: advertise / discover / connect, payload protocol, state flows
- `Audio.kt`: `MicStreamer` (AudioRecord) and `AudioPlayer` (AudioTrack + small jitter buffer)
- `Permissions.kt`: per-API-level permission list
- `MainActivity.kt`: Compose UI and ViewModel

## Protocol

Each Nearby `BYTES` payload starts with one type byte: `0` audio (rest is PCM),
`1` talk start, `2` talk end.

## Known limits / next steps

- Connections are auto-accepted. For untrusted environments, show `authenticationDigits` on both phones and confirm before accepting.
- Mic capture only runs while the app is in the foreground (it stops in `onStop`). Talking with the screen off needs a foreground service of type `microphone`.
- Two phones only (`P2P_POINT_TO_POINT`). For groups, switch to `P2P_STAR` and keep a list of endpoints; send to all.
- Audio is uncompressed (~32 KB/s). Add Opus if you want to extend range or support groups.
