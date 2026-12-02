package com.riteldevelopment.carriertestoverride;

import org.junit.Test;
import static org.junit.Assert.*;

public class OperationReportTest {
    private final OperationReport result = new OperationReport("RESTORE", 7,
            OperationReport.Layer.SUCCESS, OperationReport.Layer.UNCERTAIN,
            OperationReport.Ims.UNCONFIRMED, false, "Layers: 2/2 succeeded\nIMS: registered\nERROR: user label");

    @Test public void arbitraryMultilineDetailCannotChangeStatus() {
        OperationReport receipt = OperationReport.parse(result.encode(), "RESTORE", 7, true, true);
        assertEquals(1, receipt.succeededCount());
        assertEquals(2, receipt.requestedCount());
        assertEquals(OperationReport.Layer.UNCERTAIN, receipt.country);
        assertEquals(OperationReport.Ims.UNCONFIRMED, receipt.ims);
        assertFalse(receipt.displayNameRestored);
        assertEquals(result.detail, receipt.detail);
    }

    @Test public void rejectTruncatedUnknownAndMismatchedReplies() {
        assertThrows(IllegalArgumentException.class, () -> OperationReport.parse(null, "RESTORE", 7, true, true));
        assertThrows(IllegalArgumentException.class, () -> OperationReport.parse(new String[7], "RESTORE", 7, true, true));
        assertThrows(IllegalArgumentException.class, () -> OperationReport.parse(result.encode(), "APPLY", 7, true, true));
        assertThrows(IllegalArgumentException.class, () -> OperationReport.parse(result.encode(), "RESTORE", 8, true, true));
        assertThrows(IllegalArgumentException.class, () -> OperationReport.parse(result.encode(), "RESTORE", 7, false, true));
        for (int at : new int[]{0, 3, 4, 5, 6}) {
            String[] wire = result.encode();
            wire[at] = "unknown";
            assertThrows(IllegalArgumentException.class, () -> OperationReport.parse(wire, "RESTORE", 7, true, true));
        }
    }
}
