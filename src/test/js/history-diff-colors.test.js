/*
 * Copyright 1998-2026 Linux.org.ru
 *    Licensed under the Apache License, Version 2.0 (the "License");
 *    you may not use this file except in compliance with the License.
 *    You may obtain a copy of the License at
 *
 *        http://www.apache.org/licenses/LICENSE-2.0
 *
 *    Unless required by applicable law or agreed to in writing, software
 *    distributed under the License is distributed on an "AS IS" BASIS,
 *    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *    See the License for the specific language governing permissions and
 *    limitations under the License.
 */

// Цвета изменений на странице истории правок — токены --diff-* в _colors.scss каждой темы. Текст должен читаться на
// каждом из фонов панели с diff и на подложках отметок в заголовке, тегах и опросе записи: контраст не ниже 4.5:1
// (WCAG AA). Какие цвета на каких фонах — в doc/history-diff.md

'use strict';

const {describe, test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const sass = path.join(__dirname, '../../../src/main/webapp/sass');
const MinContrast = 4.5;

// Темы и где в их _colors.scss лежат токены: блок :root либо, у tango, блоки внутри mixin'ов dark и light. Фон
// записи — токен messageBackground, по умолчанию --article-background
const themes = {
  tango: {file: 'tango/_colors.scss', blocks: {'dark': '@mixin dark(', 'light': '@mixin light('}},
  black: {file: 'black/_colors.scss', blocks: {'': ':root {'}},
  waltz: {file: 'waltz/_colors.scss', blocks: {'': ':root {'}},
  white2: {file: 'white2/_colors.scss', blocks: {'': ':root {'}, messageBackground: 'nav-background'},
  zomg_ponies: {file: 'zomg_ponies/_colors.scss', blocks: {'': ':root {'}}
};

// Текст от открывающей скобки до парной ей закрывающей
function bracedBlock(source, openBrace) {
  let depth = 0;

  for (let i = openBrace; i < source.length; i++) {
    if (source[i] === '{') depth++;
    if (source[i] === '}' && --depth === 0) return source.slice(openBrace + 1, i);
  }

  throw new Error('незакрытая скобка');
}

// Токены блока: имя без «--» → значение. Комментарии убраны: в них упоминаются токены с двоеточием
function tokensOf(block) {
  const text = block.replace(/\/\*[\s\S]*?\*\//g, '').replace(/^\s*\/\/.*$/gm, '');
  const tokens = {};

  for (const [, name, value] of text.matchAll(/--([a-z0-9-]+)\s*:\s*([^;]+);/g)) tokens[name] = value.trim();

  return tokens;
}

function scssVariables(source) {
  const variables = {};

  for (const [, name, value] of source.matchAll(/^\$([\w-]+):\s*([^;]+);/gm)) variables[name] = value.trim();

  return variables;
}

// Значение токена — цвет: ссылки var(--токен) и $переменная/ #{$переменная} раскрываются
function colourOf(name, tokens, variables) {
  let value = tokens[name];

  if (value === undefined) throw new Error('токен --' + name + ' не найден');

  for (let hop = 0; hop < 10; hop++) {
    const token = /^var\(--([a-z0-9-]+)\)$/.exec(value);
    const scss = /^(?:#\{)?\$([\w-]+)\}?$/.exec(value);

    if (token) {
      value = tokens[token[1]];
    } else if (scss) {
      value = variables[scss[1]];
    } else {
      break;
    }

    if (value === undefined) throw new Error('не раскрылось значение --' + name);
  }

  const hex = /^#([0-9a-f]{3}|[0-9a-f]{6})$/i.exec(value);
  const rgba = /^rgba?\(([^)]+)\)$/.exec(value);

  if (hex) {
    const full = hex[1].length === 3 ? [...hex[1]].map((digit) => digit + digit).join('') : hex[1];
    return {rgb: [0, 2, 4].map((i) => parseInt(full.slice(i, i + 2), 16)), alpha: 1};
  }
  if (rgba) {
    const [r, g, b, alpha = 1] = rgba[1].split(/[\s,]+/).filter(Boolean).map(Number);
    return {rgb: [r, g, b], alpha};
  }

  throw new Error(`--${name}: не цвет — «${value}»`);
}

// Полупрозрачный цвет (top) по непрозрачному фону
const blend = ({rgb, alpha}, bottom) => rgb.map((channel, i) => channel * alpha + bottom[i] * (1 - alpha));

function luminance([r, g, b]) {
  const linear = (channel) => {
    const srgb = channel / 255;
    return srgb <= 0.04045 ? srgb / 12.92 : ((srgb + 0.055) / 1.055) ** 2.4;
  };

  return 0.2126 * linear(r) + 0.7152 * linear(g) + 0.0722 * linear(b);
}

function contrast(first, second) {
  const [light, dark] = [luminance(first), luminance(second)].sort((a, b) => b - a);
  return (light + 0.05) / (dark + 0.05);
}

function palette(source, marker, messageBackground = 'article-background') {
  const tokens = tokensOf(bracedBlock(source, source.indexOf('{', source.indexOf(marker))));
  const variables = scssVariables(source);
  const colour = (name) => colourOf(name, tokens, variables);

  const opaque = (name) => colour(name).rgb;
  const panel = opaque('code-background');
  const background = (name) => blend(colour(name), panel);

  // Фон панели — как у блока кода темы; фон строки — тонировка цвета добавленного либо удалённого по фону панели,
  // бледнее у строки, где изменились отдельные слова
  const backgrounds = {
    'фон панели': panel,
    'фон добавленной строки': background('diff-ins-color'),
    'фон добавленной строки с изменёнными словами': background('diff-ins-change-color'),
    'фон удалённой строки': background('diff-del-color'),
    'фон удалённой строки с изменёнными словами': background('diff-del-change-color')
  };

  // Отметки в заголовке, тегах и опросе записи стоят на фоне записи; полупрозрачный фон записи лежит на основной
  // подложке страницы (zomg_ponies). Текст их — --diff-inline-text, где он задан, иначе --diff-mark-text
  const messageColour = colour(messageBackground);
  const message = messageColour.alpha < 1 ? blend(messageColour, opaque('main-background')) : messageColour.rgb;

  return {
    text: opaque('diff-panel-text'),
    // изменённое слово: подложка-«маркер» поверх фона строки с изменёнными словами
    marks: {'добавленной строки': blend(colour('diff-ins-mark-color'), backgrounds['фон добавленной строки с изменёнными словами']),
      'удалённой строки': blend(colour('diff-del-mark-color'), backgrounds['фон удалённой строки с изменёнными словами'])},
    markText: opaque('diff-mark-text'),
    // надпись разделителя стоит на фоне панели
    separator: opaque('diff-separator-color'),
    backgrounds,
    inlineText: opaque('diff-inline-text' in tokens ? 'diff-inline-text' : 'diff-mark-text'),
    inlineMarks: {
      'добавленного слова': blend(colour('diff-ins-mark-color'), message),
      'удалённого слова': blend(colour('diff-del-mark-color'), message)
    }
  };
}

function unreadable(checked) {
  return checked.filter(([, ratio]) => ratio < MinContrast).map(([name, ratio]) => `${name}: ${ratio.toFixed(2)}:1`);
}

for (const [theme, {file, blocks, messageBackground}] of Object.entries(themes)) {
  const source = fs.readFileSync(path.join(sass, file), 'utf8');

  for (const [mode, marker] of Object.entries(blocks)) {
    const name = `${theme}${mode ? ` ${mode}` : ''}`;

    test(`${name}: текст изменений читается на каждом фоне панели`, () => {
      const {text, marks, markText, separator, backgrounds} = palette(source, marker, messageBackground);
      const checked = [
        ...Object.entries(backgrounds).map(([name, background]) => [`текст, ${name}`, contrast(text, background)]),
        ...Object.entries(marks).map(([name, mark]) => [`изменённое слово, ${name}`, contrast(markText, mark)]),
        ['надпись разделителя, фон панели', contrast(separator, backgrounds['фон панели'])]
      ];

      assert.deepEqual(unreadable(checked), [],
        `контраст ниже ${MinContrast}:1 — подберите другие значения токенов --diff-* в ${file}`);
    });

    test(`${name}: отметки в заголовке, тегах и опросе записи читаются на фоне записи`, () => {
      const {inlineText, inlineMarks} = palette(source, marker, messageBackground);
      const checked = Object.entries(inlineMarks).map(([name, mark]) => [`текст, подложка ${name}`, contrast(inlineText, mark)]);

      assert.deepEqual(unreadable(checked), [],
        `контраст ниже ${MinContrast}:1 — подберите другие значения --diff-*-mark-color в ${file}` +
        ' или задайте --diff-inline-text');
    });
  }
}
