# AGENTS.md - Development Guide for Linux.org.ru

## Project Overview

Java 25 + Scala 3.10 web application (WAR) for Linux.org.ru. Mixed-language codebase: most code is Scala
(`src/main/scala`), some Java (`src/main/java`), JSP views (`src/main/webapp/WEB-INF/jsp`). All tests are Scala.

Stack: Maven (≥3.9.13, enforcer-checked; `./mvnw` wrapper available), Spring Framework 7.x + Spring Security 7.x — two
different pom properties, `dependency.spring.version` and `spring.security.version` — ScalikeJDBC 4.x, PostgreSQL 18,
OpenSearch 3.x (client `opensearch-java`), embedded ActiveMQ, Apache Pekko for async, Log4j2.

**Important:** Spring beans are wired via XML in `src/main/webapp/WEB-INF/` (`applicationContext.xml`,
`springapp-servlet.xml`, `springapp-security.xml`) plus Scala config classes (`SpringSecurityConfiguration.scala`,
`PekkoConfiguration.scala`, ...). Do not assume annotation-only wiring. The root context (`applicationContext.xml`)
scans `ru.org.linux` for every bean but `@Controller`, the servlet context (`springapp-servlet.xml`) scans only
`@Controller`; the root scan also skips class names matching `.*Test.*`. The site is sessionless:
`springapp-security.xml` sets `create-session="stateless"` and nothing may create an `HttpSession`
(`SessionlessWebTest` fails on a `JSESSIONID` cookie). The remember-me filter is therefore an explicit bean there:
the `<remember-me>` element would bring a session-backed context repository.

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
`scalafmt --check` only verifies); the formatter version is pinned in `.scalafmt.conf`. A commit that reformats
the whole tree is listed in the root `.git-blame-ignore-revs` — with the full 40-char hash, the file is also read
by GitHub — and such commits should only contain mechanical formatting, with any semantic fixes done separately.
`git config blame.ignoreRevsFile .git-blame-ignore-revs` activates the file for blame; the setting is not versioned,
every checkout sets it itself.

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
skipping the Jetty/Liquibase lifecycle — but PostgreSQL must still be up; a pattern catches `*WebTest` as well. `*WebTest`
classes speak HTTP to the app's `MainUrl` (`http://127.0.0.1:8080/` unless a worktree overrides it) and need a server
there — the test Jetty of the full lifecycle below, or the dev server (`doc/dev-server.md`).

**Run integration tests / a single one:**
```bash
mvn integration-test
mvn integration-test -Dit.test=TopicControllerIntegrationTest
```
`integration-test` passes through the `test` phase, so the unit suite runs first;
`-Dtest=NONE -Dsurefire.failIfNoSpecifiedTests=false` leaves it out.

**Run everything:** `mvn verify`

`mvn verify` lifecycle (all automatic, per pom.xml):
1. Liquibase `update` (phase `pre-integration-test`)
2. Jetty starts the built webapp on port `lor.http.port` — 8080 unless a worktree overrides it (`pre-integration-test`)
3. Failsafe runs `*IntegrationTest` (Spring context, DB) and `*WebTest` (HTTP against the live Jetty)
4. Jetty stops (`post-integration-test`)

The test Jetty binds the same HTTP port as the dev server — stop the dev server before `mvn verify`.

Test stdout/stderr is redirected to files (`redirectTestOutputToFile`), not the console — look in
`target/surefire-reports/<Class>-output.txt` (unit) and `target/failsafe-reports/<Class>-output.txt` (integration)
when debugging.

Mockito (5.x) creates mocks through the inline mock maker and must be a Java agent of the test JVM: since JDK 21 the JDK
warns about an agent that attaches itself and is going to forbid it. Surefire and Failsafe pass it in `argLine`
(`-javaagent:${org.mockito:mockito-core:jar}`; `dependency:properties` computes the path) — keep it when editing those
lines. A JVM started without it, such as a test run from an IDE, falls back to self-attaching: that works only while
the JDK still allows it, with a warning in the output.

**JS tests:** `src/test/js/*.test.js` (`node:test`, no npm) run in `mvn test` right before Surefire and without Maven
with `node/node --test src/test/js/` — the Node the first build downloads into `node/`. How the tests load code that
needs a DOM, where their report goes and what a Linux build host needs: `doc/js-build.md` (JS tests and Node).

### Database & Environment Prerequisites

