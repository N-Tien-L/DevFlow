// No screenshots, traces or page output. Only disposable lab credentials go over stdin.
const { chromium } = require('playwright')
const fs = require('node:fs')
const assert = require('node:assert/strict')

async function run() {
  const fixture = JSON.parse(fs.readFileSync(0, 'utf8'))
  const origin = 'https://devflow.localhost:' + (fixture ? '28443' : '8443')
  const browser = await chromium.launch({args: ['--host-resolver-rules=MAP devflow.localhost 127.0.0.1']})
  try {
    const page = await browser.newPage({ignoreHTTPSErrors: true})
    page.setDefaultTimeout(20000)
    const response = await page.goto(origin + '/account', {waitUntil: 'domcontentloaded'})
    assert(response.ok())
    await page.waitForURL(url => url.origin === origin && url.pathname === '/login')
    await page.locator('input[type=email]').waitFor()
    await page.locator('input[type=password]').waitFor()
    if (!fixture) return
    await page.locator('input[type=email]').fill(fixture.email)
    await page.locator('input[type=password]').fill(fixture.password)
    const login = page.waitForResponse(r => r.url() === origin + '/api/v1/auth/login' &&
      r.request().method() === 'POST')
    await page.locator('form button[type=submit]').click()
    assert.equal((await login).status(), 200)
    await page.waitForURL(url => url.origin === origin && url.pathname !== '/login')
    await page.goto(origin + '/account')
    await page.getByText(fixture.email, {exact: false}).first().waitFor()
    assert.equal(new URL(page.url()).pathname, '/account')
  } finally {
    await browser.close()
  }
}
run().catch(() => { process.exitCode = 1 })
