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
package org.l2jmobius.gameserver.mechanics.skill;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.config.PlayerConfig;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.holders.creature.EffectList;
import org.l2jmobius.gameserver.mechanics.effects.AbstractEffect;
import org.l2jmobius.gameserver.mechanics.effects.EffectTaskInfo;
import org.l2jmobius.gameserver.mechanics.effects.EffectTickTask;
import org.l2jmobius.gameserver.mechanics.effects.EffectType;
import org.l2jmobius.gameserver.mechanics.skill.enums.SkillFinishType;
import org.l2jmobius.gameserver.mechanics.stats.Formulas;
import org.l2jmobius.gameserver.mechanics.stats.Stat;
import org.l2jmobius.gameserver.mechanics.stats.functions.AbstractFunction;
import org.l2jmobius.gameserver.network.SystemMessageId;
import org.l2jmobius.gameserver.network.serverpackets.SystemMessage;
import org.l2jmobius.gameserver.taskmanagers.GameTimeTaskManager;

/**
 * Buff Info.<br>
 * Complex DTO that holds all the information for a given buff (or debuff or dance/song) set of effects issued by an skill.
 * @author Zoey76, Mobius
 */
public class BuffInfo
{
	// Data
	/** Data. */
	private final Creature _effector;
	private final Creature _effected;
	private final Skill _skill;
	/** The effects. */
	private final List<AbstractEffect> _effects = new ArrayList<>(1);
	
	// Tasks
	/** Effect tasks for ticks. */
	private final Map<AbstractEffect, EffectTaskInfo> _tasks = new ConcurrentHashMap<>();
	
	// Time and ticks
	/** Abnormal time. */
	private int _abnormalTime;
	/** The game ticks at the start of this effect. */
	private final int _periodStartTicks;
	
	// Misc
	/** If {@code true} then this effect has been cancelled. */
	private volatile SkillFinishType _finishType = SkillFinishType.NORMAL;
	/** If {@code true} then this effect is in use (or has been stop because an Herb took place). */
	private volatile boolean _isInUse = true;
	private volatile boolean _finished;
	private boolean _visualsPublished;
	// Only set for a successful, continuous Grow effect on an NPC, under its monitor.
	private boolean _npcGrowth;
	private boolean _npcGrowthBigBody;
	private boolean _npcGrowthActive;
	
	/**
	 * Buff Info constructor.
	 * @param effector
	 * @param effected
	 * @param skill
	 */
	public BuffInfo(Creature effector, Creature effected, Skill skill)
	{
		_effector = effector;
		_effected = effected;
		_skill = skill;
		_abnormalTime = Formulas.calcEffectAbnormalTime(effector, effected, skill);
		_periodStartTicks = GameTimeTaskManager.getInstance().getGameTicks();
	}
	
	/**
	 * Gets the effects on this buff info.
	 * @return the effects
	 */
	public List<AbstractEffect> getEffects()
	{
		return _effects;
	}
	
	/**
	 * Adds an effect to this buff info.
	 * @param effect the effect to add
	 */
	public void addEffect(AbstractEffect effect)
	{
		_effects.add(effect);
	}
	
	/**
	 * Adds an effect task to this buff info.
	 * @param effect the effect that owns the task
	 */
	private void scheduleTick(AbstractEffect effect)
	{
		final long period = effect.getTicks() * PlayerConfig.EFFECT_TICK_RATIO;
		final EffectTickTask effectTask = new EffectTickTask(this, effect);
		_tasks.put(effect, new EffectTaskInfo(effectTask, ThreadPool.scheduleAtFixedRate(effectTask, period, period)));
	}

	private boolean startDuration()
	{
		synchronized (_effected)
		{
			if (_finished)
			{
				return false;
			}

			if (_abnormalTime > 0)
			{
				_effected.addBuffInfoTime(this);
			}
			return true;
		}
	}

	/**
	 * Gets the task for the given effect.
	 * @param effect the effect
	 * @return the task
	 */
	private EffectTaskInfo getEffectTask(AbstractEffect effect)
	{
		return _tasks.get(effect);
	}
	
	/**
	 * Gets the skill that created this buff info.
	 * @return the skill
	 */
	public Skill getSkill()
	{
		return _skill;
	}
	
	/**
	 * Gets the calculated abnormal time.
	 * @return the abnormal time
	 */
	public int getAbnormalTime()
	{
		return _abnormalTime;
	}
	
	/**
	 * Sets the abnormal time.
	 * @param abnormalTime the abnormal time to set
	 */
	public void setAbnormalTime(int abnormalTime)
	{
		_abnormalTime = abnormalTime;
	}
	
