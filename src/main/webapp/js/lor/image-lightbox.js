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
// Увеличение — масштаб страницы (Ctrl + «+»): картинка ведёт за ним, а слайд листает вышедшее за край.
window.ImageLightbox = (function () {
  const LinkSelector = 'a.image-full';
  const TouchMedia = '(hover: none) and (pointer: coarse)';
  const OpenClass = 'lightbox-open'; // на <html>: страница за окном не прокручивается (_lightbox.scss)
  const SwipeTolerance = 10; // px от нажатия до щелчка, дальше которого щелчок — конец жеста, а не тап
  const CloseTimeout = 1000; // мс: возврат по истории не пришёл — окно закрывается само
  const ZoomedClass = 'lightbox-zoomed'; // слайд, картинка которого больше слайда: он её листает (_lightbox.scss)
  const PanStep = 0.9; // доля видимой части слайда, на которую стрелки сдвигают увеличенную картинку

  let dialog = null;
  let track = null;
  let counter = null;
  let dots = null;
  let original = null;
  let dotButtons = [];
  let originals = []; // адрес оригинала каждого слайда
  let originalSizes = []; // [ширина, высота] оригинала каждого слайда; NaN, если ссылка их не несёт
  const keptCentres = new WeakMap(); // слайд → видимый центр его картинки в долях: туда возвращает изменение масштаба
  let zoomBase = 0; // devicePixelRatio при открытии: масштаб страницы отсчитывается от него
  let zoom = 1; // во сколько раз картинка сейчас больше вписанной
  let adjusting = false; // масштаб меняется: прокрутку слайдов от этого изменения не запоминаем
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

  // Во сколько раз картинка больше вписанной: масштаб страницы — отношение devicePixelRatio к значению при открытии.
  // Округлено до тысячной: масштаб 110 % на мониторе со своими 125 % даёт длинную дробь, а точность выше незаметна
  function zoomFactor(dpr, base) {
    return Math.round((dpr / base) * 1000) / 1000;
  }

  // Потолки картинки и её sizes при масштабе k: вписанная растягивается во столько же раз, а sizes зовёт браузер
  // выбрать вариант покрупнее. Без размеров оригинала потолок в пикселях не поставить — только в долях слайда
  function zoomedLimits(k, width, height) {
    const percent = Math.round(k * 1000) / 10;

    if (!width) {
      return {maxWidth: `${percent}%`, maxHeight: `${percent}%`, sizes: `${percent}vw`};
    }

    return {
      maxWidth: `min(${percent}%, ${Math.round(k * width)}px)`,
      maxHeight: `min(${percent}%, ${Math.round(k * height)}px)`,
      sizes: `${percent}vw`,
    };
  }

  // Куда стрелка прокручивает увеличенную картинку: на PanStep видимой части. null — стрелка её не двигает:
  // картинка вписана или клавиша не стрелка
  function panTarget(key, slide) {
    if (!slide.classList.contains(ZoomedClass)) {
      return null;
    }

    const step = {
      ArrowLeft: [-PanStep * slide.clientWidth, 0],
      ArrowRight: [PanStep * slide.clientWidth, 0],
      ArrowUp: [0, -PanStep * slide.clientHeight],
      ArrowDown: [0, PanStep * slide.clientHeight],
    }[key];

    return step ? {left: slide.scrollLeft + step[0], top: slide.scrollTop + step[1]} : null;
  }

  // Видимый центр слайда — доля картинки: 0.5 — её середина
  function visibleCentre(slide, image) {
    return [
      (slide.scrollLeft + slide.clientWidth / 2 - image.offsetLeft) / image.offsetWidth,
      (slide.scrollTop + slide.clientHeight / 2 - image.offsetTop) / image.offsetHeight,
    ];
  }

  // На сколько сдвинуть прокрутку слайда, чтобы видимому центру вернулась доля keep картинки
  function centreShift(slide, image, keep) {
    const current = visibleCentre(slide, image);

    return [(keep[0] - current[0]) * image.offsetWidth, (keep[1] - current[1]) * image.offsetHeight];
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

    applyLimits(copy, zoomedLimits(1, originalSizes[position][0], originalSizes[position][1]));

    copy.loading = Math.abs(position - index) <= 1 ? 'eager' : 'lazy';
    copy.decoding = 'async';

    slide.className = 'lightbox-slide';
    slide.appendChild(copy);
    slide.addEventListener('scroll', () => {
      // куда смотрели — туда вернётся изменение масштаба; прокрутку от самого изменения не запоминаем
      if (!adjusting && slide.classList.contains(ZoomedClass)) {
        keptCentres.set(slide, visibleCentre(slide, copy));
      }
    });

    return slide;
  }

  function applyLimits(image, limits) {
    image.sizes = limits.sizes;
    image.style.maxWidth = limits.maxWidth;
    image.style.maxHeight = limits.maxHeight;
  }

  // Оригинал шире 2000 px в srcset страницы не входит, и увеличенная копия растягивалась бы из уменьшенной. Поэтому
  // копия получает его, как только картинку увеличили: без увеличения трафик тот же, что на странице
  function withOriginal(image, url, width) {
    if (width && !image.srcset.includes(url)) {
      image.srcset += `, ${url} ${width}w`;
    }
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

    smoothScroll(track, left);
  }

  // Плавная прокрутка элемента к смещению; браузер без behavior в scrollTo — скачком
  function smoothScroll(element, left, top) {
    const options = top === undefined ? {left} : {left, top};

    try {
      element.scrollTo({...options, behavior: 'smooth'});
    } catch (e) {
      element.scrollLeft = left; // браузер, не знающий behavior в scrollTo

      if (top !== undefined) {
        element.scrollTop = top;
      }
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
    originalSizes = [];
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
    originalSizes = links.map((item) => [Number(item.dataset.originalWidth), Number(item.dataset.originalHeight)]);
    source = link;
    zoomBase = window.devicePixelRatio || 1;
    zoom = 1;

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

  // Масштаб страницы изменился: картинка ведёт за ним — потолки и sizes растут вместе с ним, а слайд листает вышедшее
  // за край. Вписанная (k не больше 1) стоит по центру, как раньше
  function applyZoom(k) {
    zoom = k;

    Array.from(track.children).forEach((slide, position) => {
      const [width, height] = originalSizes[position];
      const image = slide.children[0];

      applyLimits(image, zoomedLimits(k, width, height));
      slide.classList.toggle(ZoomedClass, k > 1);

      if (k > 1) {
        withOriginal(image, originals[position], width);
      } else {
        keptCentres.delete(slide); // вписанная всегда показывает середину
      }
    });

    // раскладка и полосы прокрутки приходят не сразу, следующий кадр ещё бывает промежуточным: видимый центр
    // возвращается через кадр
    adjusting = true;
    window.requestAnimationFrame(() => window.requestAnimationFrame(restoreCentres));
  }

  // Возвращает каждому увеличенному слайду видимый центр, который был до изменения масштаба
  function restoreCentres() {
    adjusting = false;

    if (!dialog.open) {
      return;
    }

    for (const slide of track.children) {
      if (slide.classList.contains(ZoomedClass)) {
        const shift = centreShift(slide, slide.children[0], keptCentres.get(slide) ?? [0.5, 0.5]);

        slide.scrollLeft += shift[0];
        slide.scrollTop += shift[1];
      }
    }
  }

  // Масштаб страницы: изменился — картинка ведёт за ним. На сенсорном экране окно увеличивает pinch-zoom жестом,
  // его браузер показывает сам
  function followZoom() {
    if (!dialog.open || isTouch()) {
      return;
    }

    const k = zoomFactor(window.devicePixelRatio, zoomBase);

    if (k === zoom) {
      return; // изменилась ширина окна, а не масштаб страницы; или новое значение devicePixelRatio ещё не пришло
    }

    applyZoom(k);
  }

  // Масштаб страницы меняет devicePixelRatio, но resize может прийти раньше нового значения. Поэтому его ждёт media
  // query по разрешению: она меняется вместе с devicePixelRatio
  function watchZoom() {
    const query = window.matchMedia(`(resolution: ${window.devicePixelRatio}dppx)`);

    if (!query.addEventListener) {
      return; // старый браузер: остаётся ждать resize
    }

    query.addEventListener('change', () => {
      followZoom();
      watchZoom(); // разрешение изменилось — следующее ждёт уже новое
    });
  }

  function onScroll() {
    const current = Math.max(0, Math.min(indexAt(track.scrollLeft, track.clientWidth), originals.length - 1));

    if (current !== index) {
      index = current;
      renderState();
    }
  }

  function onKey(event) {
    if (event.altKey || event.ctrlKey || event.metaKey) {
      return;
    }

    // увеличенную картинку стрелки двигают; листают её тогда с Shift
    const pan = event.shiftKey ? null : panTarget(event.key, track.children[index]);

    if (pan) {
      event.preventDefault();
      smoothScroll(track.children[index], pan.left, pan.top);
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
      if (dialog.open) {
        // ширина слайда изменилась — прокрутка держится на том же слайде
        track.scrollLeft = index * track.clientWidth;
        followZoom();
      }
    });

    watchZoom();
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

  return {
    init, stepIndex, indexAt, clickCloses, plainClick,
    zoomFactor, zoomedLimits, panTarget, visibleCentre, centreShift,
  };
})();

$(document).ready(function () {
  window.ImageLightbox.init();
});
