# Edit history: changes in the text (diff2html)

How the edit-history page (`WEB-INF/jsp/history.jsp`, the `…/history` URLs of a topic and of a comment) shows what
an edit changed in the text. `AGENTS.md` keeps only a summary of this; the details live here.

Until 2026 the page diffed the *rendered HTML* of two versions in the browser (`diff_match_patch`, tags collapsed to
single characters, `<span>`s spliced across tags) and re-escaped the text on the way back, which broke on complex
markup: invalid HTML that the browser rebuilt, and visible `&amp;`/`&lt;`. Now the diff is of the **source text** and
is computed on the server.

## Files

| File | Role |
|------|------|
| `src/main/scala/ru/org/linux/edithistory/TextDiff.scala` | Unified diff of two texts (java-diff-utils), 3 lines of context |
| `src/main/scala/ru/org/linux/edithistory/PreparedEditHistory.scala` | The `diff` field of one record of the history |
| `src/main/scala/ru/org/linux/edithistory/EditHistoryService.scala` | Fills `diff` for the edits that changed the text |
| `src/main/webapp/WEB-INF/jsp/history.jsp` | The page: toolbar, the diff of each record, the collapsed full text |
| `src/main/webapp/js/history-diff.js` | Global `HistoryDiff`: renders each diff with diff2html, connects the toolbar |
| `src/main/webapp/sass/_history.scss` | Styles of the toolbar, the diff panel and the collapsed text |
| `src/main/webapp/sass/<theme>/_colors.scss` | The `--diff-*` colour tokens of each theme |
| `pom.xml` | `java-diff-utils`, the `diff2html` WebJar, `combined.css` of the themes, the minified script |
| `src/test/scala/ru/org/linux/edithistory/TextDiffTest.scala`, `EditHistoryServiceTest.scala`, `EditHistoryWebTest.scala` | Server side and the page as served |
| `src/test/js/history-diff.test.js` | The script, the page markup and the real bundle |
| `src/test/js/history-diff-colors.test.js` | Contrast of the palette in every theme |

## What the reader sees

The records go from the current version to the original one. For each edit:

- **The edit changed the text** (`oldmessage` is stored for it): a panel with the unified diff of the source text
  before the edit → after it. Unchanged ranges are collapsed behind «Неизменённые строки пропущены». Changed words
  inside a changed line are marked. The text after the edit, rendered, is collapsed under
  «Текст после правки целиком».
- **The edit left the text alone** (title, tags, link, images, poll): «Текст не менялся.». The same for an edit whose
  old text differs only in line endings: it is stored with `oldmessage`, but line by line the texts are equal and the
  diff is empty.
- **The original version**: its text is shown in full, as before.

The toolbar above the records exists only when at least one edit changed the text:

- the format: «Построчно» / «В две колонки» — **offered only from `respond-to(desktops)`** (70em); below that width
  the control is not rendered at all and the panels are always line-by-line, whatever was selected on a wider
  screen (`DesktopMedia` in `history-diff.js` is the same media query — a test checks that the two match);
- the legend: «- удалено», «+ добавлено».

Line numbers are not shown: they count the lines of the source text, which the reader never sees.

Without JavaScript the toolbar stays hidden, each record shows the raw unified diff in a `<pre>`, and
«Текст после правки целиком» still opens (`<details>`).

## Server side

`TextDiff.unified(oldText, newText, name)` returns the diff as `git diff` would print it, with file name `edit-<id>`
in the header. The name must be unique on the page and without an extension: diff2html builds the id of the block
from it and guesses the highlighting language from the extension. Line endings alone (`\n` vs `\r\n`, a trailing
newline) are not a difference: the result is empty, and the service stores `null` — the page shows such an edit as
one that left the text alone.

## What the page relies on in diff2html

`history-diff.js` expects this markup from the bundle; `history-diff.test.js` checks it against the real one:

- the separator between hunks is a row whose cells carry `d2h-info`, with the hunk header (`@@ -19,3 +20,5 @@`)
  as the text of the `div` inside a cell;
