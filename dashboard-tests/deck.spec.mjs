import { readFileSync } from 'node:fs';
import { test as base, expect } from '@playwright/test';
import { serveDeck } from './fixture.mjs';

const test = base.extend({
  deck: async ({ page }, use) => {
    const deck = await serveDeck();
    const errors = [];
    page.on('pageerror', error => errors.push(error.message));
    await page.route('**/*', route => {
      const url = new URL(route.request().url());
      if (url.origin === deck.origin) return route.continue();
      errors.push('External request to ' + url.origin);
      return route.abort();
    });
    try {
      await page.goto(deck.origin + '/?token=fixture');
      await expect.poll(() => deck.streams.size).toBe(1);
      await use(deck);
      expect(errors).toEqual([]);
    } finally {
      deck.close();
    }
  },
});

test.use({
  viewport: { width: 1440, height: 900 },
  launchOptions: { executablePath: process.env.CHROMIUM_PATH },
});

const button = (page, name) => page.getByRole('button', { name, exact: true });
const textbox = (page, name) => page.getByRole('textbox', { name, exact: true });

test('dropped streams reconnect once and render tokens, actions and interventions once', async ({ page, deck }) => {
  await button(page, 'Activity').click();
  for (let count = 2; count <= 3; count++) {
    deck.disconnect();
    await expect.poll(() => deck.connections, { timeout: 8000 }).toBe(count);
  }

  deck.emit('llm_request', { message_count: '1' });
  deck.emit('llm_token', { text: 'Stone' });
  deck.emit('llm_token', { text: 'work' });
  await expect(page.getByText('Stonework', { exact: true })).toBeVisible();
  deck.emit('llm_response', { finish_reason: 'stop' });
  deck.emit('tool_call', { tool_call_id: 'a', tool_name: 'collectBlock', arguments: '{"block":"stone"}' });
  deck.emit('tool_result', { tool_call_id: 'a', tool_name: 'collectBlock', result: 'Collected one stone.' });
  await expect(page.getByText('collectBlock', { exact: true })).toBeVisible();

  await expect(page.getByText('Collected one stone.', { exact: true })).toBeVisible();
  await expect(page.getByText('Stonework', { exact: true })).toHaveCount(0);
  deck.pause('first');
  const skip = button(page, 'Skip');
  await expect(skip).toBeVisible();
  deck.resolve('RESUME');
  await expect(skip).toHaveCount(0);
  deck.pause('second');
  await skip.click();
  await expect(skip).toHaveCount(0);
  expect(deck.posts.map(p => p.path)).toEqual(['/api/brain/skip']);
  expect(deck.status.intervention).toBeUndefined();
  expect(deck.peak).toBe(1);
  expect(deck.connections).toBe(3);

  await page.reload();
  await button(page, 'Activity').click();
  await expect(page.getByText('collectBlock', { exact: true })).toBeVisible();
  await expect(skip).toHaveCount(0);
});

test('a failed plan stays editable and retry sends the prompt once', async ({ page, deck }) => {
  deck.reply = null;
  const input = textbox(page, 'Message');
  await input.fill('Which wood?');
  await button(page, 'Discuss').click();
  await expect(button(page, 'Retry')).toBeVisible();
  await expect(input).toHaveValue('Which wood?');
  deck.reply = 'Oak.';
  await button(page, 'Retry').click();
  await expect(page.getByText(deck.reply, { exact: true })).toBeVisible();
  expect(deck.posts).toEqual(Array(2).fill({
    path: '/api/plan', body: { messages: [{ role: 'user', content: 'Which wood?' }] },
  }));
});

test('a reviewed goal goes to the coordinator and controls stay independent of chat', async ({ page, deck }) => {
  const item = page.getByText('Oak Log', { exact: true });
  await expect(item).toBeVisible();
  await expect(page.getByText('×12', { exact: true })).toBeVisible();
  await button(page, 'Inventory').click();
  await expect(item).toBeHidden();
  await button(page, 'Inventory').click();
  await expect(item).toBeVisible();
  const objective = 'Collect four oak logs';
  await textbox(page, 'Message').fill(objective);
  await button(page, 'Review goal').click();
  await button(page, 'Run goal').click();
  await expect(textbox(page, 'Message')).toBeEmpty();
  await button(page, 'Pause').click();
  await button(page, 'Resume').click();
  await expect(button(page, 'Pause')).toBeVisible();
  await button(page, 'Stop').click();
  await expect.poll(() => deck.posts.map(p => p.path)).toEqual([
    '/api/operator', '/api/brain/pause', '/api/brain/unpause', '/api/stop',
  ]);
  expect(deck.posts[0].body).toEqual({ message: objective });
});

test('a resolution during a disconnect clears the prompt and replay overlaps live history only once', async ({ page, deck }) => {
  await button(page, 'Activity').click();
  deck.pause('offline');
  await expect(button(page, 'Skip')).toBeVisible();
  deck.disconnect();
  await expect.poll(() => deck.streams.size).toBe(0);
  await expect(button(page, 'Skip')).toBeDisabled();
  deck.resolve('SKIP');
  deck.emit('response_text', { content: 'Waiting at the village.' });
  // The next event appears in the history response and on the new live stream.
  await page.route('**/api/brain/history*', route => {
    deck.emit('response_text', { content: 'The cart is empty.' });
    return route.continue();
  }, { times: 1 });
  await expect(page.getByText('The cart is empty.', { exact: true })).toBeVisible({ timeout: 8000 });
  await expect(page.getByText('Waiting at the village.', { exact: true })).toBeVisible();
  await expect(button(page, 'Skip')).toHaveCount(0);
});

test('settings edits can be applied and reopened without contacting a model', async ({ page, deck }) => {
  await button(page, 'Toggle navigation').click();
  await button(page, 'Settings').click();
  const dialog = page.getByRole('dialog', { name: 'Settings' });
  const model = dialog.getByPlaceholder('model id').first();
  await expect(model).toHaveValue('test-model');
  await model.fill('alternate-model');
  const save = button(page, /save & apply/i);
  await save.click();
  await expect(save).toBeDisabled();
  await page.keyboard.press('Escape');
  await expect(dialog).toHaveCount(0);
  await button(page, 'Toggle navigation').click();
  await button(page, 'Settings').click();
  await expect(model).toHaveValue('alternate-model');
  expect(deck.posts.map(p => p.path)).toEqual(['/api/settings']);
});

