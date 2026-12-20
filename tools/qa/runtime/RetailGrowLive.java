import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;

import org.l2jmobius.commons.network.buffer.WriteBuffer;
import org.l2jmobius.commons.network.pool.ResourcePool;
import org.l2jmobius.gameserver.GameServer;
import org.l2jmobius.gameserver.LoginServerThread;
import org.l2jmobius.gameserver.config.custom.MultilingualSupportConfig;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.data.xml.NpcData;
import org.l2jmobius.gameserver.data.xml.SkillData;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.actor.templates.NpcTemplate;
import org.l2jmobius.gameserver.mechanics.skill.AbnormalVisualEffect;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.mechanics.skill.enums.SkillFinishType;
import org.l2jmobius.gameserver.network.serverpackets.AbstractNpcInfo;

/** Native loaded-data fixture. Generates outbound packet bytes in-process; does not inject network packets. */
public class RetailGrowLive
{
	private static final int OGRE = 4091;
	private static final int BIG = AbnormalVisualEffect.BIG_BODY.getMask();
	private static final int SHORT_SECONDS = 3;
	private static final ResourcePool POOL = new ResourcePool();

	private record Model(int npc, double normalR, double normalH, double grownR, double grownH) { }
	private record Packet(double radius, double height, double radiusAgain, double heightAgain, int mask, int bytes) { }
	private record Stats(double radius, double height, double run, int maxHp, double hp, double attack, double attackSpeed, double defence, int mask, Packet packet) { }

	private static void check(boolean value, String message)
	{
		if (!value)
		{
			throw new AssertionError(message);
		}
	}

	private static boolean close(double a, double b)
	{
		return Math.abs(a - b) <= 0.0001;
	}

	private static void await(BooleanSupplier done, long ms, String label) throws InterruptedException
	{
		final long end = System.nanoTime() + ms * 1_000_000L;
		while (!done.getAsBoolean())
		{
			check(System.nanoTime() < end, label);
			Thread.sleep(20);
		}
	}

	private static void skipUtf16(ByteBuffer b)
	{
		while (b.getChar() != 0)
		{
			// NUL-terminated fields in server serialization.
		}
	}

	private static Packet decodeNpcInfo(Monster npc)
	{
		// With the released multilingual default disabled, serialization needs no recipient.
		// A real NpcInfo object writes a native body. No header, client handshake, network send
		// or game-client rendering is claimed by this in-process comparison.
		return decodeNpcInfo(npc, new AbstractNpcInfo.NpcInfo(npc, npc));
	}

	private static Packet decodeNpcInfo(Monster npc, AbstractNpcInfo.NpcInfo wire)
	{
		final var buffer = new WriteBuffer(POOL, wire.getClass());
		byte[] raw;
		try
		{
			wire.writeImpl(null, buffer);
			buffer.mark();
			raw = buffer.toByteArray();
		}
		finally
		{
			buffer.releaseResources();
		}
		final ByteBuffer b = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
		check(Byte.toUnsignedInt(b.get()) == 0x16, "NpcInfo opcode");
		check(b.getInt() == npc.getObjectId(), "NpcInfo object ID");
		check(b.getInt() == 1_000_000 + npc.getTemplate().getDisplayId(), "NpcInfo template display ID");
		final int attackable = b.getInt();
		check(attackable == 0 || attackable == 1, "NpcInfo attackable");
		b.position(b.position() + 15 * Integer.BYTES); // location, heading, unknown, speeds
		final double movement = b.getDouble();
		final double attack = b.getDouble();
		check(Double.isFinite(movement) && Double.isFinite(attack), "NpcInfo speed multipliers");
		final double radius = b.getDouble();
		final double height = b.getDouble();
		b.position(b.position() + 3 * Integer.BYTES + 5); // equipment and byte flags
		skipUtf16(b); // name
		skipUtf16(b); // title
		b.position(b.position() + 3 * Integer.BYTES); // title color, PvP flag, karma
		final int mask = b.getInt();
		b.position(b.position() + 4 * Integer.BYTES + 2); // clan/ally and terrain/team
		final double radiusAgain = b.getDouble();
		final double heightAgain = b.getDouble();
		check(b.remaining() == 2 * Integer.BYTES, "NpcInfo enchant/flying trailer");
		return new Packet(radius, height, radiusAgain, heightAgain, mask, raw.length);
	}