- Integration tests and the dev server need PostgreSQL with **hostname `postgres` resolvable** — the JDBC URL
  `jdbc:postgresql://postgres:5432/lor` is hard-coded as `jdbc.url` in `WEB-INF/config.properties.dist`, which the app,
  the test contexts (`database*.xml`) and `DemoDb` read, and as `url` in `sql/liquibase.config` (owner
  `maxcom`/`maxcom`). Devcontainer and CI provide this host; on bare metal add a `postgres` alias (e.g. in
  `/etc/hosts` → 127.0.0.1).
- Database `lor` must exist with extensions `hstore` and `fuzzystrmatch`, loaded from `sql/demo.db`, with users
  `maxcom`, `linuxweb`, `jamwiki` (created by `.devcontainer/init-db.sh`; CI in `.github/workflows/it.yml` mirrors it).
- `sql/demo.db` is built from a production dump by `sql/make-demo-db.sh` (rules in `doc/demo-db.md`): the public data
  of one month five years ago plus its authors without personal data. The slice script grants the app role `linuxweb`
  its privileges, leaves the password of `anonymous` empty (the app recognises the anonymous user by it) and drops
  the extensions the test loaders cannot create — all three are part of the snapshot, not of the migrations.
- The images of demo.db are placeholders: every build lays them out into `target/uploads/images/<id>/`
  (`sql/place-demo-images.sh`, `process-resources`; the `production` profile skips it). The script leaves an existing
  `images/<id>/` alone, and an extension without a placeholder stops the build (`doc/demo-db.md`, «Картинки»).
- Tests do not pin rows of demo.db: the snapshot is regenerated and the slice window moves, so a hard-coded message
  id, topic count or tag prefix breaks on the next slice. Find the row by a query on its properties (`DemoDb.run` in
  tests without a Spring context, `springDB.run` otherwise) or create it as a fixture. The accounts `maxcom`, `svu`,
  `edo`, `JB`, `Shaman007`, `ivlad` are always in the slice (`--keep-user` defaults), but their score and `blocked`
  flag vary from slice to slice.
- The collation of the database differs between environments: the `postgres:18` image (CI, devcontainer) initializes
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
  just the OpenSearch URL of the compose network; `worktree-init` creates one with the ports and database of a worktree
  (see Worktrees).
- For the integration-test Jetty a third file, `src/test/resources/config-test.properties`, is copied into the exploded
  WAR's `WEB-INF/` at `pre-integration-test` (`maven-antrun-plugin`, execution `copy-test-config`) and overrides both. It
  sets `LoginDelayMin`/`LoginDelayMax` to 0: the random 1–3 s login and password-reset response delay would otherwise cost
  ~2 s per login in every web test. Keep the copy bound to `pre-integration-test`, never to `package` — `install_www`
  builds `clean package`, and the zero delay would reach production. The war plugin does not remove stale files, so the
  execution `remove-test-config` (`prepare-package`) deletes the file from the exploded WAR before every build and
  `install_www` excludes it from rsync as well.
- CI (`.github/workflows/it.yml`): PostgreSQL 18 service container + Temurin JDK 25, runs `mvn verify`.

### Devcontainer (Docker Compose: Maven + PostgreSQL 18 + OpenSearch 3.6)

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

Server: http://127.0.0.1:8080/ — in a worktree, the `lor.http.port` of its `.mvn/maven.config`. **The server must be
restarted after a change in Scala or Java code.** Stop with `mvn jetty:stop`
(stopPort 9999). `jetty:run-war` takes the lifecycle through `package` first (unit tests included), so it rebuilds the
webapp before starting. Waiting until the server answers, a restart, its log, one `*WebTest` against it and a screenshot
of a page: `doc/dev-server.md`. The demo data has no fresh topic, hence no reply form — what to create before a manual
check: `doc/demo-db.md` («Ручная проверка на демо-данных»).

JS and CSS URLs carry a version stamp computed from the files listed in `AssetVersion.Files` (`doc/js-build.md`); a new
file whose URL carries the stamp must be added there. After an edit, with the server running:

- JS or SCSS: `mvn -DskipTests compile`, then reload the page. The server serves the static files straight from
  `target/lor-1.0-SNAPSHOT` and the page links to them under the new stamp — no `package`, no restart.
- JSP: `mvn -DskipTests package`, then reload the page. Jasper notices the changed file within a few seconds;
  no restart. The dev server is the one runtime that compiles JSP at runtime (see below).
- Scala or Java: `mvn -DskipTests package`, then restart. A **deleted** source file needs `mvn clean` first: the
  incremental build leaves its stale `.class` in `target/classes`, and the removed bean stays registered.

