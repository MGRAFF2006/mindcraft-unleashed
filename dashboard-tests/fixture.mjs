import { once } from 'node:events';
import { readFileSync } from 'node:fs';
import { createServer } from 'node:http';
import { text } from 'node:stream/consumers';

const assets = new URL('../common/build/dashboard/', import.meta.url);
const types = { '/': 'text/html', '/deck.js': 'text/javascript', '/deck.css': 'text/css', '/panel.css': 'text/css' };

// Real HTTP streams exercise Chromium's built-in EventSource retry. Replacing
// EventSource with a mock is precisely what can hide a second reconnect loop.
export async function serveDeck() {
  const streams = new Set();
  const events = [];
  const status = {
    name: 'Birch', operatorScope: 'world-a', connected: true, paused: false, action: 'idle',
    health: 18, max_health: 20, food: 16, position: { x: 216, y: 74, z: -129 },
    dimension: 'overworld', biome: 'birch_forest', time: 'Day', weather: 'Clear',
  };
  const config = {
    profile: { name: status.name }, llm: { provider: 'local', model: 'test-model' },
    behavior: { brainEnabled: true, autoEat: true }, server: { address: 'localhost', port: 25565 },
  };
  const settings = {
    roles: {
      brain: { ...config.llm, path: 'llm', baseUrl: '', maxTokens: 4096, temperature: 0.6 },
      task: { inherit: true }, rp: { inherit: true },
    },
    modelSelection: { enabled: false, models: [] }, decisions: {},
  };
  const deck = {
    streams, status, goals: [], posts: [], connections: 0, peak: 0,
    reply: 'Use spruce logs for the roof.',
    emit(type, data) {
      const event = { type, data, id: events.length + 1, timestamp: Date.now() };
      events.push(event);
      for (const stream of streams) {
        stream.write(`id: ${event.id}\nevent: brain\ndata: ${JSON.stringify(event)}\n\n`);
      }
    },
    pause(id) {
      status.paused = true;
      status.intervention = { id, tool: 'craftRecipe', args: '{"item":"wooden_pickaxe"}' };
      deck.emit('paused', { intervention_id: id, pending_tool: status.intervention.tool, pending_args: status.intervention.args });
    },
    resolve(action) {
      const { id } = status.intervention;
      delete status.intervention;
      deck.emit('resumed', { action, intervention_id: id });
    },
    disconnect() {
      for (const stream of streams) stream.destroy();
    },
  };

  const server = createServer(async (req, res) => {
    const { pathname, searchParams } = new URL(req.url, 'http://localhost');
    if (Object.hasOwn(types, pathname)) {
      res.setHeader('Content-Type', types[pathname]);
      return res.end(readFileSync(new URL(pathname === '/' ? 'index.html' : pathname.slice(1), assets)));
    }
    function json(body, code = 200) {
      res.writeHead(code, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify(body));
    }
    if (req.headers.authorization !== 'Bearer fixture' && searchParams.get('token') !== 'fixture') return json({}, 401);
    if (pathname === '/events') {
      res.writeHead(200, { 'Content-Type': 'text/event-stream', 'Cache-Control': 'no-cache' });
      res.write(': connected\n\n');
      streams.add(res);
      deck.connections++;
      deck.peak = Math.max(deck.peak, streams.size);
      res.on('close', () => streams.delete(res));
      return;
    }
    if (req.method === 'POST') {
      const body = JSON.parse((await text(req)) || '{}');
      deck.posts.push({ path: pathname, body });
      if (['/api/operator','/api/plan','/api/worker/refresh'].includes(pathname) &&
          req.headers['x-operator-scope'] !== status.operatorScope) return json({ error: 'World changed' }, 409);
      if (pathname === '/api/operator') {
        status.goal = body.message;
        return json({ status: 'accepted', goal: body.message });
      }
      if (pathname === '/api/worker/refresh') return json({ status: 'scheduled' });
      if (pathname === '/api/settings') {
        Object.assign(settings.roles.brain, body.roles?.brain);
        return json(settings);
      }
      if (pathname === '/api/plan/cancel') {
        deck.cancelled = req.headers['x-plan-request'];
        return json({ cancelled: true });
      }
      if (pathname === '/api/plan') {
        deck.requestId = req.headers['x-plan-request'];
        const reply = await deck.reply;
        return reply ? json({ reply }) : json({ error: 'Planner unavailable' }, 503);
      }
      if (pathname === '/api/brain/skip') {
        if (searchParams.get('id') !== status.intervention?.id) return json({ error: 'No pending intervention' }, 409);
        deck.resolve('SKIP');
      }
      if (pathname === '/api/brain/pause') status.paused = true;
      if (pathname === '/api/brain/unpause') status.paused = false;
      return json({ paused: status.paused });
    }
    switch (pathname) {
      case '/api/status': return json({ ...status, openGoals: deck.goals });
      case '/api/brain/history': return json(events.filter(e => e.id > Number(searchParams.get('since'))));
      case '/api/config': return json(config);
      case '/api/settings': return json(settings);
      case '/api/inventory.json': return json([{ slot: 0, id: 'oak_log', name: 'Oak Log', count: 12 }]);
      case '/api/goals': return json(deck.goals);
      case '/api/icon': return json({}, 404);
      default: return json({});
    }
  });

  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  deck.origin = `http://127.0.0.1:${server.address().port}`;
  deck.close = () => {
    server.close();
    server.closeAllConnections();
  };
  return deck;
}