	private static Stats capture(Monster npc)
	{
		final Stats value = new Stats(npc.getCollisionRadius(), npc.getCollisionHeight(), npc.getRunSpeed(), npc.getMaxHp(),
			npc.getCurrentHp(), npc.getPAtk(npc), npc.getPAtkSpd(), npc.getPDef(npc), npc.getAbnormalVisualEffects(), decodeNpcInfo(npc));
		check(value.packet.mask == value.mask, "serialized mask disagrees with visible NPC state");
		check(close(value.packet.radius, value.packet.radiusAgain) && close(value.packet.height, value.packet.heightAgain),
			"two serialized collision fields disagree");
		return value;
	}

	private static void line(Model model, int skill, String phase, Stats x)
	{
		System.out.printf(Locale.ROOT, "RETAIL_GROW_OBS npc=%d skill=%d phase=%s normal_r=%.4f normal_h=%.4f grown_r=%.4f grown_h=%.4f server_r=%.4f server_h=%.4f packet_r=%.4f packet_h=%.4f packet_r2=%.4f packet_h2=%.4f run=%.4f max_hp=%d hp=%.4f patk=%.4f patkspd=%.4f pdef=%.4f mask=%08x packet_mask=%08x bytes=%d%n",
			model.npc, skill, phase, model.normalR, model.normalH, model.grownR, model.grownH, x.radius, x.height,
			x.packet.radius, x.packet.height, x.packet.radiusAgain, x.packet.heightAgain, x.run, x.maxHp, x.hp, x.attack,
			x.attackSpeed, x.defence, x.mask, x.packet.mask, x.packet.bytes);
	}

	private static void normalDimensions(Model model, Stats x)
	{
		check(close(x.radius, model.normalR) && close(x.height, model.normalH), "baseline/current dimensions: " + model.npc);
		check(close(x.packet.radius, model.normalR) && close(x.packet.height, model.normalH), "baseline/packet dimensions: " + model.npc);
		check((x.mask & BIG) == 0, "BIG_BODY present outside Grow: " + model.npc);
	}

	private static Monster actor(NpcTemplate tpl)
	{
		// Not spawned or known to players. This isolates the real effect from ambient AI/casts
		// while using actual loaded Monster/stat/effect/packet code from the running game server.
		final Monster npc = new Monster(tpl);
		npc.setCurrentHp(npc.getMaxHp());
		return npc;
	}

	private static Model model(int id, NpcTemplate t)
	{
		return new Model(id, t.getFCollisionRadius(), t.getFCollisionHeight(), t.getCollisionRadiusGrown(), t.getCollisionHeightGrown());
	}

	private static boolean statsChanged(int skill, Stats before, Stats during)
	{
		return switch (skill)
		{
			case 4089 -> during.run < before.run && during.attack > before.attack;
			case 4090 -> during.run > before.run;
			case 4091 -> during.run < before.run && during.attack > before.attack && during.defence > before.defence &&
				during.maxHp > before.maxHp;
			case 4092 -> during.attackSpeed > before.attackSpeed && during.defence < before.defence;
			default -> throw new IllegalArgumentException("Unplanned skill " + skill);
		};
	}

