#!/bin/sh
#
# Copyright 1998-2027 Linux.org.ru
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
#

# Builds sql/demo.db from a binary dump (pg_dump --format=custom or tar) of a production copy.
# The rules of the snapshot are in doc/demo-db.md; the SQL lives in make-demo-db.sql next to
# this script.
#
# The dump is restored into a throwaway postgres:18 container, so the host needs nothing but
# docker: pg_restore, psql and pg_dump of the target major version come from the image, and
# the raw production data disappears together with the container. The directory of the dump
# is mounted read-only; the input file is never modified.

set -eu

SCRIPT_DIR=$(cd "$(dirname "$0")" && pwd)
IMAGE=postgres:18
DB=lor
CHECK_DB=demo_check
# The official postgres:18 image keeps the cluster in the version-specific /var/lib/postgresql/18/docker
# (used here only to measure the free space with df; no volume is mounted)
PGDATA=/var/lib/postgresql/18/docker

# The roles created by init-db.sh and it.yml. Only they may remain in the resulting dump.
STANDARD_ROLES="postgres maxcom linuxweb jamwiki"

# Table data that make-demo-db.sql empties anyway is not restored: the restore time then does
# not depend on the size of logs and notifications. user_agents is deliberately absent —
# restored topics and comments reference it with a foreign key. make-demo-db.sql checks that
# every table of this list is empty after the slice, so a wrong entry fails the run instead of
# leaving demo.db silently without the data of a table.
SKIP_DATA_TABLES="adv_counts ban_info b_ips del_info edit_info email_domains_block ignore_list
memories message_warnings reactions_log telegram_posts topic_users_notified user_events
user_invites user_log user_remarks user_settings user_tags vote_users"
SKIP_DATA_TABLES=$(echo $SKIP_DATA_TABLES)

DUMP=
OUT=$SCRIPT_DIR/demo.db
MONTH=
TZ_NAME=
KEEP_USERS=
JOBS=
DRY_RUN=0
FORCE=0
KEEP_CONTAINER=0

CONTAINER=lor-demo-build-$$
OUT_TMP=
STARTED=0
WORK=$(mktemp -d "${TMPDIR:-/tmp}/make-demo-db.XXXXXX")

die() {
  echo "make-demo-db: $*" >&2
  exit 1
}

usage() {
  cat <<EOF
usage: sql/make-demo-db.sh <dump> [options]

  <dump>            pg_dump --format=custom or tar archive of a production copy
  --month YYYY-MM   month to keep (default: the current month five years ago)
  --tz NAME         time zone of the month boundaries (default: Europe/Moscow)
  --keep-user NICK  keep a user who has no messages in the month; repeatable
                    (default: maxcom,svu,edo,JB,Shaman007,ivlad — the test accounts)
  --out FILE        where to write the plain-text dump (default: sql/demo.db)
  --jobs N          parallel jobs for pg_restore (default: the number of CPUs); applies to a
                    custom archive only, a tar one is restored sequentially
  --dry-run         report what would be removed and change nothing
  --force           skip the free disk space estimate
  --keep-container  leave the container running for inspection
EOF
}

cleanup() {
  status=$?
  trap - EXIT

  [ -z "$OUT_TMP" ] || rm -f "$OUT_TMP"

  if [ "$STARTED" -eq 1 ] && [ "$KEEP_CONTAINER" -eq 0 ]; then
    docker stop -t 20 "$CONTAINER" >/dev/null 2>&1 || true
  fi

  rm -rf "$WORK"
  exit "$status"
}

# psql as the cluster superuser; the SQL comes from stdin (psql -c does not interpolate variables)
psql_admin() {
  docker exec -i "$CONTAINER" psql -X -q -v ON_ERROR_STOP=1 -U postgres "$@"
}

trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

