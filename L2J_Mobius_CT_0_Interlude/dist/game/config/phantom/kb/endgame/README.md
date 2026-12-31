# Phantom endgame reference (Dot data)

Source: the endgame reference built by the owner's Dot agent, Google Sheet "L2Dex — справочник эндгейма Interlude C6":
https://docs.google.com/spreadsheets/d/1cQzexkl29Nk7UciqObgHqri_XTVHN_qgAoHnGK5UYtU/edit

The material separates Interlude C6 rules, this server's settings and tactical hypotheses. It has not been verified by live play in this change.
A `?` means unknown or unconfirmed. Original status values are preserved.

## Files

| File | Content | Rows |
|---|---|---:|
| `sieges.csv` | Осады замков и КХ: castle and clan hall sieges | 61 |
| `olympiad.csv` | Олимпиада: rules and matchups for 31 professions | 54 |
| `seven_signs.csv` | Seven Signs: periods, seals, currency, six catacombs and eight necropolises | 52 |
| `epics.csv` | Эпики: Antharas, Valakas, Baium, Zaken, Queen Ant and Frintezza | 63 |
| `validation.csv` | Per-row validation status, source-row SHA-256 and resolved datapack data | 230 |
| `VALIDATION.md` | Validation report: matched / mismatched / unknown | - |

CSV files are UTF-8 with the original Russian headers. The added `source_urls` column preserves the source hyperlinks and links from cell notes.

## Validation and runtime use

Only rows marked `matched` in `validation.csv` are loaded. If a source row changes, its checksum no longer matches and the row is ignored until validation is rerun.
A matched row confirms identifying data, not every tactical recommendation.

All switches are in `config/Custom/Phantom.ini` and default to True:

- `EndgameKbEnabled`: master switch.
- `EndgameKbSevenSignsEnabled`: loads Seven Signs data.
- `EndgameKbSpotsEnabled`: adds validated catacombs and necropolises as candidates for existing phantom-only parties when spot intelligence is enabled. Every member must be within the level band and allowed by the current Seven Signs period and seal ownership. Recruitment and result periods are closed for these trips. The party enters and leaves through the native `DungeonGatekeeper` handler. Parties already assigned to dedicated catacomb tasks are left to those tasks; the dedicated routes in PR #224 are unchanged.
- `EndgameKbCurrencyEnabled`: keeps blue, green and red seal stones (6360, 6361, 6362) and Ancient Adena (5575) when selling loot or setting up private stores. In town, a phantom near a priest of its own cabal contributes seal stones during the competition and collects Ancient Adena rewards during seal validation, using native priest handlers.
- `EndgameKbOlympiadEnabled`: exposes qualitative per-opponent hints through `PhantomCombatMeta.getOlympiadMatchup()`. Data only; does not register phantoms for the Olympiad.
- `EndgameKbSiegesEnabled`: loads siege data for `PhantomEndgameKb.sieges()` and `siegesForZone()`. Data only.
- `EndgameKbEpicsEnabled`: loads epic data for `PhantomEndgameKb.epics()` and `epic()`. Data only.

Ancient Adena is retained; phantoms do not automatically spend it at Mammon or convert it to Adena.

Re-run validation from the repository root (without `--write` the command checks that generated files are current):

    python3 tools/qa/phantom/validate_endgame.py L2J_Mobius_CT_0_Interlude/dist/game/config/phantom/kb/endgame L2J_Mobius_CT_0_Interlude/dist --write
