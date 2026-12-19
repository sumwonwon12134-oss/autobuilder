# AutoBuilder (Fabric 1.21.x, client-side)

Builds a schematic with Baritone, digs out anything in the way, buys missing blocks
from DonutSMP `/ah` (cheapest per item), writes sign text, and sets repeater delay,
comparator mode, note block pitch and levers.

## Build the .jar
1. Download `baritone-api-fabric-<ver>.jar` for your MC version from
   https://github.com/cabaletta/baritone/releases and put it in `libs/`.
2. Set your versions in `gradle.properties` (values from https://fabricmc.net/develop).
3. Either:
   - **GitHub:** push this folder to a repo -> Actions tab -> download `autobuilder-jar`, or
   - **Local:** install JDK 21 + Gradle 8.12, run `gradle build` -> `build/libs/autobuilder-1.0.0.jar`.

## Install (CurseForge app)
Profile -> ... -> Open Folder -> `mods/`. Put in: `autobuilder-1.0.0.jar`,
the same `baritone-api-fabric` jar, and Fabric API.

## Server picker
On the title screen or Multiplayer screen, click **AutoBuilder servers** (top-left).
It pings every saved server and shows ping + players. Click Join, or **Join best**
(lowest ping; fewest players if pings are close). Add your own addresses at the bottom.

## Use
Press **K** (or type `/autobuild`) to open the menu: pick a schematic from the list,
then Build here / Hide & build / Buy only. A progress bar shows at the top of the screen
while it works. `/autobuild list` prints clickable file names in chat.
The commands below still work too.

Put schematics (.litematic / .schem / .schematic) in `.minecraft/schematics/` (in the profile folder).

| Command | Does |
|---|---|
| `/autobuild load <file>` | Load schematic |
| `/autobuild start` | Build with its corner at your feet (or `start x y z`) |
| `/autobuild materials` | Show what's still missing |
| `/autobuild buy` | Only buy what's missing |
| `/autobuild cap <price>` | Max $ per single item (0 = off) |
| `/autobuild budget <total>` | Max $ per build (0 = off) |
| `/autobuild signtext a\|b\|c\|d` | Text for the next sign you place by hand |
| (auto) | Places minecarts (all kinds) on rails, armor stands, item frames from the schematic |
| (auto) | Sets repeater delay, comparator mode, note pitch, levers, crafter slots, sign text |
| `/autobuild hide` | /rtp (re-rolls until past ±130,000 and no bases/players nearby), dig down, check solid rock, build |
| `/autobuild guard on/off` | Auto totem (buys one if out), pearl away + eat when low, leave if a player comes near during a job |
| `/autobuild friend <name>` | Add/remove a player who won't make you leave |
| (auto) | Hidden builds: /sethome base, then puts back every block dug for the tunnel |
| (auto) | Buys golden carrots when under 16; repairs tools under 20% (XP bottles if Mending, else buys a new one) |
| (auto) | Buys 64 glass as temporary blocks (breaks by hand, drops nothing) and removes any it left behind; empties every hopper and crafter after building; sells leftover bought blocks + dug-up stone/dirt with /sell when done |
| (auto) | Buys per layer (bottom up), prefers full stacks; water placed last, bottom layer first |
| (auto) | Smooth aiming, no parkour/diagonal jumps, 4-block reach (fewer anti-cheat lag-backs) |
| (auto) | Starter kit before each job: netherite (else diamond) pickaxe/axe/shovel — best enchants, never Silk Touch — 2 totems, 64 golden carrots, 16 pearls |
| `/autobuild stop` | Stop everything |

Settings file: `config/autobuilder.json` (pages to scan, click delay, slot numbers).
Bring your own pickaxe/shovel/axe; Baritone uses them to dig.
