package com.example.spatialweb;

import com.mojang.blaze3d.platform.InputConstants;
import net.dimaskama.mcef.api.MCEFApi;
import net.dimaskama.mcef.api.MCEFBrowser;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import sun.misc.Unsafe;

import java.awt.Component;
import java.awt.event.InputEvent;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.util.Locale;

public final class SpatialBrowserKeyBridge {
    public static final String CHROME_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/152.0.0.0 Safari/537.36";
    private static final java.util.concurrent.atomic.AtomicLong LAST_RENDER_CRASH_MS = new java.util.concurrent.atomic.AtomicLong(0L);
    private static final java.util.concurrent.atomic.AtomicInteger RENDER_CRASH_BURST = new java.util.concurrent.atomic.AtomicInteger(0);

    private static final Component DUMMY_COMPONENT = new Component() {};
    private static final Unsafe UNSAFE;
    private static final long SCANCODE_FIELD_OFFSET;
    private static volatile Method sendKeyEventMethod;
    private static volatile Method getFocusedFrameMethod;
    private static volatile Method getMainFrameMethod;
    private static volatile Method executeJsMethod;
    private static volatile Method browserExecuteJsMethod;
    private static volatile Method frameIsValidMethod;
    private static volatile Method setWindowlessFpsMethod;
    private static volatile boolean cefAppConfigured = false;
    private static volatile boolean displayHandlerRegistered = false;

    private static int lastSynthesizedCodepoint = 0;
    private static long lastSynthesizedAtMs = 0L;

    private static final String FOCUS_TRACKER_JS = """
        (() => {
          if (!window.__spatialEmit) {
            const origConsoleDebug = (window.console && typeof window.console.debug === 'function')
              ? window.console.debug.bind(window.console)
              : null;
            window.__spatialEmit = (msg) => {
              try { if (origConsoleDebug) origConsoleDebug(msg); } catch (e) {}
              try {
                if (window.console && typeof window.console.debug === 'function' && window.console.debug !== origConsoleDebug) {
                  window.console.debug(msg);
                }
              } catch (e) {}
              try {
                if (window !== window.top && window.top && typeof window.top.postMessage === 'function') {
                  window.top.postMessage({ __spatialBridgeUp: msg }, '*');
                }
              } catch (e) {}
              if (window === window.top && typeof msg === 'string' && msg.startsWith('__SPATIAL_POINTER_LOCK__:')) {
                try {
                  const curTitle = document.title || '';
                  if (!curTitle.startsWith('__SPATIAL_BRIDGE__:')) {
                    window.__spatialSavedTitle = curTitle;
                  }
                  window.__spatialBridgeSeq = (window.__spatialBridgeSeq || 0) + 1;
                  document.title = '__SPATIAL_BRIDGE__:' + msg + '|' + window.__spatialBridgeSeq;
                  setTimeout(() => {
                    try {
                      if (document.title && document.title.startsWith('__SPATIAL_BRIDGE__:')) {
                        document.title = window.__spatialSavedTitle || '';
                      }
                    } catch (e) {}
                  }, 60);
                } catch (e) {}
              }
            };
          }
          if (!window.__spatialCheckFocus) {
            const isEditable = (el) => {
              while (el && el.shadowRoot && el.shadowRoot.activeElement) {
                el = el.shadowRoot.activeElement;
              }
              if (el && el.tagName === 'IFRAME') {
                try {
                  if (el.contentDocument && el.contentDocument.activeElement) {
                    el = el.contentDocument.activeElement;
                  }
                } catch (e) {}
              }
              if (!el || el === document.body || el === document.documentElement) return false;
              if (el.disabled || el.readOnly) return false;
              if (el.isContentEditable) return true;
              const tag = (el.tagName || '').toUpperCase();
              if (tag === 'TEXTAREA') return true;
              if (tag === 'INPUT') {
                const type = (el.type || 'text').toLowerCase();
                const nonText = ['button', 'checkbox', 'color', 'file', 'hidden', 'image', 'radio', 'range', 'reset', 'submit'];
                return !nonText.includes(type);
              }
              const role = (el.getAttribute && el.getAttribute('role') || '').toLowerCase();
              return role === 'textbox' || role === 'searchbox' || role === 'combobox';
            };
            window.__spatialCheckFocus = (force) => {
              const focused = isEditable(document.activeElement);
              if (!force && window.__spatialLastFocusState === focused) return;
              window.__spatialLastFocusState = focused;
              window.__spatialEmit(focused ? '__SPATIAL_INPUT_FOCUS__:1' : '__SPATIAL_INPUT_FOCUS__:0');
            };
            const deferCheck = () => setTimeout(() => window.__spatialCheckFocus(false), 0);
            window.addEventListener('focusin', deferCheck, true);
            window.addEventListener('focusout', deferCheck, true);
            window.addEventListener('mouseup', () => setTimeout(() => window.__spatialCheckFocus(true), 0), true);
          }
          window.__spatialCheckFocus(false);
        })();
        """;

    private static final String FORCE_CHECK_FOCUS_JS =
        "if (window.__spatialCheckFocus) window.__spatialCheckFocus(true);";

    private static final String BLUR_ACTIVE_ELEMENT_JS = """
        (() => {
          window.__spatialLastFocusState = false;
          let el = document.activeElement;
          while (el && el.shadowRoot && el.shadowRoot.activeElement) {
            el = el.shadowRoot.activeElement;
          }
          if (el && typeof el.blur === 'function' && el !== document.body) {
            el.blur();
          }
        })();
        """;

