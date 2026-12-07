// Keep the whole calculator visible and proportional while the floating panel is resized.
//
// The design canvas is BASE_W x BASE_H CSS px (the size the keypad was tuned for). We pick a
// single scale from the limiting axis and grow the canvas on the other axis, then let the
// transform in style.css scale everything down/up. That way the key grid always has its full
// vertical share and labels/keys never clip, whichever way the panel is stretched.
(() => {
  const BASE_W = 360;
  const BASE_H = 460;

  function fit() {
    const app = document.getElementById('app');
    if (!app) return;
    const rawW = window.innerWidth || document.documentElement.clientWidth || 0;
    const rawH = window.innerHeight || document.documentElement.clientHeight || 0;
    const vw = rawW > 1 ? rawW : BASE_W;
    const vh = rawH > 1 ? rawH : BASE_H;
    const scale = Math.min(vw / BASE_W, vh / BASE_H) || 1;
    document.documentElement.style.setProperty('--ui-scale', String(scale));
    app.style.width = (vw / scale) + 'px';
    app.style.height = (vh / scale) + 'px';
  }

  fit();
  window.addEventListener('resize', fit);
  window.addEventListener('orientationchange', fit);
  if (window.visualViewport) window.visualViewport.addEventListener('resize', fit);
})();
