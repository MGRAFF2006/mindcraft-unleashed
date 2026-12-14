"use strict";
// drives a cc: tweaked computer or turtle through its client terminal screen

var CC_INPUT = "dan200.computercraft.client.gui.ClientComputerInput";
var CC_ACTIONS = "dan200.computercraft.client.gui.ClientComputerActions";
var WROTE_MARK = "#mcw";
var PASTE_CHUNK = 200;
var LINE_TIMEOUT_MS = 5000;

function utf8(s) {
  var out = [];
  for (var i = 0; i < s.length; i++) {
    var c = s.codePointAt(i);
    if (c > 0xffff) i++;
    if (c < 0x80) out.push(c);
    else if (c < 0x800) out.push(0xc0 | (c >> 6), 0x80 | (c & 63));
    else if (c < 0x10000) out.push(0xe0 | (c >> 12), 0x80 | ((c >> 6) & 63), 0x80 | (c & 63));
    else out.push(0xf0 | (c >> 18), 0x80 | ((c >> 12) & 63), 0x80 | ((c >> 6) & 63), 0x80 | (c & 63));
  }
  return out;
}

function escapeByte(b) {
  if (b === 92) return "\\\\";
  if (b === 34) return "\\\"";
  if (b === 10) return "\\n";
  if (b === 13) return "\\r";
  if (b === 9) return "\\t";
  if (b >= 32 && b <= 126) return String.fromCharCode(b);
  return "\\" + ("00" + b).slice(-3);
}

// cc paste drops non-ascii so escape everything else as a lua string literal
function luaString(s) {
  return "\"" + utf8(s).map(escapeByte).join("") + "\"";
}

function chunksFor(s, maxLiteral) {
  var out = [];
  var cur = "";
  var size = 2;
  for (var i = 0; i < s.length; ) {
    var cp = s.codePointAt(i);
    var piece = String.fromCodePoint(cp);
    var cost = utf8(piece).map(escapeByte).join("").length;
    if (size + cost > maxLiteral && cur.length > 0) {
      out.push(cur);
      cur = "";
      size = 2;
    }
    cur += piece;
    size += cost;
    i += piece.length;
  }
  if (cur.length > 0 || out.length === 0) out.push(cur);
  return out;
}

function writeFileLines(path, code, maxLiteral) {
  var p = luaString(path);
  var lines = ["__mcf=fs.open(" + p + ",\"w\") if not __mcf then print(\"#mcw_err cannot open\") end"];
  if (code.length > 0) {
    chunksFor(code, maxLiteral || 160).forEach(function (c) {
      lines.push("__mcf.write(" + luaString(c) + ")");
    });
  }
  lines.push("__mcf.close() __mcf=nil print(\"" + WROTE_MARK + " \"..fs.getSize(" + p + "))");
  return lines;
}

function byteSize(code) {
  return utf8(code).length;
}

function wroteSize(text) {
  var m = /#mcw (\d+)/.exec(text);
  return m ? parseInt(m[1], 10) : null;
}

function promptOf(line) {
  var t = String(line).replace(/\s+$/, "");
  if (t === ">") return "shell";
  if (t === "lua>") return "lua";
  return null;
}

function trimTail(lines) {
  var n = lines.length;
  while (n > 0 && lines[n - 1].trim() === "") n--;
  return lines.slice(0, n);
}

// diff terminal output below the command row, accounting for scrolling, cleared screens and vanished completion hints
function newOutput(before, cy, after) {
  cy = Math.max(0, Math.min(cy, before.length - 1));
  var command = before[cy];
  if (command === undefined) return trimTail(after);
  for (var shift = 0; shift <= cy; shift++) {
    var row = cy - shift;
    var line = after[row];
    if (line === undefined || line.length === 0 || command.indexOf(line) !== 0) continue;
    // ignore bare prompts after a screen clear
    if (promptOf(line) && !promptOf(command)) continue;
    var ok = true;
    for (var i = 0; i < row; i++) {
      if (after[i] !== before[i + shift]) {
        ok = false;
        break;
      }
    }
    if (ok) return trimTail(after.slice(row + 1));
  }
  return trimTail(after);
}

function screenText(t, title) {
  var prompt = promptOf(t.lines[t.cy] || "");
  var state = !t.on
    ? " (computer is off; use key 'on' to start it)"
    : prompt === "lua"
      ? " (at the lua> prompt)"
      : prompt === "shell"
        ? " (at the shell prompt)"
        : "";
  var body = trimTail(t.lines).join("\n");
  return title + state + ", cursor row " + (t.cy + 1) + " col " + (t.cx + 1) + ":\n" + (body.trim() === "" ? "(blank)" : body);
}

