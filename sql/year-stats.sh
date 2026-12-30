#!/bin/sh
#
# Copyright 1998-2026 Linux.org.ru
#    Licensed under the Apache License, Version 2.0 (the "License");
#    you may not use this file except in compliance with the License.
#    You may obtain a copy of the License at
#
#        http://www.apache.org/licenses/LICENSE-2.0
#
#    Unless required by applicable law or agreed to in writing, software
#    distributed under the License is distributed on an "AS IS" BASIS,
#    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
#    See the License for the specific language governing permissions and
#    limitations under the License.

# Годовая статистика сайта — Markdown для поста (таблицы разметки сайта): итоги года, топы авторов, топиков,
# тегов и реакций. Запускается на копии производственной базы и ничего в ней не меняет.
#
#   sql/year-stats.sh <база> <год> [-o FILE]     результат — stats-<год>.md, с -o FILE другой файл, -o - — stdout
#
# Реквизиты PostgreSQL — PGHOST, PGUSER, PGPASSWORD, как у psql. Границы года и месяцев считаются по московскому
# времени (PGTZ), поэтому результат не зависит от настроек сервера. Ники выводятся как @ник — упоминания: всем,
# кто попал в списки, сайт разошлёт уведомления.

set -eu

TOP=10
REACTIONS_TOP=30
SITE_URL=https://www.linux.org.ru
# Имя секции в адресе топика <секция>/<группа>/<id> — Section.getUrlName по groups.section
SECTION_URL="case g.section
  when 1 then 'news' when 2 then 'forum' when 3 then 'gallery' when 5 then 'polls' when 6 then 'articles' end"

die() {
  echo "year-stats: $*" >&2
  exit 1
}

usage() {
  cat <<EOF
usage: sql/year-stats.sh <db> <year> [-o FILE]

  <db>       база данных PostgreSQL
  <year>     год, четыре цифры
  -o FILE    записать отчёт в FILE вместо stats-<year>.md; -o - выводит его в stdout

Реквизиты PostgreSQL — PGHOST, PGUSER, PGPASSWORD, как у psql.
EOF
}

DB=
YEAR=
OUT=

while [ $# -gt 0 ]; do
  option=$1

  case $option in
    -o)
      [ $# -ge 2 ] || die "-o requires a file name"
      OUT=$2
      shift 2
      ;;
    -h | --help)
      usage
      exit 0
      ;;
    -*) die "unknown option: $option (see --help)" ;;
    *)
      if [ -z "$DB" ]; then
        DB=$option
      else
        [ -z "$YEAR" ] || die "unexpected argument: $option"
        YEAR=$option
      fi
      shift
      ;;
  esac
done

[ -n "$DB" ] && [ -n "$YEAR" ] || die "<db> and <year> are required (see --help)"

[ -n "$OUT" ] || OUT=stats-$YEAR.md

case $YEAR in
  [0-9][0-9][0-9][0-9]) ;;
  *) die "year must be four digits: $YEAR" ;;
esac

command -v psql >/dev/null 2>&1 || die "psql not found: install the PostgreSQL client tools"

# Границы года в SQL, с кавычками: postdate >= $FROM and postdate < $TO
FROM="'$YEAR-01-01'"
TO="'$((YEAR + 1))-01-01'"

# Топики года: не удалённые и не черновики. Комментарии года: не удалённые, в не удалённых топиках с
# показываемыми комментариями (postscore 10002 — POSTSCORE_HIDE_COMMENTS)
YEAR_TOPICS="t.postdate >= $FROM and t.postdate < $TO and not t.deleted and not t.draft"
YEAR_COMMENTS="c.postdate >= $FROM and c.postdate < $TO and not c.deleted and not t.deleted
  and t.postscore is distinct from 10002"
YEAR_REACTIONS="r.set_date >= $FROM and r.set_date < $TO"

export PGTZ=Europe/Moscow
export PGCLIENTENCODING=UTF8

# Разделитель полей в выводе psql — в данных его нет
US=$(printf '\037')

# SQL к базе: результат без заголовков, ошибка запроса останавливает скрипт
sql() {
  psql -w -X -d "$DB" -A -t -F "$US" -v ON_ERROR_STOP=1 -c "$1"
}

