package com.riteldevelopment.carriertestoverride;

import android.os.Process;

/** Executed by the emulator CI script as ordinary shell, in a fresh process for each step. */
public final class ShellLeaseProbe {
    private static final String CARD = "00000000000000000000000000000001";
    private static final String TOKEN = "00000000-0000-4000-8000-000000000001";
    private static final int SUBSCRIPTION = 1;

    private ShellLeaseProbe() {}

    public static void main(String[] args) throws Exception {
        if (Process.myUid() != 2000) throw new AssertionError("Expected ordinary shell");
        int uid = Integer.parseInt(args[1]);
        switch (args[0]) {
            case "acquire":
                DeviceSessionLease.acquire(uid, CARD, SUBSCRIPTION, TOKEN);
                break;
            case "check":
                DeviceSessionLease.withOwner(uid, CARD, SUBSCRIPTION, TOKEN, () -> null);
                break;
            case "conflict":
                try {
                    DeviceSessionLease.acquire(uid, CARD, SUBSCRIPTION, TOKEN);
                } catch (IllegalStateException expected) {
                    break;
                }
                throw new AssertionError("Second owner acquired an active lease");
            case "release":
                DeviceSessionLease.release(uid, CARD, SUBSCRIPTION, TOKEN);
                break;
            default:
                throw new IllegalArgumentException("Unknown operation " + args[0]);
        }
        System.out.println("Lease probe passed: " + args[0] + " " + uid);
    }
}
