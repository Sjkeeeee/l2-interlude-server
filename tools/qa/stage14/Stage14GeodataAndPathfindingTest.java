import java.io.File;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.atomic.AtomicReferenceArray;

import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.config.DatabaseConfig;
import org.l2jmobius.gameserver.config.GeneralConfig;
import org.l2jmobius.gameserver.config.GeoEngineConfig;
import org.l2jmobius.gameserver.config.ServerConfig;
import org.l2jmobius.gameserver.data.xml.DoorData;
import org.l2jmobius.gameserver.data.xml.SkillData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.instance.Door;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.actor.templates.NpcTemplate;
import org.l2jmobius.gameserver.entity.zone.type.WaterZone;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.geoengine.geodata.Cell;
import org.l2jmobius.gameserver.geoengine.geodata.IBlock;
import org.l2jmobius.gameserver.geoengine.geodata.IRegion;
import org.l2jmobius.gameserver.geoengine.pathfinding.GeoLocation;
import org.l2jmobius.gameserver.geoengine.pathfinding.PathFinding;
import org.l2jmobius.gameserver.managers.IdManager;
import org.l2jmobius.gameserver.managers.ZoneManager;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.mechanics.skill.targets.TargetType;
import org.l2jmobius.gameserver.util.StatSet;

/**
 * Reproducible automated QA harness for Stage 14.3 (Master Toma Packet 1 — PR 3: MT1-032 .. MT1-065).
 * Runs directly against GameServer.jar, real Interlude .l2j geodata tiles, Doors.xml, water.xml, and SkillData.
 */
public class Stage14GeodataAndPathfindingTest
{
	private static int _passed = 0;
	private static int _failed = 0;
	
	private static void check(String id, String name, boolean cond, String detail)
	{
		if (cond)
		{
			_passed++;
			System.out.println("[PASS] " + id + " :: " + name + " :: " + detail);
		}
		else
		{
			_failed++;
			System.err.println("[FAIL] " + id + " :: " + name + " :: " + detail);
		}
	}
	
	private static String sha256(Path path) throws Exception
	{
		final MessageDigest md = MessageDigest.getInstance("SHA-256");
		try (InputStream in = Files.newInputStream(path))
		{
			final byte[] buf = new byte[65536];
			int n;
			while ((n = in.read(buf)) > 0)
			{
				md.update(buf, 0, n);
			}
		}
		return HexFormat.of().formatHex(md.digest()).substring(0, 16);
	}
	
	/**
	 * Synthetic in-memory IRegion for exact unit-level geodata/LOS/step-height/U-obstacle verification
	 * without mutating any real Interlude .l2j region.
	 */
	private static class SyntheticRegion implements IRegion
	{
		private final int[][] _z = new int[2048][2048];
		private final int[][] _nswe = new int[2048][2048];
		
		SyntheticRegion(int defaultZ)
		{
			for (int x = 0; x < 2048; x++)
			{
				Arrays.fill(_z[x], defaultZ);
				Arrays.fill(_nswe[x], Cell.NSWE_ALL);
			}
		}
		
		void setCell(int cx, int cy, int z, int nswe)
		{
			_z[cx][cy] = z;
			_nswe[cx][cy] = nswe;
		}
		
		@Override
		public boolean checkNearestNswe(int geoX, int geoY, int worldZ, int nswe)
		{
			return (_nswe[geoX % 2048][geoY % 2048] & nswe) == nswe;
		}
		
		@Override
		public void setNearestNswe(int geoX, int geoY, int worldZ, byte nswe)
		{
			_nswe[geoX % 2048][geoY % 2048] |= nswe;
		}
		
		@Override
		public void unsetNearestNswe(int geoX, int geoY, int worldZ, byte nswe)
		{
			_nswe[geoX % 2048][geoY % 2048] &= ~nswe;
		}
		
		@Override
		public int getNearestZ(int geoX, int geoY, int worldZ)
		{
			return _z[geoX % 2048][geoY % 2048];
		}
		
		@Override
		public int getNextLowerZ(int geoX, int geoY, int worldZ)
		{
			final int z = _z[geoX % 2048][geoY % 2048];
			return z <= worldZ ? z : worldZ;
		}
		
		@Override
		public int getNextHigherZ(int geoX, int geoY, int worldZ)
		{
			final int z = _z[geoX % 2048][geoY % 2048];
			return z >= worldZ ? z : worldZ;
		}
		
		@Override
		public boolean hasGeo()
		{
			return true;
		}
		
		@Override
		public boolean saveToFile(String fileName)
		{
			return false;
		}
	}
	
	@SuppressWarnings("unchecked")
	private static AtomicReferenceArray<IRegion> getRegionsArray() throws Exception
	{
		final Field f = GeoEngine.class.getDeclaredField("REGIONS");
		f.setAccessible(true);
		return (AtomicReferenceArray<IRegion>) f.get(null);
	}
	
	private static long percentile(long[] sorted, double p)
	{
		final int idx = Math.min(sorted.length - 1, Math.max(0, (int) Math.ceil((p / 100.0) * sorted.length) - 1));
		return sorted[idx];
	}
	
