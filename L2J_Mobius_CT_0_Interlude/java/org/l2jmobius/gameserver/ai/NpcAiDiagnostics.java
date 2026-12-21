/*
 * Copyright (c) 2013 L2jMobius
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be
 * included in all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY,
 * WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR
 * IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
 */
package org.l2jmobius.gameserver.ai;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;

import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Npc;

/**
 * Optional, production-OFF diagnostic tracer for per-NPC AI/spawn/skill micro-bug localization (Stage 17.1 MT17-009).
 * <p>
 * Disabled by default ({@code _enabled == false}). When disabled, all hook calls short-circuit on a single
 * volatile boolean read with zero allocations and zero behavioral impact on the game world.
 * </p>
 */
public final class NpcAiDiagnostics
{
	public enum Category
	{
		SPAWN_LIFECYCLE,
		AI_TRANSITION,
		SKILL_REFUSAL,
		SKILL_OUTCOME,
		EFFECT_RESULT,
		GROUP_FORMATION
	}
	
	public enum Layer
	{
		XML,
		AI,
		EFFECT,
		SCHEDULER,
		SPAWN,
		VISUAL_HEADLESS
	}
	
	public static final class TraceEntry
	{
		private final long _monotonicNs;
		private final int _npcId;
		private final int _objectId;
		private final Category _category;
		private final Layer _layer;
		private final String _event;
		private final String _detail;
		private final int _x;
		private final int _y;
		private final int _z;
		private final Intention _intention;
		
		TraceEntry(long monotonicNs, int npcId, int objectId, Category category, Layer layer, String event, String detail, int x, int y, int z, Intention intention)
		{
			_monotonicNs = monotonicNs;
			_npcId = npcId;
			_objectId = objectId;
			_category = category;
			_layer = layer;
			_event = event;
			_detail = detail;
			_x = x;
			_y = y;
			_z = z;
			_intention = intention;
		}
		
		public long getMonotonicNs()
		{
			return _monotonicNs;
		}
		
		public int getNpcId()
		{
			return _npcId;
		}
		
		public int getObjectId()
		{
			return _objectId;
		}
		
		public Category getCategory()
		{
			return _category;
		}
		
		public Layer getLayer()
		{
			return _layer;
		}
		
		public String getEvent()
		{
			return _event;
		}
		
		public String getDetail()
		{
			return _detail;
		}
		
		public int getX()
		{
			return _x;
		}
		
		public int getY()
		{
			return _y;
		}
		
		public int getZ()
		{
			return _z;
		}
		
		public Intention getIntention()
		{
			return _intention;
		}
		
		@Override
		public String toString()
		{
			return String.format("[%s/%s] npc=%d obj=%d pos=(%d,%d,%d) intent=%s event=%s :: %s",
				_category, _layer, _npcId, _objectId, _x, _y, _z, _intention, _event, _detail);
		}
	}
	
	private static final int MAX_ENTRIES = 4096;
	private static volatile boolean _enabled = false;
	private static final Set<Integer> _watchedNpcIds = ConcurrentHashMap.newKeySet();
	private static final ConcurrentLinkedDeque<TraceEntry> _entries = new ConcurrentLinkedDeque<>();
	
	private NpcAiDiagnostics()
	{
	}
	
	public static boolean isEnabled()
	{
		return _enabled;
	}
	
	public static void enableForNpcIds(int... npcIds)
	{
		_watchedNpcIds.clear();
		if (npcIds != null)
		{
			for (int id : npcIds)
			{
				_watchedNpcIds.add(id);
			}
		}
		_enabled = true;
	}
	
	public static void disableAndClear()
	{
		_enabled = false;
		_watchedNpcIds.clear();
		_entries.clear();
	}
	
	public static void clear()
	{
		_entries.clear();
	}
	
	public static boolean isWatching(Creature actor)
	{
		if (!_enabled || (actor == null) || !actor.isNpc())
		{
			return false;
		}
		return _watchedNpcIds.isEmpty() || _watchedNpcIds.contains(actor.getId());
	}
	
	public static void record(Creature actor, Category category, Layer layer, String event, String detail)
	{
		if (!isWatching(actor))
		{
			return;
		}
		final Npc npc = actor.asNpc();
		final Intention intent = (npc.hasAI() && (npc.getAI() != null)) ? npc.getAI().getIntention() : Intention.IDLE;
		_entries.addLast(new TraceEntry(System.nanoTime(), npc.getId(), npc.getObjectId(), category, layer, event, detail, npc.getX(), npc.getY(), npc.getZ(), intent));
		while (_entries.size() > MAX_ENTRIES)
		{
			_entries.pollFirst();
		}
	}
	
	public static List<TraceEntry> getEntriesForNpc(int npcId)
	{
		if (_entries.isEmpty())
		{
			return Collections.emptyList();
		}
		final List<TraceEntry> out = new ArrayList<>();
		for (TraceEntry e : _entries)
		{
			if (e.getNpcId() == npcId)
			{
				out.add(e);
			}
		}
		return out;
	}
	
	public static List<TraceEntry> getAllEntries()
	{
		return new ArrayList<>(_entries);
	}
	
	public static void recordGroupMove(Npc minion, Creature leader, NpcGroupFormation.FormationSlot slot, double distToLeader)
	{
		if (!isWatching(minion) || (leader == null) || (slot == null))
		{
			return;
		}
		final String detail = String.format("leader=%d/%d slot=%d ring=%d sector=%d target=(%d,%d,%d) dist=%.1f fallback=%s pathable=%s",
			leader.getId(), leader.getObjectId(), slot.getSlotIndex(), slot.getRing(), slot.getSector(),
			slot.getX(), slot.getY(), slot.getZ(), distToLeader, slot.isFallbackUsed(), slot.isPathable());
		record(minion, Category.GROUP_FORMATION, Layer.AI, "GROUP_FOLLOW_SLOT", detail);
	}
	
	public static String formatReport(int npcId)
	{
		final StringBuilder sb = new StringBuilder();
		for (TraceEntry e : getEntriesForNpc(npcId))
		{
			sb.append(e).append('\n');
		}
		return sb.toString();
	}
}
