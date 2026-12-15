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

const UNSAVED_WARNING = "Вы что-то напечатали в форме. Все введенные данные будут потеряны при закрытии страницы.";
const SWITCH_REPLY_WARNING = "Вы уже вводите комментарий. При ответе на другое сообщение набранный текст будет потерян. Переключиться?";
const PREVIEW_REQUEST_ERROR = "Не удалось выполнить запрос, попробуйте повторить еще раз.";

function getCsrf() {
  const cookies = Object.fromEntries(
    document.cookie.split('; ').map(c => {
      const [key, ...val] = c.split('=');
      return [key, val.join('=')];
    })
  );
  return (cookies["CSRF_TOKEN"] || '').replace(/(^")|("$)/g, "");
}

window.setupFormWithSpinner = function(options) {
  const startSpinner = ($form) => {
    const spinner = $("<i class='icon-spin spinner' style='margin-left: 0.5em'>");
    $form.find(".form-actions .btn").last().after(spinner);
  };

  $script.ready("plugins", function() {
    $(function() {
      const $form = $(options.formSelector);
      const $textarea = $(options.textareaSelector);
      let submitted = false;

      initPreviewTabs($form[0]);
      initImageDeletion($form[0]);

      const warnOnUnload = (e) => {
        if ($textarea.val() !== $textarea[0].defaultValue && !submitted) {
          e.preventDefault();
          e.returnValue = UNSAVED_WARNING;
          return e.returnValue;
        }
      };

      window.addEventListener('beforeunload', warnOnUnload);

      let clickedButton = null;
      $form.find(".form-actions button[type=submit]").on('click', function() {
        clickedButton = this;
      });

      const validateOpts = {
        ...options.validateOptions,
        submitHandler: (form) => {
          if (submitted) { return; }
          if (!confirmImageDeletion(form, clickedButton)) { return; }
          submitted = true;
          window.removeEventListener('beforeunload', warnOnUnload);

          if (clickedButton && clickedButton.name) {
            $(form).append($('<input>').attr({
              type: 'hidden', name: clickedButton.name, value: $(clickedButton).val() || clickedButton.name
            }));
          }

          startSpinner($form);
          $form.find(".form-actions button").prop("disabled", true);
          form.submit();
        }
      };

      $form.validate(validateOpts);
    });
  });
};

/*
 * Удаление изображений в форме правки топика (edit.jsp). Без JavaScript чекбоксы «удалить» уходят с формой
 * как есть, а слоты загрузки под освободившиеся места появляются только после серверного предпросмотра.
 * С JavaScript слот появляется сразу при отметке (initImageDeletion), а отправка формы с отмеченными
 * изображениями спрашивает подтверждение (confirmImageDeletion).
 */

function freeImageSlots(imageLimit, savedImages, checkedImages, uploadedImages) {
  return Math.max(0, imageLimit - uploadedImages - (savedImages - checkedImages));
}

function imageSlotChange(wanted, current) {
  return wanted > current ? {add: wanted - current, remove: 0} : {add: 0, remove: current - wanted};
}

/* Возвращает true, когда форму можно отправлять: отмеченных изображений нет, нажат «Предпросмотр» (он ничего
 * не удаляет) или пользователь согласился на удаление.
 */
function confirmImageDeletion(form, clickedButton) {
  const marked = form.querySelectorAll('input[name="deleteImages"]:checked').length;

  if (marked === 0 || (clickedButton && clickedButton.name === 'preview')) {
    return true;
  }

  return window.confirm(`Отмеченные изображения (${marked}) будут удалены вместе с сохранением правки. Продолжить?`);
}

/* Следит за чекбоксами «удалить» и приводит число свободных слотов к freeImageSlots: добавляет в конец
 * контейнера слот с теми же именами, uploadedImages[k] + images[k] (см. ImageTopicRequest), или убирает
 * последние свободные слоты вместе с выбранным в них файлом — место снова занято, и это видно сразу.
 * Контейнер слотов есть только в edit.jsp; на остальных страницах с setupFormWithSpinner ничего не делает.
 */
function initImageDeletion(form) {
  const box = form.querySelector('[data-image-limit]');
  if (!box) return;

  // атрибут value здесь равносилен свойству: у hidden-поля, в отличие от текстового, они нераздельны
  // (режим default по стандарту HTML), поэтому селектор видит и поставленный скриптом hidden.value,
  // и серверное value=""
  const uploaded = () => box.querySelectorAll('input[name^="uploadedImages["]:not([value=""])').length;
  const free = () => box.querySelectorAll('input[type="file"]').length;
  const checkboxes = () => form.querySelectorAll('input[name="deleteImages"]');
  const checked = () => form.querySelectorAll('input[name="deleteImages"]:checked').length;

  const addSlot = () => {
    const index = box.querySelectorAll('input[name^="uploadedImages["]').length;

    const hidden = document.createElement('input');
    hidden.type = 'hidden';
    hidden.name = `uploadedImages[${index}]`;
    hidden.value = '';

    const file = document.createElement('input');
    file.type = 'file';
    file.name = `images[${index}]`;
    file.accept = box.dataset.accept;

    const label = document.createElement('label');
    label.textContent = 'Добавить изображение: ';
    label.appendChild(file);

    box.appendChild(hidden);
    box.appendChild(label);
  };

  // свободные слоты всегда идут после именованных, а добавленные скриптом — последними: убирать можно с конца
  const removeLastSlot = () => {
    const files = box.querySelectorAll('input[type="file"]');
    const file = files[files.length - 1];
    const index = file.name.slice('images['.length, -1);

    box.querySelector(`input[name="uploadedImages[${index}]"]`)?.remove();
    (file.closest('label') || file).remove();
  };

  const sync = () => {
    const wanted = freeImageSlots(Number(box.dataset.imageLimit), checkboxes().length, checked(), uploaded());
    const change = imageSlotChange(wanted, free());

    for (let i = 0; i < change.add; i++) {
      addSlot();
    }
    for (let i = 0; i < change.remove; i++) {
      removeLastSlot();
    }
  };

  checkboxes().forEach((input) => input.addEventListener('change', sync));
}

/*
 * Иконки тулбара — Primer Octicons 19.42.0 (MIT License, Copyright (c) GitHub Inc.)
 */
