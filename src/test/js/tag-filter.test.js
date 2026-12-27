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

// Фильтр тем по тегу (js/lor/tag-filter.js): кнопки в одну строку, стрелки прокрутки по краям появляются, только
// когда есть куда листать, текущая кнопка после загрузки не стоит под стрелкой

'use strict';

const {describe, test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const project = path.join(__dirname, '../../..');
const source = fs.readFileSync(path.join(project, 'src/main/webapp/js/lor/tag-filter.js'), 'utf8');

// Файл выполняется в функции с заглушками window, $ и document, как на странице: ready вызывает колбэк сразу.
// querySelectorAll возвращает фильтры, которые передал тест
function load({window = fakeWindow(), document = fakeDocument()} = {}) {
  return new Function(
    'window', '$', 'document',
    source +
      '\nreturn {tagFilterMoreLeft, tagFilterMoreRight, tagFilterStep, revealTagFilterScrollLeft, initTagFilter};')(
    window, () => ({ready(fn) { fn(); }}), document);
}

// Окно: matchMedia отвечает на вопрос про reduced motion, ResizeObserver есть, пока тест его не отключит
function fakeWindow({reduceMotion = false, resizeObserver = true} = {}) {
  return {
    matchMedia: (query) => ({matches: reduceMotion}),
    ResizeObserver: resizeObserver ?
      class {
        observe() {}
      } :
      undefined,
    addEventListener(type, listener) {
      (this.listeners ??= {})[type] ??= [];
      this.listeners[type].push(listener);
    }
  };
}

function fakeDocument(filters = []) {
  return {
    activeElement: null,
    filters,
    createElement(tag) {
      return fakeElement(tag);
    },
    querySelectorAll(selector) {
      assert.equal(selector, '.tag-filter');
      return filters;
    }
  };
}

// Элемент в том объёме, в каком его использует initTagFilter; listeners собирает, чтобы тест мог вызвать
function fakeElement(tag, props = {}) {
  const listeners = {};
  const classes = new Set();
  return {
    tagName: tag,
    className: '',
    style: {vars: {}, setProperty(name, value) { this.vars[name] = value; }},
    classList: {toggle(name, force) { if (force) classes.add(name); else classes.delete(name); }},
    hasClass: (name) => classes.has(name),
    setAttribute(name, value) { this[name] = value; },
    addEventListener(type, listener) { (listeners[type] ??= []).push(listener); },
    dispatch(type) { (listeners[type] || []).forEach((listener) => listener({})); },
    before(element) { (this.beforeElements ??= []).push(element); },
    focus() { this.focused = true; },
    getBoundingClientRect: () => ({left: 0, right: 0}),
    ...props
  };
}

// Фильтр с лентой: scrollWidth на 825 больше видимой ширины, как у 13 кнопок на телефоне; clientHeight — высота ряда
// кнопок; current — бокс текущей кнопки от начала содержимого ленты (null — текущей нет)
function fakeFilter({clientWidth = 374, scrollWidth = 1199, scrollLeft = 0, clientHeight = 28, current = null} = {}) {
  const filter = fakeElement('nav', {clientHeight});
  const nav = fakeElement('ul', {
    clientWidth, scrollWidth, scrollLeft, clientHeight,
    scrollBy(options) { this.scrolledBy = options; },
    getBoundingClientRect: () => ({left: 100})
  });
  if (current) {
    nav.currentElement = fakeElement('a', {
      getBoundingClientRect: () => ({left: 100 + current[0] - nav.scrollLeft, right: 100 + current[1] - nav.scrollLeft})
    });
  }
  nav.querySelector = (selector) => {
    assert.equal(selector, '[aria-current="page"]');
    return nav.currentElement ?? null;
  };
  filter.querySelector = (selector) => {
    assert.equal(selector, '.tag-filter__nav');
    return nav;
  };
  return {filter, nav};
}

// обе стрелки вставляются перед лентой: сначала «назад», затем «дальше»
const prevArrow = (nav) => nav.beforeElements[0];
const nextArrow = (nav) => nav.beforeElements[1];

describe('есть ли куда листать', () => {
  const api = load();

  test('в начале ленты слева листать нечего, справа — есть', () => {
    assert.equal(api.tagFilterMoreLeft(0), false);
    assert.equal(api.tagFilterMoreRight(0, 1199, 374), true);
  });

  test('в конце ленты справа листать нечего', () => {
    assert.equal(api.tagFilterMoreLeft(825), true);
    assert.equal(api.tagFilterMoreRight(825, 1199, 374), false);
  });

  test('дробный scrollLeft в пределах пикселя — ещё край', () => {
    assert.equal(api.tagFilterMoreLeft(0.4), false);
    assert.equal(api.tagFilterMoreRight(824.6, 1199, 374), false);
    assert.equal(api.tagFilterMoreLeft(1.5), true);
    assert.equal(api.tagFilterMoreRight(823.5, 1199, 374), true);
  });
});

describe('шаг стрелки', () => {
  const api = load();

  test('кнопки, стоявшие у края, переезжают к другому краю', () => {
    assert.equal(api.tagFilterStep(374, 36), 302);
  });

  test('на очень узкой ленте — полширины', () => {
    assert.equal(api.tagFilterStep(50, 36), 25);
  });
});

describe('прокрутка к текущей кнопке', () => {
  const api = load();
  const reveal = (left, right, scrollLeft = 0, scrollWidth = 1199, clientWidth = 374, edge = 36) =>
    api.revealTagFilterScrollLeft(left, right, scrollLeft, scrollWidth, clientWidth, edge);

  test('видна целиком — лента не двигается', () => {
    assert.equal(reveal(60, 90), null);
  });

  test('в начале ленты у левого края стрелки нет: кнопка с самого края видна', () => {
    assert.equal(reveal(0, 30), null);
  });

  test('за правым краем — встаёт за краем, который закрывает правая стрелка', () => {
    assert.equal(reveal(300, 380), 42);
  });

  test('впритык к правой стрелке — тоже отодвигается', () => {
    assert.equal(reveal(320, 345), 7);
  });

  test('левее видимой части — встаёт за краем, который закрывает левая стрелка', () => {
    assert.equal(reveal(100, 150, 200), 64);
  });

  test('не дальше концов ленты', () => {
    assert.equal(reveal(1150, 1199), 825);
    assert.equal(reveal(0, 150, 40), 0);
  });
});

describe('initTagFilter', () => {
  test('ставит стрелки по краям ленты и открывает правую, когда есть куда листать', () => {
    const {filter, nav} = fakeFilter();
    load({document: fakeDocument()}).initTagFilter(filter);

    const prev = prevArrow(nav);
    const next = nextArrow(nav);
    assert.equal(prev.tagName, 'button');
    assert.equal(prev['aria-label'], 'Предыдущие теги');
    assert.equal(prev.textContent, '<');
    assert.equal(next['aria-label'], 'Следующие теги');
    assert.equal(next.textContent, '>');
    assert.match(prev.className, /tag-filter__arrow--prev/);
    // при обходе по Tab стрелки идут раньше кнопок тегов
    assert.equal(nav.beforeElements.length, 2);

    assert.equal(filter.hasClass('tag-filter--more-right'), true);
    assert.equal(filter.hasClass('tag-filter--more-left'), false);
    assert.equal(filter.style.vars['--tag-filter-edge'], '36px');
  });

  test('всё помещается — стрелок нет', () => {
    const {filter, nav} = fakeFilter({clientWidth: 400, scrollWidth: 300});
    load({document: fakeDocument()}).initTagFilter(filter);

    assert.equal(filter.hasClass('tag-filter--more-left'), false);
    assert.equal(filter.hasClass('tag-filter--more-right'), false);
  });

  test('лента без текущей кнопки в середине: открыты обе стрелки', () => {
    const {filter} = fakeFilter({scrollLeft: 400});
    load({document: fakeDocument()}).initTagFilter(filter);

    assert.equal(filter.hasClass('tag-filter--more-left'), true);
    assert.equal(filter.hasClass('tag-filter--more-right'), true);
  });

  test('текущая кнопка за краем — лента прокручена к ней', () => {
    const {filter, nav} = fakeFilter({current: [300, 380]});
    load({document: fakeDocument()}).initTagFilter(filter);

    assert.equal(nav.scrollLeft, 42);
  });

  test('текущая кнопка видна — лента не двигается', () => {
    const {filter, nav} = fakeFilter({current: [10, 60]});
    load({document: fakeDocument()}).initTagFilter(filter);

    assert.equal(nav.scrollLeft, 0);
  });

  test('стрелка листает на шаг', () => {
    const {filter, nav} = fakeFilter();
    load({document: fakeDocument()}).initTagFilter(filter);

    nextArrow(nav).dispatch('click');
    assert.equal(nav.scrolledBy.left, 302);
    assert.equal(nav.scrolledBy.behavior, 'smooth');

    prevArrow(nav).dispatch('click');
    assert.equal(nav.scrolledBy.left, -302);
  });

  test('при prefers-reduced-motion — без анимации', () => {
    const {filter, nav} = fakeFilter();
    load({window: fakeWindow({reduceMotion: true})}).initTagFilter(filter);

    nextArrow(nav).dispatch('click');
    assert.equal(nav.scrolledBy.behavior, 'auto');
  });

  test('докрутили до конца — правая стрелка закрывается', () => {
    const {filter, nav} = fakeFilter();
    load({document: fakeDocument()}).initTagFilter(filter);

    nav.scrollLeft = 825;
    nav.dispatch('scroll');

    assert.equal(filter.hasClass('tag-filter--more-right'), false);
    assert.equal(filter.hasClass('tag-filter--more-left'), true);
  });

  test('стрелка исчезла в фокусе — фокус уходит на другую стрелку', () => {
    const document = fakeDocument();
    const {filter, nav} = fakeFilter();
    load({document}).initTagFilter(filter);

    const next = nextArrow(nav);
    document.activeElement = next;
    nav.scrollLeft = 825;
    nav.dispatch('scroll');

    assert.equal(prevArrow(nav).focused, true);
  });

  test('без ResizeObserver следит за размером окна', () => {
    const window = fakeWindow({resizeObserver: false});
    const {filter, nav} = fakeFilter();
    load({window}).initTagFilter(filter);

    nav.scrollLeft = 825;
    window.listeners.resize.forEach((listener) => listener());

    assert.equal(filter.hasClass('tag-filter--more-right'), false);
  });
});

describe('скрипт и разметка', () => {
  const tag = fs.readFileSync(path.join(project, 'src/main/webapp/WEB-INF/tags/tag-filter.tag'), 'utf8');
  const scss = fs.readFileSync(path.join(project, 'src/main/webapp/sass/_tracker.scss'), 'utf8');
  const block = scss.slice(scss.indexOf('.tag-filter {'), scss.indexOf('.comments {'));

  test('блок фильтра и лента в tag-filter.tag — те, что ищет скрипт', () => {
    assert.ok(tag.includes('<nav class="tag-filter" '));
    assert.ok(tag.includes('<ul class="tag-filter__nav">'));
  });

  test('фильтр подключают список группы форума и ленты раздела, группы и форума', () => {
    for (const page of ['group-new.jsp', 'view-news.jsp']) {
      const jsp = fs.readFileSync(path.join(project, 'src/main/webapp/WEB-INF/jsp', page), 'utf8');
      assert.ok(jsp.includes('<lor:tag-filter tabs="${tagTabs}"/>'), page);
      assert.ok(jsp.includes('id="tagTabs"'), page);
    }
  });

  test('текущая кнопка отмечена aria-current, по ней скрипт её находит', () => {
    assert.ok(tag.includes('<c:if test="${tab.current}"> aria-current="page"</c:if>'));
  });

  test('пункты ленты — с классом, и общие отступы списка в #bd для них сброшены', () => {
    assert.ok(tag.includes('<li class="tag-filter__item">'));
    assert.match(block, /#bd \.tag-filter__item \{[^}]*margin: 0;[^}]*padding: 0;/s);
  });

  test('лента — контейнер прокрутки в одну строку без родной полосы прокрутки', () => {
    assert.match(block, /#bd \.tag-filter__nav \{[^}]*overflow-x: auto/s);
    assert.match(block, /#bd \.tag-filter__nav \{[^}]*scrollbar-width: none/s);
    assert.ok(!block.includes('flex-wrap: wrap'));
  });

  test('контейнер прокрутки оставляет место подсветке и контуру фокуса кнопки, не меняя размер ряда', () => {
    assert.match(block, /#bd \.tag-filter__nav \{[^}]*padding: 3px;[^}]*margin: -3px;/s);
  });

  test('блок запирает поля ленты внутри — иначе он выше кнопок и стрелки выходят за ряд', () => {
    assert.match(block, /\.tag-filter \{[^}]*display: flow-root;/s);
  });

  test('стрелки открываются модификаторами блока и прячутся по умолчанию', () => {
    assert.match(block, /#bd \.tag-filter \.tag-filter__arrow \{[^}]*display: none/s);
    assert.match(block, /#bd \.tag-filter--more-left \.tag-filter__arrow--prev,\n#bd \.tag-filter--more-right \.tag-filter__arrow--next \{\n  display: inline-flex;/s);
  });

  test('край под стрелкой берёт ширину из переменной, которую задаёт скрипт', () => {
    assert.ok(block.includes('var(--tag-filter-edge'));
    assert.ok(source.includes("'--tag-filter-edge'"));
  });
});