The assembled webapp (`target/lor-1.0-SNAPSHOT`) always carries the descriptor merged by
`jetty-ee11-jspc-maven-plugin` as its `WEB-INF/web.xml`: the servlet mappings of the precompiled JSPs plus
`org.eclipse.jetty.jsp.precompiled`. That is what `mvn verify` (the test Jetty) and production (Tomcat) run — Jasper
compiles nothing there. Only the dev server differs: the `default-cli` execution of `jetty-ee11-maven-plugin` points
`<webApp><descriptor>` at the source `WEB-INF/web.xml`, which is what keeps the JSP edit flow above working.
`check-precompiled-webxml` (maven-antrun-plugin, phase `package`) fails the build when the merged descriptor did not
reach the webapp. The precompiled classes are tied to the Jasper generation of the build
(`ee11.jsp.impl.version` of `jetty.version`, a Tomcat 11.0.x Jasper): another Tomcat major version in production needs
a build with the matching Jetty ee profile.

All users in the test database have password `passwd`, except `anonymous` (empty password):
* maxcom: administrator, full permissions
* svu: moderator
* edo: user (score >= 50)

### Worktrees

Several git worktrees can be built, tested and served at the same time, each with its own Jetty ports and its own
database: run `./worktree-init` once in a new worktree — never in the main checkout, which keeps the defaults
8080/9999 and `lor` — after that plain `mvn` works there as usual. `./worktree-init --reset-db` returns the worktree
database to the snapshot, `./worktree-init --prune` drops the databases of worktrees that no longer exist. `mvn test`
needs none of this. OpenSearch stays shared. In a worktree, the ports live in `.mvn/maven.config` (never 8080) and
`AGENTS.md` is a snapshot of the branch point: before the first commit, `git log HEAD..master -- AGENTS.md` lists what
master added since. Details: `doc/worktrees.md`.

### JavaScript & CSS Build (Maven-only — no npm)

JS and CSS are built by plain Maven plugins, no npm: Sass compiles the themes, Closure Compiler merges
`src/main/webapp/js/lor/*.js` into `lor.js` and minifies individual files, WebJar libraries are concatenated into
`plugins.js`; `mvn compile` rebuilds the processed JS and CSS. A new file is shipped only if it is listed in the
build plugin's includes. The full pipeline — per-theme `combined.css`, WebJar ESM conversions, the Twemoji fetch,
what ships in the WAR, pre-built artifacts — is described in `doc/js-build.md`; read it before changing the build,
adding JS/CSS files or bumping a JS library. Before changing `add-form.js`, `markup-editor.js` or the forms that load
them read `doc/markup-editor.md`; before changing `history.jsp` or `history-diff.js` — `doc/history-diff.md`.

### Ops Scripts (production)

- `./install_www` — full production deploy, run on the prod host (uses `sudo`): `./mvnw -T 1C -P production clean
  package`, installs `deploy/tomcat-opt.service` + `deploy/nginx.conf`, production Liquibase, rsync to
  `/var/lib/tomcat/webapps/ROOT`.
- `deploy/` — production configs: Tomcat `server.xml`, systemd unit, nginx.
- `sql/year-stats.sh <db> <year>` — the site's statistics for a year (top authors, topics, tags, reactions) as
  Markdown for a forum post; runs against a copy of the production database with the credentials of psql (`PGHOST`,
  `PGUSER`, `PGPASSWORD`) and writes `stats-<year>.md`. Nicks come out as `@nick` mentions, so posting the result
  notifies everyone in the lists.

## Code Style

- All source files carry the Apache License header (see existing files; `Copyright 1998-2027 Linux.org.ru`)
- Max line length 120 (Scalafmt, `.scalafmt.conf`); package structure `ru.org.linux.*`
- Scala compiles with **`-Werror -Wunused:all`** — unused imports/locals/params fail the build

### Scala (3.10)

- Follow `.scalafmt.conf` (scala3 dialect, new syntax: `rewrite.scala3.convertToNewSyntax`, optional braces removed)
- Strict logging: `com.typesafe.scalalogging.StrictLogging` — except in servlet filters, which already have a `logger`
  from `GenericFilterBean` (`CommonContextFilter`); mixing the trait in there fails the build
- An empty lambda body is `_ => ()`: scalafmt 3.11.5 turns `{ _ => }` into code without a body or crashes on it
- `assert` and `assume` always run: Scala 3 has no flag that compiles them out, and `require` differs only by the
  exception (`IllegalArgumentException` instead of `AssertionError`)
