#!/usr/bin/env python3
"""Hand-written walkthroughs (from the Mobius scripts) for Fate's Whisper, Mimir's Elixir and Possessor of a Precious Soul 1-4,
run in this order on one char so the earlier rewards (Star of Destiny, letters, subclass) carry over. usage: subgen.py SPAWN_DIR > subchain.tsv
Kill steps without coordinates spawn the mob next to the bot (raids included). 'f' req = brought from outside, GM-supplied."""
import glob, re, sys
locs = {}
for f in glob.glob(sys.argv[1] + '/**/*.xml', recursive=True):
    for m in re.finditer(r'<npc id="(\d+)" x="(-?\d+)" y="(-?\d+)" z="(-?\d+)"', open(f, errors='replace').read()): locs.setdefault(int(m[1]), '%s:%s:%s' % (m[2], m[3], m[4]))
Q = {
 234: ("Fate's Whisper", 5, 75, [
  ('accept', 'event', 'created', 1, 31002, '31002-03.htm', '', '', '', ''),
  ('kill_cabrio', 'kill', 1, 1, '-', '-', '', '25035', '', ''),
  ('chest_cabrio', 'talk', 1, 1, 31027, '-', '', '', '4666:1', ''),
  ('reorin_orb', 'talk', 1, 2, 31002, '-', '', '', '', '4666:1'),
  ('kill_kernon', 'kill', 2, 2, '-', '-', '', '25054', '', ''),
  ('chest_kernon', 'talk', 2, 2, 31028, '-', '', '', '4667:1', ''),
  ('kill_golkonda', 'kill', 2, 2, '-', '-', '', '25126', '', ''),
  ('chest_golkonda', 'talk', 2, 2, 31029, '-', '', '', '4668:1', ''),
  ('kill_hallate', 'kill', 2, 2, '-', '-', '', '25220', '', ''),
  ('chest_hallate', 'talk', 2, 2, 31030, '-', '', '', '4669:1', ''),
  ('reorin_scepters', 'talk', 2, 3, 31002, '-', '', '', '', '4667:1'),
  ('cliff_varnish', 'event', 3, 3, 30182, '30182-01c.htm', '', '', '4672:1', ''),
  ('reorin_varnish', 'talk', 3, 4, 31002, '-', '', '', '', '4672:1'),
  ('ferris_hammer', 'talk', 4, 4, 30847, '-', '', '', '4670:1', ''),
  ('reorin_hammer', 'talk', 4, 5, 31002, '-', '', '', '', '4670:1'),
  ('zenkin', 'event', 5, 6, 30178, '30178-01a.htm', '', '', '', ''),
  ('kaspar', 'event', 6, 7, 30833, '30833-01b.htm', '', '', '4665:1', ''),
  ('baium_pipette', 'kill', 7, 7, '-', '-', '', '29020', '4673:1', '', '4665'),
  ('kaspar_red', 'talk', 7, 8, 30833, '-', '', '', '4671:1', '4673:1'),
  ('reorin_mold', 'talk', 8, 9, 31002, '-', '', '', '', '4671:1'),
  ('reorin_crystals', 'talk', 9, 10, 31002, '-', '', '', '', '1460:984', '-', '1460:984'),
  ('pick_b', 'event', 10, 10, 31002, 'confirmWeapon', 'selectBGrade_79', '', '', '', '-', '79:1'),
  ('pick_a', 'deliver', 10, 'completed', 31002, 'selectAGrade_80', '', '', '5011:1', '79:1', '-', '79:1')]),
 235: ("Mimir's Elixir", 5, 75, [
  ('accept', 'event', 'created', 1, 30721, '30721-06.htm', '', '', '', '', '-', '5011:1f'),
  ('ladd_silver', 'talk', 1, 2, 30721, '-', '', '', '', '', '-', '6320:1f'),
  ('joan', 'event', 2, 3, 30718, '30718-03.htm', '', '', '', ''),
  ('sage_stone', 'kill', 3, 4, '-', '-', '', '20965', '6322:1', ''),
  ('joan_gold', 'talk', 4, 5, 30718, '-', '', '', '6321:1', '6322:1'),
  ('ladd_stone', 'event', 5, 6, 30721, '30721-12.htm', '', '', '5905:1', ''),
  ('blood_fire', 'kill', 6, 7, '-', '-', '', '21090', '6318:1', ''),
  ('urn', 'event', 7, 8, 31149, '31149-success.htm', '31149-02.htm,31149-03.htm,31149-05.htm,31149-07.htm', '', '6319:1', '6318:1'),
  ('ladd_finish', 'deliver', 8, 'completed', 30721, '30721-16.htm', '', '', '729:1', '6319:1')]),
 241: ("Possessor of a Precious Soul - 1", -1, 76, [
  ('accept', 'event', 'created', 1, 31739, '31739-03.htm', '', '', '', ''),
  ('gabrielle', 'event', 1, 2, 30753, '30753-02.htm', '', '', '', ''),
  ('gilmore', 'event', 2, 3, 30754, '30754-02.htm', '', '', '', ''),
  ('baraham', 'kill', 3, 4, '-', '-', '', '27113', '7587:1', ''),
  ('talien_legend', 'event', 4, 5, 31739, '31739-07.htm', '', '', '', '7587:1'),
  ('kantabilon', 'event', 5, 6, 31042, '31042-02.htm', '', '', '', ''),
  ('succubus_claws', 'kill', 6, 7, '-', '-', '', '20244,20245', '7597:10', ''),
  ('kantabilon_claws', 'event', 7, 8, 31042, '31042-05.htm', '', '', '7589:1', '7597:10'),
  ('talien_echo', 'event', 8, 9, 31739, '31739-10.htm', '', '', '', '7589:1'),
  ('stedmiel', 'event', 9, 10, 30692, '30692-02.htm', '', '', '7588:1', ''),
  ('talien_poetry', 'event', 10, 11, 31739, '31739-13.htm', '', '', '', '7588:1'),
  ('virgil', 'event', 11, 12, 31742, '31742-02.htm', '', '', '', ''),
  ('ogmar', 'event', 12, 13, 31744, '31744-02.htm', '', '', '', ''),
  ('rahorakti', 'event', 13, 14, 31336, '31336-02.htm', '', '', '', ''),
  ('crimson_moss', 'kill', 14, 15, '-', '-', '', '21508,21509,21510,21511,21512', '7598:5', ''),
  ('rahorakti_moss', 'event', 15, 16, 31336, '31336-05.htm', '', '', '7599:1', '7598:5'),
  ('kassandra', 'event', 16, 17, 31743, '31743-02.htm', '', '', '', '7599:1'),
  ('virgil2', 'event', 17, 18, 31742, '31742-05.htm', '', '', '', ''),
  ('caradine', 'event', 18, 19, 31740, '31740-02.htm', '', '', '', ''),
  ('noel', 'event', 19, 20, 31272, '31272-02.htm', '', '', '', ''),
  ('noel_oil', 'event', 20, 21, 31272, '31272-05.htm', '', '', '', '6029:5', '-', '6033:1,6029:5'),
  ('caradine_finish', 'deliver', 21, 'completed', 31740, '31740-05.htm', '', '', '7677:1', '')]),
 242: ("Possessor of a Precious Soul - 2", -1, 76, [
  ('accept', 'talk', 'created', 1, 31742, '-', '', '', '', '7677:1', '-', '7677:1f'),
  ('kassandra', 'event', 1, 2, 31743, '31743-05.htm', '', '', '', ''),
  ('ogmar', 'event', 2, 3, 31744, '31744-02.htm', '', '', '', ''),
  ('knight', 'event', 3, 4, 31751, '31751-02.htm', '', '', '', ''),
  ('corpse1', 'talk', 4, 4, 31752, '-', '', '', '', ''),
  ('corpse2', 'talk', 4, 4, 31752, '-', '', '', '', ''),
  ('corpse3', 'talk', 4, 4, 31752, '-', '', '', '', ''),
  ('corpse4', 'talk', 4, 5, 31752, '-', '', '', '7590:1', ''),
  ('knight_hair', 'talk', 5, 6, 31751, '-', '', '', '', ''),
  ('kalis', 'event', 6, 7, 30759, '30759-02.htm', '', '', '', ''),
  ('matild', 'event', 7, 8, 30738, '30738-02.htm', '', '', '7596:1', ''),
  ('kalis2', 'event', 8, 9, 30759, '30759-05.htm', '', '', '', '7596:1'),
  ('restrainers', 'kill', 9, 9, '-', '-', '', '27317', '7595:4', ''),
  ('stone1', 'event', 9, 9, 31748, '31748-03.htm', '', '', '', '7595:1'),
  ('stone2', 'event', 9, 9, 31748, '31748-03.htm', '', '', '', '7595:1'),
  ('stone3', 'event', 9, 9, 31748, '31748-03.htm', '', '', '', '7595:1'),
  ('stone4', 'event', 9, 10, 31748, '31748-03.htm', '', '', '', '7595:1'),
  ('fallen_unicorn', 'talk', 10, 10, 31746, '-', '', '', '', ''),
  ('pure_unicorn', 'talk', 10, 11, 31747, '-', '', '', '', ''),
  ('kassandra_finish', 'deliver', 11, 'completed', 31743, '-', '', '', '7678:1', '')]),
 246: ("Possessor of a Precious Soul - 3", -1, 76, [
  ('accept', 'event', 'created', 1, 31740, '31740-04.htm', '', '', '', '7678:1', '-', '7678:1f'),
  ('ossian', 'event', 1, 2, 31741, '31741-02.htm', '', '', '', ''),
  ('splendor', 'kill', 2, 3, '-', '-', '', '21541,21544', '7591:1,7592:1', ''),
  ('ossian2', 'event', 3, 4, 31741, '31741-05.htm', '', '', '', '7591:1'),
  ('barakiel', 'kill', 4, 5, '-', '-', '', '25325', '7593:1', ''),
  ('ossian3', 'event', 5, 6, 31741, '31741-08.htm', '', '', '7594:1', '7593:1'),
  ('ladd_finish', 'deliver', 6, 'completed', 30721, '30721-02.htm', '', '', '7679:1', '7594:1')]),
 247: ("Possessor of a Precious Soul - 4", -1, 76, [
  ('accept', 'event', 'created', 1, 31740, '31740-03.htm', '', '', '', '7679:1', '-', '7679:1f'),
  ('teleport', 'event', 1, 2, 31740, 'TELEPORT', '', '', '', ''),
  ('lady_finish', 'deliver', 2, 'completed', 31745, '31745-05.htm', '', '', '7694:1', '')]),
}
# raid bosses cannot be GM-spawned twice (RaidBossSpawnManager): go to their DB spawn (raidboss_spawnlist) and kill the real one
RAID = {'25035': '180968:12035:-2720', '25054': '113432:16403:3960', '25126': '116263:15916:6992', '25220': '113551:17083:-2120', '25325': '91008:-85904:-2736'}
for qid, (name, cls, lvl, steps) in Q.items():
    print('\t'.join(map(str, ['Q', qid, name, cls, lvl])))
    for i, s in enumerate(steps):
        s = list(s) + [''] * (12 - len(s)); sid, typ, cf, ct, npc, byp, via, mobs, give, take, equip, req = s
        print('\t'.join(map(str, ['S', qid, i, sid, typ, cf, ct, npc, locs.get(npc, '-') if npc != '-' else '-', byp or '-', via or '-', mobs or '-',
            (give if typ == 'kill' else '') or '-', (give if typ != 'kill' else '') or '-', take or '-', RAID.get(mobs, '-'), equip or '-', '-', '-', 0, req or '-'])))