var FARM_LUA = [
  "-- farm - harvest and replant loop. Usage: farm [length] [width] [pause] [left]",
  "-- Start beside the field with a chest directly behind the turtle. Field starts",
  "-- in front and extends <length> forward and <width> to the right (or left).",
  "local args = {...}",
  "local L = tonumber(args[1]) or 9",
  "local W = tonumber(args[2]) or 9",
  "local PAUSE = tonumber(args[3]) or 60",
  "local SIDE = args[4] == \"left\" and -1 or 1",
  "local STATE = \"farm.state\"",
  "local CROPS = {",
  "  [\"minecraft:wheat\"] = {7, \"minecraft:wheat_seeds\"},",
  "  [\"minecraft:carrots\"] = {7, \"minecraft:carrot\"},",
  "  [\"minecraft:potatoes\"] = {7, \"minecraft:potato\"},",
  "  [\"minecraft:beetroots\"] = {3, \"minecraft:beetroot_seeds\"}",
  "}",
  "local SEED = \"minecraft:wheat_seeds\"",
  "local KEEP = {",
  "  [\"minecraft:wheat_seeds\"] = 96,",
  "  [\"minecraft:carrot\"] = 96,",
  "  [\"minecraft:potato\"] = 96,",
  "  [\"minecraft:beetroot_seeds\"] = 96",
  "}",
  "local SOIL = {[\"minecraft:grass_block\"] = true, [\"minecraft:dirt\"] = true, [\"minecraft:dirt_path\"] = true}",
  "-- f=forward, r=sideways, h=height (0 ground, 1 above crops), d=facing (0 fwd, 1 side, 2 back, 3 other)",
  "local pos = {f = 0, r = 0, h = 0, d = 0}",
  "local stats = {}",
  "",
  "local function save()",
  "  local h = fs.open(STATE, \"w\")",
  "  h.write(textutils.serialize(pos))",
  "  h.close()",
  "end",
  "local function try(move, attack)",
  "  for _ = 1, 20 do",
  "    if move() then return true end",
  "    if attack then attack() end",
  "    sleep(0.5)",
  "  end",
  "  return false",
  "end",
  "local function fwd()",
  "  if not try(turtle.forward, turtle.attack) then return false end",
  "  if pos.d == 0 then",
  "    pos.f = pos.f + 1",
  "  elseif pos.d == 1 then",
  "    pos.r = pos.r + 1",
  "  elseif pos.d == 2 then",
  "    pos.f = pos.f - 1",
  "  else",
  "    pos.r = pos.r - 1",
  "  end",
  "  save()",
  "  return true",
  "end",
  "local function up()",
  "  if not try(turtle.up, turtle.attackUp) then return false end",
  "  pos.h = pos.h + 1",
  "  save()",
  "  return true",
  "end",
  "local function down()",
  "  if not try(turtle.down, turtle.attackDown) then return false end",
  "  pos.h = pos.h - 1",
  "  save()",
  "  return true",
  "end",
  "local function turn(cw)",
  "  if (SIDE == 1) == cw then turtle.turnRight() else turtle.turnLeft() end",
  "  pos.d = (pos.d + (cw and 1 or 3)) % 4",
  "  save()",
  "end",
  "local function face(d)",
  "  while pos.d ~= d do turn((d - pos.d) % 4 ~= 3) end",
  "end",
  "local function goTo(f, r)",
  "  if pos.f ~= f then",
  "    face(pos.f < f and 0 or 2)",
  "    while pos.f ~= f do",
  "      if not fwd() then return false end",
  "    end",
  "  end",
  "  if pos.r ~= r then",
  "    face(pos.r < r and 1 or 3)",
  "    while pos.r ~= r do",
  "      if not fwd() then return false end",
  "    end",
  "  end",
  "  return true",
  "end",
  "local function goHome()",
  "  if pos.h == 0 and (pos.f ~= 0 or pos.r ~= 0) and not up() then return false end",
  "  if not goTo(0, 0) then return false end",
  "  while pos.h > 0 do",
  "    if not down() then return false end",
  "  end",
  "  face(0)",
  "  return true",
  "end",
  "",
  "local function slotOf(name)",
  "  for s = 1, 16 do",
  "    local d = turtle.getItemDetail(s)",
  "    if d and d.name == name then return s end",
  "  end",
  "end",
  "local function hasHoe()",
  "  for _, get in ipairs({turtle.getEquippedLeft, turtle.getEquippedRight}) do",
  "    local d = get and get()",
  "    if d and d.name:find(\"hoe\") then return true end",
  "  end",
  "  return false",
  "end",
  "local function equipHoe()",
  "  if hasHoe() then return true end",
  "  for s = 1, 16 do",
  "    local d = turtle.getItemDetail(s)",
  "    if d and d.name:find(\"_hoe\") then",
  "      turtle.select(s)",
  "      local free = turtle.getEquippedLeft and not turtle.getEquippedLeft()",
  "      if (free and turtle.equipLeft()) or turtle.equipRight() or turtle.equipLeft() then return true end",
  "    end",
  "  end",
  "  return false",
  "end",
  "local function isFuelKeep(name)",
  "  return name:find(\"hoe\") or name == \"minecraft:coal\" or name == \"minecraft:charcoal\" or name == \"minecraft:coal_block\"",
  "end",
  "local function refuel(need)",
  "  if turtle.getFuelLevel() == \"unlimited\" then return true end",
  "  for s = 1, 16 do",
  "    if turtle.getFuelLevel() >= need then break end",
  "    local d = turtle.getItemDetail(s)",
  "    if d and not d.name:find(\"hoe\") and not KEEP[d.name] then",
  "      turtle.select(s)",
  "      turtle.refuel()",
  "    end",
  "  end",
  "  return turtle.getFuelLevel() >= need",
  "end",
  "",
  "local function plant(name)",
  "  local s = slotOf(name or SEED) or slotOf(SEED)",
  "  if not s then return false end",
  "  turtle.select(s)",
  "  if turtle.placeDown() then",
  "    stats.planted = stats.planted + 1",
  "    return true",
  "  end",
  "  return false",
  "end",
  "-- Harvest mature crop, plant empty farmland, or till bare soil and plant.",
  "local function work()",
  "  local ok, b = turtle.inspectDown()",
  "  if ok then",
  "    local crop = CROPS[b.name]",
  "    if crop and b.state and b.state.age and b.state.age >= crop[1] then",
  "      if turtle.digDown() then stats.harvested = stats.harvested + 1 end",
  "      plant(crop[2])",
  "    end",
  "    return",
  "  end",
  "  if plant() or not slotOf(SEED) then return end",
  "  if not down() then return end",
  "  local okb, soil = turtle.inspectDown()",
  "  if okb and SOIL[soil.name] and turtle.digDown() then stats.tilled = stats.tilled + 1 end",
  "  up()",
  "  plant()",
  "end",
  "local function pass()",
  "  stats = {harvested = 0, planted = 0, tilled = 0}",
  "  if not up() then return false, \"cannot go up\" end",
  "  for row = 0, W - 1 do",
  "    local first, last = 1, L",
  "    if row % 2 == 1 then first, last = L, 1 end",
  "    if not goTo(first, row) then return false, \"blocked\" end",
  "    work()",
  "    while pos.f ~= last do",
  "      if not goTo(pos.f + (pos.f < last and 1 or -1), row) then return false, \"blocked\" end",
  "      work()",
  "    end",
  "  end",
  "  return true",
  "end",
  "local function unload()",
  "  face(2)",
  "  local kept, stored = {}, 0",
  "  for s = 1, 16 do",
  "    local d = turtle.getItemDetail(s)",
  "    if d and not isFuelKeep(d.name) then",
  "      local keep, have = KEEP[d.name] or 0, kept[d.name] or 0",
  "      local extra = have + d.count - keep",
  "      if extra > 0 then",
  "        turtle.select(s)",
  "        local n = math.min(extra, d.count)",
  "        if turtle.drop(n) then stored = stored + n else print(\"The chest is full\") end",
  "        kept[d.name] = have + d.count - n",
  "      else",
  "        kept[d.name] = have + d.count",
  "      end",
  "    end",
  "  end",
  "  face(0)",
  "  return stored",
  "end",
  "-- Locate adjacent chest and turn 180 degrees to face the field.",
  "local function orient()",
  "  for _ = 1, 4 do",
  "    local ok, b = turtle.inspect()",
  "    if ok and (b.name:find(\"chest\") or b.name:find(\"barrel\")) then",
  "      turtle.turnLeft()",
  "      turtle.turnLeft()",
  "      pos = {f = 0, r = 0, h = 0, d = 0}",
  "      save()",
  "      return true",
  "    end",
  "    turtle.turnRight()",
  "  end",
  "  return false",
  "end",
  "",
  "if not equipHoe() then",
  "  print(\"No hoe found. Put a hoe in the turtle or use a farming turtle.\")",
  "  return",
  "end",
  "-- If not next to the chest, return home using the saved position.",
  "if not orient() and fs.exists(STATE) then",
  "  local h = fs.open(STATE, \"r\")",
  "  local saved = textutils.unserialize(h.readAll())",
  "  h.close()",
  "  if type(saved) == \"table\" then pos = saved end",
  "  if not goHome() then print(\"Could not get back home from the saved position\") end",
  "end",
  "if not orient() then",
  "  print(\"No chest found behind the turtle.\")",
  "  return",
  "end",
  "print((\"Farming %dx%d (%s), every %ds. Ctrl+T stops.\"):format(L, W, SIDE == 1 and \"right\" or \"left\", PAUSE))",
  "local n = 0",
  "while true do",
  "  local need = L * W + 2 * (L + W) + 10",
  "  if not refuel(need) then",
  "    print((\"Low fuel %s/%d: put coal into the turtle\"):format(tostring(turtle.getFuelLevel()), need))",
  "  else",
  "    n = n + 1",
  "    local ok, why = pass()",
  "    if not goHome() then print(\"Stuck at \" .. pos.f .. \",\" .. pos.r .. \": clear the way\") end",
  "    local stored = unload()",
  "    print((\"pass %d: harvested %d, planted %d, tilled %d, stored %d, fuel %s%s\"):format(n, stats.harvested,",
  "      stats.planted, stats.tilled, stored, tostring(turtle.getFuelLevel()), ok and \"\" or \" (\" .. why .. \")\"))",
  "  end",
  "  sleep(PAUSE)",
  "end"
];

