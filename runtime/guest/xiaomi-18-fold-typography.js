(() => {
  'use strict';

  if (window !== window.top || location.protocol !== 'app:' ||
      location.hostname !== '-' || location.pathname !== '/index.html') {
    return null;
  }

  const key = '__codexXiaomi18FoldTypography';
  const existing = globalThis[key];
  if (existing) return existing.status();

  const attribute = 'data-codex-fold-typography';
  const scope = 'html[' + attribute + ']';
  const input = '[data-codex-composer][contenteditable="true"]';
  const messagingInput = '.messaging-root [data-composer-markdown][contenteditable="true"]';
  const footer = '[data-composer-footer-responsive]';
  const tabsToggle = 'button[data-app-shell-workspace-layout-toggle="main"]';
  const rightPanel = 'aside[data-app-shell-focus-area="right-panel"]';
  const rightStrip = '[data-app-shell-focus-area="right-panel"] [data-app-shell-tab-strip-controller]';
  const newTab = rightPanel + ' [data-new-tab-scroll-root]';
  const addressInput = 'input[data-browser-sidebar-address-input]';
  const addressSurface = `${newTab} [data-menu-overlay-surface]:has(${addressInput})`;
  const controls = ':where(:is(button, [role="button"]):not([data-clear-selector-button]))';
  const iconActions = ':is([data-composer-navigation-target="add-context"], ' +
    '[data-dictation-button], [data-composer-voice-start], button[type="submit"], ' +
    'button[data-testid="send-button"])';
  const message = ':is([data-user-message-bubble], [data-markdown-text-style="assistant-message"], ' +
    '.messaging-root [data-message-id] :is(.message-body, .message-content-presentation))' +
    ':not(#app-shell-sidebar *)';
  const dialog = ':is(dialog[open], [role="alertdialog"], [role="dialog"][aria-modal="true"], ' +
    '[role="dialog"][data-state="open"])';
  const controller = new AbortController();
  const isInner = () => [1672, 2364].some(width =>
    Math.abs(Math.round(window.innerWidth * window.devicePixelRatio) - width) <= 12);
  const sheet = document.createElement('style');
  sheet.textContent = `
    ${scope} {
      --fold-reading-size: 22px;
      --fold-input-size: 18px;
      --fold-label-size: 18px;
      --fold-action-height: 50px;
      --fold-primary-target: 58px;
    }
    ${scope} ${message} {
      --codex-chat-font-size: var(--fold-reading-size) !important;
      --markdown-font-size: var(--fold-reading-size) !important;
      --markdown-line-height: calc(var(--fold-reading-size) * 1.56) !important;
      font-size: var(--fold-reading-size) !important;
      line-height: 1.56 !important;
    }

    ${scope} [data-app-shell-header-toolbar] {
      --text-conversation-title: 18px;
    }
    ${scope} :is(${input}, ${messagingInput}) {
      font-size: var(--fold-input-size) !important;
      line-height: 1.43 !important;
    }
    ${scope} ${input} {
      min-block-size: 1.73em;
    }
    ${scope} :is(${tabsToggle}, button[data-app-shell-workspace-layout-toggle="right-panel"]) {
      min-block-size: 52px !important;
      min-inline-size: 52px !important;
    }
    ${scope} :is(${tabsToggle}, button[data-app-shell-workspace-layout-toggle="right-panel"]) svg {
      block-size: 24px !important;
      inline-size: 24px !important;
    }
    ${scope} [data-app-shell-main-surface]:has(${rightPanel}) {
      --app-shell-header-height: 60px !important;
    }
    ${scope} header[data-app-shell-titlebar]:has(${rightStrip}) {
      --app-shell-header-height: 60px !important;
      --app-shell-titlebar-height: 60px !important;
    }
    ${scope} ${rightStrip} [data-tab-id][data-state],
    ${scope} ${rightStrip} button[role="tab"] {
      min-block-size: 46px;
    }
    ${scope} ${rightStrip} button[role="tab"],
    ${scope} ${rightStrip} button[role="tab"] span {
      font-size: 20px;
      line-height: 1.25;
    }
    ${scope} ${rightStrip} button[role="tab"] > span {
      padding-inline-end: 38px;
    }
    ${scope} ${rightStrip} button[data-app-shell-tab-close-button] {
      min-block-size: 40px;
      min-inline-size: 40px;
    }
    ${scope} ${rightStrip} button[data-app-shell-tab-close-button] svg {
      block-size: 18px;
      inline-size: 18px;
    }
    ${scope} ${addressSurface} {
      --viewer-control-height: 60px !important;
      min-block-size: 60px;
    }
    ${scope} ${newTab} ${addressInput},
    ${scope} ${newTab} section h3 {
      font-size: 21px;
      line-height: 1.3;
    }
    ${scope} ${newTab} section .grid > button.rounded-2xl > div > span {
      font-size: 21px;
      line-height: 1.3;
    }
    ${scope} ${newTab} section .grid > button.rounded-2xl > div {
      min-block-size: 98px;
    }
    ${scope} ${newTab} section button[data-slot="popover-trigger"] {
      min-block-size: 46px;
      min-inline-size: 46px;
    }
    ${scope} :is(${addressSurface}, ${newTab} section) svg {
      block-size: 21px;
      inline-size: 21px;
    }
    ${scope} ${footer} ${controls} {
      min-block-size: var(--fold-action-height) !important;
      min-inline-size: 44px !important;
      font-size: var(--fold-label-size) !important;
      line-height: 1.2 !important;
    }
    ${scope} ${footer} ${iconActions} {
      min-block-size: var(--fold-primary-target) !important;
      min-inline-size: var(--fold-primary-target) !important;
    }
    ${scope} ${footer} ${iconActions} > svg {
      width: 22px;
      height: 22px;
    }
    ${scope} [data-composer-dropdown-viewport] :is([role="menuitem"], [role="option"]) {
      min-block-size: 44px;
      font-size: var(--fold-label-size);
    }

    ${scope} ${dialog} :is(input:not([type="checkbox"], [type="radio"], [type="range"]),
      textarea, select) {
      min-block-size: 46px;
      font-size: var(--fold-label-size);
      line-height: 1.4;
    }
    ${scope} ${dialog} :is(footer, [data-dialog-footer]) :is(button, [role="button"]) {
      min-block-size: var(--fold-action-height);
      min-inline-size: 52px;
      font-size: var(--fold-label-size);
    }
  `;

  function sample(selector) {
    const node = [...document.querySelectorAll(selector)].find(element =>
      element.getClientRects().length && !element.closest('[hidden], [inert], [aria-hidden="true"]'));
    if (!node) return null;
    const { fontSize, lineHeight } = getComputedStyle(node);
    const bounds = node.getBoundingClientRect();
    return {
      fontSize, lineHeight,
      width: Math.round(bounds.width), height: Math.round(bounds.height),
    };
  }

  function status() {
    return {
      surface: isInner() ? 'inner' : 'inactive',
      viewportWidth: window.innerWidth,
      composer: sample(input),
      footer: sample(footer),
      action: sample(footer + ' ' + iconActions),
      tabsToggle: sample(tabsToggle),
      rightTab: sample(rightStrip + ' button[role="tab"]'),
      rightTabClose: sample(rightStrip + ' button[data-app-shell-tab-close-button]'),
      rightAddress: sample(newTab + ' ' + addressInput),
      message: sample(message),
      dialogInput: sample(dialog + ' input:not([type="hidden"])'),
    };
  }

  function mount() {
    const root = document.documentElement;
    if (!root) return;
    root.toggleAttribute(attribute, isInner());
    if (!sheet.isConnected) (document.head || root).append(sheet);
  }

  globalThis[key] = {
    status,
    dispose() {
      document.removeEventListener('DOMContentLoaded', mount);
      controller.abort();
      sheet.remove();
      document.documentElement?.removeAttribute(attribute);
      delete globalThis[key];
    },
  };
  if (document.documentElement) mount();
  else document.addEventListener('DOMContentLoaded', mount, { once: true });
  window.addEventListener('resize', mount, { signal: controller.signal });
  return status();
})();
