import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { StrictMode, Suspense, lazy } from 'react'
import { createRoot } from 'react-dom/client'
import { createBrowserRouter, Navigate, Route, RouterProvider, Routes } from 'react-router-dom'
import { ApiError } from './api'
import { SessionProvider } from './components/session'
import { Shell } from './components/shell'
import { ToastProvider } from './components/toast'
import './index.css'
import { Audit, Members, Settings } from './pages/admin'
import { SignIn } from './pages/auth'
import { DeadLetters, Failures } from './pages/failures'
import { JobDetail, Jobs } from './pages/jobs'
import { Queues, Workers } from './pages/platform'
import { Schedules } from './pages/schedules'
import { Workflows } from './pages/workflows'

// Charts and the graph editor are large; load them when needed.
const Overview = lazy(() => import('./pages/overview'))
const Editor = lazy(() => import('./pages/editor'))
const RunDetail = lazy(() => import('./pages/run'))

const queries = new QueryClient({
  defaultOptions: {
    queries: {
      staleTime: 1000,
      refetchInterval: 15_000, // catches up if the event stream is interrupted
      retry: (count, error) => count < 2 && !(error instanceof ApiError && error.status >= 400 && error.status < 500),
    },
  },
})

const App = () => (
  <ToastProvider>
    <SessionProvider signIn={(enter) => <SignIn enter={enter} />}>
      <Suspense fallback={<p role="status" className="p-8">Loading…</p>}>
        <Routes>
          <Route element={<Shell />}>
            <Route index element={<Overview />} />
            <Route path="workflows" element={<Workflows />} />
            <Route path="workflows/new" element={<Editor key="new" />} />
            <Route path="workflows/:id" element={<Editor />} />
            <Route path="runs/:id" element={<RunDetail />} />
            <Route path="jobs" element={<Jobs />} />
            <Route path="jobs/:id" element={<JobDetail />} />
            <Route path="schedules" element={<Schedules />} />
            <Route path="queues" element={<Queues />} />
            <Route path="workers" element={<Workers />} />
            <Route path="failures" element={<Failures />} />
            <Route path="dead-letters" element={<DeadLetters />} />
            <Route path="settings" element={<Settings />} />
            <Route path="members" element={<Members />} />
            <Route path="audit" element={<Audit />} />
            <Route path="*" element={<Navigate to="/" replace />} />
          </Route>
        </Routes>
      </Suspense>
    </SessionProvider>
  </ToastProvider>
)

// A data router, because only that one can hold back navigation while there are unsaved changes.
const router = createBrowserRouter([{ path: '*', element: <App /> }])

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <QueryClientProvider client={queries}>
      <RouterProvider router={router} />
    </QueryClientProvider>
  </StrictMode>,
)
