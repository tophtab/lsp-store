package io.github.tophtab.lspstore.ui.navigation

object Routes {
    const val HOME = "home"
    const val EXPLORE = "explore"
    const val INSTALLED = "installed"
    const val SETTINGS = "settings"

    const val FAVOURITES = "library/favourites"
    const val HISTORY = "library/history"
    const val SKIPPED = "library/skipped"
    const val IGNORED_MODULES = "library/ignored-modules"
    const val ABOUT = "about"
    const val LICENSES = "licenses"
    const val MIRRORS = "mirrors"
    const val DOWNLOAD_MIRRORS = "download-mirrors"
    const val WEBDAV = "webdav"
    const val AI_SETTINGS = "ai-settings"
    const val AUTHOR_ARG = "author"
    const val AUTHOR = "author/{$AUTHOR_ARG}"

    const val DETAIL_ARG = "packageName"
    const val DETAIL = "module/{$DETAIL_ARG}"

    fun detail(packageName: String): String = "module/${android.net.Uri.encode(packageName)}"

    fun author(name: String): String = "author/${android.net.Uri.encode(name)}"
}
