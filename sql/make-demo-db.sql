--
-- Copyright 1998-2026 Linux.org.ru
--    Licensed under the Apache License, Version 2.0 (the "License");
--    you may not use this file except in compliance with the License.
--    You may obtain a copy of the License at
--
--        http://www.apache.org/licenses/LICENSE-2.0
--
--    Unless required by applicable law or agreed to in writing, software
--    distributed under the License is distributed on an "AS IS" BASIS,
--    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
--    See the License for the specific language governing permissions and
--    limitations under the License.
--

-- Приводит восстановленную копию production к виду demo.db: публичные данные за один месяц,
-- их авторы без личных данных и права роли приложения. Правила описаны в doc/demo-db.md.
--
-- Запускается скриптом make-demo-db.sh внутри контейнера postgres:16:
--   psql -X -U maxcom -d lor -v ON_ERROR_STOP=1 [-v month=YYYY-MM] [-v tz=Europe/Moscow] \
--        [-v keep_users=nick1,nick2] [-v dry_run=1] -f make-demo-db.sql
-- Переменные, не переданные вызывающему, получают значения по умолчанию (см. ниже).
--
-- Всё выполняется в одной транзакции: при любой ошибке, включая невыполненную самопроверку,
-- база остаётся в исходном виде. При dry_run=1 транзакция откатывается в любом случае.

\set ON_ERROR_STOP on
\pset pager off
\pset format unaligned
\pset tuples_only on

\if :{?month}
\else
  \set month ''
\endif
\if :{?tz}
\else
  \set tz 'Europe/Moscow'
\endif
\if :{?keep_users}
\else
  \set keep_users 'maxcom,svu,edo,JB,Shaman007,ivlad'
\endif
\if :{?dry_run}
\else
  \set dry_run 0
\endif
-- Таблицы, данные которых make-demo-db.sh не восстанавливает из дампа: срез всё равно очищает их
-- целиком. Самопроверка требует, чтобы они были пусты, поэтому таблица, попавшая в список
-- по ошибке, завалит транзакцию, а не оставит demo без данных.
\if :{?restore_skip_tables}
\else
  \set restore_skip_tables ''
\endif

-- bcrypt("passwd"), стоимость 10. Хеш выработан PasswordEncoderImpl приложения;
-- соответствие паролю проверяет DemoPasswordTest.
\set passwd_hash '$2a$10$XF69u4fxOz5mr7qQXqWJEOJy9nkEl8xp/PT.4oDhbFa4a7UgmlXV6'

\echo [1/8] параметры среза (подсчёт строк в больших таблицах занимает около минуты)
BEGIN;

SET LOCAL TIME ZONE :'tz';
SET LOCAL work_mem = '256MB';

CREATE TEMP TABLE demo_params ON COMMIT DROP AS
WITH p AS (
  SELECT COALESCE(NULLIF(:'month', ''),
                  to_char(date_trunc('month',
                                     (now() AT TIME ZONE :'tz')::timestamp - interval '5 years'),
                          'YYYY-MM')) AS month,
         array_remove(string_to_array(:'keep_users', ','), '') AS keep_users,
         :'passwd_hash' AS passwd_hash,
         string_to_array(:'restore_skip_tables', ' ') AS restore_skip
)
SELECT month,
       keep_users,
       passwd_hash,
       restore_skip,
       (date_trunc('month', (month || '-01')::date)::timestamp AT TIME ZONE :'tz') AS start,
       ((date_trunc('month', (month || '-01')::date) + interval '1 month')::timestamp
         AT TIME ZONE :'tz') AS "end"
FROM p;

SELECT format('месяц среза: %s, границы %s — %s (%s)', month, "start", "end", :'tz')
FROM demo_params;

SELECT 'оставляем без сообщений: ' || array_to_string(keep_users, ', ') FROM demo_params;

-- Агрегатный запрос без GROUP BY всегда возвращает строку, поэтому HAVING, а не пустая печать.
SELECT 'ВНИМАНИЕ: в базе нет пользователей из keep_users: ' || string_agg(wanted.nick, ', ')
FROM unnest((SELECT keep_users FROM demo_params)) AS wanted(nick)
WHERE NOT EXISTS (SELECT 1 FROM users WHERE users.nick = wanted.nick)
HAVING string_agg(wanted.nick, ', ') IS NOT NULL;