test('Stop stays available while the stream is reconnecting', async ({ page, deck }) => {
  deck.disconnect();
  await expect(page.getByText('Reconnecting')).toBeVisible();
  await button(page, 'Stop').click();
  await expect.poll(() => deck.posts.map(post => post.path)).toEqual(['/api/stop']);
});

test('hidden Brain tokens never evict tasks and blocked actions are identified', async ({ page, deck }) => {
  await button(page, 'Activity').click();
  deck.emit('dashboard_directive', { objective: 'Find iron.' });
  await expect(page.getByText('Find iron.')).toBeVisible();
  for (let i = 0; i < 510; i++) deck.emit('brain_token', { text: 'hidden' });
  deck.emit('tool_call', { tool_call_id: 'a', tool_name: 'mine', arguments: '{}' });
  deck.emit('tool_result', { tool_call_id: 'a', tool_name: 'mine', status: 'blocked', result: 'No pickaxe' });
  await expect(page.getByText('blocked', { exact: true })).toBeVisible();
  await expect(page.getByText('Find iron.')).toBeVisible();
  await expect(page.getByText('hidden')).toHaveCount(0);
});

test('cancelling a plan only targets the pending request and keeps its draft', async ({ page, deck }) => {
  let finish;
  deck.reply = new Promise(resolve => { finish = resolve; });
  const input = textbox(page, 'Message');
  await input.fill('Which route is shorter?');
  await button(page, 'Discuss').click();
  await expect.poll(() => deck.requestId).toBeTruthy();
  await button(page, 'Cancel request').click();
  await expect.poll(() => deck.cancelled).toBe(deck.requestId);
  finish('Take the river.');
  await expect(input).toHaveValue('Which route is shorter?');
  await expect(page.getByText('Take the river.')).toHaveCount(0);
  expect(deck.posts.map(post => post.path)).toEqual(['/api/plan', '/api/plan/cancel']);
});

test('one saved discussion shares only the reviewed goal with the player', async ({ page, deck }) => {
  const prompt = 'Plan a cabin. My private notes stay here.';
  const reply = deck.reply;
  const input = textbox(page, 'Message');
  await input.fill(prompt);
  await input.press('Enter');
  await expect(page.getByText(reply, { exact: true })).toBeVisible();
  expect(deck.posts.map(p => p.path)).toEqual(['/api/plan']);
  await page.reload();
  await expect(page.getByText(reply, { exact: true })).toBeVisible();
  deck.reply = 'Start with the roof.';
  await input.fill('Which part first?');
  await button(page, 'Discuss').click();
  await expect(page.getByText(deck.reply, { exact: true })).toBeVisible();
  expect(deck.posts[1].body.messages).toEqual([
    { role: 'user', content: prompt }, { role: 'assistant', content: reply },
    { role: 'user', content: 'Which part first?' },
  ]);
  await input.fill('Next question');
  await page.locator('.plan-reply').last().getByRole('button', { name: 'Review goal' }).click();
  const goal = textbox(page, 'Goal');
  await expect(goal).toHaveValue(deck.reply);
  const message = 'Build a spruce roof over the door.';
  await goal.fill(message);
  deck.pause('before-handoff');
  await expect(button(page, 'Run goal')).toBeDisabled();
  await expect(page.getByRole('dialog')).toContainText('pending action');
  deck.resolve('SKIP');
  await button(page, 'Run goal').click();
  await expect(page.getByText('Goal accepted for planning.')).toBeVisible();
  await expect(input).toHaveValue('Next question');
  expect(deck.posts.slice(2)).toEqual([{ path: '/api/operator', body: { message } }]);
  deck.emit('tool_call', { tool_call_id: 'a', tool_name: 'secretTool', arguments: '{}' });
  await expect(page.getByText('secretTool')).toHaveCount(0);
  await button(page, 'Activity').click();
  await expect(page.getByText('secretTool')).toBeVisible();
  await button(page, 'Conversation').click();
  await expect(input).toHaveValue('Next question');
  await input.fill('Remember the door?');
  await button(page, 'Discuss').click();
  await expect.poll(() => deck.posts.length).toBe(4);
  expect(deck.posts.at(-1).body.messages.at(-2)).toEqual({ role: 'assistant', content: 'Goal accepted for planning.' });
});

test('world changes isolate drafts and reject stale goal submissions', async ({ page, deck }) => {
  const input = textbox(page, 'Message');
  await input.fill('Private in world A');
  await button(page, 'Review goal').click();
  deck.status.operatorScope = 'world-b';
  await button(page, 'Run goal').click();
  await expect.poll(() => deck.posts.length).toBe(1);
  expect(deck.status.goal).toBeUndefined();
  await page.reload();
  await expect(input).toBeEnabled();
  await expect(input).toBeEmpty();
  await input.fill('Private in world B');
  await button(page, 'Discuss').click();
  await expect(page.getByText(deck.reply, { exact: true })).toBeVisible();
  expect(deck.posts.at(-1).body.messages).toEqual([{ role: 'user', content: 'Private in world B' }]);
  deck.status.operatorScope = 'world-a';
  await page.reload();
  await expect(input).toHaveValue('Private in world A');
  await expect(page.getByText(deck.reply, { exact: true })).toHaveCount(0);
});