var FARMSTATUS_LUA = [
  "-- farmstatus - displays chest contents beside this computer on a refresh interval.",
  "-- Usage: farmstatus [seconds]",
  "local EVERY = tonumber(({...})[1]) or 5",
  "local chest = peripheral.find(\"inventory\", function(name) return not peripheral.hasType(name, \"turtle\") end)",
  "if not chest then",
  "  print(\"No chest next to this computer.\")",
  "  return",
  "end",
  "local side = peripheral.getName(chest)",
  "local last, deliveries, lastAt = nil, 0, \"-\"",
  "while true do",
  "  local totals, n = {}, 0",
  "  for _, it in pairs(chest.list()) do",
  "    totals[it.name] = (totals[it.name] or 0) + it.count",
  "    n = n + it.count",
  "  end",
  "  local now = \"day \" .. os.day() .. \" \" .. textutils.formatTime(os.time(), true)",
  "  if last and n > last then",
  "    deliveries = deliveries + 1",
  "    lastAt = now",
  "  end",
  "  last = n",
  "  term.clear()",
  "  term.setCursorPos(1, 1)",
  "  print(\"FARM STATUS  (chest: \" .. side .. \")\")",
  "  print(now)",
  "  print(\"Stored \" .. n .. \" items, \" .. deliveries .. \" deliveries, last \" .. lastAt)",
  "  local names = {}",
  "  for name in pairs(totals) do names[#names + 1] = name end",
  "  table.sort(names)",
  "  for _, name in ipairs(names) do",
  "    print((\"  %-22s %5d\"):format((name:gsub(\"^minecraft:\", \"\")), totals[name]))",
  "  end",
  "  sleep(EVERY)",
  "end"
];

