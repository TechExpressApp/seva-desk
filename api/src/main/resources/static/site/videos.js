// YouTube videos on the home page: a click plays the video in a window over the page (privacy-enhanced player).
// Without this script each card simply opens the video on YouTube.
(function () {
  var cards = document.querySelectorAll('[data-yt]');
  if (!cards.length) return;
  var box, frame, lastFocus;

  function close() {
    if (!box) return;
    frame.src = 'about:blank';
    box.hidden = true;
    document.body.style.overflow = '';
    if (lastFocus) lastFocus.focus();
  }

  function open(id, title) {
    if (!/^[A-Za-z0-9_-]{11}$/.test(id)) return false;
    if (!box) {
      box = document.createElement('div');
      box.className = 'video-modal';
      box.setAttribute('role', 'dialog');
      box.setAttribute('aria-modal', 'true');
      box.innerHTML = '<div class="video-modal-inner"><button type="button" class="video-close" aria-label="Close video">×</button>' +
        '<div class="video-frame"><iframe allow="accelerometer; autoplay; clipboard-write; encrypted-media; gyroscope; picture-in-picture; web-share"' +
        ' referrerpolicy="strict-origin-when-cross-origin" allowfullscreen></iframe></div></div>';
      document.body.appendChild(box);
      frame = box.querySelector('iframe');
      box.addEventListener('click', function (e) { if (e.target === box) close(); });
      box.querySelector('.video-close').addEventListener('click', close);
      document.addEventListener('keydown', function (e) { if (e.key === 'Escape' && !box.hidden) close(); });
    }
    lastFocus = document.activeElement;
    frame.title = title || 'Video';
    box.setAttribute('aria-label', title || 'Video');
    frame.src = 'https://www.youtube-nocookie.com/embed/' + id + '?autoplay=1&rel=0';
    box.hidden = false;
    document.body.style.overflow = 'hidden';
    box.querySelector('.video-close').focus();
    return true;
  }

  cards.forEach(function (card) {
    card.addEventListener('click', function (e) {
      if (e.ctrlKey || e.metaKey || e.shiftKey || e.button === 1) return;   // new tab: let the link work
      var title = card.querySelector('b');
      if (open(card.getAttribute('data-yt'), title ? title.textContent : '')) e.preventDefault();
    });
  });
})();
