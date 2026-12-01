(() => {
  'use strict';

  if (window !== window.top || location.href !== 'app://-/index.html') return;
  const key = '__codexXiaomi18FoldComposer';
  if (globalThis[key]) return;

  const composer = '[data-codex-composer][contenteditable="true"]';
  const suggestion = '[data-cumberbatch] > .cumberbatch-content';
  const controller = new AbortController();
  const sheet = document.createElement('style');
  sheet.textContent = `
    ${composer} [data-cumberbatch] > :not(.cumberbatch-content) { display: none !important; }
  `;
  (document.head || document.documentElement).append(sheet);

  function editorView(editor) {
    const layout = editor.closest('[data-rich-text-layout]');
    if (!layout) return null;
    // In v85, the composer owns the ProseMirror view through this React prop.
    const fiberKey = Object.getOwnPropertyNames(layout).find(name => name.startsWith('__reactFiber$'));
    let fiber = layout[fiberKey];
    while (fiber) {
      const view = fiber.memoizedProps?.composerController?.view;
      if (view?.dom === editor) return view;
      fiber = fiber.return;
    }
    return null;
  }

  document.addEventListener('click', event => {
    if (!event.isTrusted || event.button !== 0 || event.detail === 0) return;
    const editor = event.target.closest?.(composer);
    const ghost = editor?.querySelector(suggestion);
    if (!ghost) return;

    // The native gray suggestion is inert, so taps target the editor beneath it.
    const hit = Array.from(ghost.getClientRects()).some(rect =>
      rect.width > 0 && rect.height > 0 && event.clientX >= rect.left && event.clientX < rect.right &&
      event.clientY >= rect.top && event.clientY < rect.bottom);
    if (!hit) return;

    const view = editorView(editor);
    const prediction = view?.state.plugins.find(plugin => plugin.key === 'cumberbatch$');
    // Use the existing accept handler for a draft edit without sending a key event.
    if (!prediction?.props.handleKeyDown?.(view, { key: 'ArrowRight' })) return;
    event.preventDefault();
    event.stopImmediatePropagation();
    view.focus();
  }, { capture: true, signal: controller.signal });

  globalThis[key] = {
    dispose() {
      controller.abort();
      sheet.remove();
      delete globalThis[key];
    },
  };
})();