    private static final String STREAMING_COMPAT_JS = """
        (() => {
          if (window.location && window.location.protocol === 'about:') return;
          if (!window.__spatialEmit) {
            const origConsoleDebug = (window.console && typeof window.console.debug === 'function')
              ? window.console.debug.bind(window.console)
              : null;
            window.__spatialEmit = (msg) => {
              try { if (origConsoleDebug) origConsoleDebug(msg); } catch (e) {}
              try {
                if (window.console && typeof window.console.debug === 'function' && window.console.debug !== origConsoleDebug) {
                  window.console.debug(msg);
                }
              } catch (e) {}
              try {
                if (window !== window.top && window.top && typeof window.top.postMessage === 'function') {
                  window.top.postMessage({ __spatialBridgeUp: msg }, '*');
                }
              } catch (e) {}
              if (window === window.top && typeof msg === 'string' && msg.startsWith('__SPATIAL_POINTER_LOCK__:')) {
                try {
                  const curTitle = document.title || '';
                  if (!curTitle.startsWith('__SPATIAL_BRIDGE__:')) {
                    window.__spatialSavedTitle = curTitle;
                  }
                  window.__spatialBridgeSeq = (window.__spatialBridgeSeq || 0) + 1;
                  document.title = '__SPATIAL_BRIDGE__:' + msg + '|' + window.__spatialBridgeSeq;
                  setTimeout(() => {
                    try {
                      if (document.title && document.title.startsWith('__SPATIAL_BRIDGE__:')) {
                        document.title = window.__spatialSavedTitle || '';
                      }
                    } catch (e) {}
                  }, 60);
                } catch (e) {}
              }
            };
          }
          if (window.__spatialStreamingCompat) return;
          window.__spatialStreamingCompat = true;

          try {
            Object.defineProperty(navigator, 'webdriver', { get: () => false, configurable: true });
          } catch (e) {}
          try {
            if (navigator.userAgentData && Array.isArray(navigator.userAgentData.brands)) {
              const hasChrome = navigator.userAgentData.brands.some(b => b && b.brand === 'Google Chrome');
              if (!hasChrome) {
                const origUad = navigator.userAgentData;
                const patchedBrands = [
                  { brand: 'Not(A:Brand', version: '8' },
                  { brand: 'Chromium', version: '152' },
                  { brand: 'Google Chrome', version: '152' }
                ];
                const fakeUad = {
                  brands: patchedBrands,
                  mobile: false,
                  platform: 'Windows',
                  getHighEntropyValues: (hints) => origUad.getHighEntropyValues(hints).then(v => ({
                    ...v,
                    brands: patchedBrands,
                    fullVersionList: patchedBrands.map(b => ({ ...b, version: b.version + '.0.0.0' })),
                    platform: 'Windows'
                  })),
                  toJSON: () => ({ brands: patchedBrands, mobile: false, platform: 'Windows' })
                };
                Object.defineProperty(navigator, 'userAgentData', { get: () => fakeUad, configurable: true });
              }
            }
          } catch (e) {}
          try {
            if (!navigator.languages || navigator.languages.length === 0) {
              Object.defineProperty(navigator, 'languages', { get: () => ['en-US', 'en'], configurable: true });
            }
          } catch (e) {}
          try {
            if (!window.chrome) {
              window.chrome = { runtime: {}, app: { isInstalled: false } };
            }
          } catch (e) {}
          try {
            // Prevent YouTube/web apps from probing WebGPU (navigator.gpu.requestAdapter) in CEF OSR,
            // which can trigger Dawn/SkiaGraphite renderer crashes on Windows.
            Object.defineProperty(navigator, 'gpu', { get: () => undefined, configurable: true });
          } catch (e) {}

          try {
            const origOpen = window.open;
            window.open = function(url, target, features) {
              if (origOpen) {
                return origOpen.call(window, url, target, features);
              }
              return { closed: false, focus() {}, blur() {}, close() {}, postMessage() {}, location: { href: url || '' } };
            };
          } catch (e) {}

          // 1. Pointer Lock API Shim, movementX/Y Deltas & Canvas Game Focus Support
          try {
            if (!window.__spatialPointerLockInstalled) {
              window.__spatialPointerLockInstalled = true;
              window.__spatialPointerLockEl = null;
              window.__spatialLastPointerX = null;
              window.__spatialLastPointerY = null;
              window.__spatialLastMouseX = null;
              window.__spatialLastMouseY = null;
              window.__spatialMouseButtons = 0;
              window.__spatialLastCursorHidden = false;

              const defineLockGetter = (prop) => {
                const origProtoDesc = Object.getOwnPropertyDescriptor(Document.prototype, prop);
                const origDocDesc = Object.getOwnPropertyDescriptor(document, prop);
                const origGet = (origDocDesc && origDocDesc.get) || (origProtoDesc && origProtoDesc.get);
                const getter = function() {
                  if (window.__spatialPointerLockEl) return window.__spatialPointerLockEl;
                  if (origGet) {
                    try { return origGet.call(this); } catch (e) {}
                  }
                  return null;
                };
                try {
                  Object.defineProperty(Document.prototype, prop, { configurable: true, get: getter });
                } catch (e) {}
                try {
                  Object.defineProperty(document, prop, { configurable: true, get: getter });
                } catch (e) {}
              };
              defineLockGetter('pointerLockElement');
              defineLockGetter('mozPointerLockElement');
              defineLockGetter('webkitPointerLockElement');
              defineLockGetter('msPointerLockElement');

              const reqLock = function() {
                try {
                  const target = this || document.body || document.documentElement;
                  window.__spatialPointerLockEl = target;
                  if (target && typeof target.focus === 'function') {
                    try {
                      if (typeof target.tabIndex === 'number' && target.tabIndex < 0) target.tabIndex = 0;
                      target.focus({ preventScroll: true });
                    } catch (e) {}
                  }
                  window.__spatialLastPointerX = null;
                  window.__spatialLastPointerY = null;
                  window.__spatialLastMouseX = null;
                  window.__spatialLastMouseY = null;
                  window.__spatialEmit('__SPATIAL_POINTER_LOCK__:1');
                } catch (e) {}
                return new Promise((resolve) => {
                  setTimeout(() => {
                    try {
                      document.dispatchEvent(new Event('pointerlockchange', { bubbles: true }));
                    } catch (e) {}
                    resolve();
                  }, 0);
                });
              };
              try {
                Element.prototype.requestPointerLock = reqLock;
                Element.prototype.mozRequestPointerLock = reqLock;
                Element.prototype.webkitRequestPointerLock = reqLock;
              } catch (e) {}

              const exitLock = function() {
                try {
                  if (window.__spatialPointerLockEl) {
                    window.__spatialPointerLockEl = null;
                    window.__spatialEmit('__SPATIAL_POINTER_LOCK__:0');
                    setTimeout(() => {
                      try {
                        document.dispatchEvent(new Event('pointerlockchange', { bubbles: true }));
                      } catch (e) {}
                    }, 0);
                  }
                } catch (e) {}
              };
              try {
                Document.prototype.exitPointerLock = exitLock;
                Document.prototype.mozExitPointerLock = exitLock;
                Document.prototype.webkitExitPointerLock = exitLock;
              } catch (e) {}

              window.__spatialForceExitPointerLock = () => {
                exitLock();
                try {
                  const fr = window.frames;
                  for (let i = 0; i < fr.length; i++) {
                    try { fr[i].postMessage({ __spatialExitPointerLockRelay: true }, '*'); } catch (e) {}
                  }
                } catch (e) {}
              };

              window.__spatialSyncPointerLock = () => {
                try {
                  if (window.__spatialPointerLockEl && window.__spatialEmit) {
                    window.__spatialEmit('__SPATIAL_POINTER_LOCK__:1');
                  }
                } catch (e) {}
                try {
                  const fr = window.frames;
                  for (let i = 0; i < fr.length; i++) {
                    try { fr[i].postMessage({ __spatialSyncPointerLockRelay: true }, '*'); } catch (e) {}
                  }
                } catch (e) {}
              };

              const eventDeltas = new WeakMap();
              const defineDeltaGetter = (prop, axis) => {
                try {
                  const origDesc = Object.getOwnPropertyDescriptor(MouseEvent.prototype, prop);
                  Object.defineProperty(MouseEvent.prototype, prop, {
                    configurable: true,
                    get() {
                      const d = eventDeltas.get(this);
                      if (d) return axis === 'x' ? d.x : d.y;
                      if (origDesc && origDesc.get) {
                        try { return origDesc.get.call(this); } catch (e) {}
                      }
                      return 0;
                    }
                  });
                } catch (e) {}
              };
              defineDeltaGetter('movementX', 'x');
              defineDeltaGetter('mozMovementX', 'x');
              defineDeltaGetter('webkitMovementX', 'x');
              defineDeltaGetter('movementY', 'y');
              defineDeltaGetter('mozMovementY', 'y');
              defineDeltaGetter('webkitMovementY', 'y');

              const attachMovementDelta = (ev, dx, dy) => {
                try {
                  eventDeltas.set(ev, { x: dx, y: dy });
                  if (ev.movementX !== dx || ev.movementY !== dy) {
                    Object.defineProperty(ev, 'movementX', { get: () => dx, configurable: true });
                    Object.defineProperty(ev, 'movementY', { get: () => dy, configurable: true });
                    Object.defineProperty(ev, 'mozMovementX', { get: () => dx, configurable: true });
                    Object.defineProperty(ev, 'mozMovementY', { get: () => dy, configurable: true });
                    Object.defineProperty(ev, 'webkitMovementX', { get: () => dx, configurable: true });
                    Object.defineProperty(ev, 'webkitMovementY', { get: () => dy, configurable: true });
                  }
                } catch (e) {}
              };

              window.__spatialInjectMouseDelta = (dx, dy, cx, cy) => {
                try {
                  const target = window.__spatialPointerLockEl
                    || (typeof document.elementFromPoint === 'function' ? document.elementFromPoint(cx, cy) : null)
                    || document.body
                    || document.documentElement
                    || document;
                  const btns = window.__spatialMouseButtons || 0;
                  if (typeof PointerEvent === 'function') {
                    const pe = new PointerEvent('pointermove', {
                      bubbles: true,
                      cancelable: true,
                      view: window,
                      clientX: cx,
                      clientY: cy,
                      screenX: cx,
                      screenY: cy,
                      movementX: dx,
                      movementY: dy,
                      buttons: btns,
                      pointerId: 1,
                      pointerType: 'mouse',
                      isPrimary: true
                    });
                    pe.__spatialSynthetic = true;
                    attachMovementDelta(pe, dx, dy);
                    target.dispatchEvent(pe);
                  }
                  const me = new MouseEvent('mousemove', {
                    bubbles: true,
                    cancelable: true,
                    view: window,
                    clientX: cx,
                    clientY: cy,
                    screenX: cx,
                    screenY: cy,
                    movementX: dx,
                    movementY: dy,
                    buttons: btns
                  });
                  me.__spatialSynthetic = true;
                  attachMovementDelta(me, dx, dy);
                  target.dispatchEvent(me);
                } catch (e) {}
                try {
                  const fr = window.frames;
                  for (let i = 0; i < fr.length; i++) {
                    try { fr[i].postMessage({ __spatialMouseDeltaRelay: [dx, dy, cx, cy] }, '*'); } catch (e) {}
                  }
                } catch (e) {}
              };

              window.addEventListener('message', (e) => {
                const d = e && e.data;
                if (!d || typeof d !== 'object') return;
                if (Array.isArray(d.__spatialMouseDeltaRelay) && window.__spatialInjectMouseDelta) {
                  const arr = d.__spatialMouseDeltaRelay;
                  window.__spatialInjectMouseDelta(arr[0], arr[1], arr[2], arr[3]);
                } else if (d.__spatialExitPointerLockRelay && window.__spatialForceExitPointerLock) {
                  window.__spatialForceExitPointerLock();
                } else if (d.__spatialSyncPointerLockRelay && window.__spatialSyncPointerLock) {
                  window.__spatialSyncPointerLock();
                } else if (typeof d.__spatialBridgeUp === 'string' && window.__spatialEmit) {
                  window.__spatialEmit(d.__spatialBridgeUp);
                }
              });

              const ensureMmfKbPolyfill = () => {
                if (window.__spatialMmfKbInstalled) return;
                window.__spatialMmfKbInstalled = true;
                try {
                  if (!Object.prototype.hasOwnProperty.call(Object.prototype, 'KB')) {
                    Object.defineProperty(Object.prototype, 'KB', {
                      configurable: true,
                      enumerable: false,
                      get() {
                        try { return this && typeof this.ai === 'number' && this.vc ? this.ai : undefined; } catch (e) { return undefined; }
                      },
                      set(v) {
                        Object.defineProperty(this, 'KB', { value: v, writable: true, enumerable: true, configurable: true });
                      }
                    });
                  }
                } catch (e) {}
              };

              const remapMmfCanvasEvent = (ev) => {
                try {
                  if (!ev || ev.__spatialMmfMapped || !ev.target || ev.target.id !== 'MMFCanvas') return;
                  ev.__spatialMmfMapped = true;
                  ensureMmfKbPolyfill();
                  const mmf = ev.target;
                  const app = mmf.Hc;
                  if (app) {
                    app.hasFocus = true;
                  }
                  if (!app || app.dc !== 1 || app.ec !== 1 || !mmf.width || !mmf.height || !mmf.getBoundingClientRect) return;
                  const rect = mmf.getBoundingClientRect();
                  if (rect.width <= 20 || rect.height <= 20) return;
                  if (Math.abs(rect.width - mmf.width) <= 2 && Math.abs(rect.height - mmf.height) <= 2) return;
                  const mappedX = Math.round((mmf.offsetLeft || 0) + ((ev.clientX - rect.left) / rect.width) * mmf.width);
                  const mappedY = Math.round((mmf.offsetTop || 0) + ((ev.clientY - rect.top) / rect.height) * mmf.height);
                  Object.defineProperty(ev, 'pageX', { get: () => mappedX, configurable: true });
                  Object.defineProperty(ev, 'pageY', { get: () => mappedY, configurable: true });
                } catch (e) {}
              };

              let lastCursorStyleCheckMs = 0;
              const syncCursorHidden = (ev) => {
                const nowMs = Date.now();
                if (nowMs - lastCursorStyleCheckMs < 100) return;
                lastCursorStyleCheckMs = nowMs;
                try {
                  let el = ev && ev.target && ev.target.nodeType === 1 ? ev.target : null;
                  if (!el && document.elementFromPoint && ev && typeof ev.clientX === 'number' && typeof ev.clientY === 'number') {
                    el = document.elementFromPoint(ev.clientX, ev.clientY);
                  }
                  let hidden = false;
                  if (el && window.getComputedStyle) {
                    const c = window.getComputedStyle(el).cursor;
                    if (c === 'none') {
                      hidden = true;
                    } else if ((!c || c === 'auto') && document.body) {
                      const bc = window.getComputedStyle(document.body).cursor;
                      if (bc === 'none') hidden = true;
                    }
                  }
                  if (hidden !== !!window.__spatialLastCursorHidden) {
                    window.__spatialLastCursorHidden = hidden;
                    window.__spatialEmit('__SPATIAL_CURSOR_HIDDEN__:' + (hidden ? '1' : '0'));
                  }
                } catch (e) {}
              };

              const updateMoveDelta = (ev) => {
                if (!ev || ev.__spatialSynthetic) return;
                const locked = !!window.__spatialPointerLockEl;
                if (!locked) {
                  remapMmfCanvasEvent(ev);
                  syncCursorHidden(ev);
                }
                if (typeof ev.clientX !== 'number' || typeof ev.clientY !== 'number') return;
                const isPtr = ev.type === 'pointermove';
                const lastXKey = isPtr ? '__spatialLastPointerX' : '__spatialLastMouseX';
                const lastYKey = isPtr ? '__spatialLastPointerY' : '__spatialLastMouseY';
                const lastX = window[lastXKey];
                const lastY = window[lastYKey];
                if (lastX === null || lastY === null || typeof lastX !== 'number' || typeof lastY !== 'number') {
                  window[lastXKey] = ev.clientX;
                  window[lastYKey] = ev.clientY;
                  attachMovementDelta(ev, 0, 0);
                  return;
                }
                const dx = ev.clientX - lastX;
                const dy = ev.clientY - lastY;
                if (locked) {
                  const centerX = Math.floor((window.innerWidth || 1080) / 2);
                  const centerY = Math.floor((window.innerHeight || 607) / 2);
                  const isCenterWarp = Math.abs(ev.clientX - centerX) <= 4
                    && Math.abs(ev.clientY - centerY) <= 4
                    && (Math.abs(dx) > 30 || Math.abs(dy) > 25);
                  const isLargeWarpJump = Math.abs(dx) > 150 || Math.abs(dy) > 115;
                  if (isCenterWarp || isLargeWarpJump) {
                    window[lastXKey] = ev.clientX;
                    window[lastYKey] = ev.clientY;
                    attachMovementDelta(ev, 0, 0);
                    ev.stopImmediatePropagation();
                    return;
                  }
                }
                attachMovementDelta(ev, dx, dy);
                window[lastXKey] = ev.clientX;
                window[lastYKey] = ev.clientY;
              };
              window.addEventListener('pointermove', updateMoveDelta, true);
              window.addEventListener('mousemove', updateMoveDelta, true);

              try {
                const origHasFocus = Document.prototype.hasFocus;
                Document.prototype.hasFocus = function() {
                  if (window.__spatialPointerLockEl) return true;
                  return origHasFocus ? origHasFocus.call(this) : true;
                };
              } catch (e) {}

              const keyCodeOverrides = new WeakMap();
              try {
                const origCodeDesc = Object.getOwnPropertyDescriptor(KeyboardEvent.prototype, 'code');
                Object.defineProperty(KeyboardEvent.prototype, 'code', {
                  configurable: true,
                  get() {
                    const ov = keyCodeOverrides.get(this);
                    if (ov) return ov;
                    if (origCodeDesc && origCodeDesc.get) {
                      try { return origCodeDesc.get.call(this); } catch (e) {}
                    }
                    return '';
                  }
                });
              } catch (e) {}

              const inferW3cCode = (kc, loc) => {
                if (kc >= 65 && kc <= 90) return 'Key' + String.fromCharCode(kc);
                if (kc >= 48 && kc <= 57) return 'Digit' + String.fromCharCode(kc);
                if (kc >= 96 && kc <= 105) return 'Numpad' + (kc - 96);
                if (kc >= 112 && kc <= 123) return 'F' + (kc - 111);
                switch (kc) {
                  case 8: return 'Backspace';
                  case 9: return 'Tab';
                  case 13: return loc === 3 ? 'NumpadEnter' : 'Enter';
                  case 16: return loc === 2 ? 'ShiftRight' : 'ShiftLeft';
                  case 17: return loc === 2 ? 'ControlRight' : 'ControlLeft';
                  case 18: return loc === 2 ? 'AltRight' : 'AltLeft';
                  case 20: return 'CapsLock';
                  case 27: return 'Escape';
                  case 32: return 'Space';
                  case 33: return 'PageUp';
                  case 34: return 'PageDown';
                  case 35: return 'End';
                  case 36: return 'Home';
                  case 37: return 'ArrowLeft';
                  case 38: return 'ArrowUp';
                  case 39: return 'ArrowRight';
                  case 40: return 'ArrowDown';
                  case 45: return 'Insert';
                  case 46: return 'Delete';
                  case 186: return 'Semicolon';
                  case 187: return 'Equal';
                  case 188: return 'Comma';
                  case 189: return 'Minus';
                  case 190: return 'Period';
                  case 191: return 'Slash';
                  case 192: return 'Backquote';
                  case 219: return 'BracketLeft';
                  case 220: return 'Backslash';
                  case 221: return 'BracketRight';
                  case 222: return 'Quote';
                  default: return '';
                }
              };

              ['keydown', 'keyup'].forEach((kEvt) => {
                window.addEventListener(kEvt, (ev) => {
                  try {
                    if (!ev) return;
                    if (!ev.code || ev.code === 'Unidentified') {
                      const inferred = inferW3cCode(ev.keyCode || ev.which || 0, ev.location || 0);
                      if (inferred) {
                        keyCodeOverrides.set(ev, inferred);
                      }
                    }
                    if (ev.__spatialRelayedKey) return;
                    if (window !== window.top) {
                      window.__spatialLastLocalKeyTime = Date.now();
                      return;
                    }
                    const ae = document.activeElement;
                    const tag = ae && ae.tagName ? ae.tagName.toUpperCase() : '';
                    if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT' || (ae && ae.isContentEditable)) return;
                    const fr = window.frames;
                    if (fr && fr.length > 0) {
                      const payload = {
                        type: kEvt,
                        key: ev.key,
                        code: ev.code,
                        keyCode: ev.keyCode,
                        which: ev.which,
                        location: ev.location,
                        shiftKey: ev.shiftKey,
                        ctrlKey: ev.ctrlKey,
                        altKey: ev.altKey,
                        metaKey: ev.metaKey,
                        repeat: ev.repeat
                      };
                      for (let i = 0; i < fr.length; i++) {
                        try { fr[i].postMessage({ __spatialKeyRelay: payload }, '*'); } catch (e) {}
                      }
                    }
                  } catch (e) {}
                }, true);
              });

              if (window !== window.top) {
                window.addEventListener('message', (ev) => {
                  try {
                    const k = ev && ev.data && ev.data.__spatialKeyRelay;
                    if (!k) return;
                    if (Date.now() - (window.__spatialLastLocalKeyTime || 0) <= 25) return;
                    const hasGameTarget = !!window.__spatialPointerLockEl || !!document.querySelector('canvas');
                    if (hasGameTarget) {
                      const kev = new KeyboardEvent(k.type, {
                        key: k.key,
                        code: k.code,
                        location: k.location || 0,
                        shiftKey: !!k.shiftKey,
                        ctrlKey: !!k.ctrlKey,
                        altKey: !!k.altKey,
                        metaKey: !!k.metaKey,
                        repeat: !!k.repeat,
                        bubbles: true,
                        cancelable: true
                      });
                      Object.defineProperty(kev, 'keyCode', { get: () => k.keyCode });
                      Object.defineProperty(kev, 'which', { get: () => k.which });
                      kev.__spatialRelayedKey = true;
                      const target = window.__spatialPointerLockEl || document.querySelector('canvas') || document.body || window;
                      target.dispatchEvent(kev);
                    }
                    const fr = window.frames;
                    if (fr && fr.length > 0) {
                      for (let i = 0; i < fr.length; i++) {
                        try { fr[i].postMessage({ __spatialKeyRelay: k }, '*'); } catch (e) {}
                      }
                    }
                  } catch (e) {}
                });
              }

              ['pointerdown', 'mousedown', 'pointerup', 'mouseup', 'click', 'auxclick', 'contextmenu', 'wheel'].forEach((evtType) => {
                window.addEventListener(evtType, (ev) => {
                  if (!ev) return;
                  if (evtType !== 'auxclick' && evtType !== 'contextmenu' && evtType !== 'wheel') {
                    remapMmfCanvasEvent(ev);
                  }
                  if (ev.target && ev.target.id === 'MMFCanvas') {
                    try {
                      if (ev.target.tabIndex < 0) ev.target.tabIndex = 0;
                      if (evtType === 'pointerdown' || evtType === 'mousedown') {
                        try { window.focus(); ev.target.focus(); } catch (e) {}
                      }
                      const app = ev.target.Hc;
                      if (app) {
                        app.hasFocus = true;
                        if ((evtType === 'pointerdown' || evtType === 'mousedown') && app.G) {
                          window.__spatialMmfDownHb = app.G.Hb;
                        } else if ((evtType === 'pointerup' || evtType === 'mouseup')
                            && app.G
                            && window.__spatialMmfDownHb !== undefined
                            && app.G.Hb === window.__spatialMmfDownHb
                            && typeof window.updateApplication === 'function') {
                          window.__spatialMmfDownHb = undefined;
                          try { window.updateApplication(); } catch (e) {}
                        }
                      }
                    } catch (e) {}
                  }
                  if (evtType === 'mousedown' || evtType === 'mouseup') {
                    try {
                      if (typeof ev.buttons === 'number') {
                        window.__spatialMouseButtons = ev.buttons;
                      } else if (evtType === 'mousedown') {
                        const bit = ev.button === 2 ? 2 : (ev.button === 1 ? 4 : 1);
                        window.__spatialMouseButtons = (window.__spatialMouseButtons || 0) | bit;
                      } else {
                        const bit = ev.button === 2 ? 2 : (ev.button === 1 ? 4 : 1);
                        window.__spatialMouseButtons = (window.__spatialMouseButtons || 0) & ~bit;
                      }
                    } catch (e) {}
                  }
                  if (evtType === 'mousedown' && !window.__spatialPointerLockEl) {
                    try {
                      const canvas = ev.target && ev.target.closest ? ev.target.closest('canvas') : null;
                      if (canvas && canvas.getBoundingClientRect) {
                        const r = canvas.getBoundingClientRect();
                        const host = (window.location && window.location.hostname || '').toLowerCase();
                        if (r.width >= 200 && r.height >= 140 && !host.includes('youtube.com') && !host.includes('youtu.be')) {
                          window.__spatialEmit('__SPATIAL_CANVAS_CLICK__:1');
                        }
                      }
                    } catch (e) {}
                  }
                }, true);
              });

              if (typeof window.fetch === 'function' && !window.__spatialFetchRetryWrapped) {
                window.__spatialFetchRetryWrapped = true;
                const origFetch = window.fetch.bind(window);
                window.fetch = function(input, init) {
                  const url = typeof input === 'string' ? input : (input && input.url ? input.url : '');
                  if (typeof url === 'string' && /\\.part\\d+(\\?|$)/i.test(url)) {
                    const attempt = (n) => origFetch(input, init).then((res) => {
                      if (!res.ok && n < 6) {
                        return new Promise((r) => setTimeout(r, 300 * (n + 1))).then(() => attempt(n + 1));
                      }
                      if (res.ok && typeof res.arrayBuffer === 'function' && (!init || String(init.method || 'GET').toUpperCase() === 'GET')) {
                        const origAb = res.arrayBuffer.bind(res);
                        res.arrayBuffer = () => origAb().catch((err) => {
                          if (n < 6) {
                            return new Promise((r) => setTimeout(r, 300 * (n + 1))).then(() => attempt(n + 1)).then((r2) => r2.arrayBuffer());
                          }
                          throw err;
                        });
                      }
                      return res;
                    }).catch((err) => {
                      if (n < 6) {
                        return new Promise((r) => setTimeout(r, 300 * (n + 1))).then(() => attempt(n + 1));
                      }
                      throw err;
                    });
                    return attempt(0);
                  }
                  return origFetch(input, init);
                };
              }
            }
          } catch (e) {}

          // 2. YouTube & Web Video Ad Fast-Forward & Skip (only on YouTube hosts)
          try {
            const oldYtGuard = document.getElementById('__spatial_yt_preview_guard');
            if (oldYtGuard) oldYtGuard.remove();
          } catch (e) {}

          const __spatialHost = (window.location && window.location.hostname || '').toLowerCase();
          if (__spatialHost.includes('youtube.com')) {
            setInterval(() => {
              try {
                if (document.hidden) return;
                const mp = document.getElementById('movie_player');
                const ad = (mp && (mp.classList.contains('ad-showing') || mp.classList.contains('ad-interrupting')))
                  ? mp
                  : null;
                if (!ad) return;
                const v = mp.querySelector('video') || document.querySelector('video');
                if (v) {
                  v.muted = true;
                  v.playbackRate = 16.0;
                  if (Number.isFinite(v.duration) && v.duration > 0) {
                    v.currentTime = v.duration;
                  }
                }
                const skipBtn = document.querySelector(
                  '.ytp-skip-ad-button, .ytp-ad-skip-button, .ytp-ad-skip-button-modern, .ytp-ad-skip-button-slot button, button.ytp-ad-skip-button'
                );
                if (skipBtn) skipBtn.click();
                const overlayClose = document.querySelector('.ytp-ad-overlay-close-button');
                if (overlayClose) overlayClose.click();
              } catch (e) {}
            }, 1500);
          }

          // 3. Play / Pause / Seek / Periodic sync reporter (top-level only, skip video call sites)
          const __isCallHost = __spatialHost.includes('meet.google.com')
            || __spatialHost.includes('discord.com')
            || __spatialHost.includes('zoom.us')
            || __spatialHost.includes('teams.microsoft.com')
            || __spatialHost.includes('meet.jit.si');
          if (window === window.top && !__isCallHost) {
            let lastReportedTime = -1.0;
            let lastReportedSig = '';

            const isInlinePreviewMedia = (el) => {
              try {
                return !!(el && el.closest && el.closest('ytd-video-preview, #video-preview, #inline-preview-player, ytd-thumbnail-overlay-inline-playback-renderer'));
              } catch (e) { return false; }
            };

            const getMainVideo = () => {
              const vids = document.querySelectorAll('video');
              for (let i = 0; i < vids.length; i++) {
                if (!isInlinePreviewMedia(vids[i])) return vids[i];
              }
              return null;
            };

            function reportMedia(action, v) {
              if (window.__spatialApplyingRemoteMedia) return;
              if (v && isInlinePreviewMedia(v)) return;
              if (document.querySelector('.ad-showing, .ad-interrupting')) return;

              const yt = document.getElementById('movie_player');
              if (!v) v = getMainVideo();

              let curTime = 0.0;
              let isPaused = 0;

              if (yt && typeof yt.getPlayerState === 'function') {
                const state = yt.getPlayerState();
                isPaused = (state === 2 || state === -1 || state === 0) ? 1 : 0;
                curTime = typeof yt.getCurrentTime === 'function' ? yt.getCurrentTime() : (v ? v.currentTime : 0);
              } else if (v) {
                isPaused = v.paused ? 1 : 0;
                curTime = v.currentTime;
              } else {
                return;
              }

              if (isNaN(curTime)) return;
              curTime = Math.round(curTime * 100) / 100;

              const sig = action + ':' + isPaused + ':' + curTime;
              if (sig === lastReportedSig && action !== 'seek') return;
              lastReportedSig = sig;
              lastReportedTime = curTime;
              console.debug('__SPATIAL_MEDIA__:' + action + ':' + isPaused + ':' + curTime);
            }

            const onLocalMediaChange = (action, el) => {
              if (window.__spatialApplyingRemoteMedia) return;
              if (isInlinePreviewMedia(el)) return;
              window.__spatialIgnoreRemoteUntilMs = Date.now() + 1500;
              setTimeout(() => reportMedia(action, el), 60);
            };

            document.addEventListener('play', (e) => {
              if (e.target && e.target.tagName === 'VIDEO') {
                onLocalMediaChange('play', e.target);
              }
            }, true);

            document.addEventListener('pause', (e) => {
              if (e.target && e.target.tagName === 'VIDEO') {
                onLocalMediaChange('pause', e.target);
              }
            }, true);

            document.addEventListener('seeked', (e) => {
              if (e.target && e.target.tagName === 'VIDEO') {
                onLocalMediaChange('seek', e.target);
              }
            }, true);

            setInterval(() => {
              if (document.hidden || window.__spatialApplyingRemoteMedia) return;
              if (Date.now() < (window.__spatialIgnoreRemoteUntilMs || 0)) return;
              if (document.querySelector('.ad-showing, .ad-interrupting')) return;

              const yt = document.getElementById('movie_player');
              const v = getMainVideo();

              let isPaused = true;
              let curTime = 0.0;
              if (yt && typeof yt.getPlayerState === 'function') {
                isPaused = (yt.getPlayerState() !== 1);
                curTime = typeof yt.getCurrentTime === 'function' ? yt.getCurrentTime() : (v ? v.currentTime : 0);
              } else if (v) {
                isPaused = v.paused;
                curTime = v.currentTime;
              }

              if (!isPaused && !isNaN(curTime)) {
                const roundedTime = Math.round(curTime * 10) / 10;
                if (Math.abs(roundedTime - lastReportedTime) >= 1.5) {
                  lastReportedTime = roundedTime;
                  console.debug('__SPATIAL_MEDIA__:tick:0:' + roundedTime);
                }
              }
            }, 3000);
          }
        })();
        """;

