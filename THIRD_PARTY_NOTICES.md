# Third-party notices

## healthapp-core (Hibi)

- Source: <https://github.com/asashiki/device-timeline-mcp>
- Path: `reporters/android/healthapp-core` (copied into `healthapp-core/` in this repository)
- License: AGPL-3.0-only (see `healthapp-core/src/main/assets/healthapp/LICENSE-AGPL-3.0.txt`)
- Copyright: the Hibi / device-timeline-mcp authors.

`app/src/main/java/com/huhu/sleepwake/BandClient.kt` and the alarm scheduling/cleanup flow in
`SleepWakeService.kt` are adapted from Hibi's `hibi-band` module (`BandActions.kt`,
`BandReadService.kt`, `Pairing.kt`), which is also AGPL-3.0-only. In particular:

- live sleep/wake observation uses `SYSTEM 78/79` handling from `SleepStatus.kt`;
- one-shot alarm / dated reminder creation, read-back and deletion follow `BandActions.kt`;
- the pairing JSON shape (`model`, `mac`, `authKey`) and Keystore-wrapped storage follow `Pairing.kt`.

The Xiaomi protocol details in Hibi were derived from Gadgetbridge 2026.11.1's Xiaomi implementation:
<https://codeberg.org/Freeyourgadget/Gadgetbridge/src/tag/2026.11.1/app/src/main/java/nodomain/freeyourgadget/gadgetbridge/service/devices/xiaomi>
(Gadgetbridge is AGPL-3.0-only).

## Runtime libraries

- BouncyCastle `bcprov-jdk18on` 1.79 — MIT-style Bouncy Castle licence.
- Kotlin Coroutines (`kotlinx-coroutines-android` 1.8.1) — Apache-2.0.
- Kotlin standard library — Apache-2.0.

## Entire project licence

Because it links the AGPL-3.0-only `healthapp-core`, the whole project is distributed under
AGPL-3.0-only. See `LICENSE`.
