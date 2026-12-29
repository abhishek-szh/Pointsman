import { cloneElement, useEffect, useId, useRef, type ButtonHTMLAttributes, type ReactElement, type ReactNode } from 'react'
import type { UseQueryResult } from '@tanstack/react-query'
import { humanize } from '../format'
import type { Priority } from '../types'

const buttonStyles = {
  primary: 'bg-ink text-white border-ink hover:bg-accent hover:border-accent',
  secondary: 'bg-white border-track hover:border-ink',
  danger: 'bg-danger text-white border-danger hover:brightness-90',
}

export function Button({ variant = 'secondary', busy, className = '', children, disabled, ...props }:
  ButtonHTMLAttributes<HTMLButtonElement> & { variant?: keyof typeof buttonStyles; busy?: boolean }) {
  return (
    <button type="button" disabled={disabled || busy} aria-busy={busy || undefined} {...props}
      className={`inline-flex items-center justify-center rounded-md border px-3.5 py-2 text-[15px] font-medium whitespace-nowrap disabled:cursor-not-allowed disabled:opacity-50 ${buttonStyles[variant]} ${className}`}>
      {children}
    </button>
  )
}

export function PageHeader({ title, children, intro }: { title: string; children?: ReactNode; intro?: ReactNode }) {
  return (
    <header className="mb-6 flex flex-wrap items-end justify-between gap-x-6 gap-y-3">
      <div className="min-w-0">
        <h1 className="break-words">{title}</h1>
        {intro && <div className="text-muted mt-1 max-w-[70ch]">{intro}</div>}
      </div>
      {children && <div className="flex flex-wrap gap-2">{children}</div>}
    </header>
  )
}

/** Label, hint and error around one form control, connected for screen readers. */
export function Field({ label, hint, error, children }: { label: string; hint?: ReactNode; error?: string; children: ReactElement<any> }) {
  const id = useId()
  return (
    <div>
      <label htmlFor={id} className="mb-1 block font-medium">{label}</label>
      {cloneElement(children, {
        id,
        'aria-invalid': error ? true : undefined,
        'aria-describedby': hint || error ? `${id}-note` : undefined,
        className: `${children.props.type === 'checkbox' ? '' : 'control'} ${children.props.className ?? ''}`,
      })}
      {(error || hint) && <p id={`${id}-note`} className={`mt-1 text-sm ${error ? 'text-danger' : 'text-muted'}`}>{error ?? hint}</p>}
    </div>
  )
}

export function Checkbox({ label, ...props }: { label: string; name: string; defaultChecked?: boolean }) {
  return (
    <label className="flex items-center gap-2 py-1">
      <input type="checkbox" className="accent-accent size-4" {...props} /> {label}
    </label>
  )
}

export function ErrorNote({ error, retry }: { error: unknown; retry?: () => void }) {
  if (!error) return null
  return (
    <div role="alert" className="border-danger text-danger flex flex-wrap items-center justify-between gap-3 rounded-md border bg-white px-4 py-3">
      <span>{error instanceof Error ? error.message : 'Something went wrong'}</span>
      {retry && <Button onClick={retry}>Try again</Button>}
    </div>
  )
}

/** Shows loading and failure of a query. Data that is already there stays visible while it is refreshed. */
export function Loaded<T>({ query, children }: { query: UseQueryResult<T>; children: (data: T) => ReactNode }) {
  if (query.data !== undefined) {
    return (
      <>
        {query.isError && <div className="mb-4"><ErrorNote error={new Error(`Showing older data. ${query.error.message}`)} retry={() => void query.refetch()} /></div>}
        {children(query.data)}
      </>
    )
  }
  if (query.isError) return <ErrorNote error={query.error} retry={() => void query.refetch()} />
  return <p role="status" className="text-muted py-8">Loading…</p>
}

export function Empty({ title, children }: { title: string; children?: ReactNode }) {
  return (
    <div className="px-6 py-12 text-center">
      <p className="text-lg font-medium">{title}</p>
      {children && <div className="text-muted mx-auto mt-1 max-w-[60ch]">{children}</div>}
    </div>
  )
}

const lamps: Record<string, string> = {
  SUCCEEDED: 'bg-lamp-green', ACTIVE: 'bg-lamp-green', ONLINE: 'bg-lamp-green', PUBLISHED: 'bg-lamp-green',
  RUNNING: 'bg-lamp-blue', QUEUED: 'border-lamp-blue border-2',
  RETRYING: 'bg-lamp-amber', PAUSED: 'bg-lamp-amber', DRAINING: 'bg-lamp-amber',
  FAILED: 'bg-lamp-red', DEAD_LETTERED: 'bg-lamp-red', TIMED_OUT: 'bg-lamp-orange',
}

/** A lamp and its name; the colour never stands alone. */
export function Status({ value }: { value: string }) {
  return (
    <span className="inline-flex items-center gap-2 whitespace-nowrap">
      <span aria-hidden className={`size-2.5 rounded-full ${lamps[value] ?? 'border-track border-2'}`} />
      {humanize(value)}
    </span>
  )
}

