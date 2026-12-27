# Sky's Structure Map

**[⬇ Download the latest version](https://github.com/SkyStormer1/SkysStructureMap/releases/latest)**
&nbsp;·&nbsp; Minecraft 26.3 · Fabric · client-side

A client-side Fabric mod that remembers the structures you come across, so you never have to write down coordinates
again. It puts every structure you find on **Xaero's World Map and Minimap**, with its own icon.

![The structures it finds](docs/structures.png)

> **Alpha.** This is an early version for testing. It works, but expect rough edges and changes between versions.

## How it works

As you explore, the mod recognises structures from the blocks your game has already loaded. It doesn't need a
server plugin or any help from the server: everything comes from what your own game has loaded. When you
come near a structure (32 blocks by default, set anywhere from inside it to the server's whole view distance), it's
saved as discovered and shows up on your map.

Each kind of structure is checked against the way the game builds it, using the designs and code in your own
copy of Minecraft:

- **Ocean monuments** are always the same building on the same grid, so their exact box is known, and their
  prismarine has to lay out that building: sea lanterns and prismarine in a player's build by the sea do not.
- **Villages, pillager outposts, shipwrecks, trail ruins, end cities, bastion remnants, ancient cities, woodland
  mansions, ruined portals, igloos, ocean ruins and abandoned camps** are matched against the game's own designs, block by block. A village is found by its town centre or by
  one of its houses, each found by its door or job block, so it still counts when the bell and the workstations have
  been taken. A farm never counts by itself: it only backs up a worn house, and only where both stand on a street
  as the game lays them.
- **Nether fortresses** need their pieces laid out as the game builds them: a bridge crossroads, or several rooms,
  bridges and corridors; **desert temples** the
  terracotta cross over their hidden chamber, 10 blocks in from a chunk corner as the game lays it (a badlands layer
  is terracotta all through, and holds a cross anywhere); **jungle temples** their lever wall and trap; **witch huts** their exact
  size and fittings; **mineshafts** the fence and plank supports along their corridors, with a rail or cobweb by one of them, and
  only their own fences, not those of a mineshaft crossing them; **dungeons** the mossy
  cobblestone floor around their spawner; **buried treasure** its chest in the one column of its chunk the game
  buries it in, sat on the stone or sandstone it dug down to and walled in.
- **Mineshafts are a work in progress.** They cross into each other and their fences chain together, so one is
  told apart from its neighbours by its start room, found or worked out from where its corridors end. Where that
  room cannot be seen (a cave opened over it, it is filled in or dug out, or anti-xray hides it), its corridors may
  be shown as part of the mineshaft beside it, one box over both, or now and then as two pieces of one.
- Where what is seen tells which chunk a structure starts in (a village's town centre, a wreck, a temple, an
  outpost, a monument, an igloo, a camp's tent), it must be a chunk the game can start that kind in, and only one may start in each of the
  squares the game spreads them over, so a copy built near a real one is not taken for a second.
- A **ruined portal** must still have some of its obsidian, or the magma the game mixes into its netherrack, so a
  player's netherrack build never counts.
- **Strongholds, trial chambers and end gateways** go by blocks no player can place in survival: end portal frames,
  trial spawners and vaults, the gateway itself.
- Each kind is only looked for in the biomes the game builds it in, so a player's base elsewhere is never taken for
  one. Outposts and villages only need part of themselves in the right biome, since they often reach into a beach or
  river beside it.
- Blocks are never proof on their own. They only say where to try: the game's design is then laid over that spot and
  has to match.

## Features

- **Spawn boxes**, like MiniHUD's but from what you've seen: the boxes that structures with mobs of their own spawn
  them in, drawn in the world around you and on the world map.
  - **Nether fortresses:** the whole fortress box, and the box of every piece you have seen (each room, crossroads,
    bridge and corridor: where wither skeletons and blazes spawn), both exact. Pieces players have dug into still
    get their box, as long as most of their walls stand and they join the rest of the fortress as the game joins
    pieces.
  - **Ocean monuments, pillager outposts, witch huts:** their exact boxes.
  - Kept once found, so they stay after you tear the structure down.
  - Turn them off on the map or in the world under Set, or bind a key in Controls to show and hide them in the world.
- **Icons on the world map and minimap** for every structure you've discovered. Hover one on the world map for
  its coordinates and size.
- **A legend** on the world map, listing the structures that can exist in the dimension you're looking at, with
  how many you've found.
  - Click a line to show or hide that kind.
  - Drag the header to move the legend, click the header to fold it away, and drag the bottom edge to show more
    or fewer lines. It scrolls with the mouse wheel, or drag its scroll bar.
  - Drag the right edge to widen it, and the bottom-right corner to make everything bigger (only when you drag
    right and down together). `panelMaxScale` in `config/skysstructuremap.json` sets how big it may get (2 by
    default). Nothing is ever pushed off screen.
  - With [Sky's Map Exposer](https://github.com/SkyStormer1/SkysMapExposer) installed, drag one panel's header
    up under the other's bottom edge and it docks there: the two move as one, share a width and a size, and the
    lower one comes off again when dragged away. Neither mod needs the other.
  - **Hide** takes every kind off the map at once and remembers which, so clicking it again brings back only
    those. **Box** draws every structure's outline, **Near** shows ones you've seen but not discovered yet, and
    **Set** opens the settings.
- **Right-click an icon** to make a Xaero's Minimap waypoint, copy its coordinates or its share line, show or hide
  its outline, share it, mark it as completed, or delete it. With [Sky's Map Shapes](https://github.com/SkyStormer1/SkysMapShapes)
  installed, **Add shape here** draws a shape centred on it.
- **Completed** structures get a green tick beside their icon, on the world map and minimap, so you can see at a
  glance which ones you've already looted or cleared. Right-click again to mark one as not completed.
- **Share** a structure with everyone in chat, or privately with the players you pick. Anyone with this mod gets
  an **[Add to my map]** button that puts it on their map. It's one plain line of chat, so anyone without the mod
  sees its name, coordinates and box, and no code.
- **Copy share line** (right-click an icon) puts that same line on the clipboard, to send some other way (Discord,
  say). Copy one or more such lines and run `/skysstructuremap paste`: every structure in them goes on your map,
  whatever text is around them.
- **Settings** (the legend's Set button, or Mod Menu). A change waits for **Save**; each has a **Reset** button:
  - **Show structures**, one switch for everything the mod draws, and **Hide completed**, which leaves the ones
    you've finished with off the maps,
  - icon size on the world map and minimap,
  - how close counts as discovering a structure, in blocks: from only when you're inside it up to the server's
    whole view distance,
  - a chat line when you discover one,
  - the command used for private shares (`tell` by default),
  - with an add-on that shares structures with friends installed, on the **Sharing** tab too: which kinds you send and
    which you take. Dungeons, mineshafts, ocean ruins, ruined portals and jungle and desert temples are off to begin with.
- **Deleting** a structure is for good: it does not come back when you return. The chat line after a delete has an
  **[Undo]** button, in case it was a slip.
- **Look again around me**, in the settings: goes through the chunks loaded around you once more, as if they had just
  arrived, and lets anything you deleted there be found again. Worth a try after an update, or when something plainly
  there has not been picked up.
- **Scan Bobby's cache**, in the settings (or `/skysstructuremap bobby`): if you use the
  [Bobby](https://modrinth.com/mod/bobby) mod, this goes through every chunk Bobby saved of the server you're on
  and finds the structures you passed before installing this mod, the same way it finds them live. They're saved
  as discovered straight away. Structures you already have are kept, and ones you deleted stay deleted. Your saved
  structures are backed up to `config/skysstructuremap/backups/` first. The scan runs in the background while you
  play, and `/skysstructuremap bobby stop` stops it. Chunks Bobby saved in an older Minecraft version are skipped:
  run Bobby's `/bobby upgrade`, then scan again. Of a server that was reset, only the world you are in now is scanned;
  `/skysstructuremap bobby newest` scans the newest Bobby has when it has none of this one.
- **Show Bobby's saved chunks on the map**, in the settings (or `/skysstructuremap bobby overlay`), only there when
  Bobby is installed: tints every chunk Bobby has saved on the world map and the minimap, so anywhere without the tint
  is somewhere a scan cannot look. Pointing at a chunk on the world map says when Bobby saved it. Bobby only writes a
  chunk once you move away from it, so the chunks loaded around you are tinted too.
- **Ghast autopilot**, only there when Bobby is installed: flies the happy ghast you are riding over every chunk inside
  the border that Bobby has not saved yet, so Bobby saves them for a scan. `/skysstructuremap ghast plan` works out the
  route and draws it on the world map, `/skysstructuremap ghast` flies it, `/skysstructuremap ghast stop` stops it, and
  `/skysstructuremap ghast clear` takes the route off the map. It lets go as soon as you press back, right or sneak, get
  off, or take damage. If you are disconnected while it flies, it asks whether to carry on when you rejoin within an
  hour and are back on the ghast. On a horse it rides the
  Nether's roof instead. If the server keeps you inside a round border the game does not know of, set it with
  `/skysstructuremap ghast border <radius> [<x> <z>]`, its centre and radius as the server's map shows them (round the
  middle of the game's border unless told where). It says how far inside the border you stand, the route keeps 8
  blocks inside it, and `ghast border off` takes it away. Check the server's rules before letting it fly.
- Discoveries are saved per server, in `config/skysstructuremap/`.
- On a server with several worlds behind one address (a lobby and a survival world, say), each structure is kept
  with the world Xaero's World Map has picked, by its own **Map Selection** setting for that server. With **Single**,
  Xaero's default, they share one map and so do the structures; **World Spawn** tells them apart.

## Structures

| Overworld | Nether | End |
|---|---|---|
| Villages, pillager outposts, woodland mansions, strongholds, witch huts, igloos, abandoned camps, jungle temples, desert temples, trail ruins, ancient cities, trial chambers, ocean monuments, shipwrecks, ocean ruins, buried treasure, ruined portals, mineshafts, dungeons | Nether fortresses, bastion remnants | End cities, end gateways |

## Installing

1. Install [Fabric Loader](https://fabricmc.net/use/) for Minecraft 26.3.
2. Put these in your `mods` folder:
   - [Fabric API](https://modrinth.com/mod/fabric-api)
   - [Fabric Language Kotlin](https://modrinth.com/mod/fabric-language-kotlin)
   - [Xaero's World Map](https://modrinth.com/mod/xaeros-world-map)
   - [Cloth Config](https://modrinth.com/mod/cloth-config), for the settings screen
   - [Xaero's Minimap](https://modrinth.com/mod/xaeros-minimap), for minimap icons and waypoints
   - [Mod Menu](https://modrinth.com/mod/modmenu), optional
   - [Bobby](https://modrinth.com/mod/bobby), optional, to scan the chunks it saved and see which those are
3. Add the `skysstructuremap` jar from the [latest release](https://github.com/SkyStormer1/SkysStructureMap/releases/latest).

## Known limits

- A structure has to be within your render distance to be recognised.
- Boxes for most structures are built from what you've seen, so they grow as you explore more of them.
- A player's build can still occasionally be taken for a structure. If one is, right-click its icon and
  choose Delete.
- A structure that's been heavily griefed or partly torn down may no longer be recognised, if you didn't find it
  before that happened.

## For add-on makers

Other mods can read the structures found, add their own (a friend's, say), hide some for a while, and read the
sharing settings through one stable API: `com.skystormer.skysstructuremap.api.StructureMapApi`. Use only that
package: everything else may change from one version to the next. Within an API version nothing is taken away or
changed, only added to. Check `FabricLoader.getInstance().isModLoaded("skysstructuremap")`, that the class is there,
and `StructureMapApi.version` before using it, so your mod also runs without this one. The comments in that file
say what each call does and which thread it's for.

## Licence

MIT. The icons are original pixel art, drawn from the grids in `tools/icons.ps1`.
