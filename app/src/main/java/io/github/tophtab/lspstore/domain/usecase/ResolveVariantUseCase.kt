package io.github.tophtab.lspstore.domain.usecase

import io.github.tophtab.lspstore.domain.model.Release
import io.github.tophtab.lspstore.domain.model.ReleaseAsset
import io.github.tophtab.lspstore.domain.variant.ApkMeta
import io.github.tophtab.lspstore.domain.variant.ApkProbe
import io.github.tophtab.lspstore.domain.variant.DeviceProfile
import io.github.tophtab.lspstore.domain.variant.InstalledVariantHint
import io.github.tophtab.lspstore.domain.variant.ModuleVariantState
import io.github.tophtab.lspstore.domain.variant.Reason
import io.github.tophtab.lspstore.domain.variant.ScoredAsset
import io.github.tophtab.lspstore.domain.variant.VariantDecision
import io.github.tophtab.lspstore.domain.variant.VariantResolver
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlin.coroutines.cancellation.CancellationException

data class VariantResolution(
    val decision: VariantDecision,
    val probes: Map<String, ApkMeta> = emptyMap(),
    val candidates: List<ScoredAsset> = emptyList(),
)

/**
 * Supplements [VariantResolver] when several APKs need comparing:
 *
 *  - a single APK is used directly, without reading the probe cache;
 *  - a uniquely remembered asset family is reused directly;
 *  - cached metadata, file names and installation history resolve known choices;
 *  - unresolved defaults and installed-package identity may need remote metadata;
 *  - opening a multi-APK picker can request metadata for reference.
 *
 * A probe failure is silent: the name-layer decision stands.
 */
class ResolveVariantUseCase(
    private val probe: ApkProbe,
    private val maxProbes: Int = 5,
) {
    /** Immediate name-layer result for a page or picker, without probe-cache I/O. */
    fun initial(
        release: Release,
        state: ModuleVariantState,
        device: DeviceProfile,
        expectedPackage: String? = null,
        installed: InstalledVariantHint? = null,
        probes: Map<String, ApkMeta> = emptyMap(),
    ): VariantResolution = resolution(VariantResolver(device), release, state, expectedPackage, installed, probes)

    private fun resolution(
        resolver: VariantResolver,
        release: Release,
        state: ModuleVariantState,
        expectedPackage: String?,
        installed: InstalledVariantHint?,
        probes: Map<String, ApkMeta> = emptyMap(),
    ): VariantResolution {
        val candidates = resolver.candidates(release, probes, expectedPackage = expectedPackage, installed = installed)
        val decision = resolver.resolveCandidates(candidates, state.recommendationSignature)
        val recommended = (decision as? VariantDecision.Pick)?.asset?.name
        return VariantResolution(
            decision = decision,
            probes = probes,
            candidates =
                resolver
                    .ranked(candidates)
                    .map {
                        it.copy(recommended = candidates.size > 1 && it.asset.name == recommended)
                    }.sortedByDescending { it.recommended },
        )
    }

    /**
     * @param installed the copy on the device, when there is one. Updates prefer
     *   the asset that matches it; a first install passes null and follows the
     *   device profile instead.
     */
    suspend fun resolve(
        release: Release,
        state: ModuleVariantState,
        device: DeviceProfile,
        expectedPackage: String? = null,
        forceProbe: Boolean = false,
        installed: InstalledVariantHint? = null,
    ): VariantResolution {
        val resolver = VariantResolver(device)
        val initial = resolution(resolver, release, state, expectedPackage, installed)
        // There is no choice to refine. This also applies to an explicit picker
        // request and avoids any probe-cache I/O on the single-APK path.
        if (initial.candidates.size <= 1) return initial

        // A recorded asset family identifies the user's choice or a confirmed
        // installation across release versions, even after a failed attempt.
        if (!forceProbe && state.recommendationSignature?.assetFamily != null &&
            initial.decision.isRememberedChoice()
        ) {
            return initial
        }

        val cached = release.apkAssets.mapNotNull { asset -> probe.cached(asset)?.let { asset.name to it } }.toMap()
        val named = if (cached.isEmpty()) initial else resolution(resolver, release, state, expectedPackage, installed, cached)
        val nameDecision = named.decision
        if (nameDecision is VariantDecision.NotApplicable) {
            return named
        }

        val ambiguous =
            nameDecision is VariantDecision.Pick &&
                nameDecision.confidence == VariantDecision.Confidence.DEFAULT
        // A device-only or PackageManager-seeded recommendation may still be a
        // different application. Updates follow the installed copy when no unique
        // remembered asset family or cached package identity already proves that link.
        val hasRememberedAssetFamily =
            state.recommendationSignature?.assetFamily != null &&
                nameDecision.isRememberedChoice()
        val needsInstalledIdentity =
            installed != null &&
                !hasRememberedAssetFamily &&
                (nameDecision as? VariantDecision.Pick)?.asset?.let {
                    cached[it.name]?.packageName != installed.packageName
                } == true
        val shouldProbe = forceProbe || ambiguous || needsInstalledIdentity
        if (!shouldProbe) return named

        val uncachedTargets: List<ReleaseAsset> =
            named.candidates
                .asSequence()
                .map { it.asset }
                .filterNot { it.name in cached }
                .take(maxProbes)
                .toList()
        if (uncachedTargets.isEmpty()) return named

        suspend fun fetchMeta(asset: ReleaseAsset): ApkMeta? =
            try {
                probe.fetch(asset)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                null
            }

        // For non-ambiguous updates verifying package identity, probe the #1 candidate
        // first: when it already matches the installed package, skip probing the rest.
        if (!forceProbe && !ambiguous && needsInstalledIdentity && uncachedTargets.size > 1) {
            val top = uncachedTargets.first()
            val topMeta = fetchMeta(top)
            val withTop = if (topMeta != null) cached + (top.name to topMeta) else cached
            if (topMeta?.packageName == installed.packageName && (!topMeta.debuggable || installed.debuggable)) {
                return resolution(resolver, release, state, expectedPackage, installed, withTop)
            }
            val rest =
                coroutineScope {
                    uncachedTargets
                        .drop(1)
                        .map { asset ->
                            async { fetchMeta(asset)?.let { asset.name to it } }
                        }.awaitAll()
                        .filterNotNull()
                        .toMap()
                }
            val probes = withTop + rest
            if (probes == cached) return named
            return resolution(resolver, release, state, expectedPackage, installed, probes)
        }

        val probes =
            cached +
                coroutineScope {
                    uncachedTargets
                        .map { asset ->
                            async { fetchMeta(asset)?.let { asset.name to it } }
                        }.awaitAll()
                        .filterNotNull()
                        .toMap()
                }
        if (probes == cached) return named
        return resolution(resolver, release, state, expectedPackage, installed, probes)
    }
}

private fun VariantDecision.isRememberedChoice(): Boolean =
    this is VariantDecision.Pick && confidence == VariantDecision.Confidence.HIGH &&
        reasons.any { it.kind == Reason.Kind.REMEMBERED }

/** Only the current release/request may publish metadata into a detail picker. */
class ReleaseProbeRequests {
    data class Request(
        val sequence: Long,
        val release: Release,
    )

    private var sequence = 0L
    private var current: Request? = null

    fun begin(release: Release): Request = Request(++sequence, release).also { current = it }

    fun isCurrent(request: Request): Boolean = current == request

    fun invalidate() {
        current = null
    }
}