SELECT format('исходно: темы=%s комментарии=%s msgbase=%s пользователи=%s теги=%s',
              (SELECT count(*) FROM topics), (SELECT count(*) FROM comments),
              (SELECT count(*) FROM msgbase), (SELECT count(*) FROM users),
              (SELECT count(*) FROM tags_values))
FROM demo_params;

\echo [2/8] множество оставляемых сообщений и пользователей

-- После pg_restore у таблиц нет статистики, а планировщику нужно отличать миллионы строк
-- от тысяч, чтобы выбирать индексы, а не последовательное чтение.
ANALYZE topics, comments, msgbase, users;

-- Публичный топик: не удалён, не черновик, утверждён (или секция без премодерации),
-- имеет тело и создан в пределах месяца.
CREATE TEMP TABLE kept_topics ON COMMIT DROP AS
SELECT t.id
FROM topics t
  JOIN groups g ON g.id = t.groupid
  JOIN sections s ON s.id = g.section
WHERE NOT t.deleted
  AND NOT t.draft
  AND (t.moderate OR NOT s.moderate)
  AND t.postdate >= (SELECT "start" FROM demo_params)
  AND t.postdate < (SELECT "end" FROM demo_params)
  AND EXISTS (SELECT 1 FROM msgbase m WHERE m.id = t.id);

ALTER TABLE kept_topics ADD PRIMARY KEY (id);
ANALYZE kept_topics;

-- Публичный комментарий: в оставляемом топике, не удалён, топик не скрывает комментарии,
-- имеет тело и создан в пределах месяца. Комментарии оставленного топика за пределами
-- месяца уходят вместе с остальными сообщениями вне среза.
CREATE TEMP TABLE kept_comments ON COMMIT DROP AS
SELECT c.id
FROM comments c
  JOIN kept_topics k ON k.id = c.topic
  JOIN topics t ON t.id = c.topic
WHERE NOT c.deleted
  AND COALESCE(t.postscore, -9999) <> 10002
  AND c.postdate >= (SELECT "start" FROM demo_params)
  AND c.postdate < (SELECT "end" FROM demo_params)
  AND EXISTS (SELECT 1 FROM msgbase m WHERE m.id = c.id);

ALTER TABLE kept_comments ADD PRIMARY KEY (id);
ANALYZE kept_comments;

-- Пользователь остаётся, если он автор оставленного сообщения, служебная учётка
-- (anonymous, id=2; Deleted, id=3) или входит в keep_users.
CREATE TEMP TABLE kept_users ON COMMIT DROP AS
SELECT u.id
FROM users u
WHERE u.id IN (2, 3)
   OR EXISTS (SELECT 1 FROM demo_params p WHERE u.nick = ANY(p.keep_users))
   OR EXISTS (SELECT 1 FROM topics t JOIN kept_topics k ON k.id = t.id WHERE t.userid = u.id)
   OR EXISTS (SELECT 1 FROM comments c JOIN kept_comments k ON k.id = c.id WHERE c.userid = u.id);

ALTER TABLE kept_users ADD PRIMARY KEY (id);
ANALYZE kept_users;

CREATE TEMP TABLE kept_messages ON COMMIT DROP AS
SELECT id::bigint AS id FROM kept_topics
UNION ALL
SELECT id::bigint FROM kept_comments;

CREATE UNIQUE INDEX kept_messages_id_idx ON kept_messages (id);
ANALYZE kept_messages;

DO $$
BEGIN
  IF (SELECT count(*) FROM kept_topics) = 0 THEN
    RAISE EXCEPTION 'за выбранный месяц нет публичных топиков — проверьте значение month';
  END IF;
END
$$;

SELECT format('остаётся: темы=%s комментарии=%s пользователи=%s теги=%s',
              (SELECT count(*) FROM kept_topics), (SELECT count(*) FROM kept_comments),
              (SELECT count(*) FROM kept_users),
              (SELECT count(DISTINCT t.tagid) FROM tags t JOIN kept_topics k ON k.id = t.msgid));