while [ $# -gt 0 ]; do
  option=$1

  case $option in
    --month | --tz | --keep-user | --out | --jobs)
      [ $# -ge 2 ] || die "option $option requires a value"
      value=$2

      case $option in
        --month) MONTH=$value ;;
        --tz) TZ_NAME=$value ;;
        --keep-user) KEEP_USERS="${KEEP_USERS:+$KEEP_USERS,}$value" ;;
        --out) OUT=$value ;;
        --jobs) JOBS=$value ;;
      esac

      shift 2
      ;;
    --dry-run) DRY_RUN=1; shift ;;
    --force) FORCE=1; shift ;;
    --keep-container) KEEP_CONTAINER=1; shift ;;
    -h | --help)
      usage
      exit 0
      ;;
    --)
      shift
      break
      ;;
    -*) die "unknown option: $option (see --help)" ;;
    *)
      [ -z "$DUMP" ] || die "unexpected argument: $option"
      DUMP=$option
      shift
      ;;
  esac
done

[ -n "$DUMP" ] || die "dump file is required (see --help)"
[ -f "$DUMP" ] || die "not a file: $DUMP"
[ -f "$SCRIPT_DIR/make-demo-db.sql" ] || die "make-demo-db.sql not found next to the script"
command -v docker >/dev/null 2>&1 || die "docker is not installed"

case $OUT in
  /*) ;;
  *) OUT=$(pwd)/$OUT ;;
esac

[ -d "$(dirname "$OUT")" ] || die "directory for --out does not exist: $(dirname "$OUT")"

DUMP_DIR=$(cd "$(dirname "$DUMP")" && pwd)
DUMP_NAME=$(basename "$DUMP")

# ----------------------------------------------------------------------------
echo "== Starting $IMAGE"

RM=--rm
[ "$KEEP_CONTAINER" -eq 0 ] || RM=

# Durability does not matter for a throwaway database: turning it off makes the restore and
# the bulk deletes much faster.
# shellcheck disable=SC2086
docker run -d $RM --name "$CONTAINER" \
  -e POSTGRES_HOST_AUTH_METHOD=trust \
  -v "$DUMP_DIR:/input:ro" \
  -v "$SCRIPT_DIR:/work:ro" \
  "$IMAGE" \
  postgres -c fsync=off -c synchronous_commit=off -c full_page_writes=off \
  -c autovacuum=off -c shared_buffers=1536MB -c maintenance_work_mem=512MB \
  -c work_mem=64MB -c max_wal_size=8GB -c checkpoint_timeout=30min >/dev/null ||
  die "cannot start the container; check that docker is running and that $DUMP_DIR and $SCRIPT_DIR
are shared with it (Docker Desktop: Settings → Resources → File sharing)"
STARTED=1

# The image boots a temporary server on the unix socket only while it initialises the cluster;
# a TCP probe therefore succeeds exactly when the real server is up.
i=0
until docker exec "$CONTAINER" pg_isready -q -h 127.0.0.1 -U postgres 2>/dev/null; do
  i=$((i + 1))
  [ "$i" -lt 60 ] || die "PostgreSQL did not start within 60 seconds"
  sleep 1
done

# ----------------------------------------------------------------------------
echo "== Checking the dump and free space"

# A restored database is roughly five times the compressed archive; the rest is WAL and the
# space VACUUM FULL needs to rewrite the kept tables. An estimate, hence --force.
dump_size=$(wc -c < "$DUMP" | tr -d ' ')
case $dump_size in
  '' | *[!0-9]*) die "cannot determine the size of $DUMP" ;;
esac

free_kb=$(docker exec "$CONTAINER" df -k "$PGDATA" | awk 'NR == 2 { print $4 }')
need_kb=$((dump_size / 1024 * 5 + 10 * 1024 * 1024))

case $free_kb in
  '' | *[!0-9]*) die "cannot determine the free space of the Docker VM" ;;
esac

echo "dump $((dump_size / 1024 / 1024)) MiB; free in the Docker VM $((free_kb / 1024)) MiB;"
echo "estimated need $((need_kb / 1024)) MiB"

if [ "$free_kb" -lt "$need_kb" ] && [ "$FORCE" -eq 0 ]; then
  die "the Docker VM may run out of space: raise its disk size (Docker Desktop → Settings →
Resources) or pass --force to try anyway"
fi

# pg_restore of the target major version reads the archive: one made by a newer pg_dump is
# refused here, before any time is spent on the restore.
if ! docker exec "$CONTAINER" pg_restore -l "/input/$DUMP_NAME" > "$WORK/toc" 2> "$WORK/toc.err"; then
  cat "$WORK/toc.err" >&2
  die "pg_restore cannot read $DUMP: expected a pg_dump archive made by pg_dump 18 or older"
fi

grep -E '^; +(dbname|Format|Dumped from database version|Dumped by pg_dump version):' "$WORK/toc" |
  sed 's/^; *//'