    private static final String WALLPAPER_MODE_JS = """
        (() => {
          const applyWallpaper = () => {
            try {
              const ct = (document.contentType || '').toLowerCase();
              if (!ct.startsWith('image/')) return;
              const imgs = document.images;
              if (!imgs || imgs.length !== 1) return;
              if (document.body && document.body.children.length > 2) return;

              let style = document.getElementById('__spatial_wallpaper_style');
              if (!style) {
                style = document.createElement('style');
                style.id = '__spatial_wallpaper_style';
                style.textContent = `
                  html, body {
                    margin: 0 !important;
                    padding: 0 !important;
                    width: 100vw !important;
                    height: 100vh !important;
                    overflow: hidden !important;
                    background: #000 !important;
                    user-select: none !important;
                    -webkit-user-select: none !important;
                  }
                  img {
                    position: fixed !important;
                    inset: 0 !important;
                    width: 100vw !important;
                    height: 100vh !important;
                    max-width: none !important;
                    max-height: none !important;
                    object-fit: cover !important;
                    object-position: center center !important;
                    margin: 0 !important;
                    padding: 0 !important;
                    border: none !important;
                    background: transparent !important;
                    cursor: default !important;
                    pointer-events: none !important;
                  }
                `;
                (document.head || document.documentElement).appendChild(style);
              }
              imgs[0].style.pointerEvents = 'none';
            } catch (e) {}
          };

          if (document.readyState === 'loading') {
            window.addEventListener('DOMContentLoaded', applyWallpaper, { once: true });
          } else {
            applyWallpaper();
          }
        })();
        """;

    private static final String SPATIAL_AUDIO_INIT_JS = """
        (() => {
          if (window.__spatialAudioInstalled) return;
          window.__spatialAudioInstalled = true;
          window.__spatialGainVal = 1.0;
          window.__spatialPanVal = 0.0;
          const mediaSet = new Set();
          const ctxControllers = new Set();

          const host = (window.location && window.location.hostname || '').toLowerCase();
          const isDrmSite = host.includes('spotify.com') || host.includes('crunchyroll.com') ||
                            host.includes('netflix.com') || host.includes('disney') ||
                            host.includes('hulu') || host.includes('primevideo') ||
                            host.includes('apple') || host.includes('max.com') ||
                            host.includes('hbomax');

          const origVolDesc = Object.getOwnPropertyDescriptor(HTMLMediaElement.prototype, 'volume');
          const nativeGetVol = origVolDesc && origVolDesc.get ? origVolDesc.get : null;
          const nativeSetVol = origVolDesc && origVolDesc.set ? origVolDesc.set : null;

          if (nativeGetVol && nativeSetVol) {
            Object.defineProperty(HTMLMediaElement.prototype, 'volume', {
              configurable: true,
              enumerable: true,
              get() {
                return typeof this.__spatialSiteVol === 'number' ? this.__spatialSiteVol : nativeGetVol.call(this);
              },
              set(v) {
                const clamped = Math.max(0, Math.min(1, Number(v) || 0));
                this.__spatialSiteVol = clamped;
                mediaSet.add(this);
                const activeWebAudio = this.__spatialPannerConnected && sharedCtx && sharedCtx.state === 'running' && !this.mediaKeys && !this.__spatialEncrypted;
                if (activeWebAudio && this.__spatialElemGain && this.__spatialElemGain.gain) {
                  nativeSetVol.call(this, 1.0);
                  this.__spatialElemGain.gain.value = clamped;
                } else {
                  const mult = window.__spatialGainVal ?? 1.0;
                  nativeSetVol.call(this, Math.max(0, Math.min(1, clamped * mult)));
                }
              }
            });
          }

          let sharedCtx = null;
          let sharedTap = null;
          let sharedPanner = null;
          let sharedFilter = null;
          let sharedMasterGain = null;
          window.__spatialBroadcastAudio = window.__spatialBroadcastAudio || false;

          const encodePcm24kBase64 = (inBuf, inRate) => {
            const ch0 = inBuf.getChannelData(0);
            const ch1 = inBuf.numberOfChannels > 1 ? inBuf.getChannelData(1) : ch0;
            const srcLen = ch0.length;
            const outRate = 24000;
            const outLen = Math.max(1, Math.floor((srcLen * outRate) / inRate));
            const bytes = new Uint8Array(outLen * 2);
            let nonZero = false;
            const ratio = inRate / outRate;
            for (let i = 0; i < outLen; i++) {
              const idx = Math.min(srcLen - 1, Math.floor(i * ratio));
              let s = (ch0[idx] + ch1[idx]) * 0.5;
              if (s > 1) s = 1;
              else if (s < -1) s = -1;
              const v = (s * 32767) | 0;
              if (v !== 0) nonZero = true;
              bytes[i * 2] = v & 0xff;
              bytes[i * 2 + 1] = (v >> 8) & 0xff;
            }
            if (!nonZero) return null;
            let bin = '';
            for (let i = 0; i < bytes.length; i++) {
              bin += String.fromCharCode(bytes[i]);
            }
            return btoa(bin);
          };

          const attachStreamTap = (ctx, tapNode) => {
            if (!ctx || !tapNode || tapNode.__spatialStreamTapped || !ctx.createScriptProcessor) return;
            try {
              const proc = ctx.createScriptProcessor(2048, 2, 1);
              const silent = ctx.createGain();
              silent.gain.value = 0;
              proc.onaudioprocess = (ev) => {
                if (!window.__spatialBroadcastAudio) return;
                const b64 = encodePcm24kBase64(ev.inputBuffer, ctx.sampleRate || 48000);
                if (b64) console.debug('__SPATIAL_STREAM_AUDIO__:' + b64);
              };
              tapNode.connect(proc);
              proc.connect(silent);
              silent.connect(ctx.destination);
              tapNode.__spatialStreamTapped = true;
            } catch (e) {}
          };

          const refreshStreamTaps = () => {
            if (!window.__spatialBroadcastAudio) return;
            if (sharedCtx && sharedTap) attachStreamTap(sharedCtx, sharedTap);
            ctxControllers.forEach(c => {
              if (c && c.ctx && c.tap) attachStreamTap(c.ctx, c.tap);
            });
          };

          const ensureSharedGraph = () => {
            if (isDrmSite) return false;
            if (sharedCtx) return true;
            const Ctx = window.AudioContext || window.webkitAudioContext;
            if (!Ctx) return false;
            try {
              sharedCtx = new Ctx();
              sharedCtx.__spatialInternal = true;
              sharedTap = sharedCtx.createGain();
              sharedPanner = sharedCtx.createStereoPanner();
              sharedFilter = sharedCtx.createBiquadFilter();
              sharedFilter.type = 'lowpass';
              sharedFilter.frequency.value = window.__spatialCutoffVal ?? 20000;
              sharedMasterGain = sharedCtx.createGain();
              sharedPanner.pan.value = window.__spatialPanVal || 0;
              sharedMasterGain.gain.value = window.__spatialGainVal ?? 1;
              sharedTap.connect(sharedPanner);
              sharedPanner.connect(sharedFilter);
              sharedFilter.connect(sharedMasterGain);
              sharedMasterGain.connect(sharedCtx.destination);
              if (window.__spatialBroadcastAudio) attachStreamTap(sharedCtx, sharedTap);
              return true;
            } catch (e) {
              sharedCtx = null;
              return false;
            }
          };

          const canWebAudioHook = (el) => {
            if (isDrmSite) return false;
            try {
              if (el.closest && el.closest('ytd-video-preview, #video-preview, #inline-preview-player, ytd-thumbnail-overlay-inline-playback-renderer')) return false;
              if (el.mediaKeys || el.__spatialEncrypted || el.srcObject) return false;
              const src = el.currentSrc || el.src || '';
              if (!src || src.startsWith('blob:') || src.startsWith('data:')) return true;
              if (el.crossOrigin) return true;
              try {
                const u = new URL(src, window.location.href);
                return u.origin === window.location.origin;
              } catch (e) {
                return true;
              }
            } catch (e) {
              return false;
            }
          };

          const hookMediaElement = (el) => {
            if (!el || !(el instanceof HTMLMediaElement)) return;
            el.__spatialSeen = true;
            mediaSet.add(el);
            if (!el.__spatialEncryptedHooked) {
              el.__spatialEncryptedHooked = true;
              el.addEventListener('encrypted', () => { el.__spatialEncrypted = true; }, { once: true });
            }
            if (!el.__spatialPlayHooked) {
              el.__spatialPlayHooked = true;
              const onPlay = () => {
                if (sharedCtx && sharedCtx.state === 'suspended') {
                  sharedCtx.resume().catch(() => {});
                }
                hookMediaElement(el);
              };
              el.addEventListener('play', onPlay);
              el.addEventListener('playing', onPlay);
              el.addEventListener('volumechange', onPlay);
            }
            if (typeof el.__spatialSiteVol !== 'number' && nativeGetVol) {
              el.__spatialSiteVol = nativeGetVol.call(el);
            }
            if (!el.__spatialPannerTried && !el.paused && !el.muted && canWebAudioHook(el) && ensureSharedGraph()) {
              el.__spatialPannerTried = true;
              try {
                if (sharedCtx.state === 'suspended') {
                  sharedCtx.resume().catch(() => {});
                }
                const source = sharedCtx.createMediaElementSource(el);
                const elemGain = sharedCtx.createGain();
                elemGain.gain.value = el.__spatialSiteVol ?? 1.0;
                source.connect(elemGain);
                elemGain.connect(sharedTap);
                el.__spatialElemGain = elemGain;
                el.__spatialPannerConnected = true;
              } catch (e) {
                el.__spatialPannerConnected = false;
              }
            }
            if (nativeSetVol) {
              const siteVol = el.__spatialSiteVol ?? 1.0;
              const activeWebAudio = el.__spatialPannerConnected && sharedCtx && sharedCtx.state === 'running' && !el.mediaKeys && !el.__spatialEncrypted;
              const mult = activeWebAudio ? 1.0 : (window.__spatialGainVal ?? 1.0);
              nativeSetVol.call(el, Math.max(0, Math.min(1, siteVol * mult)));
            }
          };

          const origPlay = HTMLMediaElement.prototype.play;
          HTMLMediaElement.prototype.play = function(...args) {
            hookMediaElement(this);
            if (sharedCtx && sharedCtx.state === 'suspended') {
              sharedCtx.resume().catch(() => {});
            }
            return origPlay.apply(this, args);
          };

          ['click', 'keydown', 'mousedown', 'pointerdown'].forEach(evt => {
            window.addEventListener(evt, () => {
              if (sharedCtx && sharedCtx.state === 'suspended') {
                sharedCtx.resume().catch(() => {});
              }
            }, { capture: true, passive: true });
          });

          if (!isDrmSite && window.AudioNode && AudioNode.prototype.connect) {
            const origConnect = AudioNode.prototype.connect;
            AudioNode.prototype.connect = function(dest, ...rest) {
              try {
                if (dest && this.context && !this.context.__spatialInternal && !(window.OfflineAudioContext && this.context instanceof window.OfflineAudioContext) && dest === this.context.destination) {
                  let ctrl = this.context.__spatialCtrl;
                  if (!ctrl && this.context.createStereoPanner && this.context.createGain) {
                    const tap = this.context.createGain();
                    const panner = this.context.createStereoPanner();
                    const filter = this.context.createBiquadFilter ? this.context.createBiquadFilter() : null;
                    if (filter) {
                      filter.type = 'lowpass';
                      filter.frequency.value = window.__spatialCutoffVal ?? 20000;
                    }
                    const gain = this.context.createGain();
                    panner.pan.value = window.__spatialPanVal || 0;
                    gain.gain.value = window.__spatialGainVal ?? 1;
                    origConnect.call(tap, panner);
                    if (filter) {
                      origConnect.call(panner, filter);
                      origConnect.call(filter, gain);
                    } else {
                      origConnect.call(panner, gain);
                    }
                    origConnect.call(gain, this.context.destination);
                    ctrl = { ctx: this.context, tap, panner, filter, gain };
                    this.context.__spatialCtrl = ctrl;
                    ctxControllers.add(ctrl);
                    if (window.__spatialBroadcastAudio) attachStreamTap(this.context, tap);
                  }
                  if (ctrl && this !== ctrl.gain && this !== ctrl.panner && this !== ctrl.filter && this !== ctrl.tap) {
                    return origConnect.call(this, ctrl.tap, ...rest);
                  }
                }
              } catch (e) {}
              return origConnect.call(this, dest, ...rest);
            };
          }

          const scanDomMedia = () => {
            try {
              const list = document.querySelectorAll('video, audio');
              for (let i = 0; i < list.length; i++) {
                hookMediaElement(list[i]);
              }
            } catch (e) {}
          };
          scanDomMedia();
          try {
            let scanPending = false;
            const nodeHasMedia = (node) => {
              if (!node || node.nodeType !== 1) return false;
              const tag = node.tagName;
              if (tag === 'VIDEO' || tag === 'AUDIO') return true;
              return !!(node.querySelector && node.querySelector('video, audio'));
            };
            const observer = new MutationObserver((mutations) => {
              if (scanPending) return;
              let foundMedia = false;
              for (let m = 0; m < mutations.length && !foundMedia; m++) {
                const added = mutations[m].addedNodes;
                if (!added || added.length === 0) continue;
                for (let n = 0; n < added.length; n++) {
                  if (nodeHasMedia(added[n])) {
                    foundMedia = true;
                    break;
                  }
                }
              }
              if (!foundMedia) return;
              scanPending = true;
              setTimeout(() => {
                scanPending = false;
                scanDomMedia();
              }, 500);
            });
            observer.observe(document.documentElement || document.body, { childList: true, subtree: true });
          } catch (e) {}

          try {
            window.addEventListener('message', (ev) => {
              try {
                const d = ev.data;
                if (!d) return;
                if (d.__spatialAudioRequest && ev.source && ev.source !== window) {
                  ev.source.postMessage({
                    __spatialAudioRelay: [
                      window.__spatialGainVal ?? 1.0,
                      window.__spatialPanVal ?? 0.0,
                      window.__spatialCutoffVal ?? 20000.0
                    ],
                    __spatialBroadcastAudio: !!window.__spatialBroadcastAudio
                  }, '*');
                  return;
                }
                if (typeof d.__spatialBroadcastAudio === 'boolean' && window.parent !== window) {
                  if (window.__spatialSetBroadcastAudio) window.__spatialSetBroadcastAudio(d.__spatialBroadcastAudio);
                }
                if (Array.isArray(d.__spatialAudioRelay) && window.parent !== window) {
                  if (window.__spatialSetAudio) window.__spatialSetAudio(d.__spatialAudioRelay[0], d.__spatialAudioRelay[1], d.__spatialAudioRelay[2]);
                }
              } catch (e) {}
            });
            if (window.parent !== window) {
              window.parent.postMessage({ __spatialAudioRequest: true }, '*');
            }
          } catch (e) {}

          window.__spatialSetBroadcastAudio = (enabled) => {
            window.__spatialBroadcastAudio = !!enabled;
            if (window.__spatialBroadcastAudio) refreshStreamTaps();
            try {
              const fr = window.frames;
              for (let i = 0; i < fr.length; i++) {
                try { fr[i].postMessage({ __spatialBroadcastAudio: !!enabled }, '*'); } catch (e) {}
              }
            } catch (e) {}
          };

          let lastDomScanMs = 0;
          window.__spatialSetAudio = (gain, pan, cutoff) => {
            const g = Math.max(0, Math.min(1, Number(gain) || 0));
            const p = Math.max(-1, Math.min(1, Number(pan) || 0));
            const c = Math.max(300, Math.min(22000, Number(cutoff) || 20000));
            window.__spatialGainVal = g;
            window.__spatialPanVal = p;
            window.__spatialCutoffVal = c;

            // Relay to child iframes via postMessage (safe, no native frame enumeration from Java)
            try {
              const fr = window.frames;
              for (let i = 0; i < fr.length; i++) {
                try { fr[i].postMessage({ __spatialAudioRelay: [g, p, c] }, '*'); } catch (e) {}
              }
            } catch (e) {}

            const nowMs = Date.now();
            if (nowMs - lastDomScanMs >= 1000) {
              lastDomScanMs = nowMs;
              try {
                const domMedia = document.querySelectorAll('video, audio');
                for (let i = 0; i < domMedia.length; i++) {
                  if (!domMedia[i].__spatialSeen) {
                    hookMediaElement(domMedia[i]);
                  }
                }
              } catch (e) {}
            }

            mediaSet.forEach(el => {
              if (!el || !el.isConnected) {
                mediaSet.delete(el);
                return;
              }
              if (nativeSetVol) {
                const siteVol = typeof el.__spatialSiteVol === 'number' ? el.__spatialSiteVol : 1.0;
                const activeWebAudio = el.__spatialPannerConnected && sharedCtx && sharedCtx.state === 'running' && !el.mediaKeys && !el.__spatialEncrypted;
                const mult = activeWebAudio ? 1.0 : g;
                try {
                  nativeSetVol.call(el, Math.max(0, Math.min(1, siteVol * mult)));
                } catch (e) {}
              }
            });

            if (sharedCtx && sharedPanner && sharedMasterGain) {
              if (sharedCtx.state === 'suspended') {
                sharedCtx.resume().catch(() => {});
              }
              const t = sharedCtx.currentTime;
              try {
                sharedPanner.pan.setValueAtTime(p, t);
              } catch (e) {
                sharedPanner.pan.value = p;
              }
              if (sharedFilter) {
                try {
                  sharedFilter.frequency.setValueAtTime(c, t);
                } catch (e) {
                  sharedFilter.frequency.value = c;
                }
              }
              try {
                sharedMasterGain.gain.setValueAtTime(g, t);
              } catch (e) {
                sharedMasterGain.gain.value = g;
              }
            }

            ctxControllers.forEach(ctrl => {
              try {
                const t = ctrl.ctx.currentTime;
                try {
                  ctrl.panner.pan.setValueAtTime(p, t);
                } catch (e) {
                  ctrl.panner.pan.value = p;
                }
                if (ctrl.filter) {
                  try {
                    ctrl.filter.frequency.setValueAtTime(c, t);
                  } catch (e) {
                    ctrl.filter.frequency.value = c;
                  }
                }
                try {
                  ctrl.gain.gain.setValueAtTime(g, t);
                } catch (e) {
                  ctrl.gain.gain.value = g;
                }
              } catch (e) {}
            });
          };
        })();
        """;

