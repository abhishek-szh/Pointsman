const dateTime = new Intl.DateTimeFormat(undefined, { dateStyle: 'medium', timeStyle: 'medium' })
const relative = new Intl.RelativeTimeFormat(undefined, { numeric: 'auto', style: 'short' })
const integer = new Intl.NumberFormat()

export const formatNumber = (n: number) => integer.format(n)
export const formatDate = (iso: string | null) => (iso ? dateTime.format(new Date(iso)) : '')

export function formatRelative(iso: string, now = Date.now()): string {
  const seconds = Math.round((new Date(iso).getTime() - now) / 1000)
  const size = Math.abs(seconds)
  if (size < 60) return relative.format(seconds, 'second')
  if (size < 3600) return relative.format(Math.trunc(seconds / 60), 'minute')
  if (size < 86_400) return relative.format(Math.trunc(seconds / 3600), 'hour')
  return relative.format(Math.trunc(seconds / 86_400), 'day')
}

export function formatDuration(seconds: number | null): string {
  if (seconds === null) return 'None yet'
  if (seconds < 1) return `${Math.round(seconds * 1000)} ms`
  if (seconds < 60) return `${seconds.toFixed(seconds < 10 ? 1 : 0)} s`
  const total = Math.round(seconds)
  if (total < 3600) return `${Math.floor(total / 60)} min ${total % 60} s`
  return `${Math.floor(total / 3600)} h ${Math.floor((total % 3600) / 60)} min`
}

export const durationBetween = (from: string | null, to: string | null, now = Date.now()) =>
  from ? formatDuration(Math.max(0, ((to ? new Date(to).getTime() : now) - new Date(from).getTime()) / 1000)) : ''

/** DEAD_LETTERED becomes "Dead lettered". */
export const humanize = (code: string) => (code.charAt(0) + code.slice(1).toLowerCase()).replaceAll('_', ' ')
