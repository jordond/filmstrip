import type { Steps } from './tryProtocol'

export type Step = keyof Steps

export type StepTag = Step | 'none'

const STEPS: readonly Step[] = ['trim', 'grade', 'title']

const TAGS: readonly StepTag[] = [...STEPS, 'none']

const STEP_TAG = /\s*\/\/\s*step:\s*(.*)$/

export interface StepLine {
  text: string
  steps: StepTag[]
}

export function readStepLines(code: string): StepLine[] {
  const lines: StepLine[] = []
  let pending: StepTag[] = []
  for (const line of code.split('\n')) {
    const tag = STEP_TAG.exec(line)
    const names = tag ? stepNames(tag[1], line) : []
    const text = tag ? line.slice(0, tag.index).trimEnd() : line
    if (tag && text.trim() === '') {
      pending = names
      continue
    }
    lines.push({ text, steps: [...new Set([...pending, ...names])] })
    pending = []
  }
  if (pending.length > 0) throw new Error(`A step tag ends the snippet with no line below it`)
  return lines
}

function stepNames(tag: string, line: string): StepTag[] {
  const names = tag.trim().split(/\s+/)
  for (const name of names) {
    if (!TAGS.includes(name as StepTag)) throw new Error(`Unknown step "${name}" on line: ${line}`)
  }
  return names as StepTag[]
}

export function untaggedCode(lines: StepLine[]): string {
  return lines.map((line) => line.text).join('\n')
}

export function lineShown(line: Pick<StepLine, 'steps'>, steps: Steps): boolean {
  if (line.steps.length === 0) return true
  const noneOn = STEPS.every((step) => !steps[step])
  return line.steps.some((tag) => (tag === 'none' ? noneOn : steps[tag]))
}

export function stepsOfAttribute(value: string | undefined): StepTag[] {
  return (value ?? '').split(/\s+/).filter((name): name is StepTag => TAGS.includes(name as StepTag))
}

export const STEPS_EVENT = 'try:steps'
