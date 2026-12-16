// nexxo-fp: 23c84fed
import net from 'node:net'

export type Proxy = { close: () => Promise<void> }

/**
 * Tiny TCP proxy: listens on localhost:<port> and pipes every connection to <host>:<port> on the compose network.
 * Lets the browser use http://localhost:8080 (the app's APP_BASE_URL, and a secure context for crypto.randomUUID)
 * while the app actually runs in another container.
 */
export async function startProxy(listenPort: number, targetHost: string, targetPort: number): Promise<Proxy> {
  const sockets = new Set<net.Socket>()
  const server = net.createServer((client) => {
    const upstream = net.connect(targetPort, targetHost)
    sockets.add(client).add(upstream)
    const close = () => {
      client.destroy()
      upstream.destroy()
      sockets.delete(client)
      sockets.delete(upstream)
    }
    client.on('error', close).on('close', close)
    upstream.on('error', close).on('close', close)
    client.pipe(upstream).pipe(client)
  })
  // '::' accepts IPv4 and IPv6 ("localhost" may resolve to either); fall back to IPv4 when IPv6 is off.
  await new Promise<void>((resolve, reject) => {
    server.once('error', () => {
      server.once('error', reject)
      server.listen(listenPort, '127.0.0.1', () => resolve())
    })
    server.listen(listenPort, '::', () => resolve())
  })
  return {
    close: () =>
      new Promise<void>((resolve) => {
        sockets.forEach((s) => s.destroy())
        server.close(() => resolve())
      }),
  }
}

/** PROXY_TARGETS="8080=app:8080,8025=mailpit:8025" → [{listen: 8080, host: 'app', port: 8080}, ...] */
export function parseTargets(spec: string | undefined): { listen: number; host: string; port: number }[] {
  if (!spec) return []
  return spec
    .split(',')
    .map((s) => s.trim())
    .filter(Boolean)
    .map((s) => {
      const m = /^(\d+)=([^:]+):(\d+)$/.exec(s)
      if (!m) throw new Error(`Bad PROXY_TARGETS entry: ${s}`)
      return { listen: Number(m[1]), host: m[2], port: Number(m[3]) }
    })
}
