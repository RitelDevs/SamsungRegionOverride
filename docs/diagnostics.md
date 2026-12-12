# Diagnostics

When a user reports a failure, the safest useful payload is the app-generated diagnostic text, not a
device dump. Open the result card, expand **Diagnostic**, copy or share the text beginning with
`SRO-DIAGNOSTIC/1`, and paste it into the issue form's optional diagnostic field.

The app-generated report contains only an allow-listed summary: app version, manufacturer/model, Android
API level, operation, selected layer categories, SIM slot number, target country ISO, target-app count,
result tone, sampled IMS state, Shizuku state category, operation stage, failure category, runtime
capability availability and (when useful) the exception class name. It never includes a subscription ID,
ICCID, IMSI, IMEI, EID, phone number, SIM fingerprint, ADB serial, full build fingerprint, package list,
raw exception message, logcat, dumpsys or bugreport.

## Report Flow

1. Attempt Restore and record its result before collecting a report. Restore observes IMS read-only for
   up to 15 seconds and never disables or cycles UICC. If calls or messages remain affected after the real
   identity is restored, check the SIM in Android Settings and re-enable it there if needed. Version 4.0.0
   could leave UICC persistently disabled; reboot alone does not re-enable a disabled SIM. If Restore
   fails, report that failure rather than assuming the real identity was restored.
2. Expand the result card and review the local operation details on the device. These details may contain
   raw framework output and are for local diagnosis only.
3. Copy or share the generated diagnostic text. Do not paste the local detail block or a full logcat.
4. Use **Report issue** to open the GitHub bug form, then paste the reviewed diagnostic text into the
   optional field and describe the reproduction steps, selected layers and restore result.

The app does not read or upload global logcat automatically. Android applications cannot reliably obtain a
privacy-safe system log, and Shizuku shell access would expose other apps and communications metadata.
For a case that genuinely needs system logs, a maintainer should request a narrowly filtered, user-reviewed
capture separately; it is never the default report path.

## Maintainer Triage

Use the diagnostic category to choose the next check:

Read `operation`, `failure` and `ims` separately: they describe the requested action, its failure
category, and a sampled registration state. An operation can clear the overrides while IMS is still
unregistered or unavailable; an unavailable sample does not prove registration failure. The result title
identifies **App country failed** or **SIM operator failed** when one layer fails, and **Operation failed**
when both fail. Expand local details to distinguish an override failure from unconfirmed IMS recovery.

- For `failure=VALIDATION`, check the selected SIM, original values and `shizuku` permission state.
- For `failure=SIM_LAYER`, `COUNTRY_LAYER` or `MULTIPLE_LAYERS`, compare the requested layers with the
  local operation details. `ERROR` means no requested layer succeeded. If one of two succeeded the
  result is `PARTIAL`. A skipped layer keeps its previous state. An uncertain write requires recovery.
- For `failure=DISPLAY_NAME`, the subscription label still needs attention. Retry Restore for that SIM.
- For `failure=SESSION_RELEASE`, the layer receipt is still valid. Keep the owning app and its data.
  The next operation on the same SIM can reuse the saved token. Do not repeat a confirmed telephony
  write merely to clean up a lease.
- `operation=FORGET_INCOMPLETE_NETWORK` acknowledges an old pending record without an original MCC/MNC.
  It does not write to telephony, verify calls, or clear other layers.
- For `failure=IMS`, ask for the before, after and restore observations. `ims=UNCONFIRMED` indicates
  insufficient evidence of recovery. `UNKNOWN` can mean the service returned no usable observation.
- For `failure=OPERATION`, inspect the app version, stage and runtime availability before requesting
  a focused reproduction on the affected firmware.

The IMS reports in issues [#3](https://github.com/RitelDevs/SamsungRegionOverride/issues/3) and
[#4](https://github.com/RitelDevs/SamsungRegionOverride/issues/4) concern the global SIM operator override.
If App country alone satisfies the target app, leaving SIM operator off may reduce exposure, but does
not guarantee that IMS will remain registered. Do not report a successful override or a short healthy
IMS sample as proof that the underlying IMS limitation is fixed.

Restore diagnostics include `voice_calls=NOT_TESTED`. IMS registration and reported voice capability
are observations, not an end-to-end call test. A report of calls failing until the SIM is manually
disabled and enabled needs before/after voice-capability and call-failure evidence. Do not infer its
root cause from the earlier unregistered-IMS reproduction. The app never cycles the SIM automatically.
