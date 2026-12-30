package io.github.tophtab.lspstore.ui

import io.github.tophtab.lspstore.data.install.InstallOutcome

/** Refresh the caller's installed state only after an in-process uninstall completes. */
internal suspend fun reportUninstallOutcome(
    outcome: InstallOutcome,
    completedMessage: String,
    onCompleted: suspend () -> Unit,
    onMessage: (String) -> Unit,
) {
    when (outcome) {
        InstallOutcome.Completed -> {
            onCompleted()
            onMessage(completedMessage)
        }

        InstallOutcome.DelegatedToSystem -> {
            Unit
        }

        is InstallOutcome.Failure -> {
            onMessage(outcome.message)
        }
    }
}
