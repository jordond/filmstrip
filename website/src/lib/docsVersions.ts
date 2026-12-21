export const DEV = 'dev'

export const LATEST = 'latest'

export const MANIFEST_PATH = '/versions.json'

export interface SiteVersion {
  version: string
  title: string
}

export interface VersionManifest {
  latest: string | null
  versions: SiteVersion[]
}

export const SERVED_MINORS = 3

export const SERVED_OLDER_MAJORS = 2

const RELEASE = /^(\d+)\.(\d+)\.(\d+)$/
const VERSION = /^\d+\.\d+$/

export function versionLabel(tag: string): string | null {
  const match = tag.match(RELEASE)
  return match ? `${match[1]}.${match[2]}` : null
}

export function siteVersions(tags: readonly string[]): VersionManifest {
  const newest = new Map<string, number[]>()
  for (const tag of tags) {
    const label = versionLabel(tag)
    if (label === null) continue
    const parts = tag.split('.').map(Number)
    const held = newest.get(label)
    if (!held || parts[2] > held[2]) newest.set(label, parts)
  }
  const minors = [...newest.values()].sort((a, b) => b[0] - a[0] || b[1] - a[1])
  const majors = [...new Set(minors.map((parts) => parts[0]))].slice(0, 1 + SERVED_OLDER_MAJORS)
  const stable = majors
    .flatMap((major, at) => minors.filter((parts) => parts[0] === major).slice(0, at === 0 ? SERVED_MINORS : 1))
    .map((parts) => ({ version: `${parts[0]}.${parts[1]}`, title: parts.join('.') }))
  return { latest: stable[0]?.version ?? null, versions: [{ version: DEV, title: DEV }, ...stable] }
}

export function releaseTags(manifest: VersionManifest): Record<string, string> {
  return Object.fromEntries(manifest.versions.filter((v) => v.version !== DEV).map((v) => [v.version, v.title]))
}

export function segmentOf(manifest: VersionManifest, version: string): string {
  return version === manifest.latest ? LATEST : version
}

export function versionOfPath(pathname: string): string | null {
  return pathname.split('/')[1] || null
}

export function swapVersion(pathname: string, to: string): string {
  const [, , ...rest] = pathname.split('/')
  return `/${[to, ...rest].join('/')}`
}

export type Route = { redirect: string } | { asset: string }

export function routeFor(url: URL, manifest: VersionManifest, demoHost: string, demoPage: string): Route {
  const home = manifest.latest === null ? DEV : LATEST
  if (url.hostname === demoHost && url.pathname === '/') return { asset: `/${home}/${demoPage}` }
  const first = versionOfPath(url.pathname)
  if (first === null) return { redirect: `/${home}/${url.search}` }
  if (first === home) return { asset: url.pathname }
  const served = manifest.versions.some((v) => v.version === first)
  if (served && first !== manifest.latest) return { asset: url.pathname }
  if (served || first === LATEST || VERSION.test(first)) return { redirect: swapVersion(url.pathname, home) + url.search }
  return { redirect: `/${home}${url.pathname}${url.search}` }
}