const TOOLBAR_ICONS = {
  bold: '<path d="M4 2h4.5a3.501 3.501 0 0 1 2.852 5.53A3.499 3.499 0 0 1 9.5 14H4a1 1 0 0 1-1-1V3a1 1 0 0 1 1-1Zm1 7v3h4.5a1.5 1.5 0 0 0 0-3Zm3.5-2a1.5 1.5 0 0 0 0-3H5v3Z"/>',
  italic: '<path d="M6 2.75A.75.75 0 0 1 6.75 2h6.5a.75.75 0 0 1 0 1.5h-2.505l-3.858 9H9.25a.75.75 0 0 1 0 1.5h-6.5a.75.75 0 0 1 0-1.5h2.505l3.858-9H6.75A.75.75 0 0 1 6 2.75Z"/>',
  strike: '<path d="M11.055 8.5c.524.536.815 1.257.811 2.007a3.133 3.133 0 0 1-1.12 2.408C9.948 13.597 8.748 14 7.096 14c-1.706 0-3.104-.607-3.902-1.377a.751.751 0 0 1 1.042-1.079c.48.463 1.487.956 2.86.956 1.422 0 2.232-.346 2.676-.726.435-.372.594-.839.594-1.267 0-.472-.208-.857-.647-1.197-.448-.346-1.116-.623-1.951-.81H1.75a.75.75 0 0 1 0-1.5h12.5a.75.75 0 0 1 0 1.5ZM7.581 3.25c-2.036 0-2.778 1.082-2.778 1.786 0 .055.002.107.006.157a.75.75 0 0 1-1.496.114 3.506 3.506 0 0 1-.01-.271c0-1.832 1.75-3.286 4.278-3.286 1.418 0 2.721.58 3.514 1.093a.75.75 0 1 1-.814 1.26c-.64-.414-1.662-.853-2.7-.853Z"/>',
  code: '<path d="m11.28 3.22 4.25 4.25a.75.75 0 0 1 0 1.06l-4.25 4.25a.749.749 0 0 1-1.275-.326.749.749 0 0 1 .215-.734L13.94 8l-3.72-3.72a.749.749 0 0 1 .326-1.275.749.749 0 0 1 .734.215Zm-6.56 0a.751.751 0 0 1 1.042.018.751.751 0 0 1 .018 1.042L2.06 8l3.72 3.72a.749.749 0 0 1-.326 1.275.749.749 0 0 1-.734-.215L.47 8.53a.75.75 0 0 1 0-1.06Z"/>',
  codeBlock: '<path d="M5.97 5.72a.75.75 0 1 1 1.06 1.06L5.81 8l1.22 1.22a.75.75 0 1 1-1.06 1.06L4.22 8.53a.75.75 0 0 1 0-1.06zm3 0a.75.75 0 0 1 1.06 0l1.75 1.75a.75.75 0 0 1 0 1.06l-1.75 1.75a.75.75 0 1 1-1.06-1.06L10.19 8 8.97 6.78a.75.75 0 0 1 0-1.06"/><path fill-rule="evenodd" d="M13.25 1c.966 0 1.75.784 1.75 1.75v10.5A1.75 1.75 0 0 1 13.25 15H2.75A1.75 1.75 0 0 1 1 13.25V2.75C1 1.784 1.784 1 2.75 1zM2.75 2.5a.25.25 0 0 0-.25.25v10.5c0 .138.112.25.25.25h10.5a.25.25 0 0 0 .25-.25V2.75a.25.25 0 0 0-.25-.25z"/>',
  link: '<path d="m7.775 3.275 1.25-1.25a3.5 3.5 0 1 1 4.95 4.95l-2.5 2.5a3.5 3.5 0 0 1-4.95 0 .751.751 0 0 1 .018-1.042.751.751 0 0 1 1.042-.018 1.998 1.998 0 0 0 2.83 0l2.5-2.5a2.002 2.002 0 0 0-2.83-2.83l-1.25 1.25a.751.751 0 0 1-1.042-.018.751.751 0 0 1-.018-1.042Zm-4.69 9.64a1.998 1.998 0 0 0 2.83 0l1.25-1.25a.751.751 0 0 1 1.042.018.751.751 0 0 1 .018 1.042l-1.25 1.25a3.5 3.5 0 1 1-4.95-4.95l2.5-2.5a3.5 3.5 0 0 1 4.95 0 .751.751 0 0 1 .018 1.042.751.751 0 0 1-1.042.018 1.998 1.998 0 0 0-2.83 0l-2.5 2.5a1.998 1.998 0 0 0 0 2.83Z"/>',
  quote: '<path d="M1.75 2.5h10.5a.75.75 0 0 1 0 1.5H1.75a.75.75 0 0 1 0-1.5Zm4 5h8.5a.75.75 0 0 1 0 1.5h-8.5a.75.75 0 0 1 0-1.5Zm0 5h8.5a.75.75 0 0 1 0 1.5h-8.5a.75.75 0 0 1 0-1.5ZM2.5 7.75v6a.75.75 0 0 1-1.5 0v-6a.75.75 0 0 1 1.5 0Z"/>',
  user: '<path d="M8 .5a7.499 7.499 0 0 1 7.499 7.462l.002.038v1.164a2.612 2.612 0 0 1-4.783 1.454A3.763 3.763 0 0 1 8 11.776 3.776 3.776 0 1 1 11.776 8v1.164a1.112 1.112 0 0 0 2.225 0L14 8a6 6 0 1 0-3.311 5.365.75.75 0 0 1 .673 1.341A7.5 7.5 0 1 1 8 .5Zm0 5.225a2.275 2.275 0 1 0 0 4.552 2.275 2.275 0 0 0 0-4.552Z"/>',
  list: '<path d="M5.75 2.5h8.5a.75.75 0 0 1 0 1.5h-8.5a.75.75 0 0 1 0-1.5Zm0 5h8.5a.75.75 0 0 1 0 1.5h-8.5a.75.75 0 0 1 0-1.5Zm0 5h8.5a.75.75 0 0 1 0 1.5h-8.5a.75.75 0 0 1 0-1.5ZM2 14a1 1 0 1 1 0-2 1 1 0 0 1 0 2Zm1-6a1 1 0 1 1-2 0 1 1 0 0 1 2 0ZM2 4a1 1 0 1 1 0-2 1 1 0 0 1 0 2Z"/>',
  orderedList: '<path d="M5 3.25a.75.75 0 0 1 .75-.75h8.5a.75.75 0 0 1 0 1.5h-8.5A.75.75 0 0 1 5 3.25Zm0 5a.75.75 0 0 1 .75-.75h8.5a.75.75 0 0 1 0 1.5h-8.5A.75.75 0 0 1 5 8.25Zm0 5a.75.75 0 0 1 .75-.75h8.5a.75.75 0 0 1 0 1.5h-8.5a.75.75 0 0 1-.75-.75ZM.924 10.32a.5.5 0 0 1-.851-.525l.001-.001.001-.002.002-.004.007-.011c.097-.144.215-.273.348-.384.228-.19.588-.392 1.068-.392.468 0 .858.181 1.126.484.259.294.377.673.377 1.038 0 .987-.686 1.495-1.156 1.845l-.047.035c-.303.225-.522.4-.654.597h1.357a.5.5 0 0 1 0 1H.5a.5.5 0 0 1-.5-.5c0-1.005.692-1.52 1.167-1.875l.035-.025c.531-.396.8-.625.8-1.078a.57.57 0 0 0-.128-.376C1.806 10.068 1.695 10 1.5 10a.658.658 0 0 0-.429.163.835.835 0 0 0-.144.153ZM2.003 2.5V6h.503a.5.5 0 0 1 0 1H.5a.5.5 0 0 1 0-1h.503V3.308l-.28.14a.5.5 0 0 1-.446-.895l1.003-.5a.5.5 0 0 1 .723.447Z"/>'
};

const TOOLBAR_BUTTONS = [
  {command: 'bold', label: 'Жирный', hotkey: 'Ctrl+B'},
  {command: 'italic', label: 'Курсив', hotkey: 'Ctrl+I'},
  {command: 'strike', label: 'Зачёркнутый'},
  {command: 'code', label: 'Код'},
  {command: 'codeBlock', label: 'Блок кода'},
  {command: 'link', label: 'Ссылка'},
  {command: 'quote', label: 'Цитата'},
  {command: 'user', label: 'Упоминание пользователя'},
  {command: 'list', label: 'Список'},
  {command: 'orderedList', label: 'Нумерованный список'}
];

/* физический код клавиши: работает независимо от раскладки */
const TOOLBAR_HOTKEYS = {
  KeyB: 'bold',
  KeyI: 'italic'
};


/*
 * Тулбар кнопок разметки. Создаётся только скриптом и вставляется сразу после вкладок:
 * без JavaScript кнопок нет в DOM.
 *
 * MarkupEditor лежит в markup-editor.js и к этому моменту загружен: эту функцию вызывает только
 * initPreviewTabs, который ждёт его загрузки. Если тот всё же не загрузился (сетевая ошибка),
 * тулбара не будет, а вкладки предпросмотра останутся рабочими.
 */