var TEMPLATES = {
  farm: { lines: FARM_LUA, run: "farm 9 9 60", device: "turtle" },
  farmstatus: { lines: FARMSTATUS_LUA, run: "farmstatus", device: "computer" }
};

// strip indent and body comments so template writes need fewer paste chunks
function templateCode(name) {
  var t = TEMPLATES[name];
  if (!t) return null;
  var header = true;
  return t.lines.filter(function (l) {
    var c = l.trim().indexOf("--") === 0;
    if (!c) header = false;
    return header || !c;
  }).map(function (l) { return l.replace(/^\s+/, ""); }).join("\n") + "\n";
}

function terminal() {
  var m = host.menu();
  if (!m) return null;
  try {
    return m.call("getTerminal");
  } catch (e) {
    return null;
  }
}

function read() {
  var m = host.menu();
  var t = terminal();
  if (!t) return null;
  var h = t.call("getHeight");
  var lines = [];
  for (var i = 0; i < h; i++) lines.push(String(t.call("getLine", i).str()).replace(/\s+$/, ""));
  var on = true;
  try {
    on = m.call("isOn");
  } catch (e) {}
  return { lines: lines, cx: t.call("getCursorX"), cy: t.call("getCursorY"), on: on };
}

function screenMember(name, fallbackClass) {
  var s = host.screen();
  try {
    var v = s && s.get(name);
    if (v) return v;
  } catch (e) {}
  return host.construct(fallbackClass, host.menu());
}

