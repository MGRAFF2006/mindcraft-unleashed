"use strict";

function stock() {
  var m = host.menu();
  if (!m) return null;
  var repo;
  try {
    repo = m.call("getClientRepo");
  } catch (e) {
    return null;
  }
  if (!repo) return null;
  var entries = repo.call("getAllEntries").items().map(function (e) {
    var what = e.call("getWhat");
    var id;
    try {
      id = what.call("getId");
    } catch (x) {
      id = what.str();
    }
    return {
      id: String(id),
      amount: Number(e.call("getStoredAmount")),
      craftable: e.call("isCraftable") === true,
      fluid: what.type().indexOf("Fluid") >= 0
    };
  });
  entries.sort(function (a, b) {
    return b.amount - a.amount || (a.id < b.id ? -1 : 1);
  });
  var online = null;
  var status = null;
  try {
    var link = m.call("getLinkStatus");
    online = link.call("connected");
    status = link.call("statusDescription");
  } catch (e) {}
  return { entries: entries, online: online, status: status };
}

function describe(s, limit) {
  var stored = s.entries.filter(function (e) { return e.amount > 0; });
  var total = stored.reduce(function (n, e) { return n + e.amount; }, 0);
  var head = s.online === true
    ? "Network online"
    : s.online === false
      ? "Network offline" + (s.status ? " (" + s.status + ")" : "")
      : "Network";
  var text = head + " - " + stored.length + " stored type(s), " + total + " in total";
  var craftOnly = s.entries.filter(function (e) { return e.amount === 0 && e.craftable; }).length;
  if (craftOnly) text += ", " + craftOnly + " more craftable";
  if (!stored.length) return text + "; storage is empty.";
  var rows = stored.slice(0, limit).map(function (e) {
    return "  " + e.id + " x" + e.amount + (e.fluid ? " (fluid)" : "");
  }).join("\n");
  var tail = stored.length > limit ? "\n  ... " + (stored.length - limit) + " more" : "";
  return text + ":\n" + rows + tail;
}

pack.registerTool({
  name: "meNetwork",
  description: "Read an AE2 ME terminal (ae2:terminal, ae2:crafting_terminal, or similar storage screen) to check online status and list stored items, or deposit items from inventory.",
  params: [
    { name: "x", type: "integer", description: "X of the terminal cable block" },
    { name: "y", type: "integer", description: "Y" },
    { name: "z", type: "integer", description: "Z" },
    { name: "action", type: "string", description: "list (default) or deposit", enum: ["list", "deposit"], required: false },
    { name: "item", type: "string", description: "Item ID to deposit", required: false },
    { name: "count", type: "integer", description: "Item count to deposit (default all)", required: false },
    { name: "limit", type: "integer", description: "Maximum item types to list (default 40)", required: false }
  ],
  timeoutMs: 120000
}, function (a) {
  var opened = menu.open(Number(a.x), Number(a.y), Number(a.z));
  if (!opened.ok) return opened;
  try {
    if (stock() === null) {
      return { status: "failed", code: "open_failed", text: "Block screen is not an ME storage terminal: " + opened.text };
    }
    if (String(a.action || "list") === "deposit") {
      if (!a.item) return { status: "failed", code: "bad_args", text: "deposit needs 'item'" };
      var r = menu.deposit(String(a.item), Number(a.count) || 2304, null);
      bot.sleep(500);
      var after = stock();
      var hint = !r.ok && after.entries.length === 0
        ? "\nDeposit failed and the network shows no storage. Check cable connections to the ME drive with meParts."
        : "";
      return { status: r.ok ? "ok" : "failed", code: r.code, text: r.text.split(". Block slots")[0] + ".\n" + describe(after, 10) + hint };
    }
    // wait for the client terminal repo and link state to sync after opening
    var end = Date.now() + 3000;
    while (Date.now() < end) {
      var s = stock();
      if (s && s.online === true && s.entries.length > 0) break;
      bot.sleep(150);
    }
    return describe(stock(), Math.max(1, Number(a.limit) || 40));
  } finally {
    menu.close();
  }
});
