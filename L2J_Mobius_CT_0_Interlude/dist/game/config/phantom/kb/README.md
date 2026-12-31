# Phantom knowledge base (Dot research)

Source: the knowledge base built by the owner's Dot agent (research assistant) on 2026-12-30/31:

- Google Sheet "L2Dex — база знаний фантомов Interlude C6 x1" (7 tabs, 960 rows): https://docs.google.com/spreadsheets/d/1JPkdTb5Eutt_nen8FqYFVcGPuuGZL-8TIwGbHsgyZbs/edit
- Google Doc "30 принципов сильного игрока Interlude" (saved here as `principles.md`): https://docs.google.com/document/d/1kWiWZLD-sF3SqFbSn97lkErXqyWxlNhwu2YcB7f5_8s/edit

The material is **community-sourced** (public forums, old guides, wiki pages, and this repository's own datapack files). It is **not verified on our build** by live play. A `?` in any cell means the value is unknown, unconfirmed or disputed between sources; do not treat it as confirmed.

## Files

| File | Content | Rows |
|---|---|---:|
| `1_locations.csv` | Hunting locations/subzones, lv 1-80, with mobs and levels | 81 |
| `2_raid_bosses.csv` | Raid bosses and epics: level, location, respawn, mechanics, tactics, drop | 208 |
| `3_party_buffs.csv` | Party and buff scenarios by level band | 28 |
| `4_professions.csv` | 2nd -> 3rd profession pairs: skill priority, buffs, gear by grade, route | 31 pairs (62 classes) |
| `5_pvp.csv` | PvP scenarios and mechanics | 46 |
| `6_economy.csv` | Market prices, craft and trade notes (retail servers, dated) | 78 |
| `7_chat_culture.csv` | Chat lines (410) and slang terms (78) | 488 |
| `principles.md` | 30 principles of a strong Interlude player | - |
| `validation.csv` | Per-row validation status used by the runtime loader | 960 |
| `VALIDATION.md` | Validation report: matched / mismatched / unknown per section | - |

All CSV files are UTF-8, comma-separated, with a header row; quoted fields may contain commas and newlines. Column headers are the original Russian ones.

## Validation and runtime use

`validation.csv` marks every row `matched`, `mismatched` or `unknown` against the datapack (see `VALIDATION.md`). The loader (`PhantomKnowledgeBase`) uses **only `matched` rows** at runtime; mismatched and unknown rows stay here for reference.

Switches in `config/Custom/Phantom.ini` (all default True):

- `KnowledgeBaseEnabled`: master switch for loading the KB.
- `KnowledgeBaseChatEnabled`, `KnowledgeBaseChatPercent`: matched culture lines may replace a mapped template chat reply with the given chance, after a content filter (slurs, links, RMT, ads, contacts, names).
- `KnowledgeBaseSpotsEnabled`: matched locations are extra hunting spot candidates, tried only when the tuned spots found nothing.
- `KnowledgeBasePartyBuffsEnabled`: matched party/buff scenarios are loaded as data for the combat meta templates.

To re-run the validation from the repository root:

    python3 tools/qa/phantom/validate_kb.py L2J_Mobius_CT_0_Interlude/dist/game/config/phantom/kb L2J_Mobius_CT_0_Interlude/dist --write

`VALIDATION.md` in this PR was generated from that `validation.csv`.
