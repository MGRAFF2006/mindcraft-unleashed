# Applied Energistics 2 (AE2, mod id `ae2`): a minimal ME network

Checked against AE2 26.1.13-beta (Minecraft 26.1, NeoForge) and its in-game guide.

Parts of a minimal network (all ids `ae2:`):
- Power: `creative_energy_cell` (creative worlds: unlimited power, no generator needed) or an
  `energy_cell` (200k AE buffer) fed through an `energy_acceptor` (block) / `cable_energy_acceptor`
  (cable part) from another mod's FE source. Any energy cell anywhere in the network powers it all.
- `controller`: the routing hub; 32 channels per face, 6 AE/t per block. Without one the network
  is "ad-hoc" and supports at most 8 channel-using devices. Only one controller (multiblock) per
  network; blocks must touch, fit in 7x7x7, and never three in a row on two axes.
- `drive`: holds up to 10 storage cells (`item_storage_cell_1k`, `_4k`, `_16k`, `_64k`, `_256k`).
  Put cells in with the container tool (open the drive, deposit the cell). Cell LEDs: green empty,
  blue has items, orange types full, red bytes full, black no power/channel.
- `terminal` (ME Terminal) or `crafting_terminal`: cable parts that show and accept the network's
  items. A terminal needs power and a channel.
- Cables: `fluix_glass_cable` (8 channels), `fluix_smart_cable` (8, shows channel use),
  `fluix_covered_cable`, dense variants (32). Cables only connect devices; they carry no items. `ae2:cable_bus` is the block a placed
  cable or part becomes; it is not an item to place (an empty one connects nothing).

Connecting: ME blocks (controller, drive, energy cell, acceptor, interface) connect to the network
when they touch each other or a cable on any side. Cable parts (terminal, buses, flat interface,
cable energy acceptor) sit on one side of a cable block: place the cable first, then right-click the
cable with the part item on the side where the part should go (`useItemOnBlock` with `face`). The
part faces outward from that side, so stand on that side to open it. Placing a part on a cable is
not a block change (the block stays `ae2:cable_bus`); this pack's `meParts` tool lists the cable and
the parts a cable_bus holds. Right-clicking an empty or part-only cable_bus with a cable item adds the
cable to it. Do not `mine` a cable block to fix a layout: it
breaks every part on it at once (and has crashed the client together with the pathfinder). Place a
new cable or part beside it instead, or remove one part by sneak-right-clicking it with a
`certus_quartz_wrench`.

A layout that works on flat ground (one row, every block touching the next):
`creative_energy_cell` - `controller` - `drive` - `fluix_glass_cable` (with a `terminal` on its top
or on the side you stand at). The terminal can also go on a cable next to the controller.

Using it: this pack's `meNetwork` tool at the terminal (x, y, z of the cable block it sits on)
says whether the network is online and lists what it stores, most first; `meNetwork action=deposit`
puts items from the inventory into the network (they go into the cells in the drive). A terminal that opens with "offline" lacks power or a channel. A full network of 8+
devices without a controller runs out of channels (devices stop, cells go black).

Other mods' access: AE2 26.1 exposes items to other mods only through the ME Interface's own
slots (`interface` block or `cable_interface` part), pattern providers and item P2P tunnels, not
the network's whole storage. An unconfigured interface takes items into the network; its listed
slots stay empty. Reading the full network contents from a ComputerCraft computer needs an add-on
peripheral mod (like an "ME bridge"); plain AE2 + CC: Tweaked cannot.
