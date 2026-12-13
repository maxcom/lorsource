# AGENTS.md - Development Guide for Linux.org.ru

## Project Overview

Java 25 + Scala 3.10 web application (WAR) for Linux.org.ru. Mixed-language codebase: most code is Scala
(`src/main/scala`), some Java (`src/main/java`), JSP views (`src/main/webapp/WEB-INF/jsp`). All tests are Scala.

Stack: Maven (≥3.9.13, enforcer-checked; `./mvnw` wrapper available), Spring Framework 7.x + Spring Security 7.x,
ScalikeJDBC 4.x, PostgreSQL 16, OpenSearch 3.x (client `opensearch-java`), embedded ActiveMQ, Apache Pekko for async,
Log4j2.

**Important:** Spring beans are wired via XML in `src/main/webapp/WEB-INF/` (`applicationContext.xml`,
`springapp-servlet.xml`, `springapp-security.xml`) plus Scala config classes (`SpringSecurityConfiguration.scala`,
`PekkoConfiguration.scala`, ...). Do not assume annotation-only wiring. The root context (`applicationContext.xml`)
scans `ru.org.linux` for every bean but `@Controller`, the servlet context (`springapp-servlet.xml`) scans only
`@Controller`; the root scan also skips class names matching `.*Test.*`.

Production runs on Tomcat (`deploy/`); the dev server and the integration tests run on an embedded Jetty 12.

Domain naming: a **topic** is a thread and a **comment** is a reply (shared code in `msgbase`); a **group** is a forum
inside a **section** (news, forum, gallery, polls, articles). URLs such as `/add.jsp` or `/delete.jsp` are controller
paths: `web.xml` maps them to the DispatcherServlet and a controller claims each with `@RequestMapping`; the same-named
files under `WEB-INF/jsp/` are only the views. `/view-message.jsp` is a legacy URL that redirects to the topic's
canonical address.

## Build Commands

```bash
mvn package -DskipTests    # Build WAR (exploded, in target/lor-1.0-SNAPSHOT/) without tests
mvn compile               # Compile main sources only; also rebuilds the processed JS and CSS
mvn test-compile          # Compile main and test sources
```

Scala compiles **before** Java (`scala-compile-first` execution at `process-resources`) with joint compilation —
cross-language references work in both directions.

Scalafmt is not part of the Maven build: run the `scalafmt` CLI yourself (`scalafmt` formats everything,
`scalafmt --check` only verifies); the formatter version is pinned in `.scalafmt.conf`.

### Running Tests

Test selection by class name suffix (all tests are MUnit `FunSuite` classes in `src/test/scala`):
- `*Test` → unit tests, run by Surefire (`mvn test`; parallel classes, 2 threads/core)
- `*IntegrationTest`, `*WebTest` → integration tests, run by Failsafe (`mvn integration-test` / `mvn verify`)

**Run all unit tests:**
```bash
mvn test
```

**Run a single test class / method:**
```bash
mvn test -Dtest=TopicControllerIntegrationTest
mvn test -Dtest=ru.org.linux.topic.TopicControllerIntegrationTest
mvn test -Dtest=StringUtilTest#processTitle
```
`-Dtest` overrides Surefire's includes/excludes, so this also runs a single `*IntegrationTest` class directly,
skipping the Jetty/Liquibase lifecycle — but PostgreSQL must still be up. `*WebTest` classes speak HTTP to
`http://127.0.0.1:8080/` and need a server there — the test Jetty of the full lifecycle below.

**Run integration tests / a single one:**
```bash
mvn integration-test
mvn integration-test -Dit.test=TopicControllerIntegrationTest
```

**Run everything:** `mvn verify`

`mvn verify` lifecycle (all automatic, per pom.xml):
1. Liquibase `update` (phase `pre-integration-test`)
2. Jetty starts the built webapp on port 8080 (`pre-integration-test`)
3. Failsafe runs `*IntegrationTest` (Spring context, DB) and `*WebTest` (HTTP against the live Jetty)
4. Jetty stops (`post-integration-test`)

The test Jetty binds the same port 8080 as the dev server — stop the dev server before `mvn verify`.

Test stdout/stderr is redirected to files (`redirectTestOutputToFile`), not the console — look in
`target/surefire-reports/<Class>-output.txt` (unit) and `target/failsafe-reports/<Class>-output.txt` (integration)
when debugging.

