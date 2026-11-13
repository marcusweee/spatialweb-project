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
import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class SpatialBrowserKeyBridge {
    public static final String CHROME_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/146.0.0.0 Safari/537.36";

    private static final Component DUMMY_COMPONENT = new Component() {};
    private static final Unsafe UNSAFE;
    private static final long SCANCODE_FIELD_OFFSET;
    private static volatile Method sendKeyEventMethod;
    private static volatile Method getFocusedFrameMethod;
    private static volatile Method getMainFrameMethod;
    private static volatile Method executeJsMethod;
    private static volatile Method browserExecuteJsMethod;
    private static volatile Method getFrameIdsMethod;
    private static volatile Method getFrameByIdMethod;
    private static volatile boolean cefAppConfigured = false;
    private static volatile boolean displayHandlerRegistered = false;

    private static int lastSynthesizedCodepoint = 0;
    private static long lastSynthesizedAtMs = 0L;

    private static final String FOCUS_TRACKER_JS = """
        (() => {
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
              console.debug(focused ? '__SPATIAL_INPUT_FOCUS__:1' : '__SPATIAL_INPUT_FOCUS__:0');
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
          if (window.__spatialStreamingCompat) return;
          window.__spatialStreamingCompat = true;

          try {
            Object.defineProperty(navigator, 'webdriver', { get: () => false, configurable: true });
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
            const origOpen = window.open;
            window.open = function(url, target, features) {
              if (origOpen) {
                return origOpen.call(window, url, target, features);
              }
              return { closed: false, focus() {}, blur() {}, close() {}, postMessage() {}, location: { href: url || '' } };
            };
          } catch (e) {}

          // 1. YouTube & Web Video Instant Ad Fast-Forward & Skip
          setInterval(() => {
            try {
              if (!window.location || !window.location.hostname || !window.location.hostname.includes('youtube.com')) return;
              const ad = document.querySelector('.ad-showing, .ad-interrupting');
              const v = document.querySelector('video');
              if (ad && v) {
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
          }, 1000);

          // 2. Play / Pause / Seek / Periodic sync reporter
          let lastReportedTime = -1.0;
          let lastReportedSig = '';

          function reportMedia(action, v) {
            if (window.__spatialApplyingRemoteMedia) return;
            if (document.querySelector('.ad-showing, .ad-interrupting')) return;

            const yt = document.getElementById('movie_player');
            if (!v) v = document.querySelector('video');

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
            if (window.__spatialApplyingRemoteMedia) return;
            if (Date.now() < (window.__spatialIgnoreRemoteUntilMs || 0)) return;
            if (document.querySelector('.ad-showing, .ad-interrupting')) return;

            const yt = document.getElementById('movie_player');
            const v = document.querySelector('video');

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
          }, 2000);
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
                const mult = activeWebAudio ? 1.0 : (window.__spatialGainVal ?? 1.0);
                nativeSetVol.call(this, Math.max(0, Math.min(1, clamped * mult)));
                if (this.__spatialElemGain && this.__spatialElemGain.gain) {
                  this.__spatialElemGain.gain.value = clamped;
                }
              }
            });
          }

          let sharedCtx = null;
          let sharedPanner = null;
          let sharedFilter = null;
          let sharedMasterGain = null;

          const ensureSharedGraph = () => {
            if (isDrmSite) return false;
            if (sharedCtx) return true;
            const Ctx = window.AudioContext || window.webkitAudioContext;
            if (!Ctx) return false;
            try {
              sharedCtx = new Ctx();
              sharedCtx.__spatialInternal = true;
              sharedPanner = sharedCtx.createStereoPanner();
              sharedFilter = sharedCtx.createBiquadFilter();
              sharedFilter.type = 'lowpass';
              sharedFilter.frequency.value = window.__spatialCutoffVal ?? 20000;
              sharedMasterGain = sharedCtx.createGain();
              sharedPanner.pan.value = window.__spatialPanVal || 0;
              sharedMasterGain.gain.value = window.__spatialGainVal ?? 1;
              sharedPanner.connect(sharedFilter);
              sharedFilter.connect(sharedMasterGain);
              sharedMasterGain.connect(sharedCtx.destination);
              return true;
            } catch (e) {
              sharedCtx = null;
              return false;
            }
          };

          const canWebAudioHook = (el) => {
            if (isDrmSite) return false;
            try {
              if (el.mediaKeys || el.__spatialEncrypted) return false;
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
            }
            if (typeof el.__spatialSiteVol !== 'number' && nativeGetVol) {
              el.__spatialSiteVol = nativeGetVol.call(el);
            }
            if (!el.__spatialPannerTried && !el.paused && canWebAudioHook(el) && ensureSharedGraph()) {
              el.__spatialPannerTried = true;
              try {
                if (sharedCtx.state === 'suspended') {
                  sharedCtx.resume().catch(() => {});
                }
                const source = sharedCtx.createMediaElementSource(el);
                const elemGain = sharedCtx.createGain();
                elemGain.gain.value = el.__spatialSiteVol ?? 1.0;
                source.connect(elemGain);
                elemGain.connect(sharedPanner);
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
                if (dest && this.context && !this.context.__spatialInternal && dest === this.context.destination) {
                  let ctrl = this.context.__spatialCtrl;
                  if (!ctrl && this.context.createStereoPanner && this.context.createGain) {
                    const panner = this.context.createStereoPanner();
                    const filter = this.context.createBiquadFilter ? this.context.createBiquadFilter() : null;
                    if (filter) {
                      filter.type = 'lowpass';
                      filter.frequency.value = window.__spatialCutoffVal ?? 20000;
                    }
                    const gain = this.context.createGain();
                    panner.pan.value = window.__spatialPanVal || 0;
                    gain.gain.value = window.__spatialGainVal ?? 1;
                    if (filter) {
                      origConnect.call(panner, filter);
                      origConnect.call(filter, gain);
                    } else {
                      origConnect.call(panner, gain);
                    }
                    origConnect.call(gain, this.context.destination);
                    ctrl = { ctx: this.context, panner, filter, gain };
                    this.context.__spatialCtrl = ctrl;
                    ctxControllers.add(ctrl);
                  }
                  if (ctrl && this !== ctrl.gain && this !== ctrl.panner && this !== ctrl.filter) {
                    return origConnect.call(this, ctrl.panner, ...rest);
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
            const observer = new MutationObserver(() => scanDomMedia());
            observer.observe(document.documentElement || document.body, { childList: true, subtree: true });
          } catch (e) {}

          window.__spatialSetAudio = (gain, pan, cutoff) => {
            const g = Math.max(0, Math.min(1, Number(gain) || 0));
            const p = Math.max(-1, Math.min(1, Number(pan) || 0));
            const c = Math.max(300, Math.min(22000, Number(cutoff) || 20000));
            window.__spatialGainVal = g;
            window.__spatialPanVal = p;
            window.__spatialCutoffVal = c;

            mediaSet.forEach(el => {
              if (el && nativeSetVol) {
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
        browser.setFocus(true);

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

        java.awt.event.KeyEvent awtEvent = new java.awt.event.KeyEvent(
            DUMMY_COMPONENT,
            awtEventId,
            System.currentTimeMillis(),
            awtMods,
            awtKeyCode,
            (char) awtKeyCode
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

    private static File locateWidevineCdmDll() {
        List<File> roots = new ArrayList<>();
        roots.add(new File("config/mcef-modern/cache/WidevineCdm"));
        String userHome = System.getProperty("user.home", "");
        if (!userHome.isBlank()) {
            roots.add(new File(userHome, "AppData/Roaming/PrismLauncher/instances/Test Raw/minecraft/config/mcef-modern/cache/WidevineCdm"));
            roots.add(new File(userHome, "AppData/Roaming/PrismLauncher/instances/Test Raw2/minecraft/config/mcef-modern/cache/WidevineCdm"));
            roots.add(new File(userHome, "AppData/Roaming/PrismLauncher/instances/26.3 -D/minecraft/config/mcef-modern/cache/WidevineCdm"));
            roots.add(new File(userHome, ".minecraft/config/mcef-modern/cache/WidevineCdm"));
        }
        for (File root : roots) {
            if (root.isDirectory()) {
                File[] verDirs = root.listFiles(File::isDirectory);
                if (verDirs != null) {
                    for (File vd : verDirs) {
                        File dll = new File(vd, "_platform_specific/win_x64/widevinecdm.dll");
                        if (dll.isFile()) return dll;
                    }
                }
            }
        }
        return null;
    }

    private static String getWidevineVersion(File dllFile) {
        if (dllFile == null) return "4.10.3112.0";
        try {
            File verFolder = dllFile.getParentFile().getParentFile();
            File manifest = new File(verFolder, "manifest.json");
            if (manifest.isFile()) {
                String content = Files.readString(manifest.toPath());
                Matcher m = Pattern.compile("\"version\"\\s*:\\s*\"([^\"]+)\"").matcher(content);
                if (m.find()) {
                    return m.group(1);
                }
            }
        } catch (Throwable ignored) {}
        return "4.10.3112.0";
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
                        String processType = args[0] instanceof String s ? s : "";
                        Object cmdLine = args[1];
                        if (cmdLine != null) {
                            File cacheProfileDir = new File("config/mcef-modern/cache/profile");
                            cacheProfileDir.mkdirs();
                            appendSwitchWithValue(cmdLine, "user-data-dir", cacheProfileDir.getAbsolutePath());
                            appendSwitchWithValue(cmdLine, "disk-cache-dir", cacheProfileDir.getAbsolutePath());
                            appendSwitchWithValue(cmdLine, "autoplay-policy", "no-user-gesture-required");
                            appendSwitchWithValue(cmdLine, "disable-features", "EncryptedMediaHdcpPolicyCheck,PreloadMediaEngagementData,MediaEngagementBypassAutoplayPolicies,MediaFoundationD3D11VideoCapture");
                            appendSwitchWithValue(cmdLine, "enable-features", "PlatformHEVCDecoderSupport,AudioServiceOutOfProcess,WidevineCdm");
                            appendSwitch(cmdLine, "enable-widevine-cdm");
                            appendSwitchWithValue(cmdLine, "user-agent", CHROME_USER_AGENT);
                            appendSwitchWithValue(cmdLine, "disable-blink-features", "AutomationControlled");
                            appendSwitch(cmdLine, "allow-running-insecure-content");

                            File widevineDll = locateWidevineCdmDll();
                            if (widevineDll != null) {
                                String wvVer = getWidevineVersion(widevineDll);
                                appendSwitchWithValue(cmdLine, "widevine-cdm-path", widevineDll.getAbsolutePath());
                                appendSwitchWithValue(cmdLine, "widevine-cdm-version", wvVer);
                                if (processType.isEmpty()) {
                                    System.out.println("[SpatialWeb] Registered Widevine CDM: " + widevineDll.getAbsolutePath() + " (v" + wvVer + ")");
                                }
                            }
                        }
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
            System.out.println("[SpatialWeb] Configured CEF Widevine DRM & Chrome User-Agent handler");
        } catch (Throwable error) {
            error.printStackTrace();
        }
    }

    private static void patchCefAppSettingsAndArgs(ClassLoader cl, Class<?> cefAppClass) {
        try {
            // 1. Patch CefAppBuilder.DEFAULT_CEF_SETTINGS and strip --disable-web-security from DEFAULT_JCEF_ARGS
            try {
                Class<?> builderClass = Class.forName("me.friwi.jcefmaven.CefAppBuilder", false, cl);
                Field defSettingsField = builderClass.getField("DEFAULT_CEF_SETTINGS");
                Object defSettings = defSettingsField.get(null);
                if (defSettings != null) {
                    Class<?> sc = defSettings.getClass();
                    File profileDir = new File("config/mcef-modern/cache/profile");
                    profileDir.mkdirs();
                    File rootDir = new File("config/mcef-modern/cache");
                    rootDir.mkdirs();
                    setFieldIfPresent(sc, defSettings, "cache_path", profileDir.getAbsolutePath());
                    setFieldIfPresent(sc, defSettings, "root_cache_path", rootDir.getAbsolutePath());
                    setFieldIfPresent(sc, defSettings, "persist_session_cookies", Boolean.TRUE);
                    setFieldIfPresent(sc, defSettings, "user_agent", CHROME_USER_AGENT);
                    setFieldIfPresent(sc, defSettings, "user_agent_product", "");
                }
                Field defArgsField = builderClass.getField("DEFAULT_JCEF_ARGS");
                Object defArgs = defArgsField.get(null);
                if (defArgs instanceof List<?> list) {
                    list.removeIf(arg -> arg != null && arg.toString().contains("disable-web-security"));
                }
            } catch (Throwable ignored) {}

            Field selfField = cefAppClass.getDeclaredField("self");
            selfField.setAccessible(true);
            Object cefAppInstance = selfField.get(null);
            if (cefAppInstance == null) return;

            // Replace CefAppHandlerAdapter.args_ so --disable-web-security is stripped and Widevine CDM is configured
            Class<?> adapterClass = Class.forName("org.cef.handler.CefAppHandlerAdapter", false, cl);
            Field argsField = adapterClass.getDeclaredField("args_");
            argsField.setAccessible(true);
            List<String> argList = new ArrayList<>(List.of(
                "--autoplay-policy=no-user-gesture-required",
                "--enable-widevine-cdm",
                "--disable-features=EncryptedMediaHdcpPolicyCheck,PreloadMediaEngagementData,MediaEngagementBypassAutoplayPolicies,MediaFoundationD3D11VideoCapture",
                "--enable-features=PlatformHEVCDecoderSupport,AudioServiceOutOfProcess,WidevineCdm",
                "--user-agent=" + CHROME_USER_AGENT,
                "--disable-blink-features=AutomationControlled",
                "--allow-running-insecure-content"
            ));
            File widevineDll = locateWidevineCdmDll();
            if (widevineDll != null) {
                String wvVer = getWidevineVersion(widevineDll);
                argList.add("--widevine-cdm-path=" + widevineDll.getAbsolutePath());
                argList.add("--widevine-cdm-version=" + wvVer);
            }
            argsField.set(cefAppInstance, argList.toArray(new String[0]));

            // Patch CefSettings on CefApp so user_agent_product ("MCEF-Modern/0") is replaced with empty string and cache_path is set
            Field settingsField = cefAppClass.getDeclaredField("settings_");
            settingsField.setAccessible(true);
            Object settings = settingsField.get(cefAppInstance);
            if (settings != null) {
                Class<?> settingsClass = settings.getClass();
                File profileDir = new File("config/mcef-modern/cache/profile");
                profileDir.mkdirs();
                File rootDir = new File("config/mcef-modern/cache");
                rootDir.mkdirs();
                setFieldIfPresent(settingsClass, settings, "cache_path", profileDir.getAbsolutePath());
                setFieldIfPresent(settingsClass, settings, "root_cache_path", rootDir.getAbsolutePath());
                setFieldIfPresent(settingsClass, settings, "user_agent", CHROME_USER_AGENT);
                setFieldIfPresent(settingsClass, settings, "user_agent_product", "");
                setFieldIfPresent(settingsClass, settings, "persist_session_cookies", Boolean.TRUE);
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
                        if ("__SPATIAL_INPUT_FOCUS__:1".equals(msg)) {
                            Minecraft mc = Minecraft.getInstance();
                            if (mc != null) {
                                mc.execute(() -> SpatialManager.onBrowserTextInputFocus(cefBrowser, true));
                            }
                            return Boolean.TRUE;
                        } else if ("__SPATIAL_INPUT_FOCUS__:0".equals(msg)) {
                            Minecraft mc = Minecraft.getInstance();
                            if (mc != null) {
                                mc.execute(() -> SpatialManager.onBrowserTextInputFocus(cefBrowser, false));
                            }
                            return Boolean.TRUE;
                        } else if (msg != null && msg.startsWith("__SPATIAL_MEDIA__:")) {
                            Minecraft mc = Minecraft.getInstance();
                            if (mc != null) {
                                String data = msg.substring("__SPATIAL_MEDIA__:".length());
                                mc.execute(() -> SpatialManager.onBrowserMediaState(cefBrowser, data));
                            }
                            return Boolean.TRUE;
                        } else if (msg != null && (msg.contains("instagram") || msg.contains("Instagram") || msg.contains("error") || msg.contains("Error") || msg.contains("SecurityError") || msg.contains("Failed"))) {
                            System.out.println("[SpatialWeb Browser Console] " + msg);
                        }
                        return Boolean.FALSE;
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
                                Object isValid = invokeNoArg(frame, "isValid");
                                if (isValid != null && !Boolean.TRUE.equals(isValid)) return null;
                                Method exec = executeJsMethod;
                                if (exec == null) {
                                    exec = frame.getClass().getMethod("executeJavaScript", String.class, String.class, int.class);
                                    exec.setAccessible(true);
                                    executeJsMethod = exec;
                                }
                                exec.invoke(frame, getStreamingCompatJs(), "spatialweb://streaming-compat", 0);
                                exec.invoke(frame, WALLPAPER_MODE_JS, "spatialweb://wallpaper-mode", 0);
                                if ("onLoadEnd".equals(name)) {
                                    exec.invoke(frame, SPATIAL_AUDIO_INIT_JS, "spatialweb://spatial-audio-init", 0);
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    } else if ("onLoadError".equals(name) && args != null && args.length >= 5) {
                        System.err.println("[SpatialWeb Browser LoadError] url=" + args[4] + " code=" + args[2] + " text=" + args[3]);
                    }
                    return null;
                }
            );
            Method addLoadHandler = client.getClass().getMethod("addLoadHandler", loadHandlerInterface);
            addLoadHandler.setAccessible(true);
            addLoadHandler.invoke(client, loadProxy);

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
                || targetHost.equals("instagram.com");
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

    public static void pollTextInputFocus(MCEFBrowser browser) {
        executeJavaScript(browser, FOCUS_TRACKER_JS, "spatialweb://focus-tracker");
    }

    public static void forceCheckFocus(MCEFBrowser browser) {
        executeJavaScript(browser, FORCE_CHECK_FOCUS_JS, "spatialweb://focus-check");
    }

    public static void blurActiveElement(MCEFBrowser browser) {
        executeJavaScript(browser, BLUR_ACTIVE_ELEMENT_JS, "spatialweb://blur-active");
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
        executeMainFrameJavaScript(browser, call, "spatialweb://spatial-audio");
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

    public static void loadUrl(MCEFBrowser browser, String url) {
        if (browser == null || url == null || url.isBlank()) return;
        try {
            Method m = browser.getClass().getMethod("loadURL", String.class);
            m.setAccessible(true);
            m.invoke(browser, url);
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

    private static void executeJavaScriptOnAllFrames(MCEFBrowser browser, String script, String sourceUrl) {
        if (browser == null) return;
        try {
            executeMainFrameJavaScript(browser, script, sourceUrl);

            Method getFrameIds = getFrameIdsMethod;
            if (getFrameIds == null) {
                getFrameIds = browser.getClass().getMethod("getFrameIdentifiers");
                getFrameIds.setAccessible(true);
                getFrameIdsMethod = getFrameIds;
            }
            Object idsObj = getFrameIds.invoke(browser);
            if (idsObj instanceof java.util.Collection<?> ids) {
                Method getFrameById = getFrameByIdMethod;
                if (getFrameById == null) {
                    getFrameById = browser.getClass().getMethod("getFrameByIdentifier", String.class);
                    getFrameById.setAccessible(true);
                    getFrameByIdMethod = getFrameById;
                }
                Method exec = executeJsMethod;
                for (Object id : ids) {
                    if (id instanceof String frameId) {
                        try {
                            Object frame = getFrameById.invoke(browser, frameId);
                            if (frame != null) {
                                Object isValid = invokeNoArg(frame, "isValid");
                                if (isValid == null || Boolean.TRUE.equals(isValid)) {
                                    Object isMain = invokeNoArg(frame, "isMain");
                                    if (Boolean.FALSE.equals(isMain)) {
                                        if (exec == null) {
                                            exec = frame.getClass().getMethod("executeJavaScript", String.class, String.class, int.class);
                                            exec.setAccessible(true);
                                            executeJsMethod = exec;
                                        }
                                        exec.invoke(frame, script, sourceUrl, 0);
                                    }
                                }
                            }
                        } catch (Throwable ignored) {}
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void executeMainFrameJavaScript(MCEFBrowser browser, String script, String sourceUrl) {
        executeJavaScript(browser, script, sourceUrl);
    }

    private static void executeJavaScript(MCEFBrowser browser, String script, String sourceUrl) {
        if (browser == null) return;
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
            if (frame == null) return;
            Object isValid = invokeNoArg(frame, "isValid");
            if (isValid != null && !Boolean.TRUE.equals(isValid)) {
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
        try {
            Method m = target.getClass().getMethod(methodName);
            m.setAccessible(true);
            return m.invoke(target);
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
            default -> java.awt.event.KeyEvent.VK_UNDEFINED;
        };
    }
}