    static {
        Unsafe unsafeInstance = null;
        long offset = -1L;
        try {
            Field unsafeField = Unsafe.class.getDeclaredField("theUnsafe");
            unsafeField.setAccessible(true);
            unsafeInstance = (Unsafe) unsafeField.get(null);
            Field scancodeField = java.awt.event.KeyEvent.class.getDeclaredField("scancode");
            offset = unsafeInstance.objectFieldOffset(scancodeField);
        } catch (Throwable error) {
            error.printStackTrace();
        }
        UNSAFE = unsafeInstance;
        SCANCODE_FIELD_OFFSET = offset;
    }

    private SpatialBrowserKeyBridge() {}

    public static void handleKeyPress(MCEFBrowser browser, KeyEvent event) {
        int key = event.key();
        int mods = event.modifiers();
        boolean ctrl = (mods & InputConstants.MOD_CONTROL) != 0;
        boolean alt = (mods & InputConstants.MOD_ALT) != 0;
        boolean sup = (mods & InputConstants.MOD_SUPER) != 0;

        // Dispatch KEY_PRESSED with the real Win32 PS/2 scancode so jcef.dll MapVirtualKeyW succeeds
        dispatchAwtKeyEvent(browser, java.awt.event.KeyEvent.KEY_PRESSED, event);

        // Handle Ctrl+A / Ctrl+C / Ctrl+V / Ctrl+X / Ctrl+Z / Ctrl+Y via CefFrame
        if (ctrl && !alt && !sup) {
            handleCtrlShortcut(browser, key, (mods & InputConstants.MOD_SHIFT) != 0);
            return;
        }

        // Immediately dispatch KEY_TYPED for printable characters and Enter
        if (!ctrl && !alt && !sup) {
            int ch = toPrintableChar(event);
            if (ch != 0) {
                lastSynthesizedCodepoint = ch;
                lastSynthesizedAtMs = System.currentTimeMillis();
                browser.onCharTyped(new CharacterEvent(ch));
            }
        }
    }

    public static void handleKeyRelease(MCEFBrowser browser, KeyEvent event) {
        dispatchAwtKeyEvent(browser, java.awt.event.KeyEvent.KEY_RELEASED, event);
    }

    public static void handleCharTyped(MCEFBrowser browser, CharacterEvent event) {
        int cp = event.codepoint();
        if (cp == 0) return;

        // Skip duplicate if handleKeyPress already synthesized this exact character within 60ms
        long now = System.currentTimeMillis();
        if (cp == lastSynthesizedCodepoint && (now - lastSynthesizedAtMs) <= 60L) {
            lastSynthesizedCodepoint = 0;
            return;
        }

        browser.onCharTyped(event);
    }

    private static void dispatchAwtKeyEvent(MCEFBrowser browser, int awtEventId, KeyEvent event) {
        int sdlKey = event.key();
        int awtKeyCode = toAwtKeyCode(sdlKey);
        int awtMods = toAwtModifiers(event.modifiers());
        long winScancode = toWin32Scancode(sdlKey);
        int printable = toPrintableChar(event);
        char keyChar = (printable != 0) ? (char) printable : java.awt.event.KeyEvent.CHAR_UNDEFINED;
        int keyLocation = toAwtKeyLocation(sdlKey);

        java.awt.event.KeyEvent awtEvent = new java.awt.event.KeyEvent(
            DUMMY_COMPONENT,
            awtEventId,
            System.currentTimeMillis(),
            awtMods,
            awtKeyCode,
            keyChar,
            keyLocation
        );
        if (UNSAFE != null && SCANCODE_FIELD_OFFSET >= 0 && winScancode != 0) {
            UNSAFE.putLong(awtEvent, SCANCODE_FIELD_OFFSET, winScancode);
        }

        try {
            Method method = getSendKeyEventMethod(browser.getClass());
            if (method != null) {
                method.invoke(browser, awtEvent);
                return;
            }
        } catch (Throwable ignored) {
        }

        if (awtEventId == java.awt.event.KeyEvent.KEY_PRESSED) {
            browser.onKeyPressed(event);
        } else {
            browser.onKeyReleased(event);
        }
    }

    private static Method getSendKeyEventMethod(Class<?> browserClass) {
        Method cached = sendKeyEventMethod;
        if (cached != null) return cached;
        Class<?> curr = browserClass;
        while (curr != null) {
            try {
                Method m = curr.getDeclaredMethod("sendKeyEvent", java.awt.event.KeyEvent.class);
                m.setAccessible(true);
                sendKeyEventMethod = m;
                return m;
            } catch (NoSuchMethodException ignored) {
                curr = curr.getSuperclass();
            }
        }
        return null;
    }

    private static void handleCtrlShortcut(MCEFBrowser browser, int sdlKey, boolean shift) {
        try {
            Object frame = getActiveFrame(browser);
            if (frame == null) return;

            switch (sdlKey) {
                case InputConstants.KEY_A -> invokeNoArg(frame, "selectAll");
                case InputConstants.KEY_C -> invokeNoArg(frame, "copy");
                case InputConstants.KEY_V -> invokeNoArg(frame, "paste");
                case InputConstants.KEY_X -> invokeNoArg(frame, "cut");
                case InputConstants.KEY_Z -> invokeNoArg(frame, shift ? "redo" : "undo");
                case InputConstants.KEY_Y -> invokeNoArg(frame, "redo");
                default -> {}
            }
        } catch (Throwable ignored) {
        }
    }

    public static String getStreamingCompatJs() {
        return STREAMING_COMPAT_JS;
    }

    private static final String[] CEF_ARGS = {
        "--autoplay-policy=no-user-gesture-required",
        "--disable-features=EncryptedMediaHdcpPolicyCheck,PreloadMediaEngagementData,MediaEngagementBypassAutoplayPolicies,MediaFoundationD3D11VideoCapture,AllowWgcScreenCapturer,AllowWgcWindowCapturer,ZeroCopyTabCapture,WebGPU,WebGPUService,SkiaGraphite,Vulkan,SpareRendererForSitePerProcess",
        "--enable-features=PlatformHEVCDecoderSupport,AudioServiceOutOfProcess",
        "--disable-webgpu",
        "--user-agent=" + CHROME_USER_AGENT,
        "--disable-blink-features=AutomationControlled",
        "--allow-running-insecure-content",
        "--use-fake-ui-for-media-stream",
        "--renderer-process-limit=4",
        "--disable-background-networking",
        "--disable-component-update",
        "--disable-domain-reliability",
        "--disable-sync",
        "--metrics-recording-only",
        "--no-default-browser-check",
        "--no-first-run",
        "--disk-cache-size=104857600"
    };

    private static void applyCefSwitches(Object cmdLine) {
        if (cmdLine == null) return;
        for (String arg : CEF_ARGS) {
            int eq = arg.indexOf('=');
            if (eq > 2) {
                appendSwitchWithValue(cmdLine, arg.substring(2, eq), arg.substring(eq + 1));
            } else {
                appendSwitch(cmdLine, arg.substring(2));
            }
        }
    }

    public static synchronized void configureCefBeforeInit() {
        if (cefAppConfigured) return;
        cefAppConfigured = true;
        try {
            ClassLoader cl = MCEFApi.class.getClassLoader();
            Class<?> cefAppClass = Class.forName("org.cef.CefApp", false, cl);
            Class<?> appHandlerInterface = Class.forName("org.cef.handler.CefAppHandler", false, cl);

            Object appHandlerProxy = Proxy.newProxyInstance(
                cl,
                new Class<?>[]{appHandlerInterface},
                (proxyObj, method, args) -> {
                    String name = method.getName();
                    if ("stateHasChanged".equals(name)) {
                        patchCefAppSettingsAndArgs(cl, cefAppClass);
                        return null;
                    }
                    if ("onBeforeCommandLineProcessing".equals(name) && args != null && args.length >= 2) {
                        patchCefAppSettingsAndArgs(cl, cefAppClass);
                        applyCefSwitches(args[1]);
                        return null;
                    }
                    if ("onScheduleMessagePumpWork".equals(name) && args != null && args.length >= 1) {
                        try {
                            Method getInstance = cefAppClass.getMethod("getInstance");
                            Object cefApp = getInstance.invoke(null);
                            if (cefApp != null && args[0] instanceof Number delay) {
                                Method doWork = cefAppClass.getMethod("doMessageLoopWork", long.class);
                                doWork.invoke(cefApp, delay.longValue());
                            }
                        } catch (Throwable ignored) {
                        }
                        return null;
                    }
                    if (method.getReturnType() == boolean.class) {
                        return Boolean.FALSE;
                    }
                    return null;
                }
            );

            Method addAppHandler = cefAppClass.getMethod("addAppHandler", appHandlerInterface);
            addAppHandler.setAccessible(true);
            addAppHandler.invoke(null, appHandlerProxy);
            System.out.println("[SpatialWeb] Configured CEF playback & Chrome User-Agent handler");
        } catch (Throwable error) {
            error.printStackTrace();
        }
    }