	private static void attempt(int id, int skillId, boolean expire, List<String> differences) throws InterruptedException
	{
		final NpcTemplate t = NpcData.getInstance().getTemplate(id);
		check(t != null, "NPC template missing " + id);
		final Skill skill = SkillData.getInstance().getSkill(skillId, 1);
		check(skill != null && skill.getAbnormalTime() == 600, "totem 600s abnormal definition missing " + skillId);
		check(t.getSkills().containsKey(skillId), "native skillList missing " + skillId + " on " + id);
		final Model model = model(id, t);
		final Monster npc = actor(t);
		final Stats before = capture(npc);
		line(model, skillId, "before", before);
		normalDimensions(model, before);
		// Keep the checked-in definition unchanged. For timer-path evidence only, shorten
		// this isolated application's abnormal from the native 600s to 3s at runtime.
		if (expire)
		{
			skill.applyEffects(npc, npc, true, SHORT_SECONDS);
		}
		else
		{
			skill.applyEffects(npc, npc);
		}
		await(() -> npc.isAffectedBySkill(skillId), 1000, "effect register: " + id + "/" + skillId);
		final Stats after = capture(npc);
		line(model, skillId, "forced_active", after);
		if (!statsChanged(skillId, before, after))
		{
			differences.add("active_stats:" + id + "/" + skillId);
		}
		if (skillId == OGRE)
		{
			if ((after.mask & BIG) != BIG)
			{
				differences.add("active_big_body_mask:" + id);
			}
			final double expectedRadius = model.grownR > 0 ? model.grownR : model.normalR;
			final double expectedHeight = model.grownH > 0 ? model.grownH : model.normalH;
			if (!close(after.radius, expectedRadius) || !close(after.height, expectedHeight))
			{
				differences.add("server_dimensions:" + id);
			}
			if (!close(after.packet.radius, expectedRadius) || !close(after.packet.height, expectedHeight))
			{
				differences.add("packet_dimensions:" + id);
			}
		}
		else
		{
			normalDimensions(model, after);
		}

		if (!expire)
		{
			npc.stopSkillEffects(SkillFinishType.REMOVED, skillId);
		}
		await(() -> !npc.isAffectedBySkill(skillId) && (npc.getAbnormalVisualEffects() & BIG) == 0 &&
			close(npc.getCollisionRadius(), model.normalR) && close(npc.getCollisionHeight(), model.normalH),
			expire ? 12_000 : 3_000, "effect removal/expiry: " + id + "/" + skillId);
		final Stats end = capture(npc);
		line(model, skillId, expire ? "expired_shortened_timer" : "removed", end);
		normalDimensions(model, end);
		check(close(end.run, before.run) && close(end.attack, before.attack) && close(end.attackSpeed, before.attackSpeed) &&
			close(end.defence, before.defence) && end.maxHp == before.maxHp, "base stats after totem removal " + skillId);
	}

	private static void verifyOverlap(boolean ogreFirstToRemove) throws InterruptedException
	{
		final NpcTemplate t = NpcData.getInstance().getTemplate(20554);
		final Skill ogre = SkillData.getInstance().getSkill(4091, 1);
		final Skill might = SkillData.getInstance().getSkill(4028, 1);
		final List<Packet> refreshes = new ArrayList<>();
		final Monster npc = new Monster(t)
		{
			@Override
			public void updateAbnormalEffect()
			{
				refreshes.add(decodeNpcInfo(this));
				super.updateAbnormalEffect();
			}
		};
		npc.setCurrentHp(npc.getMaxHp());
		npc.setCollisionRadius(19);
		npc.setCollisionHeight(41);
		final AbstractNpcInfo.NpcInfo preconstructed = new AbstractNpcInfo.NpcInfo(npc, npc);
		ogre.applyEffects(npc, npc);
		might.applyEffects(npc, npc);
		await(() -> npc.isAffectedBySkill(4091) && npc.isAffectedBySkill(4028), 1000, "overlapping Grow applied");
		final Packet delayed = decodeNpcInfo(npc, preconstructed);
		check(close(delayed.radius, 20) && close(delayed.height, 48) && (delayed.mask & BIG) != 0,
			"preconstructed NpcInfo encoded the wrong active grow state");
		final int first = ogreFirstToRemove ? 4091 : 4028;
		final int last = ogreFirstToRemove ? 4028 : 4091;
		npc.stopSkillEffects(SkillFinishType.REMOVED, first);
		check(npc.isAffectedBySkill(last) && close(npc.getCollisionRadius(), 20) &&
			close(npc.getCollisionHeight(), 48) && (capture(npc).mask & BIG) != 0,
			"first removal discarded the other Grow effect");
		npc.stopSkillEffects(SkillFinishType.REMOVED, last);
		check(close(npc.getCollisionRadius(), 19) && close(npc.getCollisionHeight(), 41), "scripted base dimensions lost");
		final Packet ended = decodeNpcInfo(npc);
		check(close(ended.radius, 17) && close(ended.height, 39) && (ended.mask & BIG) == 0,
			"outside Grow the protocol must keep its legacy template dimensions");
		check(refreshes.stream().anyMatch(x -> close(x.radius, 20) && close(x.height, 48) && (x.mask & BIG) != 0)
			&& refreshes.stream().anyMatch(x -> close(x.radius, 17) && close(x.height, 39) && (x.mask & BIG) == 0),
			"observer refresh never saw coherent effect start and finish");
		System.out.printf("RETAIL_GROW_OVERLAP removed_first=%d final_actor=19x41 deferred_packet=yes refresh=yes%n", first);
	}

