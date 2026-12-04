// 群星 index: rebuilds the module index straight from GitHub, because the
// official modules.json lags (backup host ~7 days, main host 403s it).
//
// Output (OUT dir, published to the `index` branch):
//   modules.json          same shape as the official file, with up to 40 releases
//                         per module and their download counts (no release notes)
//   popular.json          day/week/month/year rankings, exact when history allows
//   history/<date>.json   one download/star snapshot per UTC day
//   meta.json             generation time and counts
//
// Env: GITHUB_TOKEN (Actions token is enough, public data only), OUT, PREV (the
// previous `index` branch checkout, for history), OFFICIAL_URL (optional).

import fs from "node:fs"
import path from "node:path"

const TOKEN = process.env.GITHUB_TOKEN
const OUT = process.env.OUT || "out"
const PREV = process.env.PREV || "prev"
const ORG = "Xposed-Modules-Repo"
const OFFICIAL_URL = process.env.OFFICIAL_URL || "https://backup.modules.lsposed.org/modules.json"
const PAGE = 20
const RELEASES = 30

if (!TOKEN) throw new Error("GITHUB_TOKEN missing")

const sleep = (ms) => new Promise((r) => setTimeout(r, ms))

async function gql(query, variables) {
  for (let attempt = 1; ; attempt++) {
    const res = await fetch("https://api.github.com/graphql", {
      method: "POST",
      headers: { Authorization: `bearer ${TOKEN}`, "Content-Type": "application/json", "User-Agent": "starry-index" },
      body: JSON.stringify({ query, variables }),
    })
    const text = await res.text()
    let body
    try { body = JSON.parse(text) } catch { body = null }
    if (res.ok && body && !body.errors) return body.data
    const msg = body?.errors ? JSON.stringify(body.errors).slice(0, 400) : `${res.status} ${text.slice(0, 200)}`
    if (body?.errors?.some((e) => e.type === "RESOURCE_LIMITS_EXCEEDED")) {
      const err = new Error(msg)
      err.tooBig = true
      throw err
    }
    if (attempt >= 5) throw new Error(`graphql failed: ${msg}`)
    console.warn(`graphql attempt ${attempt} failed: ${msg}`)
    await sleep(3000 * attempt)
  }
}

const QUERY = `
query($org: String!, $after: String, $page: Int!, $releases: Int!) {
  rateLimit { remaining resetAt }
  organization(login: $org) {
    repositories(first: $page, after: $after, orderBy: {field: CREATED_AT, direction: ASC}) {
      pageInfo { hasNextPage endCursor }
      nodes {
        name description url homepageUrl stargazerCount createdAt updatedAt pushedAt isArchived
        defaultBranchRef { name }
        summary: object(expression: "HEAD:SUMMARY") { ... on Blob { text } }
        sourceUrl: object(expression: "HEAD:SOURCE_URL") { ... on Blob { text } }
        hide: object(expression: "HEAD:HIDE") { ... on Blob { text } }
        scope: object(expression: "HEAD:SCOPE") { ... on Blob { text } }
        additionalAuthors: object(expression: "HEAD:ADDITIONAL_AUTHORS") { ... on Blob { text } }
        releases(first: $releases, orderBy: {field: CREATED_AT, direction: DESC}) {
          nodes {
            name url isDraft isPrerelease tagName createdAt publishedAt updatedAt
            releaseAssets(first: 6) { nodes { name downloadCount } }
          }
        }
      }
    }
  }
}`

function parseJson(text) {
  if (!text) return null
  try { return JSON.parse(text) } catch { return null }
}

function isModuleRepo(name) {
  // Module repos are named after the package; skip the org's tooling repos.
  return /^[A-Za-z][\w]*(\.[\w]+)+$/.test(name)
}

async function officialIndex() {
  try {
    const res = await fetch(OFFICIAL_URL, { headers: { "User-Agent": "starry-index" } })
    if (!res.ok) return new Map()
    const list = await res.json()
    return new Map(list.map((m) => [m.name, m]))
  } catch (e) {
    console.warn(`official index unavailable: ${e.message}`)
    return new Map()
  }
}

