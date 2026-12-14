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

(function () {
  const COMMENT_PREFIX = 'comment ';
  const COMMENTS_PREFIX = 'comments ';
  const EVENTS_REFRESH = 'events-refresh';
  const RECONNECT_DELAY = 5000;

  // один запрос вместо отдельного запроса на каждого потребителя; результат
  // рассылается страничным скриптам документным событием events-refresh
  function updateEventsCount() {
    // результат запроса покажут счётчики в шапке или страница уведомлений нового дизайна
    // (#counter_block слушает events-refresh); у анонимного посетителя нет ни того, ни другого —
    // запрос не нужен
    if ($('#main_events_count').length === 0 && $('#main_events_count_number').length === 0 &&
        $('#counter_block').length === 0) {
      return;
    }

    $.ajax({
      url: '/notifications-count',
      cache: false
    }).done(function (data) {
      const count = Number(data);

      const countEl = $('#main_events_count');
      const numberEl = $('#main_events_count_number');

      if (countEl.length > 0 || numberEl.length > 0) {
        countEl.text(count === 0 ? '' : '(' + count + ')');

        if (count === 0) {
          numberEl.removeClass('set').text('');
        } else {
          numberEl.addClass('set').text(count);
        }
      }

      $(document).trigger(EVENTS_REFRESH, count);
    });
  }

  // обновление счётчика уведомлений по активности на странице; не чаще раза в секунду
  let eventsCountTimer = null;

  function scheduleEventsCountUpdate() {
    if (eventsCountTimer !== null) {
      return;
    }

    eventsCountTimer = setTimeout(function () {
      eventsCountTimer = null;
      updateEventsCount();
    }, 1000);
  }

  // форма выбора формы слова для русского числительного (правила как в comment-count.tag)
  function pluralComments(count) {
    const mod100 = count % 100;
    const mod10 = count % 10;

    if (mod100 >= 11 && mod100 <= 14) {
      return "комментариев";
    }

    if (mod10 === 1) {
      return "комментарий";
    }

    if (mod10 >= 2 && mod10 <= 4) {
      return "комментария";
    }

    return "комментариев";
  }

  function newCommentsMessage(count) {
    if (count % 10 === 1 && count % 100 !== 11) {
      return `Был добавлен ${count} новый комментарий.`;
    }

    return `Было добавлено ${count} новых ${pluralComments(count)}.`;
  }

  // состояние переживает переподключения websocket-соединения
  let newCommentsCount = 0;
  let firstNewCommentId = null;

  function renderNewComments() {
    const banner = $('#realtime');

    if (!banner.length || firstNewCommentId === null) {
      return;
    }

    banner
      .text(`${newCommentsMessage(newCommentsCount)} `)
      .append($('<a>')
        .attr('href', `${RealtimeContext.link}?cid=${encodeURIComponent(firstNewCommentId)}&skipdeleted=true`)
        .text("Обновить."))
      .show();
  }

  function onLiveComment(cid) {
    if (firstNewCommentId === null || cid < firstNewCommentId) {
      firstNewCommentId = cid;
    }

    newCommentsCount += 1;

    renderNewComments();
  }

  function onMissedComments(firstCid, count) {
    // сервер считает пропущенные от исходного lastCommentId страницы, поэтому его значение авторитетно
    firstNewCommentId = firstCid;
    newCommentsCount = count;

    renderNewComments();
  }

  function isCommentSubmitting() {
    return Boolean(window._commentSubmitting) || $('#commentForm').find('.spinner').length > 0;
  }

  // На мобильной платформе соединение живёт, только пока страница видима. iOS, отправив браузер в фон,
  // закрывает соединение, но страницу не уведомляет: onclose не приходит, readyState остаётся OPEN,
  // а сообщений больше нет. Поэтому мобильная страница уходит в фон с закрытым соединением, а при
  // возврате подключается заново — подписка на топик уходит снова, и сервер присылает пропущенные
  // комментарии. Фоновая вкладка десктопа продолжает работать и получать сообщения — её соединение
  // живёт и в фоне.
  //
  // События об этом не сообщают: visibilitychange приходит и на десктопе, а freeze, которым браузер сам
  // объявляет заморозку, есть только в Chromium. Платформу приходится распознавать по признакам.
  // Ошибка в сторону «мобильный» отнимает у десктопа обновления в фоне, ошибка в сторону «десктоп»
  // оставляет телефону мёртвое соединение — поэтому сомнительные признаки считаются мобильными.
  function isMobile() {
    // userAgentData не годится: его нет в Safari, Firefox и Chrome на iOS, а планшеты на Android
    // сообщают mobile = false
    const ua = navigator.userAgent;

    // iPadOS представляется macOS, но, в отличие от Mac, знает больше одной точки касания;
    // Android в режиме «полная версия» похож на Linux — его выдаёт сенсорный экран без мыши
    return /Mobi|Android|iPhone|iPad|iPod/.test(ua) ||
        (/Macintosh/.test(ua) && navigator.maxTouchPoints > 1) ||
        window.matchMedia('(hover: none) and (pointer: coarse)').matches;
  }

  const mobile = isMobile();

  let ws = null;
  let wsUrl = null;
  let reconnectTimer = null;
  // счётчик уведомлений страница отдаёт свежим. Доверять ему можно, пока первое соединение
  // не закончилось — закрылось, упало, не открывшись, брошено при уходе мобильной страницы в фон
  // или при заморозке: с этого момента кадры events-refresh пропущены, и перед следующим open
  // счётчик уточняется
  let counterFresh = true;

  function connect() {
    const socket = new WebSocket(`${wsUrl}ws`);

    ws = socket;

    // обработчики проверяют, что сокет всё ещё текущий: события сокета, закрытого при уходе
    // мобильной страницы в фон или при заморозке, могут прийти позже и не должны ничего менять
    socket.onopen = function () {
      if (ws !== socket) {
        socket.close();
        return;
      }

      if (RealtimeContext.topic) {
        socket.send(`${RealtimeContext.topic} ${RealtimeContext.cid}`);
      }

      if (!counterFresh) {
        scheduleEventsCountUpdate();
      }
    };

    socket.onmessage = function (event) {
      if (ws !== socket) {
        return;
      }

      if (typeof event.data !== 'string') {
        return;
      }

      const data = event.data;

      if (data === EVENTS_REFRESH) {
        updateEventsCount();
        return;
      }

      if (!data.startsWith(COMMENT_PREFIX) && !data.startsWith(COMMENTS_PREFIX)) {
        return;
      }

      // при отправке комментария страница вот-вот перезагрузится — уведомление не показываем
      if (isCommentSubmitting()) {
        socket.close();
        return;
      }

      if (data.startsWith(COMMENTS_PREFIX)) {
        const parts = data.substring(COMMENTS_PREFIX.length).split(' ');
        const firstCid = Number(parts[0]);
        const count = Number(parts[1]);

        if (Number.isInteger(firstCid) && Number.isInteger(count) && firstCid > 0 && count > 0) {
          onMissedComments(firstCid, count);
        }
      } else {
        const cid = Number(data.substring(COMMENT_PREFIX.length));

        if (Number.isInteger(cid) && cid > 0) {
          onLiveComment(cid);
        }
      }

      scheduleEventsCountUpdate();
    };

    socket.onclose = function () {
      if (ws !== socket) {
        return;
      }

      ws = null;
      counterFresh = false;

      if (reconnectAllowed()) {
        scheduleReconnect();
      }
    };
  }

  function scheduleReconnect() {
    if (reconnectTimer !== null) {
      return;
    }

    reconnectTimer = setTimeout(function () {
      reconnectTimer = null;
      connect();
    }, RECONNECT_DELAY);
  }

  function cancelReconnect() {
    if (reconnectTimer !== null) {
      clearTimeout(reconnectTimer);
      reconnectTimer = null;
    }
  }

  function disconnect() {
    cancelReconnect();

    const socket = ws;

    ws = null;
    counterFresh = false;

    if (socket !== null) {
      socket.close();
    }
  }

  function connectNow() {
    cancelReconnect();
    connect();
  }

  // в фоне мобильной страницы не переподключаемся: подключимся, когда страница снова станет видимой
  function reconnectAllowed() {
    return !mobile || document.visibilityState !== 'hidden';
  }

  const RealtimeContext = {
    started: false,
    setupTopic: function (topic, link, cid) {
      RealtimeContext.topic = topic;
      RealtimeContext.link = link;
      RealtimeContext.cid = cid;
    },
    start: function (url) {
      // view-topic.jsp и footer.jsp вызывают start оба — подключается только первый
      if (RealtimeContext.started) {
        return;
      }

      RealtimeContext.started = true;
      wsUrl = url;

      $script.ready('jquery', function () {
        $(function () {
          if (!('WebSocket' in window)) {
            return;
          }

          document.addEventListener('visibilitychange', function () {
            if (document.visibilityState === 'hidden') {
              if (mobile) {
                disconnect();
              }
            } else if (ws === null) {
              connectNow();
            }
          });

          // браузер замораживает страницу — кэш истории, спящие вкладки: JS остановится на неопределённый
          // срок, соединение отдаём сразу, а после возврата подключаемся и получаем пропущенное
          document.addEventListener('freeze', function () {
            disconnect();
          });

          // Chrome на Android после заморозки фоновой вкладки может прислать resume без visibilitychange:
          // видимость читаем здесь, событие могло быть пропущено
          document.addEventListener('resume', function () {
            if (ws === null && reconnectAllowed()) {
              connectNow();
            }
          });

          // после возврата из кэша истории соединения может уже не быть — подключаемся, не дожидаясь visible
          window.addEventListener('pageshow', function (event) {
            if (event.persisted && ws === null) {
              connectNow();
            }
          });

          if (mobile && document.visibilityState === 'hidden') {
            // страница телефона открыта в фоновой вкладке: подключимся, когда её покажут, а счётчик
            // уведомлений к тому времени устареет
            counterFresh = false;
          } else {
            connect();
          }
        });
      });
    }
  };

  window.RealtimeContext = RealtimeContext;
})();
