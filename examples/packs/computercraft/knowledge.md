# CC: Tweaked (mod id `computercraft`): computers, turtles, farming

Checked against CC: Tweaked 1.120.0 for Minecraft 26.1.2 (NeoForge) and its built-in help.

Blocks (ids `computercraft:`): `computer_normal`, `computer_advanced` (colour), `turtle_normal`,
`turtle_advanced`, `monitor_normal`/`monitor_advanced`, `wired_modem`, `wired_modem_full`, `cable`,
`wireless_modem_normal`/`_advanced`, `disk_drive`, `printer`, `speaker`, `redstone_relay`.

Using a computer: right-click opens its terminal and turns it on. Drive it with this pack's `computer`
tool: `read` the screen, `type` a command (it returns the output once the `> ` prompt is back),
`key ctrl+t` to stop a running program, `key ctrl+r` to reboot, `write` a file (path + code), then
`type` the file name to run it. Closing the screen does not stop a program. A file named
`startup.lua` runs at every boot. Errors print as `name:line: message`; read them and rewrite.
Shell programs: `ls`, `edit <file>`, `lua` (prompt `lua> `, `exit()` leaves), `help <topic>`,
`label set <name>`, `peripherals`, `refuel`, `equip`.

Turtles are computers that move. They need fuel to move (coal = 80 moves; `refuel all` or
`turtle.refuel()` burns the selected slot); digging and turning are free. The inventory has 16
slots (open the turtle with `container` to put items in: fuel, seeds, tools). Movement:
`turtle.forward() back() up() down() turnLeft() turnRight()` return true or false plus a reason.
`turtle.select(n)`, `getItemCount(n)`, `getItemDetail(n)` (`{name=, count=}`), `getFuelLevel()`.
`turtle.inspectDown()` returns `true, {name="minecraft:wheat", state={age=7}}` (wheat, carrots and
potatoes are ripe at age 7, beetroot at 3). `digDown()` breaks the block below into the turtle's
inventory; `placeDown()` places or plants the selected item below. `computer action=status` on a turtle
shows its fuel, its tools (left/right), which way it faces and its inventory, even while a program runs.

Farming turtle: a turtle with a hoe as a tool. Either craft the turtle with a `minecraft:diamond_hoe`
beside it, or put a hoe into a turtle slot (`container deposit`) and let the `farm` program equip it
(by hand: select the slot and `turtle.equipLeft()`). Without an equipped hoe `digDown()` cannot harvest
or till ("No tool to dig with"). With it, `digDown()` from straight above grass or dirt tills it, and from
two above the soil it harvests the crop below (also unripe ones, so check `inspectDown()` first);
`placeDown()` with seeds from two above the soil plants on the farmland.

Automated wheat farm, step by step (one goal, in an open flat area away from other builds; keep
every block you place, never mine your turtle, chest or computer):
1. Field: a 9x9 square of grass/dirt, soil layer at y (one below where you stand). Till it where it is:
   `fillArea block=farmland` with both corners at y (x1..x1+8, z1..z1+8). It tills with a hoe and pours one
   water source into the centre cell, which keeps all 81 cells moist. Never dig the field out and never pour
   water on the surface (it spreads). The turtle also tills bare grass/dirt itself, so tilling is optional.
2. Home, on the ground just outside the field's north-west corner: the chest at (x1-2, y+1, z1), the turtle
   at (x1-1, y+1, z1) east of it, a computer at (x1-2, y+1, z1-1) beside the chest (not touching the turtle).
   The program turns until the chest is behind it, so it then faces east (+x) and the field lies in front and
   to its right (south, +z): exactly x1..x1+8, z1..z1+8.
3. Load the turtle (`container deposit` at the turtle): a hoe (if it is not a farming turtle), 16+ coal,
   one `wheat_seeds` per cell (81 for a 9x9 field; harvests give seeds back).
4. Program: `computer action=write x,y,z=<turtle> template=farm` writes `farm`; then
   `computer action=type text="farm 9 9 60"` (length, width, seconds between passes; it keeps running).
   Also write `startup.lua` with code `shell.run("farm 9 9 60")` so it resumes after a reload.
   Each pass it rises one block, walks the rows above the crops, harvests ripe crops and replants, plants
   empty farmland, tills bare soil, returns home, drops wheat and spare seeds into the chest and prints
   `pass N: harvested ..., planted ..., tilled ..., stored ..., fuel ...`.
5. Status computer: `computer action=write x,y,z=<computer> template=farmstatus`, then `type text=farmstatus`
   (it shows the chest's items and deliveries). Check the turtle with `computer action=status`.
A running turtle is out on the field most of the time, not at home: an empty home cell does not mean it is
gone (`computer action=status` at its home finds it nearby). Never place a second turtle there: the first
one cannot get home past it. One turtle per field. A turtle or computer item that was placed before keeps its
computer ID and files, and identical items in one stack share that ID: two placed copies share their files
(the farm's saved position), so they get lost. Place a fresh one (obtain a new turtle; do not reuse a stack of them).
Wheat takes several minutes to ripen (longer at night or without light), so the first harvest comes a few
passes in; `blockInfo` on a crop shows its age. Farmland with no water within 4 blocks and no crop on it
turns back to dirt within moments.

Peripherals: a block next to a computer is a peripheral on that side (`top`, `bottom`, `left`,
`right`, `front`, `back`). `peripheral.getNames()` lists them, `peripheral.getType(name)`,
`peripheral.wrap(name)`, `peripheral.find(type)`. Any block with an item inventory (chest, barrel,
furnace, mod machines that expose items) is an `inventory` peripheral: `.list()` -> `{[slot]={name,
count}}`, `.size()`, `.getItemDetail(slot)`, `.pushItems(to, slot, n)`, `.pullItems(from, slot, n)`.
Wired modems connect peripherals over `computercraft:cable`; a modem attached to a peripheral must be
switched on by right-clicking it (it then names the peripheral, like `minecraft:chest_0`). Wireless
modems send `rednet`/`modem` messages between computers (`rednet.open(side)`, `rednet.send(id, msg)`,
`rednet.receive()`). Monitors are peripherals too (`peripheral.wrap("top").write("hi")`, `monitor <side>
<program>`).

Do not use the `http` API.
