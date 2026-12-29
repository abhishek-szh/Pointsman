import { createContext, useCallback, useContext, useState, type ReactNode } from 'react'
import { Link } from 'react-router-dom'

interface Toast { id: number; kind: 'success' | 'error'; text: string; to?: string }
const Context = createContext<(toast: Omit<Toast, 'id'>) => void>(() => {})
export const useToast = () => useContext(Context)

let nextId = 0

export function ToastProvider({ children }: { children: ReactNode }) {
  const [toasts, setToasts] = useState<Toast[]>([])
  const dismiss = (id: number) => setToasts((all) => all.filter((t) => t.id !== id))
  const show = useCallback((toast: Omit<Toast, 'id'>) => {
    const id = nextId++
    setToasts((all) => [...all.slice(-3), { ...toast, id }])
    // Errors stay until dismissed; they may need action.
    if (toast.kind === 'success') setTimeout(() => dismiss(id), 5000)
  }, [])
  return (
    <Context value={show}>
      {children}
      <div aria-live="polite" className="fixed inset-x-4 bottom-4 z-50 flex flex-col items-end gap-2 sm:left-auto sm:w-96">
        {toasts.map((t) => (
          <div key={t.id} className="bg-ink flex w-full items-start gap-3 rounded-md px-4 py-3 text-sm text-white shadow-lg">
            <span aria-hidden className={`mt-1.5 size-2 shrink-0 rounded-full ${t.kind === 'error' ? 'bg-lamp-red' : 'bg-lamp-green'}`} />
            <p className="min-w-0 flex-1 break-words">
              {t.text} {t.to && <Link className="underline underline-offset-2" to={t.to} onClick={() => dismiss(t.id)}>Show</Link>}
            </p>
            <button type="button" aria-label="Dismiss" onClick={() => dismiss(t.id)}>✕</button>
          </div>
        ))}
      </div>
    </Context>
  )
}