async function fetchAll() {
  const repos = []
  let after = null
  let size = PAGE
  for (let page = 1; ; page++) {
    let data
    try {
      data = await gql(QUERY, { org: ORG, after, page: size, releases: RELEASES })
    } catch (e) {
      // GitHub caps how much one query may resolve; shrink the page and retry.
      if (e.tooBig && size > 3) { size = Math.max(3, Math.floor(size / 2)); page--; console.warn(`page too big, now ${size}`); continue }
      throw e
    }
    if (size < PAGE) size = Math.min(PAGE, size + 2)
    const conn = data.organization.repositories
    repos.push(...conn.nodes)
    console.log(`page ${page}: ${repos.length} repos, rate remaining ${data.rateLimit.remaining}`)
    if (!conn.pageInfo.hasNextPage) break
    after = conn.pageInfo.endCursor
  }
  return repos
}

function toModule(repo, official) {
  const releases = (repo.releases?.nodes || [])
    .filter((r) => !r.isDraft)
    .map((r) => ({
      name: r.name,
      url: r.url,
      isDraft: false,
      isPrerelease: r.isPrerelease,
      tagName: r.tagName,
      createdAt: r.createdAt,
      publishedAt: r.publishedAt,
      updatedAt: r.updatedAt,
      releaseAssets: (r.releaseAssets?.nodes || []).map((a) => ({
        name: a.name,
        downloadCount: a.downloadCount,
      })),
    }))
  const withApk = releases.filter((r) => r.releaseAssets.some((a) => a.name.endsWith(".apk")))
  const time = (r) => r.publishedAt || r.createdAt
  const latest = withApk.find((r) => !r.isPrerelease)
  const latestBeta = withApk[0]
  const hideText = repo.hide?.text?.trim()
  return {
    name: repo.name,
    description: repo.description,
    url: repo.url,
    homepageUrl: repo.homepageUrl || official?.homepageUrl || null,
    collaborators: official?.collaborators || [],
    summary: repo.summary?.text?.trim() || official?.summary || null,
    sourceUrl: repo.sourceUrl?.text?.trim() || official?.sourceUrl || null,
    hide: repo.isArchived || (hideText !== undefined && hideText !== "false"),
    additionalAuthors: parseJson(repo.additionalAuthors?.text) || official?.additionalAuthors || null,
    scope: parseJson(repo.scope?.text) || official?.scope || null,
    releases,
    latestRelease: latest?.tagName || null,
    latestReleaseTime: latest ? time(latest) : null,
    latestBetaRelease: latestBeta?.tagName || null,
    latestBetaReleaseTime: latestBeta ? time(latestBeta) : null,
    latestSnapshotRelease: latestBeta?.tagName || null,
    latestSnapshotReleaseTime: latestBeta ? time(latestBeta) : null,
    updatedAt: repo.updatedAt,
    createdAt: repo.createdAt,
    pushedAt: repo.pushedAt,
    stargazerCount: repo.stargazerCount,
    defaultBranch: repo.defaultBranchRef?.name || "main",
  }
}

const totalDownloads = (m) => m.releases.reduce((s, r) => s + r.releaseAssets.reduce((t, a) => t + (a.downloadCount || 0), 0), 0)
const dayKey = (d) => d.toISOString().slice(0, 10)

function loadHistory() {
  const dir = path.join(PREV, "history")
  const map = new Map()
  if (!fs.existsSync(dir)) return map
  for (const f of fs.readdirSync(dir)) {
    const m = /^(\d{4}-\d{2}-\d{2})\.json$/.exec(f)
    if (!m) continue
    try { map.set(m[1], JSON.parse(fs.readFileSync(path.join(dir, f), "utf8"))) } catch {}
  }
  return map
}

