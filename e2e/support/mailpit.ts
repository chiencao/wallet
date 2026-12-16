// nexxo-fp: e189248d
import { expect, request } from '@playwright/test'

// Mailpit catches the app's SMTP mail (docker compose). In the e2e container global-setup proxies localhost:8025.
export const MAILPIT_URL = process.env.MAILPIT_URL ?? 'http://localhost:8025'

type Summary = { ID: string; Subject: string; Created: string }

/** Waits for an email whose subject starts with `subjectPrefix` and whose text contains `bodyContains`. */
export async function waitForEmail(subjectPrefix: string, bodyContains: string): Promise<{ subject: string; text: string }> {
  const api = await request.newContext({ baseURL: MAILPIT_URL })
  try {
    let found: { subject: string; text: string } | undefined
    await expect(async () => {
      const list = await api.get('/api/v1/messages?limit=100')
      expect(list.ok()).toBeTruthy()
      const messages: Summary[] = (await list.json()).messages ?? []
      for (const m of messages.filter((x) => x.Subject.startsWith(subjectPrefix))) {
        const msg = await (await api.get(`/api/v1/message/${m.ID}`)).json()
        if (String(msg.Text).includes(bodyContains)) {
          found = { subject: m.Subject, text: msg.Text }
          return
        }
      }
      throw new Error(`no email "${subjectPrefix}…" containing ${bodyContains} yet`)
    }).toPass({ timeout: 30_000, intervals: [1_000, 2_000] })
    return found!
  } finally {
    await api.dispose()
  }
}