**JS tests:** `src/test/js/*.test.js` use the built-in `node:test` runner (no npm dependencies) and run in
`process-test-classes`, right before Surefire — `mvn test` includes them; they honour `-DskipTests` but not
`-Dmaven.test.skip=true`. Output goes to the console and `target/js-tests.junit.xml`. Without Maven:
`node --test src/test/js/`. Node is downloaded on the first build by `frontend-maven-plugin` into `node/` (gitignored,
survives `mvn clean`; the first build needs network access to nodejs.org) — neither CI nor the devcontainer needs Node
installed. On Linux the Node binary (25 and newer) is linked against `libatomic.so.1`, which the `maven` image lacks:
the CI workflow and the devcontainer Dockerfile install `libatomic1` for it, and so must any other Linux build host.

### Database & Environment Prerequisites

- Integration tests and the dev server need PostgreSQL with **hostname `postgres` resolvable** — the JDBC URL
  `jdbc:postgresql://postgres:5432/lor` is hard-coded in `src/test/resources/database.xml` (app user
  `linuxweb`/`linuxweb`) and in `sql/liquibase.config` (owner `maxcom`/`maxcom`). Devcontainer and CI provide this
  host; on bare metal add a `postgres` alias (e.g. in `/etc/hosts` → 127.0.0.1).
- Database `lor` must exist with extensions `hstore` and `fuzzystrmatch`, loaded from `sql/demo.db`, with users
  `maxcom`, `linuxweb`, `jamwiki` (created by `.devcontainer/init-db.sh`; CI in `.github/workflows/it.yml` mirrors it).
- `sql/demo.db` is built from a production dump by `sql/make-demo-db.sh` (rules in `doc/demo-db.md`): the public data
  of one month five years ago plus its authors without personal data. The slice script grants the app role `linuxweb`
  its privileges, leaves the password of `anonymous` empty (the app recognises the anonymous user by it) and drops
  the extensions the test loaders cannot create — all three are part of the snapshot, not of the migrations.
- Tests do not pin rows of demo.db: the snapshot is regenerated and the slice window moves, so a hard-coded message
  id, topic count or tag prefix breaks on the next slice. Find the row by a query on its properties (`DemoDb.run` in
  tests without a Spring context, `springDB.run` otherwise) or create it as a fixture. The accounts `maxcom`, `svu`,
  `edo`, `JB`, `Shaman007`, `ivlad` are always in the slice (`--keep-user` defaults), but their score and `blocked`
  flag vary from slice to slice.
- The collation of the database differs between environments: the `postgres:16` image (CI, devcontainer) initializes
  the cluster with `en_US.utf8`, a database created otherwise may have another one (`C` in a Homebrew PostgreSQL). Under
  `en_US.utf8` punctuation is ignored first, so `ORDER BY value` puts `1984` before `-20`; under `C` it is the other way
  round. The order of an SQL `ORDER BY` is therefore not the order of Java strings: a test that needs rows in the order
  the application shows them takes that order from an SQL `ORDER BY`, and code that keeps database-sorted names in
  order does not re-sort them in Java.
- Liquibase migrations: add `sql/updates/YYYY-MM-DD-<name>.xml`. `sql/main.xml` uses `includeAll`, so there is nothing
  to register; the files apply in filename (date) order. `mvn liquibase:update` applies them (auto-runs before
  integration tests). Production uses profile `-P production` with `sql/production-liquibase.config`, which is
  **gitignored** and exists only on the prod host.
- Runtime config comes from the committed `WEB-INF/config.properties.dist` (always loaded). A local
  `src/main/webapp/WEB-INF/config.properties` (**gitignored**) is optional and only overrides values of `.dist`
  (`applicationContext.xml` loads both and ignores missing files). The devcontainer init creates a minimal one holding
  just the OpenSearch URL of the compose network.
- For the integration-test Jetty a third file, `src/test/resources/config-test.properties`, is copied into the exploded
  WAR's `WEB-INF/` at `pre-integration-test` (`maven-antrun-plugin`, execution `copy-test-config`) and overrides both. It
  sets `LoginDelayMin`/`LoginDelayMax` to 0: the random 1–3 s login and password-reset response delay would otherwise cost
  ~2 s per login in every web test. Keep the copy bound to `pre-integration-test`, never to `package` — `install_www`
  builds `clean package`, and the zero delay would reach production. The war plugin does not remove stale files, so the
  execution `remove-test-config` (`prepare-package`) deletes the file from the exploded WAR before every build and
  `install_www` excludes it from rsync as well.
