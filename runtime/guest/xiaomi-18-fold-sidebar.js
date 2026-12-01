(() => {
  'use strict';

  if (window !== window.top || location.protocol !== 'app:' ||
      location.hostname !== '-' || location.pathname !== '/index.html') {
    return null;
  }

  const key = '__codexXiaomi18FoldSidebar';
  const existing = globalThis[key];
  if (existing) return existing.status();

  // Both surfaces use the upstream v85 scale factor of 1.5. The active
  // 1168 px cover and 1672 px inner display are about 779 and 1115 CSS px.
  const compact = window.matchMedia('(max-width: 950px)');
  const selector = '[data-app-shell-sidebar-trigger][aria-controls="app-shell-sidebar"][aria-expanded]';
  const modeAttribute = 'data-codex-xiaomi-fold-sidebar';
  const preferenceKey = 'codex.android.xiaomi18fold.sidebar.v1';
  const choices = {};
  try {
    const saved = JSON.parse(localStorage.getItem(preferenceKey));
    for (const mode of ['cover', 'inner']) {
      if (typeof saved?.[mode] === 'boolean') choices[mode] = saved[mode];
    }
  } catch {
    // An unavailable preference store still supports switching in this session.
  }
  const surface = () => compact.matches ? 'cover' : 'inner';
  const controller = new AbortController();
  const sheet = document.createElement('style');
  // The desktop title bar is too short to clear a corner just by moving the
  // button down. Shift its actual layout box so neighboring controls move too.
  sheet.textContent = `
    html[${modeAttribute}="inner"] ${selector} {
      margin-inline-start: 96px !important;
    }
    html[${modeAttribute}="cover"] ${selector} {
      margin-inline-start: 20px !important;
    }
    html[${modeAttribute}] ${selector} {
      min-inline-size: 44px !important;
      min-block-size: 32px !important;
    }
  `;
  let appliedSurface = null;
  let frame = 0;

  function button() {
    return [...document.querySelectorAll(selector)].find(element =>
      element.getClientRects().length && !element.disabled &&
      !element.closest('[inert], [aria-hidden="true"]'));
  }

  function remember(mode, expanded) {
    if (choices[mode] === expanded) return;
    choices[mode] = expanded;
    try { localStorage.setItem(preferenceKey, JSON.stringify(choices)); } catch { }
  }

  function sync() {
    frame = 0;
    const root = document.documentElement;
    if (!root) return;
    if (!sheet.isConnected) (document.head || root).append(sheet);
    const next = surface();
    if (root.getAttribute(modeAttribute) !== next) root.setAttribute(modeAttribute, next);
    const trigger = button();
    if (!trigger) return;
    const expanded = trigger.getAttribute('aria-expanded') === 'true';

    if (appliedSurface === next) return;

    // Preserve the former native preference on first installation, then keep
    // each screen's choice separately. The cover starts in compact mode.
    if (appliedSurface !== null) remember(appliedSurface, expanded);
    else if (choices.inner === undefined) remember('inner', expanded);
    appliedSurface = next;
    if (expanded !== (choices[next] ?? (next === 'inner'))) trigger.click();
  }

  function schedule() {
    if (!frame && appliedSurface !== surface()) frame = requestAnimationFrame(sync);
  }

  function status() {
    const trigger = button();
    const bounds = trigger?.getBoundingClientRect();
    return {
      surface: surface(),
      appliedSurface,
      viewportWidth: window.innerWidth,
      displayScale: window.devicePixelRatio,
      expanded: trigger ? trigger.getAttribute('aria-expanded') === 'true' : null,
      button: bounds ? {
        x: Math.round(bounds.x), y: Math.round(bounds.y),
        width: Math.round(bounds.width), height: Math.round(bounds.height),
      } : null,
    };
  }

  const observer = new MutationObserver(changes => {
    // The existing control exposes choices made by touch or keyboard alike.
    const next = surface();
    if (appliedSurface === next && changes.some(change =>
      change.attributeName === 'aria-expanded' && change.target.matches(selector))) {
      const trigger = button();
      if (trigger) remember(next, trigger.getAttribute('aria-expanded') === 'true');
    }
    schedule();
  });
  observer.observe(document, {
    childList: true, subtree: true, attributes: true,
    attributeFilter: ['aria-expanded', 'aria-hidden', 'hidden', 'inert'],
  });
  compact.addEventListener('change', schedule, { signal: controller.signal });
  window.addEventListener('resize', schedule, { signal: controller.signal });
  globalThis[key] = {
    status,
    dispose() {
      observer.disconnect();
      controller.abort();
      if (frame) cancelAnimationFrame(frame);
      document.documentElement?.removeAttribute(modeAttribute);
      sheet.remove();
      delete globalThis[key];
    },
  };
  sync();
  return status();
})();
