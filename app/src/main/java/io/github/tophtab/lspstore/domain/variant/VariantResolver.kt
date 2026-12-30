package io.github.tophtab.lspstore.domain.variant

import io.github.tophtab.lspstore.domain.model.Release

/**
 * One name-layer resolver for every install path (detail page, installed page,
 * batch update, background worker). Pure Kotlin so the scoring and the
 * "always return a defensible default" guarantees are unit tested.
 *
 * A release with several APKs is split by nine different axes in practice; the
 * resolver handles them in this order:
 *  1. identity — prefer the installed package and ordinary module names;
 *  2. device fit — debug split, ABI, libxposed API generation, vendor OS /
 *     Android version, minSdk (name layer), then the same from probes;
 *  3. author preference — edition/flavour builds that no device signal can
 *     decide: the plain build, then the most installed one, then the name.
 *
 * All evidence ranks automatic choices; it never makes an APK unusable.
 * A release resolves to [VariantDecision.Pick] whenever it contains an APK.
 *
 * Inputs, in increasing order of cost:
 *  - file-name traits ([VariantTraits]) — always available;
 *  - probe results ([ApkMeta]) — supplement unresolved multi-APK choices;
 *  - device profile ([DeviceProfile]) — vendor OS and LSPosed API from P1.
 *
 * A remembered [VariantSignature] takes priority over ranking. Probe results
 * can clarify defaults but cannot prevent a user's selection.
 */
