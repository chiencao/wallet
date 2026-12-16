// nexxo-fp: fcd0b51f
import type { FullConfig } from '@playwright/test'
import { parseTargets, startProxy, type Proxy } from './support/proxy'

const BASE_URL = process.env.BASE_URL ?? 'http://localhost:8080'

/** Starts the localhost proxies (only when PROXY_TARGETS is set, i.e. in the e2e container) and waits for the app. */
export default async function globalSetup(_config: FullConfig) {
  const servers: Proxy[] = []
  for (const t of parseTargets(process.env.PROXY_TARGETS)) {
    servers.push(await startProxy(t.listen, t.host, t.port))
    console.log(`proxy localhost:${t.listen} → ${t.host}:${t.port}`)
  }

  const deadline = Date.now() + 180_000
  for (;;) {
    try {
      const res = await fetch(`${BASE_URL}/actuator/health/readiness`)
      if (res.ok) break
    } catch {
      /* not up yet */
    }
    if (Date.now() > deadline) throw new Error(`App not ready at ${BASE_URL} after 180 s`)
    await new Promise((r) => setTimeout(r, 2000))
  }
  console.log(`app ready at ${BASE_URL}`)

  return async () => {
    await Promise.all(servers.map((s) => s.close()))
  }
}
