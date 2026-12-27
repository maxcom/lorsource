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

/*
 * Фильтр списка тем по тегу (.tag-filter, разметка в tag-filter.tag — список группы форума, ленты раздела, группы и
 * форума): кнопки-теги в одну строку. Не поместившиеся кнопки уходят за горизонтальную прокрутку: свайпом и трекпадом
 * листается сама лента, родная полоса прокрутки спрятана, по краям, когда есть куда листать, стоят стрелки. Стрелки
 * создаёт этот скрипт: без JavaScript лента остаётся лентой без стрелок.
 */

// Допуск на дробный scrollLeft: браузеры прокручивают на доли пикселя
const TAG_FILTER_EPSILON = 1;

// просвет между стрелкой и кнопкой, которая после прокрутки встала рядом с ней
const TAG_FILTER_ARROW_GAP = 8;

function tagFilterMoreLeft(scrollLeft) {
  return scrollLeft > TAG_FILTER_EPSILON;
}

function tagFilterMoreRight(scrollLeft, scrollWidth, clientWidth) {
  return scrollLeft < scrollWidth - clientWidth - TAG_FILTER_EPSILON;
}

/** Шаг стрелки: кнопки, стоявшие у края, переезжают к другому целиком, ни одна не остаётся под стрелкой. edge —
 * ширина края, который закрывает стрелка */
function tagFilterStep(clientWidth, edge) {
  return Math.max(clientWidth - 2 * edge, clientWidth / 2);
}

/** Куда прокрутить ленту, чтобы кнопка, занимающая в ней место от left до right, стояла рядом со стрелкой, а не под
 * ней; null — она уже видна целиком. Слева стрелка закрывает край, только если лента уже прокручена, справа — если
 * листать дальше есть куда */
function revealTagFilterScrollLeft(left, right, scrollLeft, scrollWidth, clientWidth, edge) {
  const from = scrollLeft + (tagFilterMoreLeft(scrollLeft) ? edge : 0);
  const to = scrollLeft + clientWidth - (tagFilterMoreRight(scrollLeft, scrollWidth, clientWidth) ? edge : 0);

  if (left >= from && right <= to) return null;

  const max = Math.max(scrollWidth - clientWidth, 0);
  const target = right > to ? right - clientWidth + edge : left - edge;

  return Math.min(Math.max(target, 0), max);
}

function tagFilterArrow(side) {
  const arrow = document.createElement('button');
  arrow.type = 'button';
  arrow.className = 'btn btn-default btn-small tag-filter__arrow tag-filter__arrow--' + side;
  arrow.textContent = side === 'prev' ? '<' : '>';
  arrow.setAttribute('aria-label', side === 'prev' ? 'Предыдущие теги' : 'Следующие теги');
  return arrow;
}

function initTagFilter(filter) {
  const nav = filter.querySelector('.tag-filter__nav');
  if (!nav) return;

  const prev = tagFilterArrow('prev');
  const next = tagFilterArrow('next');
  // обе перед лентой: при обходе по Tab они идут раньше кнопок тегов. Стоящая после ленты стрелка пропадала из обхода:
  // фокус на последней кнопке докручивает ленту до конца, и стрелка «дальше» прячется
  nav.before(prev);
  nav.before(next);

  // стрелка — круг высотой ряда кнопок; ширину края с ней лента узнаёт через переменную (_tracker.scss).
  // Берём высоту блока: у самой ленты есть поле под подсветку кнопок
  const edge = () => filter.clientHeight + TAG_FILTER_ARROW_GAP;

  // стрелка, докрутившая до края, исчезает: чтобы фокус не терялся, он уходит на другую стрелку
  const keepFocus = (arrow, visible, other, otherVisible) => {
    if (!visible && otherVisible && document.activeElement === arrow) other.focus({preventScroll: true});
  };

  const sync = () => {
    const moreLeft = tagFilterMoreLeft(nav.scrollLeft);
    const moreRight = tagFilterMoreRight(nav.scrollLeft, nav.scrollWidth, nav.clientWidth);

    filter.style.setProperty('--tag-filter-edge', edge() + 'px');
    filter.classList.toggle('tag-filter--more-left', moreLeft);
    filter.classList.toggle('tag-filter--more-right', moreRight);

    keepFocus(prev, moreLeft, next, moreRight);
    keepFocus(next, moreRight, prev, moreLeft);
  };

  const scrollBy = (delta) => {
    const reduceMotion = window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)').matches;
    nav.scrollBy({left: delta, behavior: reduceMotion ? 'auto' : 'smooth'});
  };

  prev.addEventListener('click', () => scrollBy(-tagFilterStep(nav.clientWidth, edge())));
  next.addEventListener('click', () => scrollBy(tagFilterStep(nav.clientWidth, edge())));

  nav.addEventListener('scroll', sync, {passive: true});
  if (window.ResizeObserver) {
    new window.ResizeObserver(sync).observe(nav);
  } else {
    window.addEventListener('resize', sync);
  }

  // кнопка текущего тега может стоять за краем
  const current = nav.querySelector('[aria-current="page"]');
  if (current) {
    const base = nav.getBoundingClientRect().left - nav.scrollLeft;
    const rect = current.getBoundingClientRect();
    const target = revealTagFilterScrollLeft(
      rect.left - base, rect.right - base, nav.scrollLeft, nav.scrollWidth, nav.clientWidth, edge());
    if (target !== null) nav.scrollLeft = target;
  }

  sync();
}

$(document).ready(function () {
  document.querySelectorAll('.tag-filter').forEach(initTagFilter);
});
