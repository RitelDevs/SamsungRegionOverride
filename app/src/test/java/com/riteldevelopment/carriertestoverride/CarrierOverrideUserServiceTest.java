package com.riteldevelopment.carriertestoverride;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.telephony.TelephonyManager;

import org.junit.Test;

public final class CarrierOverrideUserServiceTest {
    @Test
    public void skipsRecoveryWhenFakeNetworkWasNotRestored() {
        assertFalse(CarrierOverrideUserService.canRecoverIms(false, true, false));
        assertFalse(CarrierOverrideUserService.canRecoverIms(true, false, false));
        assertFalse(CarrierOverrideUserService.canRecoverIms(true, true, false));
    }

    @Test
    public void allowsRecoveryOnceNetworkIsKnownReal() {
        assertTrue(CarrierOverrideUserService.canRecoverIms(false, false, false));
        assertTrue(CarrierOverrideUserService.canRecoverIms(true, true, true));
    }

    @Test
    public void registeredSubscriptionIsObservedForTheEntireWindow() {
        FakeImsProbe probe = new FakeImsProbe();
        probe.registerAtRead = 1;

        String result = CarrierOverrideUserService.observeImsRecovery(probe);

        assertTrue(result.contains("registration and voice capability stable"));
        assertTrue(result.contains(CarrierOverrideUserService.VOICE_CALLS_UNVERIFIED));
        assertEquals(16, probe.reads);
        assertEquals(15, probe.pauses);
    }

    @Test
    public void naturallyRecoveredRegistrationIsReportedWithoutAReconnectionAction() {
        FakeImsProbe probe = new FakeImsProbe();
        probe.registerAtRead = 3;

        String result = CarrierOverrideUserService.observeImsRecovery(probe);

        assertTrue(result.contains("registration and voice capability stable"));
        assertEquals(16, probe.reads);
        assertEquals(15000L, probe.elapsedMillis);
    }

    @Test
    public void persistentUnregistrationHasABoundedWindowAndDisabledSimGuidance() {
        FakeImsProbe probe = new FakeImsProbe();

        String result = CarrierOverrideUserService.observeImsRecovery(probe);

        assertUnconfirmed(result);
        assertTrue(result.contains("were not stable"));
        assertTrue(result.contains("If this SIM is disabled, enable it in Settings"));
        assertTrue(result.contains("reboot alone does not re-enable it"));
        assertEquals(16, probe.reads);
        assertEquals(15000L, probe.elapsedMillis);
    }

    @Test
    public void singleFinalRegisteredSampleDoesNotProveStability() {
        FakeImsProbe probe = new FakeImsProbe();
        probe.registerAtRead = 16;

        assertUnconfirmed(CarrierOverrideUserService.observeImsRecovery(probe));
        assertEquals(15000L, probe.elapsedMillis);
    }

    @Test
    public void registeredWithoutVoiceIsNotRecovered() {
        FakeImsProbe probe = new FakeImsProbe();
        probe.registerAtRead = 1;
        probe.voiceAvailable = false;
        assertUnconfirmed(CarrierOverrideUserService.observeImsRecovery(probe));
        assertEquals(15000L, probe.elapsedMillis);
    }

    @Test
    public void delayedRegistrationLossIsNotHiddenByInitialSuccess() {
        FakeImsProbe probe = new FakeImsProbe();
        probe.registerAtRead = 1;
        probe.dropAtRead = 5;
        assertUnconfirmed(CarrierOverrideUserService.observeImsRecovery(probe));
    }

    @Test
    public void unreadableVoiceIsNotReportedAsHealthy() {
        FakeImsProbe probe = new FakeImsProbe();
        probe.registerAtRead = 1;
        probe.voiceUnreadable = true;
        assertUnconfirmed(CarrierOverrideUserService.observeImsRecovery(probe));
    }