function initMarkupToolbar(nav, textarea, formatMode) {
  if (typeof MarkupEditor === 'undefined') return null;

  const dialect = MarkupEditor.dialect(formatMode);
  if (!dialect) return null;

  const editor = MarkupEditor.createEditor(textarea, dialect);

  const toolbar = document.createElement('div');
  toolbar.className = 'markup-toolbar';
  toolbar.setAttribute('role', 'toolbar');
  toolbar.setAttribute('aria-label', 'Разметка');

  TOOLBAR_BUTTONS.forEach(({command, label, hotkey}, index) => {
    const button = document.createElement('button');
    button.type = 'button';
    button.className = 'markup-toolbar__btn';
    button.dataset.command = command;
    button.title = hotkey ? `${label} (${hotkey})` : label;
    button.setAttribute('aria-label', button.title);
    button.tabIndex = index === 0 ? 0 : -1;
    button.innerHTML = '<svg xmlns="http://www.w3.org/2000/svg" width="16" height="16" viewBox="0 0 16 16"'
      + ' aria-hidden="true">' + TOOLBAR_ICONS[command] + '</svg>';
    toolbar.appendChild(button);
  });

  // клик по кнопке не должен уводить фокус из textarea: иначе выделение потеряется
  toolbar.addEventListener('mousedown', (e) => e.preventDefault());

  toolbar.addEventListener('click', (e) => {
    const button = e.target.closest('.markup-toolbar__btn');
    if (button) {
      editor.run(button.dataset.command);
    }
  });

  // перемещение между кнопками стрелками (role="toolbar"); стрелки с модификаторами не трогаем —
  // Ctrl+стрелки на сайте заняты навигацией по страницам
  toolbar.addEventListener('keydown', (e) => {
    if (e.ctrlKey || e.metaKey || e.altKey || e.shiftKey) return;

    const buttons = Array.from(toolbar.children);
    const current = buttons.indexOf(document.activeElement);
    if (current === -1) return;

    let next = null;
    if (e.key === 'ArrowRight') {
      next = (current + 1) % buttons.length;
    } else if (e.key === 'ArrowLeft') {
      next = (current - 1 + buttons.length) % buttons.length;
    } else if (e.key === 'Home') {
      next = 0;
    } else if (e.key === 'End') {
      next = buttons.length - 1;
    }

    if (next !== null) {
      e.preventDefault();
      buttons[current].tabIndex = -1;
      buttons[next].tabIndex = 0;
      buttons[next].focus();
    }
  });

  textarea.addEventListener('keydown', (e) => {
    if (!(e.ctrlKey || e.metaKey) || e.altKey || e.shiftKey) return;

    const command = TOOLBAR_HOTKEYS[e.code];
    if (command) {
      e.preventDefault();
      editor.run(command);
    }
  });

  /*
   * Enter в элементе списка продолжает список, на пустом элементе завершает его (editor.newline).
   * Перевод строки с модификаторами остаётся браузеру: Shift+Enter набирает элемент из нескольких строк,
   * Ctrl/Cmd+Enter отправляет форму (lor/forms.js). Флаг нужен обработчику beforeinput ниже: иначе
   * Shift+Enter с настольной клавиатуры обработается там второй раз.
   */
  let plainBreak = false;
  let editing = false;

  // правка текста сама вызывает события ввода (Safari рассылает их и на execCommand): во вложенных список
  // не продолжаем — иначе он сразу же и завершится на только что вставленном пустом элементе
  const continueList = () => {
    if (editing) return false;

    editing = true;
    try {
      return editor.newline();
    } finally {
      editing = false;
    }
  };

  textarea.addEventListener('keydown', (e) => {
    // Safari не выставляет isComposing у Enter, подтверждающего набранное в методе ввода (IME): такой Enter
    // распознаётся только по keyCode 229 и список не продолжает
    if (e.key !== 'Enter' || e.isComposing || e.keyCode === 229) return;

    plainBreak = e.shiftKey || e.ctrlKey || e.metaKey || e.altKey;
    if (!plainBreak && continueList()) {
      e.preventDefault();
    }
  });

  /*
   * Мобильные клавиатуры могут не сообщать об Enter в keydown (приходит keyCode 229) — для них тот же вызов
   * по событию ввода. Сюда доходит и перевод строки, который keydown пропустил: на обычной строке newline()
   * снова вернёт false, и браузер вставит его сам.
   */
  textarea.addEventListener('beforeinput', (e) => {
    if (e.inputType !== 'insertLineBreak' || e.isComposing) return;

    if (plainBreak) {
      plainBreak = false;
      return;
    }
    if (continueList()) {
      e.preventDefault();
    }
  });

  nav.after(toolbar);

  /*
   * «Отдельный ряд под вкладками» определяем по фактической раскладке, а не по ширине окна:
   * узкая форма ответа переносит тулбар и на широком экране. Перед замером модификатор снимаем —
   * он сам растягивает ряд на всю ширину, иначе обратного перехода в ряд вкладок не будет.
   */
  const syncLayout = () => {
    toolbar.classList.remove('markup-toolbar--stacked');

    const navRect = nav.getBoundingClientRect();
    const toolbarRect = toolbar.getBoundingClientRect();
    const stacked = (toolbarRect.top + toolbarRect.bottom) / 2 > navRect.bottom;

    toolbar.classList.toggle('markup-toolbar--stacked', stacked);
  };

  syncLayout();

  if (typeof ResizeObserver !== 'undefined') {
    /*
     * Наблюдаем за textarea: её ширина — это доступная ширина формы, а syncLayout её размер не меняет.
     * За nav и тулбаром наблюдать нельзя — их размеры меняет сам колбэк, и на каждом переключении
     * тулбара браузер отправляет на window ошибку «ResizeObserver loop completed with undelivered
     * notifications».
     */
    const layoutObserver = new ResizeObserver(syncLayout);
    layoutObserver.observe(textarea);
  } else {
    window.addEventListener('resize', syncLayout);
  }

  return toolbar;
}

/*
 * Вкладки предпросмотра и тулбар разметки.
 *
 * Тулбару нужен MarkupEditor из markup-editor.js, а страница грузит оба файла параллельно, и каким
 * из них выполниться раньше, не определено. Дождаться второго файла через колбэк DOM-ready нельзя:
 * тот срабатывает через пару таймеров после add-form.js (а если страница ещё разбирается — в момент
 * готовности страницы) и не ждёт остальных скриптов. Поэтому страницы регистрируют оба файла в $script
 * под именем 'markup-editor' (оно отмечается готовым, когда загрузились оба), и инициализация ждёт
 * этой готовности. Вызывающий код после вызова сразу помечает форму инициализированной: повторный
 * запуск до выполнения отложенной инициализации не нужен.
 */
function initPreviewTabs(formElement) {
  $script.ready('markup-editor', function () {
    setupPreviewTabs(formElement);
  });
}

