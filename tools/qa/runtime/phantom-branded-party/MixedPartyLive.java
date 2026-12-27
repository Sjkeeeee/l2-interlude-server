import org.l2jmobius.gameserver.custom.phantom.PhantomBrain;
import org.l2jmobius.gameserver.custom.phantom.PhantomCatacombTask;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomManager;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomPartyRecruiter;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomPartyRecruiter.PartyRole;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomSocialMemory;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomRaidBossCoordinator;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.data.xml.PlayerTemplateData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.appearance.PlayerAppearance;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.network.clientpackets.RequestAnswerJoinParty;
import org.l2jmobius.gameserver.network.enums.ChatType;

/** Ordinary server-side player and the native party-answer handler in a disposable world. */
final class MixedPartyLive
{
	private static final Location GROUND = new Location(70400, 100300, -3514);

	private static Player enter(Player player, int offset)
	{
		BrandedPartyLive.chk(player != null && !player.isGM(), "ordinary actor");
		player.setEnteredWorld();
		player.setOnlineStatus(true, false);
		player.spawnMe(GROUND.getX() + offset, GROUND.getY(), GROUND.getZ());
		return player;
	}

	private static Player actor(String name, int classId, int offset)
	{
		final Player player = Player.create(PlayerTemplateData.getInstance().getTemplate(classId), "mixedfixture", name,
			new PlayerAppearance((byte) 0, (byte) 0, (byte) 0, false));
		BrandedPartyLive.chk(player != null, "prepare ordinary fixture actor");
		player.getStat().setLevel((byte) 44);
		return enter(player, offset);
	}

	private static final class PartyAnswer extends RequestAnswerJoinParty
	{
		private final Player _applicant;

		PartyAnswer(Player applicant)
		{
			_applicant = applicant;
		}

		@Override
		protected Player getPlayer()
		{
			return _applicant;
		}

		void answer(boolean accept) throws ReflectiveOperationException
		{
			final var response = RequestAnswerJoinParty.class.getDeclaredField("_response");
			response.setAccessible(true);
			response.setInt(this, accept ? 1 : 0);
			runImpl();
		}
	}

	static void run() throws Exception
	{
		BrandedPartyLive.chk(World.getPlayers().isEmpty(), "empty mixed-party test world");
		ServerStage.set(1, false);
		PhantomConfig.DYNAMIC_LFP_ENABLED = true;
		PhantomConfig.DYNAMIC_LFP_MAX_OPEN = 2;
		PhantomConfig.RELATIONSHIP_ENABLED = true;
		PhantomConfig.CP_ENABLED = false;
		final Player first = actor("TestPartyFirst", 3, 0);
		final Player second = actor("TestPartySecond", 3, 24);
		Player applicant = actor("TestPartyCleric", 16, 48);
		final ParallelRecruitment test = new ParallelRecruitment(first, second);
		try
		{
			test.run(applicant);
			final int playerId = applicant.getObjectId();
			applicant.leaveParty();
			applicant.setOnlineStatus(false, false);
			applicant.store(true);
			applicant.deleteMe();
			applicant = enter(Player.load(playerId), 48);
			test.regroup(applicant);
			System.out.println("MIXED_PARTY_PASS ambiguous=refused decline=clean accepted=native leadership=ordinary relog=regrouped");
		}
		finally
		{
			BrandedPartyLive.active.remove(first.getObjectId());
			BrandedPartyLive.active.remove(second.getObjectId());
			first.deleteMe();
			second.deleteMe();
			applicant.deleteMe();
		}
	}

	private static final class ParallelRecruitment
	{
		private final Player _first;
		private final Player _second;
		private final PhantomBrain _firstBrain;
		private final PhantomPartyRecruiter _recruiter = PhantomPartyRecruiter.getInstance();
		private final PhantomSocialMemory _memory = PhantomSocialMemory.getInstance();