test('progress and worker refresh leave the saved conversation alone', async ({ page, deck }) => {
  deck.status.objective = 'Smelt three iron ingots';
  deck.goals.push({ id: 'a', status: 'ACTIVE', description: 'Reach the Nether', lastProgress: 'Found iron',
    subGoals: [{ id:'s', status:'COMPLETED', description:'Mine iron' }, { id:'t', status:'ACTIVE', description:'Craft a bucket' }] });
  await page.reload();
  const progress = page.getByRole('region', { name: 'Current work' });
  await expect(progress).toContainText('Reach the Nether');
  await expect(progress).toContainText('Smelt three iron ingots');
  await expect(progress).toContainText('1 / 2 done');
  await expect(progress).toContainText('Found iron');
  await textbox(page, 'Message').fill('How do we get there?');
  await button(page, 'Discuss').click();
  await expect(page.getByText(deck.reply, { exact: true })).toBeVisible();
  await button(page, 'Toggle navigation').click();
  await button(page, 'Session').click();
  await button(page, 'Refresh worker').click();
  await expect(page.getByText('Refresh scheduled.')).toBeVisible();
  await expect(page.getByText(deck.reply, { exact: true })).toBeVisible();
  expect(deck.posts.at(-1)).toEqual({ path: '/api/worker/refresh', body: {} });
  await button(page, 'Clear conversation').click();
  await button(page, 'Delete permanently').click();
  await page.reload();
  await expect(progress).toContainText('Found iron');
  await expect(page.getByText(deck.reply, { exact: true })).toHaveCount(0);
  expect(deck.posts.map(p => p.path)).toEqual(['/api/plan', '/api/worker/refresh']);
});

test('old browser plans stay accessible but are excluded from discussion', async ({ page, deck }) => {
  await page.evaluate(() => localStorage.setItem('mindcraft.plans.v1:"Birch":abc', JSON.stringify({
    id: 'abc', title: 'Bridge', draft: 'Original draft',
    messages: [{ role: 'user', content: 'A new bridge' }, { role: 'assistant', content: 'Use granite' }],
  })));
  await page.reload();
  await button(page, 'Toggle navigation').click();
  await page.getByText('Earlier plans').click();
  await button(page, 'Bridge').click();
  await expect(page.getByText('Use granite')).toBeVisible();
  await expect(page.getByText('Original draft')).toBeVisible();
  await button(page, 'Conversation').click();
  await textbox(page, 'Message').fill('How do we make glass?');
  await button(page, 'Discuss').click();
  await expect(page.getByText(deck.reply, { exact: true })).toBeVisible();
  expect(deck.posts[0].body.messages).toEqual([{ role: 'user', content: 'How do we make glass?' }]);
});

test('phone layout keeps the conversation and active controls within reach', async ({ page, deck }) => {
  await page.setViewportSize({ width: 375, height: 720 });
  deck.status.goal = 'Long goal '.repeat(60);
  await page.reload();
  const input = textbox(page, 'Message');
  await expect(input).toBeInViewport();
  await input.fill('How do we gather wood?');
  deck.reply = 'Oak. '.repeat(80) + 'x'.repeat(120);
  await button(page, 'Discuss').click();
  await expect(page.locator('.plan-reply')).toContainText('Oak.');
  await expect(input).toBeInViewport();
  await expect(button(page, 'Stop')).toBeInViewport();
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(375);
  await button(page, 'Toggle navigation').click();
  await button(page, 'Player').click();
  await expect(page.getByText('Oak Log')).toBeInViewport();
});

test('goal review protects a running goal and keeps oversized messages editable', async ({ page, deck }) => {
  deck.status.goal = 'Gather stone';
  deck.status.planning = true;
  await page.reload();
  await expect(page.getByText('Planning', { exact: true })).toBeVisible();
  const draft = 'A'.repeat(4001);
  await textbox(page, 'Message').fill(draft);
  await button(page, 'Review goal').click();
  const dialog = page.getByRole('dialog');
  await expect(dialog).toContainText('current goal will pause');
  await expect(dialog).toContainText('4000');
  await expect(button(page, 'Run goal')).toBeDisabled();
  await textbox(page, 'Goal').fill('Gather stone');
  await expect(dialog).not.toContainText('current goal will pause');
  await expect(button(page, 'Run goal')).toBeEnabled();
  await button(page, 'Cancel').click();
  await expect(textbox(page, 'Message')).toHaveValue(draft);
  expect(deck.posts).toHaveLength(0);
});

test('inventory exposes durability and remains usable with long item names', async ({ page, deck }) => {
  await page.route('**/api/inventory.json', route => route.fulfill({ json: [
    { slot:0, id:'wooden_axe', name:'Wooden Axe', durability:54, maxDurability:59, count:1 },
    { slot:1, id:'oak_log', name:'Oak'.repeat(48), count:64 },
  ] }));
  await page.reload();
  await expect(page.getByRole('progressbar', { name:'Durability' })).toHaveJSProperty('value', 54);
  await expect(page.getByText('×64')).toBeInViewport();
  expect(await page.locator('.inspect-body').evaluate(el => el.scrollWidth <= el.clientWidth)).toBe(true);
});

async function mapTiles(page, deck) {
  const tile = await page.evaluate(() => {
    const canvas = document.createElement('canvas');
    canvas.width = canvas.height = 512;
    const context = canvas.getContext('2d');
    context.fillStyle = '#52754d';
    context.fillRect(0, 0, 400, 512);
    return canvas.toDataURL().split(',')[1];
  });
  const calls = [];
  await page.route('**/api/world/tile?*', async route => {
    const request = route.request();
    const query = Object.fromEntries(new URL(request.url()).searchParams);
    calls.push({ query, scope: request.headers()['x-operator-scope'], auth: request.headers().authorization });
    if (deck.noTiles) return route.fulfill({ status:404 });
    return route.fulfill({ contentType:'image/png', body:Buffer.from(tile, 'base64') });
  });
  deck.status.journeyMap = true;
  await page.reload();
  if (page.viewportSize().width <= 1000) await button(page, 'Toggle navigation').click();
  await button(page, 'World').click();
  return calls;
}