function paste(text) {
  var input = null;
  try {
    input = screenMember("computerInput", CC_INPUT);
  } catch (e) {}
  for (var i = 0; i < text.length; i += PASTE_CHUNK) {
    var chunk = text.substring(i, i + PASTE_CHUNK);
    try {
      input.call("paste", chunk);
    } catch (e) {
      screen.type(chunk);
    }
  }
}

function waitUntil(ms, step, cond) {
  var end = Date.now() + ms;
  while (true) {
    if (cond()) return true;
    if (Date.now() >= end) return false;
    bot.sleep(step);
  }
}

function typeLine(line, pattern, timeoutMs) {
  var start = read();
  if (line.length > 0) paste(line);
  var tail = line.replace(/\s+$/, "").slice(-8);
  waitUntil(2000, 50, function () {
    var r = read();
    return tail === "" || (r && (r.lines[r.cy] || "").indexOf(tail) >= 0);
  });
  var before = read() || start;
  screen.key("enter");
  var output = [];
  var matched = false;
  var done = false;
  waitUntil(timeoutMs, 100, function () {
    var now = read();
    if (!now) return false;
    output = newOutput(before.lines, before.cy, now.lines);
    var body = output.length && promptOf(output[output.length - 1]) ? output.slice(0, -1) : output;
    matched = pattern ? pattern.test(body.join("\n")) : false;
    done = promptOf(now.lines[now.cy] || "") !== null && output.length > 0 && promptOf(output[output.length - 1]) !== null;
    return matched || (!pattern && done);
  });
  var body = output.length && promptOf(output[output.length - 1]) ? output.slice(0, -1) : output;
  return { output: body.join("\n").replace(/\s+$/, ""), done: done, matched: matched };
}

function typeLines(lines, pattern, timeoutMs) {
  var out = [];
  for (var i = 0; i < lines.length; i++) {
    var last = i === lines.length - 1;
    var r = typeLine(lines[i], last ? pattern : null, last ? timeoutMs : LINE_TIMEOUT_MS);
    out.push("> " + lines[i] + "\n" + (r.output || "(no output)"));
    if (!r.done && !last) {
      return {
        status: "partial",
        code: "timeout",
        text: out.join("\n") + "\nStopped before the remaining " + (lines.length - i - 1) +
          " line(s): prompt did not return (still running; wait or send key ctrl+t)."
      };
    }
    if (last) {
      var tail = r.matched
        ? "Pattern matched."
        : r.done
          ? "Prompt is back."
          : "Still running after " + Math.round(timeoutMs / 1000) + "s (continues in background; read/wait later or send ctrl+t).";
      return out.join("\n") + "\n" + tail;
    }
  }
  return out.join("\n");
}

var ACTIONS = {
  "ctrl+t": "terminate",
  "terminate": "terminate",
  "ctrl+r": "reboot",
  "reboot": "reboot",
  "ctrl+s": "shutdown",
  "shutdown": "shutdown",
  "on": "turnOn",
  "turnon": "turnOn"
};

function pressKeys(keys) {
  var done = [];
  for (var i = 0; i < keys.length; i++) {
    var k = keys[i].toLowerCase().replace(/\s+/g, "");
    var action = ACTIONS[k];
    if (action) screenMember("computerActions", CC_ACTIONS).call(action);
    else if (!screen.key(k)) return { status: "failed", code: "open_failed", text: "The computer screen closed." };
    done.push(keys[i]);
    bot.sleep(150);
  }
  var needsBootWait = keys.some(function (k) {
    var a = ACTIONS[k.toLowerCase()];
    return a === "reboot" || a === "turnOn";
  });
  bot.sleep(needsBootWait ? 1500 : 400);
  return screenText(read(), "Pressed " + done.join(", ") + ". Screen");
}

