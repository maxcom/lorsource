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

// Изменения текста на странице истории правок (history-diff.js): сервер присылает unified diff каждой правки,
// скрипт рисует его средствами diff2html и связывает переключатель формата со страницей. DOM в Node нет — страница
// собрана из фейковых элементов. Настоящий diff2html подключается в последней группе: после сборки он лежит
// в target/, куда его распаковывает Maven

'use strict';

const {describe, test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const project = path.join(__dirname, '../../..');
const webapp = path.join(project, 'src/main/webapp');
const historyDiffSource = fs.readFileSync(path.join(webapp, 'js/history-diff.js'), 'utf8');
const historyJsp = fs.readFileSync(path.join(webapp, 'WEB-INF/jsp/history.jsp'), 'utf8');
const historyPollTag = fs.readFileSync(path.join(webapp, 'WEB-INF/tags/history-poll.tag'), 'utf8');
const historyScss = fs.readFileSync(path.join(webapp, 'sass/_history.scss'), 'utf8');
const mixinsScss = fs.readFileSync(path.join(webapp, 'sass/_mixins.scss'), 'utf8');

// В браузере history-diff.js — обычный скрипт: кладёт HistoryDiff в window и, если загружен Diff2Html, сразу
// начинает рисовать. Здесь он выполняется в функции, которой window передаётся параметром
function loadHistoryDiff(window = {}) {
  new Function('window', historyDiffSource)(window);
  return window.HistoryDiff;
}

const HistoryDiff = loadHistoryDiff();

// Diff такой, какой присылает TextDiff: кусок с первой строки и кусок, перед которым строки пропущены
const Diff =
  '--- edit-7\n' +
  '+++ edit-7\n' +
  '@@ -1,4 +1,4 @@\n' +
  ' line one\n' +
  '-old two\n' +
  '+new two\n' +
  ' line three\n' +
  ' line four\n' +
  '@@ -20,3 +20,4 @@\n' +
  ' line twenty\n' +
  '+added\n' +
  ' line twenty two\n';

// diff2html, который только записывает вызовы и возвращает заранее заданный HTML
function recordingDiff2html(html = '<div class="d2h-wrapper">…</div>') {
  const calls = [];
  return {
    calls,
    html(text, config) {
      calls.push({text, config});
      return html;
    }
  };
}

// Элемент таблицы: классы, первый ребёнок и то, что с ним делает render
function fakeElement(classes, firstElementChild = null) {
  return {
    classes,
    firstElementChild,
    attributes: {},
    replacedBy: null,
    removed: false,
    classList: {contains: (name) => classes.includes(name)},
    setAttribute(name, value) {
      this.attributes[name] = value;
    },
    remove() {
      this.removed = true;
    },
    replaceWith(replacement) {
      this.replacedBy = replacement;
    }
  };
}

// .d2h-wrapper, каким его разбирает браузер из HTML diff2html: первая строка таблицы, ячейки с номерами строк
// и надписи разделителей между кусками
function fakeWrapper(firstRow, numberCells, labels = []) {
  return {
    firstRow,
    numberCells,
    labels,
    replacedBy: null,
    replaceWith(replacement) {
      this.replacedBy = replacement;
    },
    querySelector(selector) {
      assert.equal(selector, '.d2h-diff-tbody tr', 'в таблице ищется только первая строка');
      return firstRow;
    },
    querySelectorAll(selector) {
      const found = {
        '.d2h-code-linenumber, .d2h-code-side-linenumber': numberCells,
        'td.d2h-info > div': labels
      };

      assert.ok(found[selector], 'неизвестный запрос к таблице: ' + selector);
      return found[selector];
    }
  };
}

// Панель .history-diff со скрытым источником; mount строит элемент из HTML, который записал innerHTML
function fakePanel(diff, mount) {
  const panel = {
    mounted: null,
    appended: [],
    source: {textContent: diff, hidden: true},
    querySelector(selector) {
      if (selector === '.history-diff-source') return panel.source;
      assert.equal(selector, '.d2h-wrapper', 'в панели ищутся только источник и нарисованная таблица');
      return panel.mounted;
    },
    appendChild(child) {
      panel.mounted = child;
      panel.appended.push(child);
    },
    ownerDocument: {
      createElement(tag) {
        assert.equal(tag, 'div');
        return {
          set innerHTML(html) {
            this.firstElementChild = mount(html);
          }
        };
      }
    }
  };
  return panel;
}

// Страница: переключатель формата, панели с diff, свёрнутые тексты. checked — отмеченный переключатель формата
function fakePage({panels = [], checked = 'line-by-line', toolbar = true, readyState = 'interactive'} = {}) {
  const listeners = {toolbar: [], document: [], desktop: []};
  const control = {
    hidden: true,
    checked,
    addEventListener(type, listener) {
      assert.equal(type, 'change');
      listeners.toolbar.push(listener);
    },
    querySelector(selector) {
      assert.equal(selector, 'input[name="history-format"]:checked');
      return {value: control.checked};
    }
  };
  const document = {
    readyState,
    getElementById(id) {
      assert.equal(id, 'historyButtonBar');
      return toolbar ? control : null;
    },
    querySelectorAll(selector) {
      assert.equal(selector, '.history-diff');
      return panels;
    },
    addEventListener(type, listener) {
      assert.equal(type, 'DOMContentLoaded');
      listeners.document.push(listener);
    }
  };
  const desktop = {
    matches: true,
    addEventListener(type, listener) {
      assert.equal(type, 'change');
      listeners.desktop.push(listener);
    }
  };
  const fire = (name, event) => listeners[name].forEach((listener) => listener(event));
  return {document, desktop, control, fire};
}

// Страница с панелями, на которой каждая отрисовка записывает формат
function recordedPage(options = {}) {
  const rendered = [];
  const page = fakePage({...options, panels: (options.panels || [Diff]).map((diff) => (
    fakePanel(diff, () => fakeWrapper(null, []))
  ))});
  const diff2html = {
    html(text, config) {
      rendered.push(config.outputFormat);
      return '';
    }
  };
  return {...page, rendered, diff2html};
}

const radio = (value) => ({matches: () => true, value});

describe('history-diff.js: настройки diff2html', () => {
  test('два формата, перенос длинных строк и цвета темы вместо схемы diff2html', () => {
    for (const format of ['line-by-line', 'side-by-side']) {
      const config = HistoryDiff.renderConfig(format);

      assert.equal(config.outputFormat, format);
      assert.equal(config.wrapLines, true, 'длинная строка переносится, а не уводит панель вбок');
      assert.equal(config.drawFileList, false, 'файл один — список файлов не нужен');
      assert.equal(config.colorScheme, 'light', 'поверх светлой схемы цвета берут токены темы (_history.scss)');
      // свои шаблоны библиотека собирает в функцию через new Function — запрещено CSP сайта
      assert.equal('rawTemplates' in config, false, 'свои шаблоны передавать нельзя');
      assert.equal('compiledTemplates' in config, false, 'свои шаблоны передавать нельзя');
    }
  });
});

describe('history-diff.js: разделители между кусками', () => {
  const labels = (texts) => texts.map((text) => ({textContent: text}));

  test('шапка куска заменяется надписью, остальное в разделителях не трогается', () => {
    const all = labels(['@@ -20,3 +20,4 @@', '@@ -40 +41 @@', 'не шапка']);

    HistoryDiff.labelSeparators({querySelectorAll: () => all});

    assert.deepEqual(
      all.map((label) => label.textContent),
      ['Неизменённые строки пропущены', 'Неизменённые строки пропущены', 'не шапка']);
  });

  test('надписи ищутся только в ячейках-разделителях: строка текста класса d2h-info не имеет', () => {
    assert.throws(
      () => HistoryDiff.labelSeparators({
        querySelectorAll(selector) {
          assert.equal(selector, 'td.d2h-info > div');
          throw new Error('запрошено');
        }
      }),
      /запрошено/);
  });
});

describe('history-diff.js: первый кусок diff', () => {
  const cases = [
    ['@@ -1,4 +1,4 @@', true, 'изменение в начале текста'],
    ['@@ -1,1 +1,1 @@', true, 'однострочный текст'],
    ['@@ -0,0 +1,2 @@', true, 'весь текст добавлен'],
    ['@@ -1,3 +0,0 @@', true, 'весь текст удалён'],
    ['--- edit-7\n+++ edit-7\n@@ -1,2 +1,2 @@', true, 'diff с заголовком'],
    ['@@ -1,2 +1,2 @@\n@@ -19,3 +19,3 @@', true, 'важен только первый кусок'],
    ['@@ -4,7 +4,7 @@', false, 'над первым куском строки пропущены'],
    ['@@ -2,3 +1,3 @@', false, 'на одной из сторон над куском строки пропущены'],
    ['@@ -5,2 +5,2 @@\n см. @@ -1,1 +1,1 @@ в тексте', false, 'шапка внутри строки текста — не шапка']
  ];

  for (const [diff, expected, name] of cases) {
    test(`${name}: ${expected}`, () => {
      assert.equal(HistoryDiff.startsAtFirstLine(diff), expected);
    });
  }
});

describe('history-diff.js: отрисовка панели', () => {
  function panelWithFirstRow(firstRowClasses) {
    const firstRow = fakeElement([], fakeElement(firstRowClasses));
    const numberCells = [fakeElement(['d2h-code-linenumber', 'd2h-cntx']), fakeElement(['d2h-code-side-linenumber', 'd2h-ins'])];
    const labels = [{textContent: '@@ -1,4 +1,4 @@'}, {textContent: '@@ -20,3 +20,4 @@'}];
    const wrapper = fakeWrapper(firstRow, numberCells, labels);
    const mounted = [];
    const panel = fakePanel(Diff, (html) => {
      mounted.push(html);
      return wrapper;
    });
    return {panel, firstRow, numberCells, labels, wrapper, mounted};
  }

  test('таблица встаёт в панель, а diff2html получает diff записи с настройками формата', () => {
    const {panel, wrapper, mounted} = panelWithFirstRow(['d2h-info']);
    const diff2html = recordingDiff2html();

    HistoryDiff.render(panel, 'side-by-side', diff2html);

    assert.deepEqual(diff2html.calls, [{text: Diff, config: HistoryDiff.renderConfig('side-by-side')}]);
    assert.deepEqual(mounted, ['<div class="d2h-wrapper">…</div>'], 'в панель идёт то, что вернул diff2html');
    assert.deepEqual(panel.appended, [wrapper]);
  });

  test('первый кусок с первой строки: разделитель над ним удаляется', () => {
    const {panel, firstRow} = panelWithFirstRow(['d2h-code-linenumber', 'd2h-info']);

    HistoryDiff.render(panel, 'line-by-line', recordingDiff2html());

    assert.equal(firstRow.removed, true);
  });

  test('разделитель остаётся, когда над первым куском строки пропущены', () => {
    const skipped =
      '--- edit-7\n+++ edit-7\n@@ -4,4 +4,4 @@\n line four\n-old five\n+new five\n line six\n line seven\n';
    const firstRow = fakeElement([], fakeElement(['d2h-info']));
    const panel = fakePanel(skipped, () => fakeWrapper(firstRow, []));

    HistoryDiff.render(panel, 'line-by-line', recordingDiff2html());

    assert.equal(firstRow.removed, false);
  });

  test('первая строка таблицы — не разделитель: она остаётся', () => {
    const {panel, firstRow} = panelWithFirstRow(['d2h-code-linenumber', 'd2h-del']);

    HistoryDiff.render(panel, 'line-by-line', recordingDiff2html());

    assert.equal(firstRow.removed, false);
  });

  test('номера строк скрыты и для скринридера — в обоих форматах', () => {
    const {panel, numberCells} = panelWithFirstRow([]);

    HistoryDiff.render(panel, 'line-by-line', recordingDiff2html());

    assert.deepEqual(numberCells.map((cell) => cell.attributes), [{'aria-hidden': 'true'}, {'aria-hidden': 'true'}]);
  });

  test('надпись разделителя — в готовой таблице', () => {
    const {panel, labels} = panelWithFirstRow(['d2h-code-linenumber', 'd2h-cntx']);

    HistoryDiff.render(panel, 'line-by-line', recordingDiff2html());

    assert.deepEqual(labels.map((label) => label.textContent), ['Неизменённые строки пропущены', 'Неизменённые строки пропущены']);
  });

  test('при смене формата таблица заменяется, а источник остаётся на месте', () => {
    const {panel, wrapper: first} = panelWithFirstRow([]);
    const second = fakeWrapper(fakeElement([], fakeElement(['d2h-info'])), []);

    HistoryDiff.render(panel, 'line-by-line', recordingDiff2html());
    assert.deepEqual(panel.appended, [first]);

    panel.ownerDocument.createElement = () => ({
      set innerHTML(_) {
        this.firstElementChild = second;
      }
    });

    HistoryDiff.render(panel, 'side-by-side', recordingDiff2html());

    assert.equal(first.replacedBy, second);
    assert.deepEqual(panel.appended, [first], 'второй таблицы в панели не появляется');
  });
});

describe('history-diff.js: переключатель формата', () => {
  test('инициализация рисует панели отмеченным форматом и показывает переключатель формата', () => {
    const page = recordedPage();

    HistoryDiff.init(page.document, page.diff2html, page.desktop);

    assert.deepEqual(page.rendered, ['line-by-line']);
    assert.equal(page.control.hidden, false);
  });

  test('формат читается с переключателя, а не предполагается: страницу из кэша возвращают с выбором посетителя', () => {
    const page = recordedPage({checked: 'side-by-side'});

    HistoryDiff.init(page.document, page.diff2html, page.desktop);

    assert.deepEqual(page.rendered, ['side-by-side']);
  });

  test('«В две колонки» перерисовывает все панели', () => {
    const page = recordedPage({panels: [Diff, Diff + '+more\n']});

    HistoryDiff.init(page.document, page.diff2html, page.desktop);
    page.control.checked = 'side-by-side';

    page.fire('toolbar', {target: radio('side-by-side')});

    assert.deepEqual(page.rendered, ['line-by-line', 'line-by-line', 'side-by-side', 'side-by-side']);
  });

  test('на узком экране панели построчно, что бы ни выбрали', () => {
    const page = recordedPage({checked: 'side-by-side'});
    page.desktop.matches = false;

    HistoryDiff.init(page.document, page.diff2html, page.desktop);
    page.fire('toolbar', {target: radio('side-by-side')});

    assert.deepEqual(page.rendered, ['line-by-line', 'line-by-line']);
  });

  test('когда экран стал широким, панели перерисовываются выбранным форматом — и обратно', () => {
    const page = recordedPage({checked: 'side-by-side'});
    page.desktop.matches = false;

    HistoryDiff.init(page.document, page.diff2html, page.desktop);
    page.desktop.matches = true;
    page.fire('desktop', {});

    assert.deepEqual(page.rendered, ['line-by-line', 'side-by-side']);
  });

  test('страница без правок текста обходится без переключателя формата', () => {
    const page = recordedPage({toolbar: false, panels: []});

    HistoryDiff.init(page.document, page.diff2html, page.desktop);

    assert.deepEqual(page.rendered, []);
  });

  test('запись, diff которой не нарисовался, остаётся с сырым diff — остальные записи и переключатель формата работают', () => {
    const panels = [fakePanel(Diff, () => fakeWrapper(null, [])), fakePanel('broken', () => fakeWrapper(null, []))];
    const page = fakePage({panels});
    const diff2html = {
      html(text) {
        if (text === 'broken') throw new Error('bad diff');
        return '';
      }
    };
    const logged = [];
    const consoleError = console.error;

    console.error = (...args) => logged.push(args);
    try {
      HistoryDiff.init(page.document, diff2html, page.desktop);
    } finally {
      console.error = consoleError;
    }

    assert.equal(panels[0].source.hidden, true, 'нарисованная запись — с таблицей, сырой diff скрыт');
    assert.equal(panels[1].source.hidden, false, 'сырой diff показан');
    assert.equal(page.control.hidden, false, 'переключатель формата показан');
    assert.equal(logged.length, 1, 'ошибка попала в консоль');
  });
});

describe('history-diff.js: запуск', () => {
  function loadedPage(options) {
    const page = recordedPage(options);
    const window = {
      Diff2Html: page.diff2html,
      document: page.document,
      matchMedia: (query) => {
        assert.equal(query, HistoryDiff.DesktopMedia);
        return page.desktop;
      }
    };
    loadHistoryDiff(window);
    return page;
  }

  test('страница ещё разбирается: рисует после DOMContentLoaded', () => {
    const page = loadedPage({readyState: 'loading'});

    assert.deepEqual(page.rendered, [], 'скрипт грузится асинхронно и может прийти раньше конца страницы');

    page.fire('document', {});

    assert.deepEqual(page.rendered, ['line-by-line']);
    assert.equal(page.control.hidden, false);
  });

  test('разобранная страница: рисует сразу', () => {
    const page = loadedPage({readyState: 'interactive'});

    assert.deepEqual(page.rendered, ['line-by-line']);
  });
});

describe('страница истории (history.jsp, _history.scss)', () => {
  test('history-diff.js грузится после diff2html', () => {
    const wiring = historyJsp.replace(/\s+/g, ' ');

    assert.ok(wiring.includes(
      "$script('/js/diff2html.min.js?<lor:assetVersion/>', function () { " +
      "$script('/js/history-diff.js?<lor:assetVersion/>'); });"
    ), 'history-diff.js начинает рисовать, как только загрузится');
    assert.equal((wiring.match(/\$script\(/g) || []).length, 2, 'других скриптов страница не грузит');
  });

  test('легенда не ждёт скрипта: отметки, которые она поясняет, рисует сервер', () => {
    const legend = historyJsp.slice(
      historyJsp.indexOf('<div class="history-toolbar">'), historyJsp.indexOf('class="messages"'));

    assert.ok(historyJsp.indexOf('<c:if test="${hasDiff}">') < historyJsp.indexOf('<div class="history-toolbar">'),
      'отметок нет — нечего и пояснять');
    assert.match(legend, /^<div class="history-toolbar">/, 'панель управления не скрыта: без JavaScript видна легенда');
    assert.match(legend, /<div class="history-legend">\s*<span class="history-swatch history-swatch-del">- удалено<\/span>\s*<span class="history-swatch history-swatch-ins">\+ добавлено<\/span>/);
  });

  test('переключатель формата скрыт до запуска скрипта и есть только у правок с изменениями текста', () => {
    const toolbar = historyJsp.indexOf('<div class="history-toolbar">');
    const textDiff = historyJsp.indexOf('<c:if test="${hasTextDiff}">');
    const formatSwitch = historyJsp.indexOf('<div id="historyButtonBar" class="history-format-group"');

    assert.ok(toolbar < textDiff && textDiff < formatSwitch,
      'панелей с diff нет — переключать нечего; менять текст правка может и без того');
    assert.match(historyJsp.slice(formatSwitch),
      /^<div id="historyButtonBar" class="history-format-group" role="radiogroup" aria-labelledby="history-format-label" hidden>/,
      'показывает history-diff.js: без JavaScript переключать нечего');

    const group = historyJsp.slice(formatSwitch, historyJsp.indexOf('</c:if>', formatSwitch));

    assert.match(group, /name="history-format" value="line-by-line" checked/);
    assert.match(group, /name="history-format" value="side-by-side"/);
  });

  test('отметки в заголовке, тегах и опросе записи рисует сервер', () => {
    assert.ok(historyJsp.includes('<div class="msg_header history-header">'), 'стилям отметок нужен класс записи');
    assert.ok(historyJsp.includes('<h2><c:out value="${editHistory.titleHtml}" escapeXml="false"/></h2>'),
      'заголовок приходит с отметками; текст его экранирован на сервере');
    assert.ok(historyJsp.includes('<l:tags list="${editHistory.tags}" ' +
      'added="${editHistory.addedTags}" removed="${editHistory.removedTags}"/>'),
    'теги знают, какие из них добавлены и какие удалены');
    assert.match(historyScss, /#bd \.history-header h2 ins,\s*#bd \.history-header h2 del,\s*#bd \.history-header \.tags ins\.tag,\s*#bd \.history-header \.tags del\.tag,\s*#bd \.msg_body \.history-poll ins,\s*#bd \.msg_body \.history-poll del \{/,
      'отметки заголовка, тегов и опроса стилизованы одним правилом: с id — иначе тема перебивает цвет (#bd h2 *)');
  });

  test('опрос записи: страница истории не рисует форму голосования, отметки получает от сервера', () => {
    assert.ok(historyJsp.includes('<lor:history-poll poll="${editHistory.poll}" diff="${editHistory.pollDiff}"/>'),
      'опрос записи передаёт тегу то, что правка в нём изменила');
    assert.ok(!historyJsp.includes('lor:poll-form'), 'страница истории показывает опрос без формы голосования');

    // ins и del обёртывают только подпись варианта: интерактивного содержимого — переключателя — в них быть не должно
    assert.match(historyPollTag, /<input[^>]*\bdisabled\b[^>]*>\s*<c:choose>/, 'переключатель остаётся вне отметок');
    assert.match(historyPollTag, /<del>\$\{fn:escapeXml\(variant\.label\)\}<\/del>/, 'подпись удалённого варианта экранируется');
    assert.match(historyPollTag, /<ins>\$\{fn:escapeXml\(variant\.label\)\}<\/ins>/, 'подпись добавленного варианта экранируется');

    // подпись переименованного варианта приходит с отметками с сервера: текст в ней уже экранирован
    assert.match(historyPollTag, /<c:when test="\$\{not empty diff && diff\.renamed\[variant\.id\] != null\}">\s*<c:out value="\$\{diff\.renamed\[variant\.id\]\}" escapeXml="false"\/>/);

    // строка о мультивыборе — только у правки, которая его переключила
    assert.match(historyPollTag, /<c:if test="\$\{not empty diff && diff\.oldMultiSelect != null\}">\s*<p class="history-poll-multiselect">/);
  });

  test('diff записи экранируется и без JavaScript остаётся виден', () => {
    assert.ok(historyJsp.includes('<pre class="history-diff-source" hidden><c:out value="${editHistory.diff}"/></pre>'));
    assert.match(historyJsp, /<noscript>\s*<style>[\s\S]*?\.history-diff-source\[hidden\] \{ display: block; \}/);
  });

  test('doctype первым: до head.jsp в странице только директивы и комментарии', () => {
    // head.jsp выводит <!DOCTYPE html>. Тег раньше него (так стоял meta robots) переводит страницу
    // в quirks mode, где таблица не наследует color — текст diff становился чёрным на тёмной панели
    const beforeHead = historyJsp
      .slice(0, historyJsp.indexOf('<jsp:include page="/WEB-INF/jsp/head.jsp"/>'))
      .replace(/<%--[\s\S]*?--%>/g, '')
      .replace(/<%@[\s\S]*?%>/g, '')
      .trim();

    assert.equal(beforeHead, '', 'разметка до head.jsp выключает standards mode');
  });

  test('две колонки предлагаются с той же ширины, с которой их рисует скрипт', () => {
    const desktops = /\$media == desktops \{\s*@media (only screen and \(min-width: [\d.]+em\))/.exec(mixinsScss);

    assert.ok(desktops, 'respond-to(desktops) не найден в _mixins.scss');
    assert.equal(HistoryDiff.DesktopMedia, desktops[1]);
    assert.match(historyScss, /\.history-format-group \{\s*display: none;\s*@include respond-to\(desktops\)/,
      'на узком экране переключатель формата скрыт целиком');
    assert.match(historyScss, /\.history-format-group \{[\s\S]*?&\[hidden\] \{\s*display: none;/,
      'до запуска скрипта переключатель скрыт и на широком экране');
  });
});

// Настоящий diff2html лежит в target/, куда Maven распаковывает webjar на generate-sources — раньше, чем
// идут эти тесты. Без сборки его нет
function findDiff2html() {
  const target = path.join(project, 'target');
  if (!fs.existsSync(target)) return null;

  for (const dir of fs.readdirSync(target)) {
    const versions = path.join(target, dir, 'js/META-INF/resources/webjars/diff2html');
    if (!fs.existsSync(versions)) continue;

    for (const version of fs.readdirSync(versions)) {
      const bundle = path.join(versions, version, 'bundles/js/diff2html.min.js');
      if (fs.existsSync(bundle)) return bundle;
    }
  }
  return null;
}

// Оба скрипта в контексте, где код нельзя собрать из строки — как на сайте, где это запрещает
// Content-Security-Policy (script-src 'self' 'unsafe-inline'). Отрисовка целиком идёт здесь: со своими
// шаблонами diff2html собирал бы их через new Function и падал с EvalError — на настоящей странице,
// в Node этого не видно
function loadWithoutEval(bundle) {
  const context = vm.createContext({
    document: {readyState: 'loading', addEventListener() {}} // страница не разобрана: history-diff.js ждёт события
  }, {codeGeneration: {strings: false}});

  context.window = context;
  vm.runInContext(fs.readFileSync(bundle, 'utf8'), context, {filename: 'diff2html.min.js'});
  vm.runInContext(historyDiffSource, context, {filename: 'history-diff.js'});

  return {
    context,
    // выполняет body в этом контексте; vars доступны в нём как __<имя>
    withVars(vars, body) {
      for (const [name, value] of Object.entries(vars)) context['__' + name] = value;
      return vm.runInContext(body, context);
    }
  };
}

describe('настоящий diff2html', () => {
  const bundle = findDiff2html();
  const built = {skip: bundle ? false : 'webjar diff2html не распакован — нужна сборка (mvn compile)'};
  const noEval = bundle ? loadWithoutEval(bundle) : null;

  // Кроме знаков разметки — HTML: diff2html обязан его экранировать, текст записи пишет посетитель
  const DiffWithHtml =
    '--- edit-7\n' +
    '+++ edit-7\n' +
    '@@ -1,4 +1,4 @@\n' +
    ' <b>жирный</b> & "кавычки"\n' +
    '-old <script>alert(1)</script>\n' +
    '+new <script>alert(2)</script>\n' +
    ' line three\n' +
    ' line four\n' +
    '@@ -20,3 +20,4 @@\n' +
    ' line twenty\n' +
    '+<img src=x onerror=alert(3)>\n' +
    ' line twenty two\n';

  test('свои шаблоны библиотеке не передать: она собирает их в функцию через new Function', built, () => {
    const withTemplates = {...noEval.context.HistoryDiff.renderConfig('line-by-line'), rawTemplates: {'generic-line': '<div></div>'}};

    assert.throws(
      () => noEval.withVars({diff: DiffWithHtml, config: withTemplates}, 'Diff2Html.html(__diff, __config)'),
      /Code generation from strings disallowed/);
  });

  for (const format of ['line-by-line', 'side-by-side']) {
    test(`${format}: разделители, экранирование и раскладка — какие ждут страница и стили`, built, () => {
      const html = noEval.withVars(
        {diff: DiffWithHtml, config: noEval.context.HistoryDiff.renderConfig(format)},
        'Diff2Html.html(__diff, __config)');

      const firstRow = /<tbody class="d2h-diff-tbody">\s*(<tr>[\s\S]*?<\/tr>)/.exec(html);
      assert.ok(firstRow, 'таблица с diff есть');
      assert.match(firstRow[1], /^<tr>\s*<td[^>]*class="[^"]*\bd2h-info\b/,
        'разделитель — первая строка таблицы, d2h-info стоит на её первой ячейке');

      // разделители diff2html подписывает шапками кусков; history-diff.js меняет надпись в готовой таблице
      const separators = [...html.matchAll(/<td[^>]*class="[^"]*\bd2h-info\b[^"]*"[^>]*>\s*<div[^>]*>([^<]*)<\/div>/g)]
        .map((match) => ({textContent: match[1]}));

      assert.deepEqual(separators.map((label) => label.textContent), ['@@ -1,4 +1,4 @@', '@@ -20,3 +20,4 @@'],
        'по разделителю на кусок, в каждом — шапка куска');

      HistoryDiff.labelSeparators({querySelectorAll: () => separators});

      assert.deepEqual(separators.map((label) => label.textContent),
        ['Неизменённые строки пропущены', 'Неизменённые строки пропущены']);

      assert.doesNotMatch(html, /<script|<img |<b>/, 'текст записи экранируется');
      assert.ok(html.includes('&lt;script&gt;alert(<del>1</del>)&lt;&#x2F;script&gt;'), 'экранированный текст внутри выделения');
      assert.ok(html.includes('&lt;b&gt;жирный&lt;&#x2F;b&gt; &amp; &quot;кавычки&quot;'));

      assert.match(html, /<del>old<\/del>/, 'изменённые слова выделены');
      assert.match(html, /<ins>new<\/ins>/);

      const lineNumbers = format === 'line-by-line' ? 'd2h-code-linenumber' : 'd2h-code-side-linenumber';
      assert.ok(html.includes(`<td class="${lineNumbers} `),
        'номера строк — ячейки таблицы: _history.scss схлопывает их ширину, не удаляя');
      if (format === 'side-by-side') {
        assert.match(html, /<table class="d2h-diff-table">\s*<colgroup><col><col><col><col><\/colgroup>/,
          'в две колонки ширины колонок заданы в colgroup: _history.scss обнуляет нечётные');
      }
    });
  }
});
