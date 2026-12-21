export function joinBase(base: string, path: string): string {
  return `${base.replace(/\/$/, '')}${path}`
}

export const BASE: string = joinBase(import.meta.env?.BASE_URL ?? '', '')

export function withBase(path: string): string {
  return joinBase(BASE, path)
}
