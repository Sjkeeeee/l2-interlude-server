"use strict";

const id = (name) => document.getElementById(name);
const all = (selector) => Array.from(document.querySelectorAll(selector));
const newToken = location.hash.slice(1);
if (newToken) {
  sessionStorage.setItem("l2dex-panel-token", newToken);
  history.replaceState(null, "", "/");
}
const token = sessionStorage.getItem("l2dex-panel-token") || "";
let active = "overview";
let iniRevision = "";
let iniFile = "";
let logRequest = 0;
let refreshing = false;
let runningJob = false;
let previousJob = "";

function feedback(message, isError = false) {
  const target = id("feedback");
  target.hidden = !message;
  target.textContent = message;
  target.toggleAttribute("data-error", isError);
}

async function api(path, fields) {
  const response = await fetch("/api/" + path, {
    headers: { Authorization: "Bearer " + token },
    method: fields ? "POST" : "GET",
    body: fields ? new URLSearchParams(fields) : undefined
  });
  const data = await response.json();
  if (!response.ok) throw new Error(data.error);
  return data;
}

function attempt(fn) {
  return async (event) => {
    event?.preventDefault();
    try {
      await fn(event);
    } catch (error) {
      feedback(error.message, true);
    }
  };
}

function node(tag, text) {
  const element = document.createElement(tag);
  if (text !== undefined) element.textContent = text;
  return element;
}

function rows(target, entries, columns) {
  const fragment = document.createDocumentFragment();
  for (const cells of entries) {
    const tr = node("tr");
    for (const content of cells) {
      const cell = node("td");
      if (content instanceof Node) cell.append(content);
      else cell.textContent = content;
      tr.append(cell);
    }
    fragment.append(tr);
  }
  if (!entries.length) {
    const tr = node("tr");
    const td = node("td", "Нет данных");
    td.colSpan = columns;
    tr.append(td);
    fragment.append(tr);
  }
  target.replaceChildren(fragment);
}

function button(text, action) {
  const element = node("button", text);
  element.type = "button";
  element.dataset.job = "";
  element.disabled = runningJob;
  element.addEventListener("click", attempt(action));
  return element;
}

function busy(value) {
  runningJob = value;
  for (const control of all("[data-job], [data-process]")) control.disabled = value;
}

async function job(path, fields) {
  busy(true);
  try {
    await api(path, fields);
    previousJob = "Выполняется операция…";
    feedback(previousJob);
  } catch (error) {
    busy(false);
    throw error;
  }
}

function distribution(target, values) {
  rows(target, Object.entries(values), 2);
}

async function refresh() {
  if (refreshing || !token) return;
  refreshing = true;
  try {
    const { servers, job: operation } = await api("status");
    const states = {
      ready: "Работает",
      starting: "Запускается",
      waiting: "Ожидание запуска или остановки",
      stopped: "Остановлен",
      unavailable: "Состояние недоступно"
    };
    for (const role of ["login", "game"]) id(role + "-state").textContent = states[servers[role]];
    id("online").textContent = servers.online >= 0 ? servers.online : "—";
    id("stage").textContent = servers.stage ? "Стадия " + servers.stage : "";
    id("phantom-count").textContent = servers.phantoms >= 0 ? servers.phantoms : "—";
    if (active === "phantom") {
      distribution(id("levels"), servers.levels);
      distribution(id("classes"), servers.classes);
    }
    if (previousJob !== operation.message) {
      const completed = !operation.busy && previousJob;
      previousJob = operation.message;
      if (operation.message) feedback(operation.message, operation.error);
      if (completed && active === "backups") await backups(false);
      if (completed && active === "accounts") await accounts();
    }
    busy(operation.busy);
    if (active === "logs") await logs();
  } catch (error) {
    feedback(error.message, true);
  } finally {
    refreshing = false;
  }
}

async function logs() {
  const request = ++logRequest;
  const query = new URLSearchParams({ role: id("log-role").value, level: id("log-level").value });
  const data = await api("logs?" + query);
  if (request !== logRequest) return;
  const element = id("log-text");
  const text = data.length ? data.join("\n") : "Подходящих строк пока нет.";
  if (text === element.textContent) return;
  const offset = element.scrollTop;
  element.textContent = text;
  element.scrollTop = id("log-follow").checked ? element.scrollHeight : offset;
}

