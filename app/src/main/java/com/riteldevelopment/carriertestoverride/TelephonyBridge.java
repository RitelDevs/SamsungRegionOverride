package com.riteldevelopment.carriertestoverride;

import android.os.IBinder;
import android.os.Process;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyManager;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

final class TelephonyBridge {
    private static final String INTERFACE_NAME = "com.android.internal.telephony.ITelephony";
    private static final String SUB_INTERFACE_NAME = "com.android.internal.telephony.ISub";
    private static final String METHOD_NAME = "setCarrierTestOverride";

    private TelephonyBridge() {
    }

    static String inspectRuntime() throws Exception {
        Object telephony = getTelephonyProxy();
        Class<?> iface = Class.forName(INTERFACE_NAME);
        List<String> matches = new ArrayList<>();
        for (Method method : iface.getMethods()) {
            if (METHOD_NAME.equals(method.getName()) || "refreshUiccProfile".equals(method.getName())) {
                matches.add(signature(method));
            }
        }
        matches.sort(Comparator.naturalOrder());
        return "uid=" + Process.myUid()
                + "\nproxy=" + telephony.getClass().getName()
                + "\nmethods=" + (matches.isEmpty() ? "<none>" : String.join(" | ", matches));
    }

    static String applySimOverride(int subId, String mccMnc, String imsi, String carrierName,
            String expectedFingerprint)
            throws Exception {
        String numeric;
        String testImsi;
        String name;
        Method method;
        Object telephony;
        try {
            requireValidSubId(subId);
            numeric = requireMccMnc(mccMnc);
            testImsi = requireImsi(imsi);
            name = requireName(carrierName);
            method = findCarrierOverrideMethod();
            telephony = getTelephonyProxy();
        } catch (Exception failure) {
            throw new OperationReport.BeforeWriteException("SIM operator apply could not start", failure);
        }
        requireReadyCard(subId, expectedFingerprint);
        invoke(method, telephony, buildCarrierOverrideArguments(
                method, subId, numeric, testImsi, name, name));
        verifyOperator(numeric, name, () -> readSimOperator(subId), () -> readOperatorName(subId),
                Thread::sleep);
        verifySameCardAfterWrite(subId, expectedFingerprint);
        return "SIM identity: verified MCC/MNC=" + numeric + " and operator name=" + name
                + " on subId=" + subId + ". Test IMSI and PNN were submitted without independent readback.";
    }

    static String restoreOriginal(int subId, String originalMccMnc, String originalSpn,
            String expectedFingerprint) throws Exception {
        String numeric;
        String name = originalSpn == null || originalSpn.isEmpty() ? null : originalSpn;
        Method method;
        Object telephony;
        try {
            requireValidSubId(subId);
            numeric = requireMccMnc(originalMccMnc);
            method = findCarrierOverrideMethod();
            telephony = getTelephonyProxy();
        } catch (Exception failure) {
            throw new OperationReport.BeforeWriteException("Saved SIM operator could not be restored", failure);
        }
        requireReadyCard(subId, expectedFingerprint);
        invoke(method, telephony, buildCarrierOverrideArguments(
                method, subId, numeric, null, null, name));
        verifyOperator(numeric, name, () -> readSimOperator(subId), () -> readOperatorName(subId),
                Thread::sleep);
        verifySameCardAfterWrite(subId, expectedFingerprint);
        return "SIM identity: verified the saved MCC/MNC=" + numeric + " on subId=" + subId
                + (name != null ? " and operator name=" + name : ". No operator name was captured.")
                + "\nRequested fallback to SIM records for the other test fields."
                + "\nNote: AOSP has no separate clear API, so a reboot is the definitive restore.";
    }

    /**
     * Lists methods of a hidden telephony interface whose name matches {@code pattern}, for the
     * diagnostic entry point. Hidden interfaces differ by vendor and version, so finding the available
     * recovery call on a given build is a matter of looking rather than assuming.
     *
     * @param scope {@code sub} for {@code ISub}, anything else for {@code ITelephony}
     */
    static String listMethods(String scope, String pattern) throws Exception {
        Class<?> iface = Class.forName("sub".equals(scope) ? SUB_INTERFACE_NAME : INTERFACE_NAME);
        List<String> matches = new ArrayList<>();
        for (Method method : iface.getMethods()) {
            if (method.getName().toLowerCase(java.util.Locale.ROOT)
                    .contains(pattern.toLowerCase(java.util.Locale.ROOT))) {
                matches.add(signature(method));
            }
        }
        matches.sort(Comparator.naturalOrder());
        return matches.isEmpty() ? "<no match for " + pattern + ">" : String.join("\n", matches);
    }

