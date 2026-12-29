// Uses the dashboard like a person would, against a running stack, and saves screenshots of every page.
//   node testing/e2e/dashboard.cjs [baseUrl] [screenshotDirectory]
// Needs Playwright with Chromium. Everything on the screenshots was produced by the jobs this script starts.
const assert = require('node:assert/strict')
const path = require('node:path')
const { chromium, devices } = require('playwright')

const base = process.argv[2] ?? 'http://localhost:8080'
const shots = process.argv[3] ?? path.join(__dirname, '../../docs/screenshots')
const email = `ada-${Date.now()}@example.com`
const password = 'a long enough passphrase'

async function main() {
  const browser = await chromium.launch()
  const context = await browser.newContext({ viewport: { width: 1440, height: 900 }, deviceScaleFactor: 2 })
  const page = await context.newPage()
  page.setDefaultTimeout(15_000)
  const problems = []
  page.on('pageerror', (e) => problems.push(`page error: ${e.message}`))
  page.on('console', (m) => m.type() === 'error' && problems.push(`console: ${m.text()}`))
  const shot = (name, p = page) => p.screenshot({ path: path.join(shots, `${name}.png`) })
  const visit = async (link, heading) => {
    await page.getByRole('navigation', { name: 'Main' }).getByRole('link', { name: link, exact: true }).click()
    await page.getByRole('heading', { level: 1, name: heading ?? link }).waitFor()
    await page.waitForLoadState('networkidle', { timeout: 3000 }).catch(() => {}) // the event stream never goes idle
  }

  // --- registration, sign-out, wrong password, sign-in
  await page.goto(base)
  await page.getByRole('heading', { name: 'Sign in' }).waitFor()
  problems.length = 0 // the refresh attempt without a cookie answers 401, which the browser logs
  await page.getByRole('button', { name: 'Create an account' }).click()
  await page.getByLabel('Your name').fill('Ada Moreau')
  await page.getByLabel('Organization').fill('Northwind Logistics')
  await page.getByLabel('Email').fill(email)
  await page.getByLabel('Password').fill(password)
  await page.getByRole('button', { name: 'Create account' }).click()
  await page.getByRole('heading', { name: 'Overview' }).waitFor()
  await page.getByRole('button', { name: 'Sign out' }).click()
  await page.getByLabel('Email').fill(email)
  await page.getByLabel('Password').fill('wrong password')
  await page.getByRole('button', { name: 'Sign in' }).click()
  await page.getByText('Email or password is wrong').waitFor()
  await shot('sign-in')
  await page.getByLabel('Password').fill(password)
  await page.getByRole('button', { name: 'Sign in' }).click()
  await page.getByRole('heading', { name: 'Overview' }).waitFor()
  problems.length = 0
  await page.reload()
  await page.getByRole('heading', { name: 'Overview' }).waitFor() // session restored from the cookie
  await page.getByText('Live', { exact: true }).waitFor()

  // --- visual editor: build, connect, validate, save, activate, run
  await visit('Workflows')
  await page.getByRole('button', { name: 'New workflow' }).click()
  const settings = page.getByRole('complementary', { name: 'Step settings' })
  await page.getByLabel('Name', { exact: true }).first().fill('Settle shipment')
  await page.getByLabel('Description').fill('Books the freight charge and checks large amounts first')
  const add = async (kind, name) => {
    await page.getByRole('button', { name: `Add ${kind}` }).click()
    await settings.getByLabel('Name').fill(name)
  }
  await add('task', 'Load shipment')
  await settings.getByLabel('Task type').selectOption('echo')
  await settings.getByLabel('Configuration').fill('{"amount": 1840.5, "currency": "EUR"}')
  await add('condition', 'Large amount?')
  await settings.getByLabel('Value to test').fill('nodes.task-1.amount')
  await settings.getByLabel('Comparison').selectOption('GT')
  await settings.getByLabel('Compare with').fill('1000')
  await settings.getByLabel('Load shipment').check()
  await add('delay', 'Cooling-off')
  await settings.getByLabel('Wait in seconds').fill('2')
  await settings.getByLabel('Large amount? (yes)').check()
  await add('task', 'Book charge')
  await settings.getByLabel('Task type').selectOption('ledger.record')
  await settings.getByLabel('Account').fill('freight')
  await settings.getByLabel('Amount', { exact: true }).fill('1840.50')
  await settings.getByLabel('Large amount? (no)').check()
  await add('task', 'Check capacity')
  await settings.getByLabel('Load shipment').check()
  await page.getByRole('button', { name: 'Check', exact: true }).click()
  await page.getByText('Choose a task type').first().waitFor() // the problem is reported for the unfinished step
  await settings.getByLabel('Task type').selectOption('compute.primes')
  await settings.getByLabel('Up to').fill('2000000')

  // The last connection is drawn with the mouse, from "Cooling-off" to "Book charge".
  await page.getByRole('button', { name: 'Arrange' }).click()
  await page.waitForTimeout(400)
  const from = await page.locator('.react-flow__node[data-id="delay-1"] .source').boundingBox()
  const to = await page.locator('.react-flow__node[data-id="task-2"] .target').boundingBox()
  await page.mouse.move(from.x + from.width / 2, from.y + from.height / 2)
  await page.mouse.down()
  await page.mouse.move(to.x + to.width / 2, to.y + to.height / 2, { steps: 12 })
  await page.mouse.up()
  await page.waitForFunction(() => document.querySelectorAll('.react-flow__edge').length === 5)

  await page.getByRole('button', { name: 'Arrange' }).click()

  await page.getByRole('link', { name: 'Queues' }).click()
  await page.getByRole('dialog').getByText('have not been saved').waitFor() // unsaved work is protected
  await page.getByRole('button', { name: 'Keep editing' }).click()
  await page.getByRole('button', { name: 'Save', exact: true }).click()
  await page.waitForURL(/workflows\/[0-9a-f-]{36}$/)
  await page.reload() // what comes back is what was stored
  await page.waitForFunction(() => document.querySelectorAll('.react-flow__edge').length === 5)
  await page.getByRole('button', { name: 'Activate', exact: true }).click()
  await page.getByRole('button', { name: 'Run', exact: true }).waitFor()
  await page.locator('.react-flow__node[data-id="condition-1"]').click()
  await shot('workflow-editor')
  const workflowId = page.url().split('/').pop()
  await page.getByRole('button', { name: 'Run', exact: true }).click()
  await page.getByRole('dialog').getByRole('button', { name: 'Run', exact: true }).click()
  await page.getByRole('heading', { name: 'Run of Settle shipment' }).waitFor()
  await page.locator('header').getByText('Succeeded').waitFor() // arrives through live updates
  await page.waitForTimeout(600)
  await shot('run-detail')

  // --- a realistic amount of work through the API, with the browser's own session
  const token = await page.evaluate(() => navigator.locks.request('pointsman-refresh', async () => (await (await fetch('/api/v1/auth/refresh', { method: 'POST' })).json()).accessToken))
  const api = async (method, url, data) => {
    const r = await context.request.fetch(`${base}/api/v1${url}`, { method, data, headers: { Authorization: `Bearer ${token}` } })
    assert.ok(r.ok(), `${method} ${url}: ${r.status()} ${await r.text()}`)
    return r.status() === 204 ? null : r.json()
  }
  const limited = await api('POST', '/queues', { name: 'carrier-api', maxDepth: 5000, maxConcurrency: 4, rateLimitPerMinute: 60, paused: false })
  const quick = await api('POST', '/retry-policies', { name: 'quick', maxAttempts: 2, initialDelayMs: 200, multiplier: 2, maxDelayMs: 1000, deadLetter: true })
  const patient = await api('POST', '/retry-policies', { name: 'patient', maxAttempts: 8, initialDelayMs: 60000, multiplier: 2, maxDelayMs: 3600000, deadLetter: true })
  const strict = await api('POST', '/retry-policies', { name: 'no-retry', maxAttempts: 1, initialDelayMs: 0, multiplier: 1, maxDelayMs: 0, deadLetter: false })
  const submit = (body) => api('POST', '/jobs', body)
  const many = (n, make) => Promise.all(Array.from({ length: n }, (_, i) => submit(make(i))))
  await many(60, (i) => ({ name: `Route plan ${i + 1}`, taskType: 'compute.primes', payload: { limit: 200000 + i * 20000 }, priority: ['HIGH', 'NORMAL', 'LOW'][i % 3] }))
  await many(3, (i) => ({ name: `Customs export ${i + 1}`, taskType: 'test.fail', payload: { failures: 5 }, retryPolicyId: quick.id }))
  await many(2, (i) => ({ name: `Label print ${i + 1}`, taskType: 'test.fail', payload: { failures: 1 }, retryPolicyId: strict.id }))
  await submit({ name: 'Invoice sync', taskType: 'test.fail', payload: { failures: 6 }, retryPolicyId: patient.id })
  await many(70, (i) => ({ name: `Carrier update ${i + 1}`, taskType: 'sleep', payload: { durationMs: 2500 }, queueId: limited.id }))
  await many(20, (i) => ({ name: `Warehouse count ${i + 1}`, taskType: 'sleep', payload: { durationMs: 20000 + i * 500 } }))
  await api('POST', '/schedules', { name: 'Nightly settlement', workflowId, cron: '30 2 * * *', timezone: 'Europe/Paris', enabled: true })
  await api('POST', '/schedules', { name: 'Refresh rates', taskType: 'compute.primes', payload: { limit: 100000 }, cron: '*/15 * * * MON-FRI', timezone: 'Europe/Paris', enabled: true })

  // --- every page shows that work
  await visit('Overview')
  await page.waitForFunction(() => [...document.querySelectorAll('a[href*="DEAD_LETTERED"] .figure')].some((e) => Number(e.textContent) >= 5))
  await page.locator('.recharts-bar-rectangle').first().waitFor()
  await shot('overview')
  await visit('Jobs')
  await page.getByLabel('Status').selectOption('RUNNING')
  await page.getByRole('row', { name: /Warehouse count|Carrier update/ }).first().waitFor()
  await shot('jobs')
  await visit('Workers')
  assert.ok((await page.getByRole('row', { name: /Online/ }).count()) >= 2)
  await shot('workers')
  await visit('Queues')
  await page.getByRole('row', { name: /carrier-api/ }).waitFor()
  await shot('queues')
  await visit('Schedules')
  await page.getByRole('row', { name: /Nightly settlement/ }).waitFor()
  await shot('schedules')
  await visit('Failures and retries')
  await page.getByRole('row', { name: /Invoice sync/ }).waitFor()
  await shot('failures')
  await visit('Dead letters')
  await page.getByRole('row', { name: /Customs export/ }).first().waitFor()
  await page.getByLabel('Select all on this page').check()
  await shot('dead-letters')
  await page.getByRole('link', { name: 'Customs export 1' }).click()
  await page.getByRole('heading', { name: 'Customs export 1' }).waitFor()
  await page.getByText('No attempts left').waitFor()
  await shot('job-detail')
  await page.getByRole('button', { name: 'Run again' }).click()
  await page.getByText('waiting to run again').waitFor()
  await visit('Members')
  await shot('members')
  await visit('Audit log')
  await page.getByText('Job replayed').first().waitFor()
  await shot('audit')
  await visit('Settings', 'Organization settings')
  await shot('settings')

  // --- phone
  const phone = await browser.newContext({ ...devices['iPhone 13'], defaultBrowserType: undefined, storageState: await context.storageState() })
  await context.close() // one refresh token, one owner
  const small = await phone.newPage()
  small.on('pageerror', (e) => problems.push(`phone: ${e.message}`))
  await small.goto(base)
  await small.getByRole('heading', { name: 'Overview' }).waitFor()
  await small.waitForTimeout(800)
  await shot('phone-overview', small)
  for (const url of ['/', '/jobs', '/workflows', `/workflows/${workflowId}`, '/workers', '/queues', '/schedules', '/failures', '/dead-letters', '/members', '/audit', '/settings']) {
    await small.goto(base + url)
    await small.getByRole('heading', { level: 1 }).waitFor()
    const overflow = await small.evaluate(() => document.documentElement.scrollWidth - window.innerWidth)
    assert.ok(overflow <= 0, `${url} is ${overflow}px wider than the phone`)
    if (url === '/jobs') {
      await small.getByRole('link', { name: /Warehouse count|Carrier update/ }).first().waitFor()
      await shot('phone-jobs', small)
    }
  }
  await browser.close()
  assert.deepEqual(problems, [])
  console.log('Dashboard test passed')
}

main().catch((e) => {
  console.error(e)
  process.exit(1)
})