test('world map uses scoped private tiles, signed regions, pan, zoom and live follow', async ({ page, deck }) => {
  deck.status.position = { x:-256.1, y:64, z:768.5 };
  deck.status.dimension = 'minecraft:the_end';
  const calls = await mapTiles(page, deck);
  const viewport = page.getByRole('region', { name:/World map/ });
  await expect(viewport.locator('img')).toHaveCount(1);
  expect(calls).toEqual([{ query:{ x:'-1', z:'1', dimension:'minecraft:the_end' }, scope:'world-a', auth:'Bearer fixture' }]);
  await expect(page.getByText('X -257', { exact:true })).toBeVisible();
  await expect(page.getByText('Z 768', { exact:true })).toBeVisible();
  await button(page, 'Zoom in').click();
  await expect(page.getByText('8 blocks')).toBeVisible();
  await viewport.press('ArrowRight');
  await expect(page.getByText('X -247', { exact:true })).toBeVisible();
  const bounds = await viewport.boundingBox();
  await page.mouse.move(bounds.x + 100, bounds.y + 100);
  await page.mouse.down();
  await page.mouse.move(bounds.x + 100, bounds.y + 180);
  await page.mouse.up();
  await expect(page.getByText('Z 758', { exact:true })).toBeVisible();
  await button(page, 'Follow player').click();
  await expect(page.getByText('X -257', { exact:true })).toBeVisible();
  deck.status.position.x = -512.5;
  deck.emit('resumed', {});
  await expect(page.getByText('X -513', { exact:true })).toBeVisible();
  await expect(viewport.locator('img')).toHaveCount(2);
  expect(calls.at(-1).query.x).toBe('-2');
  const player = page.getByRole('img', { name:'Player Birch' });
  const marker = await player.boundingBox();
  expect(marker.x + marker.width / 2).toBeCloseTo(bounds.x + bounds.width / 2, 0);
  await expect(page.getByRole('group', {name:'World view'}).getByRole('button')).toHaveText(['BlueMap','JourneyMap']);
  await expect(button(page, 'BlueMap')).toBeDisabled();
});

test('world switches discard old tiles and a missing map can be retried without loading a camera', async ({ page, deck }) => {
  const legacy = [];
  page.on('request', request => {
    if (/\/api\/(vision\/|world\/(surface|volume))/.test(request.url())) legacy.push(request.url());
  });
  const calls = await mapTiles(page, deck);
  const viewport = page.getByRole('region', { name:/World map/ });
  await expect(viewport.locator('img')).toHaveCount(1);
  const firstUrl = await viewport.locator('img').getAttribute('src');
  deck.status.operatorScope = 'world-b';
  deck.status.dimension = 'the_nether';
  deck.emit('resumed', {});
  await expect.poll(() => calls.at(-1).scope).toEqual('world-b');
  expect(calls.at(-1).query.dimension).toBe('the_nether');
  await expect(viewport.locator('img')).toHaveCount(1);
  expect(await viewport.locator('img').getAttribute('src')).not.toEqual(firstUrl);
  deck.noTiles = true;
  deck.status.dimension = 'the_end';
  deck.emit('resumed', {});
  await expect(page.getByText(/No map tiles available/)).toBeVisible();
  await expect(page.getByText('Waiting for terrain')).toBeVisible();
  deck.noTiles = false;
  await button(page, 'JourneyMap').click();
  await expect(viewport.locator('img')).toHaveCount(1);
  deck.status.journeyMap = false;
  deck.emit('resumed', {});
  await expect(button(page, 'JourneyMap')).toBeDisabled();
  await expect(page.getByText('No map available')).toBeVisible();
  expect(legacy).toEqual([]);
});

test('the mobile world map limits loaded regions and fits the available screen', async ({ page, deck }) => {
  await page.setViewportSize({ width:375, height:720 });
  deck.status.position = { x:0, y:70, z:0 };
  const calls = await mapTiles(page, deck);
  const viewport = page.getByRole('region', { name:/World map/ });
  await expect(viewport.locator('img')).toHaveCount(4);
  await expect(button(page, 'Follow player')).toBeInViewport();
  for (let n = 0; n < 3; n++) await button(page, 'Zoom out').click();
  await expect(button(page, 'Zoom out')).toBeDisabled();
  const bounds = await viewport.boundingBox();
  const visible = 4 * Math.ceil(bounds.height / 512) * Math.ceil(bounds.width / 512);
  await expect(viewport.locator('img')).toHaveCount(visible);
  expect(calls).toHaveLength(visible);
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(375);
});

test('clearing a first pending discussion in another tab prevents its reply from restoring it', async ({ page, deck }) => {
  const other = await page.context().newPage();
  await other.goto(page.url());
  let finish;
  deck.reply = new Promise(resolve => { finish = resolve; });
  const question = 'Private plan for the first day';
  await textbox(page, 'Message').fill(question);
  await button(page, 'Discuss').click();
  await expect.poll(() => deck.requestId).toBeTruthy();
  await expect(textbox(other, 'Message')).toHaveValue(question);
  await button(other, 'Clear conversation').click();
  await button(other, 'Delete permanently').click();
  await expect(textbox(other, 'Message')).toBeEmpty();
  finish('Old reply');
  await expect(button(page, 'Discuss')).toBeVisible();
  await expect(page.getByText(question)).toHaveCount(0);
  await other.reload();
  await expect(textbox(other, 'Message')).toBeEnabled();
  await expect(other.getByText('Old reply')).toHaveCount(0);
  await expect(other.getByText(question)).toHaveCount(0);
});

test('accepting a reviewed goal preserves a newer draft from another tab', async ({ page, deck }) => {
  const other = await page.context().newPage();
  await other.goto(page.url());
  const first = 'Build a safe house';
  const next = 'Look for a village';
  await textbox(page, 'Message').fill(first);
  await button(page, 'Review goal').click();
  await expect(textbox(other, 'Message')).toHaveValue(first);
  await textbox(other, 'Message').fill(next);
  await expect(page.locator('.plan-composer textarea')).toHaveValue(next);
  await expect(textbox(page, 'Goal')).toHaveValue(first);
  await button(page, 'Run goal').click();
  await expect(page.getByText('Goal accepted for planning.')).toBeVisible();
  expect(deck.posts).toEqual([{ path:'/api/operator', body:{ message:first } }]);
  await expect(textbox(page, 'Message')).toHaveValue(next);
  await other.reload();
  await expect(textbox(other, 'Message')).toHaveValue(next);
});

