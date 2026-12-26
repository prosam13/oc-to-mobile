/**
 * Экспорт сессии (blob-download) в Android WebView.
 *
 * Веб-UI opencode экспортирует сессию через blob:
 * URL.createObjectURL(blob) + временный <a download> + click().
 * В Android WebView такой download просто теряется (нет DownloadListener
 * для blob), хотя UI честно показывает «сохранено в файл».
 *
 * Здесь перехватываем blob по созданному url, забираем байты и отдаём
 * в Java-мост OCMobile.saveExportedFile — там пользователь сам выберет
 * место через системный диалог ACTION_CREATE_DOCUMENT.
 */
(function () {
  if (window.__ocmExportFix) {
    return;
  }
  window.__ocmExportFix = true;

  function log(msg) {
    try {
      if (window.OCMobile && window.OCMobile.log) {
        window.OCMobile.log('exportfix: ' + msg);
      }
    } catch (e) {
      /* моста нет — молчим */
    }
  }

  if (!window.OCMobile) {
    log('нет моста OCMobile, перехват экспорта не активен');
    return;
  }

  // url -> Blob, чтобы достать байты по href якоря в момент клика.
  var blobs = new Map();

  function saveBlob(blob, filename) {
    try {
      var reader = new FileReader();
      reader.onload = function () {
        try {
          var dataUrl = String(reader.result || '');
          var comma = dataUrl.indexOf(',');
          var b64 = comma >= 0 ? dataUrl.slice(comma + 1) : dataUrl;
          window.OCMobile.saveExportedFile(
            filename || 'session-export.md',
            blob.type || 'text/markdown',
            b64
          );
        } catch (e) {
          log('передача в мост не удалась: ' + e);
        }
      };
      reader.onerror = function () {
        log('FileReader не прочитал blob');
      };
      reader.readAsDataURL(blob);
    } catch (e) {
      log('saveBlob не удался: ' + e);
    }
  }

  function takeBlob(href) {
    if (!href || blobs.get(href) == null) {
      return null;
    }
    var blob = blobs.get(href);
    blobs.delete(href);
    return blob;
  }

  // Запоминаем каждый созданный blob-url: оригинал вызываем как есть.
  try {
    var nativeCreateObjectURL = URL.createObjectURL.bind(URL);
    URL.createObjectURL = function (obj) {
      var url = nativeCreateObjectURL(obj);
      try {
        if (obj instanceof Blob) {
          blobs.set(url, obj);
        }
      } catch (e) {
        /* запоминание не критично */
      }
      return url;
    };
  } catch (e) {
    log('не удалось обернуть URL.createObjectURL: ' + e);
  }

  // Клик пользователя по якорю с blob-download: перехватываем в capture,
  // чтобы штатная загрузка в WebView не успела стартовать и потеряться.
  document.addEventListener('click', function (ev) {
    try {
      var target = ev.target;
      var a = target && typeof target.closest === 'function'
        ? target.closest('a')
        : null;
      if (!a) return;
      var href = a.getAttribute('href') || a.href || '';
      if (href.indexOf('blob:') !== 0) return;
      var blob = takeBlob(href);
      if (!blob) return;
      ev.preventDefault();
      ev.stopPropagation();
      saveBlob(blob, a.getAttribute('download'));
    } catch (e) {
      log('capture-click не удался: ' + e);
    }
  }, true);

  // Программный клик (якорь может быть detached, capture его не увидит).
  try {
    var nativeAnchorClick = HTMLAnchorElement.prototype.click;
    HTMLAnchorElement.prototype.click = function () {
      try {
        var href = this.getAttribute('href') || this.href || '';
        if (href.indexOf('blob:') === 0) {
          var blob = takeBlob(href);
          if (blob) {
            saveBlob(blob, this.getAttribute('download'));
            return; // оригинал не вызываем: download в WebView потеряется
          }
        }
      } catch (e) {
        log('патч anchor.click не удался: ' + e);
      }
      return nativeAnchorClick.call(this);
    };
  } catch (e) {
    log('не удалось пропатчить HTMLAnchorElement.prototype.click: ' + e);
  }

  log('перехват blob-экспорта готов');
})();