    private static void patchCefAppSettingsAndArgs(ClassLoader cl, Class<?> cefAppClass) {
        try {
            Field selfField = cefAppClass.getDeclaredField("self");
            selfField.setAccessible(true);
            Object cefAppInstance = selfField.get(null);
            if (cefAppInstance == null) return;

            Class<?> adapterClass = Class.forName("org.cef.handler.CefAppHandlerAdapter", false, cl);
            Field argsField = adapterClass.getDeclaredField("args_");
            argsField.setAccessible(true);
            argsField.set(cefAppInstance, CEF_ARGS.clone());

            // Patch CefSettings on CefApp so user_agent_product ("MCEF-Modern/0") is replaced with empty string
            Field settingsField = cefAppClass.getDeclaredField("settings_");
            settingsField.setAccessible(true);
            Object settings = settingsField.get(cefAppInstance);
            if (settings != null) {
                Class<?> settingsClass = settings.getClass();
                setFieldIfPresent(settingsClass, settings, "user_agent", CHROME_USER_AGENT);
                setFieldIfPresent(settingsClass, settings, "user_agent_product", "");
                setFieldIfPresent(settingsClass, settings, "persist_session_cookies", Boolean.TRUE);

                Field rootCacheField = settingsClass.getField("root_cache_path");
                Object rootCache = rootCacheField.get(settings);
                if (rootCache instanceof String rc && !rc.isBlank()) {
                    Field cacheField = settingsClass.getField("cache_path");
                    Object curCache = cacheField.get(settings);
                    if (curCache == null || (curCache instanceof String s && s.isBlank())) {
                        cacheField.set(settings, rc);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void setFieldIfPresent(Class<?> cls, Object instance, String fieldName, Object value) {
        try {
            Field f = cls.getField(fieldName);
            f.setAccessible(true);
            f.set(instance, value);
        } catch (Throwable ignored) {
        }
    }

    private static void appendSwitch(Object cmdLine, String name) {
        try {
            Method m = cmdLine.getClass().getMethod("appendSwitch", String.class);
            m.setAccessible(true);
            m.invoke(cmdLine, name);
        } catch (Throwable ignored) {
        }
    }

    private static void appendSwitchWithValue(Object cmdLine, String name, String value) {
        try {
            Method m = cmdLine.getClass().getMethod("appendSwitchWithValue", String.class, String.class);
            m.setAccessible(true);
            m.invoke(cmdLine, name, value);
        } catch (Throwable ignored) {
        }
    }

    private static boolean handleBridgeSignal(Object cefBrowser, String msg) {
        if (msg == null) return false;
        if ("__SPATIAL_INPUT_FOCUS__:1".equals(msg)) {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null) {
                mc.execute(() -> SpatialManager.onBrowserTextInputFocus(cefBrowser, true));
            }
            return true;
        } else if ("__SPATIAL_INPUT_FOCUS__:0".equals(msg)) {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null) {
                mc.execute(() -> SpatialManager.onBrowserTextInputFocus(cefBrowser, false));
            }
            return true;
        } else if ("__SPATIAL_POINTER_LOCK__:1".equals(msg)) {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null) {
                mc.execute(() -> SpatialManager.onBrowserPointerLock(cefBrowser, true));
            }
            return true;
        } else if ("__SPATIAL_POINTER_LOCK__:0".equals(msg)) {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null) {
                mc.execute(() -> SpatialManager.onBrowserPointerLock(cefBrowser, false));
            }
            return true;
        } else if ("__SPATIAL_CANVAS_CLICK__:1".equals(msg)) {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null) {
                mc.execute(() -> SpatialManager.onBrowserCanvasClick(cefBrowser));
            }
            return true;
        } else if (msg.startsWith("__SPATIAL_CURSOR_HIDDEN__:")) {
            boolean hidden = "1".equals(msg.substring("__SPATIAL_CURSOR_HIDDEN__:".length()).trim());
            Minecraft mc = Minecraft.getInstance();
            if (mc != null) {
                mc.execute(() -> SpatialManager.onBrowserCursorHidden(cefBrowser, hidden));
            }
            return true;
        } else if (msg.startsWith("__SPATIAL_MEDIA__:")) {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null) {
                String data = msg.substring("__SPATIAL_MEDIA__:".length());
                mc.execute(() -> SpatialManager.onBrowserMediaState(cefBrowser, data));
            }
            return true;
        } else if (msg.startsWith("__SPATIAL_STREAM_AUDIO__:")) {
            try {
                byte[] pcm = java.util.Base64.getDecoder().decode(msg.substring("__SPATIAL_STREAM_AUDIO__:".length()));
                SpatialStreamManager.onBrowserAudio(cefBrowser, pcm);
            } catch (Throwable ignored) {}
            return true;
        }
        return false;
    }

    public static void installFocusTracker(MCEFBrowser browser) {
        if (browser == null || displayHandlerRegistered) return;
        try {
            Object client = invokeNoArg(browser, "getClient");
            if (client == null) return;
            ClassLoader cl = client.getClass().getClassLoader();

            // 1. DisplayHandler (focus tracking + live URL bar updates)
            Class<?> displayHandlerInterface = Class.forName("org.cef.handler.CefDisplayHandler", false, cl);
            Object displayProxy = Proxy.newProxyInstance(
                cl,
                new Class<?>[]{displayHandlerInterface},
                (proxyObj, method, args) -> {
                    String name = method.getName();
                    if ("onConsoleMessage".equals(name) && args != null && args.length >= 3) {
                        Object cefBrowser = args[0];
                        String msg = args[2] instanceof String s ? s : null;
                        return handleBridgeSignal(cefBrowser, msg);
                    } else if ("onTitleChange".equals(name) && args != null && args.length >= 2) {
                        Object cefBrowser = args[0];
                        String title = args[1] instanceof String s ? s : null;
                        if (title != null && title.startsWith("__SPATIAL_BRIDGE__:")) {
                            String payload = title.substring("__SPATIAL_BRIDGE__:".length());
                            int pipe = payload.lastIndexOf('|');
                            if (pipe > 0) {
                                payload = payload.substring(0, pipe);
                            }
                            handleBridgeSignal(cefBrowser, payload);
                        }
                        return null;
                    } else if ("onAddressChange".equals(name) && args != null && args.length >= 3) {
                        Object cefBrowser = args[0];
                        Object frame = args[1];
                        String url = args[2] instanceof String s ? s : null;
                        boolean isMain = true;
                        if (frame != null) {
                            Object mainRes = invokeNoArg(frame, "isMain");
                            if (mainRes instanceof Boolean b) {
                                isMain = b;
                            }
                        }
                        if (isMain && url != null && !url.isBlank()) {
                            Minecraft mc = Minecraft.getInstance();
                            if (mc != null) {
                                mc.execute(() -> SpatialManager.onBrowserAddressChange(cefBrowser, url));
                            }
                        }
                        return null;
                    }
                    if (method.getReturnType() == boolean.class) {
                        return Boolean.FALSE;
                    }
                    return null;
                }
            );
            Method addDisplayHandler = client.getClass().getMethod("addDisplayHandler", displayHandlerInterface);
            addDisplayHandler.setAccessible(true);
            addDisplayHandler.invoke(client, displayProxy);

            // 2. LifeSpanHandler: suppress external OS popup windows on streaming sites while routing legitimate
            // same-domain / OAuth / search popups directly into the in-world screen
            Class<?> lifeSpanHandlerInterface = Class.forName("org.cef.handler.CefLifeSpanHandler", false, cl);
            Object lifeSpanProxy = Proxy.newProxyInstance(
                cl,
                new Class<?>[]{lifeSpanHandlerInterface},
                (proxyObj, method, args) -> {
                    String name = method.getName();
                    if ("onBeforePopup".equals(name) && args != null && args.length >= 3) {
                        Object cefBrowser = args[0];
                        String targetUrl = args[2] instanceof String s ? s : null;
                        if (cefBrowser != null && targetUrl != null && !targetUrl.isBlank()) {
                            Object curUrlObj = invokeNoArg(cefBrowser, "getURL");
                            String currentUrl = curUrlObj instanceof String s ? s : "";
                            if (shouldAllowMainFramePopupNavigation(currentUrl, targetUrl)) {
                                try {
                                    Method loadM = cefBrowser.getClass().getMethod("loadURL", String.class);
                                    loadM.setAccessible(true);
                                    loadM.invoke(cefBrowser, targetUrl);
                                } catch (Throwable ignored) {
                                }
                            }
                        }
                        // Always return TRUE to cancel spawning an external OS popup window
                        return Boolean.TRUE;
                    }
                    if (method.getReturnType() == boolean.class) {
                        return Boolean.FALSE;
                    }
                    return null;
                }
            );
            Method addLifeSpanHandler = client.getClass().getMethod("addLifeSpanHandler", lifeSpanHandlerInterface);
            addLifeSpanHandler.setAccessible(true);
            addLifeSpanHandler.invoke(client, lifeSpanProxy);

            // 3. LoadHandler: inject streaming & popup compatibility script on frame load start and end
            Class<?> loadHandlerInterface = Class.forName("org.cef.handler.CefLoadHandler", false, cl);
            Object loadProxy = Proxy.newProxyInstance(
                cl,
                new Class<?>[]{loadHandlerInterface},
                (proxyObj, method, args) -> {
                    String name = method.getName();
                    if (("onLoadStart".equals(name) || "onLoadEnd".equals(name)) && args != null && args.length >= 2) {
                        Object frame = args[1];
                        if (frame != null) {
                            try {
                                if (!isFrameValid(frame)) return null;
                                Method exec = executeJsMethod;
                                if (exec == null) {
                                    exec = frame.getClass().getMethod("executeJavaScript", String.class, String.class, int.class);
                                    exec.setAccessible(true);
                                    executeJsMethod = exec;
                                }
                                String frameUrl = String.valueOf(invokeNoArg(frame, "getURL")).toLowerCase(java.util.Locale.ROOT);
                                boolean isYouTube = frameUrl.contains("youtube.com") || frameUrl.contains("youtu.be");
                                exec.invoke(frame, getStreamingCompatJs(), "spatialweb://streaming-compat", 0);
                                exec.invoke(frame, SPATIAL_AUDIO_INIT_JS, "spatialweb://spatial-audio-init", 0);
                                if (!isYouTube) {
                                    exec.invoke(frame, WALLPAPER_MODE_JS, "spatialweb://wallpaper-mode", 0);
                                }
                                if (!isYouTube) {
                                    String earlyMicState = SpatialVoiceMicBridge.getEarlyStateJs(args[0]);
                                    if (!earlyMicState.isEmpty()) {
                                        exec.invoke(frame, earlyMicState, "spatialweb://virtual-mic-early", 0);
                                    }
                                    String earlyCamState = SpatialVoiceCamBridge.getEarlyStateJs(args[0]);
                                    if (!earlyCamState.isEmpty()) {
                                        exec.invoke(frame, earlyCamState, "spatialweb://virtual-cam-early", 0);
                                    }
                                    exec.invoke(frame, VIRTUAL_MIC_JS, "spatialweb://virtual-mic", 0);
                                }
                                if ("onLoadEnd".equals(name)) {
                                    exec.invoke(frame, FOCUS_TRACKER_JS, "spatialweb://focus-tracker", 0);
                                    Object cefBrowser = args[0];
                                    if (cefBrowser != null && SpatialStreamManager.isCefBrowserBroadcasting(cefBrowser)) {
                                        exec.invoke(frame, "if (window.__spatialSetBroadcastAudio) window.__spatialSetBroadcastAudio(true); else window.__spatialBroadcastAudio = true;", "spatialweb://broadcast-audio", 0);
                                    }
                                    Minecraft mc = Minecraft.getInstance();
                                    if (mc != null && cefBrowser != null && !isYouTube) {
                                        mc.execute(() -> {
                                            SpatialVoiceMicBridge.syncForCefBrowser(cefBrowser);
                                            SpatialVoiceCamBridge.syncForCefBrowser(cefBrowser);
                                        });
                                    }
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    } else if ("onLoadError".equals(name) && args != null && args.length >= 5) {
                        String failedUrl = String.valueOf(args[4]);
                        String errText = String.valueOf(args[3]);
                        boolean isMain = true;
                        if (args[1] != null) {
                            Object mainRes = invokeNoArg(args[1], "isMain");
                            if (mainRes instanceof Boolean b) isMain = b;
                        }
                        if ((isMain && !("ERR_ABORTED".equals(errText) && "about:blank".equals(failedUrl)))
                            || !"ERR_ABORTED".equals(errText)) {
                            System.err.println("[SpatialWeb Browser LoadError] url=" + failedUrl + " code=" + args[2] + " text=" + errText);
                        }
                    }
                    return null;
                }
            );
            Method addLoadHandler = client.getClass().getMethod("addLoadHandler", loadHandlerInterface);
            addLoadHandler.setAccessible(true);
            addLoadHandler.invoke(client, loadProxy);

            // 4. RequestHandler: normalize Sec-CH-UA / User-Agent headers for Instagram & Google Drive,
            // and auto-recover if a renderer process crashes or freezes.
            try {
                Class<?> requestHandlerInterface = Class.forName("org.cef.handler.CefRequestHandler", false, cl);
                Class<?> resourceHandlerInterface = Class.forName("org.cef.handler.CefResourceRequestHandler", false, cl);
                Object resourceProxy = Proxy.newProxyInstance(
                    cl,
                    new Class<?>[]{resourceHandlerInterface},
                    (proxyObj, method, args) -> {
                        String name = method.getName();
                        if ("hashCode".equals(name) && (args == null || args.length == 0)) return System.identityHashCode(proxyObj);
                        if ("equals".equals(name) && args != null && args.length == 1) return proxyObj == args[0];
                        if ("toString".equals(name) && (args == null || args.length == 0)) return "SpatialWebResourceRequestHandler";
                        if ("onBeforeResourceLoad".equals(name) && args != null && args.length >= 3) {
                            Object request = args[2];
                            if (request != null) {
                                try {
                                    String reqUrl = String.valueOf(invokeNoArg(request, "getURL")).toLowerCase(java.util.Locale.ROOT);
                                    // Only normalize headers where it is needed (Instagram / Google Drive).
                                    // Never touch YouTube / googlevideo traffic.
                                    boolean needsHeaders = reqUrl.contains("instagram.com") || reqUrl.contains("cdninstagram.com")
                                        || reqUrl.contains("drive.google.com") || reqUrl.contains("docs.google.com");
                                    if (needsHeaders) {
                                        Method setHdr = request.getClass().getMethod("setHeaderByName", String.class, String.class, boolean.class);
                                        setHdr.setAccessible(true);
                                        setHdr.invoke(request, "Sec-CH-UA", "\"Not(A:Brand\";v=\"8\", \"Chromium\";v=\"152\", \"Google Chrome\";v=\"152\"", true);
                                        setHdr.invoke(request, "Sec-CH-UA-Mobile", "?0", true);
                                        setHdr.invoke(request, "Sec-CH-UA-Platform", "\"Windows\"", true);
                                        setHdr.invoke(request, "User-Agent", CHROME_USER_AGENT, true);
                                    }
                                } catch (Throwable ignored) {}
                            }
                            return Boolean.FALSE;
                        }
                        if (method.getReturnType() == boolean.class) {
                            return Boolean.FALSE;
                        }
                        return null;
                    }
                );

                Object requestProxy = Proxy.newProxyInstance(
                    cl,
                    new Class<?>[]{requestHandlerInterface},
                    (proxyObj, method, args) -> {
                        String name = method.getName();
                        if ("hashCode".equals(name) && (args == null || args.length == 0)) return System.identityHashCode(proxyObj);
                        if ("equals".equals(name) && args != null && args.length == 1) return proxyObj == args[0];
                        if ("toString".equals(name) && (args == null || args.length == 0)) return "SpatialWebRequestHandler";
                        if ("getResourceRequestHandler".equals(name)) {
                            try {
                                if (args != null && args.length >= 3 && args[2] != null) {
                                    String u = String.valueOf(invokeNoArg(args[2], "getURL")).toLowerCase(java.util.Locale.ROOT);
                                    if (!(u.contains("instagram.com") || u.contains("cdninstagram.com")
                                        || u.contains("drive.google.com") || u.contains("docs.google.com"))) {
                                        return null; // default handling for everything else (YouTube etc.)
                                    }
                                }
                            } catch (Throwable ignored) {}
                            return resourceProxy;
                        }
                        if ("onRenderProcessTerminated".equals(name) && args != null && args.length >= 2) {
                            Object cefBrowser = args[0];
                            Object status = args[1];
                            long now = System.currentTimeMillis();
                            long lastCrash = LAST_RENDER_CRASH_MS.getAndSet(now);
                            int burst = (now - lastCrash < 30_000L) ? RENDER_CRASH_BURST.incrementAndGet() : 1;
                            if (now - lastCrash >= 30_000L) {
                                RENDER_CRASH_BURST.set(1);
                            }
                            String crashUrl = cefBrowser != null ? String.valueOf(invokeNoArg(cefBrowser, "getURL")) : "";
                            if (burst <= 3) {
                                System.err.println("[SpatialWeb] Renderer process terminated (status=" + status + ", burst=" + burst + ", url=" + crashUrl + "), reloading page...");
                                if (cefBrowser != null) {
                                    try {
                                        Method reloadM = cefBrowser.getClass().getMethod("reload");
                                        reloadM.setAccessible(true);
                                        reloadM.invoke(cefBrowser);
                                    } catch (Throwable ignored) {}
                                }
                            } else {
                                System.err.println("[SpatialWeb] Renderer process terminated repeatedly (status=" + status + "), pausing auto-reload to avoid loop.");
                            }
                            return null;
                        }
                        if (method.getReturnType() == boolean.class) {
                            return Boolean.FALSE;
                        }
                        return null;
                    }
                );
                Method addRequestHandler = client.getClass().getMethod("addRequestHandler", requestHandlerInterface);
                addRequestHandler.setAccessible(true);
                addRequestHandler.invoke(client, requestProxy);
            } catch (Throwable reqErr) {
                System.err.println("[SpatialWeb] Could not register CefRequestHandler: " + reqErr.getMessage());
            }

            displayHandlerRegistered = true;
        } catch (Throwable error) {
            error.printStackTrace();
        }
    }

    private static boolean shouldAllowMainFramePopupNavigation(String currentUrl, String targetUrl) {
        String lowerTarget = targetUrl.toLowerCase(Locale.ROOT).trim();
        if (!lowerTarget.startsWith("http://") && !lowerTarget.startsWith("https://")) {
            return false;
        }
        try {
            String targetHost = getBaseDomain(URI.create(targetUrl).getHost());
            String currentHost = currentUrl != null && !currentUrl.isBlank()
                ? getBaseDomain(URI.create(currentUrl).getHost())
                : "";
            if (targetHost.isEmpty()) return false;

            // Always allow same-site popups
            if (!currentHost.isEmpty() && targetHost.equals(currentHost)) {
                return true;
            }
            // Allow navigating from search engines to any clicked result
            if (currentHost.equals("google.com") || currentHost.equals("bing.com")
                || currentHost.equals("duckduckgo.com") || currentHost.equals("yahoo.com")
                || currentHost.equals("brave.com") || currentHost.startsWith("google.")) {
                return true;
            }
            // Allow known OAuth / login / mainstream media domains
            return targetHost.equals("google.com")
                || targetHost.equals("googleusercontent.com")
                || targetHost.equals("gstatic.com")
                || targetHost.equals("spotify.com")
                || targetHost.equals("scdn.co")
                || targetHost.equals("spotifycdn.com")
                || targetHost.equals("facebook.com")
                || targetHost.equals("fbcdn.net")
                || targetHost.equals("crunchyroll.com")
                || targetHost.equals("youtube.com")
                || targetHost.equals("youtu.be")
                || targetHost.equals("twitch.tv")
                || targetHost.equals("netflix.com")
                || targetHost.equals("disneyplus.com")
                || targetHost.equals("hidive.com")
                || targetHost.equals("bilibili.tv")
                || targetHost.equals("github.com")
                || targetHost.equals("discord.com")
                || targetHost.equals("reddit.com")
                || targetHost.equals("twitter.com")
                || targetHost.equals("x.com")
                || targetHost.equals("instagram.com")
                || targetHost.equals("cdninstagram.com")
                || targetHost.equals("threads.net");
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String getBaseDomain(String host) {
        if (host == null || host.isBlank()) return "";
        String clean = host.toLowerCase(Locale.ROOT).trim();
        if (clean.startsWith("www.")) clean = clean.substring(4);
        String[] parts = clean.split("\\.");
        if (parts.length >= 2) {
            return parts[parts.length - 2] + "." + parts[parts.length - 1];
        }
        return clean;
    }

    private static final String VIRTUAL_MIC_JS = """
        (() => {
          if (window.location && window.location.protocol === 'about:') return;
          if (window.__spatialVirtualMicInstalled) return;
          window.__spatialVirtualMicInstalled = true;
          window.__spatialVoiceMicEnabled = window.__spatialVoiceMicEnabled || false;
          window.__spatialVoiceMicPort = window.__spatialVoiceMicPort || 0;
          window.__spatialVoiceCamEnabled = window.__spatialVoiceCamEnabled || false;

          if (navigator.permissions && navigator.permissions.query) {
            try {
              const origPermQuery = navigator.permissions.query.bind(navigator.permissions);
              navigator.permissions.query = async (desc) => {
                const name = desc && desc.name ? String(desc.name).toLowerCase() : '';
                if ((name === 'microphone' && window.__spatialVoiceMicEnabled) ||
                    (name === 'camera' && window.__spatialVoiceCamEnabled)) {
                  return {
                    state: 'granted',
                    name: desc.name,
                    onchange: null,
                    addEventListener() {},
                    removeEventListener() {},
                    dispatchEvent() { return false; }
                  };
                }
                return origPermQuery(desc);
              };
            } catch (e) {}
          }

          if (!navigator.mediaDevices) return;
          const origEnum = navigator.mediaDevices.enumerateDevices
            ? navigator.mediaDevices.enumerateDevices.bind(navigator.mediaDevices)
            : null;
          const origGum = navigator.mediaDevices.getUserMedia
            ? navigator.mediaDevices.getUserMedia.bind(navigator.mediaDevices)
            : null;

          const RING_SIZE = 32768;
          const PREBUFFER_SAMPLES = 960; // 20ms jitter buffer at 48kHz
          const MAX_LATENCY_SAMPLES = 5760; // 120ms cap
          const activeMicSinks = new Set();

          function pushSamplesToSink(sink, floats) {
            if (!sink || sink.closed) return;
            if (sink.ctx && sink.ctx.state === 'suspended') {
              sink.ctx.resume().catch(() => {});
            }
            if (sink.workletPort) {
              const copy = new Float32Array(floats);
              sink.workletPort.postMessage(copy, [copy.buffer]);
              return;
            }
            for (let i = 0; i < floats.length; i++) {
              if (sink.buffered >= RING_SIZE) {
                sink.readIdx = (sink.readIdx + 1) % RING_SIZE;
                sink.buffered--;
              }
              sink.ring[sink.writeIdx] = floats[i];
              sink.writeIdx = (sink.writeIdx + 1) % RING_SIZE;
              sink.buffered++;
            }
            if (sink.buffered > MAX_LATENCY_SAMPLES) {
              const drop = sink.buffered - (PREBUFFER_SAMPLES + 480);
              sink.readIdx = (sink.readIdx + drop) % RING_SIZE;
              sink.buffered -= drop;
            }
            if (!sink.playing && sink.buffered >= PREBUFFER_SAMPLES) {
              sink.playing = true;
              sink.underrunCount = 0;
            }
          }

          window.__spatialPushMicPcm = (b64) => {
            if (!window.__spatialVoiceMicEnabled || !b64) return;
            try {
              const bin = atob(b64);
              const bytes = new Uint8Array(bin.length);
              for (let i = 0; i < bin.length; i++) {
                bytes[i] = bin.charCodeAt(i);
              }
              const evenLen = bytes.length & ~1;
              if (evenLen > 0) {
                const int16Arr = new Int16Array(bytes.buffer, 0, evenLen / 2);
                const floats = new Float32Array(int16Arr.length);
                for (let i = 0; i < int16Arr.length; i++) {
                  floats[i] = int16Arr[i] / 32768.0;
                }
                activeMicSinks.forEach((sink) => pushSamplesToSink(sink, floats));
              }
            } catch (e) {}
            try {
              const fr = window.frames;
              for (let i = 0; i < fr.length; i++) {
                try { fr[i].postMessage({ __spatialMicPcmRelay: b64 }, '*'); } catch (e) {}
              }
            } catch (e) {}
          };

          window.addEventListener('message', (ev) => {
            const d = ev && ev.data;
            if (!d || typeof d !== 'object') return;
            if (typeof d.__spatialMicPcmRelay === 'string' && window.__spatialPushMicPcm) {
              window.__spatialPushMicPcm(d.__spatialMicPcmRelay);
            } else if (typeof d.__spatialMicEnableRelay === 'boolean') {
              window.__spatialVoiceMicEnabled = d.__spatialMicEnableRelay;
            } else if (typeof d.__spatialCamFrameRelay === 'string' && window.__spatialPushCamFrame) {
              window.__spatialPushCamFrame(d.__spatialCamFrameRelay);
            } else if (d.__spatialCamStateRelay && typeof d.__spatialCamStateRelay === 'object') {
              window.__spatialVoiceCamEnabled = !!d.__spatialCamStateRelay.enabled;
              if (typeof d.__spatialCamStateRelay.fps === 'number' && window.__spatialUpdateCamFps) {
                window.__spatialUpdateCamFps(d.__spatialCamStateRelay.fps);
              }
              if (!window.__spatialVoiceCamEnabled && window.__spatialPushCamBlack) {
                window.__spatialPushCamBlack();
              }
            } else if (d.__spatialCamBlackRelay && window.__spatialPushCamBlack) {
              window.__spatialPushCamBlack();
            }
          });

          function configureVirtualAudioTrack(track) {
            if (!track) return;
            try {
              Object.defineProperty(track, 'label', { get: () => 'Simple Voice Chat (In-Game)', configurable: true });
            } catch (e) {}
            const origGetSettings = track.getSettings ? track.getSettings.bind(track) : () => ({});
            track.getSettings = () => ({
              ...origGetSettings(),
              autoGainControl: false,
              noiseSuppression: false,
              echoCancellation: false,
              channelCount: 1,
              sampleRate: 48000,
              deviceId: 'spatialweb-voicechat-mic',
              groupId: 'spatialweb'
            });
            track.getCapabilities = () => ({
              deviceId: 'spatialweb-voicechat-mic',
              groupId: 'spatialweb',
              channelCount: { min: 1, max: 1 },
              sampleRate: { min: 48000, max: 48000 },
              autoGainControl: [false],
              echoCancellation: [false],
              noiseSuppression: [false]
            });
            track.getConstraints = () => ({ deviceId: 'spatialweb-voicechat-mic' });
            track.applyConstraints = async () => {};
          }

          function attachScriptProcessorFallback(sink, ctx, dest) {
            if (sink.closed || sink.proc) return;
            const proc = ctx.createScriptProcessor(1024, 1, 1);
            const silentOsc = ctx.createConstantSource ? ctx.createConstantSource() : null;
            const silentGain = ctx.createGain();
            silentGain.gain.value = 0.0;
            if (silentOsc) {
              silentOsc.offset.value = 0.0;
              silentOsc.connect(silentGain);
              silentGain.connect(proc);
              try { silentOsc.start(); } catch (e) {}
            }
            proc.onaudioprocess = (ev) => {
              const out = ev.outputBuffer.getChannelData(0);
              for (let i = 0; i < out.length; i++) {
                if (sink.playing && sink.buffered > 0) {
                  const s = sink.ring[sink.readIdx];
                  sink.readIdx = (sink.readIdx + 1) % RING_SIZE;
                  sink.buffered--;
                  sink.lastSample = s;
                  sink.underrunCount = 0;
                  out[i] = s;
                } else {
                  if (sink.playing) {
                    sink.underrunCount++;
                    if (sink.underrunCount > 256) {
                      sink.playing = false;
                    }
                  }
                  sink.lastSample *= 0.92;
                  out[i] = Math.abs(sink.lastSample) < 1e-6 ? (Math.random() - 0.5) * 1e-6 : sink.lastSample;
                }
              }
            };
            proc.connect(dest);
            sink.proc = proc;
            sink.silentOsc = silentOsc;
            sink.silentGain = silentGain;
          }

          function createVirtualMicStream() {
            const AudioCtx = window.AudioContext || window.webkitAudioContext;
            const ctx = new AudioCtx({ sampleRate: 48000 });
            ctx.__spatialInternal = true;
            if (ctx.state === 'suspended') {
              ctx.resume().catch(() => {});
            }
            const dest = ctx.createMediaStreamDestination();
            const sink = {
              ctx,
              dest,
              ring: new Float32Array(RING_SIZE),
              writeIdx: 0,
              readIdx: 0,
              buffered: 0,
              playing: false,
              underrunCount: 0,
              lastSample: 0,
              workletPort: null,
              workletNode: null,
              proc: null,
              silentOsc: null,
              silentGain: null,
              closed: false
            };
            activeMicSinks.add(sink);

            dest.stream.getAudioTracks().forEach((track) => {
              configureVirtualAudioTrack(track);
              const cleanup = () => {
                if (sink.closed) return;
                sink.closed = true;
                activeMicSinks.delete(sink);
                try { if (sink.silentOsc) sink.silentOsc.stop(); } catch (e) {}
                try { if (sink.proc) sink.proc.disconnect(); } catch (e) {}
                try { if (sink.workletNode) sink.workletNode.disconnect(); } catch (e) {}
                try { ctx.close(); } catch (e) {}
              };
              track.addEventListener('ended', cleanup);
              const origStop = track.stop ? track.stop.bind(track) : null;
              if (origStop) {
                track.stop = () => {
                  origStop();
                  cleanup();
                };
              }
            });

            // Try AudioWorklet on real-time audio thread first; fallback to retained ScriptProcessor(1024) if CSP blocks blob:
            let usedWorklet = false;
            if (ctx.audioWorklet) {
              try {
                const workletSrc = `
                  class SpatialMicProc extends AudioWorkletProcessor {
                    constructor() {
                      super();
                      this.RING = 32768;
                      this.PREBUF = 960;
                      this.MAXLAT = 5760;
                      this.ring = new Float32Array(this.RING);
                      this.w = 0; this.r = 0; this.buf = 0;
                      this.playing = false; this.underrun = 0; this.last = 0;
                      this.port.onmessage = (e) => {
                        const arr = e.data;
                        for (let i = 0; i < arr.length; i++) {
                          if (this.buf >= this.RING) { this.r = (this.r + 1) % this.RING; this.buf--; }
                          this.ring[this.w] = arr[i];
                          this.w = (this.w + 1) % this.RING;
                          this.buf++;
                        }
                        if (this.buf > this.MAXLAT) {
                          const d = this.buf - (this.PREBUF + 480);
                          this.r = (this.r + d) % this.RING;
                          this.buf -= d;
                        }
                        if (!this.playing && this.buf >= this.PREBUF) {
                          this.playing = true;
                          this.underrun = 0;
                        }
                      };
                    }
                    process(inputs, outputs) {
                      const out = outputs[0][0];
                      if (!out) return true;
                      for (let i = 0; i < out.length; i++) {
                        if (this.playing && this.buf > 0) {
                          const s = this.ring[this.r];
                          this.r = (this.r + 1) % this.RING;
                          this.buf--;
                          this.last = s;
                          this.underrun = 0;
                          out[i] = s;
                        } else {
                          if (this.playing) {
                            this.underrun++;
                            if (this.underrun > 256) this.playing = false;
                          }
                          this.last *= 0.92;
                          out[i] = Math.abs(this.last) < 1e-6 ? (Math.random() - 0.5) * 1e-6 : this.last;
                        }
                      }
                      return true;
                    }
                  }
                  registerProcessor('spatial-mic-proc', SpatialMicProc);
                `;
                const blobUrl = URL.createObjectURL(new Blob([workletSrc], { type: 'application/javascript' }));
                usedWorklet = true;
                ctx.audioWorklet.addModule(blobUrl).then(() => {
                  URL.revokeObjectURL(blobUrl);
                  if (sink.closed) return;
                  const node = new AudioWorkletNode(ctx, 'spatial-mic-proc', { numberOfInputs: 0, numberOfOutputs: 1, outputChannelCount: [1] });
                  sink.workletNode = node;
                  sink.workletPort = node.port;
                  node.connect(dest);
                  if (sink.buffered > 0) {
                    const flush = new Float32Array(sink.buffered);
                    for (let i = 0; i < flush.length; i++) {
                      flush[i] = sink.ring[sink.readIdx];
                      sink.readIdx = (sink.readIdx + 1) % RING_SIZE;
                    }
                    sink.buffered = 0;
                    node.port.postMessage(flush, [flush.buffer]);
                  }
                }).catch(() => {
                  try { URL.revokeObjectURL(blobUrl); } catch (e) {}
                  sink.workletPort = null;
                  attachScriptProcessorFallback(sink, ctx, dest);
                });
              } catch (e) {
                usedWorklet = false;
              }
            }
            if (!usedWorklet) {
              attachScriptProcessorFallback(sink, ctx, dest);
            }
            return dest.stream;
          }

          // Virtual Webcam (<canvas>.captureStream + off-main-thread decode & latest-frame coalescing)
          let camCanvas = null;
          let camCtx = null;
          let camImg = null;
          let camLastSource = null;
          let camLoading = false;
          let pendingCamB64 = null;
          const activeCamTracks = new Set();

          function ensureCamCanvas() {
            if (!camCanvas) {
              if (!document || !document.createElement) return null;
              const c = document.createElement('canvas');
              if (!c || typeof c.getContext !== 'function') return null;
              camCanvas = c;
              camCanvas.width = 1280;
              camCanvas.height = 720;
              camCtx = camCanvas.getContext('2d', { alpha: false, desynchronized: true });
              if (camCtx) {
                camCtx.fillStyle = '#000000';
                camCtx.fillRect(0, 0, camCanvas.width, camCanvas.height);
              }
            }
            return camCanvas;
          }

          let lastCamDrawMs = 0;
          let camKeepAliveTimer = null;

          function requestCamTrackFrames() {
            activeCamTracks.forEach((t) => {
              try {
                if (t && t.readyState === 'live' && typeof t.requestFrame === 'function') {
                  t.requestFrame();
                }
              } catch (e) {}
            });
          }

          window.__spatialPushCamBlack = () => {
            pendingCamB64 = null;
            if (camCtx && camCanvas) {
              camCtx.fillStyle = '#000000';
              camCtx.fillRect(0, 0, camCanvas.width, camCanvas.height);
              lastCamDrawMs = Date.now();
              requestCamTrackFrames();
            }
            try {
              const fr = window.frames;
              for (let i = 0; i < fr.length; i++) {
                try { fr[i].postMessage({ __spatialCamBlackRelay: true }, '*'); } catch (e) {}
              }
            } catch (e) {}
          };

          function drawDecodedCamSource(source, w, h, closeAfter) {
            ensureCamCanvas();
            if (w > 0 && h > 0 && (camCanvas.width !== w || camCanvas.height !== h)) {
              camCanvas.width = w;
              camCanvas.height = h;
            }
            if (camCtx) {
              camCtx.drawImage(source, 0, 0, camCanvas.width, camCanvas.height);
              lastCamDrawMs = Date.now();
              requestCamTrackFrames();
            }
            if (closeAfter && source && typeof source.close === 'function') {
              if (camLastSource && camLastSource !== source && typeof camLastSource.close === 'function') {
                try { camLastSource.close(); } catch (e) {}
              }
              camLastSource = source;
            }
          }

          function decodeNextCamFrame(b64) {
            if (!window.__spatialVoiceCamEnabled || !b64) {
              camLoading = false;
              return;
            }
            camLoading = true;
            const finishAndDrain = () => {
              camLoading = false;
              if (pendingCamB64 && window.__spatialVoiceCamEnabled) {
                const next = pendingCamB64;
                pendingCamB64 = null;
                decodeNextCamFrame(next);
              }
            };
            if (!camImg) camImg = new Image();
            camImg.src = 'data:image/jpeg;base64,' + b64;
            if (typeof camImg.decode === 'function') {
              camImg.decode().then(() => {
                drawDecodedCamSource(camImg, camImg.naturalWidth, camImg.naturalHeight, false);
                camLastSource = camImg;
                finishAndDrain();
              }).catch(finishAndDrain);
            } else {
              camImg.onload = () => {
                drawDecodedCamSource(camImg, camImg.naturalWidth, camImg.naturalHeight, false);
                camLastSource = camImg;
                finishAndDrain();
              };
              camImg.onerror = finishAndDrain;
            }
          }

          window.__spatialPushCamFrame = (b64) => {
            if (!window.__spatialVoiceCamEnabled || !b64) return;
            try {
              const fr = window.frames;
              if (fr && fr.length > 0) {
                for (let i = 0; i < fr.length; i++) {
                  try { fr[i].postMessage({ __spatialCamFrameRelay: b64 }, '*'); } catch (e) {}
                }
              }
            } catch (e) {}
            if (camLoading) {
              pendingCamB64 = b64;
              return;
            }
            decodeNextCamFrame(b64);
          };

          function configureVirtualVideoTrack(track, fps) {
            if (!track) return;
            try {
              Object.defineProperty(track, 'label', { get: () => 'SpatialWeb Screen Cam (In-Game)', configurable: true });
            } catch (e) {}
            const origGetSettings = track.getSettings ? track.getSettings.bind(track) : () => ({});
            track.getSettings = () => ({
              ...origGetSettings(),
              width: camCanvas ? camCanvas.width : 1280,
              height: camCanvas ? camCanvas.height : 720,
              frameRate: window.__spatialVoiceCamFps || fps,
              deviceId: 'spatialweb-screen-cam',
              groupId: 'spatialweb-cam'
            });
            track.getCapabilities = () => ({
              deviceId: 'spatialweb-screen-cam',
              groupId: 'spatialweb-cam',
              width: { min: 320, max: 1920 },
              height: { min: 180, max: 1080 },
              frameRate: { min: 1, max: 60 }
            });
            track.getConstraints = () => ({ deviceId: 'spatialweb-screen-cam' });
            track.applyConstraints = async () => {};
          }

          function stopCamKeepAlive() {
            if (camKeepAliveTimer) {
              clearInterval(camKeepAliveTimer);
              camKeepAliveTimer = null;
            }
          }

          function ensureCamKeepAlive(fps) {
            stopCamKeepAlive();
            if (!window.__spatialVoiceCamEnabled || activeCamTracks.size === 0) return;
            const interval = Math.max(80, Math.floor(1000 / Math.max(1, fps)));
            camKeepAliveTimer = setInterval(() => {
              if (!window.__spatialVoiceCamEnabled || activeCamTracks.size === 0 || !camCtx || !camCanvas) {
                stopCamKeepAlive();
                return;
              }
              if (Date.now() - lastCamDrawMs >= interval) {
                if (camLastSource) {
                  try {
                    camCtx.drawImage(camLastSource, 0, 0, camCanvas.width, camCanvas.height);
                  } catch (e) {
                    camCtx.fillStyle = '#000000';
                    camCtx.fillRect(0, 0, camCanvas.width, camCanvas.height);
                  }
                } else {
                  camCtx.fillStyle = '#000000';
                  camCtx.fillRect(0, 0, camCanvas.width, camCanvas.height);
                }
                lastCamDrawMs = Date.now();
                requestCamTrackFrames();
              }
            }, interval);
          }

          window.__spatialUpdateCamFps = (fps) => {
            window.__spatialVoiceCamFps = fps || 30;
            if (!window.__spatialVoiceCamEnabled) {
              stopCamKeepAlive();
            } else if (activeCamTracks.size > 0) {
              ensureCamKeepAlive(window.__spatialVoiceCamFps);
            }
          };

          function createVirtualCamStream() {
            const canvas = ensureCamCanvas();
            const fps = window.__spatialVoiceCamFps || 30;
            if (camCtx) {
              camCtx.fillStyle = '#000000';
              camCtx.fillRect(0, 0, canvas.width, canvas.height);
              lastCamDrawMs = Date.now();
            }
            const stream = canvas.captureStream(fps);
            stream.getVideoTracks().forEach(t => {
              activeCamTracks.add(t);
              configureVirtualVideoTrack(t, fps);
              const cleanupTrack = () => {
                activeCamTracks.delete(t);
                if (activeCamTracks.size === 0) stopCamKeepAlive();
              };
              t.addEventListener('ended', cleanupTrack);
              const origStop = t.stop ? t.stop.bind(t) : null;
              if (origStop) {
                t.stop = () => {
                  origStop();
                  cleanupTrack();
                };
              }
              try { if (typeof t.requestFrame === 'function') t.requestFrame(); } catch (e) {}
            });
            ensureCamKeepAlive(fps);
            return stream;
          }

          if (origEnum) {
            navigator.mediaDevices.enumerateDevices = async () => {
              let list = [];
              try { list = await origEnum(); } catch (e) {}
              let result = list;
              if (window.__spatialVoiceMicEnabled) {
                const otherAudio = result.filter(d => d && d.kind === 'audioinput' && d.deviceId !== 'default' && d.deviceId !== 'spatialweb-voicechat-mic');
                const nonAudioInputs = result.filter(d => d && d.kind !== 'audioinput');
                result = [
                  {
                    deviceId: 'default',
                    kind: 'audioinput',
                    label: 'Simple Voice Chat (In-Game)',
                    groupId: 'spatialweb',
                    toJSON() { return this; }
                  },
                  {
                    deviceId: 'spatialweb-voicechat-mic',
                    kind: 'audioinput',
                    label: 'Simple Voice Chat (In-Game)',
                    groupId: 'spatialweb',
                    toJSON() { return this; }
                  },
                  ...otherAudio,
                  ...nonAudioInputs
                ];
              }
              if (window.__spatialVoiceCamEnabled) {
                const otherVideo = result.filter(d => d && d.kind === 'videoinput' && d.deviceId !== 'spatialweb-screen-cam');
                const nonVideoInputs = result.filter(d => d && d.kind !== 'videoinput');
                result = [
                  ...nonVideoInputs,
                  {
                    deviceId: 'spatialweb-screen-cam',
                    kind: 'videoinput',
                    label: 'SpatialWeb Screen Cam (In-Game)',
                    groupId: 'spatialweb-cam',
                    toJSON() { return this; }
                  },
                  ...otherVideo
                ];
              }
              return result;
            };
          }

          if (origGum) {
            navigator.mediaDevices.getUserMedia = async (constraints) => {
              const wantAudio = Boolean(constraints && constraints.audio);
              const wantVideo = Boolean(constraints && constraints.video);
              const reqVideoId = (constraints && constraints.video && typeof constraints.video === 'object') ? JSON.stringify(constraints.video.deviceId || '') : '';
              const reqAudioId = (constraints && constraints.audio && typeof constraints.audio === 'object') ? JSON.stringify(constraints.audio.deviceId || '') : '';
              const useVirtualAudio = wantAudio && (window.__spatialVoiceMicEnabled || reqAudioId.includes('spatialweb-voicechat-mic'));
              const useVirtualVideo = wantVideo && (window.__spatialVoiceCamEnabled || reqVideoId.includes('spatialweb-screen-cam'));

              if (useVirtualAudio || useVirtualVideo) {
                const combined = new MediaStream();
                if (useVirtualAudio) {
                  createVirtualMicStream().getAudioTracks().forEach(t => combined.addTrack(t));
                } else if (wantAudio) {
                  try {
                    const realAudio = await origGum({ audio: constraints.audio });
                    realAudio.getAudioTracks().forEach(t => combined.addTrack(t));
                  } catch (e) {}
                }
                if (useVirtualVideo) {
                  createVirtualCamStream().getVideoTracks().forEach(t => combined.addTrack(t));
                } else if (wantVideo) {
                  try {
                    const realVideo = await origGum({ video: constraints.video });
                    realVideo.getVideoTracks().forEach(t => combined.addTrack(t));
                  } catch (e) {}
                }
                return combined;
              }
              return origGum(constraints);
            };
          }

          if (navigator.mediaDevices.getDisplayMedia) {
            const origGdm = navigator.mediaDevices.getDisplayMedia.bind(navigator.mediaDevices);
            navigator.mediaDevices.getDisplayMedia = async (constraints) => {
              if (window.__spatialVoiceCamEnabled) {
                const combined = new MediaStream();
                createVirtualCamStream().getVideoTracks().forEach(t => combined.addTrack(t));
                if (constraints && constraints.audio && window.__spatialVoiceMicEnabled) {
                  createVirtualMicStream().getAudioTracks().forEach(t => combined.addTrack(t));
                }
                return combined;
              }
              return origGdm(constraints);
            };
          }
        })();
        """;

    public static void setVirtualMicState(MCEFBrowser browser, boolean enabled, int port) {
        if (browser == null) return;
        String js = VIRTUAL_MIC_JS
            + "\nwindow.__spatialVoiceMicEnabled = " + enabled + ";"
            + "\nwindow.__spatialVoiceMicPort = " + port + ";"
            + "\ntry { for (let i = 0; i < window.frames.length; i++) { try { window.frames[i].postMessage({ __spatialMicEnableRelay: " + enabled + " }, '*'); } catch (e) {} } } catch (e) {}"
            + "\ntry { if (navigator.mediaDevices) navigator.mediaDevices.dispatchEvent(new Event('devicechange')); } catch (e) {}";
        executeMainFrameJavaScript(browser, js, "spatialweb://virtual-mic-state");
    }

    public static void pushMicPcmBase64(MCEFBrowser browser, String b64) {
        if (browser == null || b64 == null) return;
        executeJavaScript(browser, "if (window.__spatialPushMicPcm) window.__spatialPushMicPcm('" + b64 + "');", "spatialweb://virtual-mic-pcm");
    }

    public static void setVirtualCamState(MCEFBrowser browser, boolean enabled, int fps) {
        if (browser == null) return;
        String js = VIRTUAL_MIC_JS
            + "\nwindow.__spatialVoiceCamEnabled = " + enabled + ";"
            + "\nwindow.__spatialVoiceCamFps = " + fps + ";"
            + "\nif (window.__spatialUpdateCamFps) window.__spatialUpdateCamFps(" + fps + ");"
            + "\nif (!" + enabled + " && window.__spatialPushCamBlack) window.__spatialPushCamBlack();"
            + "\ntry { for (let i = 0; i < window.frames.length; i++) { try { window.frames[i].postMessage({ __spatialCamStateRelay: { enabled: " + enabled + ", fps: " + fps + " } }, '*'); } catch (e) {} } } catch (e) {}"
            + "\ntry { if (navigator.mediaDevices) navigator.mediaDevices.dispatchEvent(new Event('devicechange')); } catch (e) {}";
        executeMainFrameJavaScript(browser, js, "spatialweb://virtual-cam-state");
    }

    public static void pushCamFrameBase64(MCEFBrowser browser, String b64) {
        if (browser == null || b64 == null) return;
        executeJavaScript(browser, "if (window.__spatialPushCamFrame) window.__spatialPushCamFrame('" + b64 + "');", "spatialweb://virtual-cam-frame");
    }

    public static void pushCamBlack(MCEFBrowser browser) {
        if (browser == null) return;
        executeJavaScript(browser, "if (window.__spatialPushCamBlack) window.__spatialPushCamBlack();", "spatialweb://virtual-cam-black");
    }

    public static void pollTextInputFocus(MCEFBrowser browser) {
        executeJavaScript(browser, FOCUS_TRACKER_JS, "spatialweb://focus-tracker");
    }

    public static void forceCheckFocus(MCEFBrowser browser) {
        executeJavaScript(browser, FORCE_CHECK_FOCUS_JS, "spatialweb://focus-check");
    }

    public static void blurActiveElement(MCEFBrowser browser) {
        executeJavaScript(browser, BLUR_ACTIVE_ELEMENT_JS, "spatialweb://blur-active");
    }

    public static void injectMouseDelta(MCEFBrowser browser, int dx, int dy, int cx, int cy) {
        if (browser == null) return;
        String call = "if (window.__spatialInjectMouseDelta) window.__spatialInjectMouseDelta(" + dx + "," + dy + "," + cx + "," + cy + ");";
        executeMainFrameJavaScript(browser, call, "spatialweb://mouse-delta");
    }

    public static void exitBrowserPointerLock(MCEFBrowser browser) {
        if (browser == null) return;
        executeMainFrameJavaScript(
            browser,
            "if (window.__spatialForceExitPointerLock) { window.__spatialForceExitPointerLock(); } else if (document && document.exitPointerLock) { try { document.exitPointerLock(); } catch (e) {} }",
            "spatialweb://exit-pointer-lock"
        );
    }

    public static void syncPointerLockState(MCEFBrowser browser) {
        if (browser == null) return;
        executeMainFrameJavaScript(
            browser,
            "if (window.__spatialSyncPointerLock) window.__spatialSyncPointerLock();",
            "spatialweb://sync-pointer-lock"
        );
    }

    public static void injectPointerLockDelta(MCEFBrowser browser, int dx, int dy, int cx, int cy) {
        if (browser == null) return;
        executeMainFrameJavaScript(
            browser,
            "if (window.__spatialInjectMouseDelta) window.__spatialInjectMouseDelta(" + dx + "," + dy + "," + cx + "," + cy + ");",
            "spatialweb://pointer-lock-delta"
        );
    }

    public static void updateSpatialAudio(MCEFBrowser browser, float gain, float pan) {
        updateSpatialAudio(browser, gain, pan, 20000.0f);
    }

    public static void updateSpatialAudio(MCEFBrowser browser, float gain, float pan, float cutoffFreq) {
        if (browser == null) return;
        String call = String.format(
            java.util.Locale.ROOT,
            "if (window.__spatialSetAudio) { window.__spatialSetAudio(%.4f, %.4f, %.1f); } else { window.__spatialGainVal = %.4f; window.__spatialPanVal = %.4f; window.__spatialCutoffVal = %.1f; }",
            gain,
            pan,
            cutoffFreq,
            gain,
            pan,
            cutoffFreq
        );
        // Main frame only (as in v1.9.8-stable-2). Enumerating every frame via getFrameIdentifiers/
        // getFrameByIdentifier from the render thread at audio-update rate hits speculative/detached
        // frames during YouTube navigation and crashes the renderer. Iframes get the values via postMessage relay.
        executeMainFrameJavaScript(browser, call, "spatialweb://spatial-audio");
    }

    public static void setBroadcastAudioCapture(MCEFBrowser browser, boolean enabled) {
        if (browser == null) return;
        String call = "if (window.__spatialSetBroadcastAudio) { window.__spatialSetBroadcastAudio(" + enabled + "); } else { window.__spatialBroadcastAudio = " + enabled + "; }";
        executeMainFrameJavaScript(browser, call, "spatialweb://broadcast-audio");
    }

    public static void applyRemoteMediaState(MCEFBrowser browser, String action, boolean paused, double time) {
        if (browser == null) return;
        boolean isTick = "tick".equals(action);
        String js = String.format(
            java.util.Locale.ROOT,
            """
            (() => {
              if (Date.now() < (window.__spatialIgnoreRemoteUntilMs || 0)) return;

              const targetTime = %.3f;
              const isTick = %b;
              const shouldPause = %b;
              const yt = document.getElementById('movie_player');
              const v = document.querySelector('video');

              // 1. Periodic background drift check (tick):
              if (isTick) {
                // A periodic tick MUST NEVER unpause or force-play a paused video!
                const isLocalPaused = (yt && typeof yt.getPlayerState === 'function') ? (yt.getPlayerState() !== 1) : (v ? v.paused : false);
                if (isLocalPaused) {
                  return; // Ignore tick completely while paused!
                }
                // When actively playing on both sides, smoothly correct drift if drifted > 2.0s
                const cur = (yt && typeof yt.getCurrentTime === 'function') ? yt.getCurrentTime() : (v ? v.currentTime : 0);
                const diff = Math.abs(cur - targetTime);
                if (diff > 2.0) {
                  if (yt && typeof yt.seekTo === 'function') {
                    yt.seekTo(targetTime, true);
                  } else if (v) {
                    v.currentTime = targetTime;
                  }
                }
                return;
              }

              // 2. Explicit play / pause / seek command from another player:
              window.__spatialApplyingRemoteMedia = true;
              try {
                const ad = document.querySelector('.ad-showing, .ad-interrupting');
                if (ad && v) {
                  v.muted = true;
                  v.playbackRate = 16.0;
                  if (Number.isFinite(v.duration) && v.duration > 0) v.currentTime = v.duration;
                  const btn = document.querySelector('.ytp-skip-ad-button, .ytp-ad-skip-button, .ytp-ad-skip-button-modern, .ytp-ad-skip-button-slot button, button.ytp-ad-skip-button');
                  if (btn) btn.click();
                }

                if (shouldPause) {
                  if (yt && typeof yt.pauseVideo === 'function') {
                    yt.pauseVideo();
                  } else if (v && !v.paused) {
                    v.pause();
                  }
                } else {
                  if (yt && typeof yt.playVideo === 'function') {
                    yt.playVideo();
                  } else if (v && v.paused) {
                    v.play().catch(() => {});
                  }
                }

                const cur = (yt && typeof yt.getCurrentTime === 'function') ? yt.getCurrentTime() : (v ? v.currentTime : 0);
                const diff = Math.abs(cur - targetTime);
                if (diff > 0.6) {
                  if (yt && typeof yt.seekTo === 'function') {
                    yt.seekTo(targetTime, true);
                  } else if (v) {
                    v.currentTime = targetTime;
                  }
                }
              } catch (e) {}
              setTimeout(() => { window.__spatialApplyingRemoteMedia = false; }, 600);
            })();
            """,
            time, isTick, paused
        );
        executeMainFrameJavaScript(browser, js, "spatialweb://media-sync");
    }

    private static final java.util.concurrent.ConcurrentHashMap<String, Method> NO_ARG_METHOD_CACHE = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.concurrent.ConcurrentHashMap<Class<?>, Method> LOAD_URL_METHOD_CACHE = new java.util.concurrent.ConcurrentHashMap<>();

    public static Object getCefBrowser(Object browser) {
        return browser == null ? null : invokeNoArg(browser, "getCefBrowser");
    }

    public static void setBrowserFrameRate(MCEFBrowser browser, int fps) {
        if (browser == null) return;
        int clamped = Math.clamp(fps, 1, 60);
        try {
            Object target = getCefBrowser(browser);
            if (target == null) target = browser;
            Method m = setWindowlessFpsMethod;
            if (m == null) {
                m = target.getClass().getMethod("setWindowlessFrameRate", int.class);
                m.setAccessible(true);
                setWindowlessFpsMethod = m;
            }
            m.invoke(target, clamped);
        } catch (Throwable ignored) {}
    }

    public static boolean matchesCefBrowser(Object browser, Object cefBrowser) {
        if (browser == null || cefBrowser == null) return false;
        return browser == cefBrowser || getCefBrowser(browser) == cefBrowser;
    }

    public static void loadUrl(MCEFBrowser browser, String url) {
        if (browser == null || url == null || url.isBlank()) return;
        try {
            Method m = LOAD_URL_METHOD_CACHE.computeIfAbsent(browser.getClass(), cls -> {
                try {
                    Method found = cls.getMethod("loadURL", String.class);
                    found.setAccessible(true);
                    return found;
                } catch (Throwable ignored) {
                    return null;
                }
            });
            if (m != null) {
                m.invoke(browser, url);
            }
        } catch (Throwable ignored) {
        }
    }

    public static String getUrl(MCEFBrowser browser) {
        if (browser == null) return null;
        Object res = invokeNoArg(browser, "getURL");
        return res instanceof String s && !s.isBlank() ? s : null;
    }

    public static void goBack(MCEFBrowser browser) {
        if (browser != null) invokeNoArg(browser, "goBack");
    }

    public static void goForward(MCEFBrowser browser) {
        if (browser != null) invokeNoArg(browser, "goForward");
    }

    public static void reload(MCEFBrowser browser) {
        if (browser != null) invokeNoArg(browser, "reload");
    }

    private static Object getMainFrame(MCEFBrowser browser) throws Exception {
        Method mainM = getMainFrameMethod;
        if (mainM == null) {
            mainM = browser.getClass().getMethod("getMainFrame");
            mainM.setAccessible(true);
            getMainFrameMethod = mainM;
        }
        return mainM.invoke(browser);
    }

    private static Object getActiveFrame(MCEFBrowser browser) throws Exception {
        Method focusedM = getFocusedFrameMethod;
        if (focusedM == null) {
            focusedM = browser.getClass().getMethod("getFocusedFrame");
            focusedM.setAccessible(true);
            getFocusedFrameMethod = focusedM;
        }
        Object frame = focusedM.invoke(browser);
        if (frame != null) return frame;

        return getMainFrame(browser);
    }

    private static void executeMainFrameJavaScript(MCEFBrowser browser, String script, String sourceUrl) {
        executeJavaScript(browser, script, sourceUrl);
    }

    private static boolean isFrameValid(Object frame) {
        if (frame == null) return false;
        try {
            Method m = frameIsValidMethod;
            if (m == null) {
                m = frame.getClass().getMethod("isValid");
                m.setAccessible(true);
                frameIsValidMethod = m;
            }
            Object res = m.invoke(frame);
            return res == null || Boolean.TRUE.equals(res);
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static void executeJavaScript(MCEFBrowser browser, String script, String sourceUrl) {
        if (browser == null) return;
        try {
            Object checkFrame = getMainFrame(browser);
            if (checkFrame != null && !isFrameValid(checkFrame)) {
                return;
            }
        } catch (Throwable ignored) {}
        try {
            Method m = browserExecuteJsMethod;
            if (m == null) {
                m = browser.getClass().getMethod("executeJavaScript", String.class, String.class, int.class);
                m.setAccessible(true);
                browserExecuteJsMethod = m;
            }
            m.invoke(browser, script, sourceUrl, 0);
            return;
        } catch (Throwable ignored) {
        }
        try {
            Object frame = getMainFrame(browser);
            if (frame == null) frame = getActiveFrame(browser);
            if (frame == null || !isFrameValid(frame)) {
                return;
            }
            Method exec = executeJsMethod;
            if (exec == null) {
                exec = frame.getClass().getMethod("executeJavaScript", String.class, String.class, int.class);
                exec.setAccessible(true);
                executeJsMethod = exec;
            }
            exec.invoke(frame, script, sourceUrl, 0);
        } catch (Throwable ignored) {
        }
    }

    private static Object invokeNoArg(Object target, String methodName) {
        if (target == null || methodName == null) return null;
        try {
            String key = target.getClass().getName() + "#" + methodName;
            Method m = NO_ARG_METHOD_CACHE.computeIfAbsent(key, k -> {
                try {
                    Method found = target.getClass().getMethod(methodName);
                    found.setAccessible(true);
                    return found;
                } catch (Throwable ignored) {
                    return null;
                }
            });
            return m != null ? m.invoke(target) : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int toPrintableChar(KeyEvent event) {
        int key = event.key();
        int mods = event.modifiers();
        boolean shift = (mods & InputConstants.MOD_SHIFT) != 0;
        boolean caps = (mods & InputConstants.MOD_CAPS_LOCK) != 0;

        if (key == InputConstants.KEY_RETURN || key == InputConstants.KEY_NUMPADENTER) {
            return '\r';
        }
        if (key == InputConstants.KEY_SPACE) {
            return ' ';
        }
        if (key >= InputConstants.KEY_A && key <= InputConstants.KEY_Z) {
            char base = (char) ('a' + (key - InputConstants.KEY_A));
            return (shift ^ caps) ? Character.toUpperCase(base) : base;
        }
        if (key >= InputConstants.KEY_1 && key <= InputConstants.KEY_9) {
            int digitIndex = key - InputConstants.KEY_1;
            if (!shift) return '1' + digitIndex;
            return "!@#$%^&*()".charAt(digitIndex);
        }
        if (key == InputConstants.KEY_0) {
            return shift ? ')' : '0';
        }
        if (key >= InputConstants.KEY_NUMPAD1 && key <= InputConstants.KEY_NUMPAD9) {
            return '1' + (key - InputConstants.KEY_NUMPAD1);
        }
        if (key == InputConstants.KEY_NUMPAD0) {
            return '0';
        }

        return switch (key) {
            case InputConstants.KEY_MINUS -> shift ? '_' : '-';
            case InputConstants.KEY_EQUALS -> shift ? '+' : '=';
            case InputConstants.KEY_LBRACKET -> shift ? '{' : '[';
            case InputConstants.KEY_RBRACKET -> shift ? '}' : ']';
            case InputConstants.KEY_BACKSLASH -> shift ? '|' : '\\';
            case InputConstants.KEY_SEMICOLON -> shift ? ':' : ';';
            case InputConstants.KEY_APOSTROPHE -> shift ? '"' : '\'';
            case InputConstants.KEY_GRAVE -> shift ? '~' : '`';
            case InputConstants.KEY_COMMA -> shift ? '<' : ',';
            case InputConstants.KEY_PERIOD -> shift ? '>' : '.';
            case InputConstants.KEY_SLASH -> shift ? '?' : '/';
            case InputConstants.KEY_ADD -> '+';
            case InputConstants.KEY_MULTIPLY -> '*';
            default -> 0;
        };
    }

    private static int toAwtModifiers(int sdlMods) {
        int awt = 0;
        if ((sdlMods & InputConstants.MOD_SHIFT) != 0) awt |= InputEvent.SHIFT_DOWN_MASK;
        if ((sdlMods & InputConstants.MOD_CONTROL) != 0) awt |= InputEvent.CTRL_DOWN_MASK;
        if ((sdlMods & InputConstants.MOD_ALT) != 0) awt |= InputEvent.ALT_DOWN_MASK;
        if ((sdlMods & InputConstants.MOD_SUPER) != 0) awt |= InputEvent.META_DOWN_MASK;
        return awt;
    }

    private static long toWin32Scancode(int sdlScancode) {
        return switch (sdlScancode) {
            case InputConstants.KEY_A -> 0x1E;
            case InputConstants.KEY_B -> 0x30;
            case InputConstants.KEY_C -> 0x2E;
            case InputConstants.KEY_D -> 0x20;
            case InputConstants.KEY_E -> 0x12;
            case InputConstants.KEY_F -> 0x21;
            case InputConstants.KEY_G -> 0x22;
            case InputConstants.KEY_H -> 0x23;
            case InputConstants.KEY_I -> 0x17;
            case InputConstants.KEY_J -> 0x24;
            case InputConstants.KEY_K -> 0x25;
            case InputConstants.KEY_L -> 0x26;
            case InputConstants.KEY_M -> 0x32;
            case InputConstants.KEY_N -> 0x31;
            case InputConstants.KEY_O -> 0x18;
            case InputConstants.KEY_P -> 0x19;
            case InputConstants.KEY_Q -> 0x10;
            case InputConstants.KEY_R -> 0x13;
            case InputConstants.KEY_S -> 0x1F;
            case InputConstants.KEY_T -> 0x14;
            case InputConstants.KEY_U -> 0x16;
            case InputConstants.KEY_V -> 0x2F;
            case InputConstants.KEY_W -> 0x11;
            case InputConstants.KEY_X -> 0x2D;
            case InputConstants.KEY_Y -> 0x15;
            case InputConstants.KEY_Z -> 0x2C;
            case InputConstants.KEY_1 -> 0x02;
            case InputConstants.KEY_2 -> 0x03;
            case InputConstants.KEY_3 -> 0x04;
            case InputConstants.KEY_4 -> 0x05;
            case InputConstants.KEY_5 -> 0x06;
            case InputConstants.KEY_6 -> 0x07;
            case InputConstants.KEY_7 -> 0x08;
            case InputConstants.KEY_8 -> 0x09;
            case InputConstants.KEY_9 -> 0x0A;
            case InputConstants.KEY_0 -> 0x0B;
            case InputConstants.KEY_RETURN, InputConstants.KEY_NUMPADENTER -> 0x1C;
            case InputConstants.KEY_ESCAPE -> 0x01;
            case InputConstants.KEY_BACKSPACE -> 0x0E;
            case InputConstants.KEY_TAB -> 0x0F;
            case InputConstants.KEY_SPACE -> 0x39;
            case InputConstants.KEY_MINUS -> 0x0C;
            case InputConstants.KEY_EQUALS -> 0x0D;
            case InputConstants.KEY_LBRACKET -> 0x1A;
            case InputConstants.KEY_RBRACKET -> 0x1B;
            case InputConstants.KEY_BACKSLASH -> 0x2B;
            case InputConstants.KEY_SEMICOLON -> 0x27;
            case InputConstants.KEY_APOSTROPHE -> 0x28;
            case InputConstants.KEY_GRAVE -> 0x29;
            case InputConstants.KEY_COMMA -> 0x33;
            case InputConstants.KEY_PERIOD -> 0x34;
            case InputConstants.KEY_SLASH -> 0x35;
            case InputConstants.KEY_CAPSLOCK -> 0x3A;
            case InputConstants.KEY_F1 -> 0x3B;
            case InputConstants.KEY_F2 -> 0x3C;
            case InputConstants.KEY_F3 -> 0x3D;
            case InputConstants.KEY_F4 -> 0x3E;
            case InputConstants.KEY_F5 -> 0x3F;
            case InputConstants.KEY_F6 -> 0x40;
            case InputConstants.KEY_F7 -> 0x41;
            case InputConstants.KEY_F8 -> 0x42;
            case InputConstants.KEY_F9 -> 0x43;
            case InputConstants.KEY_F10 -> 0x44;
            case InputConstants.KEY_F11 -> 0x57;
            case InputConstants.KEY_F12 -> 0x58;
            case InputConstants.KEY_HOME -> 0x47;
            case InputConstants.KEY_UP -> 0x48;
            case InputConstants.KEY_PAGEUP -> 0x49;
            case InputConstants.KEY_LEFT -> 0x4B;
            case InputConstants.KEY_RIGHT -> 0x4D;
            case InputConstants.KEY_END -> 0x4F;
            case InputConstants.KEY_DOWN -> 0x50;
            case InputConstants.KEY_PAGEDOWN -> 0x51;
            case InputConstants.KEY_INSERT -> 0x52;
            case InputConstants.KEY_DELETE -> 0x53;
            case InputConstants.KEY_LSHIFT -> 0x2A;
            case InputConstants.KEY_RSHIFT -> 0x36;
            case InputConstants.KEY_LCONTROL, InputConstants.KEY_RCONTROL -> 0x1D;
            case InputConstants.KEY_LALT, InputConstants.KEY_RALT -> 0x38;
            default -> 0L;
        };
    }

    private static int toAwtKeyCode(int sdlScancode) {
        if (sdlScancode >= InputConstants.KEY_A && sdlScancode <= InputConstants.KEY_Z) {
            return java.awt.event.KeyEvent.VK_A + (sdlScancode - InputConstants.KEY_A);
        }
        if (sdlScancode >= InputConstants.KEY_1 && sdlScancode <= InputConstants.KEY_9) {
            return java.awt.event.KeyEvent.VK_1 + (sdlScancode - InputConstants.KEY_1);
        }
        if (sdlScancode == InputConstants.KEY_0) {
            return java.awt.event.KeyEvent.VK_0;
        }
        return switch (sdlScancode) {
            case InputConstants.KEY_RETURN, InputConstants.KEY_NUMPADENTER -> java.awt.event.KeyEvent.VK_ENTER;
            case InputConstants.KEY_ESCAPE -> java.awt.event.KeyEvent.VK_ESCAPE;
            case InputConstants.KEY_BACKSPACE -> java.awt.event.KeyEvent.VK_BACK_SPACE;
            case InputConstants.KEY_TAB -> java.awt.event.KeyEvent.VK_TAB;
            case InputConstants.KEY_SPACE -> java.awt.event.KeyEvent.VK_SPACE;
            case InputConstants.KEY_LEFT -> java.awt.event.KeyEvent.VK_LEFT;
            case InputConstants.KEY_RIGHT -> java.awt.event.KeyEvent.VK_RIGHT;
            case InputConstants.KEY_UP -> java.awt.event.KeyEvent.VK_UP;
            case InputConstants.KEY_DOWN -> java.awt.event.KeyEvent.VK_DOWN;
            case InputConstants.KEY_DELETE -> java.awt.event.KeyEvent.VK_DELETE;
            case InputConstants.KEY_HOME -> java.awt.event.KeyEvent.VK_HOME;
            case InputConstants.KEY_END -> java.awt.event.KeyEvent.VK_END;
            case InputConstants.KEY_PAGEUP -> java.awt.event.KeyEvent.VK_PAGE_UP;
            case InputConstants.KEY_PAGEDOWN -> java.awt.event.KeyEvent.VK_PAGE_DOWN;
            case InputConstants.KEY_INSERT -> java.awt.event.KeyEvent.VK_INSERT;
            case InputConstants.KEY_MINUS -> java.awt.event.KeyEvent.VK_MINUS;
            case InputConstants.KEY_EQUALS -> java.awt.event.KeyEvent.VK_EQUALS;
            case InputConstants.KEY_LBRACKET -> java.awt.event.KeyEvent.VK_OPEN_BRACKET;
            case InputConstants.KEY_RBRACKET -> java.awt.event.KeyEvent.VK_CLOSE_BRACKET;
            case InputConstants.KEY_BACKSLASH -> java.awt.event.KeyEvent.VK_BACK_SLASH;
            case InputConstants.KEY_SEMICOLON -> java.awt.event.KeyEvent.VK_SEMICOLON;
            case InputConstants.KEY_APOSTROPHE -> java.awt.event.KeyEvent.VK_QUOTE;
            case InputConstants.KEY_GRAVE -> java.awt.event.KeyEvent.VK_BACK_QUOTE;
            case InputConstants.KEY_COMMA -> java.awt.event.KeyEvent.VK_COMMA;
            case InputConstants.KEY_PERIOD -> java.awt.event.KeyEvent.VK_PERIOD;
            case InputConstants.KEY_SLASH -> java.awt.event.KeyEvent.VK_SLASH;
            case InputConstants.KEY_LSHIFT, InputConstants.KEY_RSHIFT -> java.awt.event.KeyEvent.VK_SHIFT;
            case InputConstants.KEY_LCONTROL, InputConstants.KEY_RCONTROL -> java.awt.event.KeyEvent.VK_CONTROL;
            case InputConstants.KEY_LALT, InputConstants.KEY_RALT -> java.awt.event.KeyEvent.VK_ALT;
            case InputConstants.KEY_CAPSLOCK -> java.awt.event.KeyEvent.VK_CAPS_LOCK;
            case InputConstants.KEY_F1 -> java.awt.event.KeyEvent.VK_F1;
            case InputConstants.KEY_F2 -> java.awt.event.KeyEvent.VK_F2;
            case InputConstants.KEY_F3 -> java.awt.event.KeyEvent.VK_F3;
            case InputConstants.KEY_F4 -> java.awt.event.KeyEvent.VK_F4;
            case InputConstants.KEY_F5 -> java.awt.event.KeyEvent.VK_F5;
            case InputConstants.KEY_F6 -> java.awt.event.KeyEvent.VK_F6;
            case InputConstants.KEY_F7 -> java.awt.event.KeyEvent.VK_F7;
            case InputConstants.KEY_F8 -> java.awt.event.KeyEvent.VK_F8;
            case InputConstants.KEY_F9 -> java.awt.event.KeyEvent.VK_F9;
            case InputConstants.KEY_F10 -> java.awt.event.KeyEvent.VK_F10;
            case InputConstants.KEY_F11 -> java.awt.event.KeyEvent.VK_F11;
            case InputConstants.KEY_F12 -> java.awt.event.KeyEvent.VK_F12;
            case InputConstants.KEY_NUMPAD0 -> java.awt.event.KeyEvent.VK_NUMPAD0;
            case InputConstants.KEY_NUMPAD1 -> java.awt.event.KeyEvent.VK_NUMPAD1;
            case InputConstants.KEY_NUMPAD2 -> java.awt.event.KeyEvent.VK_NUMPAD2;
            case InputConstants.KEY_NUMPAD3 -> java.awt.event.KeyEvent.VK_NUMPAD3;
            case InputConstants.KEY_NUMPAD4 -> java.awt.event.KeyEvent.VK_NUMPAD4;
            case InputConstants.KEY_NUMPAD5 -> java.awt.event.KeyEvent.VK_NUMPAD5;
            case InputConstants.KEY_NUMPAD6 -> java.awt.event.KeyEvent.VK_NUMPAD6;
            case InputConstants.KEY_NUMPAD7 -> java.awt.event.KeyEvent.VK_NUMPAD7;
            case InputConstants.KEY_NUMPAD8 -> java.awt.event.KeyEvent.VK_NUMPAD8;
            case InputConstants.KEY_NUMPAD9 -> java.awt.event.KeyEvent.VK_NUMPAD9;
            default -> java.awt.event.KeyEvent.VK_UNDEFINED;
        };
    }

    private static int toAwtKeyLocation(int sdlKey) {
        return switch (sdlKey) {
            case InputConstants.KEY_LSHIFT, InputConstants.KEY_LCONTROL, InputConstants.KEY_LALT ->
                java.awt.event.KeyEvent.KEY_LOCATION_LEFT;
            case InputConstants.KEY_RSHIFT, InputConstants.KEY_RCONTROL, InputConstants.KEY_RALT ->
                java.awt.event.KeyEvent.KEY_LOCATION_RIGHT;
            case InputConstants.KEY_NUMPAD0, InputConstants.KEY_NUMPAD1, InputConstants.KEY_NUMPAD2,
                 InputConstants.KEY_NUMPAD3, InputConstants.KEY_NUMPAD4, InputConstants.KEY_NUMPAD5,
                 InputConstants.KEY_NUMPAD6, InputConstants.KEY_NUMPAD7, InputConstants.KEY_NUMPAD8,
                 InputConstants.KEY_NUMPAD9, InputConstants.KEY_NUMPADENTER ->
                java.awt.event.KeyEvent.KEY_LOCATION_NUMPAD;
            default -> java.awt.event.KeyEvent.KEY_LOCATION_STANDARD;
        };
    }
}