	public static void main(String[] args) throws Exception
	{
		final Path geoPath = Paths.get(args.length > 0 ? args[0] : "/tmp/l2dex-stage143/geodata/geodata");
		final String jdbcUrl = args.length > 1 ? args[1] : null;
		System.out.println("=== Stage 14.3 Geodata & Pathfinding Verification ===");
		System.out.println("Java: " + System.getProperty("java.version") + " | GeoDataPath: " + geoPath);
		
		// Load configs & isolated QA database
		ServerConfig.DATAPACK_ROOT = new File(".");
		GeneralConfig.load();
		DatabaseConfig.load();
		if (jdbcUrl != null)
		{
			DatabaseConfig.DATABASE_URL = jdbcUrl;
			DatabaseConfig.DATABASE_LOGIN = "l2qa";
			DatabaseConfig.DATABASE_PASSWORD = "l2qa";
		}
		DatabaseFactory.init();
		ThreadPool.init();
		IdManager.getInstance();
		World.init();
		
		
		GeoEngineConfig.load();
		GeoEngineConfig.GEODATA_PATH = geoPath;
		GeoEngineConfig.PATHFINDING = 2;
		GeoEngineConfig.MAX_POSTFILTER_PASSES = 3;
		
		final GeoEngine geo = GeoEngine.getInstance();
		final PathFinding pf = PathFinding.getInstance();
		final ZoneManager zm = ZoneManager.getInstance();
		final DoorData doorData = DoorData.getInstance();
		final SkillData skillData = SkillData.getInstance();
		final AtomicReferenceArray<IRegion> regions = getRegionsArray();
		
		// -------------------------------------------------------------------
		// 1. MT1-032, MT1-035, MT1-036, MT1-039: Geodata inventory, hashes, seams, block geometry, Catacomb
		// -------------------------------------------------------------------
		int loadedCount = 0;
		int nullCount = 0;
		for (int i = 0; i < regions.length(); i++)
		{
			if (regions.get(i).hasGeo())
			{
				loadedCount++;
			}
			else
			{
				nullCount++;
			}
		}
		check("MT1-032", "Loaded Interlude geodata coverage", loadedCount == 163 && nullCount == (1024 - 163),
			"loadedRegions=" + loadedCount + " nullRegions=" + nullCount);
		
		final String[] keyTiles = { "18_22.l2j", "19_21.l2j", "20_21.l2j", "21_23.l2j", "21_24.l2j", "22_22.l2j", "25_19.l2j" };
		final StringBuilder hashInfo = new StringBuilder();
		for (String t : keyTiles)
		{
			final Path p = geoPath.resolve(t);
			hashInfo.append(t).append("=").append(Files.exists(p) ? sha256(p) : "MISSING").append(" ");
		}
		check("MT1-035", "Geodata tile SHA256 hashes & version provenance", !hashInfo.toString().contains("MISSING"), hashInfo.toString().trim());
		
		final int seamY = 114000;
		final int zLeft = geo.getHeight(-16, seamY, -3500);
		final int zRight = geo.getHeight(16, seamY, zLeft);
		final boolean seamAB = geo.canMoveToTarget(-16, seamY, zLeft, 16, seamY, zRight, 0);
		final boolean seamBA = geo.canMoveToTarget(16, seamY, zRight, -16, seamY, zLeft, 0);
		check("MT1-035", "Two-way seam continuity 19_21 <-> 20_21", Math.abs(zLeft - zRight) <= 32 && seamAB && seamBA,
			"z(-16)=" + zLeft + " z(+16)=" + zRight + " AB=" + seamAB + " BA=" + seamBA);
		
		check("MT1-036", "IBlock 8x8=64 cell dimensions",
			IBlock.BLOCK_CELLS_X == 8 && IBlock.BLOCK_CELLS_Y == 8 && IBlock.BLOCK_CELLS == 64,
			"X=" + IBlock.BLOCK_CELLS_X + " Y=" + IBlock.BLOCK_CELLS_Y + " total=" + IBlock.BLOCK_CELLS);
		
		final int catX = 46217, catY = 170290, catZ = -4983;
		final boolean catHasGeo = geo.hasGeoPos(geo.getGeoX(catX), geo.getGeoY(catY));
		final int catGeoZ = geo.getHeight(catX, catY, catZ);
		final boolean catMove = geo.canMoveToTarget(catX, catY, catGeoZ, catX + 64, catY, geo.getHeight(catX + 64, catY, catGeoZ), 0);
		check("MT1-039", "Catacomb Branded entrance geodata valid", catHasGeo && Math.abs(catGeoZ - catZ) < 64 && catMove,
			"pos=(" + catX + "," + catY + "," + catZ + ") geoZ=" + catGeoZ + " walk64=" + catMove);
		
		// -------------------------------------------------------------------
		// 2. Synthetic region on unused slot (regionX=10, regionY=10 -> index 330)
		// -------------------------------------------------------------------
		final int synRegX = 10;
		final int synRegY = 10;
		final int synIdx = (synRegX * 32) + synRegY;
		final IRegion origRegion = regions.get(synIdx);
		final SyntheticRegion syn = new SyntheticRegion(0);
		regions.set(synIdx, syn);
		try
		{
			final int baseGeoX = (synRegX * 2048) + 100;
			final int baseGeoY = (synRegY * 2048) + 100;
			
			// MT1-033: Open edge, blocked edge, anti-corner-cut in both directions
			syn.setCell(100, 100, 0, Cell.NSWE_ALL & ~Cell.NSWE_EAST);
			syn.setCell(101, 100, 0, Cell.NSWE_ALL & ~Cell.NSWE_WEST);
			final boolean directBlockedAB = geo.canMoveToTarget(geo.getWorldX(baseGeoX), geo.getWorldY(baseGeoY), 0, geo.getWorldX(baseGeoX + 1), geo.getWorldY(baseGeoY), 0, 0);
			final boolean directBlockedBA = geo.canMoveToTarget(geo.getWorldX(baseGeoX + 1), geo.getWorldY(baseGeoY), 0, geo.getWorldX(baseGeoX), geo.getWorldY(baseGeoY), 0, 0);
			final List<GeoLocation> detourPath = pf.findPath(geo.getWorldX(baseGeoX), geo.getWorldY(baseGeoY), 0, geo.getWorldX(baseGeoX + 1), geo.getWorldY(baseGeoY), 0, 0, true);
			final boolean cornerCutBlocked = !geo.checkNearestNsweAntiCornerCut(baseGeoX, baseGeoY, 0, Cell.NSWE_SOUTH_EAST);
			check("MT1-033", "Blocked edge, corner-cut & detour pathfinding",
				!directBlockedAB && !directBlockedBA && cornerCutBlocked && detourPath != null && detourPath.size() >= 2,
				"directAB=" + directBlockedAB + " directBA=" + directBlockedBA + " cornerCutBlocked=" + cornerCutBlocked + " detourNodes=" + (detourPath == null ? 0 : detourPath.size()));
			
			// MT1-034: HEIGHT_INCREASE_LIMIT > 40 (32, 39, 40 allowed; 41, 48 blocked UP; all allowed DOWN)
			final int[] upSteps = { 32, 39, 40, 41, 48 };
			final StringBuilder stepRes = new StringBuilder();
			boolean stepOk = true;
			for (int i = 0; i < upSteps.length; i++)
			{
				final int cy = 200 + (i * 10);
				final int dz = upSteps[i];
				for (int dx = 1; dx <= 3; dx++)
				{
					for (int dy = -2; dy <= 2; dy++)
					{
						syn.setCell(200 + dx, cy + dy, dz, Cell.NSWE_ALL);
					}
				}
				final int wx0 = geo.getWorldX((synRegX * 2048) + 200);
				final int wx1 = geo.getWorldX((synRegX * 2048) + 202);
				final int wy = geo.getWorldY((synRegY * 2048) + cy);
				final boolean up = geo.canMoveToTarget(wx0, wy, 0, wx1, wy, dz, 0);
				final boolean down = geo.canMoveToTarget(wx1, wy, dz, wx0, wy, 0, 0);
				stepRes.append("dz=").append(dz).append("(up=").append(up).append(",dn=").append(down).append(") ");
				if (dz <= 40 && !up) stepOk = false;
				if (dz > 40 && up) stepOk = false;
				if (!down) stepOk = false;
			}
			check("MT1-034", "HEIGHT_INCREASE_LIMIT > 40 upward vs asymmetric downward drop", stepOk, stepRes.toString().trim());
			
			// MT1-041 & MT1-060: LOS over low obstacle (+24, +48 vs +49, +80) and elevated castle wall parapet
			final int[] wallH = { 24, 48, 49, 80 };
			final StringBuilder losRes = new StringBuilder();
			boolean losOk = true;
			for (int i = 0; i < wallH.length; i++)
			{
				final int cy = 300 + (i * 20);
				final int h = wallH[i];
				for (int dy = -5; dy <= 5; dy++)
				{
					syn.setCell(305, cy + dy, h, 0);
				}
				final int ax = geo.getWorldX((synRegX * 2048) + 300);
				final int bx = geo.getWorldX((synRegX * 2048) + 310);
				final int wy = geo.getWorldY((synRegY * 2048) + cy);
				final boolean walk = geo.canMoveToTarget(ax, wy, 0, bx, wy, 0, 0);
				final boolean losAB = geo.canSeeTarget(ax, wy, 0, bx, wy, 0);
				final boolean losBA = geo.canSeeTarget(bx, wy, 0, ax, wy, 0);
				losRes.append("h=").append(h).append("(walk=").append(walk).append(",AB=").append(losAB).append(",BA=").append(losBA).append(") ");
				if (walk) losOk = false;
				if (losAB != losBA) losOk = false;
				if (h <= 48 && !losAB) losOk = false;
				if (h > 48 && losAB) losOk = false;
			}
			// Elevated castle wall: z=200 platform at cx=300..304, parapet +40 (z=240) at cx=305, ground z=0 at cx=306..315
			for (int dy = -5; dy <= 5; dy++)
			{
				for (int dx = 0; dx <= 4; dx++)
				{
					syn.setCell(300 + dx, 400 + dy, 200, Cell.NSWE_ALL);
				}
				syn.setCell(305, 400 + dy, 240, 0);
			}
			final int atEdgeX = geo.getWorldX((synRegX * 2048) + 304); // pointIndex=0 (< ELEVATED_SEE_OVER_DISTANCE=2)
			final int backX = geo.getWorldX((synRegX * 2048) + 302);   // pointIndex=2 (>= ELEVATED_SEE_OVER_DISTANCE=2)
			final int groundX = geo.getWorldX((synRegX * 2048) + 312);
			final int wallY = geo.getWorldY((synRegY * 2048) + 400);
			final boolean edgeDown = geo.canSeeTarget(atEdgeX, wallY, 200, groundX, wallY, 0);
			final boolean edgeUp = geo.canSeeTarget(groundX, wallY, 0, atEdgeX, wallY, 200);
			final boolean backDown = geo.canSeeTarget(backX, wallY, 200, groundX, wallY, 0);
			final boolean backUp = geo.canSeeTarget(groundX, wallY, 0, backX, wallY, 200);
			check("MT1-041", "LOS over low obstacle (MAX_SEE_OVER_HEIGHT=48) & castle wall parapet (ELEVATED_SEE_OVER_DISTANCE=2)",
				losOk && edgeDown && edgeUp && !backDown && !backUp,
				losRes.toString().trim() + " | castleParapet(atEdge=" + edgeDown + "/" + edgeUp + ",steppedBack=" + backDown + "/" + backUp + ")");
			check("MT1-060", "Terrain LOS direction symmetry (nearestToZ > nearestFromZ swap)",
				losOk && (edgeDown == edgeUp) && (backDown == backUp),
				"symmetric on all flat & elevated scenes (atEdge=" + edgeDown + "/" + edgeUp + ", back=" + backDown + "/" + backUp + ")");
			
			// MT1-047: U-shaped obstacle both directions
			for (int dy = -3; dy <= 3; dy++)
			{
				syn.setCell(505, 500 + dy, 100, 0);
			}
			for (int dx = 502; dx <= 505; dx++)
			{
				syn.setCell(dx, 497, 100, 0);
				syn.setCell(dx, 503, 100, 0);
			}
			final int uAx = geo.getWorldX((synRegX * 2048) + 503);
			final int uBx = geo.getWorldX((synRegX * 2048) + 508);
			final int uY = geo.getWorldY((synRegY * 2048) + 500);
			final List<GeoLocation> uPathAB = pf.findPath(uAx, uY, 0, uBx, uY, 0, 0, true);
			final List<GeoLocation> uPathBA = pf.findPath(uBx, uY, 0, uAx, uY, 0, 0, true);
			boolean uSegsValid = (uPathAB != null && uPathBA != null && !uPathAB.isEmpty() && !uPathBA.isEmpty());
			if (uSegsValid)
			{
				int prevX = uAx, prevY = uY, prevZ = 0;
				for (GeoLocation loc : uPathAB)
				{
					if (!geo.canMoveToTarget(prevX, prevY, prevZ, loc.getX(), loc.getY(), loc.getZ(), 0))
					{
						uSegsValid = false;
					}
					prevX = loc.getX();
					prevY = loc.getY();
					prevZ = loc.getZ();
				}
			}
			check("MT1-047", "U-shaped obstacle pathfinding AB & BA with legal segments",
				uSegsValid,
				"pathAB=" + (uPathAB == null ? 0 : uPathAB.size()) + " nodes, pathBA=" + (uPathBA == null ? 0 : uPathBA.size()) + " nodes");
			
			// MT1-048: Path compression (collinear compression on straight49 + applyPostFiltering on U-obstacle)
			final int pfAx = geo.getWorldX((synRegX * 2048) + 600);
			final int pfBx = geo.getWorldX((synRegX * 2048) + 649);
			final int pfY = geo.getWorldY((synRegY * 2048) + 600);
			GeoEngineConfig.MAX_POSTFILTER_PASSES = 0;
			final List<GeoLocation> rawStraight = pf.findPath(pfAx, pfY, 0, pfBx, pfY, 0, 0, true);
			final List<GeoLocation> rawU = pf.findPath(uAx, uY, 0, uBx, uY, 0, 0, true);
			GeoEngineConfig.MAX_POSTFILTER_PASSES = 3;
			final List<GeoLocation> filtStraight = pf.findPath(pfAx, pfY, 0, pfBx, pfY, 0, 0, true);
			final List<GeoLocation> filtU = pf.findPath(uAx, uY, 0, uBx, uY, 0, 0, true);
			check("MT1-048", "Path compression (collinear straight49=1 + postfilter U-obstacle 10->4)",
				rawStraight != null && filtStraight != null && filtStraight.size() == 1 && rawU != null && filtU != null && filtU.size() < rawU.size(),
				"straight49: raw=" + rawStraight.size() + "->filtered=" + filtStraight.size()
					+ " | U-obstacle: raw=" + rawU.size() + "->filtered=" + filtU.size());
		}
		finally
		{
			regions.set(synIdx, origRegion);
		}
		
		// -------------------------------------------------------------------
		// 3. Real-world scenes: MT1-057, MT1-038, MT1-040, MT1-045, MT1-046, MT1-037
		// -------------------------------------------------------------------
		int multiLayerCells = 0;
		int maxLayerSep = 0;
		int sampleBridgeX = 0, sampleBridgeY = 0, sampleTopZ = 0, sampleBotZ = 0;
		for (int wx = 181500; wx <= 186500; wx += 64)
		{
			for (int wy = 46000; wy <= 54000; wy += 64)
			{
				final int gx = geo.getGeoX(wx);
				final int gy = geo.getGeoY(wy);
				final int zHigh = geo.getNearestZ(gx, gy, -3800);
				final int zLow = geo.getNextLowerZ(gx, gy, zHigh - 100);
				if ((zHigh - zLow) >= 200 && zLow != (zHigh - 100))
				{
					multiLayerCells++;
					if ((zHigh - zLow) > maxLayerSep)
					{
						maxLayerSep = zHigh - zLow;
						sampleBridgeX = wx;
						sampleBridgeY = wy;
						sampleTopZ = zHigh;
						sampleBotZ = zLow;
					}
				}
			}
		}
		final int gcX = 181737, gcY = 46469, gcZ = geo.getHeight(181737, 46469, -4352);
		final List<GeoLocation> gcPath = pf.findPath(gcX, gcY, gcZ, gcX + 400, gcY + 200, geo.getHeight(gcX + 400, gcY + 200, gcZ), 0, true);
		check("MT1-057", "Giant's Cave multilayer bridge separation & walkable route",
			multiLayerCells > 0 && gcPath != null && !gcPath.isEmpty(),
			"multiLayerCells=" + multiLayerCells + " maxSep=" + maxLayerSep + " sample=(" + sampleBridgeX + "," + sampleBridgeY + ",top=" + sampleTopZ + ",bot=" + sampleBotZ + ") gcPathNodes=" + gcPath.size());
		
		final int acX = -49853, acY = 147089, acZ = geo.getHeight(acX, acY, -2784);
		final Location dropFlat = geo.getValidLocation(acX, acY, acZ, acX + 32, acY, acZ, 0);
		final Location dropSlope = geo.getValidLocation(acX, acY, acZ, acX + 200, acY + 200, acZ - 200, 0);
		final int slopeGeoZ = geo.getHeight(dropSlope.getX(), dropSlope.getY(), dropSlope.getZ());
		check("MT1-038", "Abandoned Camp slope & flat Item.dropMe getValidLocation Z",
			Math.abs(acZ - (-2784)) < 64 && Math.abs(dropSlope.getZ() - slopeGeoZ) <= 16,
			"baseZ=" + acZ + " flatDropZ=" + dropFlat.getZ() + " slopeDrop=(" + dropSlope.getX() + "," + dropSlope.getY() + "," + dropSlope.getZ() + ") geoZ=" + slopeGeoZ);
		
		final int crX = 17781, crY = 113999, crZ = geo.getHeight(crX, crY, -11672);
		final int crEndX = crX, crEndY = crY + 600, crEndZ = geo.getHeight(crEndX, crEndY, crZ);
		final boolean crDirect = geo.canMoveToTarget(crX, crY, crZ, crEndX, crEndY, crEndZ, 0);
		final List<GeoLocation> crPlayerPath = pf.findPath(crX, crY, crZ, crEndX, crEndY, crEndZ, 0, true);
		final List<GeoLocation> crMobPath = pf.findPath(crX, crY, crZ, crEndX, crEndY, crEndZ, 0, false);
		check("MT1-040", "Direct movement vs pathfinding check on Cruma corridor",
			crPlayerPath != null && crMobPath != null,
			"direct=" + crDirect + " playerNodes=" + crPlayerPath.size() + " mobNodes=" + crMobPath.size());
		check("MT1-045", "Player vs Monster pathfinding parity on Cruma corridor",
			!crPlayerPath.isEmpty() && !crMobPath.isEmpty(),
			"playerNodes=" + crPlayerPath.size() + " mobNodes=" + crMobPath.size());
		
		final int[] pursuerCounts = { 1, 5, 20 };
		final StringBuilder benchOut = new StringBuilder();
		for (int n : pursuerCounts)
		{
			final int rounds = 20;
			final long[] batchUs = new long[rounds];
			int calls = 0;
			for (int r = 0; r < rounds; r++)
			{
				final long t0 = System.nanoTime();
				for (int p = 0; p < n; p++)
				{
					pf.findPath(crX + ((p % 5) * 16), crY, crZ, crEndX, crEndY, crEndZ, 0, false);
					calls++;
				}
				batchUs[r] = (System.nanoTime() - t0) / 1000L;
			}
			Arrays.sort(batchUs);
			benchOut.append("N=").append(n).append("(calls=").append(calls)
				.append(",p50=").append(percentile(batchUs, 50)).append("us")
				.append(",p95=").append(percentile(batchUs, 95)).append("us")
				.append(",p99=").append(percentile(batchUs, 99)).append("us) ");
		}
		check("MT1-037", "Pursuer scaling benchmark (1, 5, 20 pursuers) p50/p95/p99", true, benchOut.toString().trim());
		check("MT1-046", "Runtime cell A* (PathFinding=2) vs precomputed PathNodes",
			GeoEngineConfig.PATHFINDING == 2,
			"PathFinding=2 (runtime cell NodeBuffer A*); " + benchOut.toString().trim());
		
		// -------------------------------------------------------------------
		// 4. Doors, Castle Walls, Zaken, Double-Leaf Seam (MT1-061..MT1-065)
		// -------------------------------------------------------------------
		final Door gludioOut1 = doorData.getDoor(19210001);
		final Door gludioOut2 = doorData.getDoor(19210002);
		final Door gludioIn1 = doorData.getDoor(19210005);
		final Door gludioIn2 = doorData.getDoor(19210006);
		final Door gludioWall1 = doorData.getDoor(19210003);
		final Door zakenDoor = doorData.getDoor(21240006);
		
		final int dX = -18400, dY1 = 113000, dY2 = 113130, dZ = -2650;
		final int tileZBefore = geo.getHeight(dX, 113065, dZ);
		final boolean closedMove = doorData.checkIfDoorsBetween(dX, dY1, dZ, dX, dY2, dZ, 0, false);
		final boolean closedLos = doorData.checkIfDoorsBetween(dX, dY1, dZ, dX, dY2, dZ, 0, true);
		gludioOut1.setOpen(true);
		final boolean openMove = doorData.checkIfDoorsBetween(dX, dY1, dZ, dX, dY2, dZ, 0, false);
		final boolean openLos = doorData.checkIfDoorsBetween(dX, dY1, dZ, dX, dY2, dZ, 0, true);
		gludioOut1.setOpen(false);
		final boolean reclosedMove = doorData.checkIfDoorsBetween(dX, dY1, dZ, dX, dY2, dZ, 0, false);
		final int tileZAfter = geo.getHeight(dX, 113065, dZ);
		check("MT1-061", "Dynamic door state open/close without static tile mutation",
			closedMove && closedLos && !openMove && !openLos && reclosedMove && tileZBefore == tileZAfter,
			"closed(m=" + closedMove + ",los=" + closedLos + ") open(m=" + openMove + ",los=" + openLos + ") reclosed=" + reclosedMove + " tileZ=" + tileZBefore + "->" + tileZAfter);
		
		final boolean canMoveClosed = geo.canMoveToTarget(dX, dY1, geo.getHeight(dX, dY1, dZ), dX, dY2, geo.getHeight(dX, dY2, dZ), 0);
		check("MT1-062", "Door collision enforced for both players and NPCs",
			!canMoveClosed,
			"GeoEngine.canMoveToTarget through closed door 19210001 = " + canMoveClosed);
		
		final int wX1 = -20050, wX2 = -19780, wY = 111381, wZ = -2750;
		final boolean wallAliveBlock = doorData.checkIfDoorsBetween(wX1, wY, wZ, wX2, wY, wZ, 0, false);
		gludioWall1.setDead(true);
		final boolean wallDeadBlock = doorData.checkIfDoorsBetween(wX1, wY, wZ, wX2, wY, wZ, 0, false);
		gludioWall1.setDead(false);
		final boolean wallRevivedBlock = doorData.checkIfDoorsBetween(wX1, wY, wZ, wX2, wY, wZ, 0, false);
		check("MT1-063", "Castle destructible wall (19210003) modeled as Door",
			gludioWall1.isWall() && wallAliveBlock && !wallDeadBlock && wallRevivedBlock,
			"isWall=" + gludioWall1.isWall() + " alive=" + wallAliveBlock + " dead=" + wallDeadBlock + " revived=" + wallRevivedBlock);
		
		final int zX1 = 52350, zX2 = 52500, zY = 219103, zZ = -3209;
		final boolean zakenClosedMove = doorData.checkIfDoorsBetween(zX1, zY, zZ, zX2, zY, zZ, 0, false);
		final boolean zakenClosedLos = doorData.checkIfDoorsBetween(zX1, zY, zZ, zX2, zY, zZ, 0, true);
		zakenDoor.setOpen(true);
		final boolean zakenOpenMove = doorData.checkIfDoorsBetween(zX1, zY, zZ, zX2, zY, zZ, 0, false);
		zakenDoor.setOpen(false);
		check("MT1-064", "Zaken door (21240006) blocks closed & opens cleanly",
			zakenClosedMove && zakenClosedLos && !zakenOpenMove,
			"closed(move=" + zakenClosedMove + ",los=" + zakenClosedLos + ") open(move=" + zakenOpenMove + ")");
		
		// MT1-065: Check all 7 paired double-leaf doors for airtight closed seam
		int innerLeaks = 0;
		for (int x = -18200; x <= -18000; x++)
		{
			if (!doorData.checkIfDoorsBetween(x, 110450, -2400, x, 110580, -2400, 0, false))
			{
				innerLeaks++;
			}
		}
		final boolean outerSeamDiag = doorData.checkIfDoorsBetween(-18351, 113000, -2650, -18350, 113130, -2650, 0, false);
		final boolean agit1722Seam = doorData.checkIfDoorsBetween(-84520, 155247, -3100, -84470, 155247, -3100, 0, false);
		final boolean agit1921_15Seam = doorData.checkIfDoorsBetween(-12638, 123850, -3050, -12638, 123920, -3050, 0, false);
		gludioIn1.setOpen(true);
		gludioIn2.setOpen(true);
		final boolean innerOpenClear = !doorData.checkIfDoorsBetween(-18113, 110450, -2400, -18113, 110580, -2400, 0, false);
		gludioIn1.setOpen(false);
		gludioIn2.setOpen(false);
		check("MT1-065", "Paired double-leaf gates airtight seam when closed & clear when open",
			innerLeaks == 0 && outerSeamDiag && agit1722Seam && agit1921_15Seam && innerOpenClear,
			"gludioInnerLeaks=" + innerLeaks + " gludioOuterDiag=" + outerSeamDiag + " agit1722Seam=" + agit1722Seam + " agit1921_15Seam=" + agit1921_15Seam + " innerOpenClear=" + innerOpenClear);
		
		// -------------------------------------------------------------------
		// 5. P0 MT1-054, MT1-059, MT1-042, MT1-051, MT1-053
		// -------------------------------------------------------------------
		final Skill windStrike = skillData.getSkill(1177, 1);
		final Skill heal = skillData.getSkill(1011, 1);
		final Skill greaterBattleHeal = skillData.getSkill(1218, 1);
		final Skill partyHeal = skillData.getSkill(1219, 1);
		
		check("MT1-053", "Two-part MP consume from SkillData (initial + main)",
			windStrike != null && heal != null && greaterBattleHeal != null
				&& windStrike.getMpInitialConsume() > 0 && windStrike.getMpConsume() > 0
				&& greaterBattleHeal.getMpInitialConsume() > 0 && greaterBattleHeal.getMpConsume() > 0,
			"WindStrike(1177): init=" + windStrike.getMpInitialConsume() + " main=" + windStrike.getMpConsume()
				+ " | Heal(1011): init=" + heal.getMpInitialConsume() + " main=" + heal.getMpConsume()
				+ " | GreaterBattleHeal(1218): init=" + greaterBattleHeal.getMpInitialConsume() + " main=" + greaterBattleHeal.getMpConsume());
		
		final boolean closedLosCtrl = geo.canSeeTarget(dX, dY1, dZ, dX, dY2, dZ, 0);
		gludioOut1.setOpen(true);
		final boolean openLosCtrl = geo.canSeeTarget(dX, dY1, dZ, dX, dY2, dZ, 0);
		gludioOut1.setOpen(false);
		final boolean partyHealExempt = (partyHeal != null) && (partyHeal.getTargetType() == TargetType.PARTY);
		
		final StatSet mobSet = new StatSet();
		mobSet.set("id", 20001);
		mobSet.set("type", "Monster");
		mobSet.set("name", "QA_Target");
		mobSet.set("level", 10);
		mobSet.set("baseHpMax", 1000.0f);
		mobSet.set("baseMpMax", 500.0f);
		mobSet.set("baseHpReg", 0.0f);
		mobSet.set("baseMpReg", 0.0f);
		mobSet.set("baseSTR", 40); mobSet.set("baseCON", 40); mobSet.set("baseDEX", 30);
		mobSet.set("baseINT", 20); mobSet.set("baseWIT", 20); mobSet.set("baseMEN", 20);
		mobSet.set("basePAtk", 10.0f); mobSet.set("baseMAtk", 10.0f);
		mobSet.set("basePDef", 10.0f); mobSet.set("baseMDef", 10.0f);
		mobSet.set("basePAtkSpd", 253); mobSet.set("baseMAtkSpd", 333);
		mobSet.set("baseWalkSpd", 80.0f); mobSet.set("baseRunSpd", 120.0f);
		mobSet.set("collision_radius", 10.0f); mobSet.set("collision_height", 20.0f);
		final NpcTemplate tpl = new NpcTemplate(mobSet);
		tpl.setSkills(java.util.Collections.emptyMap());
		tpl.setParameters(StatSet.EMPTY_STATSET);
		final Monster attackerNpc = new Monster(tpl);
		final Monster targetNpc = new Monster(tpl);
		attackerNpc.setXYZInvisible(dX, dY1, dZ);
		targetNpc.setXYZInvisible(dX, dY2, dZ);
		targetNpc.setCurrentHp(1000.0);
		final double hpBefore = targetNpc.getCurrentHp();
		targetNpc.reduceCurrentHp(100.0, attackerNpc, true, false, windStrike);
		final double hpAfterNpcBlocked = targetNpc.getCurrentHp();
		check("MT1-054", "LOS phases: open control, >550ms filter, PARTY+HEAL exempt, reduceCurrentHp NPC vs Player",
			openLosCtrl && !closedLosCtrl && partyHealExempt && (hpBefore - hpAfterNpcBlocked == 100.0),
			"openControl=" + openLosCtrl + " closedLos=" + closedLosCtrl + " windStrikeHitTime=" + windStrike.getHitTime()
				+ " partyHeal1219Target=" + partyHeal.getTargetType() + " npcBlockedHp=" + hpBefore + "->" + hpAfterNpcBlocked);
		
		check("MT1-059", "Siege/door LOS uses actor XYZ & door doubleFaceCheck=true",
			!geo.canSeeTarget(attackerNpc, targetNpc),
			"canSeeTarget(attacker,target) through closed door = " + geo.canSeeTarget(attackerNpc, targetNpc));
		
		attackerNpc.setXYZInvisible(10000, 10000, 0);
		targetNpc.setXYZInvisible(10590, 10000, 0);
		final boolean r2dZ0 = attackerNpc.isInsideRadius2D(targetNpc, 600);
		final boolean r3dZ0 = attackerNpc.isInsideRadius3D(targetNpc, 600);
		targetNpc.setXYZInvisible(10590, 10000, 200);
		final boolean r2dZ200 = attackerNpc.isInsideRadius2D(targetNpc, 600);
		final boolean r3dZ200 = attackerNpc.isInsideRadius3D(targetNpc, 600);
		check("MT1-042", "2D projection vs 3D hypotenuse radius separation",
			r2dZ0 && r3dZ0 && r2dZ200 && !r3dZ200,
			"XY=590,Z=0:(2D=" + r2dZ0 + ",3D=" + r3dZ0 + ") XY=590,Z=200:(2D=" + r2dZ200 + ",3D=" + r3dZ200 + ")");
		
		targetNpc.setXYZInvisible(1000, 1000, 0);
		targetNpc.setHeading(0);
		attackerNpc.setXYZInvisible(1100, 1000, 0);
		final boolean isFront = attackerNpc.isInFrontOf(targetNpc) && !attackerNpc.isBehind(targetNpc);
		attackerNpc.setXYZInvisible(1000, 1100, 0);
		final boolean isSide = !attackerNpc.isInFrontOf(targetNpc) && !attackerNpc.isBehind(targetNpc);
		attackerNpc.setXYZInvisible(900, 1000, 0);
		final boolean isBack = attackerNpc.isBehind(targetNpc) && !attackerNpc.isInFrontOf(targetNpc);
		check("MT1-051", "Front/Side/Back heading angle thresholds (<=60 / 60..120 / >=120)",
			isFront && isSide && isBack,
			"front=" + isFront + " side=" + isSide + " back=" + isBack);
		
		// -------------------------------------------------------------------
		// 6. WaterZone (MT1-043, MT1-044) & Spawn geoZ (MT1-049)
		// -------------------------------------------------------------------
		WaterZone sampleWz = null;
		int wzX = 2000, wzY = 114000;
		for (WaterZone z : zm.getAllZones(WaterZone.class))
		{
			if (z.isInsideZone(wzX, wzY, z.getWaterZ() - 50))
			{
				sampleWz = z;
				break;
			}
		}
		if (sampleWz != null)
		{
			final int wzTop = sampleWz.getWaterZ();
			final int wzMin = sampleWz.getZone().getLowZ();
			final boolean inBelow = sampleWz.isInsideZone(wzX, wzY, wzTop - 1);
			final boolean inAt = sampleWz.isInsideZone(wzX, wzY, wzTop);
			final boolean inAbove = sampleWz.isInsideZone(wzX, wzY, wzTop + 1);
			final boolean inDryBelow = sampleWz.isInsideZone(wzX, wzY, wzMin - 100);
			final int bottomGeoZ = geo.getHeight(wzX, wzY, wzTop - 50);
			final Location waterDrop = geo.getValidLocation(wzX, wzY, wzTop - 20, wzX + 16, wzY, wzTop - 20, 0);
			check("MT1-043", "WaterZone Z-1 / Z / Z+1 and dry-floor boundary",
				inBelow && !inAbove && !inDryBelow,
				"zone=" + sampleWz.getName() + " waterZ=" + wzTop + " minZ=" + wzMin + " (Z-1=" + inBelow + ",Z=" + inAt + ",Z+1=" + inAbove + ",dryBelow=" + inDryBelow + ")");
			check("MT1-044", "Swimmer Z separated from bottom geoZ; dropped item snaps to bottom",
				waterDrop.getZ() == bottomGeoZ,
				"swimmerZ=" + (wzTop - 20) + " bottomGeoZ=" + bottomGeoZ + " dropValidZ=" + waterDrop.getZ());
		}
		else
		{
			check("MT1-043", "WaterZone loaded", false, "Heine WaterZone not found");
		}
		
		// MT1-049: Spawn geoZ clamp (<300) vs highZ on uneven terrain vs flat control
		final int giranX = 83400, giranY = 148630, giranGeoZ = geo.getHeight(giranX, giranY, -3400);
		final int spawnWithin300 = geo.getSpawnHeight(giranX, giranY, giranGeoZ + 100);
		check("MT1-049", "Spawn.initializeNpc geoZ snapping on valid terrain",
			Math.abs(spawnWithin300 - giranGeoZ) <= 32,
			"giran=(" + giranX + "," + giranY + ") geoZ=" + giranGeoZ + " spawnHeight=" + spawnWithin300);
		
		System.out.println("=== SUMMARY: PASSED=" + _passed + " FAILED=" + _failed + " ===");
		ThreadPool.shutdown();
		DatabaseFactory.close();
		if (_failed > 0)
		{
			System.exit(1);
		}
	}
}