function setupPreviewTabs(formElement) {
  const formatGroup = formElement.querySelector('[data-format-mode]');
  if (!formatGroup) return;

  const formatMode = formatGroup.dataset.formatMode;
  const textarea = formatGroup.querySelector('textarea');
  if (!textarea) return;
  if (textarea.readOnly) return;

  const nav = formatGroup.querySelector('.markup-tabs__nav');
  if (!nav) return;

  const panelsContainer = formatGroup.querySelector('.markup-tabs__content');
  if (!panelsContainer) return;

  const editorTab = nav.querySelector('[data-tab="editor"]');
  if (!editorTab) return;

  const editorPanel = panelsContainer.querySelector('[data-panel="editor"]');
  if (!editorPanel) return;

  const previewTab = document.createElement('li');
  previewTab.className = 'markup-tabs__tab';
  previewTab.dataset.tab = 'preview';
  previewTab.textContent = 'Предпросмотр';
  nav.appendChild(previewTab);

  const previewPanel = document.createElement('div');
  previewPanel.className = 'markup-tabs__panel';
  previewPanel.dataset.panel = 'preview';
  const previewContent = document.createElement('div');
  previewContent.className = 'markup-preview';
  previewPanel.appendChild(previewContent);
  panelsContainer.appendChild(previewPanel);

  const uid = 'mt-' + (window.crypto?.randomUUID?.() ?? Math.random().toString(36).slice(2));
  editorTab.id = editorTab.id || (uid + '-editor-tab');
  editorPanel.id = editorPanel.id || (uid + '-editor-panel');
  previewTab.id = uid + '-preview-tab';
  previewPanel.id = uid + '-preview-panel';

  nav.setAttribute('role', 'tablist');

  editorTab.setAttribute('role', 'tab');
  editorTab.setAttribute('aria-controls', editorPanel.id);
  editorPanel.setAttribute('role', 'tabpanel');
  editorPanel.setAttribute('aria-labelledby', editorTab.id);

  previewTab.setAttribute('role', 'tab');
  previewTab.setAttribute('aria-controls', previewPanel.id);
  previewPanel.setAttribute('role', 'tabpanel');
  previewPanel.setAttribute('aria-labelledby', previewTab.id);

  const previewButton = formElement.querySelector('button[name=preview]');
  if (previewButton) {
    previewButton.classList.add('preview-button-js-hidden');
  }

  const toolbar = initMarkupToolbar(nav, textarea, formatMode);

  let textareaHeight = 0;

  const tabs = () => Array.from(nav.querySelectorAll('.markup-tabs__tab'));

  const syncAria = (activeTab) => {
    tabs().forEach(t => {
      const isActive = t === activeTab;
      t.setAttribute('aria-selected', isActive ? 'true' : 'false');
      t.setAttribute('tabindex', isActive ? '0' : '-1');
    });
  };

  syncAria(editorTab);

  const switchTab = (tabName, options = {}) => {
    textareaHeight = textarea.offsetHeight;

    nav.querySelectorAll('.markup-tabs__tab').forEach(t => t.classList.remove('active'));
    panelsContainer.querySelectorAll('.markup-tabs__panel').forEach(p => p.classList.remove('active'));
    if (toolbar) {
      toolbar.hidden = tabName !== 'editor';
    }

    if (tabName === 'editor') {
      editorTab.classList.add('active');
      editorPanel.classList.add('active');
      previewContent.style.minHeight = '';
      syncAria(editorTab);
      if (options.focus !== false) {
        textarea.focus();
      }
    } else if (tabName === 'preview') {
      previewTab.classList.add('active');
      previewPanel.classList.add('active');
      previewContent.style.minHeight = Math.max(textareaHeight, 50) + 'px';
      syncAria(previewTab);
      loadPreview();
      if (options.focusTab) {
        previewTab.focus();
      }
    }
  };

  const resetPreviewContent = () => {
    previewContent.classList.remove('markup-preview--error');
    previewContent.textContent = '';
  };

  const showPreviewError = (message, retryable) => {
    resetPreviewContent();
    previewContent.classList.add('markup-preview--error');

    const errorText = document.createElement('div');
    errorText.className = 'markup-preview__error-text';
    errorText.setAttribute('role', 'alert');
    errorText.textContent = message;
    previewContent.appendChild(errorText);

    if (retryable) {
      const refreshButton = document.createElement('button');
      refreshButton.type = 'button';
      refreshButton.className = 'btn btn-default';
      refreshButton.textContent = 'Обновить';
      refreshButton.addEventListener('click', () => loadPreview());
      previewContent.appendChild(refreshButton);
      refreshButton.focus();
    }
  };

  const loadPreview = () => {
    const text = textarea.value;
    if (!text.trim()) {
      resetPreviewContent();
      return;
    }

    resetPreviewContent();
    previewContent.textContent = 'Загрузка...';

    const formData = new URLSearchParams();
    formData.append('text', text);
    formData.append('markup', formatMode);
    const csrf = getCsrf();
    if (csrf) {
      formData.append('csrf', csrf);
    }

    fetch('/markup/preview', {
      method: 'POST',
      headers: {'Content-Type': 'application/x-www-form-urlencoded'},
      body: formData.toString()
    })
    .then(response => {
      if (!response.ok) {
        showPreviewError(PREVIEW_REQUEST_ERROR, true);
        return;
      }
      return response.json();
    })
    .then(data => {
      if (!data) {
        return;
      }
      if (data.error) {
        showPreviewError(data.error, false);
      } else {
        resetPreviewContent();
        previewContent.innerHTML = data.html;
        previewContent.querySelectorAll('a').forEach(a => a.setAttribute('target', '_blank'));
        $script.ready('hljs', function() {
          previewContent.querySelectorAll('pre code').forEach(block => {
            hljs.highlightBlock(block);
          });
        });
      }
    })
    .catch((_error) => {
      showPreviewError(PREVIEW_REQUEST_ERROR, true);
    });
  };

  nav.addEventListener('click', (e) => {
    const tab = e.target.closest('.markup-tabs__tab');
    if (!tab || tab.classList.contains('active')) return;
    e.preventDefault();
    switchTab(tab.dataset.tab);
  });

  nav.addEventListener('keydown', (e) => {
    const list = tabs();
    if (!list.length) return;
    const cur = list.findIndex(t => t === document.activeElement);
    if (cur === -1) return;

    if (e.key === 'ArrowRight' || e.key === 'ArrowLeft') {
      e.preventDefault();
      const delta = e.key === 'ArrowRight' ? 1 : -1;
      const next = list[(cur + delta + list.length) % list.length];
      switchTab(next.dataset.tab, {focusTab: next === previewTab});
    } else if (e.key === 'Enter' || e.key === ' ') {
      e.preventDefault();
      const tab = e.target.closest('.markup-tabs__tab');
      if (tab && !tab.classList.contains('active')) {
        switchTab(tab.dataset.tab, {focusTab: tab === previewTab});
      }
    }
  });

  formElement._switchTab = switchTab;
}

/*
 * Прокрутка к inline-форме ответа (revealInlineForm ниже).
 *
 * Видимая часть окна — то, что не закрыто панелями браузера и экранной клавиатурой. innerHeight для неё
 * непригоден: клавиатура на планшете в горизонтальной ориентации занимает почти половину окна, а
 * iOS Safari и Android Chrome (со 108) при её открытии innerHeight не меняют — сжимается только
 * visualViewport. Возвращается в координатах документа; visualViewport учитывает и сдвиг видимой части
 * вниз относительно прокрутки (offsetTop).
 */
function visibleViewportRect(win) {
  const viewport = win.visualViewport;
  if (viewport) {
    return {top: viewport.pageTop, bottom: viewport.pageTop + viewport.height};
  }

  const top = win.pageYOffset;
  return {top, bottom: top + win.innerHeight};
}

// отступы от краёв видимой части окна: под формой, когда она видна целиком, и до формы и поля ответа
const INLINE_FORM_BOTTOM_GAP = 32;
const INLINE_FORM_FIELD_GAP = 16;

/*
 * Куда прокрутить страницу, чтобы открытая форма ответа оказалась в видимой части окна visible,
 * оставив под ней отступ gap. Обе заданы в координатах документа: окно — верхом и низом, форма — верхом
 * top, высотой height и границами поля ответа msgTop..msgBottom.
 *
 * Форма помещается целиком — прижимаем её низ к видимому низу, оставив под ней отступ: видны и капча,
 * и кнопки. Если места с отступом не хватает, отступ уступает — форма видна целиком, но уже без него.
 * Не помещается — уступает верх формы: если полю с подсказками, капчей и кнопками места хватает, они
 * видны целиком над тем же отступом, а вкладки с тулбаром срезаются. Не помещается и это
 * (поле разрослось из-за цитаты) — важнее курсор: поле ответа должно быть видно целиком, а если и оно
 * не влезает — его верх ставится к видимому верху. Верх формы при этом остаётся в кадре, насколько это
 * возможно.
 *
 * С открытой экранной клавиатурой отступ не нужен (gap 0, см. revealInlineForm): на iOS верх видимой части —
 * тогда верх экрана под статус-баром, и погоня за отступом заталкивает туда форму, которая и так видна
 * целиком.
 *
 * Возвращает верх видимой части после прокрутки либо null, если прокручивать не нужно.
 */
