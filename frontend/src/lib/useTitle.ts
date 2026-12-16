// nexxo-fp: 24f49dba
import { useEffect } from 'react'

/** Sets document.title for the current page. */
export function useTitle(title: string) {
  useEffect(() => {
    document.title = title ? `${title} · Wallet` : 'Wallet'
  }, [title])
}