    /** Passed as the calling package for ISub reads; this code runs as uid 2000, which is that package. */
    private static final String SHELL_PACKAGE = "com.android.shell";

    /** No display name was captured, so there is nothing to restore. Mirrors the AIDL constant. */
    static final int DISPLAY_NAME_SOURCE_NONE = -1;

    /**
     * Reads a subscription's display name and the source that set it.
     *
     * <p>This is the half of "restore" that used to be missing. The app country layer's name override
     * does not only live in the transient CarrierConfig — the framework copies it into the subscription
     * database as {@code displayName} with {@code displayNameSource=CARRIER}, which is why a foreign
     * operator name survived both restore and reboot. Putting it back means knowing what it was, and
     * the only honest moment to learn that is before the first override.</p>
     *
     * <p>Read here rather than in the app process because it needs {@code READ_PHONE_STATE}, which the
     * app does not hold and this shell-uid service does.</p>
     *
     * @return {@code {name, source}}, or null when the name is unreadable on this build — in which case
     *         the caller stores nothing and restore later skips the name entirely.
     */
    static String[] readDisplayName(int subId) throws Exception {
        return displayName(activeSubscriptionInfo(subId));
    }

    static String[] readVerifiedDisplayName(int subId, String expectedFingerprint) throws Exception {
        Object info = activeSubscriptionInfo(subId);
        if (!expectedFingerprint.equals(simFingerprint(info))) {
            throw new IllegalStateException("The selected SIM changed or is unavailable during display name verification");
        }
        return displayName(info);
    }

    private static String[] displayName(Object info) throws Exception {
        if (info == null) {
            return null;
        }
        Object name = invokeForResult(info.getClass().getMethod("getDisplayName"), info, new Object[0]);
        if (name == null) {
            return null;
        }
        int source = DISPLAY_NAME_SOURCE_NONE;
        try {
            Object reported = invokeForResult(
                    info.getClass().getMethod("getDisplayNameSource"), info, new Object[0]);
            if (reported instanceof Integer) {
                source = (Integer) reported;
            }
        } catch (Throwable unavailable) {
            // getDisplayNameSource is not public API. Without it the name is still worth keeping, but
            // restore will decline to write it rather than guess a priority — see restoreDisplayName.
        }
        return new String[]{name.toString(), Integer.toString(source)};
    }

    static void requireFingerprint(int subId, String expected) throws OperationReport.BeforeWriteException {
        try {
            if (expected != null && !expected.isEmpty() && expected.equals(readSimFingerprint(subId))) return;
        } catch (Exception unreadable) {
            throw new OperationReport.BeforeWriteException("Cannot verify the selected SIM before writing", unreadable);
        }
        throw new OperationReport.BeforeWriteException("The selected SIM changed or is unavailable");
    }

    private static void requireReadyCard(int subId, String expected) throws OperationReport.BeforeWriteException {
        int state;
        try {
            int slot = SubscriptionManager.getSlotIndex(subId);
            state = slot < 0 ? TelephonyManager.SIM_STATE_UNKNOWN : defaultManager().getSimState(slot);
        } catch (Exception unavailable) {
            throw new OperationReport.BeforeWriteException("Cannot check SIM readiness before writing", unavailable);
        }
        requireReadyState(state);
        requireFingerprint(subId, expected);
    }

    static void requireReadyState(int state) throws OperationReport.BeforeWriteException {
        if (state != TelephonyManager.SIM_STATE_READY) {
            throw new OperationReport.BeforeWriteException("SIM operator was not changed: the selected SIM is not READY");
        }
    }

    private static void verifySameCardAfterWrite(int subId, String expected) throws Exception {
        if (!expected.equals(readSimFingerprint(subId))) {
            throw new IllegalStateException("SIM identity changed or became unavailable during verification");
        }
    }

