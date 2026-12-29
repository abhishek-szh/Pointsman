// Submits JOBS jobs with mixed priorities through the public API. Started by benchmark.py.
import http from 'k6/http'
import { check } from 'k6'

const jobs = Number(__ENV.JOBS)
const priorities = ['HIGH', 'NORMAL', 'LOW']

export const options = {
  scenarios: { submit: { executor: 'shared-iterations', vus: Number(__ENV.VUS || 50), iterations: jobs, maxDuration: '5m' } },
  thresholds: { checks: ['rate==1'] },
  summaryTrendStats: ['avg', 'med', 'p(95)', 'p(99)', 'max'],
}

export default function () {
  const body = JSON.stringify({ name: 'bench', taskType: 'echo', payload: { n: __ITER }, priority: priorities[__ITER % 3], queueId: __ENV.QUEUE })
  const response = http.post(`${__ENV.BASE}/api/v1/jobs`, body, { headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${__ENV.TOKEN}` } })
  check(response, { created: (r) => r.status === 201 })
}

export function handleSummary(data) {
  const duration = data.metrics.http_req_duration.values
  return { stdout: JSON.stringify({ rate: data.metrics.http_reqs.values.rate, ...duration, failed: data.metrics.checks.values.fails }) }
}