function inlineFormScrollTarget(form, visible, gap = INLINE_FORM_BOTTOM_GAP) {
  const visibleHeight = visible.bottom - visible.top;
  const formBottom = form.top + form.height;

  if (form.height <= visibleHeight) {
    if (form.top >= visible.top && formBottom + gap <= visible.bottom) {
      return null;
    }
    return Math.min(formBottom + gap - visibleHeight, form.top);
  }

  const fieldAndRest = formBottom - form.msgTop;
  if (fieldAndRest + gap <= visibleHeight) {
    if (form.msgTop >= visible.top && formBottom + gap <= visible.bottom) {
      return null;
    }
    return formBottom + gap - visibleHeight;
  }

  if (form.msgTop >= visible.top && form.msgBottom + INLINE_FORM_FIELD_GAP <= visible.bottom) {
    return null;
  }

  const formTop = form.top - INLINE_FORM_FIELD_GAP;
  return Math.min(Math.max(form.msgBottom + INLINE_FORM_FIELD_GAP - visibleHeight, formTop), form.msgTop);
}

/*
 * Переводит верх видимой части после прокрутки (то, что вернула inlineFormScrollTarget) в scrollTop.
 * Это не одно и то же: видимая часть может быть сдвинута вниз по отношению к прокрутке
 * (visualViewport.offsetTop), и после прокрутки сдвиг остаётся. Выше начала страницы не прокручивает.
 */
function inlineFormScrollTop(visibleTop, visible, scrollTop) {
  return Math.max(0, visibleTop - (visible.top - scrollTop));
}

/*
 * Куда прокрутить страницу до того, как поле ответа получит фокус, — на устройстве с экранной клавиатурой.
 * Браузер сам прокручивает страницу к получившему фокус полю, когда открывается клавиатура, и делает это
 * одновременно с нашей прокруткой: чья окажется последней, зависит от того, где была форма. Поле, которое
 * и так видно над клавиатурой, он не трогает. Клавиатура займёт keyboardShare окна (knownKeyboardShare);
 * если поле окажется под ней, до focus() форма ставится верхом к видимому верху — поле попадает в верхнюю
 * часть окна. Иначе форму не трогаем: пересчёт по ходу открытия клавиатуры (inlineFormScrollTarget) сдвинет
 * её, только если понадобится.
 *
 * Исключение — когда над клавиатурой помещается вся форма: её место известно заранее, вплотную над
 * клавиатурой (правило то же, что и после её открытия), и форма сразу ставится туда — после открытия
 * клавиатуры она уже не двигается.
 *
 * Возвращает верх видимой части после прокрутки либо null, если прокручивать не нужно.
 */
function inlineFormBeforeKeyboardTarget(form, visible, keyboardShare) {
  const keyboardTop = expectedKeyboardTop(visible, keyboardShare);

  if (form.height + INLINE_FORM_BOTTOM_GAP <= keyboardTop - visible.top) {
    return inlineFormScrollTarget(form, {top: visible.top, bottom: keyboardTop});
  }

  if (form.msgBottom + INLINE_FORM_FIELD_GAP <= keyboardTop) {
    return null;
  }

  return form.top === visible.top ? null : form.top;
}

// где окажется верх экранной клавиатуры (в координатах документа), если она займёт keyboardShare окна
function expectedKeyboardTop(visible, keyboardShare) {
  return visible.top + (visible.bottom - visible.top) * (1 - keyboardShare);
}

/*
 * Сколько длится прокрутка, выводящая поле ответа из-под будущей клавиатуры (easeOutCubic). Из всего пути
 * distance поле уходит из-под неё за escape px, и это должно случиться за KEYBOARD_ESCAPE_TIME: дальше
 * клавиатура открывается, и браузер может прокрутить страницу сам. При easeOutCubic долю пути p проходят
 * за долю времени 1 − ∛(1 − p); если поле успевает и при более медленной прокрутке, она растягивается —
 * на 60 Гц быстрая выглядит прыжком. Границы: короче PRE_KEYBOARD_SCROLL_DURATION — прыжок, длиннее
 * MAX_PRE_KEYBOARD_SCROLL_DURATION — поле уходит слишком поздно.
 */
function preKeyboardScrollDuration(distance, escape) {
  const part = Math.min(Math.max(escape / distance, 0), 1);
  const timeToEscape = part === 0 ? 0 : 1 - Math.cbrt(1 - part);
  const duration = timeToEscape === 0 ? Infinity : KEYBOARD_ESCAPE_TIME / timeToEscape;

  return Math.min(Math.max(duration, PRE_KEYBOARD_SCROLL_DURATION), MAX_PRE_KEYBOARD_SCROLL_DURATION);
}

// доля окна, которую займёт экранная клавиатура, пока она не открывалась ни разу в этой вкладке:
// с запасом для телефона и планшета в горизонтальной ориентации
const DEFAULT_KEYBOARD_SHARE = 0.5;
// долю меньше этой сжимают не клавиатура, а панели браузера: запоминать её как клавиатурную нельзя
const MIN_KEYBOARD_SHARE = 0.15;
const KEYBOARD_SHARE_STORAGE_KEY = 'lor.keyboardShare';

/*
 * Доля окна, занятая открывшейся клавиатурой, — по тому, насколько видимой части окна (visibleHeight)
 * стало меньше, чем было до её открытия (visibleHeightAtOpen). Пока окно не сжалось, измерять нечего — null.
 */
function keyboardShareOf(visibleHeightAtOpen, visibleHeight) {
  const share = 1 - visibleHeight / visibleHeightAtOpen;
  return share > 0 ? share : null;
}

// sessionStorage либо null, если он недоступен (частный режим, запрет на хранение)
function keyboardShareStorage(win) {
  try {
    return win.sessionStorage ?? null;
  } catch (_error) {
    return null;
  }
}

function knownKeyboardShare(storage) {
  const stored = Number(storage?.getItem(KEYBOARD_SHARE_STORAGE_KEY));
  return stored > 0 && stored < 1 ? stored : DEFAULT_KEYBOARD_SHARE;
}

function rememberKeyboardShare(storage, share) {
  try {
    storage?.setItem(KEYBOARD_SHARE_STORAGE_KEY, String(Math.round(share * 1000) / 1000));
  } catch (_error) {
    // хранить негде: до перезагрузки страницы обойдёмся прежней оценкой
  }
}

// сколько ждать экранную клавиатуру после focus (она открывается не сразу, при холодном старте — секунды)
// и паузу после последнего изменения окна, чтобы считать её открывшейся до конца (мс)
const KEYBOARD_OPEN_TIMEOUT = 3000;
const KEYBOARD_SETTLE_TIMEOUT = 250;
// паузу после последнего события прокрутки, чтобы считать прокрутку законченной (мс)
const KEYBOARD_SCROLL_SETTLE_TIMEOUT = 100;
// сколько длится прокрутка к форме (мс)
const FORM_SCROLL_DURATION = 300;
// границы для preKeyboardScrollDuration (мс)
const PRE_KEYBOARD_SCROLL_DURATION = 250;
const MAX_PRE_KEYBOARD_SCROLL_DURATION = 350;
// за какое время после начала прокрутки до клавиатуры поле ответа должно уйти из-под неё (мс)
const KEYBOARD_ESCAPE_TIME = 80;
// насколько прокрутка может отличаться от рассчитанной, чтобы считать форму стоящей на месте (px):
// браузер округляет дробную позицию
const SCROLL_TOLERANCE = 1;

/*
 * Чужая ли это запись в прокрутку. Пока наша анимация идёт, в окне должно быть то, что она только что
 * записала (written); иначе страницу прокручивает кто-то ещё — браузер подгоняет её к полю с фокусом.
 */
function isForeignScroll(animating, written, scrollTop) {
  return animating && Math.abs(scrollTop - written) > SCROLL_TOLERANCE;
}

/*
 * Вызывает onChange при каждом изменении видимой части окна, пока она меняется: экранная клавиатура
 * открывается с анимацией, и событий приходит несколько. Если окно не изменилось за KEYBOARD_OPEN_TIMEOUT
 * (настольный браузер, внешняя клавиатура) или изменения прекратились, наблюдение само прекращается.
 * Возвращает функцию, которой его можно прекратить раньше — например, при закрытии формы.
 *
 * visualViewport.resize приходит там, где клавиатура сжимает только видимую часть окна (iOS Safari,
 * Android Chrome со 108), window.resize — где она сжимает само окно (Android Chrome до 108).
 */
