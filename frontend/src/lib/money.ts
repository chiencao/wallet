// nexxo-fp: 20c2ea1b
// Money is integer cents. Parsing and formatting use string logic only: never parseFloat / Number arithmetic on dollars.

const AMOUNT = /^(\d{1,7})(?:\.(\d{1,2}))?$/
export const MAX_AMOUNT_MINOR = 1_000_000 // $10,000.00

/** "25" → 2500, "25.5" → 2550, "25.50" → 2550. Returns an error message for invalid input. */
export function parseAmountToMinor(input: string): { ok: true; minor: number } | { ok: false; error: string } {
  const match = AMOUNT.exec(input.trim())
  if (!match) return { ok: false, error: 'Enter an amount like 25 or 25.50' }
  const whole = Number.parseInt(match[1], 10)
  const fraction = (match[2] ?? '0').padEnd(2, '0')
  const minor = whole * 100 + Number.parseInt(fraction, 10)
  if (minor <= 0) return { ok: false, error: 'Amount must be greater than 0' }
  if (minor > MAX_AMOUNT_MINOR) return { ok: false, error: 'Amount must not exceed $10,000.00' }
  return { ok: true, minor }
}

/** 2550 → "$25.50", -2550 → "-$25.50". */
export function formatUsd(minor: number): string {
  const sign = minor < 0 ? '-' : ''
  const abs = Math.abs(minor)
  const dollars = Math.trunc(abs / 100).toLocaleString('en-US')
  const cents = String(abs % 100).padStart(2, '0')
  return `${sign}$${dollars}.${cents}`
}