\echo [3/8] перенос оставляемых строк во временные таблицы

-- Лишние строки не удаляются по одной: на миллионах строк это часы работы. Вместо этого
-- оставляемые строки копируются во временные таблицы, все таблицы очищаются одним TRUNCATE,
-- и строки вставляются обратно. Время среза зависит от размера среза, а не от размера
-- production.
CREATE TEMP TABLE keep_users ON COMMIT DROP AS
SELECT u.* FROM users u JOIN kept_users k ON k.id = u.id;

CREATE TEMP TABLE keep_topics ON COMMIT DROP AS
SELECT t.* FROM topics t JOIN kept_topics k ON k.id = t.id;

CREATE TEMP TABLE keep_comments ON COMMIT DROP AS
SELECT c.* FROM comments c JOIN kept_comments k ON k.id = c.id;

CREATE TEMP TABLE keep_msgbase ON COMMIT DROP AS
SELECT m.* FROM msgbase m JOIN kept_messages k ON k.id = m.id;

CREATE TEMP TABLE keep_tags ON COMMIT DROP AS
SELECT g.* FROM tags g JOIN kept_topics k ON k.id = g.msgid;

CREATE TEMP TABLE keep_images ON COMMIT DROP AS
SELECT i.* FROM images i JOIN kept_topics k ON k.id = i.topic
WHERE NOT i.deleted;

CREATE INDEX keep_comments_topic_idx ON keep_comments (topic);

\echo [4/8] анонимизация переносимых строк

-- Ответы на удаляемые комментарии остаются, но перестают быть ответами.
UPDATE keep_comments c
SET replyto = NULL
WHERE c.replyto IS NOT NULL
  AND NOT EXISTS (SELECT 1 FROM kept_comments k WHERE k.id = c.replyto);

-- Кто утвердил топик или последним правил комментарий, но не вошёл в число оставшихся
-- пользователей, заменяется служебной учёткой Deleted.
UPDATE keep_topics
SET commitby = 3
WHERE commitby IS NOT NULL
  AND commitby NOT IN (SELECT id FROM kept_users);

UPDATE keep_comments
SET editor_id = 3
WHERE editor_id IS NOT NULL
  AND editor_id NOT IN (SELECT id FROM kept_users);

-- Записи о блокировках не переносятся: кто блокировал, в demo.db сохранять не нужно, а обнулить
-- ban_by не даёт NOT NULL и внешний ключ на users. Заблокированные пользователи остаются
-- заблокированными; приложение показывает профиль без даты и причины и без записи.

-- В reactions ключ — id поставившего реакцию; приложение разбирает его как пользователя,
-- поэтому реакции исчезнувших пользователей убираются.
--
-- score_loss — сумма штрафов удалённых комментариев топика (CommentDao.updateStatsAfterDelete).
-- Удалённых комментариев в слепке нет, поэтому сумма обнуляется: окончательно удалённые
-- перестают учитываться и в приложении (CommentDao.purgeDeletedComments).
UPDATE keep_topics t
SET postip = NULL,
    ua_id = NULL,
    open_warnings = 0,
    stat3 = 0,
    score_loss = 0,
    stat1 = (SELECT count(*) FROM keep_comments c WHERE c.topic = t.id),
    reactions = (
      SELECT COALESCE(jsonb_object_agg(e.key, e.value), '{}'::jsonb)
      FROM jsonb_each(t.reactions) e
      WHERE (e.key)::bigint IN (SELECT id FROM kept_users)
    );

UPDATE keep_comments c
SET postip = NULL,
    ua_id = NULL,
    reactions = (
      SELECT COALESCE(jsonb_object_agg(e.key, e.value), '{}'::jsonb)
      FROM jsonb_each(c.reactions) e
      WHERE (e.key)::bigint IN (SELECT id FROM kept_users)
    );

UPDATE keep_users
SET email = '',
    new_email = NULL,
    -- Приложение опознаёт анонимного пользователя по пустому паролю (User.anonymous), а не по id:
    -- с хешем в passwd аноним перестаёт быть анонимом, и неавторизованные запросы падают с 500
    passwd = CASE WHEN id = 2 THEN '' ELSE (SELECT passwd_hash FROM demo_params) END,
    lastlogin = NULL,
    lastip = NULL,
    unread_events = 0,
    name = NULL,
    town = NULL,
    url = NULL,
    userinfo = NULL,
    photo = NULL,
    frozen_until = NULL,
    frozen_by = NULL,
    freezing_reason = NULL;

