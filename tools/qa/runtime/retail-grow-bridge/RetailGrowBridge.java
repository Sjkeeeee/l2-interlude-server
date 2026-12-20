package org.l2jmobius.gameserver.ai;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import org.l2jmobius.commons.network.buffer.WriteBuffer;
import org.l2jmobius.commons.network.pool.ResourcePool;
import org.l2jmobius.gameserver.entity.actor.Attackable;
import org.l2jmobius.gameserver.entity.actor.enums.npc.AISkillScope;
import org.l2jmobius.gameserver.mechanics.skill.AbnormalVisualEffect;
import org.l2jmobius.gameserver.network.serverpackets.AbstractNpcInfo;

public final class RetailGrowBridge {
    public static final boolean ENABLED = Boolean.getBoolean("retail.grow.bridge");
    private static final ResourcePool POOL = new ResourcePool();
    private static final int BIG = AbnormalVisualEffect.BIG_BODY.getMask();
    private static final int OGRE = 4091, HASTE = 4074, SUBJECT = 21009, CONTROL = 20552;
    private static final ConcurrentHashMap<Integer, State> SUBJECTS = new ConcurrentHashMap<>();

    private record Packet(double radius, double height, double radiusAgain, double heightAgain, int mask, int bytes) {}
    private record Snapshot(double radius, double height, int mask, Packet wire) {}
    private static final class State {
        final Attackable actor;
        final String window;
        final int skill;
        Snapshot before;
        Snapshot active;
        Object pending;
        volatile Object attached;
        boolean activePass;
        int appliedSeconds;
        long attachedNs;
        long castNs;
        volatile long timerNs;
        int casts;
        boolean closed;
        State(Attackable actor, String window, int skill) {
            this.actor = actor; this.window = window; this.skill = skill;
        }
    }

    private RetailGrowBridge() {}
    private static void check(boolean yes, String message) { if (!yes) throw new IllegalStateException(message); }
	private static void skipUtf16(ByteBuffer b)
	{
		while (b.getChar() != 0)
		{
			// NUL-terminated fields in server serialization.
		}
	}

	private static Packet decodeNpcInfo(Attackable npc)
	{
		// With the released multilingual default disabled, serialization needs no recipient.
		// A real NpcInfo object writes a native body. No header, client handshake, network send
		// or game-client rendering is claimed by this in-process comparison.
		return decodeNpcInfo(npc, new AbstractNpcInfo.NpcInfo(npc, npc));
	}

	private static Packet decodeNpcInfo(Attackable npc, AbstractNpcInfo.NpcInfo wire)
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


    private static Snapshot capture(Attackable a) {
        return new Snapshot(a.getCollisionRadius(), a.getCollisionHeight(), a.getAbnormalVisualEffects(), decodeNpcInfo(a));
    }

    private static boolean eq(double a, double b) { return Math.abs(a-b) <= 0.0001; }
    private static boolean wireMatches(Snapshot s) {
        return eq(s.radius(),s.wire().radius()) && eq(s.height(),s.wire().height()) &&
               eq(s.radius(),s.wire().radiusAgain()) && eq(s.height(),s.wire().heightAgain()) &&
               s.mask() == s.wire().mask();
    }
    private static boolean sameGeometry(Snapshot a, Snapshot b) {
        return eq(a.radius(),b.radius()) && eq(a.height(),b.height()) &&
               (a.mask() & BIG) == (b.mask() & BIG);
    }
    private static void line(State t, String event, Snapshot s) {
        var a=t.actor;
        if (s == null) {
            System.out.printf("NAT_BRIDGE event=%s window=%s npc=%d obj=%d skill=%d casts=%d%n",
                event,t.window,a.getId(),a.getObjectId(),t.skill,t.casts);
            return;
        }
        var p=s.wire();
        System.out.printf(Locale.ROOT,
            "NAT_BRIDGE event=%s window=%s npc=%d obj=%d skill=%d casts=%d server_r=%.4f server_h=%.4f r1=%.4f h1=%.4f r2=%.4f h2=%.4f mask=%08x wire_mask=%08x big=%b wire_big=%b bytes=%d duration_s=%d effect_age_ms=%d wire_same=%b%n",
            event,t.window,a.getId(),a.getObjectId(),t.skill,t.casts,s.radius(),s.height(),p.radius(),p.height(),
            p.radiusAgain(),p.heightAgain(),s.mask(),p.mask(),(s.mask() & BIG)!=0,(p.mask() & BIG)!=0,p.bytes(),
            t.appliedSeconds,t.attachedNs==0 ? 0 : (System.nanoTime()-t.attachedNs)/1_000_000,wireMatches(s));
    }

