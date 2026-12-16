import { expect, test } from 'bun:test'
import { AREAS, PLATFORMS, differs, tally, type Feature } from './platformSupport'

const features = Object.values(AREAS).flat() as Feature[]

test('every tally adds up to the number of features', () => {
  PLATFORMS.forEach((_, index) => {
    const { yes, partial, no } = tally(index)
    expect(yes + partial + no).toBe(features.length)
  })
})

test('a feature with one level on every platform does not differ', () => {
  const support = [{ level: 'yes' }, { level: 'yes', note: 'HEVC' }, { level: 'yes' }, { level: 'yes' }] as const
  expect(differs({ name: 'a', support })).toBe(false)
  expect(differs({ name: 'b', support: [...support.slice(0, 3), { level: 'no' }] as never })).toBe(true)
})

test('every partial cell says what it depends on', () => {
  const bare = features.filter((it) => it.support.some((cell) => cell.level === 'partial' && !cell.note))
  expect(bare).toEqual([])
})