\echo [5/8] очистка таблиц и обратная вставка

-- Триггеры вставки накручивают счётчики и lastmod; на время переноса они выключены.
ALTER TABLE topics DISABLE TRIGGER topins_t;
ALTER TABLE comments DISABLE TRIGGER comins_t;

-- Одним оператором: TRUNCATE требует, чтобы таблицы, ссылающиеся на очищаемую внешним
-- ключом, очищались вместе с ней. TRUNCATE не вызывает и строковые триггеры удаления
-- (msgundel_t на del_info).
TRUNCATE users, ban_info, topics, comments, msgbase, tags, images,
         del_info, edit_info, user_log, user_events, user_settings, user_tags, ignore_list,
         memories, topic_users_notified, user_remarks, user_invites, user_agents, b_ips,
         vote_users, reactions_log, message_warnings, email_domains_block, telegram_posts,
         adv_counts;

-- В порядке внешних ключей
INSERT INTO users SELECT * FROM keep_users;
INSERT INTO topics SELECT * FROM keep_topics;
INSERT INTO comments SELECT * FROM keep_comments;
INSERT INTO msgbase SELECT * FROM keep_msgbase;
INSERT INTO tags SELECT * FROM keep_tags;
INSERT INTO images SELECT * FROM keep_images;

-- Значения по умолчанию есть только у настоящей таблицы, поэтому эти сбросы идут после
-- вставки: lostpwd — время последнего запроса сброса пароля, token_generation — счётчик
-- «завершить все сеансы». score и max_score ограничиваются сверху значением 599: выше
-- приложение показывает то же число звёзд (User.getGreenStars).
UPDATE users
SET lostpwd = DEFAULT,
    token_generation = DEFAULT,
    score = LEAST(score, 599),
    max_score = LEAST(max_score, 599);

ALTER TABLE topics ENABLE TRIGGER topins_t;
ALTER TABLE comments ENABLE TRIGGER comins_t;

\echo [6/8] опросы, теги и счётчики

-- Опросы удаляемых топиков уходят вместе с ними (голоса всех опросов уже удалены выше).
DELETE FROM polls_variants
WHERE vote IN (SELECT p.id FROM polls p WHERE NOT EXISTS (SELECT 1 FROM kept_topics k WHERE k.id = p.topic));

DELETE FROM polls p
WHERE NOT EXISTS (SELECT 1 FROM kept_topics k WHERE k.id = p.topic);

UPDATE groups SET stat3 = 0 WHERE stat3 <> 0;

-- Словарь тегов остаётся только для тегов, стоящих у оставленных топиков; синонимы
-- удалённых тегов уходят вместе с ними (внешний ключ tags_synonyms.tagid).
DELETE FROM tags_synonyms s
WHERE NOT EXISTS (SELECT 1 FROM tags t WHERE t.tagid = s.tagid);

DELETE FROM tags_values tv
WHERE NOT EXISTS (SELECT 1 FROM tags t WHERE t.tagid = tv.id);

UPDATE tags_values tv
SET counter = (SELECT count(*) FROM tags t WHERE t.tagid = tv.id);

-- monthly_stats пересчитывается родной функцией базы; границы месяцев она берёт
-- в часовом поясе сессии, поэтому выше стоит SET LOCAL TIME ZONE.
SELECT update_monthly_stats();

\echo [7/8] права роли приложения и расширения

-- Приложение тестовых окружений подключается как linuxweb (jdbc.user в config.properties.dist,
-- src/test/resources/database.xml), а восстановление и выгрузка дампа идут с --no-owner: все
-- таблицы достаются maxcom, и у linuxweb остаются только явные GRANT из production — права
-- владельца объекта в дамп не попадают. Этот набор неполон: в слепке 2026 года у роли не было
-- прав на b_ips, а проверку банов по IP выполняет каждый запрос, и приложение отвечало 500 на
-- всё. GRANT дополняет уже выданные права, а не заменяет их.
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO linuxweb;
GRANT USAGE, SELECT, UPDATE ON ALL SEQUENCES IN SCHEMA public TO linuxweb;

