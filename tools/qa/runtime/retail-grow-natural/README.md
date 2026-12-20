# L2Dex 11.2: самостоятельный выбор Grow / SelfBuff

Отдельная Java-фикстура. Нужна одноразовая копия L2Dex и отдельная MariaDB; запускать только после конфигурирования и запуска изолированного LoginServer, из каталога game. Не подменять архив публикации. Компиляция с Java 27: `python3 prepare_overlay.py BASELINE/java TEMP/overlay`, затем javac с overlay и полным набором обычных исходников за вычетом AttackableAI.java, Creature.java и Attackable.java; при компиляции исключить *-sources.jar из classpath. Добавить оба Java-файла этой папки в список на компиляцию. Runtime classpath: сначала TEMP/classes, затем штатные бинарные libs. Команда: `java -Dretail.grow.isolated=true -cp "$TEMP/classes:../libs/*" RetailGrowNatural x y z farX farY seconds repeats`. Перенаправить обе трубы в лог; `python3 summarize.py < natural.log`. Это отдельный main от RetailGrowLive, не смешивать логи.

Выбрать через штатную карту/геодату пустую площадку без прежних NPC из теста/зон безопасности. far — минимум 1500 от центра, в соседней активной сетке: сама зона наблюдаемого NPC должна тикать; auto-augmented world/GM не годятся. Сначала один репрезентативный проход. Для статистического отчёта брать повторные независимые окна, указывать длину и реально наблюдённые THINK. Даже 120 секунд ≠ гарантированный выбор при chance 1/30: пригодных ACTIVE-тиков обычно меньше (spawn grace, AI, кулдаун и другие ветки). `0` наблюдений = не было в данном окне, не баг и не доказательство невозможности.

Четыре окна каждого свежего Grandis 20554 и Ghost 22009: far, приближение штатным перемещением без удара, физический удар, магия. Обычный видимый тестовый актор без GM; подготовка через fixture до окна. Для 21264 начинать в каждой отдельной серии с 21261: обычный физический либо магический урон, лог идентификаторов каждого естественного трансформа. Фаза 21264 после трансформа наследует hate; её нельзя считать отдельной проверкой 21264 вне боя или без игрока, и нельзя выдавать вид атаки на предформы за удар на финальную форму. Не достигнута 21264 / прервана серия / нет подтверждённого урона / неактивна зона = inconclusive или отдельная причина исхода; не подменять ручным spawn 21264.

В телеметрии: окно и время, ID шаблона и object ID, текущий AI intention, region/neighbors, nearby players, расстояние и LoS, агрессия, доступность randomwalk, выбор ID и display ID, MP/HP и активные эффекты. SELECT_IDLE_BUFF фиксирует только оба фактических idle BUFF-выбора; CAST_REQUEST фиксирует запрос для любой фазы и сам по себе не доказывает каст. CAST_BROADCAST — настоящий запуск серверного MagicSkillUse, не подтверждение получения пакета клиентом; для визуальной проверки необходим отдельно подключённый штатный клиент. SAMPLE даёт контекст появления/окончания эффекта; не эквивалент retail. HIT относится к штатной обработке удара. Никаких принудительных эффектов, навыков NPC, искусственной смены AI/aggro, фальсификации сетевых сообщений.

Непокрыто этим сценарием: прочие NPC, полный Grow-пул, все селекторы и промежуточные стадии/варианты, полнота кастов 4089–4092, клиентские эффекты и точная вероятность retail. В 21264 есть обычный XML skill 4091, но нет явного слота SelfBuff: это гипотеза для замера, не вывод об AI. Сравнить с клиентским наблюдением и источником поведения Interlude отдельно. Для масштабирования расширить whitelist, матрицу и заранее выделить группы: явный SelfBuff, skill только в общем списке, полиморф, отрицательный контроль без Grow. Артефакты только QA.
## Ubuntu CI entry point

`bash retail-grow-natural.sh <verified-server.zip> <full-source-commit> <local-Git-checkout> <natural-report.log>`.
Java 27, Python 3, Docker, GNU timeout and enough job time are required. No job is published or started by creating this file. The runner reads Java from the exact source commit to compile observer-only classes against the archive, uses its own loopback LoginServer/GameServer and disposable MariaDB, imports an empty schema, and compares a full ordered dump before/after exact restore. The archive is checked against its embedded commit and x1/D controls, Phantom/Grok are disabled and any LS/GS WARNING/SEVERE/ERROR fails the infrastructure gate. Each run produces a raw timestamp-relative report and JSON summary. Do not equate clean infrastructure with proof of natural casts.

