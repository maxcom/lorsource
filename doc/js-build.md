# JavaScript & CSS build (Maven-only — no npm)

How the JavaScript and CSS of the site are built: plain Maven plugins, no npm, no bundler. `mvn compile` rebuilds
the processed JS and CSS. `AGENTS.md` keeps only a summary of this; the details live here.

## CSS

`src/main/webapp/sass/*.scss` → `dart-sass-maven-plugin` compiles (COMPRESSED, no BOM); `maven-antrun-plugin`
copies the committed syntax themes (`tango/syntax.css`, `waltz/syntax.css`, `black/ir_black.css`, `white2/idea.css`)
into the webapp and concatenates per-theme `combined.css` (tango, waltz, black, white2, zomg_ponies, qrerror).
Nothing minifies CSS beyond Sass itself: the WebJar stylesheets are already minified by their authors. A stylesheet
joins `combined.css` only if it is listed in the `concat-theme-css` execution.

## JavaScript

`closure-compiler-maven-plugin` merges `src/main/webapp/js/lor/*.js` into `lor.js` and minifies individual files
(`markup-editor.js`, `add-form.js`, `realtime.js`, ...); WebJar JS libraries are unpacked and concatenated into
`plugins.js` by `maven-antrun-plugin` at `compile` phase. A new file is shipped only if it is listed in the plugin's
includes.

## WebJar ESM → classic conversions

The WebJar builds of `swiffy-slider` and of the `moment` ru locale are converted from ESM to classic scripts by
regexes (`make-swiffy-classic`, `make-moment-ru-classic`); after a version bump the build fails if the minified shape
has changed — adjust the regexes.

## Twemoji images

The `twemoji__api` WebJar carries only the script. The PNGs are not in git — `fetch-twemoji`
(`maven-antrun-plugin`, `process-resources`) fetches the commit pinned by `twemoji.commit` from `jdecked/twemoji`
with a shallow `git fetch` into the gitignored `.cache/` (survives `mvn clean`: network is needed only on the first
build and after a bump, and `git` must be on the build host; git verifies the objects against the commit SHA, so
there is no separate checksum), unpacks `assets/72x72` into `img/twemoji/${twemoji.version}/` of the exploded WAR
and writes `js/twemoji-base.js` (`twemoji.base = "/img/twemoji/<version>/"`), which `concat-plugins-js` places right
after `twemoji.min.js` in `plugins.js`. Change `twemoji.version` and `twemoji.commit` together: the build fails if
the commit's `package.json` carries another version or if the base line is missing from `plugins.js`.
`-Dtwemoji.url` points the fetch at a mirror or a local clone.

## What ships in the WAR

- The WAR excludes raw source CSS/JS (`warSourceExcludes`) — only processed copies ship. The pre-built
  `highlight.min.js` and `qrerror/good-penguin.png` are copied by `maven-antrun-plugin` at `process-resources`, so they
  are in place in a build without tests (`-DskipTests`) as well.
- The directories the dev server writes to (`target/uploads/{gallery,images,gallery/preview,photos}` for `upload.path`)
  are created by `maven-antrun-plugin` at `process-resources`; the application never creates them itself. The same
  phase runs `sql/place-demo-images.sh`, which fills `target/uploads/images/` with the placeholder images of demo.db
  (`doc/demo-db.md`).
- Committed pre-built artifacts: `js/highlight.min.js` (rebuild via `./build-hljs <path-to-highlight.js-checkout>`),
  `js/script.min.js`.

## Related features

- Markup editors (`.markup-tabs` in the topic, comment, profile and group forms) are split in two: `markup-editor.js`
  (global `MarkupEditor`) is the logic — commands for Markdown and LORCODE, editing the textarea; it must not touch the
  DOM at load time, which keeps it loadable in Node. `add-form.js` builds the UI on top of it (toolbar
  `initMarkupToolbar`, preview tabs `initPreviewTabs`), the inline comment form of the topic page and the image
  deletion of the edit form; styles live in `sass/_form.scss`. Loading order, the inline comment form (autoscroll,
  on-screen keyboard) and the image deletion are described in `doc/markup-editor.md` — read it before changing these
  files.
- The edit-history page (`history.jsp`) shows what an edit changed with marks the server computes: the text — a
  unified diff of the source text (`ru.org.linux.edithistory.TextDiff`, java-diff-utils) that `js/history-diff.js`
  renders with diff2html; the title, the tags and the poll — `<ins>`/`<del>` inside them
  (`ru.org.linux.edithistory.InlineDiff`, `TagsTag`, `history-poll.tag`), no JavaScript needed. Styles are in
  `sass/_history.scss`, colours are the `--diff-*` tokens of each theme.
  The diff2html core comes from its WebJar (`js/diff2html.min.js`, its CSS is in `combined.css`); a release that is not
  on webjars.org yet has to be published there first. Two columns are offered only from `respond-to(desktops)`. The
  CSP forbids `new Function`, so diff2html gets no custom templates; nothing may precede
  `<jsp:include page="head.jsp"/>` in `history.jsp` (it prints the doctype; a tag before it puts the page in quirks
  mode). Details are in `doc/history-diff.md`.
