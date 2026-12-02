package com.riteldevelopment.carriertestoverride;

/** Read-only shell diagnostics. Mutations go through the app's card-bound recovery session. */
public final class RuntimeProbe {
    private RuntimeProbe() {
    }

    public static void main(String[] args) {
        try {
            if (args.length > 0) {
                runCommand(args);
                return;
            }
            System.out.println(TelephonyBridge.inspectRuntime());
        } catch (Throwable throwable) {
            throwable.printStackTrace(System.err);
            System.exit(1);
        }
    }

    private static void runCommand(String[] args) throws Exception {
        String command = args[0];
        if ("sim-probe".equals(command) && args.length == 1) {
            System.out.println(TelephonyBridge.inspectRuntime());
            return;
        }
        if ("methods".equals(command) && args.length == 2) {
            System.out.println(TelephonyBridge.listMethods("telephony", args[1]));
            return;
        }
        if ("sub-methods".equals(command) && args.length == 2) {
            System.out.println(TelephonyBridge.listMethods("sub", args[1]));
            return;
        }
        if ("ims-state".equals(command) && args.length == 2) {
            System.out.println("isImsRegistered(" + args[1] + ")="
                    + TelephonyBridge.isImsRegistered(Integer.parseInt(args[1])));
            return;
        }
        if ("sim-fingerprint".equals(command) && args.length == 2) {
            String fingerprint = TelephonyBridge.readSimFingerprint(Integer.parseInt(args[1]));
            System.out.println("simFingerprint(" + args[1] + ")="
                    + (fingerprint == null ? "<unavailable>" : "available"));
            return;
        }
        if ("display-read".equals(command) && args.length == 2) {
            String[] captured = TelephonyBridge.readDisplayName(Integer.parseInt(args[1]));
            System.out.println(captured == null
                    ? "displayName: unreadable on this build"
                    : "displayName=" + captured[0] + " source=" + captured[1]);
            return;
        }
        throw new IllegalArgumentException("Usage: RuntimeProbe [sim-probe | methods NAME_SUBSTRING"
                + " | sub-methods NAME_SUBSTRING | ims-state SUB_ID | sim-fingerprint SUB_ID"
                + " | display-read SUB_ID]");
    }
}