- `if then` / `if then else` without parens; indentation-based `match`; `end` markers where clarity benefits — scalafmt inserts them for constructs of 20+ lines when a file is formatted (not for a body that is a single expression, such as `AuthorizedOnly { … }`) and keeps hand-written ones
- Date ranges: compute boundaries with `LocalDate`/`ZonedDateTime` (e.g. `YearMonth.atDay(1).atStartOfDay(zone)`), convert to `OffsetDateTime` only at the JDBC boundary — `OffsetDateTime.plusMonths` keeps the old offset and leaves a one-hour hole when the zone offset changes across a month boundary
- A test of code that decides with `date.plusMonths(n)` must not derive its boundary input as `now.minusMonths(n)` with a small margin: at the end of a month the two are not inverses (31 Dec − 6 months = 30 Jun, but 30 Jun + 6 months = 30 Dec), so the input lands on the wrong side of the threshold and the test fails on a few days of the year — `DeregisterCheckerTest` did on 31 Dec. Count such dates from the first day of a month, where no day is clamped
- Prefer `given`/`using`, extension methods, enums over sealed trait ADTs
- Constants: `UpperCamelCase`

### Java

- Nullness annotations: `@Nullable`/`@NonNull` from JSpecify (`org.jspecify:jspecify`, `org.jspecify.annotations`);
  JSR-305 `javax.annotation` and `org.springframework.lang` are not supported by Spring 7 — do **not** re-add
  `jsr305`/`javax.annotation-api`
- `Optional` instead of null returns; constructor injection over field injection
- Spring annotations (`@Repository`, `@Service`, `@Controller`); import order: java.*, javax.*, org.*, com.*, ru.*

### Rights Checkers

Whether a user may act is decided by a checker in `ru.org.linux.rights`, a chain of `Unrestricted.restrict(condition,
"reason")` calls closed with `.seal`; the controller and the code that shows or hides the control call the same checker
(`ResolveChecker`: `ResolveController` and the topic menu). Start from a sibling (`AddCommentChecker`, `VoteChecker`,
`EditTopicChecker`) and keep its order and its restrictions: the state of the entity first (deleted, expired, draft),
then its rules, then `FrozenUserChecker.checkChain` and `IpBlockChecker.checkChain`, then who is asking. The reason
reaches the user — name the fact and who is allowed («топик удален», «только для автора или модератора»).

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
- A Mockito mock answers `null` to a method that returns a Scala `Option`, not `None`: `Option.flatMap` over that answer
  gives a `null` Option, and the next `.isEmpty`/`.map` is an NPE. Stub the empty answer in `beforeEach`
  (`when(tagService.getTagInfo(any[String](), anyBoolean())).thenReturn(None)` in `TopicListControllerIntegrationTest`);
  a test that needs a value overrides it
- A mock that is a bean of a test XML context is created by `ru.org.linux.test.MockFactory` (`factory-method="mock"`,
  the class name in `constructor-arg`), not by `org.mockito.Mockito`: Spring picks a factory method by the argument
  types, a String argument fits the varargs `mock(T*)` — the empty varargs Mockito uses for type inference — as well
  as `mock(Class[T])`, and the first one it tries rejects the argument. In Scala `Mockito.mock(classOf[X])` is resolved
  by the compiler and needs no such care
- The security chain of `springapp-security.xml` runs only in the webapp on the test Jetty: `*WebTest` exercise it,
  `*IntegrationTest` contexts do not load it (`RequestOriginWiringTest` checks the XML as text)
- Assert the view name a controller returns (`view().name(...)`): MockMvc does not render JSPs, and on the server a
  forward to a missing JSP is the container's own 404 page, not an exception — `HelpControllerTest` passed for years on
  `status().is(404)` while the view did not exist
- JS (`src/test/js`): `node:test` + `node:assert/strict`, no dependencies, no DOM — how each script is loaded and
  stubbed is in `doc/js-build.md` (JS tests and Node); which test covers what, in the docs of the components
  (`doc/markup-editor.md`, `doc/history-diff.md`). Helpers must not be named `*.test.js`, the Maven run picks up only
  that pattern

### CSRF

- Protection is a request-origin check: `RequestOriginFilter` (`ru.org.linux.csrf`) verifies the headers the browser sets
  itself on every non-safe request; a request that fails gets 403. The check cannot be switched off — there is no
  property for it
