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

// Удаление изображений в форме правки топика (add-form.js): свободные слоты загрузки при отметке
// и подтверждение отправки формы с отмеченными изображениями

'use strict';

const {describe, test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const addFormSource = fs.readFileSync(path.join(__dirname, '../../main/webapp/js/add-form.js'), 'utf8');

// Как и в markup-editor-loading.test.js, add-form.js выполняется в функции, которой window, $script и $
// переданы параметрами
function loadAddForm(window) {
  const load = new Function('window', '$script', '$',
      addFormSource + '\nreturn {freeImageSlots, imageSlotChange, confirmImageDeletion};');
  return load(window, {ready() {}}, () => {});
}

// Форма с чекбоксами «удалить»: total штук, из них отмечено checked
function fakeForm(total, checked) {
  const inputs = Array.from({length: total}, (_, i) => ({checked: i < checked}));
  return {
    querySelectorAll(selector) {
      assert.ok(selector.startsWith('input[name="deleteImages"]'), `неожидаемый селектор ${selector}`);
      return selector.endsWith(':checked') ? inputs.filter((input) => input.checked) : inputs;
    },
  };
}

// window, чьё подтверждение отвечает answer и запоминает вопросы
function fakeWindow(answer) {
  return {
    questions: [],
    confirm(question) {
      this.questions.push(question);
      return answer;
    },
  };
}

describe('свободные слоты загрузки формы правки', () => {
  const {freeImageSlots, imageSlotChange} = loadAddForm(fakeWindow(true));

  test('лимит минус загруженные превью и оставшиеся изображения', () => {
    assert.equal(freeImageSlots(4, 4, 0, 0), 0, 'все места заняты');
    assert.equal(freeImageSlots(4, 4, 2, 0), 2, 'два отметили — два места');
    assert.equal(freeImageSlots(4, 2, 0, 0), 2, 'у топика два изображения');
    assert.equal(freeImageSlots(4, 4, 2, 1), 1, 'два отметили, одно превью уже загружено');
    assert.equal(freeImageSlots(4, 1, 1, 0), 4, 'единственное отметили — свободен весь лимит');
  });

  test('не меньше нуля, даже когда превью загружено больше, чем освободилось', () => {
    assert.equal(freeImageSlots(4, 4, 0, 1), 0);
    assert.equal(freeImageSlots(4, 4, 0, 4), 0);
    assert.equal(freeImageSlots(0, 2, 1, 0), 0, 'загрузка изображений не разрешена');
  });

  test('изменение числа слотов: добавить или убрать разницу, на месте — ничего', () => {
    assert.deepEqual(imageSlotChange(3, 2), {add: 1, remove: 0});
    assert.deepEqual(imageSlotChange(2, 3), {add: 0, remove: 1});
    assert.deepEqual(imageSlotChange(2, 2), {add: 0, remove: 0});
  });
});

describe('подтверждение удаления изображений', () => {
  const submitButton = {name: ''};
  const previewButton = {name: 'preview'};

  test('нет отмеченных — форма отправляется без вопроса', () => {
    const window = fakeWindow(false);

    assert.equal(loadAddForm(window).confirmImageDeletion(fakeForm(3, 0), submitButton), true);
    assert.deepEqual(window.questions, []);
  });

  test('ничего не отмечено — то же самое без чекбоксов в форме', () => {
    const window = fakeWindow(false);

    assert.equal(loadAddForm(window).confirmImageDeletion(fakeForm(0, 0), null), true);
    assert.deepEqual(window.questions, []);
  });

  test('«Предпросмотр» ничего не удаляет и не спрашивает', () => {
    const window = fakeWindow(false);

    assert.equal(loadAddForm(window).confirmImageDeletion(fakeForm(3, 2), previewButton), true);
    assert.deepEqual(window.questions, []);
  });

  test('отправка с отмеченными спрашивает, сколько изображений будет удалено, и следует ответу', () => {
    for (const answer of [true, false]) {
      const window = fakeWindow(answer);

      assert.equal(loadAddForm(window).confirmImageDeletion(fakeForm(3, 2), submitButton), answer);
      assert.equal(window.questions.length, 1);
      assert.ok(window.questions[0].includes('(2)'), window.questions[0]);
    }
  });

  test('отправка без нажатой кнопки (Ctrl+Enter) — тоже спрашивает', () => {
    const window = fakeWindow(true);

    assert.equal(loadAddForm(window).confirmImageDeletion(fakeForm(3, 1), null), true);
    assert.equal(window.questions.length, 1);
  });
});

// Минимальный DOM для initImageDeletion: дерево с родителями и querySelector(All) по нужным функции селекторам.
// Атрибуты не моделируются: у скрытого input'а, которым и оперирует функция, свойство value нераздельно
// с атрибутом (режим default по стандарту HTML), поэтому предикат по свойству равносилен селектору [value=""]
// и для серверного value="", и для поставленного скриптом
function element(tag, props = {}) {
  return {
    tag, children: [], parentNode: null, listeners: {}, dataset: {},
    appendChild(child) { child.parentNode = this; this.children.push(child); return child; },
    remove() {
      if (this.parentNode) {
        this.parentNode.children = this.parentNode.children.filter((child) => child !== this);
        this.parentNode = null;
      }
    },
    closest(selector) {
      for (let node = this; node; node = node.parentNode) {
        if (node.tag === selector) return node;
      }
      return null;
    },
    addEventListener(type, listener) { (this.listeners[type] ??= []).push(listener); },
    dispatch(type) { (this.listeners[type] || []).forEach((listener) => listener({})); },
    querySelector(selector) { return queryAll(this, selector)[0] ?? null; },
    querySelectorAll(selector) { return queryAll(this, selector); },
    ...props,
  };
}

function descendants(node) {
  return node.children.flatMap((child) => [child, ...descendants(child)]);
}

const isInput = (node) => node.tag === 'input';
const isSlot = (node) => isInput(node) && node.name.startsWith('uploadedImages[');

// Селектор — предикат. Неизвестный селектор — ошибка теста: выборка в add-form.js расширилась
function predicate(selector) {
  const exactName = /^input\[name="([^"]+)"\]$/.exec(selector);
  if (exactName) {
    return (node) => isInput(node) && node.name === exactName[1];
  }

  const known = {
    'input[name="deleteImages"]': (node) => isInput(node) && node.name === 'deleteImages',
    'input[name="deleteImages"]:checked': (node) => isInput(node) && node.name === 'deleteImages' && node.checked,
    'input[name^="uploadedImages["]': isSlot,
    'input[name^="uploadedImages["]:not([value=""])': (node) => isSlot(node) && node.value !== '',
    'input[type="file"]': (node) => isInput(node) && node.type === 'file',
    '[data-image-limit]': (node) => node.dataset.imageLimit !== undefined,
  };

  assert.ok(known[selector], `нет предиката для селектора ${selector}`);
  return known[selector];
}