- CI (`.github/workflows/it.yml`): PostgreSQL 16 service container + Temurin JDK 25, runs `mvn verify`.

### Devcontainer (Docker Compose: Maven + PostgreSQL 16 + OpenSearch 3.6)

```bash
devcontainer up                # also runs init-db.sh: creates users, rebuilds DB 'lor' from sql/demo.db,
                               # runs liquibase:update, creates WEB-INF/config.properties
devcontainer exec bash         # shell inside the container
devcontainer exec mvn verify   # run tests
devcontainer up --workspace-folder . --remove-existing-container   # rebuild from scratch (DB is reset)
```

### Development Web Server

```bash
mvn -DskipTests package jetty:run-war > server.log 2>&1 &
```

Server: http://127.0.0.1:8080/ — **must be restarted after a change in Scala or Java code.** Stop with `mvn jetty:stop`
(stopPort 9999). `jetty:run-war` takes the lifecycle through `package` first (unit tests included), so it rebuilds the
webapp before starting.

JS and CSS URLs carry a version stamp: `?<lor:assetVersion/>` (`WEB-INF/tags/assetVersion.tag`) prints the modification
time of the newest of the files listed in `AssetVersion.Files`; `urlrewrite.xml` serves assets with a query string using
`Cache-Control: max-age=315360000` (10 years). Nothing is substituted into JSPs at build time, so no `clean` is needed.
After an edit, with the server running:

- JS or SCSS: `mvn -DskipTests compile`, then reload the page. The server serves the static files straight from
  `target/lor-1.0-SNAPSHOT` and the page links to them under the new stamp — no `package`, no restart.
- JSP: `mvn -DskipTests package`, then reload the page. Jasper notices the changed file within a few seconds;
  no restart.
- Scala or Java: `mvn -DskipTests package`, then restart. A **deleted** source file needs `mvn clean` first: the
  incremental build leaves its stale `.class` in `target/classes`, and the removed bean stays registered.

A new file whose URL carries the stamp must be added to `AssetVersion.Files` — the stamp follows only the listed files.

All users in the test database have password `passwd`, except `anonymous` (empty password):
* maxcom: administrator, full permissions
* svu: moderator
* edo: user (score >= 50)

### JavaScript & CSS Build (Maven-only — no npm)

- CSS: `src/main/webapp/sass/*.scss` → `dart-sass-maven-plugin` compiles (COMPRESSED, no BOM); `maven-antrun-plugin`
  copies the committed syntax themes (`tango/syntax.css`, `waltz/syntax.css`, `black/ir_black.css`, `white2/idea.css`)
  into the webapp and concatenates per-theme `combined.css` (tango, waltz, black, white2, zomg_ponies, qrerror).
  Nothing minifies CSS beyond Sass itself: the WebJar stylesheets are already minified by their authors. A stylesheet
  joins `combined.css` only if it is listed in the `concat-theme-css` execution.
- JS: `closure-compiler-maven-plugin` merges `src/main/webapp/js/lor/*.js` into `lor.js` and minifies individual files
  (`markup-editor.js`, `add-form.js`, `realtime.js`, ...); WebJar JS libraries are unpacked and concatenated into
  `plugins.js` by `maven-antrun-plugin` at `compile` phase. A new file is shipped only if it is listed in the plugin's
  includes.
- The WebJar builds of `swiffy-slider` and of the `moment` ru locale are converted from ESM to classic scripts by
  regexes (`make-swiffy-classic`, `make-moment-ru-classic`); after a version bump the build fails if the minified shape
  has changed — adjust the regexes.
- Twemoji images: the `twemoji__api` WebJar carries only the script. The PNGs are not in git — `fetch-twemoji`
  (`maven-antrun-plugin`, `process-resources`) fetches the commit pinned by `twemoji.commit` from `jdecked/twemoji`
  with a shallow `git fetch` into the gitignored `.cache/` (survives `mvn clean`: network is needed only on the first
  build and after a bump, and `git` must be on the build host; git verifies the objects against the commit SHA, so
  there is no separate checksum), unpacks `assets/72x72` into `img/twemoji/${twemoji.version}/` of the exploded WAR
  and writes `js/twemoji-base.js` (`twemoji.base = "/img/twemoji/<version>/"`), which `concat-plugins-js` places right
  after `twemoji.min.js` in `plugins.js`. Change `twemoji.version` and `twemoji.commit` together: the build fails if
  the commit's `package.json` carries another version or if the base line is missing from `plugins.js`.
  `-Dtwemoji.url` points the fetch at a mirror or a local clone.
