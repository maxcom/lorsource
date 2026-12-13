# Edit history: changes in the text (diff2html), in the title, in the tags and in the poll

How the edit-history page (`WEB-INF/jsp/history.jsp`, the `…/history` URLs of a topic and of a comment) shows what
an edit changed. `AGENTS.md` keeps only a summary of this; the details live here.

Until 2026 the page diffed the *rendered HTML* of two versions in the browser (`diff_match_patch`, tags collapsed to
single characters, `<span>`s spliced across tags) and re-escaped the text on the way back, which broke on complex
markup: invalid HTML that the browser rebuilt, and visible `&amp;`/`&lt;`. Now the diff is of the **source text** and
is computed on the server. The title lost its highlight with the old script; it is back, together with the tags, as
marks the server puts into the title and the tags themselves. The poll of a topic is marked the same way; it used to
be shown only as it was after the edit.

## Files

| File | Role |
|------|------|
| `src/main/scala/ru/org/linux/edithistory/TextDiff.scala` | Unified diff of two texts (java-diff-utils), 3 lines of context |
| `src/main/scala/ru/org/linux/edithistory/InlineDiff.scala` | Word-level diff of two short texts (a title, the label of a poll variant) as `<del>`/`<ins>` (java-diff-utils) |
| `src/main/scala/ru/org/linux/edithistory/PollDiff.scala` | What an edit changed in the poll: the added, removed and renamed variants and the switched multiple choice |
| `src/main/scala/ru/org/linux/edithistory/PreparedEditHistory.scala` | One record of the history: `diff` of the text, `titleDiff`, `addedTags`, `removedTags`, `poll` with `pollDiff` |
| `src/main/scala/ru/org/linux/edithistory/EditHistoryService.scala` | Fills them for the edits that changed the text, the title, the tags or the poll |
| `src/main/webapp/WEB-INF/jsp/history.jsp` | The page: legend, format switch, the diff of each record, the marks in its title, tags and poll, the collapsed full text |
| `src/main/scala/ru/org/linux/site/tags/TagsTag.scala`, `WEB-INF/lor.tld` | The tags of a record; the `added` and `removed` attributes mark the tags an edit changed |
| `src/main/webapp/WEB-INF/tags/history-poll.tag` | The poll of a record: a disabled switch and the label per variant, with the marks of `PollDiff` |
| `src/main/webapp/js/history-diff.js` | Global `HistoryDiff`: renders each diff with diff2html, connects the format switch |
| `src/main/webapp/sass/_history.scss` | Styles of the legend, the format switch, the diff panel, the marks and the collapsed text |
| `src/main/webapp/sass/<theme>/_colors.scss` | The `--diff-*` colour tokens of each theme |
| `pom.xml` | `java-diff-utils`, the `diff2html` WebJar, `combined.css` of the themes, the minified script |
| `src/test/scala/ru/org/linux/edithistory/TextDiffTest.scala`, `InlineDiffTest.scala`, `EditHistoryServiceTest.scala`, `EditHistoryWebTest.scala`, `EditHistoryPollWebTest.scala` | Server side and the page as served |
| `src/test/js/history-diff.test.js` | The script, the page markup and the real bundle |
| `src/test/js/history-diff-colors.test.js` | Contrast of the palette in every theme |

## What the reader sees

The records go from the current version to the original one. For each edit:

- **The edit changed the text** (`oldmessage` is stored for it): a panel with the unified diff of the source text
  before the edit → after it. Unchanged ranges are collapsed behind «Неизменённые строки пропущены». Changed words
  inside a changed line are marked. The text after the edit, rendered, is collapsed under
  «Текст после правки целиком».
- **The edit changed the title**: the new title with the changed words marked in their places — the removed ones
  struck through in red (`<del>`), the added ones underlined in green (`<ins>`):
  `Вышел Linux <del>6.12</del> <ins>6.13</ins>`.
- **The edit changed the tags**: the tags as they stood before the edit, the removed ones struck through where they
  stood, followed by the added ones, marked the same way. Marked tags are not links.
- **The edit changed the poll**: the variants as they stood before the edit — the removed ones struck through where
  they stood, the renamed ones with the changed words of their label marked — followed by the added ones, marked the
  same way: `<del>Ubuntu 24.04</del>`, `Fedora <ins>KDE</ins>`, `<ins>Другое</ins>`. Every line keeps its disabled
  switch, a radio button or a check box. When the edit switched the multiple choice, a line under the variants tells
  it: «Мультивыбор: <del>нет</del> <ins>да</ins>». The other records have no such line: the kind of the switch tells
  whether several answers could be chosen.
