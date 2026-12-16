// SPDX-FileCopyrightText: 2026 Sveriges Television AB
//
// SPDX-License-Identifier: EUPL-1.2

// Builds elements without innerHTML, so text from the api is never parsed as markup.

const PROPERTIES = new Set(['value', 'checked', 'selected', 'indeterminate']);

export function h(tag, props, ...children) {
  const el = document.createElement(tag);
  const later = [];
  for (const [key, value] of Object.entries(props ?? {})) {
    if (value == null || value === false) continue;
    if (key === 'class') el.className = value;
    else if (key === 'dataset') Object.assign(el.dataset, value);
    // Through the CSSOM: the content security policy blocks style attributes, not style properties.
    else if (key === 'style') el.style.cssText = value;
    else if (key.startsWith('on') && typeof value === 'function') el.addEventListener(key.slice(2).toLowerCase(), value);
    else if (PROPERTIES.has(key)) later.push([key, value]);
    else el.setAttribute(key, value === true ? '' : String(value));
  }
  append(el, children);
  for (const [key, value] of later) el[key] = value;
  return el;
}

export function append(el, children) {
  for (const child of children.flat(Infinity)) {
    if (child == null || child === false) continue;
    el.append(child instanceof Node ? child : document.createTextNode(String(child)));
  }
  return el;
}

export function replace(el, ...children) {
  el.replaceChildren();
  return append(el, children);
}

export function option(value, label, selected) {
  return h('option', { value, selected: selected === true || selected === value }, label);
}

let uniqueId = 0;
export function nextId(prefix) {
  uniqueId += 1;
  return `${prefix}-${uniqueId}`;
}

// A labelled form field with an optional hint and an error slot that screen readers announce.
export function field({ label, control, hint, required, wide }) {
  const id = control.id || nextId('f');
  control.id = id;
  const error = h('div', { class: 'error', id: `${id}-error`, hidden: true });
  // An empty hint keeps its slot, so a description can arrive later, for example from the api's OpenAPI document.
  const hintEl = hint != null ? h('div', { class: 'hint', id: `${id}-hint`, hidden: !hint }, hint) : null;
  control.setAttribute('aria-describedby', [hintEl?.id, error.id].filter(Boolean).join(' '));
  if (required) control.setAttribute('aria-required', 'true');
  const wrap = h('div', { class: wide ? 'field wide' : 'field' },
    h('label', { for: id }, label, required ? h('span', { class: 'req', 'aria-hidden': 'true' }, '*') : null),
    control,
    hintEl,
    error,
  );
  wrap.setHint = (text) => {
    if (!hintEl) return;
    hintEl.textContent = text ?? '';
    hintEl.hidden = !text;
  };
  wrap.setError = (message) => {
    error.hidden = !message;
    error.textContent = message ?? '';
    control.setAttribute('aria-invalid', message ? 'true' : 'false');
  };
  return wrap;
}

export function confirmDialog({ title, body, confirmLabel, danger }) {
  return new Promise((resolve) => {
    const confirm = h('button', { class: danger ? 'btn danger' : 'btn primary', value: 'confirm' }, confirmLabel);
    const dialog = h('dialog', { 'aria-labelledby': 'dialog-title' },
      h('form', { method: 'dialog' },
        h('div', { class: 'dialog-body' },
          h('h2', { id: 'dialog-title' }, title),
          h('p', { class: 'hint' }, body),
        ),
        h('div', { class: 'dialog-actions' },
          h('button', { class: 'btn ghost', value: 'cancel' }, 'Keep it'),
          confirm,
        ),
      ),
    );
    dialog.addEventListener('close', () => {
      resolve(dialog.returnValue === 'confirm');
      dialog.remove();
    });
    document.body.append(dialog);
    dialog.showModal();
    confirm.focus();
  });
}

export async function copyText(text) {
  try {
    await navigator.clipboard.writeText(text);
    return true;
  } catch {
    return false;
  }
}
