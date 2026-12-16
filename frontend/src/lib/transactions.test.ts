// nexxo-fp: b2358654
import { describe, expect, it } from 'vitest'
import { landingFor } from '../auth/landing'
import { sumPostings } from './transactions'

describe('sumPostings', () => {
  it('is 0 for a balanced entry (integer cents)', () => {
    expect(sumPostings([{ amountMinor: -9800 }, { amountMinor: 9800 }])).toBe(0)
  })
  it('detects an imbalance', () => {
    expect(sumPostings([{ amountMinor: -1 }, { amountMinor: 2 }])).toBe(1)
  })
  it('is NaN when an amount is not an integer', () => {
    expect(sumPostings([{ amountMinor: 0.1 }, { amountMinor: -0.1 }])).toBeNaN()
  })
})

describe('landingFor', () => {
  const user = { id: '1', email: 'a@x', displayName: 'A', role: 'USER' as const }
  const admin = { ...user, role: 'ADMIN' as const }
  it('sends admins to /admin', () => expect(landingFor(admin, '/pay/1')).toBe('/admin'))
  it('sends users back to where they came from', () => expect(landingFor(user, '/pay/pi_1')).toBe('/pay/pi_1'))
  it('never sends users to admin pages or other origins', () => {
    expect(landingFor(user, '/admin')).toBe('/')
    expect(landingFor(user, '//evil.example')).toBe('/')
    expect(landingFor(user, undefined)).toBe('/')
  })
})
