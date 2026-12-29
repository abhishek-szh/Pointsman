import { useMutation, useQuery } from '@tanstack/react-query'
import { useEffect, useState } from 'react'
import { NavLink, Outlet, useLocation, useNavigate } from 'react-router-dom'
import { api, type Session } from '../api'
import { humanize } from '../format'
import { useLiveUpdates } from '../live'
import type { Organization } from '../types'
import { useSession } from './session'
import { useToast } from './toast'
import { Button, Field } from './ui'

const NAV = [
  { title: 'Work', links: [['/', 'Overview'], ['/workflows', 'Workflows'], ['/jobs', 'Jobs'], ['/schedules', 'Schedules']] },
  { title: 'Trouble', links: [['/failures', 'Failures and retries'], ['/dead-letters', 'Dead letters']] },
  { title: 'Platform', links: [['/queues', 'Queues'], ['/workers', 'Workers']] },
  { title: 'Organization', links: [['/members', 'Members'], ['/audit', 'Audit log'], ['/settings', 'Settings']] },
] as const

export function Shell() {
  const [open, setOpen] = useState(false)
  const { pathname } = useLocation()
  const live = useLiveUpdates()
  const { can } = useSession()
  useEffect(() => setOpen(false), [pathname])

  return (
    <div className="lg:grid lg:min-h-screen lg:grid-cols-[15rem_1fr]">
      <a href="#main" className="bg-ink sr-only z-50 rounded-md px-4 py-2 text-white focus:not-sr-only focus:fixed focus:top-2 focus:left-2">Skip to content</a>
      <aside className="bg-ink text-white lg:sticky lg:top-0 lg:flex lg:h-screen lg:flex-col lg:overflow-y-auto">
        <div className="flex items-center justify-between px-5 py-4">
          <span className="text-xl font-semibold [font-stretch:80%]">FlowForge</span>
          <button type="button" className="rounded border border-white/40 px-3 py-1.5 lg:hidden" aria-expanded={open} aria-controls="navigation" onClick={() => setOpen(!open)}>Menu</button>
        </div>
        <div id="navigation" className={`${open ? '' : 'hidden'} px-3 pb-5 lg:flex lg:flex-1 lg:flex-col`}>
          <nav aria-label="Main" className="grid gap-4 max-lg:grid-cols-2">
            {NAV.map((group) => (
              <div key={group.title}>
                <p className="px-2 pb-1 text-sm text-white/60">{group.title}</p>
                {group.links.filter(([to]) => to !== '/audit' || can('ORGANIZATION_ADMIN')).map(([to, label]) => (
                  <NavLink key={to} to={to} end={to === '/'}
                    className={({ isActive }) => `block rounded-md px-2 py-1.5 outline-offset-0 focus-visible:outline-white ${isActive ? 'bg-plate text-ink font-medium' : 'text-white/90 hover:bg-white/10'}`}>
                    {label}
                  </NavLink>
                ))}
              </div>
            ))}
          </nav>
          <Account live={live} />
        </div>
      </aside>
      <main id="main" tabIndex={-1} className="mx-auto w-full max-w-[84rem] min-w-0 px-4 py-6 outline-none sm:px-8 sm:py-8"><Outlet /></main>
    </div>
  )
}

function Account({ live }: { live: boolean }) {
  const { user, signOut, enter } = useSession()
  const navigate = useNavigate()
  const toast = useToast()
  const organizations = useQuery({ queryKey: ['organizations'], queryFn: () => api.get<Organization[]>('/organizations'), refetchInterval: false })
  const change = useMutation({
    mutationFn: (organizationId: string) => api.post<Session>('/auth/switch-organization', { organizationId }),
    onSuccess: (session) => { enter(session); navigate('/') },
    onError: (e) => toast({ kind: 'error', text: e.message }),
  })
  const leave = useMutation({ mutationFn: signOut, onError: (e) => toast({ kind: 'error', text: `You are still signed in. ${e.message}` }) })
  return (
    <div className="mt-6 grid grid-cols-[minmax(0,1fr)] gap-3 border-t border-white/20 px-2 pt-4 text-sm lg:mt-auto">
      <p className="flex items-center gap-2 text-white/80" title={live ? 'Changes appear within a second' : 'Refreshing every 15 seconds'}>
        <span aria-hidden className={`size-2 rounded-full ${live ? 'bg-lamp-green' : 'bg-lamp-amber'}`} /> {live ? 'Live' : 'Reconnecting'}
      </p>
      {(organizations.data?.length ?? 0) > 1 ? (
        <Field label="Organization">
          <select className="text-ink" value={user.organizationId} disabled={change.isPending} onChange={(e) => change.mutate(e.target.value)}>
            {organizations.data?.map((o) => <option key={o.id} value={o.id}>{o.name}</option>)}
          </select>
        </Field>
      ) : <p>{user.organizationName}</p>}
      <div className="flex items-center justify-between gap-2">
        <div className="min-w-0" title={user.email}><p className="truncate">{user.displayName}</p><p className="truncate text-white/60">{user.role === 'ORGANIZATION_ADMIN' ? 'Administrator' : humanize(user.role)}</p></div>
        <Button className="text-ink" busy={leave.isPending} onClick={() => leave.mutate()}>Sign out</Button>
      </div>
    </div>
  )
}
