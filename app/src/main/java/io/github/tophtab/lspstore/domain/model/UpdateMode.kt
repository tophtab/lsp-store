package io.github.tophtab.lspstore.domain.model

/**
 * The one background-update choice: off, announce only, or install silently
 * through root.
 *
 * The two switches this replaces were stored as independent booleans, so a
 * combination such as "auto install on, background check off" could be saved
 * and then never run. [fromStored] is the only place that interprets the old
 * pair: automatic installation needs root, otherwise the pair degrades to a
 * plain notification check.
 */
enum class UpdateMode {
    OFF,
    NOTIFY,
    AUTO_ROOT,
    ;

    /** The periodic worker runs for every mode except [OFF]. */
    val backgroundCheck: Boolean get() = this != OFF

    /** Only [AUTO_ROOT] hands updates to a silent (Shizuku/Root) installer. */
    val autoUpdateRoot: Boolean get() = this == AUTO_ROOT

    companion object {
        /**
         * Maps the persisted flags onto the three states. [AUTO_ROOT] wins over
         * a stale background flag so an old "auto install on, check off" pair
         * keeps working; without a privileged install method the pair can only
         * mean [NOTIFY] or [OFF].
         */
        fun fromStored(
            installMode: InstallMode,
            backgroundCheck: Boolean,
            autoUpdateRoot: Boolean,
        ): UpdateMode =
            when {
                installMode.isPrivileged && autoUpdateRoot -> AUTO_ROOT
                backgroundCheck -> NOTIFY
                else -> OFF
            }

        /** Compatibility overload for the legacy boolean root flag. */
        fun fromStored(
            rootInstall: Boolean,
            backgroundCheck: Boolean,
            autoUpdateRoot: Boolean,
        ): UpdateMode =
            fromStored(
                installMode = if (rootInstall) InstallMode.ROOT else InstallMode.SYSTEM,
                backgroundCheck = backgroundCheck,
                autoUpdateRoot = autoUpdateRoot,
            )
    }
}
