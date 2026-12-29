import type { Problem, User } from './types'

/** An error response of the API, with a message meant for the user. */
export class ApiError extends Error {
  constructor(readonly status: number, message: string, readonly fields: Record<string, string> = {}, readonly problems: Problem[] = []) {
    super(message)
  }
}

export interface Session { accessToken: string; expiresInSeconds: number; user: User }

// The access token lives in memory only. The refresh token is an HttpOnly cookie that scripts cannot read.
let accessToken: string | null = null
let onSignedOut = () => {}

export const setSignedOutHandler = (handler: () => void) => { onSignedOut = handler }

async function parse<T>(response: Response): Promise<T> {
  const text = await response.text()
  let body: any = null
  try {
    body = text ? JSON.parse(text) : null
  } catch {
    // e.g. an HTML error page of a proxy; the status below says enough
  }
  if (response.ok) return body as T
  const message = body?.detail ?? (response.status >= 500 ? 'The server is unavailable. Try again shortly.' : `Request failed (${response.status})`)
  throw new ApiError(response.status, message, body?.fields, body?.problems)
}

async function send(method: string, path: string, body?: unknown, headers: Record<string, string> = {}, signal?: AbortSignal) {
  try {
    return await fetch(`/api/v1${path}`, {
      method,
      signal,
      headers: {
        ...(body === undefined ? {} : { 'Content-Type': 'application/json' }),
        ...(accessToken ? { Authorization: `Bearer ${accessToken}` } : {}),
        ...headers,
      },
      body: body === undefined ? undefined : JSON.stringify(body),
    })
  } catch (error) {
    if (signal?.aborted) throw error
    throw new ApiError(0, 'No connection to the server. Check your network and try again.')
  }
}

export function adoptSession(session: Session): User {
  accessToken = session.accessToken
  return session.user
}

/**
 * Exchanges the cookie for a new access token. The lock covers all tabs: a refresh token works once, and two tabs
 * using it at the same time would look like theft and end the session.
 */
export function refresh(): Promise<Session> {
  const stale = accessToken
  return navigator.locks.request('flowforge-refresh', async () => {
    if (accessToken && accessToken !== stale) return { accessToken } as Session // another request has just done it
    const session = await parse<Session>(await send('POST', '/auth/refresh'))
    accessToken = session.accessToken
    return session
  })
}

async function authorized(method: string, path: string, body?: unknown, headers?: Record<string, string>, signal?: AbortSignal) {
  const response = await send(method, path, body, headers, signal)
  if (response.status !== 401) return response
  try {
    await refresh()
  } catch (error) {
    if (error instanceof ApiError && error.status === 401) {
      accessToken = null
      onSignedOut()
    }
    throw error
  }
  return send(method, path, body, headers, signal)
}

const call = async <T>(method: string, path: string, body?: unknown, headers?: Record<string, string>) =>
  parse<T>(await authorized(method, path, body, headers))

export const api = {
  get: <T>(path: string) => call<T>('GET', path),
  post: <T>(path: string, body?: unknown, headers?: Record<string, string>) => call<T>('POST', path, body, headers),
  put: <T>(path: string, body: unknown) => call<T>('PUT', path, body),
  delete: (path: string) => call<void>('DELETE', path),
  /** Without the automatic refresh, so that a wrong password is reported as such. */
  authenticate: async (path: 'login' | 'register', body: unknown) => parse<Session>(await send('POST', `/auth/${path}`, body)),
  logout: async () => {
    await parse(await send('POST', '/auth/logout'))
    accessToken = null
  },
  stream: (path: string, signal: AbortSignal) => authorized('GET', path, undefined, undefined, signal),
}