- There is no CSRF token. `<csrf disabled="true"/>` in `springapp-security.xml` must stay: without the element the
  Spring Security namespace enables `CsrfFilter` with an `HttpSession` token repository. Do not reintroduce the
  `CSRF_TOKEN` cookie, a `csrf` request parameter or `_csrf` in a JSP; the stale cookie of returning visitors is deleted
  by `RequestOriginFilter`
- `remember_me` is issued with `SameSite=Lax` — a second layer behind the origin check. Its kind, 365 days or a session
  cookie, is chosen by the «Запомнить меня на этом устройстве» checkbox of the login and activation forms
  (`remember-me.tag`); a password change re-issues the same kind (`isSessionLogin`)
- `WebHelper.backend` sends `Origin` on every non-safe request like a browser; tests of the rejection and of the
  `Referer` fallback go through `WebHelper.rawBackend`. The policy, the log format, why the token was dropped and the
  rollout are in `doc/csrf.md`
- State-changing handlers must stay on non-safe methods: the check ignores `GET`, `HEAD`, `OPTIONS` and `TRACE`, and a
  top-level GET navigation carries the login cookie even from another site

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

### JSP

- An optional attribute that the caller of a tag file does not pass is not empty: EL inside the tag file goes on to the
  request attributes and finds the model attribute of the same name (`groupinfo.tag` rendered the active tags of the
  model when `group-new.jsp` passed no `activeTags`). To switch such a fragment off, pass an empty value explicitly
  (`activeTags="${[]}"`)
- `<spring:param>` leaves `+` in a value as it is, and the container decodes it as a space: a tag named `c++` in `tag=`
  turns into `c  ` and is not found (404). Tag names in a query string go through `<c:param>` (JSTL encodes with
  `URLEncoder`: `+` → `%2B`) or are encoded in the controller

### Pagination

- A list page shows «следующие» only when the next page exists: fetch `pageSize + 1` rows and hand them to
  `Page.of(rows, pageSize)` (`ru.org.linux.util`); the link comes from `hasMore`. A full page is not evidence of a next
  one — the last page may be full, and the link from it led to an empty list or to 404
- Lists whose empty page is a 404 (`/people/{nick}/`, the topic list of a tag) must never link past their end; the list
  methods of `GroupListDao` take `extra` for the spare row
- Topic lists are paged down to `TopicListService.MaxOffset`: `TopicListService.fixOffset` clamps the offset and the
  link disappears at the same value — keep the two in one place, not as a literal in a JSP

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
│   └── resources/                  # test configs (common.xml, app-properties.xml, database*.xml), config-test.properties, log4j2-test.xml
sql/                                # liquibase (main.xml, updates/); demo.db and make-demo-db.sh that builds it; demo-images/
                                    # placeholders and place-demo-images.sh that lays them out
doc/                                # docs: data retention rules, demo.db rules, JS/CSS build, markup editor and inline comment form, edit-history diff, CSRF request-origin check, parallel worktrees, dev server
.devcontainer/                      # Docker Compose dev environment + init-db.sh
deploy/                             # production configs: Tomcat, systemd unit, nginx
```

## Git & Commit Rules

* **Wait for Approval:** Do not push changes without explicit user confirmation.
* **Commits are allowed:** Create local commits without asking for confirmation — approval is only required for `git push`.
* Update the copyright year in all modified files to 2027.

### Commit Message

A commit message describes the change; what the routine checks reported is not part of it:

* **Test totals:** how many tests a suite passed as a whole — unit, integration, web or JS, from `mvn verify` or
  from what a targeted run prints on the way — belongs only in a commit that changes the test infrastructure. Any
  other commit mentions only the tests of the change itself: the ones it adds or changes.
* **scalafmt:** a remark that files of the project do not follow the scalafmt format belongs only in a commit that
  changes `.scalafmt.conf` or the formatting infrastructure.
* **`mvn verify`:** do not state that the code was checked with it, nor that it was not. A check beyond the standard
  build — for example a test in a real browser — is worth a line: what was checked and with what result.

## To LLM

Update this file if the changes you have done are worth updating here. The intent of this file is to give you a rough
idea of the project, from where you can explore further, if needed. A rule with its reason belongs here; implementation
details and the current state of a rollout do not — the state is false a few days later. The JS/CSS build pipeline is
described in `doc/js-build.md`, the markup editor, the inline comment form and the image deletion of the edit form in
`doc/markup-editor.md`, the diff on the edit-history page in `doc/history-diff.md`, the request-origin check that
protects the site from CSRF in `doc/csrf.md`, the ports and databases of parallel worktrees in `doc/worktrees.md`, the
dev server in `doc/dev-server.md` — update those documents instead.