export interface Column<T> { header: string; cell: (row: T) => ReactNode; numeric?: boolean; hideLabel?: boolean }

/** A table on wide screens, stacked records on narrow ones. */
export function Table<T>({ rows, columns, rowKey, caption, empty }:
  { rows: T[]; columns: Column<T>[]; rowKey: (row: T) => string; caption: string; empty: ReactNode }) {
  if (rows.length === 0) return <div className="panel">{empty}</div>
  return (
    <div className="panel overflow-x-auto">
      <table className="w-full border-collapse text-left max-md:block">
        <caption className="sr-only">{caption}</caption>
        <thead className="max-md:sr-only">
          <tr className="border-line border-b">
            {columns.map((c) => (
              <th key={c.header} scope="col" className={`text-muted px-4 py-2.5 text-sm font-medium ${c.numeric ? 'text-right' : ''}`}>
                <span className={c.hideLabel ? 'sr-only' : ''}>{c.header}</span>
              </th>
            ))}
          </tr>
        </thead>
        <tbody className="max-md:block">
          {rows.map((row) => (
            <tr key={rowKey(row)} className="border-line hover:bg-white max-md:block max-md:px-4 max-md:py-3 [&:not(:last-child)]:border-b">
              {columns.map((c) => (
                <td key={c.header} className={`px-4 py-3 align-top max-md:flex max-md:justify-between max-md:gap-4 max-md:px-0 max-md:py-1 ${c.numeric ? 'tabular-nums md:text-right' : ''}`}>
                  {!c.hideLabel && <span aria-hidden className="text-muted text-sm md:hidden">{c.header}</span>}
                  <div className="min-w-0 max-md:text-right">{c.cell(row)}</div>
                </td>
              ))}
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  )
}

export function Pager({ page, size, total, onPage }: { page: number; size: number; total: number; onPage: (page: number) => void }) {
  if (total <= size) return null
  return (
    <nav aria-label="Pages" className="mt-3 flex items-center justify-end gap-3">
      <span className="text-muted tabular-nums">{page * size + 1} to {Math.min(total, (page + 1) * size)} of {total}</span>
      <Button disabled={page === 0} onClick={() => onPage(page - 1)}>Previous</Button>
      <Button disabled={(page + 1) * size >= total} onClick={() => onPage(page + 1)}>Next</Button>
    </nav>
  )
}

/** Native modal: focus trap, Escape and return of focus come with the platform. */
export function Dialog({ title, onClose, children }: { title: string; onClose: () => void; children: ReactNode }) {
  const ref = useRef<HTMLDialogElement>(null)
  const titleId = useId()
  useEffect(() => {
    const dialog = ref.current
    if (dialog && !dialog.open) dialog.showModal()
  }, [])
  return (
    <dialog ref={ref} aria-labelledby={titleId} onClose={onClose} className="bg-panel text-ink w-[min(36rem,calc(100vw-2rem))] rounded-lg p-6">
      <div className="mb-4 flex items-start justify-between gap-4">
        <h2 id={titleId}>{title}</h2>
        <button type="button" aria-label="Close" className="-m-2 p-2" onClick={() => ref.current?.close()}>✕</button>
      </div>
      {children}
    </dialog>
  )
}

export function Confirm({ title, action, keep = 'Keep', busy, error, onConfirm, onClose, children }:
  { title: string; action: string; keep?: string; busy: boolean; error: unknown; onConfirm: () => void; onClose: () => void; children: ReactNode }) {
  return (
    <Dialog title={title} onClose={onClose}>
      <div className="mb-5 max-w-[60ch]">{children}</div>
      <ErrorNote error={error} />
      <div className="mt-5 flex justify-end gap-2">
        <Button onClick={onClose}>{keep}</Button>
        <Button variant="danger" busy={busy} onClick={onConfirm}>{action}</Button>
      </div>
    </Dialog>
  )
}

export function JsonBlock({ value }: { value: unknown }) {
  return <pre className="border-line max-h-96 overflow-auto rounded-md border bg-white p-3 text-[13px]">{JSON.stringify(value, null, 2)}</pre>
}

export function Facts({ items }: { items: [string, ReactNode][] }) {
  return (
    <dl className="grid grid-cols-[auto_1fr] gap-x-6 gap-y-2">
      {items.map(([term, value]) => (
        <div key={term} className="contents">
          <dt className="text-muted">{term}</dt>
          <dd className="min-w-0 break-words">{value}</dd>
        </div>
      ))}
    </dl>
  )
}

export function PrioritySelect({ value, onChange, ...props }: { value: Priority; onChange: (p: Priority) => void }) {
  return <select {...props} value={value} onChange={(e) => onChange(e.target.value as Priority)}><option value="HIGH">High</option><option value="NORMAL">Normal</option><option value="LOW">Low</option></select>
}