	/**
	 * Gets the period start ticks.
	 * @return the period start
	 */
	public int getPeriodStartTicks()
	{
		return _periodStartTicks;
	}
	
	/**
	 * Get the remaining time in seconds for this buff info.
	 * @return the elapsed time
	 */
	public int getTime()
	{
		return _abnormalTime - ((GameTimeTaskManager.getInstance().getGameTicks() - _periodStartTicks) / GameTimeTaskManager.TICKS_PER_SECOND);
	}
	
	/**
	 * Verify if this buff info has been cancelled.
	 * @return {@code true} if this buff info has been cancelled, {@code false} otherwise
	 */
	public boolean isRemoved()
	{
		return _finishType == SkillFinishType.REMOVED;
	}
	
	/**
	 * Set the buff info to removed.
	 * @param type the SkillFinishType to set
	 */
	public void setFinishType(SkillFinishType type)
	{
		_finishType = type;
	}
	
	/**
	 * Verify if this buff info is in use.
	 * @return {@code true} if this buff info is in use, {@code false} otherwise
	 */
	public boolean isInUse()
	{
		return _isInUse;
	}
	
	/**
	 * Set the buff info to in use.
	 * @param value the value to set
	 */
	public void setInUse(boolean value)
	{
		synchronized (_effected)
		{
			_isInUse = value;
			setNpcGrowthActive(value && !_finished);
		}
	}
	
	/**
	 * Gets the character that launched the buff.
	 * @return the effector
	 */
	public Creature getEffector()
	{
		return _effector;
	}
	
	/**
	 * Gets the target of the skill.
	 * @return the effected
	 */
	public Creature getEffected()
	{
		return _effected;
	}
	
	/**
	 * Stops all the effects for this buff info.<br>
	 * Removes effects stats.<br>
	 * <b>It will not remove the buff info from the effect list</b>.<br>
	 * Instead call {@link EffectList#stopSkillEffects(SkillFinishType, Skill)}
	 * @param type determines the system message that will be sent.
	 * @param broadcast if {@code true} broadcast abnormal visual effects
	 */
	public void stopAllEffects(SkillFinishType type, boolean broadcast)
	{
		synchronized (_effected)
		{
			if (_finished)
			{
				return;
			}

			_finished = true;
			setNpcGrowthActive(false);
			setFinishType(type);
			_effected.removeBuffInfoTime(this);
			cancelTicks();
			removeStats();
			if (_visualsPublished)
			{
				removeAbnormalVisualEffects();
				_visualsPublished = false;
			}
		}
		finishEffects(broadcast);
	}
	
	public void initializeEffects()
	{
		if ((_effected == null) || (_skill == null) || !startDuration())
		{
			return;
		}
		
		// When effects are initialized, they have successfully landed.
		if (_effected.isPlayer() && (_effected.asPlayer().hasEnteredWorld() || PlayerConfig.SHOW_EFFECT_MESSAGES_ON_LOGIN) && !_skill.isPassive())
		{
			final SystemMessage sm = new SystemMessage(SystemMessageId.THE_EFFECTS_OF_S1_FLOW_THROUGH_YOU);
			sm.addSkillName(_skill);
			_effected.sendPacket(sm);
		}
		
		boolean update = false;
		boolean npcGrowth = false;
		for (AbstractEffect effect : _effects)
		{
			if (effect.isInstant() || (_effected.isDead() && !_skill.isPassive()))
			{
				continue;
			}
			
			// Call on start.
			effect.onStart(_effector, _effected, _skill);
			if (_finished)
			{
				return;
			}
			
			// Do not add continuous effect if target just died from the initial effect, otherwise they'll be ticked forever.
			if (_effected.isDead() && !_skill.isPassive())
			{
				continue;
			}
			
			// Compute functions outside the creature monitor. Removal and
			// publication of functions/timers share the same critical section.
			final List<AbstractFunction> funcs = effect.getStatFuncs(_effector, _effected, _skill);
			final List<Stat> modifiedStats;
			synchronized (_effected)
			{
				if (_finished)
				{
					return;
				}
				if (effect.getTicks() > 0)
				{
					scheduleTick(effect);
				}
				modifiedStats = _isInUse ? publishStatFuncs(funcs) : List.of();
				npcGrowth |= _effected.isNpc() && effect.usesGrownNpcCollision();
				update = true;
			}
			_effected.broadcastModifiedStats(modifiedStats);
		}
		
		if (update)
		{
			if (_effected.isSummon())
			{
				_effected.asSummon().updateAndBroadcastStatus(1);
			}
			
			// Verify ownership again after the status callback.
			synchronized (_effected)
			{
				if (_finished)
				{
					return;
				}
				if (npcGrowth)
				{
					_npcGrowth = true;
					if (_skill.hasAbnormalVisualEffects())
					{
						for (AbnormalVisualEffect effect : _skill.getAbnormalVisualEffects())
						{
							_npcGrowthBigBody |= effect == AbnormalVisualEffect.BIG_BODY;
						}
					}
					setNpcGrowthActive(_isInUse);
				}
				addAbnormalVisualEffects();
				_visualsPublished = true;
			}
			_effected.updateAbnormalEffect();
		}
	}
	
