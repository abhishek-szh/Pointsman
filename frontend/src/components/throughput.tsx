import { useState } from 'react'
import { Bar, BarChart, CartesianGrid, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts'
import type { Overview } from '../types'
import { Button, Empty } from './ui'

const SERIES = [
  { key: 'succeeded', label: 'Succeeded', color: 'var(--color-lamp-blue)' },
  { key: 'failed', label: 'Failed', color: 'var(--color-lamp-red)' },
] as const

export function Throughput({ points, unit, long }: { points: Overview['throughput']; unit: string; long: boolean }) {
  const [asTable, setAsTable] = useState(false)
  const label = (iso: string) => new Date(iso).toLocaleString(undefined, long ? { weekday: 'short', hour: '2-digit', minute: '2-digit' } : { hour: '2-digit', minute: '2-digit' })
  const busy = points.filter((p) => p.succeeded + p.failed > 0)
  return (
    <section className="panel p-5">
      <div className="mb-4 flex flex-wrap items-center justify-between gap-3">
        <h2>Finished jobs per {unit}</h2>
        <div className="flex items-center gap-4">
          {SERIES.map((s) => (
            <span key={s.key} className="flex items-center gap-1.5 text-sm">
              <span aria-hidden className="size-3 rounded-sm" style={{ background: s.color }} /> {s.label}
            </span>
          ))}
          <Button onClick={() => setAsTable(!asTable)}>{asTable ? 'Show chart' : 'Show table'}</Button>
        </div>
      </div>
      {busy.length === 0 ? <Empty title="No jobs finished in this period" /> : asTable ? (
        <div className="max-h-64 overflow-auto">
          <table className="w-full text-left tabular-nums">
            <thead><tr><th className="py-1">Time</th><th className="text-right">Succeeded</th><th className="text-right">Failed</th></tr></thead>
            <tbody>
              {busy.map((p) => <tr key={p.time} className="border-line border-t"><td className="py-1">{label(p.time)}</td><td className="text-right">{p.succeeded}</td><td className="text-right">{p.failed}</td></tr>)}
            </tbody>
          </table>
        </div>
      ) : (
        <ResponsiveContainer width="100%" height={256}>
          <BarChart data={points} margin={{ left: -8, right: 0, top: 4, bottom: 0 }} barCategoryGap={2}>
            <CartesianGrid vertical={false} stroke="var(--color-line)" />
            <XAxis dataKey="time" tickFormatter={label} tickLine={false} axisLine={{ stroke: 'var(--color-line)' }} tick={{ fill: 'var(--color-muted)', fontSize: 13 }} minTickGap={48} />
            <YAxis allowDecimals={false} tickLine={false} axisLine={false} tick={{ fill: 'var(--color-muted)', fontSize: 13 }} />
            <Tooltip cursor={{ fill: 'var(--color-plate)' }} labelFormatter={(v) => label(String(v))} isAnimationActive={false}
              itemStyle={{ color: 'var(--color-ink)' }} contentStyle={{ borderColor: 'var(--color-line)', borderRadius: 6 }} />
            {SERIES.map((s) => (
              <Bar key={s.key} dataKey={s.key} name={s.label} stackId="jobs" fill={s.color} maxBarSize={24} stroke="var(--color-panel)" strokeWidth={1}
                radius={s.key === 'failed' ? [4, 4, 0, 0] : 0} isAnimationActive={false} />
            ))}
          </BarChart>
        </ResponsiveContainer>
      )}
    </section>
  )
}
