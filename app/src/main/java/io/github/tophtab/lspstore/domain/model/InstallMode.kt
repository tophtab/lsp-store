package io.github.tophtab.lspstore.domain.model

/**
 * How APKs are installed and uninstalled.
 *
 * [SHIZUKU] and [ROOT] are both privileged (silent) paths; [SYSTEM] hands the
 * APK or uninstall intent to the device's installer UI.
 */
enum class InstallMode {
    SYSTEM,
    SHIZUKU,
    ROOT,
    ;

    val isPrivileged: Boolean get() = this != SYSTEM
}