# Шапка таблицы с разделителем: колонки через |
table_header() {
  rest=$1
  header='|'
  separator='|'

  while :; do
    column=${rest%%|*}
    header="$header $column |"
    separator="$separator --- |"

    [ "$rest" != "$column" ] || break
    rest=${rest#*|}
  done

  printf '%s\n%s\n' "$header" "$separator"
}

# Строки запроса как строки таблицы: каждое поле — ячейка. Пустой результат оставляет таблицу с одной шапкой
table() {
  table_header "$1"

  rows=$(sql "$2")
  [ -n "$rows" ] || return 0

  printf '%s\n' "$rows" | sed -e "s/$US/ | /g" -e 's/^/| /' -e 's/$/ |/'
}

# Экранирование inline-спецсимволов разметки сайта в тексте ячейки: @ — упоминание с уведомлением, <…> —
# подавляемый HTML, [ и ] — границы ссылки, остальные — выделение, зачёркивание, сущности, колонки
escape() {
  printf '%s' "$1" | sed 's/[][\`*_<>|@~&\\]/\\&/g'
}

# Таблица топиков: запрос возвращает место, заголовок, адрес и число; заголовок становится ссылкой на топик
topic_table() {
  table_header "#|Топик|$1"

  rows=$(sql "$2")
  [ -n "$rows" ] || return 0

  printf '%s\n' "$rows" |
    while IFS="$US" read -r rank title url number; do
      printf '| %s | [%s](%s) | %s |\n' "$rank" "$(escape "$title")" "$url" "$number"
    done
}

# Заголовок раздела; перед всеми, кроме первого, — пустая строка, отделяющая его от предыдущей таблицы
section() {
  [ -z "${REPORT_STARTED:-}" ] || printf '\n'
  REPORT_STARTED=1

  printf '## %s\n\n' "$1"
}

report() {
  section "Итоги $YEAR года"
  table 'Топиков|Комментариев|Новых пользователей|Реакций' "
    select
      (select count(*) from topics t where $YEAR_TOPICS),
      (select count(*) from comments c join topics t on t.id = c.topic where $YEAR_COMMENTS),
      (select count(*) from users where regdate >= $FROM and regdate < $TO),
      (select count(*) from reactions_log r where $YEAR_REACTIONS)"
  section "Топ-$TOP по числу комментариев"
  table '#|Ник|Комментарии' "
    select row_number() over (order by count(*) desc, u.nick), '@' || u.nick, count(*)
    from comments c join users u on u.id = c.userid join topics t on t.id = c.topic
    where $YEAR_COMMENTS
    group by u.id, u.nick order by count(*) desc, u.nick limit $TOP"
  section "Топ-$TOP по числу топиков"
  table '#|Ник|Топиков' "
    select row_number() over (order by count(*) desc, u.nick), '@' || u.nick, count(*)
    from topics t join users u on u.id = t.userid
    where $YEAR_TOPICS
    group by u.id, u.nick order by count(*) desc, u.nick limit $TOP"
  section "Топ-$TOP среди модераторов по снятому score"
  table '#|Модератор|Снято score' "
    select row_number() over (order by coalesce(sum(-d.bonus), 0) desc, u.nick), '@' || u.nick,
      coalesce(sum(-d.bonus), 0)
    from del_info d join users u on u.id = d.delby
    where d.deldate >= $FROM and d.deldate < $TO
    group by u.id, u.nick order by coalesce(sum(-d.bonus), 0) desc, u.nick limit $TOP"
  section "Топ-$TOP топиков по комментариям"
  topic_table 'Комментариев' "
    select row_number() over (order by count(*) desc, t.id), t.title,
      '$SITE_URL/' || $SECTION_URL || '/' || g.urlname || '/' || t.id, count(*)
    from topics t join groups g on g.id = t.groupid join comments c on c.topic = t.id
    where $YEAR_COMMENTS
    group by t.id, t.title, g.section, g.urlname order by count(*) desc, t.id limit $TOP"
  section "Топ-$TOP топиков по числу уникальных участников"
  topic_table 'Участников' "
    select row_number() over (order by count(distinct c.userid) desc, t.id), t.title,
      '$SITE_URL/' || $SECTION_URL || '/' || g.urlname || '/' || t.id, count(distinct c.userid)
    from topics t join groups g on g.id = t.groupid join comments c on c.topic = t.id
    where $YEAR_COMMENTS
    group by t.id, t.title, g.section, g.urlname order by count(distinct c.userid) desc, t.id limit $TOP"
  section "Топ-$TOP тегов по числу топиков"
  table '#|Тег|Топиков' "
    select row_number() over (order by count(*) desc, tv.value), tv.value, count(*)
    from tags ta join tags_values tv on tv.id = ta.tagid join topics t on t.id = ta.msgid
    where $YEAR_TOPICS
    group by tv.value order by count(*) desc, tv.value limit $TOP"

  # Названия месяцев — из массива: to_char('FMMonth') зависит от локали сервера
  section 'Месяцы по комментариям'
  table 'Месяц|Комментариев' "
    select (array['январь', 'февраль', 'март', 'апрель', 'май', 'июнь', 'июль', 'август', 'сентябрь', 'октябрь',
      'ноябрь', 'декабрь'])[extract(month from m)::int], count(*)
    from (select date_trunc('month', c.postdate) as m from comments c join topics t on t.id = c.topic
      where $YEAR_COMMENTS) months
    group by m order by count(*) desc"
  section 'Распределение реакций'
  table '#|Реакция|Поставлено' "
    select row_number() over (order by count(*) desc, r.reaction), r.reaction, count(*)
    from reactions_log r
    where $YEAR_REACTIONS
    group by r.reaction order by count(*) desc, r.reaction"

  # Самая частая реакция — mode(); reactions_log хранит только действующие реакции
  section "Топ-$REACTIONS_TOP по полученным реакциям"
  table '#|Ник|Реакций|Чаще всего получают' "
    select row_number() over (order by count(*) desc, u.nick), '@' || u.nick, count(*),
      mode() within group (order by r.reaction)
    from reactions_log r
    join topics t on t.id = r.topic_id
    left join comments c on c.id = r.comment_id
    join users u on u.id = coalesce(c.userid, t.userid)
    where $YEAR_REACTIONS
    group by u.id, u.nick order by count(*) desc, u.nick limit $REACTIONS_TOP"
  section "Топ-$REACTIONS_TOP по поставленным реакциям"
  table '#|Ник|Реакций|Чаще всего ставят' "
    select row_number() over (order by count(*) desc, u.nick), '@' || u.nick, count(*),
      mode() within group (order by r.reaction)
    from reactions_log r join users u on u.id = r.origin_user
    where $YEAR_REACTIONS
    group by u.id, u.nick order by count(*) desc, u.nick limit $REACTIONS_TOP"
}

if [ "$OUT" = - ]; then
  report
else
  # Отчёт собирается во временный файл: ошибка запроса не оставляет вместо прошлого отчёта обрывок
  tmp=$OUT.tmp.$$
  trap 'rm -f "$tmp"' EXIT
  trap 'exit 130' INT
  trap 'exit 143' TERM

  report > "$tmp"
  mv "$tmp" "$OUT"
  trap - EXIT

  echo "year-stats: $OUT"
fi
