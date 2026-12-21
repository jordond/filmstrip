import {
  DEV,
  LATEST,
  MANIFEST_PATH,
  segmentOf,
  swapVersion,
  versionOfPath,
  type VersionManifest,
} from './docsVersions.ts'

export interface MenuOption {
  value: string
  label: string
  selected: boolean
}

export function menuOptions(manifest: VersionManifest, current: string): MenuOption[] {
  const listed = manifest.versions.map(({ version }) => {
    const value = segmentOf(manifest, version)
    return { value, label: value === LATEST ? `${version} (${LATEST})` : version, selected: value === current }
  })
  if (listed.some((option) => option.selected)) return listed
  return [{ value: current, label: current, selected: true }, ...listed]
}

export async function versionTarget(
  pathname: string,
  version: string,
  exists: (path: string) => Promise<boolean>,
): Promise<string> {
  const page = swapVersion(pathname, version)
  return (await exists(page)) ? page : `/${version}/`
}

const exists = (path: string) =>
  fetch(path, { method: 'HEAD' }).then(
    (response) => response.ok,
    () => false,
  )

export async function mountVersionUi(): Promise<void> {
  const current = versionOfPath(location.pathname)
  if (current === null) return
  const go = async (version: string) => location.assign(await versionTarget(location.pathname, version, exists))

  const banners = current === DEV ? [...document.querySelectorAll<HTMLElement>('[data-dev-banner]')] : []
  for (const banner of banners) banner.hidden = false

  const manifest: VersionManifest | null = await fetch(MANIFEST_PATH).then(
    (response) => (response.ok ? response.json() : null),
    () => null,
  )
  const latest = manifest?.latest ?? null
  for (const banner of banners) {
    for (const sentence of banner.querySelectorAll<HTMLElement>('[data-latest]')) sentence.hidden = latest === null
  }
  if (manifest === null) return

  for (const menu of document.querySelectorAll<HTMLSelectElement>('select[data-version-menu]')) {
    menu.replaceChildren(
      ...menuOptions(manifest, current).map(({ value, label, selected }) => new Option(label, value, selected, selected)),
    )
    menu.hidden = false
    menu.addEventListener('change', () => go(menu.value))
  }
  if (latest === null) return
  for (const banner of banners) {
    for (const link of banner.querySelectorAll('a[data-latest-link]')) {
      link.addEventListener('click', (event) => {
        event.preventDefault()
        go(LATEST)
      })
    }
  }
}
