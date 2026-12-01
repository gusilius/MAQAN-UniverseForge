# MAQAN UI resource packs

MAQAN reads its UI skin manifest from `assets/maqan/gui/layout.json`. A normal Minecraft resource pack can override the manifest and referenced textures; no mod JAR rebuild is required.

## Install

1. Create a resource-pack directory or ZIP.
2. Put `pack.mcmeta` at its root (Minecraft 1.20.1 uses pack format 15).
3. Put the manifest at `assets/maqan/gui/layout.json`.
4. Put each referenced PNG under `assets/maqan/textures/gui/<theme-id>/`.
5. Put action icons under `assets/maqan/textures/gui/actions/<icon-id>.png`.
6. Enable the pack in Options → Resource Packs. Select a skin in MAQAN's Interface theme setting. F3+T reloads changed assets and the manifest.

There is no hard-coded faction/theme catalogue. Every key under `skins` is discovered at reload. A pack can replace the entire catalogue and use its own IDs.

## Texture layers

The current manifest retains ten transparent PNG layer keys for compatibility with MAQAN's other windows:

| Key | Purpose |
| --- | --- |
| `top` | Legacy top frame asset; not drawn in embedded RTS mode |
| `lcol`, `rcol` | Legacy side strips |
| `lp`, `rp` | Side-window layout bounds |
| `mm` | Legacy minimap frame |
| `bot` | The only global frame drawn in embedded RTS mode: bottom command/unit panel |
| `cor` | Legacy corner ornament |
| `lw`, `rw` | Blank nine-slice window frames for opened side windows |

All eight frame rectangles use reference-viewport coordinates `[left, top, right, bottom]` in a 1368×760 logical viewport. `lw` and `rw` are nine-sliced; preserve their corners and keep the center transparent or subdued. Live labels, portraits, selection state, buttons, and input are rendered by MAQAN rather than baked into the art.

## Manifest and button geometry

Use schema version 2. Every skin has the eight frame rectangles, plus `rtsButtons`. Button geometry uses `[left, top, width, height]` (not right/bottom). The same geometry is used for both drawing the active hover/pressed state and mouse hit-testing, so the clickable area cannot drift away from its visible slot.

`rtsButtons` must contain:
- `formations`: 9 rectangles, in formation-card order (Loose, Cross, Line, Square, Wedge, Column, Loose, Circle, Block).
- `commands`: 10 rectangles, in command order: Attack, Guard, Stop, Move, Cancel, Retreat, Build, Work order, Patrol, Follow.
- `groups`: 10 rectangles, in control-group order 1–9 and 0.

Example (coordinates are illustrative; measure them against the actual button wells in your art):

```json
{
  "schemaVersion": 2,
  "referenceViewport": { "width": 1368, "height": 760 },
  "defaultTheme": "my-skin",
  "skins": {
    "my-skin": {
      "top": [0, 0, 1368, 62],
      "lcol": [0, 46, 58, 480],
      "lp": [58, 60, 336, 522],
      "rp": [1028, 60, 1328, 522],
      "rcol": [1326, 46, 1368, 524],
      "mm": [0, 534, 292, 760],
      "bot": [304, 584, 1150, 760],
      "cor": [0, 0, 136, 94],
      "accent": "#D7B56D",
      "sourceScale": 1.0,
      "windowBorderPixels": 20,
      "textureNames": {
        "top": "top_bar.png",
        "lcol": "left_column.png",
        "lp": "window_left.png",
        "rp": "window_right.png",
        "rcol": "right_column.png",
        "mm": "minimap.png",
        "bot": "rts_console.png",
        "cor": "corner.png",
        "lw": "window_left_blank.png",
        "rw": "window_right_blank.png"
      },
      "rtsButtons": {
        "formations": [
          [786, 610, 44, 40], [835, 610, 44, 40], [883, 610, 44, 40],
          [786, 652, 44, 40], [835, 652, 44, 40], [883, 652, 44, 40],
          [786, 696, 44, 40], [835, 696, 44, 40], [883, 696, 44, 40]
        ],
        "commands": [
          [932, 605, 52, 46], [990, 605, 52, 46], [1050, 605, 52, 46],
          [932, 657, 52, 46], [990, 657, 52, 46], [1050, 657, 52, 46],
          [932, 703, 46, 40], [979, 703, 46, 40], [1027, 703, 46, 40],
          [1075, 703, 46, 40]
        ],
        "groups": [
          [478, 603, 48, 64], [529, 603, 48, 64], [580, 603, 48, 64],
          [631, 603, 48, 64], [682, 603, 48, 64],
          [478, 676, 48, 64], [529, 676, 48, 64], [580, 676, 48, 64],
          [631, 676, 48, 64], [682, 676, 48, 64]
        ]
      }
    }
  }
}
```

The example's slot positions are only a starting point. Set them to the centers/areas of the actual wells in your chosen bottom-panel texture. The renderer scales them with the same centered 1368×760 viewport transform as the panel itself.

## Action icon names

Icons are optional PNGs with transparent backgrounds, stored at `assets/maqan/textures/gui/actions/`:

| ID | Command card use |
| --- | --- |
| `sword` | Attack |
| `shield` | Guard |
| `stop` | Stop and cancel |
| `hammer` | Build |
| `shovel` | Work-area order |
| `pickaxe` | Patrol/scout |
| `axe` | Follow/signal |

If an icon is absent, the live command button remains clickable and MAQAN draws its normal fallback glyph/text. An icon never defines the action: each slot retains its existing command callback and server packet path.

## Responsive layout and alignment

The game viewport is fitted proportionally to the 1368×760 reference canvas and centered. Panel texture rectangles, command button rectangles, unit portrait wells, and their hitboxes all use that same transform. Do not independently scale or offset the button rectangles. Keep each slot fully inside the visible `bot` rectangle and avoid overlapping neighboring hitboxes.

When testing, inspect at GUI Scale 1–4 and at least 1920×1080, 1368×760, and 1280×720. Check both the visible icon center and all four hitbox edges. If a texture is redesigned, update its `rtsButtons` rectangles in the same resource pack.

Keep the original asset author's attribution and comply with the source asset's redistribution terms. MAQAN code changes do not grant rights to redistribute third-party Warcraft artwork.