- The WAR excludes raw source CSS/JS (`warSourceExcludes`) — only processed copies ship. The pre-built
  `highlight.min.js` and `qrerror/good-penguin.png` are copied by `maven-antrun-plugin` at `process-resources`, so they
  are in place in a build without tests (`-DskipTests`) as well.
- The directories the dev server writes to (`target/uploads/{gallery,images,gallery/preview,photos}` for `upload.path`)
  are created by `maven-antrun-plugin` at `process-resources`; the application never creates them itself.
- Committed pre-built artifacts: `js/highlight.min.js` (rebuild via `./build-hljs <path-to-highlight.js-checkout>`),
  `js/script.min.js`.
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

### Ops Scripts (production)

- `./install_www` — full production deploy, run on the prod host (uses `sudo`): `./mvnw -T 1C -P production clean
  package`, installs `deploy/tomcat-opt.service` + `deploy/nginx.conf`, production Liquibase, rsync to
  `/var/lib/tomcat/webapps/ROOT`.
- `deploy/` — production configs: Tomcat `server.xml`, systemd unit, nginx.

## Code Style

- All source files carry the Apache License header (see existing files; `Copyright 1998-2026 Linux.org.ru`)
- Max line length 120 (Scalafmt, `.scalafmt.conf`); package structure `ru.org.linux.*`
- Scala compiles with **`-Werror -Wunused:all`** — unused imports/locals/params fail the build

### Scala (3.10)

- Follow `.scalafmt.conf` (scala3 dialect, new syntax: `rewrite.scala3.convertToNewSyntax`, optional braces removed)
- Strict logging: `com.typesafe.scalalogging.StrictLogging`
- `if then` / `if then else` without parens; indentation-based `match`; `end` markers where clarity benefits — scalafmt inserts them for constructs of 20+ lines when a file is formatted (not for a body that is a single expression, such as `AuthorizedOnly { … }`) and keeps hand-written ones
- Date ranges: compute boundaries with `LocalDate`/`ZonedDateTime` (e.g. `YearMonth.atDay(1).atStartOfDay(zone)`), convert to `OffsetDateTime` only at the JDBC boundary — `OffsetDateTime.plusMonths` keeps the old offset and leaves a one-hour hole when the zone offset changes across a month boundary
- Prefer `given`/`using`, extension methods, enums over sealed trait ADTs
- Constants: `UpperCamelCase`

### Java

- Nullness annotations: `@Nullable`/`@NonNull` from JSpecify (`org.jspecify:jspecify`, `org.jspecify.annotations`);
  JSR-305 `javax.annotation` and `org.springframework.lang` are not supported by Spring 7 — do **not** re-add
  `jsr305`/`javax.annotation-api`
- `Optional` instead of null returns; constructor injection over field injection
- Spring annotations (`@Repository`, `@Service`, `@Controller`); import order: java.*, javax.*, org.*, com.*, ru.*

### Testing

- MUnit (`munit.FunSuite`) only — JUnit is gone. Suffixes are load-bearing: `*Test`, `*IntegrationTest`, `*WebTest`
  (see test selection above); same package under `src/test/scala`. A helper class must not end in one of these
  suffixes, or Surefire/Failsafe will run it as a test
- Spring tests: mix in `SpringTestSupport` (`ru.org.linux.test`); for per-test rolled-back transactions mix in
  `TransactionalTestSupport` (analog of `@Transactional` + rollback). If a test overrides `beforeEach`/`afterEach`,
  it **must** call `super` — otherwise the test silently runs without a transaction
- Transactional test bodies must be synchronous (transaction is bound to the thread via ThreadLocal)
- `*WebTest` go through HTTP with the `WebHelper` trait (`ru.org.linux.test`: `doLogin`, `createTopic`, `postComment`,
  ...) and change the database for real — nothing is rolled back, so clean up what a test creates. A topic deleted by
  a moderator counts against its author's daily topic limit (`max(green stars, 2)` per section), which would break
  `createTopic` in every other test: call `WebHelper.markDeletedByAuthor`
