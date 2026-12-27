(() => {
  const $ = (id) => document.getElementById(id);
  let token = null;
  let slides = [];

  function render(index) {
    if (!slides.length) return;
    const s = slides[index] || {};
    $('slide-title').textContent = s.title || '';
    $('slide-text').textContent = s.text || '';
    const img = $('slide-img');
    if (s.image) {
      img.src = s.image;
      img.hidden = false;
    } else {
      img.removeAttribute('src');
      img.hidden = true;
    }
    $('counter').textContent = `${index + 1} / ${slides.length}`;
  }

  async function nav(body) {
    if (!token) return;
    await fetch('/api/nav', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-Token': token },
      body: JSON.stringify(body),
    }).catch(() => {});
  }

  function updateState(st) {
    render(st.index);
    const connected = st.remotes > 0;
    $('qr-panel').classList.toggle('hidden', connected);
    $('presence').textContent = connected
      ? `Пульт подключён (${st.remotes})`
      : 'Пульт не подключён';
    $('presence').classList.toggle('ok', connected);
    $('presence').classList.toggle('muted', !connected);
  }

  async function init() {
    const [cfg, list] = await Promise.all([
      fetch('/api/config').then((r) => r.json()),
      fetch('/api/slides').then((r) => r.json()),
    ]);
    token = cfg.token;
    slides = list;
    $('qr').src = '/api/qr';
    $('qr-url').textContent = cfg.remoteUrl;
    if (!token) $('qr-url').textContent += ' (клавиатура доступна только на самой доске)';

    const es = new EventSource('/events?role=board');
    es.addEventListener('state', (e) => updateState(JSON.parse(e.data)));
    es.onerror = () => { $('presence').textContent = 'Нет связи с сервером…'; };

    render(0);
  }

  document.addEventListener('keydown', (e) => {
    if (['ArrowRight', 'ArrowDown', 'PageDown', ' '].includes(e.key)) { e.preventDefault(); nav({ dir: 1 }); }
    else if (['ArrowLeft', 'ArrowUp', 'PageUp'].includes(e.key)) { e.preventDefault(); nav({ dir: -1 }); }
    else if (e.key === 'Home') nav({ index: 0 });
    else if (e.key === 'End') nav({ index: slides.length - 1 });
    else if (e.key === 'f' || e.key === 'F') toggleFs();
  });

  function toggleFs() {
    if (!document.fullscreenElement) document.documentElement.requestFullscreen?.();
    else document.exitFullscreen?.();
  }
  $('fs').addEventListener('click', toggleFs);

  init();
})();
