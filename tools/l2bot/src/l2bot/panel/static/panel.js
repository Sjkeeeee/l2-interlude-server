(function () {
  "use strict";

  function qs(name) {
    var m = window.location.search.match(new RegExp("[?&]" + name + "=([^&]*)"));
    return m ? decodeURIComponent(m[1].replace(/\+/g, " ")) : "";
  }

  var token = qs("token") || (window.sessionStorage && sessionStorage.getItem("panel_token")) || "";
  if (token && window.sessionStorage) {
    try { sessionStorage.setItem("panel_token", token); } catch (e) {}
  }

  function withToken(url) {
    if (!token) return url;
    return url + (url.indexOf("?") >= 0 ? "&" : "?") + "token=" + encodeURIComponent(token);
  }

  function $(id) { return document.getElementById(id); }

  var applyingSettings = false;
  var currentBot = "all";
  var lastBots = [];
  var saveTimer = null;
  var lastReplyAt = 0;

  function setBar(fillId, textId, bar) {
    bar = bar || { cur: 0, max: 0, pct: 0 };
    var el = $(fillId);
    var tx = $(textId);
    if (el) el.style.width = (bar.pct || 0) + "%";
    if (tx) tx.firstChild ? (tx.textContent = bar.cur + " / " + bar.max) : (tx.textContent = bar.cur + " / " + bar.max);
  }

  function esc(s) {
    return String(s == null ? "" : s)
      .replace(/&/g, "&amp;")
      .replace(/</g, "&lt;")
      .replace(/>/g, "&gt;")
      .replace(/"/g, "&quot;");
  }

  function fmtTime(sec) {
    sec = Math.max(0, parseInt(sec, 10) || 0);
    var m = Math.floor(sec / 60);
    var s = sec % 60;
    return m + ":" + (s < 10 ? "0" : "") + s;
  }


  function botLabel(b) {
    if (!b) return "—";
    var name = b.id || (b.me && b.me.name) || "бот";
    var role = b.role ? (" · " + b.role) : "";
    return name + role;
  }

  function selectBot(id) {
    currentBot = id || "all";
    var st = window._lastState;
    if (st) render(st);
    else drawTabs(lastBots);
  }

  function drawTabs(bots) {
    var box = $("botTabs");
    if (!box) return;
    if (!bots || bots.length < 2) {
      box.innerHTML = "";
      return;
    }
    var html = '<button type="button" data-bot="all"' + (currentBot === "all" ? ' class="active"' : "") + ">Все</button>";
    for (var i = 0; i < bots.length; i++) {
      var id = bots[i].id || (bots[i].me && bots[i].me.name) || ("bot" + i);
      html += '<button type="button" data-bot="' + esc(id) + '"' + (currentBot === id ? ' class="active"' : "") + ">" + esc(id) + "</button>";
    }
    box.innerHTML = html;
  }

  function missionSummary(state) {
    if (!state.online) return "";
    var learn = state.learn || {};
    var shop = state.shop || {};
    var quest = state.quest || {};
    var safety = state.mission_safety || {};
    var labels = {off: "выкл.", ask: "по согласию", auto: "авто", auto_full: "авто"};
    var line = [
      "Учёба " + (labels[learn.mode] || "—"),
      "Закупка " + (labels[shop.mode] || "—"),
      "Квест " + (labels[quest.mode] || "—")
    ];
    if (quest.id != null) {
      line.push("Q" + quest.id + " " + quest.name + (quest.cond == null ? "" :
        (quest.cond === "completed" ? " завершён" : " · cond " + quest.cond)));
    }
    line.push(safety.busy ? "Занят" : (safety.safe ? "Безопасное окно" : (safety.reason || "—")));
    return line.join(" · ");
  }

  function weightText(me) {
    if (me.weight == null) return "—";
    return String(me.weight) + (me.weight_limit == null ? "" : " / " + me.weight_limit);
  }

  function drawLocalMap(view) {
    var section = $("mapSection");
    var canvas = $("localMap");
    if (!section || !canvas) return;
    section.hidden = !view;
    if (!view) return;
    var ctx = canvas.getContext("2d");
    if (!ctx) return;
    var pins = view.npcs || [];
    $("mapCaption").textContent = (view.zone ? view.zone + " · " : "") +
      "Радиус " + view.radius + " · NPC и мобы " + pins.length;

    var cx = canvas.width / 2;
    var cy = canvas.height / 2;
    var extent = Math.min(cx, cy) - 16;
    function project(p) {
      var dx = p.x - view.center.x;
      var dy = p.y - view.center.y;
      var length = Math.max(view.radius, Math.hypot(dx, dy));
      return [cx + dx * extent / length, cy + dy * extent / length];
    }
    function mark(point, color, size) {
      if (!point) return;
      var xy = project(point);
      ctx.fillStyle = color;
      ctx.beginPath();
      ctx.arc(xy[0], xy[1], size, 0, Math.PI * 2);
      ctx.fill();
    }

    ctx.clearRect(0, 0, canvas.width, canvas.height);
    ctx.strokeStyle = "#453b27";
    ctx.beginPath();
    ctx.arc(cx, cy, extent, 0, Math.PI * 2);
    ctx.stroke();
    if (view.destination) {
      var end = project(view.destination);
      ctx.strokeStyle = "#8871ab";
      ctx.beginPath();
      ctx.moveTo(cx, cy);
      ctx.lineTo(end[0], end[1]);
      ctx.stroke();
    }
    pins.forEach(function (pin) {
      mark(pin, pin.attackable ? "#e38168" : "#a2c9a1", 3);
    });
    mark(view.destination, "#c9aafb", 5);
    mark(view.leader, "#8dc4f2", 5);
    mark(view.center, "#e7ca76", 6);
  }

  function drawCards(bots) {
    var box = $("botCards");
    if (!box) return;
    if (!bots || bots.length < 2 || currentBot !== "all") {
      box.hidden = true;
      box.innerHTML = "";
      return;
    }
    box.hidden = false;
    var html = "";
    for (var i = 0; i < bots.length; i++) {
      var b = bots[i];
      var me = b.me || {};
      var hp = (me.hp && me.hp.pct) || 0;
      html += '<section class="card mini-bot"><div class="name">' + esc(b.id || me.name || "—") +
        (b.role ? '<span class="role-tag">' + esc(b.role) + "</span>" : "") +
        "</div><div class=\"meta\">" + esc(b.mode_label || "") + " · " + esc((me.class_name || "") + (me.level ? " ур. " + me.level : "")) +
        '</div><div class="bar hp" style="margin-top:8px"><i style="width:' + hp + '%"></i><em>' +
        ((me.hp && me.hp.cur) || 0) + " / " + ((me.hp && me.hp.max) || 0) + "</em></div>" +
        (b.online ? '<div class="mission-state">' + esc(missionSummary(b)) +
          "<br>Адена " + esc(String(me.adena || 0)) + " · Вес " + esc(weightText(me)) + "</div>" : "") +
        "</section>";
    }
    box.innerHTML = html;
  }

  function pickView(state) {
    var bots = state.bots || [];
    lastBots = bots;
    if (currentBot !== "all") {
      for (var i = 0; i < bots.length; i++) {
        var id = bots[i].id || (bots[i].me && bots[i].me.name);
        if (id === currentBot) return bots[i];
      }
    }
    return state;
  }

  function drawLog(entries) {
    var box = $("actLog");
    if (!box) return;
    var level = $("logLevel").value;
    var select = $("logComponent");
    var selected = select.value;
    var names = new Set(entries.map(function (entry) { return entry.logger; }).filter(Boolean));
    if (selected) names.add(selected);
    select.innerHTML = '<option value="">Все</option>' + Array.from(names).sort().map(function (name) {
      return '<option value="' + esc(name) + '">' + esc(name) + '</option>';
    }).join("");
    select.value = selected;
    var filtered = entries.filter(function (entry) {
      return (!level || entry.level === level) && (!selected || entry.logger === selected);
    });
    if (!filtered.length) {
      box.innerHTML = '<div class="muted">' + (entries.length ? "Нет записей по фильтру" : "пока пусто") + '</div>';
      return;
    }
    box.innerHTML = filtered.map(function (entry) {
      var category = [entry.level, entry.logger].filter(Boolean).join(" · ");
      return '<div><span class="ts">' + esc(entry.ts || "") + '</span>' +
        '<span class="log-category">' + esc(category) + '</span>' + esc(entry.msg || "") + '</div>';
    }).join("");
    box.scrollTop = box.scrollHeight;
  }

  function render(state) {
    if (!state) return;
    window._lastState = state;
    lastBots = state.bots || lastBots;
    drawTabs(lastBots);
    drawCards(lastBots);
    state = pickView(state);
    var online = !!state.online;
    var status = state.status || (online ? "online" : "offline");
    var dot = $("dot");
    var st = $("statusText");
    if (dot) {
      dot.className = "dot " + (online ? "on" : (status === "waiting" || status === "connecting" ? "wait" : "off"));
    }
    if (st) {
      st.textContent = online ? "в игре" : (status === "waiting" || status === "connecting" ? "ожидание входа…" : "не в игре");
    }

    var me = state.me || {};
    $("meName").textContent = me.name || "—";
    var meta = [];
    if (me.class_name && me.class_name !== "—") meta.push(me.class_name);
    if (me.level) meta.push("ур. " + me.level);
    if (me.dead) meta.push("мертв");
    if (me.sitting) meta.push("сидит");
    $("meMeta").textContent = meta.length ? meta.join(" · ") : (online ? "" : "ожидание входа в мир");
    setBar("hpFill", "hpText", me.hp);
    setBar("mpFill", "mpText", me.mp);
    setBar("cpFill", "cpText", me.cp);
    $("mePos").textContent = me.object_id ? (me.x + ", " + me.y + ", " + me.z) : "—";
    if ($("meExp")) {
      var pct = (me.exp_pct != null) ? me.exp_pct : 0;
      $("meExp").textContent = me.level ? (pct.toFixed(1) + "% (" + (me.exp || 0) + ")") : "—";
    }
    if ($("meSp")) $("meSp").textContent = (me.sp != null && me.object_id) ? String(me.sp) : "—";
    if ($("meAdena")) $("meAdena").textContent = (me.adena != null && me.object_id) ? String(me.adena) : "—";
    if ($("meWeight")) $("meWeight").textContent = online ? weightText(me) : "—";
    if ($("missionState")) $("missionState").textContent = missionSummary(state);
    drawLocalMap(state.map);
    if ($("meStart")) {
      var sm = state.start_mode || (state.settings && state.settings.start_mode) || "";
      $("meStart").textContent = sm === "test" ? "test" : (sm ? "fresh" : "—");
    }
    var box = $("skillList");
    if (box) {
      var skills = state.skills || [];
      if (!skills.length) box.textContent = "скиллы неизвестны";
      else {
        box.innerHTML = skills.map(function (s) {
          var label = (s.name || ("#" + s.id)) + " " + (s.level || 1);
          if (s.passive) label += " (пасс.)";
          return '<span class="skill">' + esc(label) + "</span>";
        }).join(" ");
      }
    }


    var pbox = $("pendingSkills");
    if (pbox) {
      var pending = (state.learn && state.learn.pending) || [];
      if (!pending.length) pbox.textContent = "нет доступных скиллов";
      else {
        pbox.innerHTML = pending.map(function (s) {
          var st = s.status || "";
          var label = (s.name || ("#" + s.skill_id)) + " " + (s.level || 1) + " — " + st;
          if (st === "need_sp" && s.need_sp) label += " (" + s.need_sp + " SP)";
          if (st === "need_book" && (s.book_name || s.book_id)) label += " (" + (s.book_name || s.book_id) + ")";
          if (st === "need_adena" && s.need_adena) label += " (" + s.need_adena + " аден)";
          return '<span class="skill ' + esc(st) + '">' + esc(label) + "</span>";
        }).join(" ");
      }
    }
    if ($("learnMode") && !applyingSettings && state.settings && state.settings.learn_skills) {
      $("learnMode").value = state.settings.learn_skills;
    }

    var tgt = state.target;
    if (tgt && tgt.name) {
      var hp = tgt.hp && tgt.hp.max ? " (" + tgt.hp.cur + "/" + tgt.hp.max + ")" : "";
      $("meTarget").textContent = tgt.name + hp;
    } else {
      $("meTarget").textContent = "нет";
    }

    $("modeBadge").textContent = state.mode_label || "—";
    $("followBadge").textContent = "ход: " + (state.follow_mode_label || "—");
    $("fmFree").className = state.follow_mode === "free" ? "active" : "";
    $("fmTarget").className = state.follow_mode === "target" ? "active" : "";

    var party = state.party || [];
    var pbox = $("partyList");
    if (!party.length) {
      pbox.innerHTML = '<div class="muted">' + (state.in_party ? "только вы" : "нет группы") + "</div>";
    } else {
      var html = "";
      for (var i = 0; i < party.length; i++) {
        var m = party[i];
        var pct = (m.hp && m.hp.pct) || 0;
        html += '<div class="member"><span class="nm">' + esc(m.name) +
          (m.leader ? '<span class="lead">лидер</span>' : "") +
          "</span><div class=\"mini\"><i style=\"width:" + pct + '%"></i></div>' +
          "<em>" + ((m.hp && m.hp.cur) || 0) + "/" + ((m.hp && m.hp.max) || 0) + "</em></div>";
      }
      pbox.innerHTML = html;
    }

    var buffs = state.buffs || [];
    var bbox = $("buffList");
    if (!buffs.length) {
      bbox.innerHTML = '<div class="muted">нет активных бафов</div>';
    } else {
      var bh = "";
      for (var b = 0; b < buffs.length; b++) {
        var bf = buffs[b];
        bh += '<div class="buff"><span>' + esc(bf.name) +
          ' <span class="who">→ ' + esc(bf.target) + "</span></span>" +
          '<span class="tm">' + fmtTime(bf.left) + "</span></div>";
      }
      bbox.innerHTML = bh;
    }

    var chat = state.chat || [];
    var cbox = $("chatLog");
    if (!chat.length) {
      cbox.innerHTML = '<div class="muted">пока пусто</div>';
    } else {
      var ch = "";
      for (var c = 0; c < chat.length; c++) {
        var line = chat[c];
        var cls = line.local && line.name === "Панель" ? "me" : (line.local ? "bot" : "");
        ch += '<div class="' + cls + '"><b>' + esc(line.name) + ":</b> " + esc(line.text) + "</div>";
      }
      cbox.innerHTML = ch;
      cbox.scrollTop = cbox.scrollHeight;
    }

    drawLog(state.log || []);

    var s = state.settings || {};
    if (!applyingSettings) {
      applyingSettings = true;
      if ("auto_heal" in s) $("autoHeal").checked = !!s.auto_heal;
      if ("auto_buff" in s) $("autoBuff").checked = !!s.auto_buff;
      if ("auto_assist" in s) $("autoAssist").checked = !!s.auto_assist;
      if ("heal_hp_percent" in s) {
        $("healPct").value = s.heal_hp_percent;
        $("healVal").textContent = s.heal_hp_percent + "%";
      }
      if ("follow_distance" in s) {
        $("followDist").value = s.follow_distance;
        $("distVal").textContent = s.follow_distance;
      }
      applyingSettings = false;
    }
  }

  function post(url, payload, cb) {
    var body = JSON.stringify(payload || {});
    if (window.fetch) {
      fetch(withToken(url), {
        method: "POST",
        headers: { "Content-Type": "application/json", "X-Panel-Token": token },
        body: body
      }).then(function (r) { return r.json(); }).then(function (j) { cb(null, j); }).catch(function (e) { cb(e); });
      return;
    }
    var xhr = new XMLHttpRequest();
    xhr.open("POST", withToken(url));
    xhr.setRequestHeader("Content-Type", "application/json");
    if (token) xhr.setRequestHeader("X-Panel-Token", token);
    xhr.onreadystatechange = function () {
      if (xhr.readyState !== 4) return;
      try { cb(null, JSON.parse(xhr.responseText || "{}")); }
      catch (e) { cb(e); }
    };
    xhr.send(body);
  }

  function getState() {
    if (window.fetch) {
      fetch(withToken("/api/state"), { headers: { "X-Panel-Token": token } })
        .then(function (r) { return r.json(); })
        .then(render)
        .catch(function () {});
      return;
    }
    var xhr = new XMLHttpRequest();
    xhr.open("GET", withToken("/api/state"));
    if (token) xhr.setRequestHeader("X-Panel-Token", token);
    xhr.onreadystatechange = function () {
      if (xhr.readyState === 4 && xhr.status === 200) {
        try { render(JSON.parse(xhr.responseText)); } catch (e) {}
      }
    };
    xhr.send();
  }

  function sendCommand(text) {
    text = (text || "").replace(/^\s+|\s+$/g, "");
    if (!text) return;
    $("cmdReply").className = "reply";
    $("cmdReply").textContent = "отправляю…";
    post("/api/command", { text: text, bot: currentBot }, function (err, res) {
      lastReplyAt = Date.now();
      if (err || !res) {
        $("cmdReply").className = "reply err";
        $("cmdReply").textContent = "ошибка сети";
        return;
      }
      if (res.state) render(res.state);
      $("cmdReply").className = "reply" + (res.ok ? "" : " err");
      $("cmdReply").textContent = res.reply || res.error || (res.ok ? "готово" : "не понял");
    });
  }

  function queueSettings() {
    if (applyingSettings) return;
    if (saveTimer) clearTimeout(saveTimer);
    saveTimer = setTimeout(pushSettings, 250);
  }

  function pushSettings() {
    var payload = {
      bot: currentBot,
      auto_heal: $("autoHeal").checked,
      auto_buff: $("autoBuff").checked,
      auto_assist: $("autoAssist").checked,
      heal_hp_percent: parseInt($("healPct").value, 10),
      follow_distance: parseInt($("followDist").value, 10),
      learn_skills: $("learnMode") ? $("learnMode").value : "ask"
    };
    post("/api/settings", payload, function (err, res) {
      if (!err && res && res.state) render(res.state);
    });
  }

  function onBtnClick(ev) {
    var t = ev.target;
    if (!t || !t.getAttribute) return;
    var cmd = t.getAttribute("data-cmd");
    if (cmd) sendCommand(cmd);
  }

  if ($("botTabs")) {
    $("botTabs").onclick = function (ev) {
      var t = ev.target;
      if (!t || !t.getAttribute) return;
      var id = t.getAttribute("data-bot");
      if (id) selectBot(id);
    };
  }
  $("cmdBtns").onclick = onBtnClick;
  $("fmFree").onclick = onBtnClick;
  $("fmTarget").onclick = onBtnClick;
  $("cmdForm").onsubmit = function (ev) {
    if (ev && ev.preventDefault) ev.preventDefault();
    sendCommand($("cmdText").value);
    $("cmdText").value = "";
    return false;
  };
  $("autoHeal").onchange = pushSettings;
  $("autoBuff").onchange = pushSettings;
  $("autoAssist").onchange = pushSettings;
  if ($("learnMode")) $("learnMode").onchange = pushSettings;
  $("logLevel").onchange = $("logComponent").onchange = function () {
    drawLog(window._lastState ? (window._lastState.log || []) : []);
  };
  $("healPct").oninput = function () {
    $("healVal").textContent = $("healPct").value + "%";
    queueSettings();
  };
  $("followDist").oninput = function () {
    $("distVal").textContent = $("followDist").value;
    queueSettings();
  };

  var usedSSE = false;
  var nosse = qs("nosse") === "1";
  if (window.EventSource && !nosse) {
    try {
      var es = new EventSource(withToken("/api/events"));
      es.onmessage = function (ev) {
        usedSSE = true;
        try { render(JSON.parse(ev.data)); } catch (e) {}
      };
      es.onerror = function () { /* fallback poll continues */ };
    } catch (e) {}
  }
  getState();
  setInterval(function () {
    if (!usedSSE) getState();
  }, 1000);
})();