- **The edit left the text alone** (title, tags, link, images, poll): «Текст не менялся.». The same for an edit whose
  old text differs only in line endings: it is stored with `oldmessage`, but line by line the texts are equal and the
  diff is empty.
- **The original version**: its text and title are shown in full, as before; the poll of a topic — as it was in the
  beginning, without marks.

The toolbar above the records exists when at least one edit left marks — in the text, in the title, in the tags or in
the poll:

- the legend: «- удалено», «+ добавлено». It explains marks drawn by the server, so it does not wait for JavaScript;
- the format: «Построчно» / «В две колонки» — only when there is a text panel. `history-diff.js` shows it; **offered
  only from `respond-to(desktops)`** (70em). Below that width the control is not rendered at all and the panels are
  always line-by-line, whatever was selected on a wider screen (`DesktopMedia` in `history-diff.js` is the same media
  query — a test checks that the two match).

Line numbers are not shown: they count the lines of the source text, which the reader never sees.

Without JavaScript the format switch stays hidden, each record shows the raw unified diff in a `<pre>`,
«Текст после правки целиком» still opens (`<details>`). The legend and the marks in the titles, tags and polls are in
the HTML itself and are shown as they are.

## Server side

`TextDiff.unified(oldText, newText, name)` returns the diff as `git diff` would print it, with file name `edit-<id>`
in the header. The name must be unique on the page and without an extension: diff2html builds the id of the block
from it and guesses the highlighting language from the extension. Line endings alone (`\n` vs `\r\n`, a trailing
newline) are not a difference: the result is empty, and the service stores `null` — the page shows such an edit as
one that left the text alone.

## Title, tags and poll

Both versions of a field are known exactly for the edits that changed it: `edit_info.oldtitle`, `edit_info.oldtags`
and `edit_info.oldpoll` hold the values **before** the edit, and the fold in `EditHistoryService`, which walks from
the current version backwards, holds the values **after** it. An edit that left the title, the tags and the poll alone
stores none of them, so its record has none: `titleDiff`, `tags`, `addedTags`, `removedTags`, `poll` and `pollDiff`
are `null`.

**The title.** `InlineDiff.html(oldTitle, title)` compares the two titles word by word and returns HTML with `<del>`
and `<ins>`, or `None` when nothing is marked.

- A word is a run of letters and digits with the punctuation inside it (`6.12`, `x86_64`, `what's`); every other sign
  is a word of its own, so replacing a quote or a bracket does not swallow the word next to it.
- Only words take part in the comparison, spaces do not. With spaces in it java-diff-utils aligns the changes by the
  first matching space: `Foo: bar` → `Foo - baz` came out as `<del>:bar</del>`. Without them a change of spaces alone
  (two instead of one, a non-breaking one) is no change at all.
- The spaces come from the new title. The spaces of the old one next to a deleted word are dropped, but keep the words
  apart; without `del` the result reads as the new title, without `ins` — as the old one.
- Words replaced one by one — as many whitespace-separated chunks on both sides — stand in pairs,
  `<del>:</del> <ins>-</ins> <del>bar</del> <ins>baz</ins>`; otherwise one phrase is deleted and another inserted.
- The titles are compared as the page shows them (`StringUtil.makeTitle`). A blank title of a comment is empty, not
  «Без заглавия»: an edit that added a title to a comment shows just `<ins>…</ins>`.
- `getDeltas()` of java-diff-utils returns the changes out of order; `InlineDiff` sorts them.

The text of both titles is escaped in `InlineDiff`, the only tags are `del` and `ins`. `PreparedEditHistory.getTitleHtml`
returns the marked title, or the escaped plain one when there are no marks, and `history.jsp` prints it with
`escapeXml="false"`.

**The tags** are a set, so a change is an addition and a removal: `addedTags` and `removedTags` hold the names.
`tags` starts with the tags as they stood before the edit, in their order — the ones that stay with their links, the
removed ones as `TagRef` without a URL — and ends with the added ones.

The order is never rebuilt in Java. The tags of a topic are sorted by the database (`ORDER BY value` in
`TopicTagDao`), and that order depends on the collation of the database, which is not the order of strings in Java:
under `en_US.utf8` (the `postgres` image of CI and of the devcontainer) `-20` follows `1984`, under `C` it comes
first. A removed tag placed among the others by `String.compareToIgnoreCase` jumped to where it had never stood.
`edit_info.oldtags` holds the tags in the order of the database, and `TagName.parseAndSanitizeTags` reads them in the
order of the string.

