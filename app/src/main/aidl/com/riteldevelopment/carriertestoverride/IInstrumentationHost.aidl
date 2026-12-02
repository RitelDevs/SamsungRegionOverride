package com.riteldevelopment.carriertestoverride;

import com.riteldevelopment.carriertestoverride.ICarrierOverrideService;

/** A handle to the default process that will execute the Country instrumentation. */
interface IInstrumentationHost {
    boolean supports(boolean persistent);
    void reserve(String token, int subId, String expectedFingerprint, ICarrierOverrideService service);
    void release(String token);
    boolean isEntered(String token);
    void permissionsDelegated(String token);
}
