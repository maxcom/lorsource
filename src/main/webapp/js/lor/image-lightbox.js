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

// Просмотр изображений топика на весь экран. Открывается по ссылкам a.image-full (image.tag, imageslider.tag), которые
// без скрипта ведут на оригинал. Окно — <dialog> с showModal(): Esc и недоступность страницы за окном берёт на себя
// браузер. Листание — прокрутка ряда слайдов с привязкой (scroll-snap): свайп выполняет браузер, стрелки, клавиши и
// точки прокручивают тот же ряд.
window.ImageLightbox = (function () {
  const LinkSelector = 'a.image-full';
  const TouchMedia = '(hover: none) and (pointer: coarse)';
  const OpenClass = 'lightbox-open'; // на <html>: страница за окном не прокручивается (_lightbox.scss)
  const SwipeTolerance = 10; // px от нажатия до щелчка, дальше которого щелчок — конец жеста, а не тап
  const CloseTimeout = 1000; // мс: возврат по истории не пришёл — окно закрывается само

  let dialog = null;
  let track = null;
  let counter = null;
  let dots = null;
  let original = null;
  let dotButtons = [];
  let originals = []; // адрес оригинала каждого слайда
  let index = 0;
  let source = null; // ссылка, по которой открыли
  let shown = false;
  let historyPushed = false;
  let closing = false;
  let closeTimer = 0;
  let pressX = 0;
  let pressY = 0;

  // Индекс слайда после клавиши: стрелки идут по кругу, Home и End — к краям. Прочая клавиша оставляет текущий
  function stepIndex(key, current, count) {
    switch (key) {
      case 'ArrowLeft':
        return (current - 1 + count) % count;
      case 'ArrowRight':
        return (current + 1) % count;
      case 'Home':
        return 0;
      case 'End':
        return count - 1;
      default:
        return current;
    }
  }

  // Слайд, ближайший к прокрутке: счётчик переключается, когда прокрутка прошла половину ширины слайда
  function indexAt(scrollLeft, slideWidth) {
    return Math.round(scrollLeft / slideWidth);
  }

  // Закрывает ли щелчок по цели target. На сенсорном экране закрывает любой тап — привычное «убрать картинку»; мышью —
  // только щелчок по тёмному полю мимо картинки: её рассматривают и перетаскивают. Элементы управления (кнопка, точка,
  // ссылка на оригинал) не закрывают никогда
  function clickCloses(target, touch) {
    if (target.closest('a, button')) {
      return false;
    }

    return touch || !target.closest('img');
  }

  // Щелчок левой кнопкой без модификаторов. Средняя кнопка и Ctrl, Meta, Shift, Alt оставляют ссылке её обычное
  // действие: оригинал открывается в новой вкладке
  function plainClick(event) {
    return event.button === 0 && !event.ctrlKey && !event.metaKey && !event.shiftKey && !event.altKey;
  }

  function isTouch() {
    return window.matchMedia(TouchMedia).matches;
  }

  function control(tag, className, text, label) {
    const element = document.createElement(tag);

    element.className = className;
    element.textContent = text;

    if (tag === 'button') {
      element.type = 'button';
    }

    if (label) {
      element.setAttribute('aria-label', label);
    }

    return element;
  }

  // Слайд для окна — копия картинки из ссылки, рассчитанная на всю ширину окна: на странице она считается по колонке
  // темы. С sizes браузер считает ширину картинки равной окну и маленький оригинал растянул бы: она не больше своих
  // пикселей. Загружается сразу сам и соседи, дальние — когда подъедут
  function slideOf(link, position) {
    const image = link.querySelector('img');
    const copy = document.createElement('img');
    const slide = document.createElement('div');

    if (image) {
      copy.srcset = image.srcset;
      copy.src = image.src;
      copy.alt = image.alt;
    }

    copy.sizes = '100vw';

    if (link.dataset.originalWidth) {
      copy.style.maxWidth = `min(100%, ${link.dataset.originalWidth}px)`;
      copy.style.maxHeight = `min(100%, ${link.dataset.originalHeight}px)`;
    }

    copy.loading = Math.abs(position - index) <= 1 ? 'eager' : 'lazy';
    copy.decoding = 'async';

    slide.className = 'lightbox-slide';
    slide.appendChild(copy);

    return slide;
  }

  function renderState() {
    counter.textContent = (index + 1) + ' / ' + originals.length;
    original.href = originals[index];
    dotButtons.forEach((dot, i) => dot.setAttribute('aria-current', i === index ? 'true' : 'false'));
  }

  function goTo(target) {
    const left = target * track.clientWidth;

    // через весь ряд — с последнего слайда на первый — скачком: прокручивать все слайды подряд незачем
    if (Math.abs(target - index) > 1) {
      track.scrollLeft = left;
      return;
    }

    try {
      track.scrollTo({left: left, behavior: 'smooth'});
    } catch (e) {
      track.scrollLeft = left; // браузер, не знающий behavior в scrollTo
    }
  }

  function cleanup() {
    if (!shown) {
      return;
    }

    shown = false;
    document.documentElement.classList.remove(OpenClass);

    // страница показывает то, на чём закончили
    const slider = source.closest('.swiffy-slider');

    if (originals.length > 1 && slider && window.swiffyslider) {
      window.swiffyslider.slideTo(slider, index);
    }

    source.focus({preventScroll: true});
    source = null;
    originals = [];
    historyPushed = false;
    closing = false;
    window.clearTimeout(closeTimer);
  }

  function hide() {
    if (!dialog.open) {
      return;
    }

    dialog.close();
    cleanup(); // не ждёт события close: оно приходит задачей позже, и страница на кадр остаётся без полосы прокрутки
  }

  function requestClose() {
    if (closing) {
      return;
    }

    closing = true;

    if (!historyPushed) {
      hide();
      return;
    }

    // окно закроет возврат по истории: запись окна уходит, страница остаётся на месте. Так же закрывает кнопка «Назад»
    window.history.back();

    // не пришёл — закрываем сами: окно, которое нечем убрать, хуже лишней записи в истории
    closeTimer = window.setTimeout(hide, CloseTimeout);
  }

  function open(link) {
    if (shown) {
      return; // уже открыто
    }

    // в слайдере листаются все его картинки, одиночная картинка — сама
    const slider = link.closest('.slider-container');
    const links = slider ? Array.from(slider.querySelectorAll(LinkSelector)) : [link];

    index = Math.max(0, links.indexOf(link));
    originals = links.map((item) => item.href);
    source = link;

    track.replaceChildren(...links.map(slideOf));

    dotButtons = links.map((item, i) => control('button', 'lightbox-dot', '', 'Изображение ' + (i + 1)));
    dots.replaceChildren(...dotButtons);

    dialog.classList.toggle('lightbox-single', links.length < 2);
    renderState();

    // закрытие кнопкой «Назад»: пока окно открыто, у него своя запись в истории
    historyPushed = Boolean(window.history && window.history.pushState);

    if (historyPushed) {
      window.history.pushState({lightbox: true}, '');
    }

    document.documentElement.classList.add(OpenClass);
    dialog.showModal();

    // на сенсорном экране фокус — на самом окне: кнопке закрытия Safari нарисовал бы рамку фокуса, а клавиатуры нет
    if (isTouch()) {
      dialog.focus({preventScroll: true});
    }

    track.scrollLeft = index * track.clientWidth;
    shown = true;
  }

  function onScroll() {
    const current = Math.max(0, Math.min(indexAt(track.scrollLeft, track.clientWidth), originals.length - 1));

    if (current !== index) {
      index = current;
      renderState();
    }
  }

  function onKey(event) {
    if (event.altKey || event.ctrlKey || event.metaKey || event.shiftKey) {
      return;
    }

    const target = stepIndex(event.key, index, originals.length);

    if (target === index) {
      return;
    }

    // собственного действия у стрелок на кнопке нет, а ряд прокручивается мелкими шагами, если фокус попадает на него
    event.preventDefault();
    goTo(target);
  }

  function onClick(event) {
    // после жеста прокрутки браузер щелчка не присылает; смещение проверено на случай короткого свайпа
    if (event.detail > 0 && Math.hypot(event.clientX - pressX, event.clientY - pressY) > SwipeTolerance) {
      return;
    }

    if (clickCloses(event.target, isTouch())) {
      requestClose();
    }
  }

  function buildDialog() {
    dialog = document.createElement('dialog');
    dialog.className = 'lightbox';
    dialog.tabIndex = -1; // фокус на самом окне (см. open)
    dialog.setAttribute('aria-label', 'Просмотр изображений');

    track = document.createElement('div');
    track.className = 'lightbox-track';

    counter = document.createElement('span');
    counter.className = 'lightbox-counter';

    dots = document.createElement('div');
    dots.className = 'lightbox-dots';

    original = control('a', 'lightbox-original', 'Оригинал');
    original.target = '_blank';
    original.rel = 'noopener';

    const footer = document.createElement('div');
    footer.className = 'lightbox-footer';
    footer.append(counter, dots, original);

    const closeButton = control('button', 'lightbox-close', '×', 'Закрыть');
    const prev = control('button', 'lightbox-arrow lightbox-prev', '←', 'Предыдущее изображение');
    const next = control('button', 'lightbox-arrow lightbox-next', '→', 'Следующее изображение');

    // фокус при открытии — на кнопке закрытия: иначе его берёт прокручиваемый ряд слайдов
    closeButton.setAttribute('autofocus', '');

    dialog.append(track, closeButton, prev, next, footer);
    document.body.appendChild(dialog);

    // Esc: браузер закрыл бы окно сам, но окно закрывает возврат по истории, чтобы ушла его запись
    dialog.addEventListener('cancel', (event) => {
      event.preventDefault();
      requestClose();
    });
    dialog.addEventListener('close', cleanup);
    dialog.addEventListener('click', onClick);
    dialog.addEventListener('keydown', onKey);
    dialog.addEventListener('pointerdown', (event) => {
      pressX = event.clientX;
      pressY = event.clientY;
    });
    track.addEventListener('scroll', onScroll);

    closeButton.addEventListener('click', requestClose);
    prev.addEventListener('click', () => goTo(stepIndex('ArrowLeft', index, originals.length)));
    next.addEventListener('click', () => goTo(stepIndex('ArrowRight', index, originals.length)));
    dots.addEventListener('click', (event) => {
      const dot = event.target.closest('.lightbox-dot');

      if (dot) {
        goTo(dotButtons.indexOf(dot));
      }
    });

    window.addEventListener('popstate', hide);
    window.addEventListener('resize', () => {
      // ширина слайда изменилась — прокрутка держится на том же слайде
      if (dialog.open) {
        track.scrollLeft = index * track.clientWidth;
      }
    });
  }

  function init() {
    // без showModal ссылки остаются ссылками на оригинал
    if (typeof document.createElement('dialog').showModal !== 'function') {
      return;
    }

    document.addEventListener('click', (event) => {
      if (!plainClick(event)) {
        return;
      }

      const link = event.target.closest(LinkSelector);

      if (!link) {
        return;
      }

      event.preventDefault();

      if (!dialog) {
        buildDialog();
      }

      open(link);
    });
  }

  return {init, stepIndex, indexAt, clickCloses, plainClick};
})();

$(document).ready(function () {
  window.ImageLightbox.init();
});