Names are compared case-insensitively — older rows of `edit_info` may hold a tag in upper case.
`l:tags` gets the sets as its `added` and `removed` attributes (`lor.tld`) and draws those tags as `<ins class=tag>`
and `<del class=tag>`, without links: `ins` and `del` must not contain interactive content.

**The poll** is compared by the `id` of its variants. A variant of the old poll that the new one does not have is
removed; a variant with an `id` the old poll did not have is added — a new variant always gets a new `id`; a variant
with another label is renamed. `PollDiff` holds what the edit changed: the ids of the added and of the removed
variants, and for a renamed variant its label **after** the edit as HTML with `<del>`/`<ins>` on the changed words
(`InlineDiff` again, the text is escaped there). A label that differs only in spaces is not a rename. The multiple
choice is the one thing an edit changes in the poll as a whole: `oldMultiSelect` holds its value before the edit, or
nothing when the edit left it alone.

`PreparedEditHistory.poll` holds the poll of the record. Like the tags, its variants start as they stood before the
edit — the ones that stay with their labels after the edit, the removed ones as they were — and end with the added
ones. The order comes from `oldpoll`, where the variants are in the order of the database (`ORDER BY id`), and is not
rebuilt in Java. The multiple-choice flag in `poll` is the one after the edit: the record shows the poll as it became.

`history-poll.tag` draws the poll of a record: a disabled switch and the label for every variant, and the line about
the multiple choice when the edit switched it. The marks stand around the label only — `ins` and `del` must not
contain the switch. The page does not use `poll-form.tag` here: that one draws the voting form of the topic page, and
in the history nothing can be voted for.

`hasInlineDiff` of a record tells that it has marks in the title, in the tags or in the poll; the controller puts
`hasDiff` (any marks on the page: the legend) and `hasTextDiff` (a text panel: the format switch) into the model. An
edit is stored as one that changed the poll when the labels of its variants differ as strings, and they may differ
only in spaces; such an edit shows the poll without marks (`pollDiff` is `null`) and does not bring the legend.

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
- **The marks in the title and in the tags need an `id` in their selector.** tango, waltz and zomg_ponies colour
  everything inside `h2` with `--text-color` (`#bd h2 *`); that colour does not pass the contrast on the background of
  a mark, and neither does the colour of a tag. `#bd .history-header …` in `_history.scss` sets its own colour and
  wins. The header of a record carries the `history-header` class for it. The marks in the poll stand in `.msg_body`,
  where no theme recolours the text, but they are listed in the same rules of `_history.scss` — one look for every
  mark on the page — so their selectors carry the `id` too. The poll of a record is wrapped in `.history-poll`.
- **The legend must not depend on JavaScript**: the marks it explains are drawn by the server. Only the format switch
  (`#historyButtonBar`) is `hidden` until `history-diff.js` shows it. Its `display: flex` for desktops would override
  the `hidden` attribute, hence the explicit `&[hidden] { display: none }`.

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
| `--diff-ins-mark-color`, `--diff-del-mark-color` | Background of a changed word, on top of the previous one; also of a mark in the title, in the tags and in the poll |
| `--diff-inline-text` | Text of the marks in the title, in the tags and in the poll, on the background of the record. Falls back to `--diff-mark-text`; only zomg_ponies sets it — its panel is dark and its page is light |
| `--diff-separator-color` | «Неизменённые строки пропущены» |
| `--diff-dim-color` | «Текст не менялся.», on the background of the message |

The tints are semi-transparent over the background of the panel, so their contrast depends on it: every theme needs
its own values, and `white2` cannot take `--text-color` for the text of the panel (in that theme the variable is a
hack for the tracker).

`history-diff-colors.test.js` reads the tokens of all six theme modes (tango dark and light, black, waltz, white2,
zomg_ponies) and checks that the text, the changed words and the separator label reach a contrast of 4.5:1 (WCAG AA)
on every background they are drawn on, and that the text of the marks in the title, in the tags and in the poll reaches
it on their backgrounds over the background of the record (`--article-background`, `--nav-background` in white2). When
the test
fails after a change, pick other values for the tokens of that theme — the margins are small in the dark themes (about
4.6:1 for the text of tango dark).

## Version bump of diff2html

The bundle comes from the WebJar `org.webjars.npm:diff2html:${diff2html.version}`; a version that is not published
on webjars.org yet has to be published there first. Only `bundles/js/diff2html.min.js` and
`bundles/css/diff2html.min.css` are unpacked: the core bundle is self-contained (hogan and jsdiff are inside), the
`-ui` bundles and the npm dependencies are not needed. After a bump run the JS tests — they run the real bundle — and
look at the page in a browser.
