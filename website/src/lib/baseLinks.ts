import type { HastPluginDefinition, HastVisitorContext } from 'satteri'

export function basedUrl(url: string, base: string): string {
  if (!url.startsWith('/') || url.startsWith('//')) return url
  if (url === base || url.startsWith(`${base}/`)) return url
  return `${base}${url}`
}

export function baseLinks(base: string): HastPluginDefinition {
  const rebase = (tag: string, name: string) => ({
    filter: [tag],
    visit(node: Parameters<HastVisitorContext['setProperty']>[0], ctx: HastVisitorContext) {
      const url = (node as { properties?: Record<string, unknown> }).properties?.[name]
      if (typeof url === 'string' && basedUrl(url, base) !== url) ctx.setProperty(node, name, basedUrl(url, base))
    },
  })
  return { name: 'base-links', element: [rebase('a', 'href'), rebase('img', 'src')] }
}