- The default login of `WebHelper` (`doLogin()`, `authorized()`, `TestUser`) is a plain user found by query
  (`DemoDb.PlainUser`), not a fixed nick: a kept account may be blocked in the next slice, and logging in as a blocked
  user leaves the session unauthorized
- Integration tests require the database; OpenSearch tests use Testcontainers (Docker required)
- JS (`src/test/js`): `node:test` + `node:assert/strict`, no dependencies; cover `markup-editor.js`, `add-form.js`
  (loading order, inline form, image deletion), the websocket reconnect of `realtime.js` and the edit-history diff
  (`history-diff.js`). Editor tests go through
  the public API (`MarkupEditor`) with a fake textarea (`fake-textarea.js`); there is no DOM in Node, so the tests of
  `add-form.js` run it inside a function with stubbed `window`/`$script`/`$` and read the JSPs as text. The reconnect
  tests of `realtime.js` run it the same way with a fake `WebSocket` and `document` and `t.mock.timers`. The tests of
  `history-diff.js` additionally run the real diff2html bundle from `target/` (needs a build) in a `vm` context that
  forbids eval, as the CSP of the site does. Helpers must
  not be named `*.test.js`, the Maven run picks up only that pattern

### Form Binding & Client Errors

- `@Validated @ModelAttribute` **without** a following `Errors`/`BindingResult` parameter: binding and validation
  errors never reach the handler — Spring throws `MethodArgumentNotValidException` and `MvcClientErrorAdvice`
  answers with `errors/bad-parameter` (400)
- **With** an `Errors`/`BindingResult` parameter the handler runs even when binding failed, and a property that did
  not bind is `null` there. Check it before dereferencing and throw `ServletParameterException` when the form
  cannot be redisplayed with the error (`AddTopicController.requireGroup`), otherwise the NPE becomes a 500 and an
  exception report
- An exception thrown by a property editor (`@InitBinder`) does not propagate: Spring records it as a field error
  (`typeMismatch`/`methodInvocation`) and leaves the property `null`, so a controller-level `@ExceptionHandler` for
  that exception does not fire for a bad parameter value

### Database Access

- ScalikeJDBC; connections/transactions managed by Spring
- `SpringDB.run` — SQL with autocommit; `SpringDB.localTx` — inside a transaction
- Repository pattern with `@Repository`

## Project Structure

```
src/
├── main/
│   ├── scala/ru/org/linux/         # Scala sources (most business logic, by domain package)
│   ├── java/ru/org/linux/          # Java sources (smaller part)
│   └── webapp/                     # webapp root
│       ├── WEB-INF/                # jsp/, tags, Spring XML configs, web.xml, urlrewrite.xml, config.properties[.dist]
│       ├── js/                     # JS sources; js/lor/ → merged into lor.js
│       ├── sass/                   # SASS sources (compiled to per-theme CSS)
│       ├── help/                   # Help pages (markdown; a page is served only if listed in HelpController.HelpPages)
│       ├── black|tango|waltz|white2|zomg_ponies/   # theme assets
│       └── qrerror/                # standalone 502 page for CDN (self-contained)
├── test/
│   ├── scala/ru/org/linux/         # Scala tests (MUnit); no src/test/java
│   ├── js/                         # JS tests (node:test)
│   └── resources/                  # test configs (common.xml, database*.xml), config-test.properties, log4j2-test.xml
sql/                                # liquibase (main.xml, updates/); demo.db and make-demo-db.sh that builds it
doc/                                # docs: data retention rules, demo.db rules, markup editor and inline comment form, edit-history diff
.devcontainer/                      # Docker Compose dev environment + init-db.sh
deploy/                             # production configs: Tomcat, systemd unit, nginx
```

## Git & Commit Rules

* **Wait for Approval:** Do not commit or push changes without explicit user confirmation.
* Update the copyright year in all modified files to 2026.

## To LLM

Update this file if the changes you have done are worth updating here. The intent of this file is to give you a rough
idea of the project, from where you can explore further, if needed. Implementation details do not belong here: the
markup editor, the inline comment form and the image deletion of the edit form are described in `doc/markup-editor.md`,
the diff on the edit-history page in `doc/history-diff.md` — update those documents instead.