function queryAll(root, selector) {
  return descendants(root).filter(predicate(selector));
}

// Как markup-toolbar-observer.test.js, сверх того подменяет document, которым initImageDeletion создаёт слоты
function loadImageDeletion() {
  const load = new Function('window', '$script', '$', 'document',
      addFormSource + '\nreturn {initImageDeletion};');
  return load({}, {ready() {}}, () => {}, {createElement: element});
}

/* Форма edit.jsp: по ряду с чекбоксом на каждое сохранённое изображение и контейнер слотов. Слоты — имена
 * уже загруженных превью (uploaded, у них нет input'а файла), затем freeSlots свободных. */
function editForm({saved = 0, imageLimit = 4, uploaded = [], freeSlots = 1} = {}) {
  const form = element('form');

  const checkboxes = Array.from({length: saved}, () => {
    const checkbox = element('input', {name: 'deleteImages', type: 'checkbox', checked: false});
    form.appendChild(element('div')).appendChild(checkbox);
    return checkbox;
  });

  const box = element('div', {dataset: {imageLimit: String(imageLimit), accept: '.jpg,.png'}});
  form.appendChild(box);

  [...uploaded, ...Array(freeSlots).fill('')].forEach((name, index) => {
    box.appendChild(element('input', {type: 'hidden', name: `uploadedImages[${index}]`, value: name}));
    if (name === '') {
      box.appendChild(element('label')).appendChild(element('input', {type: 'file', name: `images[${index}]`}));
    }
  });

  return {form, box, checkboxes};
}

