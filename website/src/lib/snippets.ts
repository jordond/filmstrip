import { existsSync, readFileSync } from 'node:fs'
import { dirname, join } from 'node:path'

export const repoRoot = findRepoRoot(process.cwd())

function findRepoRoot(from: string): string {
  let dir = from
  while (!existsSync(join(dir, 'settings.gradle.kts'))) {
    const parent = dirname(dir)
    if (parent === dir) throw new Error(`No settings.gradle.kts above ${from}`)
    dir = parent
  }
  return dir
}

export const samplesRoot = 'internal/docs-samples/src'

const marker = (kind: 'region' | 'endregion', name?: string) =>
  new RegExp(`^\\s*//\\s*#?${kind}${name === undefined ? '\\b' : `\\s+${escape(name)}\\s*$`}`)

function escape(text: string): string {
  return text.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
}

export function extractRegion(source: string, region: string, file: string): string {
  const lines = source.split(/\r?\n/)
  const open = marker('region', region)
  const start = lines.findIndex((line) => open.test(line))
  if (start < 0) throw new Error(`Snippet region "${region}" not found in ${file}`)

  const close = marker('endregion')
  const end = lines.findIndex((line, index) => index > start && close.test(line))
  if (end < 0) throw new Error(`Snippet region "${region}" in ${file} has no // endregion`)

  const body = lines.slice(start + 1, end)
  const filled = body.filter((line) => line.trim() !== '')
  if (filled.length === 0) throw new Error(`Snippet region "${region}" in ${file} is empty`)

  const indent = Math.min(...filled.map((line) => line.length - line.trimStart().length))
  return body
    .map((line) => line.slice(indent).trimEnd())
    .join('\n')
    .replace(/^\n+|\n+$/g, '')
}

export function readSnippet(file: string, region: string, root: string = join(repoRoot, samplesRoot)): string {
  const path = join(root, file)
  if (!existsSync(path)) throw new Error(`Snippet file ${file} not found under ${root}`)
  return extractRegion(readFileSync(path, 'utf8'), region, file).replace(/^([ \t]*)internal /gm, '$1')
}