-- Расширения production, не нужные тестовой базе (pg_stat_statements и другие), не переходят
-- в demo.db: init-db.sh и CI загружают дамп не суперпользователем, и CREATE EXTENSION такого
-- расширения завершается ошибкой. Нужные схеме расширения загрузчики создают заранее — это и
-- есть список ниже; новое расширение схемы добавляется в него вместе с init-db.sh и it.yml.
-- Расширение, от которого зависят объекты схемы, так не удалить: скрипт остановится с ошибкой.
DO $$
DECLARE
  extension_name text;
BEGIN
  FOR extension_name IN
    SELECT extname FROM pg_extension
    WHERE extname NOT IN ('plpgsql', 'hstore', 'fuzzystrmatch')
  LOOP
    RAISE NOTICE 'удаляем расширение %', extension_name;
    EXECUTE format('DROP EXTENSION %I', extension_name);
  END LOOP;
END
$$;

\echo [8/8] самопроверка
-- Каждая проверка добавляет строку во временную таблицу, если нашла нарушение.
-- Любая строка в таблице откатывает транзакцию.
CREATE TEMP TABLE demo_problems (what text, n bigint) ON COMMIT DROP;

\set QUIET on

INSERT INTO demo_problems
SELECT 'число строк ' || what || ' не равно оставляемому множеству', n
FROM (VALUES
  ('topics', (SELECT count(*) FROM topics), (SELECT count(*) FROM kept_topics)),
  ('comments', (SELECT count(*) FROM comments), (SELECT count(*) FROM kept_comments)),
  ('msgbase', (SELECT count(*) FROM msgbase), (SELECT count(*) FROM kept_messages)),
  ('users', (SELECT count(*) FROM users), (SELECT count(*) FROM kept_users)),
  ('tags_values', (SELECT count(*) FROM tags_values), (SELECT count(DISTINCT tagid) FROM tags))
) AS t(what, n, expected)
WHERE n <> expected;

-- Таблица, о которой скрипт не знает, могла бы уйти в demo.db с данными production. Ниже —
-- полный список известных таблиц; таблица из новой миграции должна попасть в одну из
-- категорий выше (переносится, очищается или не трогается) и в этот список.
INSERT INTO demo_problems
SELECT format('таблицы, неизвестные скрипту: %s', string_agg(c.relname, ', ' ORDER BY c.relname)), count(*)
FROM pg_class c
  JOIN pg_namespace n ON n.oid = c.relnamespace
WHERE n.nspname = 'public'
  AND c.relkind = 'r'
  AND c.relname <> ALL(ARRAY['adv_counts', 'ban_info', 'b_ips', 'comments', 'databasechangelog',
                             'databasechangeloglock', 'del_info', 'edit_info', 'email_domains_block',
                             'groups', 'ignore_list', 'images', 'memories', 'message_warnings',
                             'monthly_stats', 'msgbase', 'polls', 'polls_variants', 'reactions_log',
                             'sections', 'tags', 'tags_synonyms', 'tags_values', 'telegram_posts',
                             'topic_users_notified', 'topics', 'user_agents', 'user_events',
                             'user_invites', 'user_log', 'user_remarks', 'user_settings', 'user_tags',
                             'users', 'vote_users'])
HAVING count(*) <> 0;

INSERT INTO demo_problems
WITH p AS (SELECT * FROM demo_params)
SELECT 'непубличные топики или топики вне среза', count(*)
FROM topics t, p
WHERE t.deleted
  OR t.draft
  OR t.postdate < p.start
  OR t.postdate >= p."end"
  OR (NOT t.moderate AND EXISTS (SELECT 1 FROM groups g JOIN sections s ON s.id = g.section
                                  WHERE g.id = t.groupid AND s.moderate))
HAVING count(*) <> 0;

