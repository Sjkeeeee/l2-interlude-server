#!/usr/bin/env python3
"""Parses class skill trees and enchant trees of aCis 409 and Mobius CT_0_Interlude.

Usage: trees.py <acis xml dir> <mobius data dir> <out.json>
"""
import glob, json, os, re, sys
import xml.etree.ElementTree as ET


def acis_trees(xmldir):
    trees, names, parents = {}, {}, {}
    for fn in glob.glob(os.path.join(xmldir, 'classes', '*.xml')):
        txt = open(fn, encoding='utf-8').read()
        root = ET.fromstring(txt.encode('utf-8'))
        # class names are in comments: <class><!-- Name -->
        cnames = re.findall(r'<class>\s*<!--\s*(.*?)\s*-->', txt)
        for i, cl in enumerate(root.findall('class')):
            cid = None
            for s in cl.findall('set'):
                if s.get('id') is not None:
                    cid = int(s.get('id'))
            if cid is None:
                continue
            names[cid] = cnames[i] if i < len(cnames) else str(cid)
            t = {}
            sk = cl.find('skills')
            if sk is not None:
                for e in sk.findall('skill'):
                    t['%s-%s' % (e.get('id'), e.get('lvl'))] = {'minLvl': int(e.get('minLvl')), 'sp': int(e.get('cost')), 'auto': int(e.get('cost')) == 0}
            trees[cid] = t
    return trees, names


def mobius_trees(datadir):
    trees, names, parents = {}, {}, {}
    for fn in glob.glob(os.path.join(datadir, 'stats', 'players', 'skillTrees', '*', '*.xml')):
        txt = open(fn, encoding='utf-8').read()
        root = ET.fromstring(txt.encode('utf-8'))
        for st in root.findall('skillTree'):
            if st.get('type') != 'classSkillTree':
                continue
            cid = int(st.get('classId'))
            names[cid] = os.path.basename(fn)[:-4]
            if st.get('parentClassId'):
                parents[cid] = int(st.get('parentClassId'))
            t = {}
            for e in st.findall('skill'):
                auto = (e.get('autoGet') == 'true')
                t['%s-%s' % (e.get('skillId'), e.get('skillLevel'))] = {'minLvl': int(e.get('getLevel')), 'sp': int(e.get('levelUpSp') or 0), 'auto': auto,
                                                                       'items': [(i.get('id'), i.get('count')) for i in e.findall('item')]}
            trees[cid] = t
    return trees, names, parents


def acis_enchant(xmldir):
    out = {}
    for e in ET.parse(os.path.join(xmldir, 'skillstrees', 'enchantSkills.xml')).getroot().findall('enchantSkill'):
        out['%s-%s' % (e.get('id'), e.get('lvl'))] = {'sp': int(e.get('sp')), 'exp': int(e.get('exp')), 'rates': [int(e.get('rate%d' % r)) for r in range(76, 81)], 'item': e.get('itemNeeded')}
    return out


def mobius_enchant(datadir):
    out = {}
    for e in ET.parse(os.path.join(datadir, 'EnchantSkillTreeData.xml')).getroot().findall('skill'):
        out['%s-%s' % (e.get('id'), e.get('level'))] = {'sp': int(e.get('sp')), 'exp': int(e.get('exp')), 'rates': [int(e.get('rate%d' % r)) for r in range(76, 81)], 'baseLevel': e.get('baseLevel')}
    return out


if __name__ == '__main__':
    at, an = acis_trees(sys.argv[1])
    mt, mn, mp = mobius_trees(sys.argv[2])
    json.dump({'acis': at, 'acisNames': an, 'mobius': mt, 'mobiusNames': mn, 'mobiusParents': mp,
               'acisEnchant': acis_enchant(sys.argv[1]), 'mobiusEnchant': mobius_enchant(sys.argv[2])}, open(sys.argv[3], 'w'))
    print('classes aCis', len(at), 'Mobius', len(mt))
