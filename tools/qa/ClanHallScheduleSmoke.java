package org.l2jmobius.gameserver.mechanics.siege.clanhalls;

/** Verifies the production delay calculation, not siege combat or assignment. */
public final class ClanHallScheduleSmoke
{
 public static void main(String[] args)
 {
  final long now = 1797448000000L;
  check(now + 3_720_000L, now, 120_000L);
  check(now + 3_600_000L, now, 1L);
  check(now + 1_000L, now, 1L);
  System.out.println("Clan hall preparation delay: 3/3 PASS");
 }

 private static void check(long nextSiege, long now, long expected)
 {
  final long actual = ClanHallSiegeEngine.preparationDelay(nextSiege, now);
  if (actual != expected)
  {
   throw new AssertionError("Expected " + expected + ", got " + actual);
  }
 }
}