async function settings() {
  const file = id("ini-file").value;
  const data = await api("ini?" + new URLSearchParams({ file }));
  if (file !== id("ini-file").value) return;
  iniFile = file;
  iniRevision = data.version;
  const fields = document.createDocumentFragment();
  for (const field of data.fields) {
    const label = node("label");
    label.className = "field";
    const description = node("span");
    description.append(node("strong", field.name), node("small", field.description));
    if (field.comment) description.append(node("small", field.comment));
    const control = node(field.type === "boolean" ? "select" : "input");
    if (field.type === "boolean") {
      for (const value of ["True", "False"]) {
        const option = node("option", value === "True" ? "Да" : "Нет");
        option.value = value;
        control.append(option);
      }
      field.value = field.value.toLowerCase() === "true" ? "True" : "False";
    } else if (["integer", "port", "number"].includes(field.type)) {
      control.type = "number";
      control.step = field.type === "number" ? "any" : "1";
      if (field.type === "port") {
        control.min = "1";
        control.max = "65535";
      }
    }
    control.name = field.name;
    control.value = field.value;
    control.dataset.original = control.value;
    label.append(description, control);
    fields.append(label);
  }
  id("ini-fields").replaceChildren(fields);
  filterSettings();
}

function filterSettings() {
  const term = id("ini-search").value.toLowerCase();
  for (const field of all("#ini-fields .field")) {
    field.hidden = !field.textContent.toLowerCase().includes(term);
  }
}

async function backups(refreshSchedule = true) {
  const data = await api("backups");
  if (refreshSchedule) id("schedule-time").value = data.schedule;
  id("backup-last").textContent = data.last ? ["Последняя попытка", data.last, data.result].join(" · ") : "";
  rows(id("backup-rows"), data.files.map((file) => [
    file.name, new Date(file.modified).toLocaleString("ru-RU"),
    new Intl.NumberFormat("ru-RU", { style: "unit", unit: "megabyte", maximumFractionDigits: 2 }).format(file.size / 1_000_000),
    button("Восстановить", async () => {
      if (confirm("Заменить текущую базу этой установки выбранной копией? Оба сервера должны быть остановлены.")) {
        await job("backups", { action: "restore", confirm: "restore", file: file.name });
      }
    })
  ]), 4);
}

async function accounts() {
  const prefix = id("account-prefix").value;
  const data = await api("accounts?" + new URLSearchParams({ prefix }));
  rows(id("account-rows"), data.map(({ login, access }) => {
    const input = node("input");
    input.type = "number";
    input.setAttribute("aria-label", "Уровень доступа " + login);
    input.min = "0";
    input.max = "127";
    input.value = Math.max(0, access);
    input.disabled = access < 0;
    const actions = node("div");
    actions.className = "actions";
    if (access >= 0) {
      actions.append(button("Сохранить права", () => job("accounts", { login, access: input.value, action: "access" })));
    }
    actions.append(button(access < 0 ? "Разблокировать" : "Заблокировать", () =>
      job("accounts", { login, action: access < 0 ? "unban" : "ban" })));
    return [login + (access < 0 ? " · заблокирован" : ""), input, actions];
  }), 3);
}

for (const tab of all("nav button")) {
  tab.addEventListener("click", attempt(async () => {
    active = tab.dataset.tab;
    for (const other of all("nav button")) {
      if (other === tab) other.setAttribute("aria-current", "page");
      else other.removeAttribute("aria-current");
      id(other.dataset.tab).hidden = other !== tab;
    }
    if (active === "ini") await settings();
    if (active === "logs") await logs();
    if (active === "accounts") await accounts();
    if (active === "backups") await backups();
    if (active === "phantom") await refresh();
  }));
}
for (const control of all("[data-process]")) {
  control.addEventListener("click", attempt(() =>
    job("process", { role: control.parentElement.dataset.server, action: control.dataset.process })));
}
id("log-role").addEventListener("change", attempt(logs));
id("log-level").addEventListener("change", attempt(logs));
id("ini-search").addEventListener("input", filterSettings);
id("ini-file").addEventListener("change", attempt(settings));
id("ini-form").addEventListener("submit", attempt(async () => {
  if (!iniFile || iniFile !== id("ini-file").value) return;
  const values = { file: iniFile, version: iniRevision };
  for (const control of all("#ini-fields [name]")) {
    if (control.value !== control.dataset.original) values[control.name] = control.value;
  }
  await api("ini", values);
  await settings();
  feedback("Настройки сохранены.");
}));
id("backup-create").addEventListener("click", attempt(() => job("backups", { action: "create" })));
id("schedule-form").addEventListener("submit", attempt(async () => {
  await api("schedule", { time: id("schedule-time").value });
  feedback("Расписание сохранено.");
}));
id("find-accounts").addEventListener("submit", attempt(accounts));
id("create-account").addEventListener("submit", attempt(async (event) => {
  const form = event.currentTarget;
  const fields = Object.fromEntries(new FormData(form));
  await job("accounts", { ...fields, action: "create" });
  form.reset();
}));
if (token) {
  refresh();
  setInterval(refresh, 2500);
} else {
  feedback("Откройте адрес с ключом из окна запуска панели.", true);
  busy(true);
}
