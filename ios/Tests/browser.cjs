// Check the standalone HTML with real WebKit controls, without the native iOS bridge.
const { webkit } = require('playwright');
const { pathToFileURL } = require('node:url');
const path = require('node:path');
const assert = require('node:assert/strict');
const fs = require('node:fs');

async function run(browser) {
  fs.mkdirSync('web-preview', {recursive:true});
  const page = await browser.newPage({
    viewport: {width:393, height:852}, isMobile:true, hasTouch:true,
    colorScheme:'light', locale:'ru-RU', deviceScaleFactor:2
  });
  page.setDefaultTimeout(12000);
  const errors = [];
  page.on('pageerror', error => errors.push(error.message));
  await page.route(/^(https?|wss?):/, route => {
    errors.push('Unexpected request in the offline demo');
    return route.abort();
  });
  const button = name => page.getByRole('button', {name, exact:true}).first();
  const screenshot = async name => {
    await page.evaluate(async () => {
      document.activeElement?.blur();
      await document.fonts.ready;
    });
    assert.deepEqual(errors, []);
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth));
    await page.screenshot({path:'web-preview/'+name+'.png', animations:'disabled'});
    console.log('WebKit — ' + name);
  };
  const home = async () => {
    await page.goto(pathToFileURL(path.resolve('App/DeviceScanner.html')).href);
    await page.locator('#main .brand').waitFor();
    assert.equal(await page.locator('#main .brand').textContent(), 'PRIME ПНР');
    assert.equal(await page.locator('#main .pill').first().textContent(), 'Демо');
    assert.ok(await page.locator('#main .brand img').evaluate(img=>img.naturalWidth>0));
  };
  await home();
  await screenshot('home');
  await button('Таблица').click();
  assert.equal(await page.locator('#list .slot').count(), 12);
  await screenshot('table');
  await page.locator('#filters button').filter({hasText:'Без HEX'}).click();
  assert.equal(await page.locator('#list .slot').count(), 2);

  await home();
  await button('Мастер этажей').click();
  assert.equal(await page.locator('#first').inputValue(), '1');
  await screenshot('wizard');
  await button('Настроить группы и слоты').click();
  await button('Сетка').click();
  assert.equal(await page.locator('#wfGrid button').count(), 250);
  assert.ok(await page.locator('[data-slot="2"]').isDisabled());
  await page.locator('[data-slot="11"]').click();
  assert.equal(await page.locator('[data-slot="11"]').getAttribute('aria-pressed'),'true');
  await screenshot('slots');
  await button('Применить выбор').click();
  assert.match(await page.locator('#wfS0').inputValue(), /11/);

  await home();
  await button('Настройки печати').click();
  await page.selectOption('#lpSize', '70×40');
  await page.selectOption('#lpQR', 'pair');
  assert.ok(await page.locator('#lpSend').isDisabled());
  await button('Только с HEX').click();
  assert.ok(await page.locator('#lpSend').isEnabled());
  const labels = (await page.locator('#qrDetail code').allTextContents()).map(s => JSON.parse(s));
  assert.equal(labels.length, 8);
  assert.ok(labels.every(v=>v.HEX && Number.isInteger(v.dev_type) && v.dev_type>0));
  assert.deepEqual(await page.locator('#labelCanvas').evaluate(c=>[c.width,c.height]),[560,320]);
  await page.locator('#sheet').evaluate(d=>d.scrollTop=0);
  await screenshot('print');

  await page.emulateMedia({colorScheme:'dark'});
  await home();
  assert.equal(await page.locator('html').getAttribute('data-theme'), 'dark');
  await screenshot('dark');
  assert.deepEqual(errors, []);
}
(async () => {
  const browser = await webkit.launch();
  try { await run(browser); } finally { await browser.close(); }
})().catch(err=>{console.error(err); process.exitCode = 1;});