class VariantResolver(
    private val device: DeviceProfile,
) {
    private val deviceAndroid: Int? = androidVersionFromSdk(device.sdkInt)

    /**
     * Scores every APK for automatic selection. Every APK remains selectable.
     */
    fun candidates(
        release: Release,
        probes: Map<String, ApkMeta> = emptyMap(),
        allowProbes: Boolean = true,
        expectedPackage: String? = null,
        installed: InstalledVariantHint? = null,
    ): List<ScoredAsset> {
        val assets = release.apkAssets
        val multiVariant = assets.size > 1
        return assets.map { asset ->
            val traits = parseTraits(asset.name)
            val meta = if (allowProbes) probes[asset.name] else null
            val bundledName =
                multiVariant && isBundledName(asset.name) &&
                    !identifiesAsModule(meta, expectedPackage)
            val foreignPackage =
                meta?.packageName != null && expectedPackage != null &&
                    meta.packageName != expectedPackage && !meta.hasXposedDeclaration && !meta.hasLegacyInit
            val debug = meta?.debuggable ?: traits.debugName
            ScoredAsset(
                asset = asset,
                traits = traits,
                score = score(traits, meta),
                recommended = false,
                warning =
                    when {
                        foreignPackage -> Reason(Reason.Kind.PACKAGE_MISMATCH)
                        bundledName -> Reason(Reason.Kind.BUNDLED_APP)
                        else -> warning(traits, meta)
                    },
                debug = debug,
                meta = meta,
                installedFit = installedFit(traits, meta, installed),
            )
        }
    }

    /**
     * The same ordering [resolve] uses: best fit ahead of alternatives.
     * UI lists and probe targets share it so a row never disagrees with the
     * default above it. Every candidate remains selectable.
     */
    fun ranked(candidates: List<ScoredAsset>): List<ScoredAsset> = candidates.sortedWith(comparator)

    /**
     * @param signature remembered choices take priority over automatic ranking.
     *   No match falls back to ranking (the author may have renamed the variant).
     * @param probes optional P2 probe results, keyed by asset name.
     * @param expectedPackage repository package name, used to spot companion
     *   apps shipped in the same release.
     */
    fun resolve(
        release: Release,
        signature: VariantSignature? = null,
        probes: Map<String, ApkMeta> = emptyMap(),
        allowProbes: Boolean = signature == null,
        expectedPackage: String? = null,
        installed: InstalledVariantHint? = null,
    ): VariantDecision =
        resolveCandidates(
            candidates(release, probes, allowProbes, expectedPackage, installed),
            signature,
        )

    /** A resolution and its picker rows share the same scored evidence. */
    internal fun resolveCandidates(
        scored: List<ScoredAsset>,
        signature: VariantSignature? = null,
    ): VariantDecision {
        if (scored.isEmpty()) {
            return VariantDecision.NotApplicable(Reason(Reason.Kind.NO_APK))
        }

        val effectiveSignature = signature?.takeUnless { it.isEmpty }
        if (effectiveSignature != null && effectiveSignature.assetFamily != null) {
            val matched = scored.filter { effectiveSignature.matches(it.asset.name, it.traits) }
            if (matched.size == 1) {
                return pick(matched[0], remembered = true)
            }
            if (matched.size > 1) {
                return pick(
                    matched.sortedWith(comparator).first(),
                    confidence = VariantDecision.Confidence.DEFAULT,
                    remembered = true,
                )
            }
        }

        // A probe that names the installed package identifies the update
        // unambiguously, whatever the file names say.
        val installedCopy = scored.filter { it.installedFit >= INSTALLED_PACKAGE_MATCH }
        if (installedCopy.size == 1) return pick(installedCopy.single())

        val defaults = scored.filterNot(::isOtherApp).ifEmpty { scored }
        val nonDebug = defaults.filterNot { it.debug }
        if (effectiveSignature != null && effectiveSignature.assetFamily == null) {
            val pool = nonDebug.ifEmpty { defaults }
            val matched = pool.filter { effectiveSignature.matches(it.asset.name, it.traits) }
            if (matched.size == 1) {
                return pick(matched[0], remembered = true)
            }
            if (matched.size > 1) {
                return pick(
                    matched.sortedWith(comparator).first(),
                    confidence = VariantDecision.Confidence.DEFAULT,
                    remembered = true,
                )
            }
        }
        if (nonDebug.size == 1) return pick(nonDebug.single())
        if (defaults.size == 1) return pick(defaults.single())

        val ranked = defaults.sortedWith(comparator)
        val top = ranked[0]
        val confidence =
            if (isDecisive(top, ranked[1])) {
                VariantDecision.Confidence.HIGH
            } else {
                VariantDecision.Confidence.DEFAULT
            }
        return pick(top, confidence = confidence)
    }

    /** Human-readable match labels, e.g. `["arm64-v8a", "libxposed API 102"]`. */
    fun matchLabels(
        traits: VariantTraits,
        meta: ApkMeta? = null,
    ): List<String> =
        buildList {
            val fit = deviceFit(traits, meta)
            if (fit.matchedAbi != null) {
                add(fit.matchedAbi)
            } else if (fit.universalOnly) {
                add("universal")
            }
            fit.matchedVendor?.let { add(it.label()) }
            fit.matchedAndroid?.let { add("Android $it") }
            when {
                fit.matchedApi != null -> add("libxposed API ${fit.matchedApi}")
                fit.modernApi -> add("libxposed")
            }
            fit.compatibleMinSdk?.let { add("minSdk $it") }
        }

    private data class DeviceFit(
        val matchedAbi: String?,
        val universalOnly: Boolean,
        val compatibleMinSdk: Int?,
        val matchedAndroid: Int?,
        val matchedVendor: VendorOs?,
        val matchedApi: Int?,
        val modernApi: Boolean,
    ) {
        fun baseSignals(hasDeviceLsposedApi: Boolean): Set<String> =
            buildSet {
                if (matchedAbi != null) {
                    add("abi:$matchedAbi")
                } else if (universalOnly) {
                    add("universal")
                }
                matchedAndroid?.let { add("android:$it") }
                matchedVendor?.let { add("os:${it.token}") }
                if (hasDeviceLsposedApi && (matchedApi != null || modernApi)) add("api:libxposed")
            }
    }

    private fun deviceFit(
        traits: VariantTraits,
        meta: ApkMeta?,
    ): DeviceFit {
        val abis = effectiveAbis(traits, meta)
        val matchedAbi = abis.firstOrNull { it in device.abis }
        val minSdk = meta?.minSdk ?: traits.minSdkToken
        val requiredApi = apiRequirement(meta, traits)
        val matchedVendor = matchedVendorOs(traits)?.let { VendorOs(it.first, it.second) }
        return DeviceFit(
            matchedAbi = matchedAbi,
            universalOnly = matchedAbi == null && isUniversalOnly(traits, meta, abis),
            compatibleMinSdk = minSdk?.takeIf { it <= device.sdkInt },
            matchedAndroid = traits.android?.takeIf { it == deviceAndroid },
            matchedVendor = matchedVendor,
            matchedApi = requiredApi?.takeIf(::apiSupported),
            modernApi = requiredApi == null && traits.modernWord,
        )
    }

    private fun pick(
        candidate: ScoredAsset,
        confidence: VariantDecision.Confidence = VariantDecision.Confidence.HIGH,
        remembered: Boolean = false,
    ): VariantDecision.Pick =
        VariantDecision.Pick(
            asset = candidate.asset,
            reasons = (if (remembered) listOf(Reason(Reason.Kind.REMEMBERED)) else emptyList()) + matchReasons(candidate),
            confidence = confidence,
        )

    private fun matchReasons(candidate: ScoredAsset): List<Reason> {
        val labels = matchLabels(candidate.traits, candidate.meta)
        return if (labels.isEmpty()) {
            emptyList()
        } else {
            listOf(Reason(Reason.Kind.MATCHES_DEVICE, listOf(labels.joinToString(", "))))
        }
    }

    /** The archive says it is the module, so a companion-app looking name is moot. */
    private fun identifiesAsModule(
        meta: ApkMeta?,
        expectedPackage: String?,
    ): Boolean {
        if (meta == null) return false
        return meta.hasXposedDeclaration || meta.hasLegacyInit ||
            (expectedPackage != null && meta.packageName == expectedPackage)
    }

    private fun effectiveAbis(
        traits: VariantTraits,
        meta: ApkMeta?,
    ): Set<String> = meta?.abis?.takeIf { it.isNotEmpty() } ?: traits.abis

    private fun isUniversalOnly(
        traits: VariantTraits,
        meta: ApkMeta?,
        abis: Set<String>,
    ): Boolean = abis.isEmpty() && (meta?.universal == true || traits.universal)

    private fun matchedVendorOs(traits: VariantTraits): Pair<VendorOs.Family, Int?>? {
        val vendor = device.vendorOs ?: return null
        return traits.vendor?.takeIf {
            it.first == vendor.family && (vendor.major == null || it.second == null || it.second == vendor.major)
        }
    }

    private fun hasVendorOsConflict(traits: VariantTraits): Boolean {
        val vendor = device.vendorOs ?: return false
        val candidate = traits.vendor ?: return false
        return candidate.first != vendor.family ||
            (vendor.major != null && candidate.second != null && candidate.second != vendor.major)
    }

    private fun score(
        traits: VariantTraits,
        meta: ApkMeta?,
    ): Int {
        val fit = deviceFit(traits, meta)
        var score = 0
        when {
            fit.matchedAbi != null -> score += 25
            fit.universalOnly -> score += 10
        }
        fit.compatibleMinSdk?.let { score += 20 + it / 10 }
        if (fit.matchedAndroid != null) score += 30
        fit.matchedVendor?.let { matched ->
            score += if (matched.major != null && matched.major == device.vendorOs?.major) 40 else 20
        }
        if (fit.matchedApi != null || fit.modernApi) score += 20
        if (meta?.debuggable ?: traits.debugName) score -= 20
        return score.coerceAtLeast(0)
    }

    private fun isDecisive(
        top: ScoredAsset,
        second: ScoredAsset,
    ): Boolean {
        if (fitTier(top) > fitTier(second) && !hasVendorOsConflict(top.traits)) return true
        val hasApi = device.lsposedApi != null
        val topFit = deviceFit(top.traits, top.meta)
        val secondFit = deviceFit(second.traits, second.meta)
        val topBase = topFit.baseSignals(hasApi)
        val secondBase = secondFit.baseSignals(hasApi)
        val topMin = topFit.compatibleMinSdk
        val secondMin = secondFit.compatibleMinSdk
        val minCovers = secondMin == null || topMin == secondMin
        val minStrictlyAdds = topMin != null && secondMin == null
        if (minCovers && topBase.containsAll(secondBase) && (topBase.size > secondBase.size || minStrictlyAdds)) {
            return true
        }
        return topBase == secondBase && topMin != null && secondMin != null && topMin > secondMin
    }

    /** 2 = native ABI match, 1 = universal only, 0 = no ABI signal in the name. */
    private fun fitTier(candidate: ScoredAsset): Int {
        val abis = effectiveAbis(candidate.traits, candidate.meta)
        val index = device.abis.indexOfFirst { it in abis }
        return when {
            index >= 0 -> 100 - index
            isUniversalOnly(candidate.traits, candidate.meta, abis) -> 1
            else -> 0
        }
    }

    /**
     * Device ABI fit comes first: the download prior is a tie-break, never a
     * reason to hand an arm64 build to an x86_64-first device (or vice versa).
     * Then the score, the largest compatible minSdk variant, the author's plain
     * build, and finally "what most users of this module actually installed".
     *
     * The last two only ever order candidates that the device cannot tell apart
     * (edition/flavour splits such as `full`/`lite`, `panel`/`tile`, or names
     * that differ only in the author's build scheme), so the result is the
     * community's default rather than an alphabetical accident. The file name is
     * the last resort, which keeps the order deterministic for brand-new releases
     * whose assets all have zero downloads.
     */
    private val comparator: Comparator<ScoredAsset> =
        compareBy<ScoredAsset> { isOtherApp(it) }
            .thenByDescending { it.installedFit }
            .thenByDescending { fitTier(it) }
            .thenByDescending { it.score }
            .thenByDescending { minSdkTier(it) }
            .thenByDescending { osTier(it) }
            .thenByDescending { apiTier(it) }
            .thenByDescending { plainBuildTier(it) }
            .thenByDescending { it.asset.downloadCount }
            .thenBy { it.asset.name }

    /**
     * 1 for the author's undecorated build (`app-release.apk`, `KnoxPatch.apk`),
     * 0 once the name carries an edition or flavour token (`-lite`, `-full`,
     * `-log`, `-noui`, ...). A `KnoxPatch-sep-lite.apk` next to `KnoxPatch.apk`
     * must never win just because `s` sorts behind `K`.
     */
    private fun plainBuildTier(candidate: ScoredAsset): Int = if (candidate.traits.edition.isEmpty() && candidate.traits.flavors.isEmpty()) 1 else 0

    /**
     * Observable overlap with the installed copy. Weights only order candidates
     * that the device cannot tell apart, except for the package identity, which
     * is proof that the archive is the app the user already runs.
     */
    private fun installedFit(
        traits: VariantTraits,
        meta: ApkMeta?,
        installed: InstalledVariantHint?,
    ): Int {
        if (installed == null) return 0
        var fit = 0
        if (meta?.packageName != null && meta.packageName == installed.packageName) {
            fit += INSTALLED_PACKAGE_MATCH
        }
        val abis = effectiveAbis(traits, meta)
        if (installed.abi != null && installed.abi in abis) fit += 4
        if (meta != null && matchesInstalledGeneration(meta, traits, installed)) {
            // Only a probed archive knows its declaration, so an unprobed name
            // never wins or loses points for it.
            fit += 4
        }
        if (installed.minSdk != null && installed.minSdk == meta?.minSdk) fit += 2
        if (installed.targetSdk != null && installed.targetSdk == meta?.targetSdk) fit += 1
        val debug = meta?.debuggable ?: traits.debugName
        if (debug == installed.debuggable) fit += 2
        return fit
    }

    private fun matchesInstalledGeneration(
        meta: ApkMeta,
        traits: VariantTraits,
        installed: InstalledVariantHint,
    ): Boolean {
        val modern = apiRequirement(meta, traits) != null || traits.modernWord
        return modern == installed.libXposed
    }

    /**
     * The newest OS / Android version a candidate advertises. With a vendor
     * profile this is a real device match and already scored; without one it is
     * the better guess than the alphabetically first name (`OS2_...` used to win
     * over `OS3_...` purely because `2` sorts before `3`).
     */
    private fun osTier(candidate: ScoredAsset): Int = candidate.traits.vendor?.second ?: candidate.traits.android ?: 0

    /** The newest libxposed API number, mirroring the "modern wins" decision. */
    private fun apiTier(candidate: ScoredAsset): Int = apiRequirement(candidate.meta, candidate.traits) ?: 0

    private fun minSdkTier(candidate: ScoredAsset): Int = candidate.meta?.minSdk ?: candidate.traits.minSdkToken ?: -1

    /**
     * The libxposed API this candidate is expected to be loaded with. The
     * loaders pick their strategy from `targetApiVersion` plus the legacy
     * entry; `minApiVersion` is only the author's floor (see
     * [libXposedApiRequirement]).
     */
    private fun apiRequirement(
        meta: ApkMeta?,
        traits: VariantTraits,
    ): Int? =
        libXposedApiRequirement(
            targetApiVersion = meta?.targetApiVersion,
            hasLegacyInit = meta?.hasLegacyInit == true,
            minApiVersion = meta?.minApiVersion ?: traits.libxposedApi,
        )

    /**
     * The single advisory line a picker row can show. A build that probably does
     * not fit this device (a minsdk above the device, ABI) is the most useful
     * hint, then the libxposed API number (#47).
     */
    private fun warning(
        traits: VariantTraits,
        meta: ApkMeta?,
    ): Reason? = minSdkWarning(traits, meta) ?: abiWarning(meta) ?: apiWarning(meta, traits)

    /**
     * A minSdk above the device - read from the manifest or guessed from a
     * `minsdkNN` token - is advisory like the ABI and the API number: the system
     * installer is the only thing that can refuse the package, and the user
     * decides whether to try. Nothing here may hide or grey out a candidate
     * (#65, #69).
     */
    private fun minSdkWarning(
        traits: VariantTraits,
        meta: ApkMeta?,
    ): Reason? {
        val required = meta?.minSdk ?: traits.minSdkToken ?: return null
        return if (required > device.sdkInt) {
            Reason(
                Reason.Kind.MIN_SDK_TOO_HIGH,
                listOf(required.toString(), device.sdkInt.toString()),
            )
        } else {
            null
        }
    }

    /**
     * A foreign `lib/<abi>/` directory is advisory too: installing never fails on
     * one, a module may not load its native part at all, and an ARM translation
     * layer can still run it.
     */
    private fun abiWarning(meta: ApkMeta?): Reason? {
        if (meta == null || meta.abis.isEmpty() || meta.universal) return null
        if (meta.abis.any { it in device.abis }) return null
        return Reason(Reason.Kind.ABI_INCOMPATIBLE, listOf(meta.abis.joinToString(", ")))
    }

    /**
     * A newer API than the framework reports is advisory: LSPosed/Vector load
     * the module anyway, so it only ranks lower and warns (#47).
     */
    private fun apiWarning(
        meta: ApkMeta?,
        traits: VariantTraits,
    ): Reason? {
        val supported = device.lsposedApi ?: return null
        val required = apiRequirement(meta, traits) ?: return null
        return if (required > supported) {
            Reason(Reason.Kind.API_TOO_NEW, listOf(required.toString()))
        } else {
            null
        }
    }

    private fun apiSupported(required: Int?): Boolean {
        if (required == null) return true
        val supported = device.lsposedApi ?: return true
        return required <= supported
    }

    private fun isBundledName(assetName: String): Boolean {
        val name = assetName.lowercase()
        return BUNDLED_SUBSTRINGS.any { name.contains(it) } ||
            BUNDLED_SPECIAL.any { name.contains(it) }
    }

    private fun isOtherApp(candidate: ScoredAsset): Boolean =
        candidate.warning?.kind == Reason.Kind.BUNDLED_APP ||
            candidate.warning?.kind == Reason.Kind.PACKAGE_MISMATCH

    private companion object {
        /** [installedFit] weight of a probe that names the installed package. */
        const val INSTALLED_PACKAGE_MATCH = 16

        val BUNDLED_SUBSTRINGS =
            listOf(
                "wearos",
                "wear_app",
                "wearapp",
                "bridge",
                "provider",
                "client",
                "trigger",
                "demo",
            )

        // `pro` alone is a legitimate edition variant; only the known standalone
        // companion app gets folded.
        val BUNDLED_SPECIAL = listOf("luapro", "xlua.pro")
    }
}

/**
 * The libxposed API an APK actually needs, mirroring the loaders' strategy
 * (`FileSystem.loadModule` in LSPosed and Vector).
 */
fun libXposedApiRequirement(
    targetApiVersion: Int?,
    hasLegacyInit: Boolean,
    minApiVersion: Int?,
): Int? =
    when {
        targetApiVersion != null && targetApiVersion >= 101 -> targetApiVersion
        hasLegacyInit -> null
        targetApiVersion != null -> targetApiVersion
        else -> minApiVersion
    }
