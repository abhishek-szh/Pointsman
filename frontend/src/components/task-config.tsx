import { useQuery } from '@tanstack/react-query'
import { useState } from 'react'
import { api } from '../api'
import type { Json } from '../types'
import { Field } from './ui'

interface FieldSpec { name: string; label: string; kind: 'text' | 'number' | 'json' | 'flag' | 'method'; required?: boolean; hint?: string }

/** Settings of the built-in task types. Types a team adds to its own workers are configured as JSON. */
const TASKS: Record<string, { about: string; fields: FieldSpec[] }> = {
  'http.request': {
    about: 'Calls a URL. Server errors are retried; the same Idempotency-Key is sent every time.',
    fields: [
      { name: 'url', label: 'URL', kind: 'text', required: true },
      { name: 'method', label: 'Method', kind: 'method' },
      { name: 'headers', label: 'Headers', kind: 'json', hint: 'JSON object. Do not put secrets here; everyone in the organization can read them.' },
      { name: 'body', label: 'Body', kind: 'json' },
    ],
  },
  'ledger.record': {
    about: 'Books an amount on an account, once per job no matter how often it is attempted.',
    fields: [
      { name: 'account', label: 'Account', kind: 'text', required: true },
      { name: 'amount', label: 'Amount', kind: 'text', required: true, hint: 'For example 10.50' },
    ],
  },
  'compute.primes': { about: 'Counts prime numbers. Uses one CPU core.', fields: [{ name: 'limit', label: 'Up to', kind: 'number', required: true }] },
  sleep: { about: 'Waits, occupying a worker slot.', fields: [{ name: 'durationMs', label: 'Duration in ms', kind: 'number', required: true }] },
  'test.fail': {
    about: 'Fails on purpose, to try out retry policies.',
    fields: [
      { name: 'failures', label: 'Failing attempts before success', kind: 'number', required: true },
      { name: 'permanent', label: 'Fail permanently', kind: 'flag' },
    ],
  },
}

export function useTaskTypes() {
  return useQuery({ queryKey: ['task-types'], queryFn: () => api.get<string[]>('/task-types') })
}

export function TaskTypeField({ value, onChange }: { value: string; onChange: (type: string) => void }) {
  const types = useTaskTypes()
  const offered = types.data ?? []
  return (
    <Field label="Task type" hint={TASKS[value]?.about ?? (types.data?.length === 0 ? 'No worker is online, so no task types are known.' : undefined)}
      error={types.isError ? types.error.message : undefined}>
      <select value={value} onChange={(e) => onChange(e.target.value)} required>
        <option value="">Choose…</option>
        {value && !offered.includes(value) && <option value={value}>{value} (no worker online)</option>}
        {offered.map((t) => <option key={t}>{t}</option>)}
      </select>
    </Field>
  )
}

export function TaskConfig({ taskType, value, onChange }: { taskType: string; value: Json; onChange: (config: Json) => void }) {
  const spec = TASKS[taskType]
  if (!taskType) return null
  if (!spec) return <JsonField label="Configuration" value={value} onChange={(v) => onChange((v ?? {}) as Json)} objectOnly />
  const set = (name: string, v: unknown) => {
    const { [name]: _, ...rest } = value
    onChange(v === undefined || v === '' ? rest : { ...rest, [name]: v })
  }
  return (
    <>
      {spec.fields.map((f) => {
        const current = value[f.name]
        if (f.kind === 'json') return <JsonField key={f.name} label={f.label} hint={f.hint} value={current} onChange={(v) => set(f.name, v)} />
        if (f.kind === 'flag') {
          return (
            <label key={f.name} className="flex items-center gap-2">
              <input type="checkbox" className="accent-accent size-4" checked={current === true} onChange={(e) => set(f.name, e.target.checked || undefined)} />
              {f.label}
            </label>
          )
        }
        return (
          <Field key={f.name} label={f.label} hint={f.hint}>
            {f.kind === 'method' ? (
              <select value={String(current ?? 'GET')} onChange={(e) => set(f.name, e.target.value)}>
                {['GET', 'POST', 'PUT', 'PATCH', 'DELETE', 'HEAD'].map((m) => <option key={m}>{m}</option>)}
              </select>
            ) : (
              <input type={f.kind} required={f.required} value={String(current ?? '')}
                onChange={(e) => set(f.name, f.kind === 'number' && e.target.value !== '' ? Number(e.target.value) : e.target.value)} />
            )}
          </Field>
        )
      })}
    </>
  )
}

/** Keeps invalid text on screen and blocks the form until it parses. */
export function JsonField({ label, hint, value, onChange, objectOnly }:
  { label: string; hint?: string; value: unknown; onChange: (value: unknown) => void; objectOnly?: boolean }) {
  const [text, setText] = useState(value === undefined ? '' : JSON.stringify(value, null, 2))
  const [error, setError] = useState<string>()
  const change = (input: HTMLTextAreaElement) => {
    setText(input.value)
    let problem = ''
    try {
      const parsed: unknown = input.value.trim() ? JSON.parse(input.value) : undefined
      if (objectOnly && parsed !== undefined && (typeof parsed !== 'object' || parsed === null || Array.isArray(parsed))) problem = 'Enter a JSON object, such as {"key": "value"}'
      else onChange(parsed)
    } catch {
      problem = 'This is not valid JSON yet'
    }
    input.setCustomValidity(problem)
    setError(problem || undefined)
  }
  return (
    <Field label={label} hint={hint} error={error}>
      <textarea rows={objectOnly ? 4 : 2} spellCheck={false} className="font-mono text-[13px]" value={text} onChange={(e) => change(e.currentTarget)} />
    </Field>
  )
}