# The restore list is the table of contents without "TABLE DATA" of the skipped tables; their
# definitions, indexes and constraints are restored as usual.
toc_data='^[0-9]+; [0-9]+ [0-9]+ TABLE DATA public '
skip_pattern=$(echo "$SKIP_DATA_TABLES" | tr -s ' ' '|')
skipped=$(grep -cE "${toc_data}(${skip_pattern}) " "$WORK/toc" || true)
grep -vE "${toc_data}(${skip_pattern}) " "$WORK/toc" > "$WORK/toc.filtered"
docker cp "$WORK/toc.filtered" "$CONTAINER:/tmp/make-demo-db.toc" >/dev/null

skippable=$(echo $SKIP_DATA_TABLES | wc -w | tr -d ' ')
echo "not restoring the data of $skipped of $skippable tables that the slice empties anyway"

if [ "$skipped" -eq 0 ]; then
  echo "WARNING: none of these tables is in the archive; check that the dump matches the schema of this tree" >&2
fi

# pg_restore restores in parallel only a custom archive; a tar one is restored sequentially.
RESTORE_JOBS=
if grep -qE '^; +Format: CUSTOM' "$WORK/toc"; then
  [ -n "$JOBS" ] || JOBS=$(docker exec "$CONTAINER" nproc)
  RESTORE_JOBS="--jobs=$JOBS"
fi

# ----------------------------------------------------------------------------
echo "== Preparing roles and database $DB"

psql_admin <<SQL
CREATE ROLE maxcom LOGIN SUPERUSER;
CREATE ROLE linuxweb NOLOGIN;
CREATE ROLE jamwiki NOLOGIN;
CREATE DATABASE $DB OWNER maxcom;
SQL

# Roles are cluster-wide and not part of a database dump: without the grantees of the archive
# the restore would fail on its first GRANT.
grantees=$(docker exec "$CONTAINER" pg_restore --schema-only -f - "/input/$DUMP_NAME" 2> "$WORK/schema.err" |
  sed -nE 's/^(GRANT|REVOKE)[^;]* (TO|FROM) ([^;]*);$/\3/p' |
  tr ',' '\n' |
  tr -d '"' |
  sed -E -e 's/ +WITH +(GRANT|ADMIN) +OPTION$//' -e 's/^ +//' -e 's/ +$//' |
  grep -v '^$' |
  sort -u)

if [ -s "$WORK/schema.err" ]; then
  cat "$WORK/schema.err" >&2
  die "cannot read the schema of $DUMP"
fi

extra_roles=
for role in $grantees; do
  case " $STANDARD_ROLES PUBLIC " in
    *" $role "*) continue ;;
  esac

  case $role in
    pg_*) continue ;;
    *[!A-Za-z0-9_]*) die "unexpected role name in the archive: $role" ;;
  esac

  extra_roles="$extra_roles $role"
done

for role in $extra_roles; do
  echo "role $role is unknown to demo.db: creating it for the restore"
  # $role is validated above: letters, digits and underscores only
  psql_admin <<SQL
CREATE ROLE $role NOLOGIN;
SQL
done

# ----------------------------------------------------------------------------
echo "== Restoring $DUMP_NAME into $DB (the longest step)"

# shellcheck disable=SC2086
docker exec "$CONTAINER" pg_restore -U maxcom -d "$DB" --no-owner --exit-on-error --verbose \
  $RESTORE_JOBS --use-list=/tmp/make-demo-db.toc "/input/$DUMP_NAME"

