# Параллельные worktree

Несколько git worktree можно собирать, тестировать и показывать dev-сервером одновременно: у каждого свои порты Jetty и
своя база. `AGENTS.md` хранит краткую сводку; механизм и правила описаны здесь.

## Как пользоваться

```bash
git worktree add ../lorsource-foo -b foo
cd ../lorsource-foo
./worktree-init                              # один раз; повторный запуск ничего не меняет
mvn verify                                   # как обычно: порт и база подхватываются сами
mvn -DskipTests package jetty:run-war        # dev-сервер на своём порту
```

Для worktree, созданных инструментами вроде OpenCode вне каталога репозитория, — то же самое: скрипт запускается из
корня worktree.

| Команда | Что делает |
|---|---|
| `./worktree-init` | настраивает среду worktree: порты, файлы конфигурации, база, затем `mvn liquibase:update` |
| `./worktree-init --reset-db` | пересоздать базу из шаблона и очистить `target/uploads` — после правки уже применённой миграции (иначе Liquibase падает на контрольной сумме) или после нового слепка |
| `./worktree-init --no-migrate` | то же без `liquibase:update` |
| `./worktree-init --prune` | удалить базы worktree, которых больше нет; запускается откуда угодно в репозитории |

В основном checkout скрипт отказывается запускаться: там остаются порты 8080/9999 и база `lor`, как в CI и
devcontainer, и ничего из описанного ниже не создаётся.

## Что изолируется

| Что | Основной checkout | Worktree | Где задано |
|---|---|---|---|
| HTTP-порт Jetty (dev-сервер и тестовый) | 8080 | `8100 + N` | `lor.http.port` в `pom.xml`; worktree переопределяет в `.mvn/maven.config` |
| Stop-порт `jetty:stop` | 9999 | `9900 + N` | `lor.stop.port`, там же |
| База | `lor` | `lor_<имя>` | `jdbc.url` в `config.properties.dist`; worktree — в `config.properties`, для Liquibase — `-Dliquibase.url` в `.mvn/maven.config` |
| `MainUrl`, `SecureUrl`, `WSUrl` | `http://127.0.0.1:8080/` | `http://127.0.0.1:<порт>/` | `config.properties` worktree |
| OpenSearch | общий | общий | `Elasticsearch` из `config.properties.dist` |

Часть была изолирована и раньше: `target/` — а с ним `upload.path`, `activemq.path` и `HTMLPathPrefix`, они
относительные, — и встроенный ActiveMQ (`vm://localhost`). `mvn test` в базу и порты не ходит: из `*Test` Spring-контекст
есть только у `HelpControllerTest` и `UserTagServiceTest`, оба с моками, поэтому юнит-тесты разных worktree идут параллельно
без всякой настройки.

## Как это устроено

`worktree-init` (корень репозитория, POSIX sh) по имени каталога worktree:

1. **Имя базы** — имя каталога без префикса `lorsource-`, только `[a-z0-9_]`: `lorsource-sast` → `lor_sast`,
   `…/worktree/<hash>/foo` → `lor_foo`. Идентификатор PostgreSQL — до 63 байт, имя обрезается.
2. **Номер N** — наименьший свободный: порт `8100 + N` не занят в `.mvn/maven.config` других worktree (список —
   `git worktree list`) и оба порта никто не слушает (`lsof`; без него проверка портов пропускается). Одновременные запуски
   не должны выбрать один номер, поэтому выделение идёт под каталогом-замком в `$TMPDIR`.
3. **`.mvn/maven.config`** (gitignored) — три свойства, по одному в строке:

   ```
   -Dlor.http.port=8101
   -Dlor.stop.port=9901
   -Dliquibase.url=jdbc:postgresql://postgres:5432/lor_foo
   ```

   Maven читает файл при каждом запуске в каталоге проекта, поэтому `mvn verify`, `jetty:run-war` и `jetty:stop` работают
   без флагов. Порты Jetty-плагина переопределяются только так: у `httpConnector/port` и `stopPort` нет user-property, в
   `pom.xml` они берутся из свойств `lor.http.port` и `lor.stop.port` со значениями по умолчанию 8080 и 9999.
   `-Dliquibase.url` побеждает `sql/liquibase.config`: плагин берёт из файла только то, что не задано иначе, а продакшен
   (`install_www`) этот параметр не передаёт — там всё по-прежнему решает `production-liquibase.config`.