	public static void main(String[] args) throws Exception
	{
		try
		{
			run(args);
		}
		catch (Exception | AssertionError e)
		{
			System.out.println("RETAIL_GROW_FIXTURE_ERROR");
			throw e;
		}
	}

	private static void run(String[] args) throws Exception
	{
		check(args.length == 1 && (args[0].equals("baseline") || args[0].equals("contract")), "Choose baseline or contract");
		new GameServer();
		await(() -> LoginServerThread.getInstance().getServerName() != null, 30_000, "login registration");
		check(ServerStage.current() == 0, "Starting stage must be D");
		check(!MultilingualSupportConfig.MULTILANG_ENABLE, "Use release localization default for the headless serializer");
		System.out.printf("RETAIL_GROW_SCOPE mode=%s synthetic_effect=true native_total_seconds=600 test_timer_seconds=%d natural_ai=false real_client=false mask_bit=%08x%n",
			args[0], SHORT_SECONDS, BIG);

		final List<String> differences = new ArrayList<>();
		attempt(20554, OGRE, true, differences);
		attempt(21264, OGRE, false, differences);
		attempt(22009, OGRE, false, differences);
		final List<NpcTemplate> ogreTemplates = NpcData.getInstance().getTemplates(
			tpl -> tpl.getSkills().containsKey(OGRE));
		ogreTemplates.sort(Comparator.comparingInt(NpcTemplate::getId));
		check(!args[0].equals("baseline") || ogreTemplates.size() == 31, "baseline loaded 4091 population drift");
		for (NpcTemplate candidate : ogreTemplates)
		{
			final int id = candidate.getId();
			check("Monster".equals(candidate.getType()), "unplanned non-monster 4091 consumer " + id);
			if (id != 20554 && id != 21264 && id != 22009)
			{
				attempt(id, OGRE, false, differences);
			}
		}
		System.out.printf("RETAIL_GROW_COVERAGE loaded_ogre_templates=%d forced_ogre_templates=%d%n",
			ogreTemplates.size(), ogreTemplates.size());
		for (int control : new int[] {4089, 4090, 4092})
		{
			attempt(20554, control, false, differences);
		}
		final int windsus = 20553;
		final NpcTemplate t = NpcData.getInstance().getTemplate(windsus);
		check(t != null && !t.getSkills().containsKey(OGRE), "Windsus control unexpectedly has native Ogre");
		final Model m = model(windsus, t);
		final Stats untouched = capture(actor(t));
		normalDimensions(m, untouched);
		line(m, 0, "untouched_control", untouched);

		System.out.printf("RETAIL_GROW_DIFFERENCES count=%d items=%s%n", differences.size(), String.join(",", differences));
		// Baseline captures observed behavior instead of requiring a particular bug to be present.
		// Contract mode is an opt-in post-fix regression gate.
		check(args[0].equals("baseline") || differences.isEmpty(), "Growth contract differences: " + differences);
		if (args[0].equals("contract"))
		{
			verifyOverlap(true);
			verifyOverlap(false);
		}
		System.out.println("RETAIL_GROW_FIXTURE_COMPLETE");
	}
}
