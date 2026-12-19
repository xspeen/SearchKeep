(function () {
if (window.__skShellBooted) { return; }
window.__skShellBooted = true;

/* ---- Web Speech shim: Android WebView has no speechSynthesis ---- */
if (!('speechSynthesis' in window)) {
  function SkUtterance(text) {
    this.text = (text == null ? '' : String(text));
    this.lang = 'en-US'; this.rate = 1; this.pitch = 1; this.volume = 1;
    this.voice = null; this.onstart = null; this.onend = null; this.onerror = null;
  }
  window.SpeechSynthesisUtterance = SkUtterance;
  var skCurrent = null;
  var skSynth = {
    speaking: false, pending: false, paused: false,
    getVoices: function () { return []; },
    cancel: function () {
      try { SKNative.stopSpeak(); } catch (e) {}
      skSynth.speaking = false; skCurrent = null;
    },
    pause: function () {},
    resume: function () {},
    speak: function (u) {
      skCurrent = u || {};
      skSynth.speaking = true;
      try {
        SKNative.speak(String(skCurrent.text || ''), String(skCurrent.lang || 'en-US'), Number(skCurrent.rate) || 1);
      } catch (e) { skSynth.speaking = false; skCurrent = null; }
    }
  };
  window.speechSynthesis = skSynth;
  window.__skSpeakDone = function () {
    skSynth.speaking = false;
    var u = skCurrent; skCurrent = null;
    if (u && typeof u.onend === 'function') { try { u.onend(); } catch (e) {} }
  };
}

/* ---- Web Notifications shim: WebView has no Notification API ---- */
if (!('Notification' in window)) {
  function SkNotification(title, options) {
    var o = options || {};
    try { SKNative.postNotification(String(title == null ? '' : title), String(o.body == null ? '' : o.body)); } catch (e) {}
  }
  try {
    Object.defineProperty(SkNotification, 'permission', {
      get: function () {
        try { return SKNative.notifPermission(); } catch (e) { return 'default'; }
      }
    });
  } catch (e) { SkNotification.permission = 'default'; }
  SkNotification.requestPermission = function (cb) {
    try { SKNative.requestNotifications(); } catch (e) {}
    if (typeof cb === 'function') { try { cb('granted'); } catch (e) {} }
    return { then: function (f) { if (f) { try { f('granted'); } catch (e) {} } return this; }, catch: function () { return this; } };
  };
  window.Notification = SkNotification;
}

/* ---- Intro once: returning users see only the splash, then the app ---- */
try {
  var SK_INTRO_KEY = 'search_keep_intro_done_v1';
  var skLanding = document.getElementById('landing');
  var skFooter = document.getElementById('landingFooter');
  var skAskNotify = function (delay) {
    setTimeout(function () { try { SKNative.requestNotifications(); } catch (e) {} }, delay);
  };
  if (skLanding && skFooter) {
    if (localStorage.getItem(SK_INTRO_KEY) === '1') {
      skFooter.classList.add('compressed');
      skLanding.classList.add('app-entered');
      skAskNotify(3500);
    } else {
      var skBtn = document.getElementById('actionBtn');
      if (skBtn) {
        skBtn.addEventListener('click', function () {
          try {
            var skLabel = document.getElementById('actionBtnLabel');
            if (skLabel && skLabel.textContent === 'Get Started') {
              localStorage.setItem(SK_INTRO_KEY, '1');
              skAskNotify(1200);
            }
          } catch (e) {}
        });
      }
    }
  }
} catch (e) {}

/* ---- Note textarea auto-grow ----
   The design's note editor textarea is a fixed-height box (min-height 140px).
   Long pasted text gets clipped inside it and ends up hidden behind the
   floating format strip instead of laying out over the note background.
   This grows the textarea to fit its content (Keep-style) so pasted text
   always lays out on the background. The design itself is not modified. */
try {
  var skTa = document.getElementById('editorNoteTextarea');
  if (skTa) {
    var skGrow = function () {
      try {
        if (skTa.style.display === 'none' || skTa.offsetParent === null) return;
        skTa.style.height = 'auto';
        var h = skTa.scrollHeight;
        skTa.style.height = h > 0 ? (h + 2) + 'px' : '';
      } catch (e) {}
    };
    skTa.addEventListener('input', skGrow);
    skTa.addEventListener('paste', function () { setTimeout(skGrow, 20); });
    window.addEventListener('resize', function () { setTimeout(skGrow, 60); });
    /* the editor body is a flex column; without this the grown textarea is
       squeezed back to the visible height and the text clips again */
    skTa.style.flexShrink = '0';
    var skHook = function (name) {
      var fn = window[name];
      if (typeof fn === 'function') {
        window[name] = function () {
          var r = fn.apply(this, arguments);
          setTimeout(skGrow, 80);
          return r;
        };
      }
    };
    skHook('openFullEditor');
    skHook('openExistingNoteInEditor');
    skGrow();
  }
} catch (e) {}

/* ---- Dynamic Island quick notes ----
   Notes saved from the island overlay are stored natively (the overlay
   WebView cannot reach this page's localStorage). Import them into the
   design's own note storage on load and whenever the app comes back to
   the front, then re-render. The design itself is not modified. */
function skImportQuickNotes() {
  try {
    if (!window.SKNative || !SKNative.takeQuickNotes) return;
    var raw = SKNative.takeQuickNotes();
    if (!raw) return;
    var arr = JSON.parse(raw);
    if (!Array.isArray(arr) || !arr.length) return;
    if (typeof notesData === 'undefined' || typeof persistNotes !== 'function') return;
    arr.forEach(function (txt) {
      var body = String(txt == null ? '' : txt);
      var nl = body.indexOf('\n');
      var title = nl > 0 ? body.slice(0, nl).trim() : '';
      var text = nl > 0 ? body.slice(nl + 1).trim() : body;
      notesData.unshift({
        id: Date.now() + Math.floor(Math.random() * 999),
        title: title,
        body: text,
        trashed: false,
        pinned: false,
        editedAt: 'just now'
      });
    });
    persistNotes();
    if (typeof activeWorkspaceTab !== 'undefined') { try { activeWorkspaceTab = 'home'; } catch (e) {} }
    if (typeof renderWorkspace === 'function') { try { renderWorkspace(); } catch (e) {} }
    if (typeof showSlowMoTopToast === 'function') {
      try { showSlowMoTopToast(arr.length + (arr.length > 1 ? ' notes' : ' note') + ' from Dynamic Island', 'blue'); } catch (e) {}
    }
  } catch (e) {}
}
setTimeout(skImportQuickNotes, 250);
document.addEventListener('visibilitychange', function () {
  if (!document.hidden) { setTimeout(skImportQuickNotes, 150); }
});

/* ---- Safe-area probe: env() support check for older WebViews ---- */
function skProbeSafeArea(pass) {
  try {
    var d = document.createElement('div');
    d.style.cssText = 'position:fixed;top:-9999px;left:-9999px;visibility:hidden;padding-top:env(safe-area-inset-top);padding-bottom:env(safe-area-inset-bottom);';
    document.body.appendChild(d);
    var cs = getComputedStyle(d);
    var t = Math.round(parseFloat(cs.paddingTop) || 0);
    var b = Math.round(parseFloat(cs.paddingBottom) || 0);
    d.parentNode.removeChild(d);
    SKNative.safeAreaProbe(t, b, pass);
  } catch (e) {}
}
skProbeSafeArea(1);
setTimeout(function () { skProbeSafeArea(2); }, 1500);
})();