# ----------------------------------------------------------------------------
echo "== Reducing the copy to the demo slice"

set -- -X -v ON_ERROR_STOP=1 -U maxcom -d "$DB" -v "dry_run=$DRY_RUN" \
  -v "restore_skip_tables=$SKIP_DATA_TABLES" -f /work/make-demo-db.sql
[ -z "$MONTH" ] || set -- "$@" -v "month=$MONTH"
[ -z "$TZ_NAME" ] || set -- "$@" -v "tz=$TZ_NAME"
[ -z "$KEEP_USERS" ] || set -- "$@" -v "keep_users=$KEEP_USERS"
docker exec "$CONTAINER" psql "$@"

if [ "$DRY_RUN" -eq 1 ]; then
  echo "== Dry run finished, nothing was written"
  exit 0
fi

# Privileges of roles that demo.db cannot count on are dropped before the dump, so that the
# file loads without errors in devcontainer and CI.
if [ -n "$extra_roles" ]; then
  echo "== Dropping roles unknown to demo.db:$extra_roles"

  psql_admin -d "$DB" <<'SQL'
DO $$
DECLARE
  role_name text;
BEGIN
  FOR role_name IN
    SELECT rolname FROM pg_roles
    WHERE rolname NOT IN ('postgres', 'maxcom', 'linuxweb', 'jamwiki') AND rolname NOT LIKE 'pg\_%'
  LOOP
    RAISE NOTICE 'dropping role %', role_name;
    EXECUTE format('REVOKE ALL ON ALL TABLES IN SCHEMA public FROM %I', role_name);
    EXECUTE format('REVOKE ALL ON ALL SEQUENCES IN SCHEMA public FROM %I', role_name);
    EXECUTE format('REVOKE ALL ON ALL FUNCTIONS IN SCHEMA public FROM %I', role_name);
    EXECUTE format('DROP OWNED BY %I', role_name);
    EXECUTE format('DROP ROLE %I', role_name);
  END LOOP;
END
$$;
SQL
fi

# ----------------------------------------------------------------------------
echo "== Compacting and writing the dump"

docker exec "$CONTAINER" psql -X -q -v ON_ERROR_STOP=1 -U maxcom -d "$DB" -c "VACUUM (FULL, ANALYZE)"

OUT_TMP=$OUT.tmp.$$
docker exec "$CONTAINER" pg_dump -U maxcom --no-owner "$DB" > "$OUT_TMP"

# pg_dump 16.10 and newer append a \unrestrict line after the final comment
tail -n 5 "$OUT_TMP" | grep -q '^-- PostgreSQL database dump complete$' ||
  die "the dump is incomplete"

mv "$OUT_TMP" "$OUT"
OUT_TMP=

# ----------------------------------------------------------------------------
echo "== Loading $OUT into a clean database to verify it"

psql_admin <<SQL
CREATE DATABASE $CHECK_DB OWNER maxcom;
SQL
docker exec -i "$CONTAINER" psql -X -q -v ON_ERROR_STOP=1 -U maxcom -d "$CHECK_DB" < "$OUT"

counts="SELECT (SELECT count(*) FROM topics), (SELECT count(*) FROM comments),
               (SELECT count(*) FROM msgbase), (SELECT count(*) FROM users), (SELECT count(*) FROM tags_values)"
before=$(docker exec "$CONTAINER" psql -X -At -U maxcom -d "$DB" -c "$counts")
after=$(docker exec "$CONTAINER" psql -X -At -U maxcom -d "$CHECK_DB" -c "$counts")

[ "$before" = "$after" ] || die "row counts differ after loading the dump: '$before' vs '$after'"

psql_admin <<SQL
DROP DATABASE $CHECK_DB;
SQL

echo "== Done: $OUT ($(wc -c < "$OUT" | tr -d ' ') bytes)"
echo "Load it as usual; mvn liquibase:update should then apply no changesets."