test('typing before a storage event preserves latest messages and respects deletion', async ({ page, deck }) => {
  const box = textbox(page, 'Message');
  await box.fill('First draft');
  // Simulate another tab writing before this tab receives its queued storage event.
  const key = await page.evaluate(() => {
    const key = Object.keys(localStorage).find(k => k.endsWith(':operator'));
    const record = JSON.parse(localStorage.getItem(key));
    record.revision = 'newer';
    record.messages = [{ role: 'user', content: 'New goal' }, { role: 'assistant', content: 'Confirmed' }];
    localStorage.setItem(key, JSON.stringify(record));
    return key;
  });
  await box.fill('Second draft');
  await expect(page.getByText('Confirmed', { exact: true })).toBeVisible();
  await page.evaluate(key => localStorage.removeItem(key), key);
  await box.fill('Third draft');
  await expect(page.getByText('Confirmed', { exact: true })).toHaveCount(0);
  await page.reload();
  await expect(box).toHaveValue('Third draft');
  await expect(page.getByText('Confirmed', { exact: true })).toHaveCount(0);
});

test('a new build reloads the connected deck once after review and restores the map and draft', async ({ page, deck }) => {
  deck.status.commit = '123abcd111';
  await mapTiles(page, deck);
  await button(page, 'Toggle navigation').click();
  await expect(page.getByText('Build 123abcd')).toBeVisible();
  await page.keyboard.press('Escape');
  await textbox(page, 'Message').fill('Finish the dock');
  await button(page, 'Review goal').click();
  await textbox(page, 'Goal').fill('Unsaved edit');
  const before = deck.connections;
  deck.status.commit = '765fedc222';
  deck.status.action = 'building';
  const refresh = page.waitForResponse(r => r.url().endsWith('/api/status'));
  await refresh;
  await expect(textbox(page, 'Goal')).toHaveValue('Unsaved edit');
  await button(page, 'Cancel').click();
  await expect.poll(() => deck.connections, { timeout: 10000 }).toBe(before + 1);
  await button(page, 'Toggle navigation').click();
  await expect(page.getByText('Build 765fedc')).toBeVisible();
  await page.keyboard.press('Escape');
  await expect(textbox(page, 'Message')).toHaveValue('Finish the dock');
  await expect(page.getByRole('region', { name:/World map/ })).toBeVisible();
  expect(deck.connections).toBe(before + 1);
  expect(deck.posts).toEqual([]);
});

test('switching servers replaces progress and goal warnings with the status snapshot', async ({ page, deck }) => {
  deck.goals = [{ id:'a', status:'ACTIVE', description:'Mine stone', lastProgress:'Found a cave' }];
  await page.reload();
  const work = page.getByRole('region', { name:'Current work' });
  await expect(work).toContainText('Found a cave');
  await page.route('**/api/goals', route => route.abort());
  deck.status.operatorScope = 'world-b';
  deck.goals = [{ id:'b', status:'ACTIVE', description:'Build shelter' }];
  await expect(work).toContainText('Build shelter', { timeout:8000 });
  await expect(work).not.toContainText('Found a cave');
  await textbox(page, 'Message').fill('Mine stone');
  await button(page, 'Review goal').click();
  await expect(page.getByRole('dialog')).toContainText('current goal will pause');
  expect(deck.posts).toHaveLength(0);
});

test('BlueMap follows on the local map without resetting the camera and leaves on a dimension change', async ({ page, deck }) => {
  const requests = [];
  await page.route('http://127.0.0.1:8100/**', route => {
    requests.push(route.request().headers());
    return route.fulfill({ contentType:'text/html', body:`<script>
      const controls = {
        data: {}, mouseZoom:{deltaZoom:0},
        followPlayerMarker(marker) { this.data.followingPlayer = marker.data },
        stopFollowingPlayerMarker() { this.data.followingPlayer = null },
      };
      const map = { data:{id:'woods', flatView:true, perspectiveView:true}, hiresTileManager:{tiles:new Map()},
        lowresTileManager:[{tiles:new Map([[0,{loaded:true}]])}] };
      window.bluemap = {
        appState:{controls:{state:'perspective'}, menu:{isOpen:false, reOpenPage() { this.isOpen = true }}},
        mapViewer:{ map, controlsManager:{controls, rotation:0.6}, data:{uniforms:{sunlightStrength:{value:1}}}, redraw() {} },
        setFlatView() { this.appState.controls.state = 'flat'; controls.stopFollowingPlayerMarker() },
        setPerspectiveView() { this.appState.controls.state = 'perspective' },
        playerMarkerManager:{
          marker:{data:{playerUuid:'player-a'}},
          getPlayerMarker(playerUuid) { return this.marker?.data.playerUuid === playerUuid ? this.marker : null },
        },
        async switchMap(id) { map.data.id = id },
      };
      ${readFileSync(new URL('../dashboard/mindcraft.js', import.meta.url), 'utf8')}
    </script>` });
  });
  deck.status.blueMap = { id:'woods', player:'player-a' };
  await mapTiles(page, deck);
  await expect(button(page, 'Following')).toBeVisible();
  expect(requests).toHaveLength(1);
  expect(requests[0].authorization).toBeUndefined();
  expect(requests[0].referer).toBeUndefined();
  const map = page.locator('iframe[title="BlueMap 3D"]');
  const src = await map.getAttribute('src');
  expect(src).toContain('#woods:216:74:-129:');
  expect(src).toMatch(/:perspective$/);
  const frame = page.frames().find(frame => frame.url().startsWith('http://127.0.0.1:8100/'));
  await button(page, 'Zoom in').click();
  await expect.poll(() => frame.evaluate(() => window.bluemap.mapViewer.controlsManager.controls.mouseZoom.deltaZoom)).toBeLessThan(0);
  await button(page, 'Face north').click();
  await expect.poll(() => frame.evaluate(() => window.bluemap.mapViewer.controlsManager.rotation)).toBe(0);
  await button(page, 'Top-down view').click();
  await button(page, 'Perspective view').click();
  await expect(button(page, 'Following')).toBeVisible();
  await button(page, 'Night lighting').click();
  await button(page, 'Day lighting').click();
  await button(page, 'BlueMap menu').click();
  await expect(button(page, 'Zoom in')).toHaveCount(0);
  await frame.evaluate(() => { window.bluemap.appState.menu.isOpen = false });
  await frame.evaluate(() => window.bluemap.mapViewer.map.lowresTileManager[0].tiles.clear());
  await button(page, 'Following').click();
  await button(page, 'Follow player').click();
  await expect(button(page, 'Following')).toBeVisible();
  await frame.evaluate(() => { window.bluemap.playerMarkerManager.marker = null });
  await expect(button(page, 'Follow player')).toBeVisible();
  await frame.evaluate(() => { window.bluemap.playerMarkerManager.marker = {data:{playerUuid:'player-a', x:90}} });
  await expect(button(page, 'Following')).toBeVisible();
  expect(await frame.evaluate(() => window.bluemap.mapViewer.controlsManager.controls.data.followingPlayer.x)).toBe(90);
  await frame.evaluate(() => window.bluemap.switchMap('elsewhere'));
  await button(page, 'Follow player').click();
  await expect(button(page, 'Following')).toBeVisible();
  expect(await frame.evaluate(() => window.bluemap.mapViewer.map.data.id)).toBe('woods');
  deck.status.position.x = 456;
  deck.emit('resumed', {});
  await expect(page.getByText('X 456', { exact:true })).toBeVisible();
  await expect(map).toHaveAttribute('src', src);
  expect(requests).toHaveLength(1);
  deck.status.dimension = 'the_end';
  delete deck.status.blueMap;
  deck.emit('resumed', {});
  await expect(map).toHaveCount(0);
  await expect(button(page, 'JourneyMap')).toHaveAttribute('aria-pressed', 'true');
});

