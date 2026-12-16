// nexxo-fp: 4a7fbbbf
import { describe, expect, it } from 'vitest'
import { formatUsd, parseAmountToMinor } from './money'

describe('parseAmountToMinor', () => {
  it.each([
    ['25', 2500],
    ['25.5', 2550],
    ['25.50', 2550],
    [' 0.01 ', 1],
    ['0.10', 10],
    ['10000', 1_000_000],
    ['19.99', 1999], // 19.99 * 100 = 1998.9999… in floating point: string parsing avoids it
  ])('%s → %i cents', (input, minor) => {
    expect(parseAmountToMinor(input)).toEqual({ ok: true, minor })
  })

  it.each(['', 'abc', '1.234', '-5', '1e3', '1,000', '.5', '0', '0.00', '10000.01', '12345678'])('rejects %j', (input) => {
    expect(parseAmountToMinor(input).ok).toBe(false)
  })
})

describe('formatUsd', () => {
  it.each([
    [0, '$0.00'],
    [1, '$0.01'],
    [2550, '$25.50'],
    [-2550, '-$25.50'],
    [123456789, '$1,234,567.89'],
  ])('%i → %s', (minor, text) => {
    expect(formatUsd(minor)).toBe(text)
  })
})
