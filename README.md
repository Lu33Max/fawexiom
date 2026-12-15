# Fawexiom

Fawexiom is a standalone Fabric client mod and Paper/FAWE companion plugin for editing WorldEdit selections. The client owns input, edit dials, transforms, and preview state. The server sends a bounded selection snapshot and remains authoritative when applying a finalized edit.

## Modules

- `client`: Fabric mod for Minecraft 26.3. Reads mouse wheel input directly, manages the local edit controls, and renders the current ghost preview.
- `server`: Paper plugin. Keeps the existing F-key mode cycling, temporary hotbar and bottom-row replacement, axe mode indicators, click controls, mask command, distance checks, and FAWE edit execution.
- `common`: Shared wire protocol used by both modules.

The root project is separate from the existing BTEG-Utilities Gradle project, so its client and server modules can be developed and built together without adding Fabric dependencies to the utilities plugin.

## Build

Use JDK 25. From this directory run:

```powershell
.\gradlew.bat build
```

Artifacts are written to:

- `client/build/libs/fawexiom-client-<version>.jar`
- `server/build/libs/fawexiom-server-<version>.jar`

Install the client jar alongside Fabric Loader and Fabric API 26.3. Install the server jar on Paper 26.3 with FAWE available. Both sides must be installed for the selection editor to start.

The legacy selection editor and its `/editmask` registration have been removed from BTEG-Utilities so the companion plugin is the sole owner of these controls and the command.

## Controls

- Hold the WorldEdit wooden axe and press **F** to enter Move mode. Outside edit mode, the offhand swap key works normally when the wooden axe is not held. For cuboid selections, targeting a block outside the region expands it first; for polygon selections, targeting a point edits the polygon first.
- While holding the WorldEdit wand or in edit mode, **middle click** a block to expand the cuboid selection to include it. For polygon selections it adds a point; middle clicking an existing point (latest one at that x/z) rotates the point list so it becomes last, or removes it if it already is last. Targeting uses normal interaction reach, or the farwand's reach when `/farwand` is bound to the wand. Edit mode still ends if the selection center is over 256 blocks away.
- When Axiom's builder tool slot is selected, Fawexiom leaves middle click alone and does not start edit mode from the underlying wand. If an installed Axiom version cannot be checked, Fawexiom yields these inputs to avoid interfering with Axiom.
- Scroll to adjust the active mode along the dominant look axis. The X, Y, and Z values appear above the edit hotbar in red, green, and blue respectively.
- Press **F** to cycle Move → Copy → Stack → Move. **Q/E** select the mode action, Copy Air, or Keep Existing slot.
- **Right click** applies the selected mode action or toggles the selected option. Copy stays active so additional copies can be placed. **Left click** abandons the session.
- **Ctrl+R** rotates Move/Copy 90 degrees clockwise; **Ctrl+F** flips on the dominant look axis. Stack does not support these transforms.
- `//editmask <FAWE mask>` (alias `//emask`) limits the source blocks moved, copied, or stacked; the preview reflects the mask. Tab completion suggests FAWE masks and block types. `//editmask` clears it. Masks persist across edit sessions, reconnects, and server restarts, until explicitly cleared. Single-slash forms are also supported.

## Protocol and safety

The `fawexiom:main` custom payload starts with protocol version 1. The server sends a selection header and chunks of block state strings plus mask inclusion flags. The client calculates edits locally and sends the selected mode, translations, stack counts, and ordered transforms when the player accepts. The server checks selection type, distance, operation size, session mode, and transform limits before applying through FAWE.

Transfers and displayed edit previews are capped at 100,000 blocks. Selection data is sent in 200-block plugin messages to stay below Bukkit's plugin-message size limit. An oversized preview remains adjustable but cannot be committed.

## Preview status

The 26.3 client preview renders translucent block models locally without fake server block updates. Preview geometry is grouped into 16-block sections for frustum culling, and its tessellation is shared by the translucent and outline passes and reused across frames. When the preview changes, unchanged sections are reused unless nearby block changes could affect their geometry or ambient occlusion. Cutout-textured blocks with full-block collision shapes and all blocks with block entities use a solid cube for the outline mask, avoiding outlines around texture holes and ensuring block entities remain visible in the outline. Other partial blocks retain their model outlines. Light and biome updates invalidate affected sections; world changes, model reloads and tint-cache resets also refresh the cache. Block entity models are not rendered.
