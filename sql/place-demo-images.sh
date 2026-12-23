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

# Раскладывает placeholder-картинки demo.db (каталог demo-images/ рядом с этим скриптом). Файлы
# настоящих изображений в слепке не хранятся, а приложение показывает изображение, только если нашло
# его файлы в каталоге загрузки. Для каждой строки images из sql/demo.db создаётся
# <upload.path>/images/<id>/ с тем же набором файлов, что оставляет настоящая загрузка: original.<ext>
# и 500px.jpg … 2000px.jpg. Это жёсткие ссылки на placeholder, а копии, если файловая система жёстких
# ссылок не даёт.
#
# Сборка запускает скрипт на process-resources (maven-antrun-plugin, execution place-demo-images):
# target/ очищается mvn clean, поэтому раскладка повторяется при каждой сборке dev-сервера и тестов;
# профиль production её пропускает. Существующий каталог images/<id> не трогается — там может быть
# настоящая загрузка, — и ничего не удаляется, кроме собственных временных каталогов
# .place-demo-images-*. id слепка меньше следующего значения images_id_seq, поэтому с новыми загрузками
# placeholder-ы не пересекаются. Правила — doc/demo-db.md, «Картинки».

set -eu

SCRIPT_DIR=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$SCRIPT_DIR/.." && pwd)
DUMP=$SCRIPT_DIR/demo.db
PLACEHOLDERS=$SCRIPT_DIR/demo-images
CONFIG_DIR=$ROOT/src/main/webapp/WEB-INF
UPLOAD_PATH=

die() {
  echo "place-demo-images: $*" >&2
  exit 1
}

usage() {
  cat <<EOF
usage: sql/place-demo-images.sh [--upload-path DIR]

  --upload-path DIR  каталог загрузки вместо upload.path из config.properties.dist и локального
                     config.properties; относительный путь отсчитывается от текущего каталога
EOF
}

WORK=
TMP=
cleanup() {
  [ -z "$WORK" ] || rm -rf "$WORK"
  [ -z "$TMP" ] || rm -rf "$TMP"
}

trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

while [ $# -gt 0 ]; do
  option=$1

  case $option in
    --upload-path)
      [ $# -ge 2 ] || die "option $option requires a value"
      UPLOAD_PATH=$2
      shift 2
      ;;
    -h | --help)
      usage
      exit 0
      ;;
    -*) die "unknown option: $option (see --help)" ;;
    *) die "unexpected argument: $option" ;;
  esac
done

if [ -z "$UPLOAD_PATH" ]; then
  # Как его читает applicationContext.xml: локальный config.properties перекрывает config.properties.dist,
  # но только ключами, которые в нём есть, — файл worktree-init или init-db.sh без upload.path значения не лишает
  for file in config.properties.dist config.properties; do
    value=
    if [ -f "$CONFIG_DIR/$file" ]; then
      value=$(sed -n 's/^[[:space:]]*upload\.path[[:space:]]*=[[:space:]]*//p' "$CONFIG_DIR/$file")
    fi

    [ -z "$value" ] || UPLOAD_PATH=$value
  done

  [ -n "$UPLOAD_PATH" ] ||
    die "upload.path is not set in $CONFIG_DIR/config.properties.dist or config.properties"

  # Относительный upload.path приложение отсчитывает от корня репозитория — рабочего каталога Maven и Jetty
  case $UPLOAD_PATH in /*) ;; *) UPLOAD_PATH=$ROOT/$UPLOAD_PATH ;; esac
fi

UPLOAD_PATH=${UPLOAD_PATH%/}

[ -f "$DUMP" ] || die "demo.db not found: $DUMP"

# Строки images — блок COPY дампа. Заголовок сверяется: изменись порядок или состав колонок, скрипт
# остановится здесь, а не взял бы не те поля.
grep -q '^COPY public.images (id, topic, deleted, extension, main, purged) FROM stdin;$' "$DUMP" ||
  die "unexpected format of images in demo.db: expected the columns id, topic, deleted, extension, main, purged"

WORK=$(mktemp -d "${TMPDIR:-/tmp}/place-demo-images.XXXXXX")

awk '/^COPY public\.images \(/ { inblock = 1; next }
     inblock && /^\\\.$/ { exit }
     inblock && NF != 6 { print > bad; next }
     inblock { print $1, $4 }' bad="$WORK/bad" "$DUMP" > "$WORK/images"

if [ -s "$WORK/bad" ]; then
  echo "place-demo-images: unexpected rows in the images block of demo.db:" >&2
  sed 's/^/  /' "$WORK/bad" >&2
  exit 1
fi

images=$UPLOAD_PATH/images
mkdir -p "$images"

# Временные каталоги прерванного запуска; параллельные запуски не поддерживаются
rm -rf "$images"/.place-demo-images-*

placed=0
present=0

# Чтение из файла, а не из канала: счётчики должны остаться в этом процессе
while read -r id ext; do
  [ -n "$id" ] || continue

  case $id in *[!0-9]*) die "unexpected image id in demo.db: $id" ;; esac

  # Вариант — по чётности id, чтобы соседние изображения одного топика различались
  case $ext in
    jpg) if [ $((id % 2)) -eq 0 ]; then variant=portrait; else variant=landscape; fi ;;
    png) if [ $((id % 2)) -eq 0 ]; then variant=panorama; else variant=screenshot; fi ;;
    gif) variant=gif ;;
    *) die "image $id: no placeholder for the extension '$ext' — add sql/demo-images/<variant> and choose it here" ;;
  esac

  dir=$images/$id

  if [ -e "$dir" ]; then
    present=$((present + 1))
    continue
  fi

  # Каталог собирается под временным именем и переименовывается целиком: частично заполненного
  # каталога не остаётся. Если за это время каталог появился сам, переименование вложило бы временный
  # каталог внутрь него, поэтому существование проверяется ещё раз.
  TMP=$images/.place-demo-images-$id
  mkdir "$TMP"

  for name in "original.$ext" 500px.jpg 1000px.jpg 1500px.jpg 2000px.jpg; do
    source=$PLACEHOLDERS/$variant/$name
    [ -f "$source" ] || die "placeholder missing: $source"
    ln "$source" "$TMP/$name" 2>/dev/null || cp "$source" "$TMP/$name"
  done

  if [ -e "$dir" ]; then
    rm -rf "$TMP"
  else
    mv "$TMP" "$dir"
    placed=$((placed + 1))
  fi

  TMP=
done < "$WORK/images"

[ "$placed" -eq 0 ] || echo "demo images: $placed placed into $images, $present already there"
