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

/* Изменения текста на странице истории правок (history.jsp).
 *
 * Diff считает сервер (ru.org.linux.edithistory.TextDiff) и вкладывает в pre.history-diff-source каждой записи;
 * здесь он превращается в таблицу diff2html. Библиотека грузится раньше этого файла и доступна как Diff2Html.
 * Без JavaScript остаются свёрнутые тексты версий и сырой diff. Отметки в заголовке и тегах записи, легенду
 * и переключатель формата рисует сервер — как страница устроена, в doc/history-diff.md */
(function (window) {
  'use strict';

  // Начиная с этой ширины экрана можно показать две колонки. Порог тот же, что respond-to(desktops)
  // в sass/_mixins.scss, которым _history.scss прячет переключатель формата
  const DesktopMedia = 'only screen and (min-width: 70em)';

  const SkippedLinesText = 'Неизменённые строки пропущены';

  // Шапка куска diff — ею diff2html подписывает разделитель между кусками
  const HunkHeader = /^@@ -\d+(?:,\d+)? \+\d+(?:,\d+)? @@/;

  function renderConfig(format) {
    return {
      drawFileList: false,
      outputFormat: format,
      matching: 'lines',
      diffStyle: 'word',
      wrapLines: true,
      // Цвета — не из схемы diff2html, а из токенов темы: .history-diff .d2h-wrapper в _history.scss
      colorScheme: 'light'
    };
  }

  // Первый кусок начинается с первой строки обоих текстов: над ним ничего не пропущено, разделитель перед ним
  // не нужен. Размер 0,0 — пустой текст (всё добавлено либо всё удалено)
  function startsAtFirstLine(diff) {
    return /^@@ -(?:0,0|1,\d+) \+(?:0,0|1,\d+) @@/m.test(diff);
  }

  // Разделитель между кусками подписывается понятной надписью. Свои шаблоны библиотеке не передать: она
  // собирает их в функцию через new Function, что запрещено Content-Security-Policy сайта, — поэтому надпись
  // ставится в готовой таблице. Строки текста она не заденет: класс d2h-info бывает только у разделителя
  function labelSeparators(wrapper) {
    wrapper.querySelectorAll('td.d2h-info > div').forEach((label) => {
      if (HunkHeader.test(label.textContent)) {
        label.textContent = SkippedLinesText;
      }
    });
  }

  // Рисует в панели таблицу diff в формате format. Источник — pre.history-diff-source внутри панели, он
  // остаётся на месте: по нему панель перерисовывается при смене формата
  function render(panel, format, diff2html) {
    const source = panel.querySelector('.history-diff-source');
    const holder = panel.ownerDocument.createElement('div');

    holder.innerHTML = diff2html.html(source.textContent, renderConfig(format));

    const wrapper = holder.firstElementChild; // .d2h-wrapper

    const firstRow = wrapper.querySelector('.d2h-diff-tbody tr');
    if (firstRow && firstRow.firstElementChild.classList.contains('d2h-info') &&
        startsAtFirstLine(source.textContent)) {
      firstRow.remove();
    }

    labelSeparators(wrapper);

    // Номера строк скрыты стилями (_history.scss); для скринридера их тоже нет
    wrapper.querySelectorAll('.d2h-code-linenumber, .d2h-code-side-linenumber').forEach((cell) => {
      cell.setAttribute('aria-hidden', 'true');
    });

    const previous = panel.querySelector('.d2h-wrapper');
    if (previous) {
      previous.replaceWith(wrapper);
    } else {
      panel.appendChild(wrapper);
    }
  }

  // Формат, которым сейчас рисуются панели: на экране уже двух колонок не предлагается, что бы ни выбрали
  function shownFormat(format, desktop) {
    return desktop.matches ? format : 'line-by-line';
  }

  function init(doc, diff2html, desktop) {
    // Переключатель формата скрыт, пока скрипт не покажет его: без JavaScript переключать нечего. Он есть, только
    // если на странице есть панели с diff
    const formatGroup = doc.getElementById('historyButtonBar');
    if (!formatGroup) return;

    const panels = doc.querySelectorAll('.history-diff');
    const formatInputs = 'input[name="history-format"]';

    // Отмеченный переключатель, а не константа: страницу из кэша истории браузер возвращает с выбором
    // посетителя
    function selectedFormat() {
      const checked = formatGroup.querySelector(formatInputs + ':checked');
      return checked ? checked.value : 'line-by-line';
    }

    function renderAll() {
      const format = shownFormat(selectedFormat(), desktop);
      panels.forEach((panel) => {
        try {
          render(panel, format, diff2html);
        } catch (error) {
          // Не получилось нарисовать — запись остаётся с сырым diff, как без JavaScript
          console.error('history-diff: diff не нарисован', error);
          panel.querySelector('.history-diff-source').hidden = false;
        }
      });
    }

    formatGroup.addEventListener('change', (event) => {
      if (event.target.matches(formatInputs)) {
        renderAll();
      }
    });

    renderAll();
    formatGroup.hidden = false;

    // Последним: браузер без addEventListener у MediaQueryList (Safari 13 и старше) перерисует панели
    // только после перезагрузки страницы, но нарисует их
    desktop.addEventListener('change', renderAll);
  }

  window.HistoryDiff = {DesktopMedia, renderConfig, startsAtFirstLine, labelSeparators, render, init};

  // Страница грузит этот файл после diff2html (history.jsp). Скрипт исполняется, как только загрузится, —
  // возможно, раньше, чем разобрана страница: тогда ждём DOMContentLoaded
  if (window.Diff2Html) {
    const start = () => init(window.document, window.Diff2Html, window.matchMedia(DesktopMedia));

    if (window.document.readyState === 'loading') {
      window.document.addEventListener('DOMContentLoaded', start);
    } else {
      start();
    }
  }
})(typeof window !== 'undefined' ? window : globalThis);