- with `wrapLines: true` the line numbers are table cells (`d2h-code-linenumber`, `d2h-code-side-linenumber`);
- the text of the message is HTML-escaped (it is written by the visitors).

## Constraints

- **Content-Security-Policy** (`script-src 'self' 'unsafe-inline'`) has no `unsafe-eval`. diff2html compiles
  `rawTemplates`/`compiledTemplates` with `new Function` — passing own templates throws `EvalError` on the page,
  and nothing else in the page gets drawn. That is why the separator is relabelled in the rendered table
  (`labelSeparators`) instead of being drawn by a template. The default templates are precompiled and work.
  `history-diff.test.js` runs the real bundle in a `vm` context with `codeGeneration.strings: false` — the same
  restriction as the CSP.
- **Nothing may precede `<jsp:include page="/WEB-INF/jsp/head.jsp"/>` in `history.jsp`** except directives and
  comments: `head.jsp` prints `<!DOCTYPE html>`, and any tag before it puts the page in quirks mode. `<meta
  name="robots">` used to stand there, and in quirks mode a `table` does not inherit `color` — the text of the diff
  was black on the dark panel in `zomg_ponies` (in the other themes the colour of the page text happened to equal
  the colour of the panel). `history-diff.test.js` checks the order.
- The panel stands **outside `.msg_body`**, next to it: the themes give the tables inside `.msg_body` a border and
  their cells a padding (`#bd .msg_body table`, `#bd .msg_body td`).
- The panel must not use the `code` class: `lor/spoilers.js` turns every `div.code` that overflows into a spoiler.
- **No line numbers.** The layout of diff2html is tuned for a 13px font: at the 16px of the site two line numbers no
  longer fit the `7.5em` width. With `wrapLines` the line-number cells must stay in the table (otherwise the columns
  and `colgroup` no longer match), so their width is collapsed to zero instead.
- The script starts drawing as soon as it has loaded: `history.jsp` loads `diff2html.min.js` first and
  `history-diff.js` from its callback. Both files are in `AssetVersion.Files`.

## Colours

All colours of diff2html are CSS variables (`--d2h-*`). The bundle is used with `colorScheme: 'light'` and
`_history.scss` overrides the variables on `.history-diff .d2h-wrapper` with the tokens of the theme, so the palette
of a theme lives in its `_colors.scss` alone:

| Token | Used for |
|-------|----------|
| `--diff-panel-text` | Text of the diff; the panel itself is `--code-background`, like a code block of the theme |
| `--diff-panel-border` | Border of the panel |
| `--diff-mark-text` | Changed words inside a line (`ins`, `del`) |
| `--diff-ins-color`, `--diff-del-color` | Background of an added / removed line |
| `--diff-ins-change-color`, `--diff-del-change-color` | Background of a line where only some words changed |
| `--diff-ins-mark-color`, `--diff-del-mark-color` | Background of a changed word, on top of the previous one |
| `--diff-separator-color` | «Неизменённые строки пропущены» |
| `--diff-dim-color` | «Текст не менялся.», on the background of the message |

The tints are semi-transparent over the background of the panel, so their contrast depends on it: every theme needs
its own values, and `white2` cannot take `--text-color` for the text of the panel (in that theme the variable is a
hack for the tracker).

`history-diff-colors.test.js` reads the tokens of all six theme modes (tango dark and light, black, waltz, white2,
zomg_ponies) and checks that the text, the changed words and the separator label reach a contrast of 4.5:1 (WCAG AA)
on every background they are drawn on. When the test fails after a change, pick other values for the tokens of that
theme — the margins are small in the dark themes (about 4.6:1 for the text of tango dark).

## Version bump of diff2html

The bundle comes from the WebJar `org.webjars.npm:diff2html:${diff2html.version}`; a version that is not published
on webjars.org yet has to be published there first. Only `bundles/js/diff2html.min.js` and
`bundles/css/diff2html.min.css` are unpacked: the core bundle is self-contained (hogan and jsdiff are inside), the
`-ui` bundles and the npm dependencies are not needed. After a bump run the JS tests — they run the real bundle — and
look at the page in a browser.
