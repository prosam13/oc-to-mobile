/**
 * Уведомления веб-UI opencode в Android WebView.
 *
 * Веб-UI отправляет уведомления через стандартный Web Notification API
 * (`new Notification(title, {body})`, см. host-apis-*.js → platform.notify).
 * В Android WebView этого API нет (embedder обязан реализовать его сам),
 * поэтому UI молча выходил на проверке `'Notification' in window` и никаких
 * уведомлений не показывал ни при завершении ответа агента, ни при запросах
 * разрешения без своих кнопок.
 *
 * Здесь — минимальная, но честная реализация интерфейса: конструктор,
 * permission/requestPermission, close(), onclick/onclose, плюс мост в Java
 * (OCMobile.notifyMessage / cancelMessage). По тапу на системное уведомление
 * MainActivity вызывает window.__ocmNotifyClick(id), и UI получает свой
 * обработчик клика — тот самый, что переводит на нужную сессию.
 */
(function () {
  if (window.__ocmNotifyShim) {
    return;
  }
  window.__ocmNotifyShim = true;

  function log(msg) {
    try {
      if (window.OCMobile && window.OCMobile.log) {
        window.OCMobile.log('notify: ' + msg);
      }
    } catch (e) {
      /* моста нет — молчим */
    }
  }

  if (!window.OCMobile) {
    log('нет моста OCMobile, шим не активен');
    return;
  }

  /*
   * Фокус окна. В Android WebView у документа нет настоящего «окно активно»:
   * document.hasFocus() может оставаться true даже когда приложение свёрнуто.
   * Веб-UI opencode строит на нём решение «показывать ли уведомление»
   * (coordinator.system вызывает колбэк только при !document.hasFocus()),
   * поэтому привязываем фокус к реальному состоянию приложения.
   */
  try {
    var nativeHasFocus = document.hasFocus ? document.hasFocus.bind(document) : null;
    Object.defineProperty(document, 'hasFocus', {
      configurable: true,
      writable: true,
      value: function () {
        var appVisible;
        try {
          appVisible = window.OCMobile.isForeground();
        } catch (e) {
          return nativeHasFocus ? nativeHasFocus() : false;
        }
        return appVisible && document.visibilityState === 'visible';
      }
    });
  } catch (e) {
    log('не удалось подменить document.hasFocus: ' + e);
  }

  var hadNative = 'Notification' in window;
  var seq = 0;
  var live = {};
  var order = [];
  var MAX_LIVE = 32;

  function remember(id, obj) {
    live[id] = obj;
    order.push(id);
    while (order.length > MAX_LIVE) {
      var old = order.shift();
      if (old) {
        delete live[old];
      }
    }
  }

  function NativeNotification(title, options) {
    if (!(this instanceof NativeNotification)) {
      return new NativeNotification(title, options);
    }
    var opts = options || {};
    var id = 'ocn-' + (++seq) + '-' + Date.now();
    this.title = title == null ? '' : String(title);
    this.body = opts.body == null ? '' : String(opts.body);
    this.tag = opts.tag == null ? '' : String(opts.tag);
    this.icon = opts.icon == null ? '' : String(opts.icon);
    this.data = opts.data;
    this.onclick = null;
    this.onclose = null;
    this.onerror = null;
    this.onshow = null;
    this.__id = id;
    this.__closed = false;
    remember(id, this);

    // Веб-UI не умеет определить фокус окна в WebView (document.hasFocus() всегда false),
    // поэтому решает он только по видимости; активность спрашиваем у приложения.
    var appVisible = false;
    try {
      appVisible = window.OCMobile.isForeground();
    } catch (e) {
      appVisible = false;
    }
    if (appVisible && document.visibilityState === 'visible') {
      this.__suppressed = true;
      log('suppressed ' + id + ' «' + this.title + '» (fg=' + appVisible + ', vis=' + document.visibilityState + ')');
      return;
    }

    try {
      window.OCMobile.notifyMessage(id, this.title, this.body);
      log('show ' + id + ' «' + this.title + '» (fg=' + appVisible + ', vis=' + document.visibilityState + ')');
    } catch (e) {
      log('show failed: ' + e);
    }
  }

  NativeNotification.prototype.close = function () {
    if (this.__closed) {
      return;
    }
    this.__closed = true;
    if (live[this.__id]) {
      delete live[this.__id];
    }
    try {
      window.OCMobile.cancelMessage(this.__id);
    } catch (e) {
      /* игнорируем */
    }
    if (typeof this.onclose === 'function') {
      try {
        this.onclose({ type: 'close', target: this });
      } catch (e) {
        log('onclose: ' + e);
      }
    }
  };

  NativeNotification.prototype.addEventListener = function (type, fn) {
    if (type === 'click') {
      this.onclick = fn;
    } else if (type === 'close') {
      this.onclose = fn;
    } else if (type === 'error') {
      this.onerror = fn;
    } else if (type === 'show') {
      this.onshow = fn;
    }
  };

  NativeNotification.prototype.removeEventListener = function (type) {
    if (type === 'click') {
      this.onclick = null;
    } else if (type === 'close') {
      this.onclose = null;
    } else if (type === 'error') {
      this.onerror = null;
    } else if (type === 'show') {
      this.onshow = null;
    }
  };

  NativeNotification.prototype.dispatchEvent = function (ev) {
    var type = ev && ev.type;
    var fn = type === 'click' ? this.onclick : type === 'close' ? this.onclose : null;
    if (typeof fn === 'function') {
      try {
        fn.call(this, ev);
      } catch (e) {
        log('dispatch ' + type + ': ' + e);
      }
    }
    return true;
  };

  NativeNotification.permission = 'granted';
  NativeNotification.maxActions = 0;
  NativeNotification.requestPermission = function (cb) {
    if (typeof cb === 'function') {
      try {
        cb('granted');
      } catch (e) {
        /* игнорируем */
      }
    }
    return Promise.resolve('granted');
  };

  window.Notification = NativeNotification;

  /** Тап по системному уведомлению: отдаём клик объекту, который его создал. */
  window.__ocmNotifyClick = function (id) {
    var n = live[id];
    log('click ' + id + (n ? '' : ' (объект уже не жив)'));
    if (!n) {
      return false;
    }
    if (typeof n.onclick === 'function') {
      try {
        n.onclick({ type: 'click', target: n });
      } catch (e) {
        log('onclick: ' + e);
      }
    }
    n.close();
    return true;
  };

  /** Уведомление смахнули в шторке — сообщаем объекту и забываем его. */
  window.__ocmNotifyDismiss = function (id) {
    var n = live[id];
    log('dismiss ' + id + (n ? '' : ' (объект уже не жив)'));
    if (!n) {
      return false;
    }
    n.__closed = true;
    delete live[id];
    if (typeof n.onclose === 'function') {
      try {
        n.onclose({ type: 'close', target: n });
      } catch (e) {
        log('onclose: ' + e);
      }
    }
    return true;
  };

  log('шим готов, родной Notification был: ' + hadNative);
})();
