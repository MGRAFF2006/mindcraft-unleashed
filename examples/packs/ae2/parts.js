"use strict";

var SIDES = ["down", "up", "north", "south", "west", "east"];

function partText(p) {
  try {
    return String(p.call("getPartItem"));
  } catch (e) {
    return p.type().replace(/.*\./, "");
  }
}

pack.registerTool({
  name: "meParts",
  description: "List the center cable and side-mounted parts (terminal, bus, interface, etc.) on an AE2 ae2:cable_bus block. Use meNetwork at a terminal to check online status.",
  params: [
    { name: "x", type: "integer", description: "X of the ae2:cable_bus block" },
    { name: "y", type: "integer", description: "Y" },
    { name: "z", type: "integer", description: "Z" }
  ],
  action: false
}, function (a) {
  var x = Number(a.x);
  var y = Number(a.y);
  var z = Number(a.z);
  var be = host.blockEntity(x, y, z);
  if (!be || !be.isA("appeng.blockentity.networking.CableBusBlockEntity")) {
    var b = world.getBlockAt(x, y, z);
    return {
      status: "failed",
      code: "not_found",
      text: "No ae2:cable_bus at (" + x + ", " + y + ", " + z + ")" + (b ? ", found " + b.name : " (air)")
    };
  }
  var lines = [];
  var cable = be.call("getPart", null);
  var color = null;
  try {
    color = be.call("getColor");
  } catch (e) {}
  lines.push("center: " + (cable
    ? partText(cable) + (color ? ", color " + color.toLowerCase() : "")
    : "no cable (parts on this block will not connect until a cable is placed)"));
  SIDES.forEach(function (s) {
    var p = be.call("getPart", s);
    if (p) lines.push(s + ": " + partText(p));
  });
  return "ae2:cable_bus at (" + x + ", " + y + ", " + z + "):\n  " + lines.join("\n  ");
});
