"use strict";

const path = location.pathname;
for (const section of document.querySelectorAll("[data-page]")) {
  section.hidden = section.dataset.page !== path;
}
for (const link of document.querySelectorAll("nav a")) {
  if (link.pathname === path) link.setAttribute("aria-current", "page");
}

const byId = (id) => document.getElementById(id);
async function load(path) {
  const response = await fetch(path, { cache: "no-store" });
  if (!response.ok) throw new Error("Данные временно недоступны.");
  return response.json();
}

async function updateStatus() {
  const login = byId("login-status");
  const game = byId("game-status");
  const online = byId("online");
  try {
    const result = await load("/api/status");
    for (const [node, open] of [[login, result.login], [game, result.game]]) {
      node.textContent = open ? "Доступен" : "Недоступен";
      node.classList.toggle("ready", open);
    }
    online.textContent = result.online ?? "—";
  } catch {
    login.textContent = game.textContent = "Нет данных";
    login.classList.remove("ready");
    game.classList.remove("ready");
    online.textContent = "—";
  }
}

const rankings = {
  level: ["Персонаж", "Уровень", ""],
  pvp: ["Персонаж", "PvP", "Уровень"],
  pk: ["Персонаж", "PK", "Уровень"],
  clans: ["Клан", "Репутация", "Уровень"],
  castles: ["Замок", "Налог, %", "Владелец"],
  heroes: ["Герой", "Побед за периоды", "ID класса"]
};

let rankRequest = 0;
async function updateRanking() {
  const current = ++rankRequest;
  const kind = byId("ranking-type").value;
  const message = byId("ranking-message");
  const table = byId("ranking-rows");
  const [name, value, detail] = rankings[kind];
  byId("rank-name").textContent = name;
  byId("rank-value").textContent = value;
  byId("rank-detail").textContent = detail;
  byId("rank-detail").hidden = !detail;
  message.textContent = "Загрузка…";
  table.replaceChildren();
  try {
    const data = await load("/api/top?" + new URLSearchParams({ type: kind }));
    if (current !== rankRequest) return;
    const rows = data.map((item, index) => {
      const row = document.createElement("tr");
      const fields = [index + 1, item.name, item.value];
      if (detail) fields.push(item.detail || "—");
      for (const field of fields) {
        const cell = document.createElement("td");
        cell.textContent = field;
        row.append(cell);
      }
      return row;
    });
    table.replaceChildren(...rows);
    message.textContent = rows.length ? "" : "Пока нет записей.";
  } catch (error) {
    if (current === rankRequest) message.textContent = error.message;
  }
}

if (path === "/") {
  updateStatus();
  setInterval(updateStatus, 15000);
}
if (path === "/rankings") {
  byId("ranking-type").addEventListener("change", updateRanking);
  updateRanking();
}
