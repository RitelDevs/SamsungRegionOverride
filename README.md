# Samsung Region Override

[简体中文](README.zh-CN.md) | English

**Keep your SIM inserted and keep using mobile data while temporarily changing the SIM region seen by
Galaxy Store, Samsung Members, TikTok and other region-sensitive apps. No spare SIM and no Wi-Fi
handoff are needed once Shizuku is running. Restore the real region with one tap when you are done.**

On the tested Galaxy, mobile data remained available throughout apply and restore. The SIM operator layer
can still affect calling or messaging if IMS reconnects later, so short sessions followed by a prompt
restore are recommended.

[Latest stable APK](https://github.com/RitelDevs/SamsungRegionOverride/releases/latest) | [4.1.0 downloads and release notes](https://github.com/RitelDevs/SamsungRegionOverride/releases/tag/v4.1.0)

This guide follows the current source tree. For the behavior of an installed APK, match its version
to its release notes. [Changelog](CHANGELOG.md)

> **Upgrading from 4.0.x:** restore all active or pending sessions in the old app first. Install the
> update without uninstalling or clearing data. If the old app could not record a verified SIM
> fingerprint, 4.1.0 cannot automatically restore that session.

> **Upgrading from 3.x:** version 4 uses the new Android package id `com.ritelt.regionoverride`, so it
> installs beside version 3 instead of replacing it. End every version 3 disguise before uninstalling
> the old app. Saved restore data and the Shizuku grant do not move between package ids.

<table>
  <tr>
    <th>Ready</th>
    <th>Disguise active</th>
  </tr>
  <tr>
    <td><img src="docs/images/app-ready.png" width="420" alt="Samsung Region Override ready to start a South Korea SKT disguise on SIM 1."></td>
    <td><img src="docs/images/app-active.png" width="420" alt="Samsung Region Override showing a live South Korea SKT disguise beside the real China Unicom identity."></td>
  </tr>
</table>

## Highlights

- **No SIM swap.** The real card, phone number and carrier attachment stay in place.
- **No Wi-Fi detour.** After Shizuku is running, the app works locally and has no Internet permission;
  the tested phone kept mobile data online while switching and restoring.
- **Change only what the target app needs.** App country and SIM operator are independent layers.
- **Easy to undo.** The main action becomes **End & restore** while a disguise is live, and an ongoing
  notification provides **Restore now** from anywhere.
- **Made for dual SIM.** On Android 11 and later, the selector marks the active data subscription when Android reports one. On Android 10 it uses the configured default. Each target app chooses which subscription to read.
- **Refresh target apps in one tap.** Convenient controls restart a target app so it can re-read and
  apply the selected region; clearing its cache or data remains optional.
- **Private diagnostics.** A compact report can be copied or shared without exporting raw logcat, SIM
  identifiers or the installed-app list.

## Galaxy Store before and after

On the reference Galaxy, Galaxy Store initially refused to open for the real SIM region. Applying the
SIM operator layer and reopening the app changed it to the selected Korean storefront, without swapping
the SIM.

<table>
  <tr>
    <th>Before</th>
    <th>After switching region</th>
  </tr>
  <tr>
    <td><img src="docs/images/store-before.png" width="360" alt="Galaxy Store saying that it is not supported in the current country."></td>
    <td><img src="docs/images/store-after.png" width="360" alt="Galaxy Store open on its Korean storefront after the region switch."></td>
  </tr>
</table>

## Material 3 Expressive

Version 4 rebuilds the interface with **M3 Expressive**: expressive shapes and loading motion, elastic
buttons, full-card touch feedback, clearer live-state colors, adaptive portrait and landscape layouts,
and an always-available bottom action bar.

<p align="center">
  <img src="docs/images/material3-expressive-progress.gif" width="720"
       alt="The result card smoothly changing shape while Samsung Region Override runs a five-stage operation.">
</p>

The result card is present before the first run, becomes the operation progress surface while work is in
flight, and collapses back to a concise outcome. Technical details and reporting actions stay one tap
away without crowding the main workflow.

## Quick start

1. Install the APK from [Releases](https://github.com/RitelDevs/SamsungRegionOverride/releases/latest).
2. Start Shizuku and grant Samsung Region Override access.
3. Select the SIM carrying mobile data, then choose a country/carrier preset.
4. Enable only the layer or layers your target app needs.
5. Tap **Start disguise** and wait for the result card to finish.
6. If the target app still shows its old region, expand **Target apps** and use **Force stop** or
   **Stop & open** for that app.
7. When finished, return to the app or notification and tap **End & restore**.

Turning a layer switch off only affects the next apply; it does not clear the current override. Once a
layer is live, tap the Restore button to clear it.

**Before using App country**, check whether another tool manages CarrierConfig on this SIM. An ordinary
Country restore clears every transient CarrierConfig test override on that subscription, including other
tools’ values. Android exposes the merged effective configuration, so the app cannot reconstruct those
other overrides. The advanced **Clear all** action also requests removal of persistent test overrides.
The app can verify that the transient receipt disappeared, not that persistent storage was erased.

You can cancel while waiting for Shizuku, permission, the service or the Country host. Once execution
starts, wait for the result and keep the installation and its data intact.

## Which layer should I use?

| Layer | Useful for | What changes | Main trade-off |
|---|---|---|---|
| **App country** | TikTok and apps that read the SIM country ISO | CarrierConfig country ISO; optionally the displayed carrier name | Reloading CarrierConfig can trigger an IMS reconnect if a fake SIM operator is already live |
| **SIM operator** | Galaxy Store, Samsung Members and Samsung apps that read MCC/MNC | MCC/MNC, test IMSI, SPN and PNN | A future IMS reconnect may try to register as the fake carrier and interrupt calls or IMS messaging |
| **Both** | Apps that compare both signals | App country first, then SIM operator | Broader signal coverage; restore the SIM operator layer when you finish |

Start with the narrower layer. App country is a useful first choice for TikTok-style country checks;
Galaxy Store and other Samsung carrier checks normally use SIM operator. Account country, IP address,
CSC, GPS, app version, server-side experiments and cached data can also take part, so results vary by app.

## Restore from anywhere

With notifications enabled, each affected SIM has its own reminder and Restore action. Tap the reminder
to open that SIM. A confirmed disguise shows the real and disguised identities. An interrupted write
shows a recovery reminder. A previous notification or confirmation cannot approve a different card or a
newer recovery record. Check the selected SIM again if its state changed. On Android 16 and later, the system can promote the notification to a flag
chip when Live Updates are enabled for the app.

<p align="center">
  <img src="docs/images/live-status-chip.png" width="420"
       alt="Samsung Region Override status chip showing the South Korea flag while a disguise is live.">
</p>

<p align="center">
  <img src="docs/images/restore-notification.png" width="720"
       alt="Samsung Region Override notification over Android Settings, showing a South Korea SKT disguise, the real China Unicom identity and a Restore now button.">
</p>

Notification permission is optional. Apply and Restore still work without it; the live status indicator,
reminder and shortcut simply remain hidden.

## Requirements and tested scope

- Android 10 (API 29) or newer for SIM operator. App country and advanced CarrierConfig clearing require Android 12 (API 31) or newer and compatible firmware.
- Shizuku 13+ running as shell or root and authorized for this app. Root is not required.
- An active SIM or eSIM; the selected SIM must be `READY` when using the SIM operator layer.
- Recent Samsung firmware is the supported focus. Other Samsung and non-Samsung implementations have not
  been tested as thoroughly.

Development and hands-on testing currently center on a Galaxy S25 Ultra (SM-S938B), including Android 16 /
One UI 8.5 and Android 17 / One UI 9 Beta. Other devices and carrier combinations can behave differently.

## Target apps

The editable default list contains:

| Package | App |
|---|---|
| `com.sec.android.app.samsungapps` | Galaxy Store |
| `com.samsung.android.voc` | Samsung Members |
| `com.zhiliaoapp.musically` | TikTok |

With **Open it afterwards** enabled, the shortcut in each card stops and reopens that target app in one
tap. **Keep** preserves storage, **Cache** requests a cache clear, and **Data** removes all local app data.
The data-clear confirmation shows the package name so you can distinguish apps with the same label.
Clearing data signs you out and can delete downloads, drafts and settings. On the affected Galaxy S25
Ultra Android 16 firmware, the app directs you to Settings to clear the cache. On other firmware, a
timeout leaves the clear unconfirmed and skips the relaunch.

## Calls, IMS and recovery

The SIM operator layer changes a framework-wide identity, not a value visible only to Galaxy Store. An
existing IMS session can remain healthy immediately after apply, then fail later after signal loss,
airplane mode, a SIM/UICC cycle, a CarrierConfig refresh or another reconnect.

The reproduced failure on the reference phone was:

1. a reconnect occurred while the fake MCC/MNC was live;
2. Samsung IMS kept the real carrier profile but derived its home domain from the fake MCC/MNC;
3. registration against that mismatched domain was rejected;
4. restoring the real identity before a controlled UICC cycle recovered IMS in that historical test.

The app therefore applies App country before SIM operator and restores SIM operator before App country.
It samples IMS registration and voice capability on the same SIM for 15 seconds. A missed reading resets
the count of consecutive healthy samples. Three healthy final samples confirm the observation. A SIM swap
or interrupted observation leaves recovery unconfirmed. If the session changed the SIM label, Restore
checks its saved name and source again after observation. A label-only retry does not rewrite either
restored layer. To verify calls,
test an incoming and outgoing call with two-way audio. Check mobile service in Android Settings; if needed, re-enable
the SIM there after restoring the real identity. Version 4.0.0 could leave UICC disabled persistently:
reboot alone does not re-enable it. The current recovery flow does not fix every IMS registration issue.

**Without a saved original MCC/MNC**, a SIM operator restore stops before either layer is changed. To
clear only unrecorded transient Country settings, switch off SIM operator, leave App country on and
review the confirmation. If an older version left a pending operator entry with no original and no
confirmed apply, **Forget incomplete operator record** is available after you independently verify the
real operator is back. It does not change the SIM or discard Country or display-name recovery records.

The IMS reports in [issue #3](https://github.com/RitelDevs/SamsungRegionOverride/issues/3) and
[issue #4](https://github.com/RitelDevs/SamsungRegionOverride/issues/4) concern this framework-wide SIM
operator limitation. If App country alone meets the target app's needs, leaving SIM operator off can
reduce exposure to it, but does not guarantee uninterrupted service. The post-apply IMS sample describes
the current moment; later reconnects can still behave differently.

See [IMS failure investigation](docs/ims-investigation.md) for the reproduced sequences and framework
references.

## How it works

The implementation is designed to leave a reliable restore path for every change:

- **SIM operator:** resolves Samsung's runtime `ITelephony.setCarrierTestOverride` signature and invokes
  it through a Shizuku UserService running with shell identity. No Binder transaction number is fixed in
  the source.
- **App country:** the shell host delegates `READ_PHONE_STATE` and `MODIFY_PHONE_STATE` to the active
  instrumentation. The instrumentation checks the grant before calling `CarrierConfigManager.overrideConfig`
  under the app package identity. Android 17 uses this same delegation path.
- **Ordering:** when both layers are selected, Country completes its reload before Network is written.
  Restore reverses that order so the real operator is back before any country reload can reconnect IMS.
- **Recovery state:** before the first write, a single synchronous commit saves both the originals and
  the pending layers. A preflight token alone is not a recovery snapshot. A legacy Country record with
  no saved ISO skips the original-country cache warmup. Each layer reports whether it
  succeeded, was skipped, or may have taken effect. Restore keeps the last category available for retry.
- **SIM safety:** new disguises require a readable one-way card fingerprint to bind recovery snapshots. The
  raw ICCID never leaves the shell service, and a reused subscription id cannot silently restore another
  card's values.

Compose runs in a separate `:ui` process while a minimal default-process service keeps the Android 17
instrumentation target alive. CarrierConfig reload waits are bounded; partial results preserve enough
state to keep Restore available and explain what completed.

## Diagnostics and privacy

The result card keeps full local operation details on the device. **Copy**, **Share** and **Report issue**
use only an allow-listed `SRO-DIAGNOSTIC/1` summary containing broad device/runtime categories and the
failed layer. It excludes subscription ids, ICCID, IMSI, IMEI, EID, phone number, card fingerprint, ADB
serial, full build fingerprint, package list, raw exception messages, logcat and dumpsys.

The app has no Internet permission, telemetry or account system. It does not automatically read or upload
global logs. See [Diagnostics](docs/diagnostics.md) for the reporting flow.

## Languages

The UI includes English, Simplified Chinese, Traditional Chinese, Japanese, Korean, French, German,
Spanish, Brazilian Portuguese, Russian, Turkish, Arabic, Indonesian, Thai and Vietnamese. Android 13+
exposes them in per-app language settings; older releases follow the system language.

## Build and test

The Android application id is `com.ritelt.regionoverride`. JDK 17 or newer is required; CI uses JDK 21.
The wrapper pins Gradle 9.7.1, AGP 9.3.2 provides Kotlin 2.2.10, and the project compiles/targets API 37.

```bash
./gradlew --no-daemon :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest
```

Debug APK:

```text
app/build/outputs/apk/debug/app-debug.apk
```

Release signing uses the environment-variable workflow in [Release procedure](docs/RELEASING.md).
Signing material and generated APKs stay outside Git. Each GitHub Release publishes the signed APK, its
SHA-256 and the signing-certificate SHA-256.

`connectedDebugAndroidTest` uninstalls the app when it finishes and therefore discards restore snapshots.
Do not run it on a device with an active or pending disguise.

See the [dual-SIM Country-only validation](docs/recovery-validation-2026-12-11.md) for the before,
active and restored system readings on Android 17 and the limits of the IMS check.

## Known limits

- The current selector presents up to two active consumer-phone subscriptions.
- Presets are convenience data, not a live carrier database.
- Some applications continue to use account, IP or cached region after both layers change.
- Firmware that hides the card identifier cannot bind new snapshots to a verified card identity; the UI
  explains the conservative reset path if identity availability later changes.
- Keep the original installation and its app storage until Restore completes. Uninstalling it or clearing
  its storage can destroy the only saved originals. Recover an old SIM independently before forgetting
  its unverified record. A device-wide session guard coordinates participating builds across installations
  and profiles. Losing the owning installation’s recovery token can also block a new session after
  reinstalling. Older releases and unrelated tools can still change the same telephony settings.
- The app changes local framework test overrides. It does not grant carrier entitlements, paid content or
  network access.

Use it only on devices and accounts you control, and follow the target service's terms and local law.
Samsung, Galaxy Store, Samsung Members, TikTok/ByteDance, Google and Shizuku do not sponsor or endorse
this project.

## License

[MIT](LICENSE). Vendored Shizuku libraries retain their Apache-2.0 license; see
[third-party notices](THIRD_PARTY_NOTICES.md).
