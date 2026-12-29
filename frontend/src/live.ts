import { useQueryClient } from '@tanstack/react-query'
import { useEffect, useState } from 'react'
import { api } from './api'
import { useToast } from './components/toast'
import { parseEvents } from './sse'
import type { JobStatus } from './types'

interface Update {
  jobs: number
  alerts: { jobId: string; name: string; status: JobStatus; errorMessage: string | null }[]
  workers: { name: string; type: 'REGISTERED' | 'DRAINING' | 'OFFLINE' | 'LOST' }[]
}

const JOB_QUERIES = ['overview', 'jobs', 'job', 'runs', 'run', 'queues', 'workflows']

/**
 * Follows the server's event stream. Events only say that something changed; the affected queries are then loaded
 * again, so every number on screen comes from the API. fetch instead of EventSource, which cannot send the token.
 */
export function useLiveUpdates(): boolean {
  const queries = useQueryClient()
  const toast = useToast()
  const [connected, setConnected] = useState(false)

  useEffect(() => {
    const abort = new AbortController()
    const refetch = (keys: string[]) => keys.forEach((key) => void queries.invalidateQueries({ queryKey: [key] }))

    const handle = (update: Update) => {
      if (update.jobs > 0) refetch(JOB_QUERIES)
      if (update.workers.length > 0) refetch(['workers', 'task-types', 'overview'])
      const alert = update.alerts[0]
      if (alert) {
        const more = update.alerts.length > 1 ? ` and ${update.alerts.length - 1} more` : ''
        toast({ kind: 'error', text: `${alert.name}${more} failed for good: ${alert.errorMessage ?? alert.status}`, to: `/jobs/${alert.jobId}` })
      }
      for (const worker of update.workers) if (worker.type === 'LOST') toast({ kind: 'error', text: `Worker ${worker.name} stopped responding`, to: '/workers' })
    }

    const read = async () => {
      const response = await api.stream('/events', abort.signal)
      if (!response.ok || !response.body) throw new Error(`Event stream answered ${response.status}`)
      setConnected(true)
      refetch(JOB_QUERIES) // whatever happened while we were not listening
      const reader = response.body.pipeThrough(new TextDecoderStream()).getReader()
      let buffer = ''
      for (;;) {
        const { done, value } = await reader.read()
        if (done) return
        const { events, rest } = parseEvents(buffer + value)
        buffer = rest
        events.filter((e) => e.name === 'update').forEach((e) => handle(JSON.parse(e.data)))
      }
    }

    void (async () => {
      let wait = 1000
      while (!abort.signal.aborted) {
        const startedAt = Date.now()
        try {
          await read()
        } catch (error) {
          if (abort.signal.aborted) return
          console.warn('Live updates interrupted', error)
        }
        setConnected(false)
        // Streams end regularly with the access token; only back off when connecting itself keeps failing.
        wait = Date.now() - startedAt > 10_000 ? 1000 : Math.min(wait * 2, 30_000)
        await new Promise((resolve) => setTimeout(resolve, wait))
      }
    })()
    return () => abort.abort()
  }, [queries, toast])

  return connected
}