test('a hole at the followed tile temporarily uses covered JourneyMap terrain and keeps the camera', async ({ page, deck }) => {
  await page.route('http://127.0.0.1:8100/**', route => route.fulfill({ contentType:'text/html', body:`<script>
    const controls = {
      data: {}, followPlayerMarker(marker) { this.data.followingPlayer = marker.data },
      stopFollowingPlayerMarker() { this.data.followingPlayer = null },
    };
    const marker = {data:{playerUuid:'player-a'}};
    window.center = {x:6, z:-5, loaded:false};
    const map = { data:{id:'woods'}, hiresTileManager:{
      centerTile:{x:6, y:-5}, viewDistanceX:3, viewDistanceZ:3,
      tiles:new Map([[0,{x:6,z:-4,loaded:true}],[1,window.center]])
    }, lowresTileManager:[{tiles:new Map([[0,{loaded:true}]])}] };
    window.bluemap = {
      appState:{controls:{state:'perspective'}, menu:{isOpen:false}},
      mapViewer:{ map, controlsManager:{controls, rotation:0.6}, data:{uniforms:{sunlightStrength:{value:1}}} },
      playerMarkerManager:{ getPlayerMarker() { return marker } },
    };
    ${readFileSync(new URL('../dashboard/mindcraft.js', import.meta.url), 'utf8')}
  </script>` }));
  deck.status.blueMap = { id:'woods', player:'player-a' };
  const calls = await mapTiles(page, deck);
  await expect(page.getByText(/Showing JourneyMap/)).toBeVisible({timeout:8000});
  expect(calls[0].scope).toBe('world-a');
  const frame = page.frames().find(frame => frame.url().startsWith('http://127.0.0.1:8100/'));
  await expect(button(page, 'JourneyMap')).toHaveAttribute('aria-pressed', 'true');
  await frame.evaluate(() => { window.center.loaded = true });
  await expect(button(page, 'Following')).toBeVisible();
  expect(frame.isDetached()).toBe(false);
  // The same JourneyMap region has transparent pixels beyond x=400.
  deck.status.position.x = 462;
  deck.emit('resumed', {});
  await frame.evaluate(() => { window.center.loaded = false });
  await expect(page.getByText(/rendering terrain near/)).toBeVisible({timeout:8000});
  await expect(button(page, 'BlueMap')).toHaveAttribute('aria-pressed', 'true');
  deck.status.position.x = 220;
  deck.emit('resumed', {});
  await expect(page.getByText(/Showing JourneyMap/)).toBeVisible();
  await button(page, 'BlueMap').click();
  await expect(button(page, 'Following')).toBeVisible();
  await expect(page.getByText(/rendering terrain near/)).toBeVisible();
  await button(page, 'Following').click();
  await expect(page.getByText(/rendering terrain near/)).toHaveCount(0);
});

test('an empty local BlueMap frame falls back to JourneyMap and can be retried', async ({ page, deck }) => {
  await page.clock.install();
  await page.route('http://127.0.0.1:8100/**', route => route.fulfill({ contentType:'text/html', body:'No map' }));
  deck.status.blueMap = { id:'woods', player:'player-a' };
  await mapTiles(page, deck);
  await expect(page.getByText(/Loading 3D terrain/)).toBeVisible();
  await page.evaluate(() => window.postMessage({type:'mindcraft:ready', id:'woods', following:true}, location.origin));
  await page.clock.fastForward(16000);
  await expect(button(page, 'JourneyMap')).toHaveAttribute('aria-pressed', 'true');
  await expect(page.getByText(/did not render/)).toBeVisible();
  await button(page, 'BlueMap').click();
  await expect(page.getByText(/Loading 3D terrain/)).toBeVisible();
});

test('server BlueMap links are opt-in, scoped, removable and receive no private camera or token', async ({ page, deck }) => {
  const requests = [];
  await page.route('https://maps.example.org/**', route => {
    requests.push(route.request().headers());
    return route.fulfill({ contentType:'text/html', body:'Published server map' });
  });
  deck.status.multiplayer = true;
  await mapTiles(page, deck);
  await button(page, 'Link BlueMap').click();
  const input = textbox(page, 'BlueMap URL');
  for (const bad of ['http://maps.example.org/#world', 'https://127.0.0.1/#world', 'https://maps.example.org/?token=test#world',
    'https://user@maps.example.org/#world', 'javascript:alert(1)', 'https://maps.example.org/']) {
    await input.fill(bad);
    await button(page, 'Save link').click();
    await expect(input).toHaveAttribute('aria-invalid', 'true');
  }
  expect(requests).toHaveLength(0);
  await input.fill('https://maps.example.org/view/#town:-45:77:232:12:0:0:0:1:flat');
  await button(page, 'Save link').click();
  const map = page.locator('iframe[title="BlueMap 3D"]');
  await expect(map).toHaveAttribute('src', 'https://maps.example.org/view/#town');
  // The anonymous compatibility check and the original embedded site.
  await expect.poll(() => requests.length).toBe(2);
  for (const headers of requests) {
    expect(headers.authorization).toBeUndefined();
    expect(headers.referer).toBeUndefined();
  }
  deck.status.dimension = 'the_end';
  deck.emit('resumed', {});
  await expect(map).toHaveCount(0);
  deck.status.operatorScope = 'world-b';
  deck.status.dimension = 'overworld';
  deck.emit('resumed', {});
  await expect(button(page, 'JourneyMap')).toHaveAttribute('aria-pressed', 'true');
  deck.status.operatorScope = 'world-a';
  deck.status.journeyMap = false;
  deck.emit('resumed', {});
  await expect(map).toBeVisible();
  await button(page, 'Edit BlueMap link').click();
  await button(page, 'Remove link').click();
  await expect(map).toHaveCount(0);
  await expect(page.getByText('No map available')).toBeVisible();
  await expect(button(page, 'Link BlueMap')).toBeEnabled();
});

