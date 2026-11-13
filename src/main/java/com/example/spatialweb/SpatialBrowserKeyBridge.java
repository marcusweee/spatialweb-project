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
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/146.0.0.0 Safari/537.36";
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
          if (window.location && window.location.protocol === 'about:') return;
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
                  { brand: 'Chromium', version: '146' },
                  { brand: 'Google Chrome', version: '146' }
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

          // 1. YouTube & Web Video Instant Ad Fast-Forward & Skip + Home Hover Preview Crash Guard
          const installYtHoverPreviewGuard = () => {
            try {
              if (!window.location || !window.location.hostname || !window.location.hostname.includes('youtube.com')) return;
              if (document.getElementById('__spatial_yt_preview_guard')) return;
              const root = document.head || document.documentElement;
              if (!root) return;
              const st = document.createElement('style');
              st.id = '__spatial_yt_preview_guard';
              st.textContent = 'ytd-video-preview, #video-preview, ytd-thumbnail-overlay-inline-playback-renderer { display: none !important; pointer-events: none !important; }';
              root.appendChild(st);
            } catch (e) {}
          };
          installYtHoverPreviewGuard();

          // Hard block of YouTube inline hover playback (home feed / search results thumbnails).
          // Hovering a thumbnail spins up a second, muted inline player which crashes the CEF renderer.
          try {
            if (window.location && window.location.hostname && window.location.hostname.includes('youtube.com') && !window.__spatialYtInlineBlock) {
              window.__spatialYtInlineBlock = true;
              const PREVIEW_SEL = 'ytd-video-preview, #video-preview, #inline-preview-player, ytd-thumbnail, a#thumbnail, ytd-rich-grid-media, ytd-rich-item-renderer, ytd-video-renderer, ytd-compact-video-renderer, ytd-grid-video-renderer, ytd-playlist-renderer, yt-lockup-view-model, ytm-shorts-lockup-view-model, ytd-reel-item-renderer';
              const isInWatchPlayer = (el) => {
                try { return !!(el && el.closest && el.closest('#movie_player, #shorts-player, ytd-shorts')); } catch (e) { return false; }
              };
              const isPreviewTarget = (t) => {
                try {
                  if (!t || t.nodeType !== 1 || !t.closest) return false;
                  if (isInWatchPlayer(t)) return false;
                  return !!t.closest(PREVIEW_SEL);
                } catch (e) { return false; }
              };
              const hoverTypes = ['mouseover', 'mouseenter', 'mousemove', 'mouseout', 'mouseleave', 'pointerover', 'pointerenter', 'pointermove', 'pointerout', 'pointerleave'];
              for (const type of hoverTypes) {
                window.addEventListener(type, (ev) => {
                  if (isPreviewTarget(ev.target)) {
                    ev.stopImmediatePropagation();
                  }
                }, true);
              }
              const isPreviewMedia = (el) => {
                try {
                  if (!el || !el.closest) return false;
                  if (el.closest('#inline-preview-player, ytd-video-preview, #video-preview')) return true;
                  const player = el.closest('.html5-video-player');
                  if (player && player.id && player.id !== 'movie_player' && player.id !== 'shorts-player') return true;
                  return false;
                } catch (e) { return false; }
              };
              const origPause = HTMLMediaElement.prototype.pause;
              const origPlay = HTMLMediaElement.prototype.play;
              HTMLMediaElement.prototype.play = function(...a) {
                if (isPreviewMedia(this)) {
                  try { origPause.call(this); } catch (e) {}
                  return Promise.reject(new DOMException('Inline preview blocked', 'NotAllowedError'));
                }
                return origPlay.apply(this, a);
              };
            }
          } catch (e) {}

          setInterval(() => {
            try {
              if (!window.location || !window.location.hostname || !window.location.hostname.includes('youtube.com')) return;
              installYtHoverPreviewGuard();
              const previewVids = document.querySelectorAll('ytd-video-preview video, #video-preview video, #inline-preview-player video');
              for (let i = 0; i < previewVids.length; i++) {
                try { if (!previewVids[i].paused) previewVids[i].pause(); } catch (e) {}
              }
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
                if (dest && this.context && !this.context.__spatialInternal && !(window.OfflineAudioContext && this.context instanceof window.OfflineAudioContext) && dest === this.context.destination) {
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
            let scanPending = false;
            const observer = new MutationObserver(() => {
              if (scanPending) return;
              scanPending = true;
              setTimeout(() => {
                scanPending = false;
                scanDomMedia();
              }, 150);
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
                    ]
                  }, '*');
                  return;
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

            try {
              const domMedia = document.querySelectorAll('video, audio');
              for (let i = 0; i < domMedia.length; i++) {
                if (!domMedia[i].__spatialSeen) {
                  hookMediaElement(domMedia[i]);
                }
              }
            } catch (e) {}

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

    private static final String[] CEF_ARGS = {
        "--autoplay-policy=no-user-gesture-required",
        "--disable-features=EncryptedMediaHdcpPolicyCheck,PreloadMediaEngagementData,MediaEngagementBypassAutoplayPolicies,MediaFoundationD3D11VideoCapture,MediaFoundationVideoEncodeAccelerator,AllowWgcScreenCapturer,AllowWgcWindowCapturer,ZeroCopyTabCapture,WebGPU,WebGPUService,SkiaGraphite,Vulkan,SpareRendererForSitePerProcess",
        "--enable-features=PlatformHEVCDecoderSupport,AudioServiceOutOfProcess",
        "--disable-webgpu",
        "--disable-webrtc-hw-encoding",
        "--disable-webrtc-hw-decoding",
        "--disable-accelerated-video-encode",
        "--disable-gpu-memory-buffer-video-frames",
        "--user-agent=" + CHROME_USER_AGENT,
        "--disable-blink-features=AutomationControlled",
        "--allow-running-insecure-content",
        "--use-fake-ui-for-media-stream"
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
                                    Object cefBrowser = args[0];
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
                        if (isMain || !"ERR_ABORTED".equals(errText)) {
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
                                        setHdr.invoke(request, "Sec-CH-UA", "\"Not(A:Brand\";v=\"8\", \"Chromium\";v=\"146\", \"Google Chrome\";v=\"146\"", true);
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
                            if (burst <= 3) {
                                System.err.println("[SpatialWeb] Renderer process terminated (status=" + status + ", burst=" + burst + "), reloading page...");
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

          if (!navigator.mediaDevices) return;
          const origEnum = navigator.mediaDevices.enumerateDevices
            ? navigator.mediaDevices.enumerateDevices.bind(navigator.mediaDevices)
            : null;
          const origGum = navigator.mediaDevices.getUserMedia
            ? navigator.mediaDevices.getUserMedia.bind(navigator.mediaDevices)
            : null;

          const RING_SIZE = 32768;
          const PREBUFFER_SAMPLES = 3840; // 80ms jitter buffer at 48kHz
          const MAX_LATENCY_SAMPLES = 12000; // 250ms cap
          const ring = new Float32Array(RING_SIZE);
          let writeIdx = 0;
          let readIdx = 0;
          let buffered = 0;
          let playing = false;
          let lastSample = 0;
          let micCtx = null;
          let workletPort = null;

          function pushSamples(int16Arr) {
            if (workletPort) {
              const floats = new Float32Array(int16Arr.length);
              for (let i = 0; i < int16Arr.length; i++) {
                floats[i] = int16Arr[i] / 32768.0;
              }
              workletPort.postMessage(floats, [floats.buffer]);
              return;
            }
            for (let i = 0; i < int16Arr.length; i++) {
              if (buffered >= RING_SIZE) {
                readIdx = (readIdx + 1) % RING_SIZE;
                buffered--;
              }
              ring[writeIdx] = int16Arr[i] / 32768.0;
              writeIdx = (writeIdx + 1) % RING_SIZE;
              buffered++;
            }
            if (buffered > MAX_LATENCY_SAMPLES) {
              const drop = buffered - (PREBUFFER_SAMPLES + 960);
              readIdx = (readIdx + drop) % RING_SIZE;
              buffered -= drop;
            }
            if (!playing && buffered >= PREBUFFER_SAMPLES) {
              playing = true;
            }
          }

          window.__spatialPushMicPcm = (b64) => {
            if (!window.__spatialVoiceMicEnabled || !b64) return;
            if (micCtx && micCtx.state === 'suspended') {
              micCtx.resume().catch(() => {});
            }
            try {
              const bin = atob(b64);
              const bytes = new Uint8Array(bin.length);
              for (let i = 0; i < bin.length; i++) {
                bytes[i] = bin.charCodeAt(i);
              }
              const evenLen = bytes.length & ~1;
              if (evenLen > 0) {
                pushSamples(new Int16Array(bytes.buffer, 0, evenLen / 2));
              }
            } catch (e) {}
          };

          function configureVirtualAudioTrack(track) {
            if (!track) return;
            const origGetSettings = track.getSettings ? track.getSettings.bind(track) : () => ({});
            track.getSettings = () => ({
              ...origGetSettings(),
              autoGainControl: false,
              noiseSuppression: false,
              echoCancellation: false,
              channelCount: 1,
              sampleRate: 48000,
              deviceId: 'spatialweb-voicechat-mic'
            });
            track.applyConstraints = async () => {};
          }

          function createVirtualMicStream() {
            const AudioCtx = window.AudioContext || window.webkitAudioContext;
            const ctx = new AudioCtx({ sampleRate: 48000 });
            micCtx = ctx;
            if (ctx.state === 'suspended') {
              ctx.resume().catch(() => {});
            }
            const dest = ctx.createMediaStreamDestination();
            dest.stream.getAudioTracks().forEach(configureVirtualAudioTrack);

            // Try AudioWorklet on real-time audio thread first; fallback to ScriptProcessor(2048) if CSP blocks blob:
            let usedWorklet = false;
            if (ctx.audioWorklet) {
              try {
                const workletSrc = `
                  class SpatialMicProc extends AudioWorkletProcessor {
                    constructor() {
                      super();
                      this.RING = 32768;
                      this.PREBUF = 3840;
                      this.MAXLAT = 12000;
                      this.ring = new Float32Array(this.RING);
                      this.w = 0; this.r = 0; this.buf = 0;
                      this.playing = false; this.last = 0;
                      this.port.onmessage = (e) => {
                        const arr = e.data;
                        for (let i = 0; i < arr.length; i++) {
                          if (this.buf >= this.RING) { this.r = (this.r + 1) % this.RING; this.buf--; }
                          this.ring[this.w] = arr[i];
                          this.w = (this.w + 1) % this.RING;
                          this.buf++;
                        }
                        if (this.buf > this.MAXLAT) {
                          const d = this.buf - (this.PREBUF + 960);
                          this.r = (this.r + d) % this.RING;
                          this.buf -= d;
                        }
                        if (!this.playing && this.buf >= this.PREBUF) this.playing = true;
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
                          out[i] = s;
                        } else {
                          this.playing = false;
                          this.last *= 0.85;
                          out[i] = Math.abs(this.last) < 0.0001 ? 0 : this.last;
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
                  const node = new AudioWorkletNode(ctx, 'spatial-mic-proc', { numberOfInputs: 0, numberOfOutputs: 1, outputChannelCount: [1] });
                  workletPort = node.port;
                  node.connect(dest);
                  URL.revokeObjectURL(blobUrl);
                }).catch(() => {
                  workletPort = null;
                  const proc = ctx.createScriptProcessor(2048, 1, 1);
                  proc.onaudioprocess = (ev) => {
                    const out = ev.outputBuffer.getChannelData(0);
                    for (let i = 0; i < out.length; i++) {
                      if (playing && buffered > 0) {
                        const s = ring[readIdx];
                        readIdx = (readIdx + 1) % RING_SIZE;
                        buffered--;
                        lastSample = s;
                        out[i] = s;
                      } else {
                        playing = false;
                        lastSample *= 0.85;
                        out[i] = Math.abs(lastSample) < 0.0001 ? 0 : lastSample;
                      }
                    }
                  };
                  proc.connect(dest);
                });
              } catch (e) {
                usedWorklet = false;
              }
            }
            if (!usedWorklet) {
              const proc = ctx.createScriptProcessor(2048, 1, 1);
              proc.onaudioprocess = (ev) => {
                const out = ev.outputBuffer.getChannelData(0);
                for (let i = 0; i < out.length; i++) {
                  if (playing && buffered > 0) {
                    const s = ring[readIdx];
                    readIdx = (readIdx + 1) % RING_SIZE;
                    buffered--;
                    lastSample = s;
                    out[i] = s;
                  } else {
                    playing = false;
                    lastSample *= 0.85;
                    out[i] = Math.abs(lastSample) < 0.0001 ? 0 : lastSample;
                  }
                }
              };
              proc.connect(dest);
            }
            return dest.stream;
          }

          // Virtual Webcam (<canvas>.captureStream)
          let camCanvas = null;
          let camCtx = null;
          let camImg = null;
          let camLoading = false;

          function ensureCamCanvas() {
            if (!camCanvas) {
              if (!document || !document.createElement) return null;
              const c = document.createElement('canvas');
              if (!c || typeof c.getContext !== 'function') return null;
              camCanvas = c;
              camCanvas.width = 640;
              camCanvas.height = 360;
              camCtx = camCanvas.getContext('2d', { willReadFrequently: true });
              if (camCtx) {
                camCtx.fillStyle = '#000000';
                camCtx.fillRect(0, 0, camCanvas.width, camCanvas.height);
              }
            }
            return camCanvas;
          }

          window.__spatialPushCamBlack = () => {
            if (!camCtx || !camCanvas) return;
            camCtx.fillStyle = '#000000';
            camCtx.fillRect(0, 0, camCanvas.width, camCanvas.height);
          };

          window.__spatialPushCamFrame = (b64) => {
            if (!window.__spatialVoiceCamEnabled || !b64 || camLoading) return;
            ensureCamCanvas();
            if (!camImg) {
              camImg = new Image();
              camImg.onload = () => {
                camLoading = false;
                if (camImg.naturalWidth > 0 && camImg.naturalHeight > 0 &&
                    (camCanvas.width !== camImg.naturalWidth || camCanvas.height !== camImg.naturalHeight)) {
                  camCanvas.width = camImg.naturalWidth;
                  camCanvas.height = camImg.naturalHeight;
                }
                if (camCtx) camCtx.drawImage(camImg, 0, 0, camCanvas.width, camCanvas.height);
              };
              camImg.onerror = () => { camLoading = false; };
            }
            camLoading = true;
            camImg.src = 'data:image/jpeg;base64,' + b64;
          };

          function createVirtualCamStream() {
            const canvas = ensureCamCanvas();
            const fps = window.__spatialVoiceCamFps || 15;
            return canvas.captureStream(fps);
          }

          if (origEnum) {
            navigator.mediaDevices.enumerateDevices = async () => {
              let list = [];
              try { list = await origEnum(); } catch (e) {}
              let result = list;
              if (window.__spatialVoiceMicEnabled) {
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
                  ...nonAudioInputs
                ];
              }
              if (window.__spatialVoiceCamEnabled) {
                const nonVideoInputs = result.filter(d => d && d.kind !== 'videoinput');
                result = [
                  ...nonVideoInputs,
                  {
                    deviceId: 'spatialweb-screen-cam',
                    kind: 'videoinput',
                    label: 'SpatialWeb Screen Cam (In-Game)',
                    groupId: 'spatialweb-cam',
                    toJSON() { return this; }
                  }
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
        })();
        """;

    public static void setVirtualMicState(MCEFBrowser browser, boolean enabled, int port) {
        if (browser == null) return;
        String js = VIRTUAL_MIC_JS
            + "\nwindow.__spatialVoiceMicEnabled = " + enabled + ";"
            + "\nwindow.__spatialVoiceMicPort = " + port + ";"
            + (enabled ? "\ntry { if (navigator.mediaDevices) navigator.mediaDevices.dispatchEvent(new Event('devicechange')); } catch (e) {}" : "");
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
            + "\nif (!" + enabled + " && window.__spatialPushCamBlack) window.__spatialPushCamBlack();"
            + (enabled ? "\ntry { if (navigator.mediaDevices) navigator.mediaDevices.dispatchEvent(new Event('devicechange')); } catch (e) {}" : "");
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

    private static void executeMainFrameJavaScript(MCEFBrowser browser, String script, String sourceUrl) {
        executeJavaScript(browser, script, sourceUrl);
    }

    private static void executeJavaScript(MCEFBrowser browser, String script, String sourceUrl) {
        if (browser == null) return;
        try {
            Object checkFrame = getMainFrame(browser);
            if (checkFrame != null) {
                Object isValid = invokeNoArg(checkFrame, "isValid");
                if (isValid != null && !Boolean.TRUE.equals(isValid)) {
                    return;
                }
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