	/**
	 * Called on each tick.<br>
	 * Verify if the effect should end and the effect task should be cancelled.
	 * @param effect the effect that is ticking
	 */
	public void onTick(AbstractEffect effect)
	{
		if (_finished)
		{
			return;
		}

		// Damage over time on a creature removed from the world (deleteMe stopped its BuffFinishTask) would tick forever.
		if (!_effected.isSpawned() && !_effected.isTeleporting() && isDamageOverTime(effect))
		{
			final EffectTaskInfo task = getEffectTask(effect);
			if ((task != null) && (task.getScheduledFuture() != null))
			{
				task.getScheduledFuture().cancel(false);
			}
			
			_effected.getEffectList().remove(SkillFinishType.REMOVED, this);
			return;
		}
		
		boolean continueForever = false;
		
		// If the effect is in use, allow it to affect the effected.
		if (_isInUse)
		{
			// Callback for on action time event.
			continueForever = effect.onActionTime(_effector, _effected, _skill);
		}
		
		if (!continueForever && _skill.isToggle())
		{
			final EffectTaskInfo task = getEffectTask(effect);
			if (task != null)
			{
				final ScheduledFuture<?> schedule = task.getScheduledFuture();
				if ((schedule != null) && !schedule.isCancelled() && !schedule.isDone())
				{
					schedule.cancel(false);
				}
				
				_effected.getEffectList().remove(SkillFinishType.REMOVED, this); // Remove the buff from the effect list.
			}
		}
	}
	
	private static boolean isDamageOverTime(AbstractEffect effect)
	{
		final EffectType type = effect.getEffectType();
		return (type == EffectType.DMG_OVER_TIME) || (type == EffectType.DMG_OVER_TIME_PERCENT);
	}
	
	private void cancelTicks()
	{
		// Cancels the ticking task.
		for (EffectTaskInfo effectTask : _tasks.values())
		{
			final ScheduledFuture<?> schedule = effectTask.getScheduledFuture();
			if ((schedule != null) && !schedule.isCancelled() && !schedule.isDone())
			{
				schedule.cancel(false);
			}
		}
		
		_tasks.clear();
	}

	private void finishEffects(boolean broadcast)
	{
		// Notify on exit.
		for (AbstractEffect effect : _effects)
		{
			// Instant effects shouldn't call onExit(..).
			if ((effect != null) && !effect.isInstant())
			{
				effect.onExit(_effector, _effected, _skill);
			}
		}
		
		if (broadcast)
		{
			_effected.updateAbnormalEffect();
		}
		
		// Set the proper system message.
		if (!(_effected.isSummon() && !_effected.asSummon().getOwner().hasSummon()))
		{
			SystemMessageId smId = null;
			if (_finishType == SkillFinishType.SILENT)
			{
				// smId is null.
			}
			else if (_skill.isToggle())
			{
				smId = SystemMessageId.S1_HAS_BEEN_ABORTED;
			}
			else if (_finishType == SkillFinishType.REMOVED)
			{
				smId = SystemMessageId.THE_EFFECT_OF_S1_HAS_BEEN_REMOVED;
			}
			else if (!_skill.isPassive())
			{
				smId = SystemMessageId.S1_HAS_WORN_OFF;
			}
			
			if (smId != null)
			{
				final SystemMessage sm = new SystemMessage(smId);
				sm.addSkillName(_skill);
				_effected.sendPacket(sm);
			}
		}
		
		// Remove short buff.
		if (this == _effected.getEffectList().getShortBuff())
		{
			_effected.getEffectList().shortBuffStatusUpdate(null);
		}
	}
	
	public boolean isAbnormalType(AbnormalType type)
	{
		return _skill.getAbnormalType() == type;
	}
	
