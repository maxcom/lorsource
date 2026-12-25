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

## Version stamp

The URLs of the processed JS and CSS carry `?<lor:assetVersion/>` (`WEB-INF/tags/assetVersion.tag`): the modification
time of the newest of the files listed in `AssetVersion.Files` (`ru.org.linux.site`). `urlrewrite.xml` serves assets
with a query string using `Cache-Control: max-age=315360000` (10 years), so a rebuilt file is fetched again under its new
stamp. The stamp is read from the exploded webapp and nothing is substituted into the JSPs at build time: a rebuild
(`mvn compile`) needs no restart and no `clean`. A file that is not listed keeps an old stamp — a new asset whose URL
carries the stamp must be added to `AssetVersion.Files`.

## Loading

`head.jsp` loads the libraries with `$script.js`: jQuery first — `$script('/webjars/jquery/<version>/jquery.min.js',
'jquery')` — then `lor.js` and `plugins.js` in a `$script.ready('jquery', …)` callback; `highlight.min.js`,
`realtime.js` and the markup editor bundle are loaded the same way. The jQuery version is pinned twice, in the
`org.webjars:jquery` dependency of `pom.xml` and in the literal path in `head.jsp` (a JSP cannot read a Maven
property): bump both. The JS tests do not load jQuery — project code never runs on a new jQuery version outside a
browser, so a bump is checked in one.

## JS tests and Node

`src/test/js/*.test.js` use the built-in `node:test` runner with `node:assert/strict`; there are no npm dependencies.
`exec-maven-plugin` (execution `js-tests`, phase `process-test-classes`) runs `node/node --test` over
`src/test/js/**/*.test.js` right before Surefire: `mvn test` includes them, and they honour `-DskipTests` but not
`-Dmaven.test.skip=true`. The spec reporter goes to the console, the JUnit report to `target/js-tests.junit.xml`.

Node comes from `frontend-maven-plugin` (`install-node`): version `node.version`, installed into `node/` (gitignored,
survives `mvn clean`; the binary is `node/node`; the first build needs network access to nodejs.org) — neither CI nor
the devcontainer needs Node installed. On Linux the Node binary (25 and newer) is linked against `libatomic.so.1`, which
the `maven` image lacks: the CI workflow and the devcontainer Dockerfile install `libatomic1` for it, and so must any
other Linux build host.

There is no DOM in Node, so each test creates only what its code needs:

- `markup-editor.js` must not touch the DOM at load time and is tested through its public API (`MarkupEditor`) with
  the fake textarea of `fake-textarea.js` (`doc/markup-editor.md`);
- `add-form.js` is run inside a function with stubbed `window`, `$script` and `$`, and the tests read the JSPs as text;
- `realtime.js` is run the same way with a fake `WebSocket`, `document` and `navigator` and `t.mock.timers`; the page is
  mobile unless a test passes a desktop platform (the connection lives only while the page is visible on mobile, also
  in a background tab on desktop);
- `history-diff.js` runs the real diff2html bundle from `target/` (needs a build) in a `vm` context that forbids eval,
  as the CSP of the site does (`doc/history-diff.md`).

Helpers must not be named `*.test.js`: the Maven run picks up only that pattern.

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
- The fullscreen image viewer (`lor/image-lightbox.js`, styles in `sass/_lightbox.scss`): the links to the original that
  `image.tag` and `imageslider.tag` render (`a.image-full`) open a modal `<dialog>` instead of navigating; without
  `showModal` they stay plain links. The slides form a CSS scroll-snap row — the browser does the swipe, the arrows,
  ←/→, Home/End and the dots scroll the same row. An image is the page's `srcset` with `sizes="100vw"`, capped at the
  pixel size of the original that the link carries in `data-original-width`/`data-original-height` — otherwise a small
  one is stretched to the window; the «Оригинал» link keeps the original reachable. While open, the viewer owns a
  history entry, so Back closes it.
  On a desktop the picture follows the page zoom (Ctrl + `+`): the script compares `devicePixelRatio` with its value
  at opening and scales the caps and `sizes` of every copy by the ratio, the slide becomes a scroll container with
  native scrollbars, and the arrows pan it (Shift + ←/→ still pages). The ratio is awaited from the
  `(resolution: …dppx)` media query, because `resize` may arrive before `devicePixelRatio` changes; touch devices are
  left to pinch-zoom. An original wider than 2000 px is absent from the page's `srcset`
  (`PreparedImage.getSrcset`), so once a picture is enlarged its copy gets the original as a candidate — without
  zooming the traffic is the page's.
  `image-lightbox.test.js` runs the file against a fake DOM (paging and closing rules, opening, zoom, agreement with
  the tags and with the `includes` of `pom.xml`); `TopicImagesWebTest` checks the markup of the topic page.
