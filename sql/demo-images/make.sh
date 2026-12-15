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

# Генерирует placeholder-картинки demo.db: по каталогу на вариант с original.<ext> и производными
# 500px.jpg … 2000px.jpg — тот же набор файлов, что оставляет в images/<id>/ настоящая загрузка.
# Производные ровно N пикселей в ширину, как у настоящих загрузок (ImageUtil.resizeImage, FIT_TO_WIDTH):
# оригинал уже производной увеличивается.
#
# Как они раскладываются — doc/demo-db.md, «Картинки». Нужен ImageMagick 7 (magick) и шрифт TrueType:
# берётся первый из найденных, иначе задайте FONT=/path/to/font.ttf. Готовые файлы лежат в репозитории,
# сборка этот скрипт не запускает.

set -eu

DIR=$(cd "$(dirname "$0")" && pwd)

die() {
  echo "make.sh: $*" >&2
  exit 1
}

command -v magick >/dev/null 2>&1 || die "ImageMagick 7 (magick) is not installed"

FONT=${FONT:-}
if [ -z "$FONT" ]; then
  for candidate in /usr/share/fonts/truetype/dejavu/DejaVuSans.ttf \
                   /System/Library/Fonts/Supplemental/Arial.ttf; do
    if [ -f "$candidate" ]; then
      FONT=$candidate
      break
    fi
  done
fi

[ -n "$FONT" ] || die "no font found, set FONT=/path/to/font.ttf"

# ImageMagick задаёт смещение строкой вида +0-20 или +0+20: запятой в ней нет
offset() {
  if [ "$1" -lt 0 ]; then printf '%s' "$1"; else printf '+%s' "$1"; fi
}

# variant имя формат ширина высота цвет
variant() {
  name=$1
  ext=$2
  w=$3
  h=$4
  colour=$5

  # Единица макета — 1/12 короткой стороны: на неё отступает рамка, текст не заходит на три единицы
  unit=$((h / 12))
  [ "$unit" -le $((w / 12)) ] || unit=$((w / 12))

  # Имя вписывается в ширину: размер шрифта подбирается по ширине надписи в 100 пунктах и не бывает
  # крупнее 3.4 единицы, иначе блок текста не поместится по высоте
  available=$((w - 6 * unit))
  width=$(magick -font "$FONT" -pointsize 100 "label:$name" -format %w info:)
  pointsize=$((100 * available / width))
  [ "$pointsize" -le $((unit * 17 / 5)) ] || pointsize=$((unit * 17 / 5))
  small=$((pointsize / 2))

  # Три строки по центру: имя, над ним подпись, под ним размер. Строка занимает около 1.15 своего
  # размера, между строками четверть единицы
  shift_y=$((575 * (pointsize + small) / 1000 + unit / 4))
  up=$(offset "-$shift_y")
  down=$(offset "$shift_y")

  case $ext in
    jpg) set -- -quality 70 ;;
    png) set -- -colors 64 -define png:compression-level=9 ;;
    gif) set -- ;;
    *) die "unknown format: $ext" ;;
  esac

  mkdir -p "$DIR/$name"
  magick -size "${w}x${h}" "xc:$colour" \
    -fill none -stroke white -strokewidth $((unit / 6 + 2)) \
    -draw "rectangle $unit,$unit,$((w - unit - 1)),$((h - unit - 1))" \
    -stroke none -fill white -font "$FONT" -gravity center \
    -pointsize "$small" -annotate "+0$up" 'LOR demo' \
    -pointsize "$pointsize" -annotate +0+0 "$name" \
    -pointsize "$small" -annotate "+0$down" "${w}x${h}" \
    -strip "$@" "$DIR/$name/original.$ext"

  for size in 500 1000 1500 2000; do
    magick "$DIR/$name/original.$ext" -filter Lanczos -resize "${size}x" \
      -background white -alpha remove -strip -sampling-factor 4:2:0 -quality 60 "$DIR/$name/${size}px.jpg"
  done
}

# Варианты различаются тем, какие ветки просмотра изображений затрагивают (image.tag,
# PreparedImage.getSrcset): ссылка на оригинал появляется у изображений шире 1920 или выше 1080,
# оригинал попадает в srcset, только пока он не шире 2000.
variant landscape jpg 1600 1000 '#2b6cb0'  # обычный случай: без ссылки на оригинал, оригинал в srcset
variant portrait jpg 1200 1600 '#9b2c2c'   # портрет: ссылка из-за высоты
variant screenshot png 1920 1080 '#2f855a' # типичный скриншот: ссылка из-за ширины
variant panorama png 2400 600 '#6b46c1'    # очень широкий: оригинал шире 2000, в srcset только производные
variant gif gif 640 480 '#dd6b20'          # ImageParam.getExtension даёт gif для загрузок GIF
