'use strict';

const byId = (id) => document.getElementById(id);
let session;

async function api(route, values) {
    const options = values === undefined ? {} : {
        method: 'POST',
        headers: {'X-CSRF-Token': session.csrf},
        body: new URLSearchParams(values)
    };
    const response = await fetch('/gm/api/' + route, options);
    if (!response.ok) {
        throw new Error(await response.text());
    }
    return response.json();
}

async function run(action) {
    byId('notice').textContent = '';
    try {
        await action();
    } catch (error) {
        byId('notice').textContent = error.message;
    }
}

async function refreshOnline() {
    byId('online').textContent = (await api('online', {})).online;
}

function displaySession() {
    byId('login').hidden = Boolean(session.gm);
    byId('panel').hidden = !session.gm;
    byId('gm').textContent = session.gm;
    if (!session.gm) {
        for (const id of ['characters', 'inventory', 'logOutput', 'history']) byId(id).replaceChildren();
        byId('inventoryTitle').hidden = true;
        byId('moderation').reset();
        byId('search').reset();
        byId('log').reset();
    }
}

function table(target, rows, columns, action) {
    const root = byId(target);
    if (rows.length === 0) {
        root.textContent = 'Записей нет.';
        return;
    }
    const data = document.createElement('table');
    const head = data.createTHead().insertRow();
    for (const [, title] of columns) {
        const cell = document.createElement('th');
        cell.textContent = title;
        head.append(cell);
    }
    if (action) head.append(document.createElement('th'));
    const body = data.createTBody();
    for (const row of rows) {
        const line = body.insertRow();
        for (const [key] of columns) line.insertCell().textContent = row[key];
        if (action) {
            const button = document.createElement('button');
            button.type = 'button';
            button.textContent = 'Инвентарь';
            button.addEventListener('click', () => run(() => action(row)));
            line.insertCell().append(button);
        }
    }
    root.replaceChildren(data);
}

byId('login').addEventListener('submit', (event) => {
    event.preventDefault();
    const form = event.currentTarget;
    const values = new FormData(form);
    form.reset();
    run(async () => {
        session = await api('login', values);
        displaySession();
        await refreshOnline();
    });
});

byId('logout').addEventListener('click', () => run(async () => {
    await api('logout', {});
    session = await api('session');
    displaySession();
}));

byId('refresh').addEventListener('click', () => run(refreshOnline));

byId('search').addEventListener('submit', (event) => {
    event.preventDefault();
    const values = new FormData(event.currentTarget);
    run(async () => {
        const characters = await api('characters', values);
        table('characters', characters, [
            ['char_name', 'Персонаж'], ['account_name', 'Аккаунт'], ['level', 'Уровень'],
            ['classid', 'ID класса'], ['online', 'В сети']
        ], async (character) => {
            const result = await api('inventory', {id: character.charId});
            byId('moderation').elements.account.value = character.account_name;
            byId('inventoryTitle').hidden = false;
            byId('inventoryTitle').textContent = 'Инвентарь · ' + character.char_name;
            table('inventory', result, [
                ['object_id', 'ID объекта'], ['item_id', 'ID предмета'], ['count', 'Количество'],
                ['enchant_level', 'Заточка'], ['loc', 'Раздел']
            ]);
        });
    });
});

byId('log').addEventListener('submit', (event) => {
    event.preventDefault();
    const values = new FormData(event.currentTarget);
    run(async () => { byId('logOutput').textContent = (await api('item-log', values)).join('\n'); });
});

byId('moderation').addEventListener('submit', (event) => {
    event.preventDefault();
    const form = event.currentTarget;
    const decision = event.submitter?.value;
    if (decision !== 'ban' && decision !== 'unban') return;
    const values = new FormData(form);
    run(async () => {
        await api(decision, values);
        form.elements.reason.value = '';
        byId('notice').textContent = decision === 'ban' ? 'Аккаунт заблокирован.' : 'Аккаунт разблокирован.';
    });
});

byId('audit').addEventListener('click', () => run(async () => {
    table('history', await api('audit', {}), [
        ['created_at', 'Время'], ['gm', 'GM'], ['action', 'Действие'], ['target', 'Цель'], ['reason', 'Причина']
    ]);
}));

run(async () => {
    session = await api('session');
    displaySession();
    if (session.gm) await refreshOnline();
});