// if pattern is already on screen wait for a new match in the next output
function waitFor(pattern, timeoutMs) {
  var start = read();
  var last = start;
  var already = pattern && start ? pattern.test(trimTail(start.lines).join("\n")) : false;
  var met = waitUntil(timeoutMs, 200, function () {
    var now = read();
    if (!now) return false;
    last = now;
    if (!pattern) return promptOf(now.lines[now.cy] || "") !== null;
    var text = already ? newOutput(start.lines, start.cy, now.lines).join("\n") : trimTail(now.lines).join("\n");
    return pattern.test(text);
  });
  var what = pattern ? String(pattern) : "the prompt";
  if (met) return screenText(last, "Saw " + what + ". Screen");
  return { status: "failed", code: "timeout", text: screenText(last, "No " + what + " within " + Math.round(timeoutMs / 1000) + "s. Screen") };
}

function writeFile(path, code) {
  var start = read();
  var prompt = promptOf(start.lines[start.cy] || "");
  if (!prompt) {
    return {
      status: "blocked",
      code: "blocked",
      blocker: "a program is running on the computer",
      text: screenText(start, "Computer is not at a prompt (program running or partial input; use key ctrl+t to stop). Screen")
    };
  }
  if (prompt === "shell") {
    typeLine("lua", null, LINE_TIMEOUT_MS);
    var r0 = read();
    if (promptOf(r0.lines[r0.cy] || "") !== "lua") {
      return { status: "failed", code: "blocked", text: screenText(r0, "The Lua prompt did not open. Screen") };
    }
  }
  var size = null;
  var error = null;
  try {
    var lines = writeFileLines(path, code, 160);
    for (var i = 0; i < lines.length; i++) {
      var r = typeLine(lines[i], null, LINE_TIMEOUT_MS);
      var s = wroteSize(r.output);
      if (s !== null) size = s;
      var noise = r.output.split("\n").filter(function (l) { return l.trim() !== "" && l.indexOf(WROTE_MARK + " ") !== 0; });
      if (!r.done || noise.length) {
        error = !r.done ? "the Lua prompt did not come back" : noise.join(" ");
        break;
      }
    }
  } finally {
    if (prompt === "shell") typeLine("exit()", null, LINE_TIMEOUT_MS);
  }
  var expected = byteSize(code);
  if (error) return { status: "failed", code: "error", text: "Writing " + path + " failed: " + error };
  if (size === expected) {
    return "Wrote " + path + " (" + expected + " bytes, " + code.split("\n").length + " lines). Run it with action=type text=\"" + path.replace(/\.lua$/, "") + "\".";
  }
  return { status: "failed", code: "error", text: "Wrote " + path + " but computer reports " + (size === null ? "no" : size) + " bytes, expected " + expected + "." };
}

var COMPUTER_BE = "dan200.computercraft.shared.computer.blocks.AbstractComputerBlockEntity";
var TURTLE_BE = "dan200.computercraft.shared.turtle.blocks.TurtleBlockEntity";
var RIGHT_OF = { north: "east", east: "south", south: "west", west: "north" };

function upgradeText(be, side) {
  var u = null;
  try {
    u = be.call("getUpgrade", side);
  } catch (e) {
    return "?";
  }
  if (!u) return "empty";
  var name = "";
  var item = "";
  try {
    name = String(u.call("getAdjective"));
  } catch (e) {}
  try {
    var ids = (u.call("getCraftingItem").str().match(/[a-z0-9_.-]+:[a-z0-9_.\/-]+/g) || []).filter(function (i) { return i !== "minecraft:item"; });
    if (ids.length) item = ids[ids.length - 1];
  } catch (e) {}
  return (name || u.type().replace(/.*\./, "")) + (item ? " (" + item + ")" : "");
}

var TURTLE_BLOCKS = ["computercraft:turtle_normal", "computercraft:turtle_advanced"];

// computer at (x, y, z) or the closest moving turtle within 16 blocks
function findDevice(x, y, z) {
  for (var tries = 0; tries < 5; tries++) {
    var be = host.blockEntity(x, y, z);
    if (be && be.isA(COMPUTER_BE)) return { be: be, x: x, y: y, z: z };
    var near = [];
    TURTLE_BLOCKS.forEach(function (id) {
      try {
        var r = world.findBlocks(id, 16, 8);
        for (var i = 0; i < r.length; i++) near.push(r[i]);
      } catch (e) {}
    });
    near.sort(function (a, b) {
      return (Math.abs(a.x - x) + Math.abs(a.y - y) + Math.abs(a.z - z)) - (Math.abs(b.x - x) + Math.abs(b.y - y) + Math.abs(b.z - z));
    });
    for (var j = 0; j < near.length; j++) {
      var t = host.blockEntity(near[j].x, near[j].y, near[j].z);
      if (t && t.isA(TURTLE_BE)) return { be: t, x: near[j].x, y: near[j].y, z: near[j].z, moved: true };
    }
    bot.sleep(200);
  }
  return null;
}

