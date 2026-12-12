# Country-only recovery on a dual-SIM Galaxy, 2026-12-11

One apply and one marked restore completed through the debug app on an SM-S938B running Android 17
(API 37), One UI 9. The installed `4.0.1-debug` APK matched the local build by SHA-256. The separate
release installation was not used. This is a result for one device and firmware, not a release sign-off.

## Device observations

After a USB reconnect, Shizuku was stopped and the form no longer held the intended selection. Before
any write, the service was restarted using the manager's USB instructions. The existing grant, active
data subscription, both SIMs, idle call state and absence of existing overrides were checked again.
The app showed SIM 1 as the data SIM. Both confirmation dialogs named SIM 2. Only **App country** was
enabled, with the United Kingdom preset. **SIM operator** and **Rename the SIM too** were off.

| Independent readback | Before | Applied | After restore |
| --- | --- | --- | --- |
| Reported SIM country, slots 1 / 2 | CN / CN | CN / GB | CN / CN |
| SIM 1 transient keys | 0 | 0 | 0 |
| SIM 2 transient keys | 0 | GB, name override false, fresh app receipt | 0 |
| Persistent overrides, either SIM | None | None | None |
| Operator numerics and public operator names | Baseline | Unchanged | Unchanged |
| Active data SIM | SIM 1 | SIM 1 | SIM 1 |
| IMS registration samples | Both registered | Both registered | Both registered |
| Debug recovery journal | Empty | Country active on SIM 2 only | No active or pending layers, originals or session token |

The subscription labels and their sources matched the baseline during Apply. No display-name write
was requested or marked pending. The optional notification prompt was dismissed without granting
permission. **End & restore** remained available in the app; **Start disguise** returned after restore.

## What counts as restored

The original ISO can reappear during the cache warmup, before the transient bundle is cleared. On this
firmware, `mOverrideConfigs` for SIM 2 changed from `null` before Apply to an **empty section** after
Restore. The section was present with zero keys, no country override and no receipt. The effective ISO
had no conflicting value. The recovery journal and a later system read independently confirmed cleanup.

The run also included 143 JVM tests and 33 Android tests on the phone (17 repository tests with a
stand-in service, one notification-entry test and 15 Compose tests). Those tests are separate from the
single live cycle. Debug lint reported 11 `PrivateApi` warnings and no errors.

IMS registration samples do not verify real calls, two-way audio, SMS, mobile data throughput or
registration after a later reconnect. None of those, the SIM operator layer, renaming, notification
delivery or effects inside third-party apps were tested in the live cycle.