function watchViewportResize(win, onChange) {
  let settleTimer = null;
  let stopTimer = null;

  const stop = () => {
    clearTimeout(settleTimer);
    clearTimeout(stopTimer);
    win.visualViewport?.removeEventListener('resize', onResize);
    win.removeEventListener('resize', onResize);
  };

  const onResize = () => {
    onChange();
    clearTimeout(settleTimer);
    settleTimer = setTimeout(stop, KEYBOARD_SETTLE_TIMEOUT);
  };

  win.visualViewport?.addEventListener('resize', onResize);
  win.addEventListener('resize', onResize);
  stopTimer = setTimeout(stop, KEYBOARD_OPEN_TIMEOUT);

  return stop;
}

/*
 * Вызывает onScroll при каждом событии прокрутки, а onChange — когда прокрутка закончилась, через
 * KEYBOARD_SCROLL_SETTLE_TIMEOUT после последнего события. Нужно на устройстве с экранной клавиатурой:
 * браузер подгоняет страницу к полю, когда клавиатура открывается, в том числе уже после того, как окно
 * перестало меняться, — без пересчёта его прокрутка остаётся последней, и форма уходит вверх за пределы
 * видимой части. Прокручивает страницу и наша собственная анимация: после неё onChange вызывается так же,
 * и вызывающий код не должен ничего двигать, если форма уже на месте.
 *
 * Прокрутка пользователем — пальцем или колесом — наблюдение прекращает: её нельзя перебивать. Само оно
 * прекращается вместе с ожиданием клавиатуры (KEYBOARD_OPEN_TIMEOUT).
 */
function watchPageScroll(win, onChange, onScroll) {
  let scrollTimer = null;
  let stopTimer = null;

  const stop = () => {
    clearTimeout(scrollTimer);
    clearTimeout(stopTimer);
    win.visualViewport?.removeEventListener('scroll', handleScroll);
    win.removeEventListener('scroll', handleScroll);
    win.removeEventListener('touchmove', stop);
    win.removeEventListener('wheel', stop);
  };

  const handleScroll = () => {
    onScroll?.();
    clearTimeout(scrollTimer);
    scrollTimer = setTimeout(onChange, KEYBOARD_SCROLL_SETTLE_TIMEOUT);
  };

  win.visualViewport?.addEventListener('scroll', handleScroll);
  win.addEventListener('scroll', handleScroll);
  win.addEventListener('touchmove', stop, {passive: true});
  win.addEventListener('wheel', stop, {passive: true});
  stopTimer = setTimeout(stop, KEYBOARD_OPEN_TIMEOUT);

  return stop;
}

