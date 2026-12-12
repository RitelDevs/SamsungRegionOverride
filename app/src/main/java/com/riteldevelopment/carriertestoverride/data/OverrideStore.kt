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
    ) {
        val hasNetwork: Boolean get() = mccMnc?.matches(MCC_MNC) == true
        val hasCountry: Boolean get() = countryIso?.matches(ISO) == true
    }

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

    data class CardView(
        val flags: Flags,
        val snapshot: Snapshot,
        val needsVerification: Boolean,
        val revision: String? = null,
        val incompleteNetworkRecord: Boolean = false,
    )

    private fun suffix(subId: Int) = boundFingerprint(subId)?.let(::cardKey) ?: subId.toString()
    private fun cardKey(fingerprint: String) = "card_$fingerprint"
    fun boundFingerprint(subId: Int): String? = prefs.getString("$BINDING$subId", null)
    fun snapshot(subId: Int): Snapshot = suffix(subId).let { if (flags(it).any) snapshot(it) else EMPTY_SNAPSHOT }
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
    fun viewCard(subId: Int, fingerprint: String?): CardView = synchronized(journalLock) {
        val unbound = hasLegacyUnboundState(subId)
        if (unbound || fingerprint.isNullOrBlank()) {
            return CardView(Flags(false, false), EMPTY_SNAPSHOT, unbound || flags(subId).any)
        }
        val key = cardKey(fingerprint)
        val current = flags(key)
        val revision = prefs.getString("$REVISION$key", null)
        if (current.any) return CardView(current, snapshot(key), false, revision, canForgetNetwork(key))
        // A signed upgrade can first see the original SIM at a different subId.
        val legacy = legacyBindings().firstOrNull { (id, fp) -> fp == fingerprint && flags(id.toString()).any }
        if (legacy != null) return CardView(flags(legacy.first.toString()), snapshot(legacy.first.toString()), false)
        CardView(current, EMPTY_SNAPSHOT, false, revision)
    }

    private fun canForgetNetwork(key: String): Boolean =
        !prefs.contains("$REVISION$key") && prefs.getBoolean("sim_layer_pending_$key", false) &&
            !prefs.getBoolean("sim_layer_applied_$key", false) && !prefs.getBoolean("overridden_$key", false) &&
            !snapshot(key).hasNetwork

    fun forgetIncompleteNetwork(subId: Int) = editJournal("incomplete operator acknowledgement") {
        val key = suffix(subId)
        check(boundFingerprint(subId) != null && sessionToken(subId) != null && canForgetNetwork(key))
        remove("sim_layer_pending_$key")
        putString("$REVISION$key", UUID.randomUUID().toString())
        val previous = flags(key)
        if (!previous.appCountry && !previous.displayNamePending) removeSnapshots(key)
    }

    /** Only a live/pending pre-fingerprint journal requires explicit independent recovery. */
    fun hasLegacyUnboundState(subId: Int) =
        prefs.getString("$OLD_FINGERPRINT$subId", null).isNullOrBlank() && flags(subId.toString()).any

    fun forgetLegacyAfterRecovery(subId: Int) {
        if (!hasLegacyUnboundState(subId)) return
        editJournal("legacy recovery acknowledgement") { removeLegacy(subId) }
    }

    private fun legacyBindings(all: Map<String, *> = prefs.all): List<Pair<Int, String>> = all.mapNotNull { (key, value) ->
        if (!key.startsWith(OLD_FINGERPRINT) || value !is String || value.isBlank()) return@mapNotNull null
        key.removePrefix(OLD_FINGERPRINT).toIntOrNull()?.let { it to value }
    }

    private fun SharedPreferences.Editor.removeLegacy(subId: Int) {
        FIELDS.forEach { remove("${it}_$subId") }
        remove("$OLD_FINGERPRINT$subId")
        remove("sim_fingerprint_unavailable_$subId")
    }

    /** Only the verified writer binds an alias. Recovery payloads stay attached to the physical card. */
    fun bindCard(subId: Int, fingerprint: String): String = synchronized(journalLock) {
        require(fingerprint.isNotBlank())
        check(!hasLegacyUnboundState(subId)) { "Active legacy recovery cannot be attached to a verified SIM" }
        val all = prefs.all
        val tokenKey = "session_token_${cardKey(fingerprint)}"
        val token = all[tokenKey] as? String ?: UUID.randomUUID().toString()
        val moved = mutableSetOf<String>()
        editJournal("verified SIM binding", all) {
            for ((id, owner) in legacyBindings(all)) {
                if (id != subId && owner != fingerprint) continue
                if (flags(id.toString()).any) {
                    val dest = cardKey(owner)
                    check(moved.add(owner) && !flags(dest).any) { "Ambiguous recovery records for this card" }
                    for (field in FIELDS) {
                        putField("${field}_$dest", all["${field}_$id"])
                    }
                    if (flags(id.toString()).appCountry && snapshot(id.toString()).displayNameSource != DISPLAY_NAME_SOURCE_NONE) {
                        putBoolean("display_name_pending_$dest", true)
                    }
                }
                removeLegacy(id)
            }
            removeLegacy(subId)
            for ((alias, owner) in all) {
                if (alias.startsWith(BINDING) && owner == fingerprint && alias != "$BINDING$subId") remove(alias)
            }
            putString("$BINDING$subId", fingerprint)
            putString(tokenKey, token)
        }
        token
    }

    fun sessionToken(subId: Int): String? = prefs.getString("session_token_${suffix(subId)}", null)

    fun clearSessionToken(subId: Int, expected: String) {
        check(!flags(subId).any) { "Active recovery still owns this session" }
        if (sessionToken(subId) != expected) return
        val key = suffix(subId)
        editJournal("session release") {
            remove("session_token_$key")
            removeSnapshots(key)
        }
    }

    fun markApplyPending(subId: Int, layers: LayerSelection, originals: Snapshot?) {
        check((originals == null) == flags(subId).any) { "Only a new session may capture originals" }
        markPending(subId, layers.simIdentity, layers.appCountry, layers.appCountry && layers.carrierNameOverride, originals)
    }

    fun markRestorePending(subId: Int, simIdentity: Boolean, appCountry: Boolean) =
        markPending(subId, simIdentity, appCountry, false, null)

    private fun markPending(subId: Int, simIdentity: Boolean, appCountry: Boolean, rename: Boolean, originals: Snapshot?) {
        val key = suffix(subId)
        check(sessionToken(subId) != null)
        editJournal("pending mutation") {
            putString("$REVISION$key", UUID.randomUUID().toString())
            if (!flags(key).any) removeSnapshots(key)
            if (originals != null) {
                if (originals.hasNetwork) {
                    putString("original_numeric_$key", originals.mccMnc)
                    putString("original_name_$key", originals.operatorName)
                }
                if (originals.hasCountry) putString("original_country_$key", originals.countryIso?.lowercase(Locale.ROOT))
                if (!originals.displayName.isNullOrBlank()) {
                    putString("original_display_name_$key", originals.displayName)
                    putInt("original_display_source_$key", originals.displayNameSource)
                }
            }
            if (simIdentity) putBoolean("sim_layer_pending_$key", true)
            if (appCountry) putBoolean("country_layer_pending_$key", true)
            if (rename) putBoolean("display_name_pending_$key", true)
        }
    }

    fun finishApply(subId: Int, previous: Flags, sim: Layer, country: Layer) {
        val displayPending = if (country == Layer.SKIPPED) previous.displayNamePending else flags(subId).displayNamePending
        resolveLayers(subId, previous, sim, country, applying = true, displayPending = displayPending)
    }

    fun finishRestore(subId: Int, previous: Flags, sim: Layer, country: Layer, displayNameRestored: Boolean) {
        resolveLayers(subId, previous, sim, country, applying = false,
            displayPending = previous.displayNamePending && !displayNameRestored)
    }

    private fun resolveLayers(
        subId: Int, previous: Flags, sim: Layer, country: Layer, applying: Boolean, displayPending: Boolean,
    ) = editJournal("layer reconciliation") {
        val key = suffix(subId)
        fun resolve(layer: Layer, liveKey: String, pendingKey: String, wasPending: Boolean, wasLiveOrPending: Boolean): Boolean {
            return when (layer) {
                Layer.SUCCESS -> {
                    putBoolean(liveKey, applying).remove(pendingKey)
                    applying
                }
                Layer.UNCERTAIN -> { putBoolean(pendingKey, true); true }
                Layer.SKIPPED, Layer.NOT_REQUESTED -> {
                    if (wasPending) putBoolean(pendingKey, true) else remove(pendingKey)
                    wasLiveOrPending
                }
            }
        }
        val simRemaining = resolve(sim, "sim_layer_applied_$key", "sim_layer_pending_$key", previous.simPending, previous.simIdentity)
        if (sim == Layer.SUCCESS) remove("overridden_$key")
        val countryRemaining = resolve(country, "country_layer_applied_$key", "country_layer_pending_$key", previous.appCountryPending, previous.appCountry)
        putBoolean("display_name_pending_$key", displayPending)
        if (!simRemaining && !countryRemaining && !displayPending) removeSnapshots(key)
    }

    private fun SharedPreferences.Editor.removeSnapshots(key: String) {
        SNAPSHOTS.forEach { remove("${it}_$key") }
    }

    private fun SharedPreferences.Editor.putField(key: String, value: Any?) {
        when (value) {
            null -> remove(key)
            is String -> putString(key, value)
            is Int -> putInt(key, value)
            is Boolean -> putBoolean(key, value)
            else -> error("Unexpected recovery field type")
        }
    }

    private fun editJournal(label: String, existing: Map<String, *>? = null, change: SharedPreferences.Editor.() -> Unit) {
        synchronized(journalLock) {
            val before = existing ?: prefs.all
            val editor = prefs.edit().apply(change)
            if (editor.commit()) return
            // SharedPreferences publishes to memory before reporting a disk failure. Restore the
            // previous journal before a scan or lease release can mistake that state for a receipt.
            val after = prefs.all
            prefs.edit(commit = true) {
                for (key in before.keys + after.keys) {
                    if (before[key] != after[key] && JOURNAL_PREFIXES.any(key::startsWith)) putField(key, before[key])
                }
            }
            throw IllegalStateException("Could not persist $label")
        }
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
        private const val REVISION = "journal_revision_"
        private const val OLD_FINGERPRINT = "sim_fingerprint_"
        private val EMPTY_SNAPSHOT = Snapshot(null, null, null, null, DISPLAY_NAME_SOURCE_NONE)
        private val SNAPSHOTS = listOf("original_numeric", "original_name", "original_country", "original_display_name", "original_display_source")
        private val FIELDS = SNAPSHOTS + listOf("sim_layer_applied", "country_layer_applied", "overridden", "sim_layer_pending", "country_layer_pending", "display_name_pending")
        private val JOURNAL_PREFIXES = FIELDS.map { "${it}_" } + listOf(BINDING, OLD_FINGERPRINT, REVISION, "session_token_")
        private val journalLock = Any()
    }
}
