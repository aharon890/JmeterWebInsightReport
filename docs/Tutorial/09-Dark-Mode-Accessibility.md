# Dark Mode & Accessibility

## Dark Mode

Toggle via the **moon/sun icon** (☾/☀) in the header.

![Dark Mode](images/14-dark-mode.png)

### What Changes

| Element | Light → Dark |
|---------|-------------|
| **Background** | Light grey (#f8fafc) → near-black slate (#111827) |
| **Text** | Dark grey → light grey/white |
| **Cards** | White cards → dark slate cards (#1e293b) |
| **Tables** | White rows → dark rows with subtle borders |
| **Charts** | Light theme → ECharts dark theme, drawn on the card's own background (the chart paints none) |
| **Chart palettes** | A palette colour that would sit under 3:1 on the dark card is swapped for a lighter one of its hue (High Contrast's blue, purple, crimson, olive, dark green and maroon; Okabe-Ito's blue and black). Light mode swaps the other way round: see [Color Palettes](#color-palettes) |
| **Assert lines and handles** | Warn and fail lines, their drag handles and the Server tab's band labels take dark-theme colours that keep 3:1 (lines, borders) and 4.5:1 (labels) on the dark chart |
| **Badges** | Standard colors → dark-appropriate tones |
| **Buttons** | Light bg → dark bg with light text |
| **Detail panels** | Light bg → dark bg |

### Behavior

- **Default:** OFF (light theme)
- **Toggle:** Click icon → body gets `dark-mode` CSS class
- **Icon changes:** ☾ (light mode) → ☀ (dark mode)
- **Charts reinitialize:** ECharts instances rebuild with dark theme
- **Persistence:** Saved to localStorage for every report opened in the browser; survives page reload

## Colorblind Mode

Toggle via the **eye icon** (👁) in the header.

![Colorblind Mode](images/14b-colorblind-mode.png)

### What Changes

Swaps all semantic colors from green/red to blue/orange:

| Element | Standard | Colorblind |
|---------|----------|------------|
| **PASS badge** | Green | Blue |
| **FAIL badge** | Red | Orange |
| **OK delta** | Green superscript | Blue superscript |
| **Regression delta** | Red superscript | Orange superscript |
| **Error cards** | Red tones | Orange tones |
| **Improvement** | Green | Blue |
| **Fail lines and handles on charts** | Red | Orange (both tabs) |
| **Warn lines and handles on charts** | Amber | Fuchsia (both tabs), so warn and fail stay apart for a red-green colour-blind reader |

### Behavior

- **Default:** OFF
- **Toggle:** Click icon → body gets `cb-mode` CSS class
- **Icon:** a grey eye while off; the button fills with the primary colour while on
- **Title attribute:** Updates to "Colorblind mode (on)" / "(off)", and reads "(on)" when the mode
  is restored after a reload
- **Persistence:** Saved to localStorage for every report opened in the browser; survives page reload

### Combined Modes

Dark mode and colorblind mode work independently — all 4 combinations are supported:
1. Light + Standard (default)
2. Light + Colorblind
3. Dark + Standard
4. Dark + Colorblind

Both CSS classes (`dark-mode` + `cb-mode`) can be applied simultaneously.

## Keyboard and motion

- **Focus ring:** Moving through the report with the keyboard draws a visible 2px outline in the
  accent colour around the focused button, link, input or clickable control. It appears for
  keyboard focus only, not on a mouse click.
- **Charts:** Every chart takes the keyboard: its values, its legend and its zoom have keys, and a screen reader reads out
  what a hover box shows. See [the Timeline tab](03-Timeline-Tab.md#with-the-keyboard) for the keys.
- **Lists and tables:** The filter bar's samplers, the ▼ of the Samplers table's rows and those of the Error Details are one
  stop of the Tab key each, with the arrow keys inside. A row's PASS or FAIL, its note and its × are stops of their own. See [the filter bar](08-Filter-Bar.md#with-the-keyboard) and
  [the Samplers table](04-Samplers-Tab.md#expandcollapse).
- **Order and width:** What is dragged has keys too: a chart's ☰ (**↑** and **↓**), a table's columns (**Alt** with **←**
  and **→**) and their widths (**Alt+Shift** with them).
- **After a mouse click:** The keys are the page's. The arrow keys and Space scroll it and Alt+← goes back, whatever was
  clicked: a chart, a sampler, a row's ▼, a chart's ☰ or a heading (where Space sorts again, as a button does). It stays so
  when you go to another window and come back.
- **A chart's name:** To a screen reader every chart says what it is, the part of the run it shows and its lines, five of
  them by name: "Throughput Over Time, line chart, 10:00:00 to 10:20:00, 2 of 3 lines: Login, Search". The name follows a
  zoom and a line you hide.
- **Reduced motion:** When the operating system asks for reduced motion
  (`prefers-reduced-motion: reduce`), the report turns off its CSS animations and transitions —
  toasts, tab switches and the slide-over panels appear without moving.

## Small windows and large text

The report can be used in a window from 320 px wide, which is also what a 1280 px window leaves at 400 % zoom. A row of
controls that does not fit goes on in a second line, the two Error Breakdown charts stand one under the other, and the page
does not scroll sideways: a wide table and the tab bar scroll inside their own box.

## Color Palettes

Chart line colors are controlled separately from semantic colors:

| Palette | Best For |
|---------|----------|
| **Default** | General use |
| **Okabe-Ito** | Colorblind users (deuteranopia/protanopia safe) |
| **High Contrast** | Presentations, printed reports |

Palette selection is in the filter bar, not the header. See [Filter Bar](08-Filter-Bar.md) for details.

Every line and bar keeps at least 3:1 against the chart's card, in both themes, also in a request's opened row, and so
does the request's dot in the filter bar. A colour that would be paler than that in the light theme is drawn in a darker
shade of its hue: Default's green, gold, light blue, orange and pink, and its red by a touch; Okabe-Ito's orange and
grey, and its pink and pale blue by a touch; High Contrast's orange and cyan, and its green by a touch. So are the
colours a chart fixes itself (Max Active Threads, the response codes, the percentile bars, the timing parts). Two of
Okabe-Ito's change more than that: its sky blue is drawn as a slate blue and its yellow as an olive. So the colours of
one chart stay as far apart as the published palette's are, for a red-green colour-blind reader too. The colour picker's
swatches show the palette as published, and a colour you pick yourself is drawn as you picked it.

## Switched off, and still readable

What is switched off or set back is drawn in one grey, never faded: an unticked sampler chip, a disabled assert with its
buttons, and the small ×, ⊕, ☰ and CSV buttons. It reads at 4.5:1 or more in all four modes.

## Recommendations

| Audience | Suggested Settings |
|----------|-------------------|
| Screen viewing | Default palette, Medium lines |
| Colorblind users | Okabe-Ito palette + Colorblind mode ON |
| Presentations (projector) | High Contrast palette, Thick lines, Dark mode |
| Printing | High Contrast palette, Thin lines, Light mode |

In Chrome and Edge, printing or saving as PDF puts every tab on paper with its charts, whichever tab is open. The charts
over time are printed at the part of the run they are zoomed to; press **Reset** first for the whole run. Every column of
every table is on the sheet: the Samplers table's letters are made as small as its fifteen columns need, and long names and
rules take more lines. On a landscape sheet they are larger.