		ParallelRecruitment(Player first, Player second)
		{
			_first = first;
			_second = second;
			_firstBrain = new PhantomBrain(first, "dion", false, false);
			BrandedPartyLive.active.put(first.getObjectId(), _firstBrain);
			BrandedPartyLive.active.put(second.getObjectId(), new PhantomBrain(second, "dion", false, false));
		}

		void run(Player applicant) throws Exception
		{
			final long now = System.currentTimeMillis();
			final var one = _recruiter.openHealerSupportSession(_first.getObjectId(), _first.getName(), 44, "First camp", GROUND, now);
			final var two = _recruiter.openHealerSupportSession(_second.getObjectId(), _second.getName(), 44, "Second camp", GROUND, now);
			BrandedPartyLive.chk(one != null && two != null && one != two && one.needsRole(PartyRole.HEALER) && two.needsRole(PartyRole.HEALER), "parallel healer slots");
			final int openingHealerSlots = one.missingCountFor(PartyRole.HEALER);
			BrandedPartyLive.chk(!_recruiter.onLivePlayerChat(applicant, ChatType.SHOUT, "+healer"), "ambiguous public application");
			BrandedPartyLive.chk(_recruiter.onLivePlayerChat(applicant, ChatType.WHISPER, "+healer", _first.getObjectId()), "addressed native invite");
			final var pair = new PhantomSocialMemory.Pair(_first.getObjectId(), applicant.getObjectId());
			final var answer = new PartyAnswer(applicant);
			answer.answer(false);
			BrandedPartyLive.chk(!applicant.isInParty() && !one.hasPendingLiveInvite(applicant.getObjectId()) && !_memory.hasPartyPlan(pair, now), "decline frees the slot without social credit");
			BrandedPartyLive.chk(!_recruiter.onLivePlayerChat(applicant, ChatType.WHISPER, "+healer", _first.getObjectId()), "native invitation retry delay");
			final long retryUntil = System.currentTimeMillis() + 17_000;
			while (!_recruiter.onLivePlayerChat(applicant, ChatType.WHISPER, "+healer", _first.getObjectId()))
			{
				BrandedPartyLive.chk(System.currentTimeMillis() < retryUntil, "new invitation after the normal retry delay");
				Thread.sleep(250);
			}
			answer.answer(true);
			answer.answer(true);
			final Party party = applicant.getParty();
			BrandedPartyLive.chk(party != null && party.isLeader(_first) && party.getMemberCount() == 2, "native answer added a single member");
			BrandedPartyLive.chk(one.hasMember(applicant.getObjectId()) && one.missingCountFor(PartyRole.HEALER) == openingHealerSlots - 1,
				"confirmed membership occupies exactly one healer slot");
			BrandedPartyLive.chk(_memory.hasPartyPlan(pair, System.currentTimeMillis()), "confirmed membership created a party plan");
			final var constructor = PhantomCatacombTask.class.getDeclaredConstructor(Party.class, Player.class, Location.class, long.class);
			constructor.setAccessible(true);
			final PhantomCatacombTask task = constructor.newInstance(party, applicant, GROUND, System.currentTimeMillis());
			final Location before = applicant.getLocation();
			party.setLeader(applicant);
			BrandedPartyLive.chk(party.isLeader(applicant) && !task.think(_firstBrain, System.currentTimeMillis())
				&& !PhantomRaidBossCoordinator.canAiCommandPlayer(PhantomManager.isPhantom(applicant), applicant.isDead())
				&& !PhantomCatacombTask.isDriving(applicant) && before.equals(applicant.getLocation()) && !applicant.isCastingNow(), "old task stops and cannot act for the ordinary leader");
		}

		void regroup(Player applicant) throws Exception
		{
			_recruiter.tick();
			BrandedPartyLive.chk(!applicant.isInParty() && _recruiter.onLivePlayerChat(applicant, ChatType.WHISPER, "+healer", _second.getObjectId()), "second group invites after logout and reentry");
			new PartyAnswer(applicant).answer(true);
			BrandedPartyLive.chk(applicant.getParty() != null && applicant.getParty().isLeader(_second), "second native party after relog");
		}
	}
}