    /**
     * One-way card identity used only to prevent a saved snapshot being restored onto a replacement
     * SIM that happened to inherit the same subId. The raw ICCID never leaves this method.
     */
    static String readSimFingerprint(int subId) throws Exception {
        return simFingerprint(activeSubscriptionInfo(subId));
    }

    private static String simFingerprint(Object info) throws Exception {
        if (info == null) {
            return null;
        }
        Method getter;
        try {
            getter = info.getClass().getMethod("getIccId");
        } catch (NoSuchMethodException unavailable) {
            return null;
        }
        Object raw = invokeForResult(getter, info, new Object[0]);
        if (!(raw instanceof String) || ((String) raw).trim().isEmpty()) {
            return null;
        }
        byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(((String) raw).trim().getBytes(StandardCharsets.UTF_8));
        StringBuilder encoded = new StringBuilder();
        for (int index = 0; index < 16; index++) {
            encoded.append(String.format(java.util.Locale.ROOT, "%02x", digest[index] & 0xff));
        }
        return encoded.toString();
    }

    private static Object activeSubscriptionInfo(int subId) throws Exception {
        requireValidSubId(subId);
        Class<?> iface = Class.forName(SUB_INTERFACE_NAME);
        Method getter = null;
        for (Method candidate : iface.getMethods()) {
            if (!"getActiveSubscriptionInfo".equals(candidate.getName())) {
                continue;
            }
            Class<?>[] params = candidate.getParameterTypes();
            if (params.length >= 1 && params[0] == int.class) {
                getter = candidate;
                break;
            }
        }
        if (getter == null) {
            return null;
        }
        // The optional third string is an attribution tag. The shell has no declared tag for this read.
        Class<?>[] params = getter.getParameterTypes();
        Object[] args = new Object[params.length];
        args[0] = subId;
        for (int i = 1; i < args.length; i++) {
            args[i] = i == 1 && params[i] == String.class ? SHELL_PACKAGE : null;
        }
        return invokeForResult(getter, getProxy("isub", SUB_INTERFACE_NAME), args);
    }

    /**
     * Writes a captured display name back onto the subscription record.
     *
     * <p>Deliberately refuses to run without the original source. The platform ranks name sources and
     * ignores a write that would downgrade one, so an invented source either silently does nothing or
     * pins the name at the wrong priority. Leaving a stale name is a cosmetic defect; writing a wrong
     * one at the wrong priority is a worse and stickier one.</p>
     *
     * <p>Never fatal — this runs inside a restore that has already succeeded.</p>
     */
    static String restoreDisplayName(int subId, String name, int source, String expectedFingerprint)
            throws Exception {
        requireValidSubId(subId);
        if (name == null || name.trim().isEmpty() || source < 0) {
            throw new OperationReport.BeforeWriteException("The original display name or its source is unavailable");
        }
        if (matchesDisplayName(name, source, readVerifiedDisplayName(subId, expectedFingerprint))) {
            return "Display name: the saved name and source already match.";
        }
        Class<?> iface = Class.forName(SUB_INTERFACE_NAME);
        Method setter;
        try {
            setter = iface.getMethod("setDisplayNameUsingSrc", String.class, int.class, int.class);
        } catch (NoSuchMethodException missing) {
            throw new OperationReport.BeforeWriteException("Display name setter unavailable", missing);
        }
        Object proxy = getProxy("isub", SUB_INTERFACE_NAME);
        requireFingerprint(subId, expectedFingerprint);
        Object updateCount = invokeForResult(setter, proxy, new Object[]{name, subId, source});
        verifyDisplayName(name, source, updateCount,
                () -> readVerifiedDisplayName(subId, expectedFingerprint), Thread::sleep);
        return "Display name: verified " + name + " (source=" + source + ")";
    }

    interface DisplayNameReader { String[] read() throws Exception; }

    static boolean matchesDisplayName(String name, int source, String[] observed) {
        return observed != null && observed.length == 2 && name.equals(observed[0])
                && Integer.toString(source).equals(observed[1]);
    }

