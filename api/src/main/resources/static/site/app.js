// The installable website ("app"): registers the service worker (/sw.js) and offers "Install" on phones.
(function () {
  if ('serviceWorker' in navigator) {
    window.addEventListener('load', function () {
      navigator.serviceWorker.register('/sw.js', { scope: '/' }).catch(function () { /* the site works without it */ });
    });
  }

  var standalone = window.matchMedia('(display-mode: standalone)').matches || window.navigator.standalone === true;
  if (standalone) return;                                   // already running as the app

  function box() { return document.getElementById('app-install'); }
  function show(which) {
    var b = box();
    if (!b) return;
    b.hidden = false;
    var hint = b.querySelector(which);
    if (hint) hint.hidden = false;
  }

  var ua = navigator.userAgent;
  var ios = /iPhone|iPad|iPod/.test(ua) || (navigator.platform === 'MacIntel' && navigator.maxTouchPoints > 1);

  // Android (Chrome, Edge, Samsung Internet): the browser lets us show our own Install button
  var deferred = null;
  window.addEventListener('beforeinstallprompt', function (e) {
    if (ios) return;
    e.preventDefault();
    deferred = e;
    show('[data-android-hint]');
    var btn = box() && box().querySelector('[data-install]');
    if (!btn) return;
    btn.hidden = false;
    btn.onclick = function () {
      deferred.prompt();
      deferred.userChoice.finally(function () { deferred = null; box().hidden = true; });
    };
  });
  window.addEventListener('appinstalled', function () { var b = box(); if (b) b.hidden = true; });

  // iPhone and iPad: Safari has no Install button, so explain "Share → Add to Home Screen"
  if (ios) document.addEventListener('DOMContentLoaded', function () { show('[data-ios-hint]'); });
})();

// Fields marked data-submit-on-change send their form as soon as they change (e.g. the priest booking day).
// A value names another field that must be filled first. (Kept out of the HTML so the page needs no inline script.)
document.addEventListener('change', function (e) {
  var el = e.target;
  if (!el || !el.hasAttribute || !el.hasAttribute('data-submit-on-change') || !el.form) return;
  var needs = el.getAttribute('data-submit-on-change');
  if (needs && el.form.elements[needs] && !el.form.elements[needs].value) return;
  el.form.submit();
});