4. **`WEB-INF/config.properties`** (gitignored) — `jdbc.url`, `MainUrl`, `SecureUrl`, `WSUrl`; остальные ключи файла, если
   он уже был, сохраняются. Файл читают все, кому нужны адреса и база: приложение на dev-сервере и под тестовым Jetty
   (локальный файл попадает в exploded WAR), тестовые Spring-контексты (`database*.xml` через `app-properties.xml`),
   `DemoDb` и `WebHelper` (`MainUrl`). `upload.path` в локальном файле не нужен: и приложение, и
   `sql/place-demo-images.sh` берут его из `config.properties.dist`, так что placeholder-ы раскладываются в
   `target/uploads` своего worktree. Хост остаётся `127.0.0.1`: `FloodProtector` и `SearchRateLimiter` отключаются по
   имени хоста, и тесты на это рассчитаны.
5. **База** — клон шаблона, `CREATE DATABASE … TEMPLATE`; путь worktree записывается в комментарий базы, поэтому чужую
   базу с тем же именем скрипт не займёт.
6. **`mvn liquibase:update`** — иначе dev-сервер, который миграции не запускает, стартует на пустой схеме.

Порты из `maven.config` и `MainUrl` из `config.properties` обязаны совпадать. Maven передаёт `-D` в JVM тестов, и
`WebHelper` сверяет `lor.http.port` с портом `MainUrl`: при расхождении каждый веб-тест падает с объяснением, а не с
отказом соединения.

## База

Шаблон `lor_demo` — `sql/demo.db`, загруженный так же, как `.devcontainer/init-db.sh` загружает `lor`: базу создаёт
владелец схемы из `sql/liquibase.config`, расширения `hstore` и `fuzzystrmatch` — тот, кто запускает скрипт, дамп
загружает владелец. Шаблон создаётся при первом запуске и пересоздаётся, когда изменяется `sql/demo.db`: SHA-256 слепка
хранится в комментарии базы. Базы уже настроенных worktree при этом остаются от старого слепка — пересоздайте их
(`--reset-db`).

К шаблону никто не должен подключаться: PostgreSQL отказывает в `CREATE DATABASE … TEMPLATE`, пока у шаблона есть
клиенты. Поэтому в `jdbc.url` шаблон не указывают никогда.

В слепке уже есть `databasechangelog` (`doc/demo-db.md`), так что на новом клоне миграций обычно нет; Liquibase докатывает
только changeset'ы самой ветки.

`--reset-db` очищает и `target/uploads`: последовательность `images_id_seq` в слепке начинается заново, и каталоги прошлых
загрузок заставляют приложение отвечать 500 на сохранении картинки (`doc/demo-db.md`).

Реквизиты подключения — `PGHOST` (по умолчанию `postgres`), `PGUSER`, `PGPASSWORD`, как у `psql`. Роли `maxcom`,
`linuxweb`, `jamwiki` должны существовать. Для создания шаблона нужен суперпользователь (расширения), для клонирования —
право `CREATEDB`.

## Уборка

Удалённый worktree (`git worktree remove`) оставляет свою базу: `./worktree-init --prune` обходит базы с комментарием
скрипта и удаляет те, чьего каталога больше нет. Каталог, удалённый без `git worktree remove`, ещё числится в
`git worktree list` — сначала нужен `git worktree prune`. Номер порта освобождается вместе с `maven.config` удалённого
каталога.

## Ограничения

- OpenSearch общий: dev-серверы всех worktree пишут в один индекс `messages`, так что поиск в dev-сервере может показать
  данные другого worktree, а после изменения маппинга индекс нужно пересоздавать. Интеграционные тесты от этого не зависят:
  они поднимают свой контейнер (Testcontainers).
- Внутри одного worktree dev-сервер и тестовый Jetty делят порт: перед `mvn verify` dev-сервер останавливают.
- Devcontainer сюда не рассчитан: в него смонтирован только основной checkout.
- Первая сборка в новом worktree долгая: полная компиляция Scala, установка Node и загрузка Twemoji (нужна сеть).
- `~/.m2` у всех worktree общий; параллельные сборки делят одни и те же файлы репозитория.
- `AGENTS.md` в worktree — снимок на момент ветвления: изменения `master` в него не приходят, инструменты следят только
  за файлом своего checkout. Перед первым коммитом `git log HEAD..master -- AGENTS.md` показывает, что master добавил
  с тех пор.
- Порт dev-сервера и тестового Jetty — в `.mvn/maven.config` этого worktree, это никогда не 8080: читайте файл, а не
  вывод `./worktree-init`, которого новая сессия не видела.