    static void verifyDisplayName(String name, int source, Object changed, DisplayNameReader reader,
            Pause pause) throws Exception {
        for (int sample = 0; sample <= READBACK_RETRIES; sample++) {
            if (matchesDisplayName(name, source, reader.read())) return;
            if (sample < READBACK_RETRIES) pause.sleep(READBACK_INTERVAL_MILLIS);
        }
        throw new IllegalStateException("Display name/source could not be verified after setter returned " + changed);
    }

    /** Registration alone does not prove voice capability or working calls. */
    static boolean isImsRegistered(int subId) throws Exception {
        Class<?> iface = Class.forName(INTERFACE_NAME);
        Method method = iface.getMethod("isImsRegistered", int.class);
        return (Boolean) method.invoke(getTelephonyProxy(), subId);
    }

    static boolean isImsVoiceAvailable(int subId) throws Exception {
        Class<?> iface = Class.forName(INTERFACE_NAME);
        Method available = iface.getMethod("isAvailable", int.class, int.class, int.class);
        Class<?> capabilities = Class.forName("android.telephony.ims.feature.MmTelFeature$MmTelCapabilities");
        int voice = capabilities.getField("CAPABILITY_TYPE_VOICE").getInt(null);
        Class<?> registration = Class.forName("android.telephony.ims.stub.ImsRegistrationImplBase");
        Object proxy = getTelephonyProxy();
        Exception failure = null;
        boolean queried = false;
        for (String name : new String[]{"REGISTRATION_TECH_LTE", "REGISTRATION_TECH_IWLAN",
                "REGISTRATION_TECH_CROSS_SIM", "REGISTRATION_TECH_NR"}) {
            int technology;
            try {
                technology = registration.getField(name).getInt(null);
            } catch (NoSuchFieldException unavailable) {
                continue;
            }
            try {
                queried = true;
                if (Boolean.TRUE.equals(invokeForResult(available, proxy,
                        new Object[]{subId, voice, technology}))) return true;
            } catch (Exception unreadable) {
                failure = unreadable;
            }
        }
        if (failure != null) throw failure;
        if (!queried) throw new NoSuchFieldException("No supported IMS registration technology");
        return false;
    }

    private static String readSimOperator(int subId) throws Exception {
        return readOperatorProperty(subId, "getSimOperator");
    }

    private static String readOperatorName(int subId) throws Exception {
        return readOperatorProperty(subId, "getSimOperatorName");
    }

    private static TelephonyManager defaultManager() throws Exception {
        Class<?> manager = Class.forName("android.telephony.TelephonyManager");
        return (TelephonyManager) invokeForResult(manager.getMethod("getDefault"), null, new Object[0]);
    }

    private static String readOperatorProperty(int subId, String property) throws Exception {
        return (String) invokeForResult(TelephonyManager.class.getMethod(property, int.class),
                defaultManager(), new Object[]{subId});
    }

    interface OperatorReader { String read() throws Exception; }
    interface Pause { void sleep(long millis) throws InterruptedException; }
    private static final int READBACK_RETRIES = 10;
    private static final long READBACK_INTERVAL_MILLIS = 200;

    static void verifyRestoredOperator(String expected, OperatorReader reader, Pause pause)
            throws Exception {
        verifyOperator(expected, null, reader, null, pause);
    }

    static void verifyOperator(String expected, String expectedName, OperatorReader numeric,
            OperatorReader operatorName, Pause pause) throws Exception {
        String validExpected = requireMccMnc(expected);
        for (int sample = 0; sample <= READBACK_RETRIES; sample++) {
            if (validExpected.equals(numeric.read()) &&
                    (expectedName == null || expectedName.equals(operatorName.read()))) return;
            if (sample < READBACK_RETRIES) pause.sleep(READBACK_INTERVAL_MILLIS);
        }
        throw new IllegalStateException("SIM operator readback did not confirm the requested identity; retry Restore");
    }

    private static Object getTelephonyProxy() throws Exception {
        return getProxy("phone", INTERFACE_NAME);
    }

