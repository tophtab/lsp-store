package io.github.tophtab.lspstore.data.community

import io.github.tophtab.lspstore.domain.model.ModuleDetail
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

data class RepoRef(val owner: String, val name: String) {
    val slug: String get() = "$owner/$name"
    val url: String get() = "https://github.com/$slug"
}

data class CommunityIssue(
    val repo: RepoRef,
    val number: Int,
    val title: String,
    val author: String,
    val open: Boolean,
    val comments: Int,
    val createdAt: String,
    val updatedAt: String,
    val body: String,
    val url: String,
    val labels: List<String>,
)

data class CommunityComment(val author: String, val body: String, val createdAt: String)

data class CommunityThreads(
    val repos: List<RepoRef>,
    val issues: List<CommunityIssue>,
    /** Repos that could not be read (issues off, renamed, rate limit...). */
    val skipped: List<String>,
)

class CommunityException(message: String) : Exception(message)

@Serializable
private data class IssueDto(
    val number: Int,
    val title: String = "",
    val user: UserDto? = null,
    val state: String = "open",
    val comments: Int = 0,
    @SerialName("created_at") val createdAt: String = "",
    @SerialName("updated_at") val updatedAt: String = "",
    val body: String? = null,
    @SerialName("html_url") val htmlUrl: String = "",
    @SerialName("pull_request") val pullRequest: kotlinx.serialization.json.JsonElement? = null,
    val labels: List<LabelDto> = emptyList(),
)

@Serializable
private data class UserDto(val login: String = "")

@Serializable
private data class LabelDto(val name: String = "")

@Serializable
private data class CommentDto(
    val user: UserDto? = null,
    val body: String? = null,
    @SerialName("created_at") val createdAt: String = "",
)

/**
 * Reads a module's GitHub issues (its source repo and its Xposed-Modules-Repo
 * repo) through the public REST API: no token, 60 requests an hour per IP,
 * which is plenty for opening a few module pages. Results are cached for ten
 * minutes so scrolling back and forth costs nothing.
 */
class GithubCommunity {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    private val client = HttpClient(OkHttp) {
        expectSuccess = false
        install(HttpTimeout) {
            connectTimeoutMillis = 10_000
            requestTimeoutMillis = 25_000
            socketTimeoutMillis = 25_000
        }
    }
    private val cache = ConcurrentHashMap<String, Pair<Long, Any>>()

    fun reposFor(detail: ModuleDetail): List<RepoRef> = listOfNotNull(
        parseGithub(detail.sourceUrl),
        parseGithub(detail.homepageUrl),
        parseGithub(detail.module.url),
    ).distinctBy { it.slug.lowercase() }

    suspend fun threads(detail: ModuleDetail): CommunityThreads = coroutineScope {
        val repos = reposFor(detail)
        if (repos.isEmpty()) throw CommunityException("这个模块没有关联的 GitHub 仓库")
        val results = repos.map { repo -> async { repo to runCatching { issues(repo) } } }.map { it.await() }
        val ok = results.mapNotNull { (_, r) -> r.getOrNull() }.flatten()
        val failures = results.filter { it.second.isFailure }
        if (ok.isEmpty() && failures.isNotEmpty()) {
            val rateLimited = failures.firstOrNull { it.second.exceptionOrNull() is RateLimited }
            if (rateLimited != null) throw CommunityException(rateLimited.second.exceptionOrNull()!!.message.orEmpty())
        }
        CommunityThreads(
            repos = repos,
            issues = ok.sortedByDescending { it.updatedAt },
            skipped = failures.map { it.first.slug },
        )
    }

    suspend fun comments(issue: CommunityIssue): List<CommunityComment> {
        val key = "c:${issue.repo.slug}#${issue.number}"
        cached<List<CommunityComment>>(key)?.let { return it }
        val response = get("https://api.github.com/repos/${issue.repo.slug}/issues/${issue.number}/comments?per_page=40")
        val list = json.decodeFromString(ListSerializer(CommentDto.serializer()), response.bodyAsText()).map {
            CommunityComment(it.user?.login.orEmpty(), it.body.orEmpty().trim(), it.createdAt)
        }
        cache[key] = System.currentTimeMillis() to list
        return list
    }

    private class RateLimited(message: String) : Exception(message)

    private suspend fun issues(repo: RepoRef): List<CommunityIssue> {
        val key = "i:${repo.slug}"
        cached<List<CommunityIssue>>(key)?.let { return it }
        val response = get("https://api.github.com/repos/${repo.slug}/issues?state=all&sort=updated&direction=desc&per_page=30")
        val list = json.decodeFromString(ListSerializer(IssueDto.serializer()), response.bodyAsText())
            .filter { it.pullRequest == null }
            .map {
                CommunityIssue(
                    repo = repo,
                    number = it.number,
                    title = it.title,
                    author = it.user?.login.orEmpty(),
                    open = it.state == "open",
                    comments = it.comments,
                    createdAt = it.createdAt,
                    updatedAt = it.updatedAt,
                    body = it.body.orEmpty().trim(),
                    url = it.htmlUrl,
                    labels = it.labels.map(LabelDto::name).filter(String::isNotBlank),
                )
            }
        cache[key] = System.currentTimeMillis() to list
        return list
    }

    private suspend fun get(url: String): HttpResponse {
        val response = client.get(url) {
            header("Accept", "application/vnd.github+json")
            header("User-Agent", "LSPStore-Starry")
        }
        if (response.status.isSuccess()) return response
        val remaining = response.headers["x-ratelimit-remaining"]
        if ((response.status.value == 403 || response.status.value == 429) && remaining == "0") {
            val reset = response.headers["x-ratelimit-reset"]?.toLongOrNull()
            val minutes = reset?.let { ((it * 1000 - System.currentTimeMillis()) / 60_000).coerceAtLeast(1) }
            throw RateLimited("GitHub 匿名访问额度用完了（每小时 60 次）" + (minutes?.let { "，约 $it 分钟后恢复" } ?: ""))
        }
        throw CommunityException("GitHub ${response.status.value}")
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> cached(key: String): T? {
        val (at, value) = cache[key] ?: return null
        return if (System.currentTimeMillis() - at < 10 * 60_000) value as T else null
    }

    companion object {
        private val GITHUB = Regex("""^https?://(?:www\.)?github\.com/([\w.-]+)/([\w.-]+?)(?:\.git)?(?:[/#?].*)?$""", RegexOption.IGNORE_CASE)

        fun parseGithub(url: String?): RepoRef? {
            val m = url?.trim()?.let { GITHUB.find(it) } ?: return null
            return RepoRef(m.groupValues[1], m.groupValues[2])
        }
    }
}
