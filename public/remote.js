(() => {
  const $ = (id) => document.getElementById(id);
  const params = new URLSearchParams(location.search);
  const token = params.get('t');

  let total = 0;
  let index = 0;
  let wantAwake = true;
  let wakeLock = null;

  if (!token) {
    $('conn').textContent = 'Нет кода доступа. Отсканируйте QR-код на доске.';
    $('conn').classList.add('bad');
    $('prev').disabled = $('next').disabled = true;
  }

  // ---------- Связь с доской ----------
  function setConn(ok, text) {
    $('conn').textContent = text;
    $('conn').classList.toggle('ok', ok);
    $('conn').classList.toggle('bad', !ok);
  }

  function renderState(st) {
    index = st.index;
    total = st.total;
    $('counter').textContent = total ? `${index + 1} / ${total}` : '— / —';
    $('prev').disabled = index <= 0;
    $('next').disabled = index >= total - 1;
    setConn(true, st.boards > 0 ? 'Доска на связи' : 'Доска не открыта');
  }

  function connect() {
    if (!token) return;
    const es = new EventSource(`/events?role=remote&t=${encodeURIComponent(token)}`);
    es.addEventListener('state', (e) => renderState(JSON.parse(e.data)));
    es.onerror = () => setConn(false, 'Нет связи, переподключение…');
  }

  async function nav(dir) {
    if (!token) return;
    if (navigator.vibrate) navigator.vibrate(25);
    try {
      const res = await fetch('/api/nav', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'X-Token': token },
        body: JSON.stringify({ dir }),
      });
      if (!res.ok) throw new Error(res.status);
      renderState(await res.json());
    } catch (e) {
      setConn(false, 'Команда не отправлена, проверьте Wi-Fi');
    }
  }

  // ---------- Удержание экрана ----------
  const video = $('keepalive');

  async function startVideo() {
    try {
      await video.play();
      return true;
    } catch (e) {
      return false;
    }
  }

  async function requestWakeLock() {
    if (!('wakeLock' in navigator) || !window.isSecureContext) return false;
    try {
      wakeLock = await navigator.wakeLock.request('screen');
      wakeLock.addEventListener('release', () => { wakeLock = null; updateKeepButton(); });
      return true;
    } catch (e) {
      return false;
    }
  }

  async function enableKeepAwake() {
    wantAwake = true;
    await startVideo();
    await requestWakeLock();
    updateKeepButton();
  }

  function disableKeepAwake() {
    wantAwake = false;
    video.pause();
    wakeLock?.release?.();
    wakeLock = null;
    updateKeepButton();
  }

  function updateKeepButton() {
    const on = wantAwake && (!video.paused || wakeLock);
    $('keep').textContent = wantAwake ? 'Экран: не гаснет' : 'Экран: обычный';
    $('keep').classList.toggle('on', wantAwake);
    $('keep').classList.toggle('warn', wantAwake && !on);
  }

  $('keep').addEventListener('click', () => (wantAwake ? disableKeepAwake() : enableKeepAwake()));

  // Возвращаем экран «не гаснуть» после сворачивания приложения
  document.addEventListener('visibilitychange', () => {
    if (document.visibilityState === 'visible' && wantAwake) enableKeepAwake();
  });

  // Видео в браузерах запускается только после касания пользователя
  let firstTouch = true;
  document.addEventListener('pointerdown', () => {
    if (firstTouch && wantAwake) { firstTouch = false; enableKeepAwake(); }
  });

  // ---------- Кнопки ----------
  $('prev').addEventListener('pointerdown', (e) => { e.preventDefault(); nav(-1); });
  $('next').addEventListener('pointerdown', (e) => { e.preventDefault(); nav(1); });

  // Если открыто не по https, Wake Lock API недоступен — объясняем пользователю
  if (!window.isSecureContext) {
    $('notice').hidden = false;
    $('notice').textContent =
      'Экран удерживается видео-методом. Для надёжности держите приложение на переднем плане и не блокируйте телефон вручную.';
  }

  updateKeepButton();
  connect();
})();
