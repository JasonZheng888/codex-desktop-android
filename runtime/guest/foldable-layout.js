// Sidebar state handling adapted from JasonZheng888's PR #12.
// Android supplies physical folding capability and window insets.
(() => {
  'use strict';

  if (window !== window.top || location.href !== 'app://-/index.html') return;
  const key = '__codexFoldableLayout';
  if (globalThis[key]) return;

  const selector = '[data-app-shell-sidebar-trigger][aria-controls="app-shell-sidebar"][aria-expanded]';
  const preferenceKey = 'codex.android.foldable.sidebar.v1';
  const attribute = 'data-codex-foldable-layout';
  const compact = window.matchMedia('(max-width: 950px)');
  const controller = new AbortController();
  const sheet = document.createElement('style');
  sheet.textContent = `
    html[${attribute}] ${selector} {
      margin-inline-start: var(--codex-foldable-left-inset, 0px) !important;
      min-inline-size: 44px !important;
      min-block-size: 40px !important;
    }
    html[${attribute}] #app-shell-sidebar [data-app-navigation-rail] {
      padding-block-end: max(8px, var(--codex-foldable-bottom-inset, 0px)) !important;
    }
    html[${attribute}] #app-shell-sidebar [data-app-navigation-rail] button {
      min-inline-size: 40px !important;
      min-block-size: 40px !important;
    }
  `;
  const choices = {};
  try {
    const saved = JSON.parse(localStorage.getItem(preferenceKey));
    for (const mode of ['compact', 'expanded']) {
      if (typeof saved?.[mode] === 'boolean') choices[mode] = saved[mode];
    }
  } catch { }

  let profile = null;
  let appliedMode = null;
  let previousButton = null;
  let frame = 0;
  let active = false;
  const mode = () => compact.matches ? 'compact' : 'expanded';

  function button() {
    return [...document.querySelectorAll(selector)].find(element =>
      element.getClientRects().length && !element.disabled &&
      !element.closest('[inert], [aria-hidden="true"]'));
  }

  function remember(surface, expanded) {
    if (choices[surface] === expanded) return;
    choices[surface] = expanded;
    try { localStorage.setItem(preferenceKey, JSON.stringify(choices)); } catch { }
  }

  function sync() {
    frame = 0;
    const root = document.documentElement;
    if (!root || !profile) return;
    if (!sheet.isConnected) (document.head || root).append(sheet);
    root.setAttribute(attribute, mode());
    const ratio = window.devicePixelRatio || 1;
    const left = Math.min(window.innerWidth / 4, Math.max(0, profile.insets?.left || 0) / ratio);
    const bottom = Math.min(window.innerHeight / 4, Math.max(0, profile.insets?.bottom || 0) / ratio);
    root.style.setProperty('--codex-foldable-left-inset', left + 'px');
    root.style.setProperty('--codex-foldable-bottom-inset', bottom + 'px');

    const trigger = button();
    if (!trigger) return;
    const next = mode();
    if (appliedMode === next && previousButton === trigger) return;
    const expanded = trigger.getAttribute('aria-expanded') === 'true';
    if (appliedMode === null && choices.expanded === undefined) remember('expanded', expanded);
    appliedMode = next;
    previousButton = trigger;
    if (expanded !== (choices[next] ?? (next === 'expanded'))) trigger.click();
  }

  function schedule() {
    if (!frame && active) frame = requestAnimationFrame(sync);
  }

  const observer = new MutationObserver(changes => {
    if (appliedMode === mode() && changes.some(change =>
      change.attributeName === 'aria-expanded' && change.target === previousButton)) {
      remember(appliedMode, previousButton.getAttribute('aria-expanded') === 'true');
    }
    if (!previousButton?.isConnected) schedule();
  });

  globalThis[key] = {
    update(next) {
      if (next?.foldable !== true) return;
      profile = next;
      if (!active) {
        active = true;
        observer.observe(document, {
          childList: true, subtree: true, attributes: true,
          attributeFilter: ['aria-expanded'],
        });
        compact.addEventListener('change', schedule, { signal: controller.signal });
        window.addEventListener('resize', schedule, { signal: controller.signal });
      }
      schedule();
    },
    dispose() {
      active = false;
      observer.disconnect();
      controller.abort();
      if (frame) cancelAnimationFrame(frame);
      const root = document.documentElement;
      root?.removeAttribute(attribute);
      root?.style.removeProperty('--codex-foldable-left-inset');
      root?.style.removeProperty('--codex-foldable-bottom-inset');
      sheet.remove();
      delete globalThis[key];
    },
  };
})();
