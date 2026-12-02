package com.riteldevelopment.carriertestoverride;

/** Versioned AIDL reply. Only the fixed header fields are machine-readable; detail is opaque. */
public final class OperationReport {
    private static final String VERSION = "SRO/1";
    /** SKIPPED means no layer write was submitted. UNCERTAIN covers writes with unverified effects. */
    public enum Layer { NOT_REQUESTED, SKIPPED, UNCERTAIN, SUCCESS }
    public enum Ims { NOT_CHECKED, REGISTERED, UNREGISTERED, UNCONFIRMED }

    /** All downstream calls must guarantee that no mutation was submitted before throwing this. */
    public static class BeforeWriteException extends Exception {
        public BeforeWriteException(String message) { super(message); }
        public BeforeWriteException(String message, Throwable cause) { super(message, cause); }
    }

    public final Layer sim;
    public final Layer country;
    public final Ims ims;
    public final String detail;
    /** True when the name was verified or the request did not require a name restore. */
    public final boolean displayNameRestored;
    private final String kind;
    private final int subId;

    OperationReport(String kind, int subId, Layer sim, Layer country, Ims ims,
            boolean displayNameRestored, String detail) {
        this.kind = kind;
        this.subId = subId;
        this.sim = sim;
        this.country = country;
        this.ims = ims;
        this.detail = detail;
        this.displayNameRestored = displayNameRestored;
    }

    public int succeededCount() {
        return (sim == Layer.SUCCESS ? 1 : 0) + (country == Layer.SUCCESS ? 1 : 0);
    }

    public int requestedCount() {
        return (sim == Layer.NOT_REQUESTED ? 0 : 1) + (country == Layer.NOT_REQUESTED ? 0 : 1);
    }

    String[] encode() {
        return new String[]{VERSION, kind, Integer.toString(subId), sim.name(), country.name(),
                ims.name(), Boolean.toString(displayNameRestored), detail};
    }

    public static OperationReport parse(String[] wire, String expectedKind, int expectedSubId,
            boolean requestedSim, boolean requestedCountry) {
        if (wire == null || wire.length != 8 || !VERSION.equals(wire[0])
                || !expectedKind.equals(wire[1]) || !Integer.toString(expectedSubId).equals(wire[2])
                || wire[3] == null || wire[4] == null || wire[5] == null || wire[7] == null
                || !("true".equals(wire[6]) || "false".equals(wire[6]))) {
            throw new IllegalArgumentException("Incomplete or mismatched service reply");
        }
        Layer sim = Layer.valueOf(wire[3]);
        Layer country = Layer.valueOf(wire[4]);
        if (requestedSim != (sim != Layer.NOT_REQUESTED)
                || requestedCountry != (country != Layer.NOT_REQUESTED)) {
            throw new IllegalArgumentException("Service replied for different layers");
        }
        return new OperationReport(expectedKind, expectedSubId, sim, country,
                Ims.valueOf(wire[5]), Boolean.parseBoolean(wire[6]), wire[7]);
    }
}