/** Daily snapshots for 40 days, then the first snapshot of each month up to ~13 months. */
function pruneHistory(history, today) {
  const keep = new Map()
  const byMonth = new Map()
  for (const [day, snap] of [...history.entries()].sort()) {
    const age = (Date.parse(today) - Date.parse(day)) / 86400000
    if (age <= 40) keep.set(day, snap)
    else if (age <= 400) {
      const month = day.slice(0, 7)
      if (!byMonth.has(month)) byMonth.set(month, [day, snap])
    }
  }
  for (const [day, snap] of byMonth.values()) keep.set(day, snap)
  return keep
}

const PERIODS = { day: 1, week: 7, month: 30, year: 365 }

function rankings(modules, history, now) {
  const today = dayKey(now)
  const out = {}
  const visible = modules.filter((m) => !m.hide)
  for (const [name, days] of Object.entries(PERIODS)) {
    const cutoff = dayKey(new Date(now.getTime() - days * 86400000))
    const baselineDay = [...history.keys()].filter((d) => d <= cutoff && d < today).sort().pop()
    const baseline = baselineDay ? history.get(baselineDay) : null
    const windowStart = now.getTime() - days * 86400000
    const entries = visible.map((m) => {
      const total = totalDownloads(m)
      if (baseline) {
        const before = baseline.d?.[m.name]
        const downloads = before === undefined ? total : Math.max(0, total - before)
        const starsBefore = baseline.s?.[m.name]
        return { name: m.name, downloads, total, starsGained: starsBefore === undefined ? null : m.stargazerCount - starsBefore }
      }
      const created = Date.parse(m.createdAt)
      const downloads = created > windowStart
        ? total
        : m.releases.filter((r) => Date.parse(r.publishedAt || r.createdAt) > windowStart)
          .reduce((s, r) => s + r.releaseAssets.reduce((t, a) => t + (a.downloadCount || 0), 0), 0)
      return { name: m.name, downloads, total, starsGained: null }
    })
      .filter((e) => e.downloads > 0)
      .sort((a, b) => b.downloads - a.downloads || b.total - a.total)
      .slice(0, 200)
    out[name] = { exact: !!baseline, baseline: baselineDay || null, entries }
  }
  return out
}

function lite(m) {
  const { releases, ...rest } = m
  return { ...rest, totalDownloads: totalDownloads(m) }
}

async function main() {
  const now = new Date()
  const [official, repos] = await Promise.all([officialIndex(), fetchAll()])
  const modules = repos
    .filter((r) => isModuleRepo(r.name))
    .map((r) => toModule(r, official.get(r.name)))
  console.log(`${modules.length} modules (${official.size} in the official index)`)

  fs.mkdirSync(path.join(OUT, "history"), { recursive: true })
  fs.writeFileSync(path.join(OUT, "modules.json"), JSON.stringify(modules))

  const today = dayKey(now)
  const history = loadHistory()
  history.set(today, {
    d: Object.fromEntries(modules.map((m) => [m.name, totalDownloads(m)])),
    s: Object.fromEntries(modules.map((m) => [m.name, m.stargazerCount])),
  })
  const kept = pruneHistory(history, today)
  for (const [day, snap] of kept) fs.writeFileSync(path.join(OUT, "history", `${day}.json`), JSON.stringify(snap))

  const periods = rankings(modules, kept, now)
  const used = new Set(Object.values(periods).flatMap((p) => p.entries.map((e) => e.name)))
  const byName = new Map(modules.map((m) => [m.name, m]))
  const newest = modules.flatMap((m) => m.releases.map((r) => r.publishedAt || r.createdAt)).filter(Boolean).sort().pop()
  fs.writeFileSync(path.join(OUT, "popular.json"), JSON.stringify({
    generatedAt: now.toISOString(),
    dataAsOf: newest || now.toISOString(),
    periods,
    modules: Object.fromEntries([...used].map((n) => [n, lite(byName.get(n))])),
  }))
  fs.writeFileSync(path.join(OUT, "meta.json"), JSON.stringify({
    generatedAt: now.toISOString(),
    newestRelease: newest,
    modules: modules.length,
    historyDays: [...kept.keys()].sort(),
  }, null, 2))
  console.log(`done; newest release ${newest}; history ${[...kept.keys()].length} days`)
}

main().catch((e) => { console.error(e); process.exit(1) })
