import { useQueryClient } from '@tanstack/react-query'
import { createContext, useCallback, useContext, useEffect, useState, type ReactNode } from 'react'
import { adoptSession, api, ApiError, refresh, setSignedOutHandler, type Session } from '../api'
import type { Role, User } from '../types'
import { ErrorNote } from './ui'

interface SessionContext { user: User; signOut: () => Promise<void>; enter: (session: Session) => void; can: (role: Role) => boolean }
const Context = createContext<SessionContext | null>(null)

const RANK: Role[] = ['VIEWER', 'DEVELOPER', 'ORGANIZATION_ADMIN', 'SUPER_ADMIN']

export function useSession(): SessionContext {
  const session = useContext(Context)
  if (!session) throw new Error('useSession needs a signed-in user')
  return session
}

/** Restores the session from the refresh cookie, or shows {@code signIn} if there is none. */
export function SessionProvider({ children, signIn }: { children: ReactNode; signIn: (enter: (session: Session) => void) => ReactNode }) {
  const queries = useQueryClient()
  const [user, setUser] = useState<User | null>()
  const [error, setError] = useState<unknown>()

  const enter = useCallback((session: Session) => {
    queries.clear() // nothing of another account or organization may remain
    setUser(adoptSession(session))
  }, [queries])

  const restore = useCallback(() => {
    setError(undefined)
    refresh().then(async (session) => setUser(session.user ?? (await api.get<User>('/auth/me'))), (e: unknown) => {
      if (e instanceof ApiError && e.status === 401) setUser(null)
      else setError(e)
    })
  }, [])

  useEffect(() => {
    setSignedOutHandler(() => { queries.clear(); setUser(null) })
    restore()
  }, [queries, restore])

  if (error) return <div className="mx-auto max-w-xl p-8"><ErrorNote error={error} retry={restore} /></div>
  if (user === undefined) return <p role="status" className="text-muted p-8">Loading…</p>
  if (user === null) return signIn(enter)
  return (
    <Context value={{
      user,
      enter,
      can: (role) => RANK.indexOf(user.role) >= RANK.indexOf(role),
      signOut: async () => {
        await api.logout()
        queries.clear()
        setUser(null)
      },
    }}>
      {children}
    </Context>
  )
}