INSERT INTO demo_problems
WITH p AS (SELECT * FROM demo_params)
SELECT 'комментарии вне среза или в топиках со скрытыми комментариями', count(*)
FROM comments c, p
WHERE c.deleted
  OR c.postdate < p.start
  OR c.postdate >= p."end"
  OR NOT EXISTS (SELECT 1 FROM topics t WHERE t.id = c.topic)
  OR EXISTS (SELECT 1 FROM topics t WHERE t.id = c.topic AND t.postscore = 10002)
HAVING count(*) <> 0;

INSERT INTO demo_problems
SELECT 'ответы на отсутствующие комментарии', count(*)
FROM comments c
WHERE c.replyto IS NOT NULL AND NOT EXISTS (SELECT 1 FROM comments r WHERE r.id = c.replyto)
HAVING count(*) <> 0;

INSERT INTO demo_problems
SELECT 'строки msgbase без сообщения', count(*)
FROM msgbase m
WHERE NOT EXISTS (SELECT 1 FROM topics t WHERE t.id = m.id)
  AND NOT EXISTS (SELECT 1 FROM comments c WHERE c.id = m.id)
HAVING count(*) <> 0;

INSERT INTO demo_problems
SELECT 'сообщения без тела в msgbase', count(*)
FROM (
  SELECT t.id FROM topics t WHERE NOT EXISTS (SELECT 1 FROM msgbase m WHERE m.id = t.id)
  UNION ALL
  SELECT c.id FROM comments c WHERE NOT EXISTS (SELECT 1 FROM msgbase m WHERE m.id = c.id)
) AS bodyless
HAVING count(*) <> 0;

-- Список очищаемых таблиц дополняется значением restore_skip_tables: их данные не
-- восстанавливались из дампа, и если срез какую-то из них не очищает, demo остался бы без её
-- данных.
DO $$
DECLARE
  table_name text;
  tables text[];
  n bigint;
BEGIN
  SELECT array_agg(DISTINCT t) INTO tables
  FROM unnest(ARRAY['adv_counts', 'ban_info', 'b_ips', 'del_info', 'edit_info', 'email_domains_block',
                    'ignore_list', 'memories', 'message_warnings', 'reactions_log', 'telegram_posts',
                    'topic_users_notified', 'user_agents', 'user_events', 'user_invites', 'user_log',
                    'user_remarks', 'user_settings', 'user_tags', 'vote_users']
            || COALESCE((SELECT restore_skip FROM demo_params), '{}')) AS t;

  FOREACH table_name IN ARRAY tables LOOP
    EXECUTE format('SELECT count(*) FROM %I', table_name) INTO n;

    IF n <> 0 THEN
      INSERT INTO demo_problems VALUES (format('таблица %s должна быть пуста', table_name), n);
    END IF;
  END LOOP;
END
$$;

INSERT INTO demo_problems
SELECT 'в topics остались IP, User-Agent или предупреждения', count(*)
FROM topics
WHERE postip IS NOT NULL OR ua_id IS NOT NULL OR open_warnings <> 0 OR stat3 <> 0
HAVING count(*) <> 0;

INSERT INTO demo_problems
SELECT 'в comments остались IP или User-Agent', count(*)
FROM comments
WHERE postip IS NOT NULL OR ua_id IS NOT NULL
HAVING count(*) <> 0;

INSERT INTO demo_problems
WITH p AS (SELECT * FROM demo_params)
SELECT 'в users остались личные данные', count(*)
FROM users u, p
WHERE u.lastlogin IS NOT NULL
  OR u.lastip IS NOT NULL
  OR u.email <> ''
  OR u.new_email IS NOT NULL
  OR u.name IS NOT NULL
  OR u.town IS NOT NULL
  OR u.url IS NOT NULL
  OR u.userinfo IS NOT NULL
  OR u.photo IS NOT NULL
  OR u.frozen_until IS NOT NULL
  OR u.frozen_by IS NOT NULL
  OR u.freezing_reason IS NOT NULL
  OR u.lostpwd <> '1970-01-01 03:00:00+03'::timestamptz
  OR u.token_generation <> 0
  OR (u.id = 2 AND u.passwd <> '')
  OR (u.id <> 2 AND u.passwd <> p.passwd_hash)
  OR u.unread_events <> 0
HAVING count(*) <> 0;

