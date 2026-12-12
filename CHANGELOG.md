# Changelog

## 4.1.0 - 2026-12-11

Before upgrading from 4.0.x, restore each active or pending session in the old app. Keep the original
installation and its data: a legacy record without a verified SIM fingerprint cannot be restored
automatically in 4.1.0.

- Save originals and pending writes together, reject stale confirmations and notification actions,
  and retain recovery state when storage or the service fails. A missing operator original blocks
  both steps of a combined restore before either is journaled.
- Recheck SIM readiness before operator writes, verify the card during IMS observation and recheck
  the restored label afterward. A conflicting effective Country value now prevents a false success.
- Share concurrent service connections, allow cancellation until execution, and load long target-app
  lists on demand with a bounded icon cache.
- Record each requested layer’s confirmed, skipped or uncertain result. A wholly unsuccessful
  single-layer operation reports an error. A missing display-name confirmation keeps Restore available.
- Capture originals for each new session and coordinate physical-SIM ownership across participating
  installations and Android users. Complete active sessions before removing the owning app or its data.
- App country requires compatible Android 12+ firmware. The confirmation explains that ordinary
  Restore clears the subscription’s entire transient CarrierConfig test bundle.
- Identify each notification’s SIM and show recovery reminders for uncertain writes. On Android 16+
  the system may promote an ongoing notification to a status-bar chip.
- Restore now observes IMS registration and voice capability for a full bounded window and requires
  stable final samples. It explicitly leaves incoming/outgoing calls unverified, even when IMS reports
  healthy. No automatic SIM disable/enable was added.
- Verify the restored operator numeric, retain recovery state on unconfirmed Country reloads, and
  prevent a Country refresh while a known fake Network identity remains live.
- Serialize mutations and refresh SIM identity before snapshotting. Preserve pending state on malformed
  operation replies and interrupted writes. New disguises require a readable card fingerprint. Unverified
  legacy records can be forgotten individually once the original SIM has been independently recovered.
- Restrict notification-triggered Restore to a private component. Reject invalid target-app cleanup
  modes and packages, use the caller's Android user, and stop on command failures.
- Harden permission-handshake shutdown and instrumentation output encoding.

## 4.0.1 - 2026-09-10

- Removed automatic UICC disable/enable during Restore. Losing the privileged process can no longer
  strand the SIM in a persistently disabled state through this recovery path (#2).
- Country operations now request scoped shell phone-state permissions without connecting a
  UiAutomation accessibility client, avoiding the connection/teardown failure seen on Android 17.
- Preserve the permission or operation failure instead of replacing it with a teardown crash.
  Successful Restore clears the pending journal so another disguise can start normally.
- Name the failed Country or Network layer in the result, and report unknown IMS observations as
  unknown instead of registered. IMS failures caused by a globally faked Network identity remain a
  compatibility limit; Restore observes registration without automatically switching the SIM off.

## 4.0.0 - 2026-09-03

- Redesigned the Compose interface with Material 3 Expressive, adaptive wide-screen layouts, compact
  Shizuku status, country-first SIM details, full-card disclosure ripples and an always-visible action bar.
- Made target-app stopping an explicit manual action instead of part of apply/restore, and kept operation
  details behind a compact result-card disclosure.
- Added a privacy-safe `SRO-DIAGNOSTIC/1` summary that users can copy, share or attach to a GitHub issue.
- Added expressive press feedback across grouped and standalone actions, including a complete quick-tap
  expand-and-return cycle before the action runs, and animated Copy into a confirmation check.
- Restored the most recently applied preset when the app starts again.
- Started valid disguises directly instead of asking for a second confirmation.
- Stabilized Country apply and restore on Android 17 by letting the platform `am` command own the
  instrumentation watcher and by waiting for One UI 9's UiAutomation connection before finishing.
- Changed the Android application id to `com.ritelt.regionoverride`. Version 4 installs beside version
  3 rather than updating it in place, so any version 3 disguise must be restored before migration.
- Rewrote the user guide around the everyday workflow and replaced the legacy interface media.

## 3.8.0 - 2026-08-23

- Reworked the app around short, reversible disguise sessions with explicit Network and Country layers.
- Hardened restore ordering, pending-write journaling, SIM fingerprint binding and IMS recovery checks.
- Added editable target-app handling, a persistent restore notification and clearer live-state reporting.
- Added per-app language support for 15 languages, including RTL layout support for Arabic.
- Added animated conditional risk messaging and restored the original numeric and micro-label spacing.
- Documented the reproduced Samsung IMS failure mechanism, recovery sequence and compatibility limits.

This is the first packaged GitHub release. Validation currently covers one SM-S938B running Android 16 /
One UI 8.5 and Android 17 / One UI 9 Beta; other devices remain experimental.
