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
  await expect(page.getByText('collectBlock', { exact: true })).toBeVisible();
  await expect(skip).toHaveCount(0);
});

test('two plans stay separate from each other and Main until an edited handoff', async ({ page, deck }) => {
  const first = 'Plan a cabin';
  const second = 'Plan a bridge';
  const roof = deck.reply;
  const ask = async prompt => {
    await textbox(page, 'Planning message').fill(prompt);
    await button(page, 'Ask planner').click();
    await expect(page.getByText(deck.reply, { exact: true })).toBeVisible();
  };

  let finish;
  deck.reply = new Promise(resolve => { finish = resolve; });
  await button(page, 'New plan').click();
  await textbox(page, 'Planning message').fill(first);
  await button(page, 'Ask planner').click();
  await expect.poll(() => deck.posts.length).toBe(1);

  await button(page, 'New plan').click();
  await textbox(page, 'Planning message').fill(second);
  await expect(button(page, 'Ask planner')).toBeDisabled();
  finish(roof);
  await expect(button(page, first)).toBeVisible();
  await expect(textbox(page, 'Planning message')).toHaveValue(second);
  deck.reply = 'Start with the center pillar.';
  await ask(second);
  await expect(page.getByText(roof)).toHaveCount(0);
  await button(page, 'Main').click();
  await expect(page.getByText(deck.reply)).toHaveCount(0);
  await expect(page.getByText(roof)).toHaveCount(0);

  await page.reload();
  await button(page, first).click();
  await expect(page.getByText(roof)).toBeVisible();
  deck.reply = 'Use a steep gable.';
  await ask('Which shape?');
  expect(deck.posts.map(p => p.path)).toEqual(['/api/plan', '/api/plan', '/api/plan']);
  const user = content => ({ role: 'user', content });
  expect(deck.posts.map(p => p.body.messages)).toEqual([
    [user(first)],
    [user(second)],
    [user(first), { role: 'assistant', content: roof }, user('Which shape?')],
  ]);

  await button(page, 'Review handoff').last().click();
  const task = textbox(page, 'Main task');
  await expect(task).toHaveValue(deck.reply);
  const objective = 'Build only the spruce roof.';
  await task.fill(objective);
  deck.pause('before-handoff');
  const review = page.getByText('Review craftRecipe in Main');
  await expect(review).toBeVisible();
  await button(page, 'Send to Main').click();
  await expect(page.getByRole('dialog').getByRole('alert')).toContainText('pending action');
  expect(deck.posts).toHaveLength(3);
  deck.resolve('SKIP');
  await expect(review).toHaveCount(0);
  await button(page, 'Send to Main').click();
  await expect.poll(() => deck.posts.slice(3)).toEqual([{ path: '/api/brain/directive', body: { objective } }]);
  await expect(textbox(page, 'Task')).toBeVisible();
  await expect(page.getByText(roof)).toHaveCount(0);
});

test('a failed plan stays editable and retry sends the prompt once', async ({ page, deck }) => {
  deck.reply = null;
  await button(page, 'New plan').click();
  const input = textbox(page, 'Planning message');
  await input.fill('Which wood?');
  await button(page, 'Ask planner').click();
  await expect(button(page, 'Retry')).toBeVisible();
  await expect(input).toHaveValue('Which wood?');
  deck.reply = 'Oak.';
  await button(page, 'Retry').click();
  await expect(page.getByText(deck.reply, { exact: true })).toBeVisible();
  expect(deck.posts).toEqual(Array(2).fill({
    path: '/api/plan', body: { messages: [{ role: 'user', content: 'Which wood?' }] },
  }));
});

test('Main sends a local directive, pauses, resumes and stops without chat', async ({ page, deck }) => {
  const item = page.getByText('Oak Log', { exact: true });
  await expect(item).toBeVisible();
  await expect(page.getByText('×12', { exact: true })).toBeVisible();
  await button(page, 'Inventory').click();
  await expect(item).toBeHidden();
  await button(page, 'Inventory').click();
  await expect(item).toBeVisible();
  const objective = 'Collect four oak logs';
  await textbox(page, 'Task').fill(objective);
  await button(page, 'Send task').click();
  await expect(textbox(page, 'Task')).toBeEmpty();
  await button(page, 'Pause').click();
  await button(page, 'Resume').click();
  await expect(button(page, 'Pause')).toBeVisible();
  await button(page, 'Stop').click();
  await expect.poll(() => deck.posts.map(p => p.path)).toEqual([
    '/api/brain/directive', '/api/brain/pause', '/api/brain/unpause', '/api/stop',
  ]);
  expect(deck.posts[0].body).toEqual({ objective });
});

test('phone layout keeps planning and task controls reachable', async ({ page, deck }) => {
  await page.setViewportSize({ width: 375, height: 720 });
  await expect(textbox(page, 'Task')).toBeInViewport();
  await button(page, 'Toggle navigation').click();
  await button(page, 'New plan').click();
  const message = textbox(page, 'Planning message');
  await message.fill('What resources should I gather?');
  deck.reply = 'Oak. '.repeat(80) + 'x'.repeat(120);
  await button(page, 'Ask planner').click();
  await expect(button(page, 'Review handoff')).toBeVisible();
  await expect(message).toBeInViewport();
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(375);
  await button(page, 'Toggle navigation').click();
  await button(page, 'Main').click();
  await expect(textbox(page, 'Task')).toBeInViewport();
});

test('a resolution during a disconnect clears the prompt and replay overlaps live history only once', async ({ page, deck }) => {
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
  await button(page, 'New plan').click();
  const input = textbox(page, 'Planning message');
  await input.fill('Which route is shorter?');
  await button(page, 'Ask planner').click();
  await expect.poll(() => deck.requestId).toBeTruthy();
  await button(page, 'Cancel request').click();
  await expect.poll(() => deck.cancelled).toBe(deck.requestId);
  finish('Take the river.');
  await expect(input).toHaveValue('Which route is shorter?');
  await expect(page.getByText('Take the river.')).toHaveCount(0);
  expect(deck.posts.map(post => post.path)).toEqual(['/api/plan', '/api/plan/cancel']);
});

test('finishing a slow Main submission leaves the selected plan and its draft intact', async ({ page, deck }) => {
  let release;
  const wait = new Promise(resolve => { release = resolve; });
  await page.route('**/api/brain/directive', async route => {
    await wait;
    await route.continue();
  });
  await textbox(page, 'Task').fill('Gather oak');
  await button(page, 'Send task').click();
  await button(page, 'New plan').click();
  const input = textbox(page, 'Planning message');
  await input.fill('Bridge design');
  release();
  await expect.poll(() => deck.posts.length).toBe(1);
  await expect(input).toHaveValue('Bridge design');
  await button(page, 'Main').click();
  await expect(textbox(page, 'Task')).toBeEmpty();
});