function status(x0, y0, z0) {
  var found = findDevice(x0, y0, z0);
  if (!found) {
    var b = world.getBlockAt(x0, y0, z0);
    return {
      status: "failed",
      code: "not_found",
      text: "No computer or turtle at (" + x0 + ", " + y0 + ", " + z0 + ")" + (b ? ", found " + b.name : " (air)") + ", and no turtle within 16 blocks"
    };
  }
  var be = found.be;
  var x = found.x;
  var y = found.y;
  var z = found.z;
  var turtle = be.isA(TURTLE_BE);
  var out = [];
  var label = null;
  var id = null;
  try { label = be.call("getLabel"); } catch (e) {}
  try { id = be.call("getComputerID"); } catch (e) {}
  var b2 = world.getBlockAt(x, y, z);
  out.push((turtle ? "Turtle" : "Computer") + " at (" + x + ", " + y + ", " + z + ")" + (id !== null && id >= 0 ? " #" + id : "") +
    (label ? " \"" + label + "\"" : "") + (b2 && b2.properties && b2.properties.state ? ", " + b2.properties.state : "") +
    (found.moved ? " (moved from (" + x0 + ", " + y0 + ", " + z0 + "), program running)" : ""));
  if (turtle) {
    try {
      var facing = String(be.call("getDirection")).toLowerCase();
      out.push("facing " + facing + " (its right is " + (RIGHT_OF[facing] || "?") + ")");
    } catch (e) {}
    try { out.push("fuel " + be.call("getAccess").call("getFuelLevel")); } catch (e) {}
    var left = upgradeText(be, "LEFT");
    var right = upgradeText(be, "RIGHT");
    out.push("tools: left " + left + ", right " + right +
      (/hoe|farming/i.test(left + right) ? "" : " (no hoe equipped; place a hoe in inventory and equip it)"));
  }
  var opened = menu.open(x, y, z);
  if (!opened.ok) {
    out.push("(screen did not open: " + opened.text + ")");
    return out.join("\n");
  }
  try {
    if (turtle) {
      var items = menu.slots().filter(function (s) { return s.block && s.item; });
      out.push("inventory: " + (items.length ? items.map(function (s) { return s.count + " " + String(s.item).replace(/^minecraft:/, ""); }).join(", ") : "empty"));
    }
    waitUntil(1500, 100, function () {
      var r = read();
      return r && r.lines.some(function (l) { return l.trim() !== ""; });
    });
    var t = read();
    if (t) {
      var lines = trimTail(t.lines).filter(function (l) { return l.trim() !== ""; });
      var where = promptOf(t.lines[t.cy] || "");
      out.push((!t.on ? "off" : where ? "idle at the " + where + " prompt" : "running a program") + "; screen (last lines):");
      lines.slice(-8).forEach(function (l) { out.push("  " + l); });
    }
  } finally {
    menu.close();
  }
  return out.join("\n");
}