$script.ready('jquery', function() {
  'use strict';

  if (window._formWithSpinnerActive) {
    return;
  }

  $(function() {
    const commentForm = $("#commentForm");
    if (!commentForm.length) {
      return;
    }

    const startSpinner = ($form) => {
      const spinner = $("<i class='icon-spin spinner' style='margin-left: 0.5em'>");
      $form.find(".form-actions .btn").last().after(spinner);
    };

    const stopSpinner = ($form) => {
      $form.find(".spinner").remove();
    };

    const clearErrors = ($form) => {
      $form.find("div[error]").remove();
    };

    const commentFormContainer = commentForm.parent();
    const isInline = commentFormContainer.is(':hidden');
    const INLINE_FORM_CLASS = 'comment-form-inline';
    const INLINE_FORM_VISIBLE_CLASS = 'comment-form-inline-visible';

    const csrf = getCsrf();

    let captchaLoaded = false;
    let captchaRendered = false;

    const showCaptchaLoading = (lazyCaptcha) => {
      lazyCaptcha.classList.add('captcha-state');
      lazyCaptcha.innerHTML = '<div class="captcha-loading"><i class="icon-spin spinner"></i>Капча загружается…</div>';
    };

    const showCaptchaError = (lazyCaptcha) => {
      lazyCaptcha.classList.remove('captcha-state');
      lazyCaptcha.innerHTML = '<div class="captcha-error">Не удалось загрузить капчу (сетевая ошибка). <a href="#">Повторить</a></div>';
      $('a', lazyCaptcha).on('click', (e) => {
        e.preventDefault();
        loadCaptcha();
      });
    };

    const loadCaptcha = () => {
      const lazyCaptcha = commentFormContainer.find('[data-lazy-captcha]')[0];
      if (!lazyCaptcha || captchaLoaded) {
        return;
      }

      captchaLoaded = true;
      const sitekey = lazyCaptcha.getAttribute('data-sitekey');
      showCaptchaLoading(lazyCaptcha);

      const renderCaptcha = () => {
        if (!captchaRendered) {
          captchaRendered = true;
          let timer = null;
          let done = false;
          const hideLoading = () => {
            if (done) {
              return;
            }
            done = true;
            clearTimeout(timer);
            window.removeEventListener('message', onCaptchaMessage);
            $('.captcha-loading', lazyCaptcha).remove();
            lazyCaptcha.classList.remove('captcha-state');
          };
          // hCaptcha сообщает о готовности чекбокса через postMessage (label: checkbox-loaded);
          // событие load у iframe стреляет заметно раньше реальной отрисовки
          const onCaptchaMessage = (e) => {
            if (typeof e.data !== 'string') {
              return;
            }
            try {
              const msg = JSON.parse(e.data);
              if (msg && msg.source === 'hcaptcha' && msg.label === 'checkbox-loaded') {
                hideLoading();
              }
            } catch (_err) {
              // сообщение не от hCaptcha
            }
          };
          window.addEventListener('message', onCaptchaMessage);
          // страховка: если событие готовности так и не придёт
          timer = setTimeout(hideLoading, 20000);
          try {
            hcaptcha.render(lazyCaptcha, {sitekey: sitekey});
          } catch (_err) {
            hideLoading(); // hCaptcha покажет собственный блок ошибки
          }
          lazyCaptcha.removeAttribute('data-lazy-captcha');
        }
      };

      if (typeof hcaptcha !== 'undefined') {
        renderCaptcha();
        return;
      }

      const callbackName = 'onCaptchaLoaded';
      window[callbackName] = () => {
        renderCaptcha();
        delete window[callbackName];
      };
      const script = document.createElement('script');
      script.src = 'https://js.hcaptcha.com/1/api.js?render=explicit&onload=' + callbackName;
      script.async = true;
      script.onerror = () => {
        delete window[callbackName];
        captchaLoaded = false;
        showCaptchaError(lazyCaptcha);
      };
      document.head.appendChild(script);
    };

    const resetCaptcha = () => {
      if (captchaRendered && typeof hcaptcha !== 'undefined') {
        hcaptcha.reset?.();
      }
    };

    const updateCsrf = () => {
      if (csrf) {
        $("input[name='csrf']", commentForm).val(csrf);
      }
    };

    let closeInlineForm = () => {};

    if (isInline) {
      let inlineFormTransitionListener = null;
      let inlineFormAnimationFrame = null;
      // прекращает пересчёт прокрутки при открытии экранной клавиатуры (см. revealInlineForm)
      let stopRevealing = () => {};

      const prepareInlineFormContainer = () => {
        const container = commentFormContainer[0];
        if (!container) {
          return;
        }

        commentFormContainer.addClass(INLINE_FORM_CLASS);
        container.hidden = true;
        container.style.removeProperty('display');
        container.style.maxHeight = '0px';
      };

      const removeInlineTransitionListener = () => {
        const container = commentFormContainer[0];
        if (!container || !inlineFormTransitionListener) {
          return;
        }

        container.removeEventListener('transitionend', inlineFormTransitionListener);
        inlineFormTransitionListener = null;
      };

      const cancelInlineAnimationFrame = () => {
        if (inlineFormAnimationFrame === null) {
          return;
        }

        cancelAnimationFrame(inlineFormAnimationFrame);
        inlineFormAnimationFrame = null;
      };

      const isInlineFormVisible = () => commentFormContainer.hasClass(INLINE_FORM_VISIBLE_CLASS);

      const openInlineForm = () => {
        const container = commentFormContainer[0];
        if (!container) {
          return;
        }

        removeInlineTransitionListener();
        cancelInlineAnimationFrame();
        container.hidden = false;
        const targetHeight = container.scrollHeight;
        commentFormContainer.addClass(INLINE_FORM_VISIBLE_CLASS);

        inlineFormTransitionListener = (event) => {
          if (event.target !== container || event.propertyName !== 'max-height' || !isInlineFormVisible()) {
            return;
          }

          container.style.maxHeight = 'none';
          removeInlineTransitionListener();
        };

        container.addEventListener('transitionend', inlineFormTransitionListener);
        inlineFormAnimationFrame = requestAnimationFrame(() => {
          inlineFormAnimationFrame = null;
          container.style.maxHeight = targetHeight + 'px';
        });
      };

      closeInlineForm = ({immediate = false} = {}) => {
        const container = commentFormContainer[0];
        if (!container) {
          return;
        }

        stopRevealing();
        removeInlineTransitionListener();
        cancelInlineAnimationFrame();

        if (immediate) {
          commentFormContainer.removeClass(INLINE_FORM_VISIBLE_CLASS);
          container.hidden = true;
          container.style.maxHeight = '0px';
          return;
        }

        inlineFormTransitionListener = (event) => {
          if (event.target !== container || event.propertyName !== 'max-height' || isInlineFormVisible()) {
            return;
          }

          container.hidden = true;
          container.style.maxHeight = '0px';
          removeInlineTransitionListener();
        };

        container.addEventListener('transitionend', inlineFormTransitionListener);
        container.style.maxHeight = container.scrollHeight + 'px';
        inlineFormAnimationFrame = requestAnimationFrame(() => {
          inlineFormAnimationFrame = null;
          commentFormContainer.removeClass(INLINE_FORM_VISIBLE_CLASS);
          container.style.maxHeight = '0px';
        });
      };

      prepareInlineFormContainer();

      const updateAuthorReadonlyNote = (authorReadonly) => {
        $('#author-readonly-note').text(
          authorReadonly
            ? "Внимание! Вы отвечаете на комментарий, автора которого не может создавать новые комментарии в этом топике."
            : ""
        );
      };

      const REPLY_TYPE = 1;
      const TOPIC_TYPE = 0;

      const extractQuoteFromRange = (range, bodyEl) => {
        if (!range.intersectsNode(bodyEl)) return null;

        const bodyRange = document.createRange();
        bodyRange.selectNodeContents(bodyEl);

        const clippedRange = range.cloneRange();
        if (clippedRange.compareBoundaryPoints(Range.START_TO_START, bodyRange) < 0) {
          clippedRange.setStart(bodyRange.startContainer, bodyRange.startOffset);
        }
        if (clippedRange.compareBoundaryPoints(Range.END_TO_END, bodyRange) > 0) {
          clippedRange.setEnd(bodyRange.endContainer, bodyRange.endOffset);
        }

        const text = clippedRange.toString().replace(/\r\n?/g, '\n').replace(/\n+/g, '\n\n').trim();
        if (!text) return null;
        return text.split('\n').map(line => '> ' + line).join('\n');
      };

      const getQuoteText = (element) => {
        if (!element) return null;
        const bodyEl = element.querySelector('.msg-text') || element;
        const selection = window.getSelection();
        if (!selection || !selection.rangeCount) return null;
        const quote = extractQuoteFromRange(selection.getRangeAt(0), bodyEl);
        return quote;
      };

      const bindReplyLink = (link, getElement, onClick) => {
        let pendingQuoteText = null;

        link.on('pointerdown', () => {
          pendingQuoteText = getQuoteText(getElement());
        });

        link.on('click', (e) => {
          e.preventDefault();
          const element = getElement();
          const quoteText = getQuoteText(element) || (e.originalEvent?.detail ? pendingQuoteText : null);
          pendingQuoteText = null;
          onClick(quoteText);
        });
      };

      // быстрый разгон, медленный конец: за первые 100 мс проходится большая часть пути (см. revealInlineForm).
      // p — доля времени; распространённая форма (x, t, b, c, d) опирается на недокументированные аргументы
      $.easing.easeOutCubic = (p) => 1 - (1 - p) ** 3;

      /*
       * Прокручивает страницу к только что открытой форме и пересчитывает прокрутку, когда открывается
       * экранная клавиатура: она появляется уже после focus, и первый расчёт видит окно без неё. Без
       * пересчёта на планшете в горизонтальной ориентации форма, поставленная к низу окна по innerHeight,
       * оказывается целиком под клавиатурой.
       *
       * При каждом пересчёте размеры формы измеряются заново: она растёт и после открытия — встаёт тулбар,
       * загружается капча, растёт поле ответа. Заодно запоминается, какую долю окна заняла клавиатура.
       *
       * На устройстве с экранной клавиатурой (основное управление — касание) поле ответа должно уйти
       * из-под будущей клавиатуры до focus(): иначе страницу к нему прокручивает браузер. Нужная для этого
       * прокрутка (inlineFormBeforeKeyboardTarget) начинается до focus() и идёт с разгоном в начале
       * (easeOutCubic), чтобы к открытию клавиатуры поле уже было видно; её длительность подбирает
       * preKeyboardScrollDuration. Пока у окна та же высота,
       * что при открытии формы (клавиатура ещё не открылась или уже закрыта), форму лишь держат вне пути
       * клавиатуры; когда окно сжалось, её ставят по расчёту inlineFormScrollTarget. Прокрутку страницы за
       * формой сопровождает watchPageScroll.
       *
       * Прокручивать может и браузер. Пока идёт чужая прокрутка (yielding), своих анимаций не начинаем,
       * а идущую — останавливаем: так они не спорят покадрово. Когда прокрутка стихнет, сопровождение
       * вызовет пересчёт и доведёт форму до места.
       */
      const revealInlineForm = () => {
        stopRevealing();

        const win = $(window);
        const page = $('html,body');
        const touchDevice = window.matchMedia('(pointer: coarse)').matches;
        const storage = touchDevice ? keyboardShareStorage(window) : null;
        const atOpen = visibleViewportRect(window);
        const visibleHeightAtOpen = atOpen.bottom - atOpen.top;

        let animating = false;
        let written = 0;
        let yielding = false;
        let maxShare = 0;

        // escape — сколько из пути до нового scrollTop выводит поле ответа из-под будущей клавиатуры
        const formScrollTop = () => {
          const visible = visibleViewportRect(window);
          const share = touchDevice ? keyboardShareOf(visibleHeightAtOpen, visible.bottom - visible.top) : null;
          // за одно открытие доля только растёт: клавиатура открывается постепенно, а вернувшаяся после
          // её закрытия адресная строка не должна затереть измеренное
          if (share >= MIN_KEYBOARD_SHARE && share > maxShare) {
            maxShare = share;
            rememberKeyboardShare(storage, share);
          }

          const msg = $("#msg");
          const msgTop = msg.offset().top;
          const form = {
            top: commentFormContainer.offset().top,
            // scrollHeight — полная высота содержимого, даже пока max-height ещё анимируется
            height: commentFormContainer[0].scrollHeight,
            msgTop,
            msgBottom: msgTop + msg.outerHeight()
          };

          const keyboardPending = touchDevice && visible.bottom - visible.top === visibleHeightAtOpen;
          if (!keyboardPending) {
            const visibleTop = inlineFormScrollTarget(form, visible, touchDevice ? 0 : INLINE_FORM_BOTTOM_GAP);

            return visibleTop === null
              ? null
              : {scrollTop: inlineFormScrollTop(visibleTop, visible, win.scrollTop()), escape: 0};
          }

          const keyboardShare = knownKeyboardShare(storage);
          const keyboardTop = expectedKeyboardTop(visible, keyboardShare);
          const visibleTop = inlineFormBeforeKeyboardTarget(form, visible, keyboardShare);
          if (visibleTop === null) {
            return null;
          }

          return {
            scrollTop: inlineFormScrollTop(visibleTop, visible, win.scrollTop()),
            escape: Math.max(0, form.msgBottom + INLINE_FORM_FIELD_GAP - keyboardTop)
          };
        };

        const scrollToForm = (beforeKeyboard) => {
          if (yielding) {
            return;
          }

          const target = formScrollTop();

          // пересчёт приходит и после нашей собственной прокрутки — тогда форма уже на месте
          if (target === null || Math.abs(win.scrollTop() - target.scrollTop) <= SCROLL_TOLERANCE) {
            return;
          }

          // пересчёт приходит и во время анимации клавиатуры: каждая прокрутка заменяет предыдущую
          page.stop(true);
          written = win.scrollTop();
          animating = true;
          page.animate({scrollTop: target.scrollTop}, {
            duration: beforeKeyboard
              ? preKeyboardScrollDuration(target.scrollTop - written, target.escape)
              : FORM_SCROLL_DURATION,
            easing: beforeKeyboard ? 'easeOutCubic' : 'swing',
            step: function (now) {
              // html и body анимируются порознь: запомнить надо запись того, кто прокручивает страницу
              if (this === document.scrollingElement) {
                written = now;
              }
            },
            always: () => {
              animating = false;
            }
          });
        };

        // до focus(): иначе страницу к полю прокручивает браузер (см. inlineFormBeforeKeyboardTarget)
        scrollToForm(touchDevice);

        const stopResize = watchViewportResize(window, () => scrollToForm());
        const stopScroll = touchDevice
          ? watchPageScroll(window, () => {
            yielding = false;
            scrollToForm();
          }, () => {
            if (isForeignScroll(animating, written, win.scrollTop())) {
              page.stop(true);
              animating = false;
            }
            yielding = true;
          })
          : null;
        stopRevealing = () => {
          stopResize();
          stopScroll?.();
        };
      };

      const moveAndShowForm = (selector, replyToValue, quoteText) => {
        const replyTo = $("input[name='replyto']", commentFormContainer);
        if (replyTo.val() !== String(replyToValue)) {
          commentForm.find("#msg").val('');
          clearErrors(commentForm);
          resetCaptcha();
          commentForm[0]._switchTab?.('editor', {focus: false});
          closeInlineForm({immediate: true});
        }

        if (!isInlineFormVisible()) {
          const target = $(selector);
          // у комментария форма встаёт под аватар, на всю ширину сообщения: внутри .msg_body она
          // наследует отступ под аватар (padding-left у .message-w-userpic). У топика .msg_body
          // без отступа — форма остаётся после его меню
          const anchor = replyToValue
            ? target.children('.msg-container')
            : $('div.reply', $('.msg_body', target));
          anchor.after(commentFormContainer);
          replyTo.val(replyToValue);

          if (!commentForm[0].dataset.previewTabsInitialized) {
            initPreviewTabs(commentForm[0]);
            commentForm[0].dataset.previewTabsInitialized = 'true';
          }

          let quoteCursorPos = null;
          if (quoteText) {
            const textarea = document.getElementById('msg');
            if (textarea) {
              const currentValue = textarea.value;
              let newValue;
              if (currentValue.trim()) {
                newValue = currentValue.trimEnd() + '\n\n' + quoteText + '\n\n';
              } else {
                newValue = quoteText + '\n\n';
              }
              textarea.value = newValue;
              quoteCursorPos = newValue.length;
            }
          }

          loadCaptcha();
          openInlineForm();

          // на устройстве с экранной клавиатурой страница прокручивается к форме до focus() (revealInlineForm)
          revealInlineForm();

          const msgEl = document.getElementById('msg');
          if (msgEl) {
            try {
              msgEl.focus({preventScroll: true});
            } catch (_error) {
              msgEl.focus();
            }

            if (quoteCursorPos !== null) {
              msgEl.setSelectionRange(quoteCursorPos, quoteCursorPos);
            }
          }
        } else {
          closeInlineForm();
        }
      };

      const toggleCommentForm = (type, id, authorReadonly, quoteText) => {
        const replyToValue = type === REPLY_TYPE ? id : 0;

        const wouldLoseDraft =
          isInlineFormVisible() &&
          $("input[name='replyto']", commentFormContainer).val() !== String(replyToValue) &&
          $("#msg").val() !== '';

        if (wouldLoseDraft && !window.confirm(SWITCH_REPLY_WARNING)) {
          return;
        }

        updateCsrf();
        updateAuthorReadonlyNote(authorReadonly);

        if (type === REPLY_TYPE) {
          moveAndShowForm(`#comment-${id}`, id, quoteText);
        } else if (type === TOPIC_TYPE) {
          const topicId = $("input[name='topic']", commentFormContainer).val();
          moveAndShowForm(`#topic-${topicId}`, 0, quoteText);
        }
      };

      $('div.reply').each((_i, container) => {
        const topicLink = $('a[href^="comment-message.jsp"]', container);
        bindReplyLink(
          topicLink,
          () => {
            const topicId = $("input[name='topic']", commentFormContainer).val();
            return document.getElementById('topic-' + topicId);
          },
          (quoteText) => {
            toggleCommentForm(TOPIC_TYPE, 0, false, quoteText);
          }
        );

        const lnk = $('a[href^="add_comment.jsp"]', container);
        if (lnk.length > 0) {
          const ids = lnk.attr('href').match(/\d+/g);
          const commentId = ids[1];
          bindReplyLink(lnk, () => document.getElementById('comment-' + commentId), (quoteText) => {
            toggleCommentForm(REPLY_TYPE, commentId, lnk.attr('data-author-readonly') === "true", quoteText);
          });
        }
      });
    } else {
      loadCaptcha();
      updateCsrf();
      if (!commentForm[0].dataset.previewTabsInitialized) {
        initPreviewTabs(commentForm[0]);
        commentForm[0].dataset.previewTabsInitialized = 'true';
      }
    }

    const warnOnUnloadComment = (e) => {
      const hasContent = $("#msg").val() !== '';
      const isVisible = isInline ? commentFormContainer.hasClass(INLINE_FORM_VISIBLE_CLASS) : true;
      if (hasContent && isVisible) {
        e.preventDefault();
        e.returnValue = UNSAVED_WARNING;
        return e.returnValue;
      }
    };

    window.addEventListener('beforeunload', warnOnUnloadComment);

    if (isInline) {
      commentForm.on("reset", (e) => {
        e.preventDefault();
        clearErrors(commentForm);
        commentForm[0]._switchTab?.('editor', {focus: false});
        closeInlineForm();
      });
    }

    let submitInProcess = false;

    commentForm.on("submit", (e) => {
      e.preventDefault();

      if (submitInProcess) {
        return;
      }

      submitInProcess = true;
      window._commentSubmitting = true;
      window.removeEventListener('beforeunload', warnOnUnloadComment);

      const form = commentForm.serialize();

      startSpinner(commentForm);
      clearErrors(commentForm);

      $.ajax({
        method: "POST",
        url: "/add_comment_ajax",
        data: form,
        timeout: 30000
      }).always(() => {
        submitInProcess = false;
        stopSpinner(commentForm);
      }).fail((jqXHR, textStatus, errorThrown) => {
        window._commentSubmitting = false;
        window.addEventListener('beforeunload', warnOnUnloadComment);
        commentForm.prepend(
          $('<div class="error" error>').text('Не удалось выполнить запрос, попробуйте повторить еще раз. ' + errorThrown)
        );
        resetCaptcha();
      }).done((data) => {
        if (data.url) {
          window.location.href = data.url;
        } else {
          window._commentSubmitting = false;
          window.addEventListener('beforeunload', warnOnUnloadComment);
          if (data.errors) {
            const errorDiv = $('<div class="error" error>');
            data.errors.forEach((v) => {
              errorDiv.append($('<span>').text(v));
              errorDiv.append($('<br>'));
            });
            commentForm.prepend(errorDiv);
          }
          resetCaptcha();
        }
      });
    });
  });
});