test('late local map availability supersedes missing tiles but respects an explicit JourneyMap selection', async ({ page, deck }) => {
  await page.route('http://127.0.0.1:8100/**', route => route.fulfill({ contentType:'text/html', body:'Rendering' }));
  deck.noTiles = true;
  await mapTiles(page, deck);
  await expect(page.getByText(/No map tiles available/)).toBeVisible();
  deck.status.blueMap = { id:'woods', player:'player-a' };
  deck.emit('resumed', {});
  await expect(button(page, 'BlueMap')).toHaveAttribute('aria-pressed', 'true');
  await expect(page.getByText(/No map tiles available/)).toHaveCount(0);
  deck.noTiles = false;
  await button(page, 'JourneyMap').click();
  await expect(page.locator('.journey-viewport img')).toHaveCount(1);
  delete deck.status.blueMap;
  deck.emit('resumed', {});
  await expect(button(page, 'BlueMap')).toBeDisabled();
  deck.status.blueMap = { id:'woods', player:'player-a' };
  deck.emit('resumed', {});
  await expect(button(page, 'BlueMap')).toHaveAttribute('aria-pressed', 'false');
  await expect(button(page, 'JourneyMap')).toHaveAttribute('aria-pressed', 'true');
});

test('compatible server maps use the deck controls in an isolated frame with no player identity', async ({ page, deck }) => {
  const headers = { 'Access-Control-Allow-Origin':'*' };
  await page.route('https://maps.example.org/**', route => {
    const path = new URL(route.request().url()).pathname;
    if (path.endsWith('.css')) return route.fulfill({ headers, contentType:'text/css', body:'' });
    if (path.endsWith('.js')) return route.fulfill({ headers, contentType:'text/javascript', body:`
      window.commands = [];
      window.addEventListener('message', e => window.commands.push(e.data));
      window.bluemap = {
        appState:{controls:{state:'perspective'}, menu:{isOpen:false}},
        mapViewer:{
          map:{data:{id:'town',flatView:true,perspectiveView:true}, hiresTileManager:{tiles:new Map([[0,{loaded:true}]])}},
          controlsManager:{rotation:0.6,controls:{mouseZoom:{deltaZoom:0}}},
          data:{uniforms:{sunlightStrength:{value:1}}},
        },
      };
    ` });
    return route.fulfill({ headers, contentType:'text/html', body:`
      <script type="module" src="./assets/index-server.js"></script>
      <link rel="stylesheet" href="./assets/index-server.css">
      <div id="map-container"></div>
    ` });
  });
  deck.status.multiplayer = true;
  await mapTiles(page, deck);
  await button(page, 'Link BlueMap').click();
  await textbox(page, 'BlueMap URL').fill('https://maps.example.org/view/#town');
  await button(page, 'Save link').click();
  await expect(button(page, 'Face north')).toBeVisible();
  const frame = page.frames().find(frame => frame.url().startsWith('data:'));
  expect(await frame.evaluate(() => [window.origin, location.hash, document.referrer])).toEqual(['null','#town','']);
  await expect(button(page, 'Follow player')).toHaveCount(0);
  await button(page, 'Zoom in').click();
  await expect.poll(() => frame.evaluate(() => window.bluemap.mapViewer.controlsManager.controls.mouseZoom.deltaZoom)).toBeLessThan(0);
  const commands = await frame.evaluate(() => window.commands);
  for (const command of commands) expect(Object.keys(command).sort()).toEqual(['action','toolbar','type']);
  await button(page, 'JourneyMap').click();
  await expect(page.locator('iframe')).toHaveCount(0);
});

test('a lost final delivery is shown as failed without becoming an active goal', async ({ page, deck }) => {
  deck.status.failedDelivery = 'Obtain 3 diamonds';
  await page.reload();
  const work = page.getByRole('region', { name:'Current work' });
  await expect(work.getByText('Goal failed · Items lost on death')).toBeVisible();
  await expect(work.getByRole('heading', { name:'Obtain 3 diamonds' })).toBeVisible();
  await expect(work).not.toContainText('Current goal');
  deck.status.objective = 'Get to safety';
  await expect(work.getByRole('heading', { name:'Get to safety' })).toBeVisible({ timeout:8000 });
  delete deck.status.objective;
  delete deck.status.failedDelivery;
  await expect(work).toHaveCount(0, { timeout:8000 });
});