if (typeof pack !== "undefined") pack.registerTool({
  name: "computer",
  description: "Interact with a CC: Tweaked computer or turtle terminal: read screen, type commands, send keys (enter, up, backspace, ctrl+t, ctrl+r, ctrl+s, on), wait for output, write Lua files or templates ('farm', 'farmstatus'), check status, or close. Programs keep running after closing.",
  params: [
    { name: "action", type: "string", description: "Action to perform", enum: ["read", "type", "key", "wait", "write", "status", "close"] },
    { name: "x", type: "integer", description: "X of the computer or turtle (omitted for close)", required: false },
    { name: "y", type: "integer", description: "Y of the computer or turtle", required: false },
    { name: "z", type: "integer", description: "Z of the computer or turtle", required: false },
    { name: "text", type: "string", description: "Command line(s) for type, separated by \\n", required: false },
    { name: "keys", type: "string", description: "Comma-separated keys/chords for key, like 'ctrl+t' or 'up,enter'", required: false },
    { name: "pattern", type: "string", description: "Case-insensitive regex to stop waiting on for type/wait", required: false },
    { name: "timeout", type: "integer", description: "Wait timeout in seconds (type default 5, wait default 30, max 300)", required: false },
    { name: "path", type: "string", description: "Destination path for write, like 'farm' or 'startup.lua'", required: false },
    { name: "code", type: "string", description: "Full Lua file content for write", required: false },
    { name: "template", type: "string", description: "Built-in template for write: 'farm' (farming turtle) or 'farmstatus' (chest monitor)", required: false },
    { name: "keepOpen", type: "boolean", description: "Keep screen open after call (default false)", required: false }
  ],
  timeoutMs: 330000
}, function (a) {
  var action = String(a.action || "read").toLowerCase();
  if (action === "close") {
    screen.close();
    return "Closed the screen.";
  }
  if (a.x === undefined || a.y === undefined || a.z === undefined) {
    return { status: "failed", code: "bad_args", text: "Need integer x, y, z of the computer or turtle" };
  }
  var x = Math.floor(Number(a.x));
  var y = Math.floor(Number(a.y));
  var z = Math.floor(Number(a.z));
  var pattern = null;
  if (a.pattern) {
    try {
      pattern = new RegExp(String(a.pattern), "i");
    } catch (e) {
      return { status: "failed", code: "bad_args", text: "Bad pattern: " + e };
    }
  }
  var keepOpen = a.keepOpen === true || a.keepOpen === "true";
  if (action === "status") return status(x, y, z);

  var movedNote = "";
  if (!terminal()) {
    // turtles can move before open finishes so re-locate and retry
    var opened = null;
    for (var attempt = 0; attempt < 6; attempt++) {
      var dev = findDevice(x, y, z);
      if (dev && dev.moved) {
        movedNote = "(The turtle had moved from (" + x + ", " + y + ", " + z + ") to (" + dev.x + ", " + dev.y + ", " + dev.z + ").) ";
        x = dev.x;
        y = dev.y;
        z = dev.z;
      }
      opened = menu.open(x, y, z);
      if (opened.ok || !dev) break;
      bot.sleep(400);
    }
    if (!opened.ok) return opened;
    // wait for server terminal sync
    bot.sleep(500);
  }
  if (!terminal()) {
    var what = screen.title();
    menu.close();
    return { status: "failed", code: "open_failed", text: "The block at (" + x + ", " + y + ", " + z + ") opened " + (what ? "\"" + what + "\"" : "no screen") + ", not a computer terminal" };
  }
  // wait for an off computer to boot once opened
  waitUntil(3000, 100, function () {
    var r = read();
    return r && (promptOf(r.lines[r.cy] || "") !== null || r.lines.some(function (l) { return l.trim() !== ""; }));
  });
  try {
    var r0 = run(action, a, x, y, z, pattern);
    return movedNote && typeof r0 === "string" ? movedNote + r0 : r0;
  } finally {
    if (!keepOpen) menu.close();
  }
});

function run(action, a, x, y, z, pattern) {
  if (action === "read") return screenText(read(), "Screen of the computer at (" + x + ", " + y + ", " + z + ")");
  if (action === "type") {
    if (a.text === undefined || a.text === null) return { status: "failed", code: "bad_args", text: "type needs 'text'" };
    var t = Math.min(Math.max(Number(a.timeout) || 5, 1), 300) * 1000;
    return typeLines(String(a.text).split("\n").map(function (l) { return l.replace(/\r$/, ""); }), pattern, t);
  }
  if (action === "key") {
    if (!a.keys) return { status: "failed", code: "bad_args", text: "key needs 'keys', like 'ctrl+t' or 'up,enter'" };
    return pressKeys(String(a.keys).split(",").map(function (k) { return k.trim(); }).filter(function (k) { return k.length > 0; }));
  }
  if (action === "wait") return waitFor(pattern, Math.min(Math.max(Number(a.timeout) || 30, 1), 300) * 1000);
  if (action === "write") {
    var tpl = a.template ? String(a.template).trim().toLowerCase() : "";
    if (tpl && !TEMPLATES[tpl]) return { status: "failed", code: "bad_args", text: "Unknown template '" + tpl + "'; use " + Object.keys(TEMPLATES).join(" or ") };
    var path = a.path ? String(a.path).trim() : tpl;
    if (!path) return { status: "failed", code: "bad_args", text: "write needs 'path'" };
    if (!tpl && (a.code === undefined || a.code === null)) return { status: "failed", code: "bad_args", text: "write needs 'code' or 'template'" };
    var r = writeFile(path, tpl ? templateCode(tpl) : String(a.code));
    return tpl && typeof r === "string" ? r + " On a " + TEMPLATES[tpl].device + ": run like \"" + TEMPLATES[tpl].run.replace(/^\S+/, path.replace(/\.lua$/, "")) + "\"." : r;
  }
  return { status: "failed", code: "bad_args", text: "Unknown action; use read, type, key, wait, write, status, or close" };
}
