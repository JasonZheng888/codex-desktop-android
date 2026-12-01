(() => {
  'use strict';

  if (window !== window.top || location.protocol !== 'app:' ||
      location.hostname !== '-' || location.pathname !== '/index.html') return null;

  const key = '__codexXiaomi18FoldNavigation';
  if (globalThis[key]) return globalThis[key].status();

  const root = document.documentElement;
  const controller = new AbortController();
  const signal = controller.signal;
  const profile = 'data-codex-fold-navigation';
  const frameSelector = '[data-app-shell-frame]';
  const sidebar = '#app-shell-sidebar';
  const list = '[data-sidebar-navigation-root]';
  const rail = '[data-app-navigation-rail]';
  const appMenu = '[data-radix-menubar-content][role="menu"]';
  const menuSelector = '.h-toolbar-sm [data-app-shell-sidebar-trigger][aria-controls="app-shell-sidebar"][aria-expanded]';
  const media = {
    titlebar: 'data-codex-fold-titlebar',
    menu: 'data-codex-fold-menu-button',
  };
  const markedMenu = `${menuSelector}[${media.menu}]`;
  const sheet = document.createElement('style');
  sheet.textContent = `
    html[${profile}] ${appMenu} {
      inline-size: min(410px, calc(100vw - 28px)) !important;
      max-block-size: min(72vh, var(--radix-menubar-content-available-height, 72vh)) !important;
    }
    html[${profile}] ${appMenu} [role^="menuitem"] {
      min-block-size: 48px;
      padding-block: 9px;
      font-size: 18px !important;
      line-height: 1.35;
    }
    html[${profile}] ${appMenu} [role^="menuitem"] :is(span, kbd) {
      font-size: inherit;
    }
    html[${profile}] ${frameSelector} {
      --height-toolbar-sm: 68px !important;
    }
    html[${profile}] [${media.titlebar}] { min-block-size: 68px !important; }
    html[${profile}] [${media.titlebar}] > :has([${media.menu}]) {
      display: flex;
      align-items: center;
    }
    html[${profile}] :is(${markedMenu}, [${media.titlebar}] button[role="menuitem"], [${media.titlebar}] [data-control-group] button) {
      min-block-size: 52px !important;
      min-inline-size: 52px !important;
    }
    html[${profile}] [${media.titlebar}] > [role="menubar"] {
      margin-inline-start: 16px;
      padding-inline-start: 14px;
      border-inline-start: 1px solid color-mix(in srgb, currentColor 17%, transparent);
    }
    html[${profile}] [${media.titlebar}] button[role="menuitem"] {
      min-inline-size: 80px !important;
      padding-inline: 14px !important;
      font-size: 18px !important;
      line-height: 1.2;
    }
    html[${profile}] [${media.titlebar}] button[role="menuitem"] span {
      font-size: inherit !important;
    }
    html[${profile}] ${markedMenu} {
      display: inline-flex !important;
      flex-direction: row !important;
      align-items: center !important;
      justify-content: center !important;
      inline-size: 52px !important;
      margin-inline-start: 61px !important;
      padding-inline: 0 !important;
    }
    html[${profile}] ${markedMenu} > :is(span, div):has(svg) {
      display: flex !important;
      align-items: center;
      justify-content: center;
      inline-size: 26px !important;
      flex: 0 0 26px !important;
    }
    html[${profile}] ${markedMenu} svg { inline-size: 26px !important; block-size: 26px !important; }
    html[${profile}] ${sidebar} ${rail} {
      /* Keep the footer buttons clear of the inner display's 142px rounded corner. */
      padding-block-end: 70px !important;
    }
    html[${profile}] ${sidebar} ${rail} button {
      min-inline-size: 40px !important;
      min-block-size: 40px !important;
    }
    html[${profile}] ${sidebar} ${rail} > div:last-child { min-inline-size: 40px; }
    html[${profile}] ${sidebar} ${rail} button[data-sidebar-destination] svg {
      inline-size: 22px !important;
      block-size: 22px !important;
    }
    html[${profile}] ${sidebar} ${list} {
      --text-xs: 18px;
      --text-sm: 18px;
      --text-base: 18px;
      --control-font-size-lg: 18px;
    }
  `;

  let parts = {};
  let frame = 0;
  const innerScreen = () => [1672, 2364].some(width =>
    Math.abs(width - Math.round(window.innerWidth * window.devicePixelRatio)) <= 12);

  function clearPresentation() {
    root.removeAttribute(profile);
    parts.titlebar?.removeAttribute(media.titlebar);
    parts.menu?.removeAttribute(media.menu);
    parts = {};
  }
  function sync() {
    frame = 0;
    if (!innerScreen()) {
      if (root.hasAttribute(profile)) clearPresentation();
      return;
    }
    const menu = document.querySelector(menuSelector);
    const titlebar = menu?.closest('.h-toolbar-sm');
    const shell = titlebar?.closest(frameSelector);
    const sidebarRoot = shell?.querySelector(sidebar);
    const nativeRail = sidebarRoot?.querySelector(rail);
    const nativeList = sidebarRoot?.querySelector(list);
    if (!menu || !nativeRail || !nativeList) {
      if (root.hasAttribute(profile)) clearPresentation();
      return;
    }
    if (parts.menu !== menu || parts.nativeList !== nativeList || parts.nativeRail !== nativeRail) {
      clearPresentation();
      parts = { menu, titlebar, nativeRail, nativeList };
      titlebar.setAttribute(media.titlebar, '');
      menu.setAttribute(media.menu, '');
      root.setAttribute(profile, 'inner');
    }
  }
  function schedule() {
    if (!frame) frame = requestAnimationFrame(sync);
  }
  function status() {
    const bounds = parts.menu?.getBoundingClientRect();
    return {
      surface: root.getAttribute(profile),
      sidebar: parts.menu?.getAttribute('aria-expanded') === 'true',
      nativeActions: parts.nativeRail?.querySelectorAll('[data-sidebar-destination]').length ?? 0,
      menu: bounds ? { width: Math.round(bounds.width), height: Math.round(bounds.height) } : null,
    };
  }

  window.addEventListener('resize', schedule, { signal });
  const observer = new MutationObserver(changes => {
    if (!innerScreen()) return;
    if (!parts.menu?.isConnected || !parts.nativeList?.isConnected || !parts.nativeRail?.isConnected ||
        changes.some(change => change.target === parts.menu)) schedule();
  });
  observer.observe(document, { childList: true, subtree: true, attributes: true, attributeFilter: ['aria-expanded'] });
  (document.head || root).append(sheet);
  globalThis[key] = {
    status,
    dispose() {
      observer.disconnect();
      controller.abort();
      if (frame) cancelAnimationFrame(frame);
      clearPresentation();
      sheet.remove();
      delete globalThis[key];
    },
  };
  sync();
  return status();
})();
