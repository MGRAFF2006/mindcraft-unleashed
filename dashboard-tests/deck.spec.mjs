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
