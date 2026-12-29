const {chromium} = require('playwright')
const fs = require('node:fs')
const assert = require('node:assert/strict')
const data = JSON.parse(fs.readFileSync(0, 'utf8'))

async function oauth() {
  const host = new URL(data.origin).hostname
  const context = await chromium.launchPersistentContext(data.profile + '/test-profile', {
    headless: false,
    env: {...process.env, HOME: data.profile + '/browser-home'},
    args: [`--host-resolver-rules=MAP ${host}:443 127.0.0.1:28443`,
           '--ignore-certificate-errors-spki-list=' + data.pin]
  })
  try {
    const page = await context.newPage()
    await page.goto(data.origin + '/login')
    assert.equal(new URL(page.url()).origin, data.origin)
    const response = path => page.waitForResponse(r => {
      const url = new URL(r.url())
      return url.origin === data.origin && url.pathname === '/api/v1/auth/' + path
    }, {timeout: 180000})
    const pending = Promise.all([response('oauth/github/callback'), response('oauth/exchange')])
    pending.catch(() => {})
    await page.getByRole('button', {name: 'Continue with GitHub'}).click()
    // The dedicated persistent profile owns GitHub login, consent and any MFA.
    const [callback, exchange] = await pending
    assert.equal(callback.status(), 302)
    console.log('callback')
    assert.equal(exchange.status(), 200)
    console.log('exchange')
    await page.waitForURL(url => url.origin === data.origin && !['/login','/oauth/github/callback'].includes(url.pathname))
    await page.goto(data.origin + '/account')
    await page.getByText('Đã liên kết với @' + data.handle, {exact:true}).waitFor()
    console.log('account')
    await page.getByRole('button', {name:'Đăng xuất',exact:true}).click()
    await page.waitForURL(data.origin + '/login*')
    await page.goto(data.origin + '/account')
    await page.waitForURL(url => url.origin === data.origin && url.pathname === '/login')
    console.log('logout')
  } finally {
    await context.close()
  }
}

async function bell() {
  const browser = await chromium.launch({args: [
    '--host-resolver-rules=MAP devflow.localhost 127.0.0.1',
    '--ignore-certificate-errors-spki-list=' + data.pin
  ]})
  try {
    const page = await browser.newPage()
    const origin = 'https://devflow.localhost:28443'
    await page.goto(origin + '/login')
    await page.evaluate(auth => sessionStorage.setItem('devflow.session.v1', JSON.stringify(auth)), data.auth)
    await page.goto(origin + '/boards/' + data.board)
    for (const label of ['bell', 'reload']) {
      if (label === 'reload') await page.reload()
      await page.locator('#notification-bell-button').click()
      const item = page.locator('#notification-dropdown').getByText(data.summary,{exact:true})
      await item.first().waitFor()
      assert.equal(await item.count(), 1)
      console.log(label)
    }
  } finally {
    await browser.close()
  }
}

;(data.mode === 'oauth' ? oauth() : bell()).catch(() => {process.exitCode = 1})
