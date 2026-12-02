package com.riteldevelopment.carriertestoverride.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.riteldevelopment.carriertestoverride.OperationReport.Layer
import java.util.Locale
import java.util.UUID

/**
 * Per-subscription record of what this tool changed, plus the few preferences that outlive a session.
 *
 * Three kinds of entries are kept:
 *
 *  * **Snapshots** — the SIM's own MCC/MNC, operator name, country ISO and subscription display name
 *    as they looked *before* the first override. Restore writes these back, so they must only ever be
 *    captured from a SIM that has not been overridden yet.
 *  * **Layer flags** — whether this tool currently believes each layer is applied. They drive the
 *    default restore selection and the per-SIM badges in the UI.
 *  * **Choices** — the recently applied regions and the chosen target apps. Losing these costs the
 *    user a re-pick, never a wrong write, so they carry none of the care the snapshots do.
 *
 * Recovery follows the verified card fingerprint across subscription IDs. On first verified use,
 * an active older record with a known fingerprint is migrated in the same commit as its new binding.
 */
class OverrideStore internal constructor(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE))

    /** Snapshot of a subscription as it looked before this tool touched it. */
    data class Snapshot(
        val mccMnc: String?,
        val operatorName: String?,
        val countryIso: String?,
        val displayName: String?,
        /** The name source that went with [displayName], or [DISPLAY_NAME_SOURCE_NONE] if unknown. */
        val displayNameSource: Int,
    )

    /** Which layers this tool believes are currently applied to a subscription. */
    data class Flags(
        val simIdentity: Boolean,
        val appCountry: Boolean,
        val simPending: Boolean = false,
        val appCountryPending: Boolean = false,
        val displayNamePending: Boolean = false,
    ) {
        val any: Boolean get() = simIdentity || appCountry || simPending || appCountryPending || displayNamePending
        val uncertain: Boolean get() = simPending || appCountryPending || (displayNamePending && !appCountry)
    }

    data class CardView(val flags: Flags, val snapshot: Snapshot, val verified: Boolean, val needsVerification: Boolean)

    private fun suffix(subId: Int) = boundFingerprint(subId)?.let(::cardKey) ?: subId.toString()
    private fun cardKey(fingerprint: String) = "card_$fingerprint"
    fun boundFingerprint(subId: Int): String? = prefs.getString("$BINDING$subId", null)
    fun snapshot(subId: Int): Snapshot = snapshot(suffix(subId))
    fun flags(subId: Int): Flags = flags(suffix(subId))

    private fun snapshot(key: String) = Snapshot(
        prefs.getString("original_numeric_$key", null),
        prefs.getString("original_name_$key", null),
        prefs.getString("original_country_$key", null),
        prefs.getString("original_display_name_$key", null),
        prefs.getInt("original_display_source_$key", DISPLAY_NAME_SOURCE_NONE),
    )

    private fun flags(key: String): Flags {
        val simPending = prefs.getBoolean("sim_layer_pending_$key", false)
        val countryPending = prefs.getBoolean("country_layer_pending_$key", false)
        return Flags(
            simIdentity = simPending || prefs.getBoolean("sim_layer_applied_$key", false) ||
                prefs.getBoolean("overridden_$key", false),
            appCountry = countryPending || prefs.getBoolean("country_layer_applied_$key", false),
            simPending = simPending,
            appCountryPending = countryPending,
            displayNamePending = prefs.getBoolean("display_name_pending_$key", false),
        )
    }

    /** Read-only UI lookup. Never attach an unverified record to the card currently in a slot. */
    fun viewCard(subId: Int, fingerprint: String?): CardView {
        if (hasLegacyUnboundState(subId) || fingerprint.isNullOrBlank()) {
            return CardView(Flags(false, false), EMPTY_SNAPSHOT, false,
                hasLegacyUnboundState(subId) || flags(subId).any || sessionToken(subId) != null)
        }
        val key = cardKey(fingerprint)
        if (flags(key).any || prefs.contains("session_token_$key")) {
            return CardView(flags(key), snapshot(key), true, false)
        }
        // A signed upgrade can first see the original SIM at a different subId.
        val legacy = legacyBindings().firstOrNull { (id, fp) -> fp == fingerprint && flags(id.toString()).any }
        if (legacy != null) return CardView(flags(legacy.first.toString()), snapshot(legacy.first.toString()), true, false)
        return CardView(Flags(false, false), EMPTY_SNAPSHOT, true, false)
    }

    /** Only a live/pending pre-fingerprint journal requires explicit independent recovery. */
    fun hasLegacyUnboundState(subId: Int) =
        prefs.getString("$OLD_FINGERPRINT$subId", null).isNullOrBlank() && flags(subId.toString()).any

    fun forgetLegacyAfterRecovery(subId: Int) {
        if (!hasLegacyUnboundState(subId)) return
        prefs.edit().apply { removeLegacy(subId) }.commitOrThrow("legacy recovery acknowledgement")
    }

    private fun legacyBindings(): List<Pair<Int, String>> = prefs.all.mapNotNull { (key, value) ->
        if (!key.startsWith(OLD_FINGERPRINT) || value !is String || value.isBlank()) return@mapNotNull null
        key.removePrefix(OLD_FINGERPRINT).toIntOrNull()?.let { it to value }
    }

    private fun SharedPreferences.Editor.removeLegacy(subId: Int) {
        FIELDS.forEach { remove("${it}_$subId") }
        remove("$OLD_FINGERPRINT$subId")
        remove("sim_fingerprint_unavailable_$subId")
    }

    /** Only the verified writer binds an alias. Recovery payloads stay attached to the physical card. */
    fun bindCard(subId: Int, fingerprint: String) {
        require(fingerprint.isNotBlank())
        check(!hasLegacyUnboundState(subId)) { "Active legacy recovery cannot be attached to a verified SIM" }
        val all = prefs.all
        val moved = mutableSetOf<String>()
        val edit = prefs.edit()
        for ((id, owner) in legacyBindings()) {
            if (id != subId && owner != fingerprint) continue
            if (flags(id.toString()).any) {
                val dest = cardKey(owner)
                check(moved.add(owner) && !flags(dest).any) { "Ambiguous recovery records for this card" }
                for (field in FIELDS) {
                    val to = "${field}_$dest"
                    when (val value = all["${field}_$id"]) {
                        is String -> edit.putString(to, value)
                        is Int -> edit.putInt(to, value)
                        is Boolean -> edit.putBoolean(to, value)
                    }
                }
                // Old Country sessions did not record whether they wrote the display name.
                if (flags(id.toString()).appCountry && snapshot(id.toString()).displayNameSource != DISPLAY_NAME_SOURCE_NONE) {
                    edit.putBoolean("display_name_pending_$dest", true)
                }
            }
            edit.removeLegacy(id)
        }
        edit.removeLegacy(subId)
        for ((alias, owner) in all) {
            if (alias.startsWith(BINDING) && owner == fingerprint && alias != "$BINDING$subId") edit.remove(alias)
        }
        edit.putString("$BINDING$subId", fingerprint).commitOrThrow("verified SIM binding")
    }

    fun hasSimSnapshot(subId: Int) = prefs.contains("original_numeric_${suffix(subId)}")
    fun hasCountrySnapshot(subId: Int) = prefs.contains("original_country_${suffix(subId)}")
    fun hasDisplayNameSnapshot(subId: Int) = prefs.contains("original_display_name_${suffix(subId)}")

    fun captureSimSnapshot(subId: Int, mccMnc: String, operatorName: String) {
        if (hasSimSnapshot(subId) || !mccMnc.matches(MCC_MNC)) return
        val key = suffix(subId)
        prefs.edit().putString("original_numeric_$key", mccMnc).putString("original_name_$key", operatorName)
            .commitOrThrow("SIM identity snapshot")
    }

    fun captureCountrySnapshot(subId: Int, countryIso: String) {
        if (hasCountrySnapshot(subId) || !countryIso.matches(ISO)) return
        prefs.edit().putString("original_country_${suffix(subId)}", countryIso.lowercase(Locale.ROOT))
            .commitOrThrow("country snapshot")
    }

    fun captureDisplayNameSnapshot(subId: Int, displayName: String?, source: Int) {
        if (hasDisplayNameSnapshot(subId) || displayName.isNullOrBlank()) return
        val key = suffix(subId)
        prefs.edit().putString("original_display_name_$key", displayName)
            .putInt("original_display_source_$key", source).commitOrThrow("display-name snapshot")
    }

    fun sessionToken(subId: Int): String? = prefs.getString("session_token_${suffix(subId)}", null)

    fun ensureSessionToken(subId: Int): String {
        check(boundFingerprint(subId) != null) { "Cannot start a session without verified SIM identity" }
        sessionToken(subId)?.let { return it }
        val token = UUID.randomUUID().toString()
        prefs.edit().putString("session_token_${suffix(subId)}", token).commitOrThrow("session token")
        return token
    }

    fun clearSessionToken(subId: Int, expected: String) {
        check(!flags(subId).any) { "Active recovery still owns this session" }
        if (sessionToken(subId) != expected) return
        val key = suffix(subId)
        prefs.edit().apply { remove("session_token_$key"); removeSnapshots(key) }.commitOrThrow("session release")
    }

    /** Call before capturing originals for an idle card to discard an interrupted preflight. */
    fun beginCapture(subId: Int) {
        check(!flags(subId).any)
        prefs.edit().apply { removeSnapshots(suffix(subId)) }.commitOrThrow("new session originals")
    }

    fun markApplyPending(subId: Int, simIdentity: Boolean, appCountry: Boolean, displayNameMayChange: Boolean = false) {
        val key = suffix(subId)
        prefs.edit().apply {
            if (simIdentity) putBoolean("sim_layer_pending_$key", true)
            if (appCountry) putBoolean("country_layer_pending_$key", true)
            if (displayNameMayChange) putBoolean("display_name_pending_$key", true)
        }.commitOrThrow("pending mutation")
    }

    fun markRestorePending(subId: Int, simIdentity: Boolean, appCountry: Boolean) =
        markApplyPending(subId, simIdentity, appCountry)

    fun finishApply(
        subId: Int, simAttempted: Boolean, simSucceeded: Boolean, countryAttempted: Boolean,
        countrySucceeded: Boolean, simSkipped: Boolean = false, countrySkipped: Boolean = false,
        previous: Flags,
    ) {
        val sim = layerResult(simAttempted, simSucceeded, simSkipped)
        val country = layerResult(countryAttempted, countrySucceeded, countrySkipped)
        val displayPending = if (country == Layer.SKIPPED) previous.displayNamePending else flags(subId).displayNamePending
        resolveLayers(subId, previous, sim, country, applying = true, displayPending = displayPending)
    }

    fun finishRestore(subId: Int, previous: Flags, sim: Layer, country: Layer, displayNameRestored: Boolean) {
        resolveLayers(subId, previous, sim, country, applying = false,
            displayPending = previous.displayNamePending && !displayNameRestored)
    }

    private fun layerResult(attempted: Boolean, succeeded: Boolean, skipped: Boolean) = when {
        !attempted -> Layer.NOT_REQUESTED
        skipped -> Layer.SKIPPED
        succeeded -> Layer.SUCCESS
        else -> Layer.UNCERTAIN
    }

    private fun resolveLayers(subId: Int, previous: Flags, sim: Layer, country: Layer, applying: Boolean, displayPending: Boolean) {
        val key = suffix(subId)
        val edit = prefs.edit()
        fun resolve(layer: Layer, liveKey: String, pendingKey: String, wasPending: Boolean, wasLiveOrPending: Boolean): Boolean {
            return when (layer) {
                Layer.SUCCESS -> {
                    edit.putBoolean(liveKey, applying).remove(pendingKey)
                    applying
                }
                Layer.UNCERTAIN -> { edit.putBoolean(pendingKey, true); true }
                Layer.SKIPPED, Layer.NOT_REQUESTED -> {
                    if (wasPending) edit.putBoolean(pendingKey, true) else edit.remove(pendingKey)
                    wasLiveOrPending
                }
            }
        }
        val simRemaining = resolve(sim, "sim_layer_applied_$key", "sim_layer_pending_$key", previous.simPending, previous.simIdentity)
        if (sim == Layer.SUCCESS) edit.remove("overridden_$key")
        val countryRemaining = resolve(country, "country_layer_applied_$key", "country_layer_pending_$key", previous.appCountryPending, previous.appCountry)
        edit.putBoolean("display_name_pending_$key", displayPending)
        if (!simRemaining && !countryRemaining && !displayPending) edit.removeSnapshots(key)
        edit.commitOrThrow("layer reconciliation")
    }

    fun setFlags(subId: Int, simIdentity: Boolean? = null, appCountry: Boolean? = null, displayNamePending: Boolean? = null) {
        val key = suffix(subId)
        val previous = flags(subId)
        prefs.edit().apply {
            if (simIdentity != null) putBoolean("sim_layer_applied_$key", simIdentity).remove("sim_layer_pending_$key").remove("overridden_$key")
            if (appCountry != null) putBoolean("country_layer_applied_$key", appCountry).remove("country_layer_pending_$key")
            if (displayNamePending != null) putBoolean("display_name_pending_$key", displayNamePending)
            if (!(simIdentity ?: previous.simIdentity) && !(appCountry ?: previous.appCountry) && !(displayNamePending ?: previous.displayNamePending)) removeSnapshots(key)
        }.commitOrThrow("layer flags")
    }

    private fun SharedPreferences.Editor.removeSnapshots(key: String) {
        SNAPSHOTS.forEach { remove("${it}_$key") }
    }

    private fun SharedPreferences.Editor.commitOrThrow(label: String) {
        if (!commit()) throw IllegalStateException("Could not persist $label")
    }

    // ---------------------------------------------------------------- choices

    /**
     * Regions applied before, newest first.
     *
     * Ordered, so a delimited string rather than a `StringSet`: the whole value of the list is that
     * what you reached for last sits where your thumb already is.
     */
    fun recentPresetIds(): List<String> = prefs.getString(RECENT_PRESETS, null)
        .orEmpty()
        .split(LIST_SEPARATOR)
        .filter { it.isNotBlank() }

    /** Moves [id] to the front, deduplicating, and drops anything past [MAX_RECENT_PRESETS]. */
    fun rememberPreset(id: String) {
        if (id.isBlank()) return
        val updated = (listOf(id) + recentPresetIds().filter { it != id }).take(MAX_RECENT_PRESETS)
        prefs.edit { putString(RECENT_PRESETS, updated.joinToString(LIST_SEPARATOR)) }
    }

    /**
     * The apps the user chose to refresh, or null when they have never chosen and the built-in
     * defaults apply.
     *
     * Null and empty are genuinely different: a user who deselects every target is asking for nothing
     * to be stopped, and answering that by silently stopping the defaults would be the tool ignoring
     * them. Presence of the key is what separates the two, so an empty list is stored as an empty
     * string rather than by removing the entry.
     */
    fun targetPackages(): List<String>? {
        if (!prefs.contains(TARGET_PACKAGES)) return null
        return prefs.getString(TARGET_PACKAGES, "")
            .orEmpty()
            .split(LIST_SEPARATOR)
            .filter { it.isNotBlank() }
    }

    fun setTargetPackages(packages: List<String>) {
        prefs.edit {
            putString(TARGET_PACKAGES, packages.filter { it.isNotBlank() }.joinToString(LIST_SEPARATOR))
        }
    }

    /** Forgets the user's choice so the built-in defaults apply again. */
    fun clearTargetPackages() {
        prefs.edit { remove(TARGET_PACKAGES) }
    }

    /**
     * Whether the notification permission has ever been asked for.
     *
     * Persisted rather than kept in memory so a refusal survives the process. The ongoing notice is
     * useful but optional, and re-asking on every cold start would be the app pestering the user for
     * something it can do without — the system stops showing the dialog after two refusals in any case,
     * so the extra prompts would achieve nothing but noise.
     */
    fun notificationPromptShown(): Boolean = prefs.getBoolean(NOTIFICATION_PROMPT_SHOWN, false)

    fun markNotificationPromptShown() {
        prefs.edit { putBoolean(NOTIFICATION_PROMPT_SHOWN, true) }
    }

    companion object {
        /**
         * No display name source was captured. Mirrors the sentinel the AIDL surface documents and
         * `TelephonyBridge.DISPLAY_NAME_SOURCE_NONE` enforces; that class is package-private to the
         * Java side, so the value is restated rather than imported.
         */
        const val DISPLAY_NAME_SOURCE_NONE = -1

        private const val PREFS = "carrier_override_state"

        /** Safe in both lists: package names and preset ids are `[A-Za-z0-9_.@]` and never contain it. */
        private const val LIST_SEPARATOR = ","
        private const val RECENT_PRESETS = "recent_presets"
        private const val TARGET_PACKAGES = "target_packages"
        private const val NOTIFICATION_PROMPT_SHOWN = "notification_prompt_shown"
        private const val MAX_RECENT_PRESETS = 6

        private val MCC_MNC = Regex("[0-9]{5,6}")
        private val ISO = Regex("[A-Za-z]{2}")

        private const val BINDING = "bound_card_"
        private const val OLD_FINGERPRINT = "sim_fingerprint_"
        private val EMPTY_SNAPSHOT = Snapshot(null, null, null, null, DISPLAY_NAME_SOURCE_NONE)
        private val SNAPSHOTS = listOf("original_numeric", "original_name", "original_country", "original_display_name", "original_display_source")
        private val FIELDS = SNAPSHOTS + listOf("sim_layer_applied", "country_layer_applied", "overridden", "sim_layer_pending", "country_layer_pending", "display_name_pending")
    }
}