test('after death the current goal shows held gear and keeps old acquisitions in history', async ({ page, deck }) => {
  const goal = {
    id:'gear', status:'ACTIVE', description:'Obtain full enchanted diamond equipment in survival.',
    inventoryProgress:'1/9 held · 0/9 enchanted & ready',
    recentProgress:['obtain: obtain diamond_chestplate x1: SUCCESS. Inventory gains: 1 diamond_chestplate'],
    subGoals:[{ id:'chest', status:'COMPLETED', description:'Get a diamond chestplate' }],
  };
  deck.goals = [
    { id:'ore', status:'PAUSED', description:'Mine diamonds', inventoryProgress:'1/3 diamonds held' },
    goal,
  ];
  await page.reload();
  const work = page.getByRole('region', { name:'Current work' });
  await expect(work.getByText('1/9 held · 0/9 enchanted & ready')).toBeInViewport();
  await expect(work).not.toContainText('1 / 1 done');
  await textbox(page, 'Message').fill('What should we enchant first?');
  await button(page, 'Discuss').click();
  await expect(page.getByText(deck.reply)).toBeVisible();
  await expect(work.getByText('1/9 held · 0/9 enchanted & ready')).toBeInViewport();

  goal.inventoryProgress = '0/9 held · 0/9 enchanted & ready';
  goal.subGoals[0].status = 'FAILED';
  await expect(work.getByText(goal.inventoryProgress)).toBeInViewport({ timeout:8000 });
  await expect(work).not.toContainText('1/9 held');
  await expect(work).not.toContainText('Obtained');
  await button(page, 'Details').click();
  await expect(work.getByText(goal.inventoryProgress)).toBeInViewport();
  await expect(work.getByRole('heading', { name:'Activity history' })).toBeVisible();
  await expect(work.getByRole('listitem')).toHaveText('Obtained 1 diamond chestplate');
  const player = page.getByRole('complementary', { name:'Player' });
  await player.getByText('Tasks', { exact:true }).click();
  await expect(player.getByText('Failed · Get a diamond chestplate')).toBeVisible();
});

test('the goal journal collapses during discussion without losing the latest result or a draft', async ({ page, deck }) => {
  await page.setViewportSize({ width: 360, height: 640 });
  const constraints = 'Keep the spare diamonds for repairs. '.repeat(5);
  deck.goals = [{ id:'armor', status:'ACTIVE', description:'1. Craft diamond armor. ' + constraints,
    recentProgress:[
      'goToYLevel: Reached Y=-58 (was at Y=19)',
      'mine: Mined from deepslate_diamond_ore: 3 cobbled_deepslate, 3 diamond',
      'Returned to the river_bank camp',
      'obtain: obtain diamond_chestplate x1: SUCCESS. Inventory gains: 1 diamond_chestplate',
    ] }];
  await page.reload();
  const work = page.getByRole('region', { name:'Current work' });
  await expect(work.getByRole('heading', { level:1 })).toHaveText('1. Craft diamond armor.');
  await expect(work.getByRole('listitem')).toHaveText([
    'Obtained 1 diamond chestplate', 'Returned to the river_bank camp',
    'Mined 3 cobbled deepslate, 3 diamond', 'Reached Y=-58 (was at Y=19)',
  ]);
  const input = textbox(page, 'Message');
  await expect(input).toBeInViewport();
  await input.fill('Which piece next?');
  await input.press('Enter');
  await expect(page.getByText(deck.reply)).toBeVisible();
  await expect(work.getByText('Last activity · Obtained 1 diamond chestplate')).toBeInViewport();
  await expect(work.getByRole('list')).toHaveCount(0);
  await input.fill('Another question');
  await button(page, 'Details').click();
  await expect(work).toContainText(constraints.trim());
  await expect(work.getByRole('listitem')).toHaveCount(4);
  await expect(button(page, 'Stop')).toBeInViewport();
  await expect(input).toHaveValue('Another question');
  await expect(input).toBeInViewport();
  expect(deck.posts.map(p => p.path)).toEqual(['/api/plan']);
});

test('phone menu leaves the current map and draft intact on Escape', async ({ page, deck }) => {
  await page.setViewportSize({ width: 390, height: 740 });
  await mapTiles(page, deck);
  const map = page.getByRole('region', { name:/World map/ });
  await expect(map).toBeInViewport();
  const menu = button(page, 'Toggle navigation');
  await menu.click();
  await expect(button(page, 'Behavior')).toBeVisible();
  await page.keyboard.press('Escape');
  await expect(menu).toBeFocused();
  await expect(map).toBeInViewport();
  await button(page, 'Close panel').click();
  await textbox(page, 'Message').fill('Return to base');
  await menu.click();
  await button(page, 'Activity').click();
  await button(page, 'Conversation').click();
  await expect(textbox(page, 'Message')).toHaveValue('Return to base');
  expect(deck.posts).toHaveLength(0);
});

test('phone map cannot conceal a failed stop or approve an unseen tool call', async ({ page, deck }) => {
  await page.setViewportSize({ width: 375, height: 720 });
  await mapTiles(page, deck);
  await page.route('**/api/stop', route => route.fulfill({ status:503, json:{ error:'Stop failed' } }));
  await button(page, 'Stop').click();
  const alert = page.getByText('Stop failed');
  await expect(alert).toBeInViewport();
  await alert.click({ trial:true, timeout:1500 });
  deck.pause('check-map');
  await expect(button(page, 'Review')).toBeVisible();
  await expect(button(page, 'Resume')).toHaveCount(0);
  await button(page, 'Review').dblclick();
  await page.keyboard.press('Enter');
  await expect(button(page, 'Review')).toBeDisabled();
  await expect(page.getByText('Review action · craftRecipe')).toBeInViewport();
  await expect(button(page, 'Resume')).toBeVisible();
  expect(deck.posts).toHaveLength(0);
  await button(page, 'Skip').click();
  await expect.poll(() => deck.posts.map(p => p.path)).toEqual(['/api/brain/skip']);
});

test('a pause before the next call still shows the action in progress', async ({ page, deck }) => {
  deck.status.action = 'mine';
  deck.status.paused = true;
  await page.reload();
  await expect(button(page, 'Resume')).toBeVisible();
  await expect(page.getByRole('complementary', { name:'Player' })).toContainText('Mining');
});

test('resuming a pending action uses only the reviewed request ID', async ({ page, deck }) => {
  deck.pause('pending-call');
  const args = textbox(page, 'Tool arguments');
  await args.fill('{}');
  await expect(button(page, 'Resume')).toBeDisabled();
  await args.fill(deck.status.intervention.args);
  const resumed = page.waitForRequest(request => request.url().includes('/api/brain/unpause'));
  await button(page, 'Resume').click();
  expect(new URL((await resumed).url()).searchParams.get('id')).toEqual('pending-call');
  await expect.poll(() => deck.posts.map(p => p.path)).toEqual(['/api/brain/unpause']);
});