    /** Resolves a system Binder service and wraps it in its hidden {@code $Stub} interface proxy. */
    private static Object getProxy(String serviceName, String ifaceName) throws Exception {
        Class<?> serviceManager = Class.forName("android.os.ServiceManager");
        Method getService = serviceManager.getMethod("getService", String.class);
        IBinder binder = (IBinder) getService.invoke(null, serviceName);
        if (binder == null) {
            throw new IllegalStateException(serviceName + " Binder service is unavailable");
        }

        Class<?> stub = Class.forName(ifaceName + "$Stub");
        Method asInterface = stub.getMethod("asInterface", IBinder.class);
        Object proxy = asInterface.invoke(null, binder);
        if (proxy == null) {
            throw new IllegalStateException(ifaceName + ".Stub.asInterface returned null");
        }
        return proxy;
    }

    private static Method findCarrierOverrideMethod() throws Exception {
        Class<?> iface = Class.forName(INTERFACE_NAME);
        List<String> found = new ArrayList<>();
        for (Method method : iface.getMethods()) {
            if (!METHOD_NAME.equals(method.getName())) {
                continue;
            }
            found.add(signature(method));
            Class<?>[] params = method.getParameterTypes();
            if ((params.length != 8 && params.length != 10) || params[0] != int.class) {
                continue;
            }
            boolean stringsOnly = true;
            for (int i = 1; i < params.length; i++) {
                if (params[i] != String.class) {
                    stringsOnly = false;
                    break;
                }
            }
            if (stringsOnly && Modifier.isPublic(method.getModifiers())) {
                return method;
            }
        }
        throw new NoSuchMethodException(
                "Expected setCarrierTestOverride(int + 7/9 Strings); runtime candidates=" + found);
    }

    /**
     * PNN and SPN are separate parameters because restore must treat them differently: only the SPN was
     * ever captured, so writing that same string into the PNN slot would leave a fake network name in
     * place instead of letting the SIM's own EF_PNN record answer again.
     */
    private static Object[] buildCarrierOverrideArguments(Method method, int subId,
            String mccMnc, String imsi, String pnn, String spn) {
        Object[] args = new Object[method.getParameterCount()];
        args[0] = subId;
        args[1] = mccMnc;
        args[2] = imsi;
        args[3] = null; // ICCID
        args[4] = null; // GID1
        args[5] = null; // GID2
        args[6] = pnn;
        args[7] = spn;
        if (args.length == 10) {
            args[8] = null; // carrier privilege rules
            args[9] = null; // APN
        }
        return args;
    }

    private static void invoke(Method method, Object target, Object[] args) throws Exception {
        invokeForResult(method, target, args);
    }

    /** Same call and same unwrapping as {@link #invoke}, for the reads whose return value is the point. */
    private static Object invokeForResult(Method method, Object target, Object[] args)
            throws Exception {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception) {
                throw (Exception) cause;
            }
            throw new RuntimeException(cause);
        }
    }

    private static void requireValidSubId(int subId) {
        if (subId < 0) {
            throw new IllegalArgumentException("Invalid subId: " + subId);
        }
    }

    private static String normalizeMccMnc(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.matches("[0-9]{5,6}") ? trimmed : null;
    }

    private static String normalizeName(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        return trimmed.length() <= 80 ? trimmed : trimmed.substring(0, 80);
    }

    private static String requireMccMnc(String value) {
        String normalized = normalizeMccMnc(value);
        if (normalized == null) {
            throw new IllegalArgumentException("MCC/MNC must be 5 or 6 digits");
        }
        return normalized;
    }

    private static String requireImsi(String value) {
        String normalized = value == null ? "" : value.trim();
        if (!normalized.matches("[0-9]{14,15}")) {
            throw new IllegalArgumentException("Test IMSI must be 14 or 15 digits");
        }
        return normalized;
    }

    private static String requireName(String value) {
        String normalized = normalizeName(value);
        if (normalized == null) {
            throw new IllegalArgumentException("Carrier name must not be empty");
        }
        return normalized;
    }

    private static String signature(Method method) {
        StringBuilder builder = new StringBuilder(method.getName()).append('(');
        Class<?>[] params = method.getParameterTypes();
        for (int i = 0; i < params.length; i++) {
            if (i > 0) {
                builder.append(',');
            }
            builder.append(params[i].getSimpleName());
        }
        return builder.append(')').toString();
    }
}
