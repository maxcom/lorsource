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

// Соединение realtime.js и видимость страницы. На мобильной платформе iOS, отправив браузер в фон,
// закрывает websocket-соединение, не уведомив страницу (onclose не приходит): соединение живёт, только
// пока страница видима, а при возврате подключается заново и получает пропущенное. На десктопе фоновая
// вкладка продолжает получать сообщения, и соединение в фоне живёт. Сценарии без указанной платформы —
// мобильные: это регрессионный набор того, что страница телефона не теряет соединение после фона

'use strict';

const {describe, test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const realtimeSource = fs.readFileSync(path.join(__dirname, '../../main/webapp/js/realtime.js'), 'utf8');

const WS_URL = 'wss://linux.org.ru:9000/';
const SUBSCRIBE = '12345 678'; // топик и lastCommentId страницы
const RECONNECT_DELAY = 5000;
const EVENTS_COUNT_DELAY = 1000;

// Платформа страницы: подписи navigator и ответ matchMedia на «сенсорный экран без мыши». По ним realtime.js
// решает, замораживают ли страницу в фоне (мобильная: соединение закрывается на hidden) или фоновая вкладка
// продолжает работать (десктоп: соединение живёт)
const MAC_SAFARI = 'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) ' +
    'Version/26.0 Safari/605.1.15';

const platformOf = (userAgent, maxTouchPoints, coarsePointer) =>
    ({navigator: {userAgent, maxTouchPoints}, coarsePointer});

const PHONE = platformOf('Mozilla/5.0 (iPhone; CPU iPhone OS 18_6 like Mac OS X) AppleWebKit/605.1.15 ' +
    '(KHTML, like Gecko) Version/26.0 Mobile/15E148 Safari/604.1', 5, true);
const DESKTOP = platformOf(MAC_SAFARI, 0, false);

// Браузерного WebSocket в Node нет: соединение только создаётся, а события open, message и close
// приходят, когда их вызовет тест — в том числе от сокета, который страница уже закрыла
class FakeWebSocket {
    static instances = [];

    constructor(url) {
        this.url = url;
        this.sent = [];
        this.closeCalls = 0;
        this.onopen = null;
        this.onmessage = null;
        this.onclose = null;
        FakeWebSocket.instances.push(this);
    }

    send(data) {
        this.sent.push(data);
    }

    close() {
        this.closeCalls += 1;
    }

    fireOpen() {
        this.onopen();
    }

    fireMessage(data) {
        this.onmessage({data});
    }

    fireClose() {
        this.onclose();
    }
}

const sockets = () => FakeWebSocket.instances;

// $ страницы: $(функция) выполняет её сразу; селектор возвращает элемент из elements, для
// остальных — пустой объект, у которого любой метод возвращает его же; ajax записывает запросы,
// ответ не приходит
function fakeJquery(elements) {
    const empty = {
        length: 0,
        text() { return this; },
        append() { return this; },
        show() { return this; },
        attr() { return this; },
        addClass() { return this; },
        removeClass() { return this; },
        find() { return empty; },
        trigger() { return this; }
    };
    const ajaxRequests = [];

    const $ = function (selector) {
        if (typeof selector === 'function') {
            selector();
            return undefined;
        }

        return elements.get(selector) || empty;
    };

    $.ajax = function (options) {
        ajaxRequests.push(options.url);
        return {done() { return this; }};
    };

    return {$, ajaxRequests};
}

// баннер «добавлены новые комментарии»: запоминает, каким текстом его обновили
function recordingBanner() {
    const banner = {length: 1, texts: []};

    banner.text = (text) => {
        banner.texts.push(text);
        return banner;
    };
    banner.append = () => banner;
    banner.show = () => banner;

    return banner;
}

// документ и окно — EventTarget, как в браузере; видимость и заморозка меняются тестом
function fakePage(platform) {
    const doc = Object.assign(new EventTarget(), {visibilityState: 'visible'});
    const win = new EventTarget();

    win.WebSocket = FakeWebSocket;
    win.matchMedia = () => ({matches: platform.coarsePointer});

    const setVisibility = (state) => {
        doc.visibilityState = state;
        doc.dispatchEvent(new Event('visibilitychange'));
    };

    const pageshow = (persisted) => {
        win.dispatchEvent(Object.assign(new Event('pageshow'), {persisted}));
    };

    // браузер вернул замороженную страницу и обновил visibilityState, но visibilitychange не прислал
    const resume = (state) => {
        doc.visibilityState = state;
        doc.dispatchEvent(new Event('resume'));
    };

    return {
        document: doc,
        window: win,
        hide: () => setVisibility('hidden'),
        show: () => setVisibility('visible'),
        freeze: () => doc.dispatchEvent(new Event('freeze')),
        resume,
        restoreFromHistory: () => pageshow(true),
        load: () => pageshow(false)
    };
}

// Как и в тестах add-form.js, скрипт выполняется в функции, которой window, $script, $, document и WebSocket
// переданы параметрами; $script.ready и $() ничего не ждут и вызывают колбэк сразу. navigator — тоже параметр:
// собственный navigator Node не похож на браузерный
function startRealtime(t, elements = new Map(), platform = PHONE) {
    t.mock.timers.enable({apis: ['setTimeout']});

    FakeWebSocket.instances = [];

    const page = fakePage(platform);
    const {$, ajaxRequests} = fakeJquery(elements);

    new Function('window', '$script', '$', 'document', 'WebSocket', 'navigator', realtimeSource)(
        page.window, {ready(name, callback) { callback(); }}, $, page.document, FakeWebSocket, platform.navigator);

    const realtime = page.window.RealtimeContext;

    realtime.setupTopic(12345, '/news/12345', 678);

    return {page, realtime, ajaxRequests};
}

describe('подключение', () => {
    test('в видимой вкладке — сразу и один раз, сколько бы раз страница ни вызвала start', (t) => {
        const {realtime} = startRealtime(t);

        realtime.start(WS_URL);
        realtime.start(WS_URL); // view-topic.jsp и footer.jsp вызывают оба

        assert.equal(sockets().length, 1);
        assert.equal(sockets()[0].url, `${WS_URL}ws`);
    });

    test('после open подписывается на топик', (t) => {
        const {realtime} = startRealtime(t);

        realtime.start(WS_URL);
        sockets()[0].fireOpen();

        assert.deepEqual(sockets()[0].sent, [SUBSCRIBE]);
    });

    test('в скрытой вкладке не подключается, пока её не покажут', (t) => {
        const {page, realtime} = startRealtime(t);

        page.hide();
        realtime.start(WS_URL);
        t.mock.timers.tick(60000);
        assert.equal(sockets().length, 0);

        page.show();
        assert.equal(sockets().length, 1);
    });
});

describe('уход в фон', () => {
    test('соединение закрывается, таймера переподключения нет', (t) => {
        const {page, realtime} = startRealtime(t);

        realtime.start(WS_URL);
        const first = sockets()[0];
        first.fireOpen();

        page.hide();

        assert.equal(first.closeCalls, 1);

        t.mock.timers.tick(60000);
        assert.equal(sockets().length, 1);
    });

    test('поздний close закрытого соединения не переподключает и не трогает новое', (t) => {
        const banner = recordingBanner();
        const {page, realtime} = startRealtime(t, new Map([['#realtime', banner]]));

        realtime.start(WS_URL);
        page.hide();
        page.show(); // второе соединение уже создано
        sockets()[0].fireClose(); // а close первого дошёл только сейчас

        t.mock.timers.tick(RECONNECT_DELAY);
        assert.equal(sockets().length, 2);

        sockets()[1].fireMessage('comment 679');
        assert.deepEqual(banner.texts, ['Был добавлен 1 новый комментарий. ']);
    });

    test('отложенное переподключение отменяется', (t) => {
        const {page, realtime} = startRealtime(t);

        realtime.start(WS_URL);
        sockets()[0].fireClose(); // сервер оборвал соединение на видимой странице
        t.mock.timers.tick(1000);

        page.hide();
        t.mock.timers.tick(RECONNECT_DELAY);

        assert.equal(sockets().length, 1);
    });
});

describe('возврат из фона', () => {
    test('подключается сразу, заново подписывается и получает пропущенные комментарии', (t) => {
        const banner = recordingBanner();
        const {page, realtime} = startRealtime(t, new Map([['#realtime', banner]]));

        realtime.start(WS_URL);
        sockets()[0].fireOpen();

        page.hide();
        page.show();

        assert.equal(sockets().length, 2, 'без пяти секунд задержки');

        const second = sockets()[1];
        second.fireOpen();
        second.fireMessage('comments 679 3'); // бэклог сервера после подписки

        assert.deepEqual(second.sent, [SUBSCRIBE]);
        assert.deepEqual(banner.texts, ['Было добавлено 3 новых комментария. ']);
    });

    // у темы tango счётчик только #main_events_count_number, у остальных — только #main_events_count
    for (const selector of ['#main_events_count', '#main_events_count_number']) {
        test(`обновляет счётчик ${selector}, пропустив events-refresh; при первом подключении — нет`, (t) => {
            const counter = {length: 1};
            const {page, realtime, ajaxRequests} = startRealtime(t, new Map([[selector, counter]]));

            realtime.start(WS_URL);
            sockets()[0].fireOpen();
            t.mock.timers.tick(EVENTS_COUNT_DELAY);
            assert.deepEqual(ajaxRequests, [], 'счётчик только что отдала страница');

            page.hide();
            page.show();
            sockets()[1].fireOpen();
            t.mock.timers.tick(EVENTS_COUNT_DELAY);

            assert.deepEqual(ajaxRequests, ['/notifications-count']);
        });
    }

    test('вкладка загружена скрытой: счётчик обновляется уже при первом open', (t) => {
        const counter = {length: 1};
        const {page, realtime, ajaxRequests} = startRealtime(t, new Map([['#main_events_count', counter]]));

        page.hide();
        realtime.start(WS_URL);

        page.show();
        sockets()[0].fireOpen();
        t.mock.timers.tick(EVENTS_COUNT_DELAY);

        assert.deepEqual(ajaxRequests, ['/notifications-count']);
    });

    test('сообщение из старого сокета не учитывается', (t) => {
        const banner = recordingBanner();
        const {page, realtime} = startRealtime(t, new Map([['#realtime', banner]]));

        realtime.start(WS_URL);
        const first = sockets()[0];
        first.fireOpen();

        page.hide();
        page.show();
        sockets()[1].fireOpen();

        first.fireMessage('comment 679');
        assert.deepEqual(banner.texts, []);

        sockets()[1].fireMessage('comment 679');
        assert.deepEqual(banner.texts, ['Был добавлен 1 новый комментарий. ']);
    });

    test('повторный visible не создаёт лишнего соединения', (t) => {
        const {page, realtime} = startRealtime(t);

        realtime.start(WS_URL);
        page.hide();
        page.show();
        page.show();

        assert.equal(sockets().length, 2);
    });
});

describe('обрыв на видимой странице', () => {
    test('переподключает через пять секунд', (t) => {
        const {realtime} = startRealtime(t);

        realtime.start(WS_URL);
        sockets()[0].fireOpen();
        sockets()[0].fireClose();

        t.mock.timers.tick(RECONNECT_DELAY - 1);
        assert.equal(sockets().length, 1);

        t.mock.timers.tick(1);
        assert.equal(sockets().length, 2);
    });

    test('задержка не переживает уход в фон: возврат подключает сразу и один раз', (t) => {
        const {page, realtime} = startRealtime(t);

        realtime.start(WS_URL);
        sockets()[0].fireClose();
        t.mock.timers.tick(1000);

        page.hide();
        page.show();
        assert.equal(sockets().length, 2);

        page.show();
        t.mock.timers.tick(RECONNECT_DELAY);
        assert.equal(sockets().length, 2, 'отменённый таймер больше не сработает');
    });
});

describe('страница из кэша истории', () => {
    test('после возврата подключается заново', (t) => {
        const {page, realtime} = startRealtime(t);

        realtime.start(WS_URL);
        page.hide(); // в кэш истории страница уходит скрытой
        page.restoreFromHistory();

        assert.equal(sockets().length, 2);
    });

    test('соединение, которое браузер не закрыл, не заменяется — ждём его close', (t) => {
        const {page, realtime} = startRealtime(t);

        realtime.start(WS_URL);
        page.restoreFromHistory();
        assert.equal(sockets().length, 1);

        sockets()[0].fireClose();
        t.mock.timers.tick(RECONNECT_DELAY);
        assert.equal(sockets().length, 2);
    });

    test('close дошёл раньше pageshow — отложенное переподключение отменяется', (t) => {
        const {page, realtime} = startRealtime(t);

        realtime.start(WS_URL);
        sockets()[0].fireClose();
        page.restoreFromHistory();
        assert.equal(sockets().length, 2);

        t.mock.timers.tick(RECONNECT_DELAY);
        assert.equal(sockets().length, 2, 'таймер переподключения отменён');
    });

    test('обычная загрузка — не возврат из кэша: pageshow без persisted ничего не делает', (t) => {
        const {page, realtime} = startRealtime(t);

        page.hide();
        realtime.start(WS_URL);
        page.load();

        assert.equal(sockets().length, 0);
    });
});

describe('счётчик уведомлений', () => {
    test('на странице уведомлений счётчика в шапке нет, но запрос нужен: её блок слушает events-refresh', (t) => {
        const counterBlock = {length: 1};
        const {realtime, ajaxRequests} = startRealtime(t, new Map([['#counter_block', counterBlock]]));

        realtime.start(WS_URL);
        sockets()[0].fireOpen();
        sockets()[0].fireMessage('events-refresh');

        assert.deepEqual(ajaxRequests, ['/notifications-count']);
    });

    test('сокет брошен до первого open (ушли в фон при рукопожатии) — первый open обновляет счётчик', (t) => {
        const counter = {length: 1};
        const {page, realtime, ajaxRequests} = startRealtime(t, new Map([['#main_events_count', counter]]));

        realtime.start(WS_URL);
        page.hide(); // рукопожатие первого сокета ещё не закончилось
        page.show();
        sockets()[1].fireOpen();
        t.mock.timers.tick(EVENTS_COUNT_DELAY);

        assert.deepEqual(ajaxRequests, ['/notifications-count']);

        sockets()[0].fireClose(); // брошенный сокет закрылся позже
        t.mock.timers.tick(RECONNECT_DELAY);
        assert.equal(sockets().length, 2);
    });

    test('первое рукопожатие упало — первый успешный open обновляет счётчик', (t) => {
        const counter = {length: 1};
        const {realtime, ajaxRequests} = startRealtime(t, new Map([['#main_events_count', counter]]));

        realtime.start(WS_URL);
        sockets()[0].fireClose(); // соединение не открылось

        t.mock.timers.tick(RECONNECT_DELAY);
        sockets()[1].fireOpen();
        t.mock.timers.tick(EVENTS_COUNT_DELAY);

        assert.deepEqual(ajaxRequests, ['/notifications-count']);
    });

    test('без счётчика на странице запрос не нужен — ни после уведомления, ни при переподключении', (t) => {
        // анонимный посетитель топика
        const {page, realtime, ajaxRequests} = startRealtime(t);

        realtime.start(WS_URL);
        const first = sockets()[0];
        first.fireOpen();
        first.fireMessage('comment 679');
        first.fireMessage('events-refresh');
        t.mock.timers.tick(EVENTS_COUNT_DELAY);

        page.hide();
        page.show();
        sockets()[1].fireOpen();
        t.mock.timers.tick(EVENTS_COUNT_DELAY);

        assert.deepEqual(ajaxRequests, []);
    });
});

describe('заморозка страницы (freeze и resume)', () => {
    test('мобильная: соединение закрыто ещё на hidden — freeze ничего не добавляет', (t) => {
        const {page, realtime} = startRealtime(t);

        realtime.start(WS_URL);
        page.hide();
        page.freeze();

        assert.equal(sockets()[0].closeCalls, 1);

        t.mock.timers.tick(RECONNECT_DELAY);
        assert.equal(sockets().length, 1);
    });

    // Chrome на Android после заморозки фоновой вкладки может не прислать visibilitychange — только resume
    test('мобильная: resume без visibilitychange подключает сразу', (t) => {
        const {page, realtime} = startRealtime(t);

        realtime.start(WS_URL);
        page.hide();
        page.freeze();
        page.resume('visible');
        assert.equal(sockets().length, 2);

        sockets()[1].fireOpen();
        assert.deepEqual(sockets()[1].sent, [SUBSCRIBE]);
    });

    test('мобильная: resume, пока страница скрыта, ждёт visible', (t) => {
        const {page, realtime} = startRealtime(t);

        realtime.start(WS_URL);
        page.hide();
        page.freeze();
        page.resume('hidden');
        assert.equal(sockets().length, 1);

        page.show();
        assert.equal(sockets().length, 2);
    });

    test('мобильная: возврат из кэша истории — resume, pageshow и visible подключают один раз', (t) => {
        const {page, realtime} = startRealtime(t);

        realtime.start(WS_URL);
        page.hide();
        page.freeze();
        page.resume('visible');
        page.restoreFromHistory();
        page.show();

        assert.equal(sockets().length, 2);
    });

    test('десктоп: freeze закрывает соединение, resume подключает — даже пока вкладка скрыта', (t) => {
        const {page, realtime} = startRealtime(t, new Map(), DESKTOP);

        realtime.start(WS_URL);
        page.hide(); // в кэш истории страница уходит скрытой
        page.freeze(); // браузер замораживает страницу
        assert.equal(sockets()[0].closeCalls, 1);

        page.resume('hidden'); // замороженную вкладку вернули, но не показали
        assert.equal(sockets().length, 2);
    });

    test('десктоп: resume при живом соединении нового не создаёт', (t) => {
        const {page, realtime} = startRealtime(t, new Map(), DESKTOP);

        realtime.start(WS_URL);
        page.resume('visible');

        assert.equal(sockets().length, 1);
    });

    test('десктоп: возврат из кэша истории после freeze подключает один раз, поздний close старого сокета не мешает',
        (t) => {
            const counter = {length: 1};
            const {page, realtime, ajaxRequests} =
                startRealtime(t, new Map([['#main_events_count', counter]]), DESKTOP);

            realtime.start(WS_URL);
            const first = sockets()[0];
            first.fireOpen();

            page.hide();
            page.freeze();
            page.restoreFromHistory(); // из кэша страница возвращается с закрытым соединением
            page.show();
            assert.equal(sockets().length, 2);

            first.fireClose(); // close соединения, закрытого при входе в кэш, дошёл позже
            t.mock.timers.tick(RECONNECT_DELAY);
            assert.equal(sockets().length, 2);

            sockets()[1].fireOpen();
            t.mock.timers.tick(EVENTS_COUNT_DELAY);
            assert.deepEqual(ajaxRequests, ['/notifications-count']);
        });
});

describe('десктоп: соединение живёт в фоне', () => {
    test('уход в фон не закрывает соединение, сообщения в фоне доходят', (t) => {
        const banner = recordingBanner();
        const counter = {length: 1};
        const {page, realtime, ajaxRequests} =
            startRealtime(t, new Map([['#realtime', banner], ['#main_events_count', counter]]), DESKTOP);

        realtime.start(WS_URL);
        const socket = sockets()[0];
        socket.fireOpen();

        page.hide();

        assert.equal(socket.closeCalls, 0);

        socket.fireMessage('comment 679');
        socket.fireMessage('events-refresh');

        assert.deepEqual(banner.texts, ['Был добавлен 1 новый комментарий. ']);
        assert.deepEqual(ajaxRequests, ['/notifications-count']);
    });

    test('обрыв в фоне переподключается через пять секунд', (t) => {
        const {page, realtime} = startRealtime(t, new Map(), DESKTOP);

        realtime.start(WS_URL);
        page.hide();
        sockets()[0].fireClose();

        t.mock.timers.tick(RECONNECT_DELAY - 1);
        assert.equal(sockets().length, 1);

        t.mock.timers.tick(1);
        assert.equal(sockets().length, 2);
    });

    test('возврат при живом соединении нового не создаёт', (t) => {
        const {page, realtime} = startRealtime(t, new Map(), DESKTOP);

        realtime.start(WS_URL);
        page.hide();
        page.show();
        page.show();

        assert.equal(sockets().length, 1);
    });

    test('возврат при отложенном переподключении подключает сразу и один раз', (t) => {
        const {page, realtime} = startRealtime(t, new Map(), DESKTOP);

        realtime.start(WS_URL);
        sockets()[0].fireClose();
        t.mock.timers.tick(1000);

        page.hide();
        page.show();
        assert.equal(sockets().length, 2, 'без пяти секунд задержки');

        page.show();
        t.mock.timers.tick(RECONNECT_DELAY);
        assert.equal(sockets().length, 2, 'отменённый таймер больше не сработает');
    });

    test('вкладка загружена скрытой: подключается сразу, счётчик не перезапрашивается', (t) => {
        const counter = {length: 1};
        const {page, realtime, ajaxRequests} =
            startRealtime(t, new Map([['#main_events_count', counter]]), DESKTOP);

        page.hide();
        realtime.start(WS_URL);
        assert.equal(sockets().length, 1, 'фоновая вкладка получает обновления с загрузки');

        sockets()[0].fireOpen();
        t.mock.timers.tick(EVENTS_COUNT_DELAY);
        assert.deepEqual(ajaxRequests, [], 'счётчик только что отдала страница, кадры events-refresh доходят');
    });
});

describe('определение платформы', () => {
    const ANDROID_CHROME = 'Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) ' +
        'Chrome/130.0.0.0 Mobile Safari/537.36';
    const WINDOWS_CHROME = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) ' +
        'Chrome/130.0.0.0 Safari/537.36';

    // [название, userAgent, maxTouchPoints, сенсорный экран без мыши, ожидание: мобильная]
    // в мобильных строках, кроме Android в режиме «полная версия», медиа-запрос отвечает «мышь есть»:
    // платформу выдаёт одна только подпись navigator (у iPad — касание), так каждая строка зависит
    // от своего правила распознавания
    const cases = [
        ['iPhone Safari', PHONE.navigator.userAgent, 5, false, true],
        ['iPad с подписью macOS', MAC_SAFARI, 5, false, true],
        ['Android Chrome', ANDROID_CHROME, 5, false, true],
        ['Android Firefox', 'Mozilla/5.0 (Android 15; Mobile; rv:135.0) Gecko/135.0 Firefox/135.0', 5, false, true],
        // подпись Linux, как у десктопа: остаётся только сенсорный экран без мыши
        ['Android Chrome в режиме «полная версия»',
            'Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36',
            5, true, true],
        ['KaiOS', 'Mozilla/5.0 (Mobile; rv:48.0) Gecko/48.0 Firefox/48.0 KAIOS/2.5.3.2', 2, false, true],
        ['macOS Safari', MAC_SAFARI, 0, false, false],
        ['Windows Chrome', WINDOWS_CHROME, 0, false, false],
        ['Linux Firefox', 'Mozilla/5.0 (X11; Linux x86_64; rv:135.0) Gecko/20100101 Firefox/135.0', 0, false, false],
        // сенсорный экран сам по себе не делает платформу мобильной: основное указательное устройство — мышь
        ['Windows с сенсорным экраном и мышью', WINDOWS_CHROME, 10, false, false]
    ];

    // мобильная страница, открытая скрытой, ждёт показа; десктопная подключается сразу
    for (const [name, userAgent, maxTouchPoints, coarsePointer, mobile] of cases) {
        test(`${name}: ${mobile ? 'мобильная' : 'десктоп'}`, (t) => {
            const {page, realtime} = startRealtime(t, new Map(), platformOf(userAgent, maxTouchPoints, coarsePointer));

            page.hide();
            realtime.start(WS_URL);

            assert.equal(sockets().length, mobile ? 0 : 1);
        });
    }
});
