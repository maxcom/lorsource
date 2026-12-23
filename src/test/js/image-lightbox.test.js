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

// Просмотр изображений на весь экран (js/lor/image-lightbox.js): правила листания и закрытия, открытие по ссылке на
// оригинал и согласие скрипта с разметкой тегов и сборкой

'use strict';

const {describe, test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const project = path.join(__dirname, '../../..');
const lightboxSource = fs.readFileSync(path.join(project, 'src/main/webapp/js/lor/image-lightbox.js'), 'utf8');

// Как и в add-form.js, файл выполняется в функции, которой window, $script, $ и document переданы параметрами;
// у заглушки $(…).ready колбэк не вызывается — привязки делает init(), его вызывает тест
function loadLightbox(window, document) {
  return new Function('window', '$script', '$', 'document', lightboxSource + '\nreturn window.ImageLightbox;')(
    window, {ready() {}}, () => ({ready() {}}), document);
}

const read = (file) => fs.readFileSync(path.join(project, file), 'utf8');
const count = (text, part) => text.split(part).length - 1;

// Щелчок левой кнопкой без модификаторов в точке (100, 100)
function click(props = {}) {
  return {
    button: 0, detail: 1, clientX: 100, clientY: 100,
    ctrlKey: false, metaKey: false, shiftKey: false, altKey: false,
    prevented: false,
    preventDefault() {
      this.prevented = true;
    },
    ...props,
  };
}

function key(name, props = {}) {
  return {
    key: name, altKey: false, ctrlKey: false, metaKey: false, shiftKey: false,
    prevented: false,
    preventDefault() {
      this.prevented = true;
    },
    ...props,
  };
}

describe('листание с клавиатуры', () => {
  const {stepIndex} = loadLightbox({}, {});

  test('стрелки идут по кругу', () => {
    assert.equal(stepIndex('ArrowRight', 0, 3), 1);
    assert.equal(stepIndex('ArrowRight', 2, 3), 0, 'с последнего — на первый');
    assert.equal(stepIndex('ArrowLeft', 2, 3), 1);
    assert.equal(stepIndex('ArrowLeft', 0, 3), 2, 'с первого — на последний');
  });

  test('Home и End — к краям', () => {
    assert.equal(stepIndex('Home', 2, 3), 0);
    assert.equal(stepIndex('End', 0, 3), 2);
  });

  test('одна картинка: стрелки никуда не ведут', () => {
    assert.equal(stepIndex('ArrowLeft', 0, 1), 0);
    assert.equal(stepIndex('ArrowRight', 0, 1), 0);
  });

  test('не клавиша листания — тот же слайд', () => {
    for (const name of ['Enter', ' ', 'Escape', 'ArrowDown', 'PageDown']) {
      assert.equal(stepIndex(name, 1, 3), 1, name);
    }
  });
});

describe('каким щелчком окно закрывается', () => {
  const {clickCloses} = loadLightbox({}, {});

  // цель щелчка, у которой из селектора «a, button» или «img» есть только tag
  const target = (tag) => ({closest: (selector) => (selector.split(', ').includes(tag) ? {} : null)});
  const image = target('img');
  const button = target('button');
  const link = target('a');
  const field = target('div');

  test('телефон: тап в любом месте, кроме элемента управления', () => {
    assert.equal(clickCloses(image, true), true, 'тап по картинке закрывает');
    assert.equal(clickCloses(field, true), true, 'тап по полю закрывает');
    assert.equal(clickCloses(button, true), false, 'кнопка делает своё дело');
    assert.equal(clickCloses(link, true), false, 'ссылка на оригинал открывается');
  });

  test('мышь: только по тёмному полю мимо картинки', () => {
    assert.equal(clickCloses(image, false), false, 'по картинке не закрывает');
    assert.equal(clickCloses(field, false), true);
    assert.equal(clickCloses(button, false), false);
  });
});

describe('какой щелчок открывает окно', () => {
  const {plainClick} = loadLightbox({}, {});

  test('левая кнопка без модификаторов', () => {
    assert.equal(plainClick(click()), true);
  });

  test('средняя кнопка и модификаторы оставляют ссылке обычное действие — оригинал в новой вкладке', () => {
    for (const props of [{button: 1}, {ctrlKey: true}, {metaKey: true}, {shiftKey: true}, {altKey: true}]) {
      assert.equal(plainClick(click(props)), false, JSON.stringify(props));
    }
  });
});

// Минимальный DOM для окна: дерево элементов с родителями, слушателями и селекторами вида tag, .class, tag.class
function matches(node, selector) {
  const [tag, ...classes] = selector.split('.');
  const own = node.className.split(/\s+/);

  return (!tag || node.tag === tag) && classes.every((name) => own.includes(name));
}

const matchesAny = (node, selector) => selector.split(',').some((part) => matches(node, part.trim()));

function ancestors(node) {
  const chain = [];

  for (let item = node; item && item.tag; item = item.parentNode) {
    chain.push(item);
  }

  return chain;
}

function descendants(node) {
  return node.children.flatMap((child) => [child, ...descendants(child)]);
}

function element(tag, props = {}) {
  const node = {
    tag, className: '', attrs: {}, children: [], parentNode: null, listeners: {}, dataset: {}, style: {},
    textContent: '', href: '', open: false, focused: false, scrollLeft: 0, scrolledTo: null, clientWidth: 400,

    appendChild(child) {
      child.parentNode = this;
      this.children.push(child);
      return child;
    },
    replaceChildren(...children) {
      this.children.forEach((child) => {
        child.parentNode = null;
      });
      this.children = [];
      children.forEach((child) => this.appendChild(child));
    },
    setAttribute(name, value) {
      this.attrs[name] = value;
    },
    addEventListener(type, listener) {
      (this.listeners[type] ??= []).push(listener);
    },
    dispatch(type, event) {
      (this.listeners[type] || []).slice().forEach((listener) => listener(event));
    },
    closest(selector) {
      return ancestors(this).find((item) => matchesAny(item, selector)) ?? null;
    },
    querySelector(selector) {
      return descendants(this).find((item) => matchesAny(item, selector)) ?? null;
    },
    querySelectorAll(selector) {
      return descendants(this).filter((item) => matchesAny(item, selector));
    },
    focus() {
      this.focused = true;
    },
    showModal() {
      this.open = true;
    },
    close() {
      this.open = false;
      this.dispatch('close');
    },
    scrollTo(options) {
      this.scrolledTo = options;
      this.scrollLeft = options.left;
    },
    ...props,
  };

  node.append = (...children) => children.forEach((child) => node.appendChild(child));
  node.classList = {
    names: new Set(),
    add: (name) => node.classList.names.add(name),
    remove: (name) => node.classList.names.delete(name),
    contains: (name) => node.classList.names.has(name),
    toggle: (name, force) => (force ? node.classList.names.add(name) : node.classList.names.delete(name)),
  };

  return node;
}

// окно браузера: сенсорное ли устройство, история и swiffy-slider страницы
function fakeWindow(touch, withHistory) {
  const win = {
    matchMedia: () => ({matches: touch}),
    history: {
      states: [], backs: 0,
      pushState: withHistory
        ? function (state) {
            this.states.push(state);
          }
        : undefined, // старый браузер: возврат по истории есть, записи нет
      back() {
        this.backs++;
      },
    },
    slides: [],
    listeners: {},
    timers: [], // таймеры, поставленные скриптом: тест запускает их сам
    clearedTimers: [],
    setTimeout(callback) {
      this.timers.push(callback);
      return this.timers.length;
    },
    clearTimeout(id) {
      this.clearedTimers.push(id);
    },
    swiffyslider: {
      slideTo(slider, index) {
        win.slides.push([slider, index]);
      },
    },
    addEventListener(type, listener) {
      (win.listeners[type] ??= []).push(listener);
    },
    dispatch(type) {
      (win.listeners[type] || []).forEach((listener) => listener({}));
    },
  };

  return win;
}

function fakeDocument(withDialog) {
  const listeners = {};
  const document = {
    body: element('body'),
    documentElement: element('html'),
    createElement: (tag) => (tag === 'dialog' && !withDialog ? {} : element(tag)),
    addEventListener(type, listener) {
      (listeners[type] ??= []).push(listener);
    },
    dispatch(type, event) {
      (listeners[type] || []).slice().forEach((listener) => listener(event));
    },
  };

  document.body.parentNode = document;

  return document;
}

// событие доходит до слушателей на самом элементе, его предках и на document
function bubble(node, type, event) {
  event.target = node;

  for (let item = node; item; item = item.parentNode) {
    item.dispatch(type, event);
  }
}

// слайдер страницы с count картинками: ссылки на оригинал лежат в .slider-container внутри .swiffy-slider
function pageSlider(count) {
  const slider = element('div', {className: 'swiffy-slider'});
  const container = element('div', {className: 'slider-container'});
  const links = Array.from({length: count}, (_, i) => {
    const link = element('a', {
      className: 'image-full', href: `/images/${i + 1}/original.jpg`,
      dataset: {originalWidth: '1280', originalHeight: String(720 + i)},
    });

    link.appendChild(element('img', {
      src: `/images/${i + 1}/1000px.jpg`,
      srcset: `/images/${i + 1}/500px.jpg 500w, /images/${i + 1}/1000px.jpg 1000w`,
      alt: `картинка ${i + 1}`,
    }));

    return link;
  });

  container.append(...links);
  slider.appendChild(container);

  return {slider, links};
}

function loadPage({touch = false, withHistory = true, withDialog = true, images = 3} = {}) {
  const win = fakeWindow(touch, withHistory);
  const document = fakeDocument(withDialog);
  const {slider, links} = pageSlider(images);

  loadLightbox(win, document).init();
  document.body.appendChild(slider);

  // щелчок по картинке слайдера номер number: событие всплывает до слушателя на document
  const clickImage = (number, event = click()) => {
    bubble(links[number - 1].querySelector('img'), 'click', event);
    return event;
  };

  return {win, document, slider, links, clickImage};
}

const dialogOf = (document) => document.body.querySelector('dialog');

function partsOf(dialog) {
  return {
    track: dialog.querySelector('.lightbox-track'),
    counter: dialog.querySelector('.lightbox-counter'),
    original: dialog.querySelector('.lightbox-original'),
    close: dialog.querySelector('.lightbox-close'),
    next: dialog.querySelector('.lightbox-next'),
    dots: dialog.querySelector('.lightbox-dots').children,
  };
}

// тап или щелчок внутри окна: перед щелчком браузер присылает pointerdown в той же точке
function clickInside(dialog, node, event = click()) {
  dialog.dispatch('pointerdown', {clientX: event.clientX, clientY: event.clientY});
  bubble(node, 'click', event);
}

describe('открытие', () => {
  test('щелчок по картинке слайдера открывает окно на ней — со всеми картинками слайдера', () => {
    const {win, document, clickImage} = loadPage();
    const event = clickImage(2);

    assert.equal(event.prevented, true, 'на оригинал не переходим');
    assert.deepEqual(win.history.states, [{lightbox: true}], 'у окна своя запись в истории: её уходит кнопка «Назад»');

    const dialog = dialogOf(document);
    const parts = partsOf(dialog);

    assert.equal(dialog.open, true);
    assert.ok(document.documentElement.classList.contains('lightbox-open'), 'страница за окном не прокручивается');
    assert.equal(parts.track.scrollLeft, 400, 'ряд прокручен ко второму слайду');
    assert.deepEqual(
      parts.track.children.map((slide) => slide.querySelector('img').src),
      ['/images/1/1000px.jpg', '/images/2/1000px.jpg', '/images/3/1000px.jpg']);

    const image = parts.track.children[1].querySelector('img');

    assert.equal(image.srcset, '/images/2/500px.jpg 500w, /images/2/1000px.jpg 1000w');
    assert.equal(image.sizes, '100vw', 'картинка рассчитана на окно, а не на колонку темы');
    assert.equal(image.alt, 'картинка 2');
    assert.deepEqual([image.style.maxWidth, image.style.maxHeight], ['min(100%, 1280px)', 'min(100%, 721px)'],
      'не больше оригинала в пикселях: иначе маленький растягивается на всё окно');
  });

  test('панель показывает текущую картинку: счётчик, ссылка на оригинал в новой вкладке, точки', () => {
    const {document, clickImage} = loadPage();

    clickImage(2);

    const dialog = dialogOf(document);
    const parts = partsOf(dialog);

    assert.equal(parts.counter.textContent, '2 / 3');
    assert.equal(parts.original.href, '/images/2/original.jpg');
    assert.equal(parts.original.target, '_blank');
    assert.equal(parts.original.rel, 'noopener');
    assert.deepEqual(
      parts.dots.map((dot) => [dot.attrs['aria-label'], dot.attrs['aria-current']]),
      [['Изображение 1', 'false'], ['Изображение 2', 'true'], ['Изображение 3', 'false']]);
    assert.equal(dialog.classList.contains('lightbox-single'), false);
  });

  test('текущий слайд и его соседи загружаются сразу, дальние — когда подъедут', () => {
    const {document, clickImage} = loadPage({images: 4});

    clickImage(1);

    assert.deepEqual(
      partsOf(dialogOf(document)).track.children.map((slide) => slide.querySelector('img').loading),
      ['eager', 'eager', 'lazy', 'lazy']);
  });

  test('одиночная картинка: окно из одного слайда без счётчика и точек', () => {
    const win = fakeWindow(false, true);
    const document = fakeDocument(true);
    const link = pageSlider(1).links[0];

    loadLightbox(win, document).init();
    document.body.appendChild(link);
    bubble(link.querySelector('img'), 'click', click());

    const dialog = dialogOf(document);

    assert.equal(dialog.classList.contains('lightbox-single'), true);
    assert.equal(partsOf(dialog).track.children.length, 1);
    assert.equal(partsOf(dialog).counter.textContent, '1 / 1');
    assert.equal(partsOf(dialog).track.scrollLeft, 0);
  });

  test('средняя кнопка и модификаторы: ссылка ведёт на оригинал, как без скрипта', () => {
    const {win, document, clickImage} = loadPage();
    const event = clickImage(2, click({ctrlKey: true}));

    assert.equal(event.prevented, false);
    assert.equal(dialogOf(document), null, 'окно даже не создано');
    assert.deepEqual(win.history.states, []);
  });

  test('без <dialog>.showModal ссылки остаются ссылками на оригинал', () => {
    const {clickImage} = loadPage({withDialog: false});

    assert.equal(clickImage(2).prevented, false);
  });

  test('пока окно открыто, второй щелчок по ссылке ничего не делает: одна запись в истории, один ряд слайдов', () => {
    const {win, document, clickImage} = loadPage();

    clickImage(2);
    clickImage(1);

    assert.deepEqual(win.history.states, [{lightbox: true}]);
    assert.equal(partsOf(dialogOf(document)).track.children.length, 3);
  });
});

describe('листание в окне', () => {
  test('стрелка вправо прокручивает ряд к соседнему слайду, панель следует за прокруткой', () => {
    const {document, clickImage} = loadPage();

    clickImage(2);

    const dialog = dialogOf(document);
    const parts = partsOf(dialog);
    const event = key('ArrowRight');

    dialog.dispatch('keydown', event);
    assert.equal(event.prevented, true, 'стрелка не достаётся прокрутке ряда');
    assert.deepEqual(parts.track.scrolledTo, {left: 800, behavior: 'smooth'});
    assert.equal(parts.counter.textContent, '2 / 3', 'пока ряд едет, показан прежний слайд');

    parts.track.dispatch('scroll');
    assert.equal(parts.counter.textContent, '3 / 3');
    assert.equal(parts.original.href, '/images/3/original.jpg');
    assert.deepEqual(parts.dots.map((dot) => dot.attrs['aria-current']), ['false', 'false', 'true']);
  });

  test('через край — скачком: с последнего на первый и с первого на последний', () => {
    const {document, clickImage} = loadPage();

    clickImage(3);

    const dialog = dialogOf(document);
    const parts = partsOf(dialog);

    dialog.dispatch('keydown', key('ArrowRight'));
    assert.equal(parts.track.scrollLeft, 0, 'прокручивать все слайды подряд незачем');
    assert.equal(parts.track.scrolledTo, null, 'без плавной прокрутки');
    parts.track.dispatch('scroll');
    assert.equal(parts.counter.textContent, '1 / 3');

    dialog.dispatch('keydown', key('ArrowLeft'));
    assert.equal(parts.track.scrollLeft, 800);
    parts.track.dispatch('scroll');
    assert.equal(parts.counter.textContent, '3 / 3');
  });

  test('кнопки-стрелки и точки листают тот же ряд и окно не закрывают', () => {
    const {document, clickImage} = loadPage();

    clickImage(2);

    const dialog = dialogOf(document);
    const parts = partsOf(dialog);

    clickInside(dialog, parts.next);
    assert.deepEqual(parts.track.scrolledTo, {left: 800, behavior: 'smooth'});
    assert.equal(dialog.open, true, 'щелчок по кнопке');
    parts.track.dispatch('scroll');

    clickInside(dialog, parts.dots[0]);
    assert.equal(parts.track.scrollLeft, 0);
    assert.equal(dialog.open, true, 'щелчок по точке');
  });

  test('Home и End — к краям; прочие клавиши и стрелка с модификатором ряд не трогают', () => {
    const {document, clickImage} = loadPage();

    clickImage(2);

    const dialog = dialogOf(document);
    const parts = partsOf(dialog);

    dialog.dispatch('keydown', key('End'));
    assert.equal(parts.track.scrollLeft, 800);
    parts.track.dispatch('scroll');

    for (const event of [key('Enter'), key('ArrowRight', {shiftKey: true})]) {
      dialog.dispatch('keydown', event);
      assert.equal(event.prevented, false, event.key);
      assert.equal(parts.track.scrollLeft, 800, event.key);
    }

    dialog.dispatch('keydown', key('Home'));
    assert.equal(parts.track.scrollLeft, 0);
  });

  test('когда меняется ширина окна, ряд остаётся на том же слайде', () => {
    const {win, document, clickImage} = loadPage();

    clickImage(3);

    const parts = partsOf(dialogOf(document));

    parts.track.clientWidth = 300;
    win.dispatch('resize');
    assert.equal(parts.track.scrollLeft, 600);
  });
});

describe('закрытие', () => {
  test('кнопка закрытия и Esc уводят историю назад: окно закрывается, когда запись окна ушла', () => {
    const {win, document, clickImage} = loadPage();

    clickImage(2);

    const dialog = dialogOf(document);
    const esc = {prevented: false, preventDefault() {
      this.prevented = true;
    }};

    clickInside(dialog, partsOf(dialog).close);
    assert.equal(win.history.backs, 1);
    assert.equal(dialog.open, true, 'окно ждёт возврата по истории');

    dialog.dispatch('cancel', esc);
    assert.equal(esc.prevented, true, 'иначе браузер закроет окно, а запись в истории останется');
    assert.equal(win.history.backs, 1, 'пока окно не закрылось, назад уходим один раз');

    win.dispatch('popstate');
    assert.equal(dialog.open, false);
    assert.ok(!document.documentElement.classList.contains('lightbox-open'), 'страница снова прокручивается');
    assert.deepEqual(win.clearedTimers, [1], 'страховочный таймер снят');
  });

  test('возврат по истории не пришёл — через секунду окно закрывается само', () => {
    const {win, document, clickImage} = loadPage();

    clickImage(2);

    const dialog = dialogOf(document);

    clickInside(dialog, partsOf(dialog).close);
    assert.equal(dialog.open, true, 'сначала ждёт возврата по истории');

    win.timers[0]();
    assert.equal(dialog.open, false, 'модальное окно не должно оставаться неубираемым');
    assert.ok(!document.documentElement.classList.contains('lightbox-open'));
  });

  test('кнопка «Назад» закрывает окно; страница показывает то, на чём закончили, фокус возвращается к ссылке', () => {
    const {win, document, slider, links, clickImage} = loadPage();

    clickImage(2);

    const dialog = dialogOf(document);

    dialog.dispatch('keydown', key('ArrowRight'));
    partsOf(dialog).track.dispatch('scroll');

    win.dispatch('popstate');

    assert.equal(dialog.open, false);
    assert.deepEqual(win.slides, [[slider, 2]], 'слайдер страницы перелистан на третью картинку');
    assert.equal(links[1].focused, true);
  });

  test('на телефоне фокус при открытии — на самом окне: кнопке закрытия Safari нарисовал бы рамку', () => {
    const {document, clickImage} = loadPage({touch: true});

    clickImage(2);

    const dialog = dialogOf(document);

    assert.equal(dialog.focused, true);
    assert.equal(dialog.tabIndex, -1);
    assert.equal(partsOf(dialog).close.focused, false);
  });

  for (const [what, part] of [['картинке', (parts) => parts.track.children[1].querySelector('img')], ['полю', (parts) => parts.track]]) {
    test(`на телефоне тап по ${what} закрывает`, () => {
      const {win, document, clickImage} = loadPage({touch: true});

      clickImage(2);

      clickInside(dialogOf(document), part(partsOf(dialogOf(document))));
      assert.equal(win.history.backs, 1);
    });
  }

  test('мышью закрывает щелчок по полю, а по картинке — нет', () => {
    const {win, document, clickImage} = loadPage();

    clickImage(2);

    const dialog = dialogOf(document);
    const parts = partsOf(dialog);

    clickInside(dialog, parts.track.children[1].querySelector('img'));
    assert.equal(win.history.backs, 0);

    clickInside(dialog, parts.track.children[1]);
    assert.equal(win.history.backs, 1);
  });

  test('щелчок, далеко ушедший от нажатия, — жест, а не тап', () => {
    const {win, document, clickImage} = loadPage({touch: true});

    clickImage(2);

    const dialog = dialogOf(document);
    const image = partsOf(dialog).track.querySelector('img');

    dialog.dispatch('pointerdown', {clientX: 100, clientY: 100});
    bubble(image, 'click', click({clientX: 160}));
    assert.equal(win.history.backs, 0);

    bubble(image, 'click', click());
    assert.equal(win.history.backs, 1, 'тап на месте закрывает');
  });

  test('без history в браузере окно закрывается само', () => {
    const {win, document, slider, clickImage} = loadPage({withHistory: false});

    clickImage(1);

    const dialog = dialogOf(document);

    assert.deepEqual(win.history.states, [], 'записи в истории нет');

    clickInside(dialog, partsOf(dialog).close);

    assert.equal(dialog.open, false);
    assert.ok(!document.documentElement.classList.contains('lightbox-open'));
    assert.deepEqual(win.slides, [[slider, 0]]);
  });
});

describe('согласие с разметкой и сборкой', () => {
  test('ссылки на оригинал в тегах картинок открывают окно: класс a.image-full', () => {
    const image = read('src/main/webapp/WEB-INF/tags/image.tag');
    const slider = read('src/main/webapp/WEB-INF/tags/imageslider.tag');

    assert.equal(count(image, 'class="image-full"'), 1, 'image.tag');
    assert.equal(count(slider, 'class="image-full"'), 1, 'imageslider.tag: только ссылка вокруг картинки, не точки');
    for (const source of [image, slider]) {
      assert.match(source, /<a href="\$\{image\.fullName\}" class="image-full" data-original-width="\$\{image\.fullInfo\.width\}"\s+data-original-height="\$\{image\.fullInfo\.height\}"/);
    }
  });

  test('файл попадает в lor.js, только пока перечислен в includes сборки', () => {
    assert.match(read('pom.xml'), /<include>image-lightbox\.js<\/include>/);
  });
});
