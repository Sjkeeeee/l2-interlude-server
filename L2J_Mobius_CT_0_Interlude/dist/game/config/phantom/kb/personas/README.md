# Phantom personas (Dot data)

Source: Google Sheets "L2Dex — характеры и реакции фантомов Interlude C6" by the owner's Dot agent,
https://docs.google.com/spreadsheets/d/1Ry2S-kcuak9_oSY9Xhm9vCgJmy_kfv7JbsqIkLLOyvk/edit (imported 2026-12-31).

- `archetypes.csv` — 28 archetypes (style, frequency limit, reactions to death, PK, drop, party invite, refusal, help, trade, insult, "ты бот?").
- `reactions.csv` — 364 lines (RU/EN, channels общий/пати/шепот/трейд/клан), each tied to a situation.
- `rules.csv` — 50 "bad → good" style pairs, used as fixtures for the style filter.

All lines are author-made («по образцу»). UTF-8 CSV.

Runtime notes:
- Only lines whose situation is a wired event are used (death, PK, rare drop, party invite, refusal, help request, trade, insult, "ты бот?", level up). Lines with [placeholders] are never spoken.
- Dot's "ты бот?" answers all confess being a server AI. By the owner's rule the phantom never confesses, so those answers are replaced by archetype-flavoured deflections in code (`PhantomPersonas`).
- Lines are filtered at load with the existing profanity/slur/link/RMT filter and the style filter.