    @Test
    public void unreadableRegistrationDoesNotStartARecoveryMutationOrClaimSuccess() {
        FakeImsProbe probe = new FakeImsProbe();
        probe.failAtRead = 1;

        String result = CarrierOverrideUserService.observeImsRecovery(probe);

        assertUnconfirmed(result);
        assertTrue(result.contains("SecurityException"));
        assertEquals(15, probe.pauses);
    }

    @Test
    public void registrationReadFailureDuringObservationPreservesFullObservationWindow() {
        FakeImsProbe probe = new FakeImsProbe();
        probe.failAtRead = 3;

        String result = CarrierOverrideUserService.observeImsRecovery(probe);

        assertUnconfirmed(result);
        assertEquals(16, probe.reads);
        assertEquals(15000L, probe.elapsedMillis);
    }

    @Test
    public void interruptionRemainsUnconfirmedAndPreservesTheInterruptFlag() {
        FakeImsProbe probe = new FakeImsProbe();
        probe.interruptPause = true;
        try {
            String result = CarrierOverrideUserService.observeImsRecovery(probe);

            assertUnconfirmed(result);
            assertTrue(result.contains("observation was interrupted"));
            assertTrue(Thread.currentThread().isInterrupted());
            assertEquals(1, probe.reads);
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    public void recoveryCanConfirmAfterAnEarlyUnreadableSample() {
        FakeImsProbe probe = new FakeImsProbe();
        probe.registerAtRead = 1;
        probe.failAtRead = 3;
        assertEquals(OperationReport.Ims.REGISTERED, CarrierOverrideUserService.observeRecovery(probe).ims);
        assertEquals(16, probe.reads);
    }

    @Test
    public void applyReadsTheLastSecondOfTheObservationWindow() {
        FakeImsProbe probe = new FakeImsProbe();
        probe.registerAtRead = 1;
        probe.dropAtRead = 9;
        assertEquals(OperationReport.Ims.UNREGISTERED, CarrierOverrideUserService.observeApply(probe, true).ims);
        assertEquals(8000L, probe.elapsedMillis);
    }

    @Test
    public void replacementCardCannotReportRegistrationOrLossForTheSelectedSim() {
        FakeImsProbe apply = new FakeImsProbe();
        apply.registerAtRead = 1;
        apply.dropAtRead = 9;
        apply.cardChangesAt = 9;
        assertEquals(OperationReport.Ims.UNCONFIRMED, CarrierOverrideUserService.observeApply(apply, true).ims);

        FakeImsProbe restore = new FakeImsProbe();
        restore.registerAtRead = 1;
        restore.cardChangesAt = 14;
        assertUnconfirmed(CarrierOverrideUserService.observeImsRecovery(restore));
        assertEquals(14, restore.reads);
    }

    @Test
    public void unreadableCardBreaksTheStableRunButDoesNotEndTheWindow() {
        for (int failureAt : new int[]{13, 14}) {
            FakeImsProbe probe = new FakeImsProbe();
            probe.registerAtRead = 1;
            probe.cardUnreadableAt = failureAt;
            OperationReport.Ims expected = failureAt == 13
                    ? OperationReport.Ims.REGISTERED : OperationReport.Ims.UNCONFIRMED;
            assertEquals(expected, CarrierOverrideUserService.observeRecovery(probe).ims);
            assertEquals(16, probe.reads);
            assertEquals(15000L, probe.elapsedMillis);
        }
    }

    @Test
    public void missingReadinessAfterCountryReloadSkipsTheNetworkWriteOnly() {
        CarrierOverrideUserService.Result result = new CarrierOverrideUserService.Result("APPLY", 5, true, true);
        CarrierOverrideUserService.applyLayers(result, () -> {
            TelephonyBridge.requireReadyState(TelephonyManager.SIM_STATE_NOT_READY);
            throw new AssertionError("a non-ready SIM must not be written");
        }, () -> "reloaded");
        assertEquals(OperationReport.Layer.SUCCESS, result.country);
        assertEquals(OperationReport.Layer.SKIPPED, result.sim);
    }

    @Test
    public void missingOriginalWithNoMarkersSkipsCountryRestore() {
        CarrierOverrideUserService.Result result = new CarrierOverrideUserService.Result("RESTORE", 5, true, true);
        CarrierOverrideUserService.restoreLayers(result, false,
                () -> { throw new OperationReport.BeforeWriteException("missing original"); },
                () -> { throw new AssertionError("country must never be called"); });
        assertEquals(OperationReport.Layer.SKIPPED, result.sim);
        assertEquals(OperationReport.Layer.SKIPPED, result.country);
    }

    @Test
    public void knownPrewriteFailureAndAmbiguousWriteBothSkipNetwork() {
        for (boolean prewrite : new boolean[]{true, false}) {
            CarrierOverrideUserService.Result result = new CarrierOverrideUserService.Result("APPLY", 5, true, true);
            CarrierOverrideUserService.applyLayers(result,
                    () -> { throw new AssertionError("network must never be called"); },
                    () -> {
                        if (prewrite) throw new OperationReport.BeforeWriteException("preflight failed");
                        throw new java.io.IOException("reply lost after write");
                    });
            assertEquals(OperationReport.Layer.SKIPPED, result.sim);
            assertEquals(prewrite ? OperationReport.Layer.SKIPPED : OperationReport.Layer.UNCERTAIN, result.country);
            assertEquals(0, result.report().succeededCount());
            assertEquals(2, result.report().requestedCount());
        }
    }

    @Test
    public void successfulNetworkRestoreIsPreservedWhenCountryReplyIsLost() {
        CarrierOverrideUserService.Result result = new CarrierOverrideUserService.Result("RESTORE", 5, true, true);
        CarrierOverrideUserService.restoreLayers(result, true, () -> "restored",
                () -> { throw new java.io.IOException("reply lost"); });
        assertEquals(OperationReport.Layer.SUCCESS, result.sim);
        assertEquals(OperationReport.Layer.UNCERTAIN, result.country);
        assertEquals(1, result.report().succeededCount());
    }

    @Test
    public void displayNameFailureCanRetryByItselfAfterConfirmedCountryClear() {
        CarrierOverrideUserService.Result first = new CarrierOverrideUserService.Result("RESTORE", 5, false, true);
        first.country = OperationReport.Layer.SUCCESS;
        CarrierOverrideUserService.restoreDisplayName(first, true, "Personal", 2,
                () -> { throw new java.io.IOException("could not verify label"); });
        assertEquals(OperationReport.Layer.SUCCESS, first.country);
        assertFalse(first.report().displayNameRestored);

        CarrierOverrideUserService.Result retry = new CarrierOverrideUserService.Result("RESTORE", 5, false, false);
        CarrierOverrideUserService.LayerCall unexpected = () -> { throw new AssertionError("unexpected layer write"); };
        CarrierOverrideUserService.restoreLayers(retry, false, unexpected, unexpected);
        CarrierOverrideUserService.restoreDisplayName(retry, true, "Personal", 2, () -> "confirmed label");
        assertTrue(retry.report().displayNameRestored);
        assertFalse(retry.anySuccess());
        assertEquals(OperationReport.Ims.NOT_CHECKED, retry.report().ims);
    }

    @Test
    public void partialCountryClearAndMissingNameBothAvoidDisplayWrites() {
        CarrierOverrideUserService.LayerCall unexpected = () -> { throw new AssertionError("unexpected name write"); };
        CarrierOverrideUserService.Result result = new CarrierOverrideUserService.Result("RESTORE", 5, false, true);
        result.country = OperationReport.Layer.UNCERTAIN;
        CarrierOverrideUserService.restoreDisplayName(result, true, "old", 2, unexpected);
        assertFalse(result.report().displayNameRestored);
        result.country = OperationReport.Layer.SUCCESS;
        CarrierOverrideUserService.restoreDisplayName(result, true, null, -1, unexpected);
        assertFalse(result.report().displayNameRestored);
    }

    @Test
    public void unconfirmedNetworkRecoveryCannotWriteTheLabelEvenWithoutCountry() {
        CarrierOverrideUserService.Result result = new CarrierOverrideUserService.Result("RESTORE", 5, true, false);
        result.sim = OperationReport.Layer.UNCERTAIN;
        CarrierOverrideUserService.restoreDisplayName(result, true, "Personal", 2,
                () -> { throw new AssertionError("unexpected label write"); });
        assertFalse(result.report().displayNameRestored);
    }

    @Test
    public void delayedLabelChangeKeepsOnlyTheLabelPendingWithoutWritingAgain() {
        CarrierOverrideUserService.Result result = new CarrierOverrideUserService.Result("RESTORE", 5, false, true);
        result.country = OperationReport.Layer.SUCCESS;
        int[] writes = {0};
        CarrierOverrideUserService.restoreDisplayName(result, true, "Personal", 2, () -> {
            writes[0]++;
            return "confirmed";
        });
        assertTrue(result.nameConfirmed);
        FakeImsProbe probe = new FakeImsProbe();
        probe.registerAtRead = 1;
        CarrierOverrideUserService.finishRecovery(result, probe, true, "Personal", 2, () -> {
            assertEquals(15000L, probe.elapsedMillis);
            return new String[]{"Personal", "3"};
        });
        assertEquals(1, writes[0]);
        assertFalse(result.report().displayNameRestored);
        assertEquals(OperationReport.Layer.SUCCESS, result.country);
        assertEquals(OperationReport.Ims.REGISTERED, result.ims);
    }

    @Test
    public void unreadableLabelAfterObservationDoesNotUndoConfirmedLayersOrRetryAWrite() {
        CarrierOverrideUserService.Result result = new CarrierOverrideUserService.Result("RESTORE", 5, true, true);
        result.sim = result.country = OperationReport.Layer.SUCCESS;
        CarrierOverrideUserService.finishRecovery(result, new FakeImsProbe(), true, "Personal", 2,
                () -> { throw new IllegalStateException("selected SIM no longer available"); });
        assertFalse(result.report().displayNameRestored);
        assertEquals(2, result.report().succeededCount());
    }

    private static void assertUnconfirmed(String result) {
        // The repository parses this marker independently of layer success/failure.
        assertTrue(result.startsWith(CarrierOverrideUserService.IMS_RECOVERY_UNCONFIRMED));
        assertFalse(result.contains("ERROR:"));
    }

    private static final class FakeImsProbe implements CarrierOverrideUserService.ImsRecoveryProbe {
        int registerAtRead = Integer.MAX_VALUE;
        int failAtRead = Integer.MAX_VALUE;
        int dropAtRead = Integer.MAX_VALUE;
        int cardChangesAt = Integer.MAX_VALUE;
        int cardUnreadableAt = Integer.MAX_VALUE;
        boolean voiceAvailable = true;
        boolean voiceUnreadable;
        boolean interruptPause;
        int reads;
        int pauses;
        long elapsedMillis;

        @Override
        public boolean isRegistered() {
            reads++;
            if (reads == failAtRead) {
                throw new SecurityException("Read unavailable");
            }
            return reads >= registerAtRead && reads < dropAtRead;
        }

        @Override
        public boolean isVoiceAvailable() {
            if (voiceUnreadable) throw new SecurityException("Voice unavailable");
            return voiceAvailable;
        }

        @Override
        public boolean isSelectedCard() {
            if (reads == cardUnreadableAt) throw new IllegalStateException("SIM identity unavailable");
            return reads < cardChangesAt;
        }

        @Override
        public void pause(long millis) throws InterruptedException {
            pauses++;
            if (interruptPause) {
                throw new InterruptedException("Observation cancelled");
            }
            elapsedMillis += millis;
        }
    }
}
