// "Ask Prabhuji": the question box in the corner of every page. Visitors first give their name and an email or
// WhatsApp number; the visitor id the server returns is kept in this browser (localStorage). The conversation is
// kept in this tab (sessionStorage) so it survives moving between pages; each question is sent with the turns before it.
(function () {
  var root = document.querySelector('[data-chat]');
  if (!root) return;

  var KEY = 'ask-prabhuji';
  var openBtn = root.querySelector('[data-chat-open]');
  var panel = root.querySelector('.chat-panel');
  var log = root.querySelector('[data-chat-log]');
  var form = root.querySelector('[data-chat-form]');
  var input = form.querySelector('textarea');
  var send = form.querySelector('button');
  var suggest = root.querySelector('[data-chat-suggest]');
  var signin = root.querySelector('[data-chat-signin]');
  var signinError = root.querySelector('[data-chat-signin-error]');
  var leftNote = root.querySelector('[data-chat-left]');
  var VISITOR = 'ask-prabhuji-visitor';
  var history = load();
  var visitor = loadVisitor();
  var busy = false;

  function loadVisitor() {
    try { return JSON.parse(localStorage.getItem(VISITOR)); } catch (e) { return null; }
  }
  function saveVisitor(v) {
    visitor = v;
    try { if (v) localStorage.setItem(VISITOR, JSON.stringify(v)); else localStorage.removeItem(VISITOR); }
    catch (e) { /* private mode: asked again next visit */ }
  }
  function showLeft(n) {
    if (typeof n !== 'number') return;
    leftNote.textContent = n === 1 ? '1 question left today. ' : n + ' questions left today. ';
  }
  // the question box once we know who is asking, the sign-in form until then
  function showSignedIn() {
    var known = !!(visitor && visitor.id);
    signin.hidden = known;
    form.hidden = !known;
    if (suggest) suggest.hidden = !known || history.messages.length > 0;
    if (!known) leftNote.textContent = '';
  }

  function load() {
    try { return JSON.parse(sessionStorage.getItem(KEY)) || { open: false, messages: [] }; }
    catch (e) { return { open: false, messages: [] }; }
  }
  function save() {
    try { sessionStorage.setItem(KEY, JSON.stringify(history)); } catch (e) { /* private mode: not kept */ }
  }

  // ---- a small, safe Markdown subset: **bold**, "- " lists, [links](url), paragraphs --------------------------
  function esc(s) {
    return s.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
  }
  function inline(s) {
    s = esc(s);
    s = s.replace(/\*\*([^*]+)\*\*/g, '<b>$1</b>');
    return s.replace(/\[([^\]]+)\]\(([^)\s]+)\)/g, function (m, text, url) {
      var u = url.replace(/&amp;/g, '&');
      if (/^\/(?!\/)/.test(u)) return '<a href="' + esc(u) + '">' + text + '</a>';
      if (/^https:\/\//i.test(u)) return '<a href="' + esc(u) + '" target="_blank" rel="noopener">' + text + '</a>';
      return text;                                         // anything else (javascript:, data:) stays plain text
    });
  }
  function markdown(text) {
    var html = '', list = null;
    text.split(/\n/).forEach(function (line) {
      var item = line.match(/^\s*(?:[-*•]|\d+[.)])\s+(.*)$/);
      if (item) {
        var type = /^\s*\d/.test(line) ? 'ol' : 'ul';
        if (list !== type) { if (list) html += '</' + list + '>'; html += '<' + type + '>'; list = type; }
        html += '<li>' + inline(item[1]) + '</li>';
        return;
      }
      if (list) { html += '</' + list + '>'; list = null; }
      if (line.trim()) html += '<p>' + inline(line.replace(/^#+\s*/, '')) + '</p>';
    });
    if (list) html += '</' + list + '>';
    return html;
  }

  // ---- showing messages --------------------------------------------------------------------------------------
  function bubble(role, text, sources) {
    var div = document.createElement('div');
    div.className = 'chat-msg ' + (role === 'user' ? 'me' : 'them');
    if (role === 'user') div.textContent = text;
    else {
      div.innerHTML = markdown(text);
      if (sources && sources.length) {
        var p = document.createElement('p');
        p.className = 'chat-sources';
        p.appendChild(document.createTextNode('Sources: '));
        sources.forEach(function (s, i) {
          if (!/^https:\/\//i.test(s.url)) return;
          if (i) p.appendChild(document.createTextNode(' · '));
          var a = document.createElement('a');
          a.href = s.url; a.target = '_blank'; a.rel = 'noopener';
          a.textContent = s.title || s.url;
          p.appendChild(a);
        });
        div.appendChild(p);
      }
    }
    log.appendChild(div);
    log.scrollTop = log.scrollHeight;
    return div;
  }

  function setOpen(open) {
    panel.hidden = !open;
    root.classList.toggle('is-open', open);
    openBtn.setAttribute('aria-expanded', String(open));
    history.open = open;
    save();
    if (open) {
      log.scrollTop = log.scrollHeight;
      (visitor ? input : signin.querySelector('input')).focus({ preventScroll: true });
    }
  }

  function ask(question) {
    question = question.trim();
    if (!question || busy) return;
    if (!visitor) { showSignedIn(); return; }
    if (suggest) suggest.hidden = true;
    busy = true;
    send.disabled = true;
    history.messages.push({ role: 'user', text: question });
    save();
    bubble('user', question);
    var waiting = bubble('assistant', '');
    waiting.classList.add('chat-wait');
    waiting.innerHTML = '<span></span><span></span><span></span>';
    waiting.setAttribute('aria-label', 'Prabhuji is thinking');

    var turns = history.messages.slice(-12).map(function (m) { return { role: m.role, text: m.text }; });
    fetch('/api/public/chat', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ visitor: visitor.id, messages: turns })
    }).then(function (res) {
      return res.json().catch(function () { return {}; }).then(function (body) { return { ok: res.ok, body: body }; });
    }).catch(function () {
      return { ok: false, body: {} };
    }).then(function (r) {
      waiting.remove();
      var answer = (r.body && r.body.answer) || 'Forgive me, something went wrong. Please try again in a moment.';
      if (r.ok) {
        history.messages.push({ role: 'assistant', text: answer, sources: r.body.sources || [] });
        save();
      } else {
        history.messages.pop();                            // not answered: don't send it as history next time
        save();
      }
      var b = bubble('assistant', answer, r.ok ? r.body.sources : null);
      if (!r.ok) b.classList.add('chat-error');
      if (r.body) showLeft(r.body.questionsLeft);
      if (r.body && r.body.signIn) { saveVisitor(null); showSignedIn(); }   // not known here (any more)
      busy = false;
      send.disabled = false;
      input.focus({ preventScroll: true });
    });
  }

  // ---- before the first question: name and email or WhatsApp ----------------------------------------------------
  signin.addEventListener('submit', function (e) {
    e.preventDefault();
    var data = new FormData(signin);
    var details = {
      fullName: (data.get('fullName') || '').trim(),
      email: (data.get('email') || '').trim(),
      whatsapp: (data.get('whatsapp') || '').trim(),
      updates: data.get('updates') === 'yes',
      website: data.get('website') || ''
    };
    signinError.hidden = true;
    if (!details.email && !details.whatsapp) {
      signinError.textContent = 'Please enter your email or your WhatsApp number.';
      signinError.hidden = false;
      return;
    }
    var button = signin.querySelector('button');
    button.disabled = true;
    fetch('/api/public/chat/visitor', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(details)
    }).then(function (res) {
      return res.json().catch(function () { return {}; }).then(function (body) { return { ok: res.ok, body: body }; });
    }).catch(function () {
      return { ok: false, body: {} };
    }).then(function (r) {
      button.disabled = false;
      if (!r.ok || !r.body.visitor) {
        signinError.textContent = r.body.message || 'Something went wrong. Please try again in a moment.';
        signinError.hidden = false;
        return;
      }
      saveVisitor({ id: r.body.visitor, name: r.body.fullName });
      showSignedIn();
      showLeft(r.body.questionsLeft);
      var first = r.body.fullName.split(' ')[0];
      bubble('assistant', 'Thank you, ' + first + '! What would you like to ask?');
      input.focus({ preventScroll: true });
    });
  });

  // ---- wiring -------------------------------------------------------------------------------------------------
  history.messages.forEach(function (m) { bubble(m.role, m.text, m.sources); });
  showSignedIn();
  if (history.open) setOpen(true);

  openBtn.addEventListener('click', function () { setOpen(panel.hidden); });
  root.querySelector('[data-chat-close]').addEventListener('click', function () { setOpen(false); openBtn.focus(); });
  document.addEventListener('keydown', function (e) {
    if (e.key === 'Escape' && !panel.hidden) { setOpen(false); openBtn.focus(); }
  });
  if (suggest) suggest.addEventListener('click', function (e) {
    if (e.target.tagName === 'BUTTON') ask(e.target.textContent);
  });
  form.addEventListener('submit', function (e) {
    e.preventDefault();
    var q = input.value;
    input.value = '';
    input.style.height = '';
    ask(q);
  });
  input.addEventListener('keydown', function (e) {
    if (e.key === 'Enter' && !e.shiftKey && !e.isComposing) { e.preventDefault(); form.requestSubmit(); }
  });
  input.addEventListener('input', function () {
    input.style.height = '';
    input.style.height = Math.min(input.scrollHeight, 120) + 'px';
  });
})();