Coordinates: isolated Hardin’s Academy match at **70400,100300,-3514**. At the pinned baseline, candidate X/Y is inside the native Grandis territory at `L2J_Mobius_CT_0_Interlude/dist/game/data/spawns/Giran/HardinsAcademy.xml`, zone `giran06_2221_15` (lines 15–25), Z bounds −3764…−3264. Far actor **71640,99100** is 1726 native units away in the same 2048-unit World grid (X=34, Y=48 for both; ground Z is checked at runtime). Validate these points in loaded geodata at runtime. Both coordinates are deliberate interior test locations derived from the native polygon, not an assertion that the XML supplies exact Z or LoS. NoSpawns excludes nearby original NPCs only in the temp copy. Subjects use their real templates in one comparable field; 22009 and 21261 are not historical Hardin spawns. This design does not establish behavior in their original biomes.

The repository’s geodata folder has only a README. Natural matching with geodata requires owner-supplied approved `22_21.l2j`, passed as `NAT_GEO_TILE` with pre-verified `NAT_GEO_SHA256`. Without it, default required mode blocks. Explicit `NAT_GEO_MODE=no-geo-smoke` is only a headless/infrastructure control, never map LoS, geodata or release evidence. No synthetic LoS, zone activation, aggression or forced NPC skills. Use `NAT_COHORT=20554,22009,21261,20552` to include Fettered Soul as same-territory negative Grow control (it can legitimately cast Haste 4074). Default cohort retains the first three; current baseline is not 138 complete.

Generate an inventory of eligible and deferred strata from exact source XML, independently of live measurements: `python3 natural_cohorts.py <Mobius module>/dist/game/data/stats/npcs`. It records the historical set of 138 active/commented named SelfBuff templates and direct 4091 references separately, including overlaps. Execute only selected small cohorts (up to 8, max timeout 6000 s) sequentially. IDs 21262–21264 are prohibited as direct cohort entries, use 21261 only. Keep demographic strata, completed windows, qualified positive/negative controls and not-observed outcomes separate. For templates with unrelated Grow skills expand the summarisers’ skill pool after validation; current classifier intentionally targets 4089–4092.

### Штатная плитка тестовой карты

Пакетный `windows-package/geodata-manifest.txt` и установщик геодаты проекта закрепляют плитку `22_21.l2j` из Zyno/L2J_Geodata_Hi5. На Ubuntu CI, прежде чем передать её тесту:

```bash
tile="$RUNNER_TEMP/22_21.l2j"
digest=0cb853cd598383d674d089baf02debe7c6f5f7102438a704b08097183a5ae54b
curl --fail --location --retry 3 --max-time 120 \
  'https://raw.githubusercontent.com/Zyno/L2J_Geodata_Hi5/2e1fd8d8c0e2db4d4a7d81786aa97d1c717198ea/geodata/22_21.l2j' -o "$tile"
test "$(stat -c%s "$tile")" = 8195692
printf '%s  %s\n' "$digest" "$tile" | sha256sum -c -
NAT_GEO_TILE="$tile" NAT_GEO_SHA256="$digest" \
  bash retail-grow-natural.sh "$archive" "$commit" "$checkout" "$report"
```

Эта плитка задаёт принятую тестовую геометрию L2Dex и происходит из Hi5. Положительный результат с ней не доказывает совпадение рельефа или LoS с retail Interlude.

### Независимые окна после пилота

Свежий видимый персонаж в обычной неулучшенной D-броне/бижутерии, без оружия и GM-модификаторов, на каждое окно. При 40% HP тест заканчивает окно и чистит только своих акторов; смерть тоже отдельный исход. Физический и магический ввод засчитываются лишь по штатному HIT от этого персонажа, а каст после атаки не засчитывается до первого подтверждённого HIT. Магия начинает примерно с 320 единиц, физический тест — с ближней дистанции. Пилотная позиция far в соседнем секторе давала IDLE; новая позиция находится в том же секторе снаружи агра. Если область не активна за 10 секунд либо видимое сближение не произошло за 25 секунд, окно заканчивается с конкретной причиной; препятствие реальной геодаты не обходится. Никакой опасный/укороченный прогон не выдаётся за полные 120 секунд.
