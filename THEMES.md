# Making a theme (skin) for NamiTube

A theme changes the whole app: colours, fonts, the logo in the top bar, a background picture and the style of cards and
buttons. A theme is a `.zip` file. Import it on the phone or car unit in **Settings > Look > Theme > Import a theme (.zip)…**,
or publish it in a theme repository (see the end of this page) so that anyone can install it from **Get more themes**.
The app ships with the plain NamiTube look only; every other theme is installed.

## The quickest way: start from the template below

1. Copy the `theme.json` example further down and change the colours, names and file names.
2. Add your pictures and fonts next to it. The built-in themes (`app/src/main/assets/themes/<id>/`) and the skins in the YourTube-Skins repository (`skins/<category>/<id>/`) are examples.
3. Zip the files, with `theme.json` at the top of the zip (not inside a folder). One folder around everything also works.
4. Import the zip with **Settings > Look > Theme > Import a theme (.zip)…**. NamiTube switches to it straight away.

Importing a theme with the same `id` again replaces the installed copy, so you can edit, zip and import as often as you like.
Press and hold an installed theme in its category list to remove it.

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
  "author": "Your name",
  "license": "CC BY 4.0",
  "description": "One line about the look.",
  "version": 1,
  "visualizer": "milkdrop",
  "icons": "phosphor"
}
```

Every key except `name` is optional; anything missing keeps the plain NamiTube look.

| Key | What it does |
|---|---|
| `id` | Short name used for the folder, made of letters, digits and dashes. Without it, the `name` is used. Importing the same `id` again replaces the theme. |
| `name` | Name shown in Settings. |
| `colors` | The eight colours of the app (see the next table), as `#RRGGBB` or `#AARRGGBB`. The `AA` part is the opacity, from `00` (see-through) to `FF` (solid). |
| `bar` | Top bar background: one colour, or several for a gradient from left to right. Leave it out and the background picture shows through. |
| `bar_text` | Colour of the icons and text on the top bar. |
| `alt` | Optional: the other mode of the theme, with its own `colors`, `bar` and `bar_text` (a dark theme gets the light colours here, a light theme the dark ones). The theme then has a **Dark mode** switch in Settings > Look. |
| `corner` | Rounding of cards and buttons: `1.0` is normal, `0` gives square corners, `1.5` is rounder. |
| `border` | Colour of a thin frame around cards and buttons. |
| `bevel` | `true` gives raised 3D edges like Windows 95 buttons, sunken text fields and check boxes instead of switches. |
| `scrim` | Colour laid over the background picture so that text stays readable, usually the background colour at 50 to 70 % opacity (`#8C…` to `#B0…`). |
| `font`, `bold_font` | A font file in the zip (`.ttf` or `.otf`), or a system font: `system:sans`, `system:serif`, `system:monospace`, `system:sans-serif-condensed`, `system:casual`. |
| `logo_playing` | Optional. A GIF or animated WebP (any picture works, it just stands still) that takes the logo's place in the top bar while music plays; the logo is back when it stops. Give a list (`["a.webp", "b.gif"]`) and one is picked at random each time music starts. About 130 px high, transparent background. |
| `logo` | PNG with a transparent background, shown 40 dp high in the top bar. About 130 px high is enough. |
| `background` | Landscape picture, best 1920×1080. It is cropped to fill the screen. |
| `background_portrait` | Portrait picture for phones, best 1080×1920. Without it, phones show `background`, cropped. |
| `icons` | Optional. The icon set the theme is drawn for: `broken` (thin interrupted lines, the default), `duotone`, `phosphor`, `lucide` or `classic` (the app's first icons, the default for `bevel` themes). It applies while **Settings > Look > Icons** says "From the theme". |
| `category` | Group in the theme menu (Settings > Look > Theme), like wallpaper categories: `Action`, `Animals`, `Art`, `Cars`, `Colours`, `Fantasy`, `Landscape`, `Retro`, `Space`, `Sport`, or any name of your own (the app has translations for those listed). Without it the theme is listed under Other. |
| `author`, `license`, `description`, `version` | Shown before a theme is installed from a repository. Raise `version` when you change a published theme: the app then offers the update. The repository's build script requires `author` and `license`. |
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
| `icon` | Optional. The colour of icons in lists, buttons and the bottom bar (the Windows skins use folder yellow). Without it icons take the `text` colour. |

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
- **Licences.** Only put fonts and pictures in a theme you are allowed to give away, and put the licence text of each font next to it. Don't use logos, characters, screenshots or fonts of games, films, shows or brands, nor their names in the theme's name. A theme made of someone else's art is fine for your own phone (import the .zip) but doesn't belong in a public repository.

## The user's own colours

**Settings > Look > Text colour** and **Background** (a colour, or a picture from the gallery) override the theme's `text` and
`bg` colours, remembered per theme. A background colour also replaces the theme's top bar and background picture; cards, dividers
and second lines are derived from it. If the theme's text would not show on the new background (and no text colour was chosen),
the text switches to black or white.

## Theme repositories

A repository is a web folder with an `index.json` that lists themes, and the zips and preview pictures next to it:

```json
{ "format": 1, "name": "My skins",
  "skins": [ { "id": "my-theme", "name": "My theme", "category": "Retro", "author": "Me", "license": "CC BY 4.0",
               "description": "", "version": 1, "zip": "zips/my-theme.zip", "size": 123456, "sha256": "…64 hex digits…",
               "preview": "previews/my-theme.webp" } ] }
```

Paths are relative to the `index.json`; only https addresses are used (and http to localhost, for trying one out). `sha256`
is optional but checked when present. In the app: **Settings > Look > Theme > Get more themes > Theme repositories > Add a
repository** takes the address of the `index.json`, of its folder, or of a GitHub repository (or **Scan QR code…**: a photo or an image of a QR code that holds one of these addresses, so a repository can be shared on paper or in a chat) (`github.com/name/repository`, read
from its GitHub Pages site `name.github.io/repository`). No repository is added by default (the nine Colours themes are built in: `app/src/main/assets/themes/`). `YourTube-Skins`, with
`tools/build.py` that checks the skins and writes this index, and a GitHub Actions workflow that publishes it, is a ready-made
template for your own.
