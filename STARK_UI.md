> **Note (Dec 2026):** the stark layer described below has been removed from `index.html`. The app now uses the base rounded design with the `calm-ui` style block (Calm Focus light theme, navy-and-amber dark theme) and the `notes-colour` block for the notes. This file is kept for reference only.

# Momentum stark UI (restyle)

The look of the Habits Momentum app applied to Study Hub. **Presentation only — no app logic changed.**

## What changed
- `index.html` and `src/template.html`
  - `<html id="mbs">`: a scoping hook for the new styles.
  - `<style id="momentum-stark-ui">` before `</head>`: the whole restyle. Every rule is scoped under
    `html#mbs#mbs` so it wins over the original styles without editing them.
- Fonts (Oswald, Plus Jakarta Sans, JetBrains Mono) are embedded inside the style block, so they load
  wherever the page is hosted and work offline. There are no separate font files to upload.
- `sw.js`: new cache name (`sh-v4-stark`) so installed copies pick up the new look.
- `manifest.webmanifest`: splash background matches the new page colour.

No JavaScript was added or changed. The light/dark switch works exactly as before.

## Design
Mono palette, 3px ink borders, hard offset shadows, square corners, Oswald uppercase headings,
JetBrains Mono labels in ink chips, Plus Jakarta Sans body. Light and dark supported.
Correct/wrong, done/overdue and difficulty keep their green/red/amber colours.

## Responsive behaviour
Checked at 320, 360, 390, 430, 600, 721, 768, 820, 900, 1024, 1180, 1280 and 1440px wide.
- The top bar never wraps: the progress text hides below 1280px, button labels (Notes, Excel, Modules)
  become icons from 901–1199px, and the logo shows just its mark from 721–1099px.
- Phones use smaller hard shadows and balanced side padding so cards don't crowd the screen edge.
- Subject cards reflow by available width; long titles wrap instead of pushing the page sideways.
- Toasts sit above the mobile bottom bar instead of on top of it.

## Side menu and Practice (v2)
- Side menu: search with icon, compact subject filter, the two shortcuts side by side, full-width subject rows
  with counts, quieter topic rows with small square progress pips, thin scrollbar. On phones the last
  topics scroll clear of the bottom bar.
- Practice: each set card is split into title, score panel and actions; one big Start/Retake button.
- Fixed: table headings were black on black; the ✓ on a correct answer is readable in dark mode.

## Note about tools/build.py
`src/template.html` is older than `index.html` (it lacks the home screen, interview prep, diagrams
and other features). Running `python tools/build.py` would overwrite `index.html` with the older
version. That was already true before this restyle; `index.html` was edited directly for that reason.

## To undo
Delete the `momentum-stark-ui` style block and the `id="mbs"` attribute.