const fileInputs = (box) => queryAll(box, 'input[type="file"]').map((input) => input.name);
const slotInputs = (box) => queryAll(box, 'input[name^="uploadedImages["]').map((input) => [input.name, input.value]);

function mark(checkbox, checked) {
  checkbox.checked = checked;
  checkbox.dispatch('change');
}

describe('слоты загрузки формы правки при отметке изображений', () => {
  const {initImageDeletion} = loadImageDeletion();

  test('отметка добавляет слот загрузки, снятие отметки убирает его', () => {
    const {form, box, checkboxes} = editForm({saved: 3}); // лимит 4, три заняты — свободен images[0]
    initImageDeletion(form);

    assert.deepEqual(fileInputs(box), ['images[0]']);

    mark(checkboxes[0], true);
    assert.deepEqual(fileInputs(box), ['images[0]', 'images[1]']);
    assert.deepEqual(slotInputs(box), [['uploadedImages[0]', ''], ['uploadedImages[1]', '']]);

    const added = queryAll(box, 'input[name="images[1]"]')[0];
    assert.equal(added.accept, '.jpg,.png', 'accept нового слота — из data-accept контейнера');
    assert.equal(added.closest('label').textContent, 'Добавить изображение: ');

    mark(checkboxes[1], true);
    assert.deepEqual(fileInputs(box), ['images[0]', 'images[1]', 'images[2]']);

    mark(checkboxes[1], false);
    assert.deepEqual(fileInputs(box), ['images[0]', 'images[1]']);
    assert.deepEqual(slotInputs(box), [['uploadedImages[0]', ''], ['uploadedImages[1]', '']]);

    mark(checkboxes[0], false);
    assert.deepEqual(fileInputs(box), ['images[0]']);
    assert.deepEqual(slotInputs(box), [['uploadedImages[0]', '']]);
  });

  test('новый слот получает индекс после именованных, именованные не трогаются', () => {
    // превью загружено в слот 0, свободен слот 1; два сохранённых изображения при лимите 4
    const {form, box, checkboxes} = editForm({saved: 2, uploaded: ['preview-1.jpg']});
    initImageDeletion(form);

    mark(checkboxes[0], true);

    assert.deepEqual(slotInputs(box),
      [['uploadedImages[0]', 'preview-1.jpg'], ['uploadedImages[1]', ''], ['uploadedImages[2]', '']]);
    assert.deepEqual(fileInputs(box), ['images[1]', 'images[2]']);
  });

  test('полностью занятый лимит: отметка освобождает место даже без свободных слотов в форме', () => {
    const {form, box, checkboxes} = editForm({saved: 1, imageLimit: 1, freeSlots: 0});
    initImageDeletion(form);

    assert.deepEqual(fileInputs(box), []);

    mark(checkboxes[0], true);
    assert.deepEqual(fileInputs(box), ['images[0]']);
    assert.deepEqual(slotInputs(box), [['uploadedImages[0]', '']]);
  });

  test('без контейнера слотов (другие страницы с setupFormWithSpinner) ничего не делает', () => {
    assert.doesNotThrow(() => initImageDeletion(element('form')));
  });
});
