# MAQAN UI resource packs

MAQAN reads its UI skin manifest from `assets/maqan/gui/layout.json`. A normal Minecraft resource pack can override that file and the referenced textures; no mod JAR rebuild is required.

## Install

1. Create a resource-pack directory or ZIP.
2. Put `pack.mcmeta` at its root (Minecraft 1.20.1 uses pack format 15).
3. Put the manifest at `assets/maqan/gui/layout.json`.
4. Put each referenced PNG under `assets/maqan/textures/gui/<theme-id>/`.
5. Enable the pack in Options → Resource Packs. Use the MAQAN workspace Settings → Interface theme selector to switch skins. After changing packs, Minecraft's resource reload refreshes the theme catalogue.

## Required texture parts

Each theme must provide these ten transparent PNGs. They are separate UI layers, not a single full-screen screenshot:

| Manifest key | Purpose |
| --- | --- |
| `top` | Top frame / status bar |
| `lcol`, `rcol` | Left and right vertical frame strips |
| `lp`, `rp` | Left and right panel plate bounds |
| `mm` | Minimap frame |
| `bot` | RTS command / unit strip |
| `cor` | Corner ornament |
| `lw`, `rw` | Blank left/right window frames used behind live controls |

The first eight keys are drawn from their manifest rectangles in the 1368×760 reference viewport. `lw` and `rw` are nine-sliced, so keep their corners intact and leave the center transparent or suitably subdued. Live labels, buttons, selection state, and input are still rendered by MAQAN; artwork must not bake in fake text or button states.

## Manifest schema

The manifest uses schema version 2. Each skin has eight rectangles in reference coordinates `[left, top, right, bottom]`, an optional `accent` colour, optional `sourceScale` and `windowBorderPixels`, and its own `textureNames` mapping. Supplying `textureNames` per skin is recommended.

Example structure (replace the rectangle values and filenames with those measured from your art):

```json
{
  "schemaVersion": 2,
  "referenceViewport": { "width": 1368, "height": 760 },
  "defaultTheme": "human",
  "skins": {
    "human": {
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
        "lp": "window_state.png",
        "rp": "window_diplomacy.png",
        "rcol": "right_column.png",
        "mm": "minimap.png",
        "bot": "rts_console.png",
        "cor": "corner.png",
        "lw": "window_left_blank.png",
        "rw": "window_right_blank.png"
      }
    }
  }
}
```

The same `skins` object can contain `nightelf`, `orc`, and `undead` alongside `human`; all skin IDs are discovered from the manifest. A pack may replace the whole catalogue, so it does not need to include the built-in theme IDs.

## Atlas conversion and alignment

Warcraft UI DDS files are atlases. Do not rename an entire atlas to `top_bar.png` or stretch it over a MAQAN panel. First crop/recompose each visual element into the ten PNG layers above, preserving alpha. Measure the eight frame rectangles against the 1368×760 MAQAN reference viewport. For panels that resize, use a clean nine-slice frame with consistent border thickness. This keeps MAQAN's live controls functional and prevents sample text or baked-in buttons from appearing underneath them.

Keep the original asset author's attribution and comply with the source asset's redistribution terms. The MAQAN code changes do not grant rights to redistribute third-party Warcraft artwork.