INSERT INTO demo_problems
SELECT 'score или max_score выше 599', count(*)
FROM users
WHERE score > 599 OR max_score > 599
HAVING count(*) <> 0;

INSERT INTO demo_problems
WITH p AS (SELECT * FROM demo_params)
SELECT 'пользователи без сообщений вне списка исключений', count(*)
FROM users u, p
WHERE u.id NOT IN (2, 3)
  AND NOT EXISTS (SELECT 1 FROM unnest(p.keep_users) AS wanted(nick) WHERE wanted.nick = u.nick)
  AND NOT EXISTS (SELECT 1 FROM topics t WHERE t.userid = u.id)
  AND NOT EXISTS (SELECT 1 FROM comments c WHERE c.userid = u.id)
HAVING count(*) <> 0;

INSERT INTO demo_problems
SELECT 'реакции отсутствующих пользователей', count(*)
FROM (
  SELECT e.key FROM topics t CROSS JOIN LATERAL jsonb_each(t.reactions) e
  UNION ALL
  SELECT e.key FROM comments c CROSS JOIN LATERAL jsonb_each(c.reactions) e
) AS reaction(key)
WHERE NOT EXISTS (SELECT 1 FROM users u WHERE u.id = reaction.key::bigint)
HAVING count(*) <> 0;

INSERT INTO demo_problems
SELECT 'несовпадение topics.stat1', count(*)
FROM topics t
WHERE t.stat1 <> (SELECT count(*) FROM comments c WHERE c.topic = t.id)
HAVING count(*) <> 0;

INSERT INTO demo_problems
SELECT 'ненулевой topics.score_loss', count(*)
FROM topics
WHERE score_loss <> 0
HAVING count(*) <> 0;

INSERT INTO demo_problems
SELECT 'ненулевой groups.stat3', count(*)
FROM groups
WHERE stat3 <> 0
HAVING count(*) <> 0;

INSERT INTO demo_problems
SELECT 'несовпадение tags_values.counter', count(*)
FROM tags_values tv
WHERE tv.counter <> (SELECT count(*) FROM tags t WHERE t.tagid = tv.id)
HAVING count(*) <> 0;

INSERT INTO demo_problems
WITH p AS (SELECT * FROM demo_params)
SELECT 'monthly_stats содержит месяцы вне среза', count(*)
FROM monthly_stats, p
WHERE monthly_stats.year <> split_part(p.month, '-', 1)::int
  OR monthly_stats.month <> split_part(p.month, '-', 2)::int
HAVING count(*) <> 0;

INSERT INTO demo_problems
SELECT 'опросы без топика', count(*)
FROM polls
WHERE topic NOT IN (SELECT id FROM topics)
HAVING count(*) <> 0;

INSERT INTO demo_problems
SELECT 'лишние строки images', count(*)
FROM images
WHERE deleted OR topic NOT IN (SELECT id FROM topics)
HAVING count(*) <> 0;

INSERT INTO demo_problems
SELECT 'теги без топика', count(*)
FROM tags
WHERE msgid NOT IN (SELECT id FROM topics)
HAVING count(*) <> 0;

INSERT INTO demo_problems
SELECT 'теги словаря без сообщений', count(*)
FROM tags_values tv
WHERE NOT EXISTS (SELECT 1 FROM tags t WHERE t.tagid = tv.id)
HAVING count(*) <> 0;

\set QUIET off

DO $$
DECLARE
  problems text;
BEGIN
  SELECT E'\n  ' || string_agg(what || ': ' || n, E'\n  ') INTO problems FROM demo_problems;

  IF problems IS NOT NULL THEN
    RAISE EXCEPTION 'самопроверка не прошла:%', problems;
  END IF;

  RAISE NOTICE 'самопроверка пройдена';
END
$$;

SELECT format('результат: темы=%s комментарии=%s msgbase=%s пользователи=%s теги=%s',
              (SELECT count(*) FROM topics), (SELECT count(*) FROM comments),
              (SELECT count(*) FROM msgbase), (SELECT count(*) FROM users),
              (SELECT count(*) FROM tags_values));

\if :dry_run
ROLLBACK;
\echo пробный прогон: изменения откатаны
\else
COMMIT;
\endif
