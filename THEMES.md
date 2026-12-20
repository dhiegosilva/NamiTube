# Making a theme (skin) for YourTube

A theme changes the whole app: colours, fonts, the logo in the top bar, a background picture and the style of cards and
buttons. A theme is a `.zip` file. Import it on the phone or car unit in **Settings > Look > Theme > Import a theme (.zip)…**
(the last entry of the theme list).

## The quickest way: start from the template below

1. Copy the `theme.json` example further down and change the colours, names and file names.
2. Add your pictures and fonts next to it. The built-in themes' sources in `tools/themes-own/<id>/` and `assets/themes/<id>/`
   (after `python3 tools/make-themes.py`) are full examples.
3. Zip the files, with `theme.json` at the top of the zip (not inside a folder). One folder around everything also works.
4. Import the zip with **Settings > Look > Theme > Import a theme (.zip)…**. YourTube switches to it straight away.

Importing a theme with the same `id` again replaces the imported copy, so you can edit, zip and import as often as you like.
While an imported theme is in use, the theme list has **Remove “name”** to delete it. You can't remove a built-in theme, and
an imported theme never replaces one: imported themes are listed with "(imported)" after their name.

## What goes into the zip

```
my-theme.zip
├── theme.json                  required
├── logo.png                    optional: replaces the app icon and name in the top bar
├── background.webp             optional: landscape picture (car unit, tablets)
├── background_portrait.webp    optional: portrait picture (phones)
├── font.ttf                    optional: the text font
└── bold.ttf                    optional: titles, headings and buttons
```

The file names are up to you, because `theme.json` names them. The import only takes these file types: `.json`, `.ttf`, `.otf`, `.png`,
`.jpg`, `.jpeg`, `.webp`, `.txt` and `.md`. Put the licence of a font in a `.txt` file next to it. The zip can hold at most 64 files and
40 MB unpacked. If `theme.json` names a file that is not in the zip, the import says which one is missing.

## theme.json

```json
{
  "id": "my-theme",
  "name": "My theme",
  "colors": {
    "bg": "#0a1030",
    "card": "#D914204A",
    "card_focus": "#E8243570",
    "text": "#FFFFFF",
    "muted": "#BCC6EA",
    "accent": "#FF8A00",
    "link": "#FFD23F",
    "divider": "#2A3570"
  },
  "bar": ["#0b1640", "#1d2d7a", "#0b1640"],
  "bar_text": "#FFFFFF",
  "corner": 1.0,
  "border": "#FF8A00",
  "bevel": false,
  "scrim": "#8C060A24",
  "font": "system:sans-serif-condensed",
  "bold_font": "bold.ttf",
  "logo": "logo.png",
  "background": "background.webp",
  "background_portrait": "background_portrait.webp",
  "category": "Games",
  "visualizer": "milkdrop"
}
```

Every key except `name` is optional; anything missing keeps the plain YourTube look.

| Key | What it does |
|---|---|
| `id` | Short name used for the folder, made of letters, digits and dashes. Without it, the `name` is used. Importing the same `id` again replaces the theme. |
| `name` | Name shown in Settings. |
| `colors` | The eight colours of the app (see the next table), as `#RRGGBB` or `#AARRGGBB`. The `AA` part is the opacity, from `00` (see-through) to `FF` (solid). |
| `bar` | Top bar background: one colour, or several for a gradient from left to right. Leave it out and the background picture shows through. |
| `bar_text` | Colour of the icons and text on the top bar. |
| `corner` | Rounding of cards and buttons: `1.0` is normal, `0` gives square corners, `1.5` is rounder. |
| `border` | Colour of a thin frame around cards and buttons. |
| `bevel` | `true` gives raised 3D edges like Windows 95 buttons, sunken text fields and check boxes instead of switches. |
| `scrim` | Colour laid over the background picture so that text stays readable, usually the background colour at 50 to 70 % opacity (`#8C…` to `#B0…`). |
| `font`, `bold_font` | A font file in the zip (`.ttf` or `.otf`), or a system font: `system:sans`, `system:serif`, `system:monospace`, `system:sans-serif-condensed`, `system:casual`. |
| `logo` | PNG with a transparent background, shown 40 dp high in the top bar. About 130 px high is enough. |
| `background` | Landscape picture, best 1920×1080. It is cropped to fill the screen. |
| `background_portrait` | Portrait picture for phones, best 1080×1920. Without it, phones show `background`, cropped. |
| `category` | Group in the theme menu (Settings > Look > Theme): `Games`, `Series`, `Shows`, `Films`, `Countries`, `Animals`, `Cars`, `Software`, or any name of your own. Without it the theme is listed under Other. With more than eight themes the menu first shows the categories. |
| `visualizer` | Visualizer used while **Settings > Music > Visualizer** says "From the theme": `spectrum`, `scope`, `milkdrop` or `geiss`. |

### The colours

| Colour | Used for |
|---|---|
| `bg` | Screen background, and the system bars. Under a background picture, it shows only while the picture loads. |
| `card` | Cards, list rows, chips, buttons, dialogs and the mini player. With a background picture, make it slightly see-through (`D9…`). |
| `card_focus` | A card that has the focus (remote control and D-pad on the car unit). |
| `text` | Titles and normal text. |
| `muted` | Second lines: channel names, view counts, times. |
| `accent` | Progress bars, the seek bar, selected buttons and switches. |
| `link` | "Play all", "Show more" and dialog buttons. |
| `divider` | Lines between rows, and the unplayed part of the seek bar. |

## Tips

- **Readability first.** Check the theme on the Home screen with long titles, and in Now Playing. The `text` colour on `card`
  needs strong contrast, and so does `bar_text` on `bar`.
- **Display fonts.** Many fun fonts (comic or game lettering) have no digits or accents. Use them only for `bold_font`, which
  is used for titles. Keep `font` readable: a system font or a plain one. The video player always uses the system font for its times
  and the quality button.
- **Pictures.** WebP files are about a third the size of PNG files. The app loads only the picture that fits the screen
  (portrait or landscape), at screen size, so a bigger file only makes the zip larger.
- **A picture without making a theme.** **Settings > Look > Background picture** puts any photo from the gallery behind the
  current theme. Each theme remembers its own picture.
- **Licences.** Only put fonts and pictures in a theme you are allowed to use. Keep themes with someone else's art for yourself.

## Built-in themes

The built-in themes are made by `tools/make-themes.py` (Python with Pillow and numpy) into `app/src/main/assets/themes/<id>/`.
The files there use the same format as an imported zip. Your own files in `tools/themes-own/<id>/` replace the generated
ones: `logo.png`, `background.*`, `background_portrait.*`, `font.ttf`, `bold.ttf`, and a `theme.json` whose keys are merged
into the generated one. Both folders are in `.gitignore`.
