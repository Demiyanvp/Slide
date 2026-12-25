// Точка входа для WebView режима презентации (PowerPoint .pptx).
// Собирается в android/board/assets/pptx/pptx.js. Библиотека pptx-preview — ISC, см. README.
import { init } from 'pptx-preview';

var viewer = null;
var count = 0;

function bridge(name, value) {
  try {
    if (window.SlideBridge && typeof window.SlideBridge[name] === 'function') {
      window.SlideBridge[name](value);
    }
  } catch (e) {
    // Мост недоступен (например, открыто в обычном браузере): ничего не делаем.
  }
}

// Открывает презентацию по адресу (в приложении это адрес, который отдаёт Android).
// Сообщает Android число слайдов через SlideBridge.ready(n) или ошибку через SlideBridge.error(text).
window.slideOpen = function (url) {
  var stage = document.getElementById('stage');
  stage.innerHTML = '';
  var width = Math.max(320, window.innerWidth);
  var height = Math.max(240, window.innerHeight);

  return fetch(url)
    .then(function (response) {
      if (!response.ok) throw new Error('не удалось прочитать файл (' + response.status + ')');
      return response.arrayBuffer();
    })
    .then(function (buffer) {
      // mode: 'slide' — показываем по одному слайду, без прокрутки.
      viewer = init(stage, { width: width, height: height, mode: 'slide' });
      return viewer.load(buffer);
    })
    .then(function (pptx) {
      count = pptx.slides.length;
      if (count < 1) throw new Error('в файле нет слайдов');
      bridge('ready', count);
    })
    .catch(function (e) {
      bridge('error', String((e && e.message) || e));
    });
};

// Показывает слайд с номером i (с нуля). Номер ограничивается диапазоном.
window.slideGo = function (i) {
  if (!viewer || count < 1) return;
  var n = Math.max(0, Math.min(count - 1, i | 0));
  viewer.renderSingleSlide(n);
};

window.slideCount = function () {
  return count;
};

window.addEventListener('error', function (ev) {
  bridge('error', String(ev && ev.message ? ev.message : 'ошибка страницы'));
});