	/**
	 * Updates the NPC-owned grow contribution once per BuffInfo transition.
	 * All callers hold the affected creature's monitor, including publication and removal.
	 */
	private void setNpcGrowthActive(boolean active)
	{
		if (_npcGrowth && (_npcGrowthActive != active))
		{
			_effected.asNpc().updateGrowCollisionContribution(active, _npcGrowthBigBody);
			_npcGrowthActive = active;
		}
	}
	
	/**
	 * Applies all the abnormal visual effects to the effected.<br>
	 * Prevents multiple updates.
	 */
	private void addAbnormalVisualEffects()
	{
		if (_skill.hasAbnormalVisualEffects())
		{
			if (_npcGrowthBigBody)
			{
				// For Grow on NPCs, BIG_BODY lives with its contributor. A second active Grow
				// or a script's separate mask bit must survive removal of this effect.
				for (AbnormalVisualEffect effect : _skill.getAbnormalVisualEffects())
				{
					if (effect != AbnormalVisualEffect.BIG_BODY)
					{
						_effected.startAbnormalVisualEffect(false, effect);
					}
				}
			}
			else
			{
				_effected.startAbnormalVisualEffect(false, _skill.getAbnormalVisualEffects());
			}
		}
		
		if (_effected.isPlayer() && _skill.hasAbnormalVisualEffectsEvent())
		{
			_effected.startAbnormalVisualEffect(false, _skill.getAbnormalVisualEffectsEvent());
		}
		
		if (_skill.hasAbnormalVisualEffectsSpecial())
		{
			_effected.startAbnormalVisualEffect(false, _skill.getAbnormalVisualEffectsSpecial());
		}

	}
	
	/**
	 * Removes all the abnormal visual effects from the effected.<br>
	 * Prevents multiple updates.
	 */
	private void removeAbnormalVisualEffects()
	{
		if ((_effected == null) || (_skill == null))
		{
			return;
		}
		
		if (_skill.hasAbnormalVisualEffects())
		{
			if (_npcGrowthBigBody)
			{
				// For Grow on NPCs, BIG_BODY lives with its contributor. A second active Grow
				// or a script's separate mask bit must survive removal of this effect.
				for (AbnormalVisualEffect effect : _skill.getAbnormalVisualEffects())
				{
					if (effect != AbnormalVisualEffect.BIG_BODY)
					{
						_effected.stopAbnormalVisualEffect(false, effect);
					}
				}
			}
			else
			{
				_effected.stopAbnormalVisualEffect(false, _skill.getAbnormalVisualEffects());
			}
		}
		
		if (_effected.isPlayer() && _skill.hasAbnormalVisualEffectsEvent())
		{
			_effected.stopAbnormalVisualEffect(false, _skill.getAbnormalVisualEffectsEvent());
		}
		
		if (_skill.hasAbnormalVisualEffectsSpecial())
		{
			_effected.stopAbnormalVisualEffect(false, _skill.getAbnormalVisualEffectsSpecial());
		}

	}
	
	/**
	 * Adds the buff stats.
	 */
	public void addStats()
	{
		for (AbstractEffect effect : _effects)
		{
			final List<AbstractFunction> funcs = effect.getStatFuncs(_effector, _effected, _skill);
			final List<Stat> modifiedStats;
			synchronized (_effected)
			{
				if (_finished || !_isInUse)
				{
					return;
				}
				modifiedStats = publishStatFuncs(funcs);
			}
			_effected.broadcastModifiedStats(modifiedStats);
		}
	}
	
	// Uses the same creature monitor as Calculator updates; packet/status
	// notifications happen after publication, not under that monitor.
	private List<Stat> publishStatFuncs(List<AbstractFunction> functions)
	{
		if (functions.isEmpty())
		{
			return List.of();
		}
		final List<Stat> modified = new ArrayList<>(functions.size());
		for (AbstractFunction function : functions)
		{
			_effected.addStatFunc(function);
			modified.add(function.getStat());
		}
		return modified;
	}

	/**
	 * Removes the buff stats.
	 */
	public void removeStats()
	{
		_effects.forEach(_effected::removeStatsOwner);
		_effected.removeStatsOwner(_skill);
	}
	
	@Override
	public String toString()
	{
		return "BuffInfo [effector=" + _effector + ", effected=" + _effected + ", skill=" + _skill + ", effects=" + _effects + ", tasks=" + _tasks + ", abnormalTime=" + _abnormalTime + ", periodStartTicks=" + _periodStartTicks + ", isRemoved=" + isRemoved() + ", isInUse=" + _isInUse + "]";
	}
}