    public static boolean checkPool(Attackable a, String window) {
        if (!ENABLED) return true;
        var ids = a.getTemplate().getAISkills(AISkillScope.BUFF).stream().map(s -> s.getId()).toList();
        boolean ok = a.getId()==SUBJECT ? !a.isAggressive() && ids.equals(java.util.List.of(OGRE)) :
            a.getId()==CONTROL && !a.isAggressive() && ids.equals(java.util.List.of(HASTE));
        System.out.printf("NAT_BRIDGE event=%s window=%s npc=%d obj=%d aggressive=%b pool=%s%n",
            ok?"pool_ok":"pool_mismatch",window,a.getId(),a.getObjectId(),a.isAggressive(),
            ids.stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(",")));
        return ok;
    }

    public static void onTrace(String event, Attackable a, String window, int skill, int target) {
        if (!ENABLED || a.getId() != SUBJECT && a.getId() != CONTROL) return;
        int watched = a.getId() == CONTROL ? HASTE : OGRE;
        if (!event.equals("SAMPLE") && !(event.equals("CAST_BROADCAST") && skill == watched &&
                target == a.getObjectId())) return;
        State t=SUBJECTS.computeIfAbsent(a.getObjectId(), id -> new State(a,window,watched));
        if (t.actor!=a || !t.window.equals(window)) return;
        // SAMPLING reads published state only. The timer never takes this lock.
        synchronized(t) {
            if (t.closed) return;
            if (event.equals("CAST_BROADCAST")) {
                t.casts++;
                if (t.casts==1) t.castNs=System.nanoTime();
                line(t,"native_cast",null);
                return;
            }
            var bound=a.getEffectList().getBuffInfoBySkillId(watched);
            if (t.before==null && t.casts==0 && bound==null && (a.getAbnormalVisualEffects() & BIG)==0) {
                t.before=capture(a);
                line(t,"before",t.before);
            }
            if (t.before==null || t.casts==0) return;
            if (t.active==null && bound!=null && t.pending!=bound) {t.pending=bound; return;}
            if (t.active==null && bound!=null) {
                var s=capture(a);
                if (a.getEffectList().getBuffInfoBySkillId(watched)!=bound) return;
                t.attached=bound;
                t.attachedNs=System.nanoTime();
                t.appliedSeconds=bound.getAbnormalTime();
                t.active=s;
                line(t,"attached",s);
                var template=a.getTemplate();
                double r=template.getCollisionRadiusGrown()>0 ? template.getCollisionRadiusGrown() : t.before.radius();
                double h=template.getCollisionHeightGrown()>0 ? template.getCollisionHeightGrown() : t.before.height();
                boolean okay=wireMatches(t.before) && wireMatches(s) &&
                    (watched==HASTE ? sameGeometry(t.before,s) && !a.isAffectedBySkill(OGRE) :
                        (s.mask() & BIG)!=0 && eq(s.radius(),r) && eq(s.height(),h) && t.appliedSeconds==600);
                t.activePass=okay;
                line(t,okay ? (watched==HASTE ? "haste_non_grow_pass" : "grow_attach_pass") : "attach_mismatch",null);
                if (watched==HASTE) t.closed=true;
            }
            if (t.active!=null && watched==OGRE && bound==null && t.timerNs!=0) {
                Snapshot s=capture(a);
                if (a.getEffectList().getBuffInfoBySkillId(watched)!=null) return;
                long castAge=(t.timerNs - t.castNs)/1_000_000;
                boolean nativeExpiry=t.activePass && t.casts==1 && t.appliedSeconds==600 && castAge>=600_000 &&
                    sameGeometry(t.before,s) && wireMatches(s) && (s.mask() & BIG)==0;
                line(t,nativeExpiry ? "native_expired_restored" : "expiry_unproven",s);
                t.closed=true;
            }
        }
    }

    // Scheduler-only diagnostic. Passing the actual BuffInfo reference ties the end to the attachment.
    public static void timer(Object attachment, int obj, int skill) {
        if (!ENABLED || skill!=OGRE) return;
        State t=SUBJECTS.get(obj);
        if (t!=null && t.attached==attachment) t.timerNs=System.nanoTime();
    }

    public static boolean done(Attackable a) {
        if (!ENABLED) return false;
        State t=SUBJECTS.get(a.getObjectId());
        return t!=null && t.closed;
    }

    public static long extend(Attackable a, long basicDeadline) {
        if (!ENABLED) return basicDeadline;
        State t=SUBJECTS.get(a.getObjectId());
        return t!=null && t.attachedNs!=0 && !t.closed && t.skill==OGRE
             ? Math.max(basicDeadline,t.attachedNs+615_000_000_000L) : basicDeadline;
    }

    public static void finish(Attackable a) {
        if (!ENABLED) return;
        State t=SUBJECTS.remove(a.getObjectId());
        if (t==null) {
           System.out.printf("NAT_BRIDGE event=not_observed npc=%d obj=%d%n",a.getId(),a.getObjectId());
           return;
        }
        synchronized(t) {
            if (!t.closed) line(t,t.casts==0 ? "not_observed" :
                t.active==null ? "cast_without_observed_attach" : t.casts!=1 ? "recast_expiry_unproven" : "expiry_not_observed",null);
        }
    }
}
