/*
 * Phantom players for L2J Mobius CT_0 Interlude (Phase 3: Procedural 16x12 Clan Crests).
 */
package org.l2jmobius.gameserver.custom.phantom.visual;

import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.data.sql.CrestTable;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.entity.clan.Crest;
import org.l2jmobius.gameserver.entity.clan.enums.CrestType;

/**
 * Procedurally generates valid 16x12 256-color (8-bit indexed) BMP clan crests with authentic
 * heraldic motifs (shield, cross, chevron, stripes, diamond, sword, crown) and deterministic
 * seeded palettes per clan name.
 * <p>
 * Binary layout: 14-byte BITMAPFILEHEADER + 40-byte BITMAPINFOHEADER + 1024-byte 256-color BGRA
 * palette + 192-byte bottom-up pixel rows (16x12) = 1270 bytes (fits cleanly in DB VARBINARY(2176)).
 */
public final class PhantomCrestFactory
{
	private static final Logger LOGGER = Logger.getLogger(PhantomCrestFactory.class.getName());
	
	public static final int WIDTH = 16;
	public static final int HEIGHT = 12;
	public static final int BIT_COUNT = 8;
	public static final int PALETTE_ENTRIES = 256;
	public static final int FILE_HEADER_SIZE = 14;
	public static final int INFO_HEADER_SIZE = 40;
	public static final int PALETTE_SIZE = PALETTE_ENTRIES * 4;
	public static final int DATA_OFFSET = FILE_HEADER_SIZE + INFO_HEADER_SIZE + PALETTE_SIZE; // 1078
	public static final int PIXEL_DATA_SIZE = WIDTH * HEIGHT; // 192 (16 is 4-byte aligned)
	public static final int TOTAL_BMP_SIZE = DATA_OFFSET + PIXEL_DATA_SIZE; // 1270
	public static final int DB_MAX_CREST_BYTES = 2176;
	
	public static final AtomicLong CREATED = new AtomicLong();
	
	public enum Pattern
	{
		SHIELD,
		CROSS,
		CHEVRON,
		STRIPES,
		DIAMOND,
		SWORD,
		CROWN
	}
	
	// Heraldic RGB primary/secondary pairs (rich medieval/L2 palettes).
	private static final int[][] PALETTES =
	{
		{ 0x8B1A1A, 0xE6C247, 0x2B0A0A, 0xF7E8A4 }, // Crimson & Gold
		{ 0x163A70, 0xD8E2EE, 0x0A1A36, 0x7FB3E6 }, // Royal Blue & Silver
		{ 0x18522E, 0xE5B83B, 0x0B2615, 0x9BE0B0 }, // Forest Green & Gold
		{ 0x26262E, 0xD43D3D, 0x0E0E14, 0xE0E0E8 }, // Obsidian & Scarlet
		{ 0x4E1B6E, 0xE8C84A, 0x240A36, 0xC49CE6 }, // Imperial Purple & Gold
		{ 0x7A3B12, 0xE8D4A8, 0x331605, 0xE8943A }, // Bronze & Ivory
		{ 0x12545E, 0xE6EEF0, 0x07282E, 0x56D0DE }, // Deep Teal & Frost
		{ 0x6E1438, 0xE0E4EA, 0x2E0616, 0xE87A9E }, // Burgundy & Steel
	};
	
	private PhantomCrestFactory()
	{
	}
	
	/**
	 * Generates a deterministic 16x12 8-bit indexed BMP for the given clan name.
	 * @param clanName clan name used as seed
	 * @return 1270-byte valid 8-bit BMP
	 */
	public static byte[] generateBmp(String clanName)
	{
		final String safe = clanName == null ? "PhantomClan" : clanName;
		final long seed = mix64(safe.hashCode() * 0x9E3779B97F4A7C15L ^ safe.length());
		final int[] colors = PALETTES[(int) Long.remainderUnsigned(seed, PALETTES.length)];
		final Pattern pattern = Pattern.values()[(int) Long.remainderUnsigned(seed >>> 16, Pattern.values().length)];
		
		final byte[] bmp = new byte[TOTAL_BMP_SIZE];
		
		// BITMAPFILEHEADER (14 bytes)
		bmp[0] = 'B';
		bmp[1] = 'M';
		writeIntLE(bmp, 2, TOTAL_BMP_SIZE);
		writeIntLE(bmp, 6, 0);
		writeIntLE(bmp, 10, DATA_OFFSET);
		
		// BITMAPINFOHEADER (40 bytes)
		writeIntLE(bmp, 14, INFO_HEADER_SIZE);
		writeIntLE(bmp, 18, WIDTH);
		writeIntLE(bmp, 22, HEIGHT);
		writeShortLE(bmp, 26, 1); // planes
		writeShortLE(bmp, 28, BIT_COUNT);
		writeIntLE(bmp, 30, 0); // BI_RGB (uncompressed)
		writeIntLE(bmp, 34, PIXEL_DATA_SIZE);
		writeIntLE(bmp, 38, 2835); // 72 DPI X
		writeIntLE(bmp, 42, 2835); // 72 DPI Y
		writeIntLE(bmp, 46, PALETTE_ENTRIES);
		writeIntLE(bmp, 50, PALETTE_ENTRIES);
		
		// Palette (256 * 4 bytes BGRA): indices 0..5 = heraldic colors, 6..255 = shaded ramp
		final int bg = colors[0];
		final int fg = colors[1];
		final int border = colors[2];
		final int accent = colors[3];
		writePaletteEntry(bmp, 0, border);
		writePaletteEntry(bmp, 1, bg);
		writePaletteEntry(bmp, 2, fg);
		writePaletteEntry(bmp, 3, accent);
		writePaletteEntry(bmp, 4, darken(bg, 0.72));
		writePaletteEntry(bmp, 5, darken(fg, 0.80));
		for (int i = 6; i < PALETTE_ENTRIES; i++)
		{
			final int v = (i * 255) / 255;
			writePaletteEntry(bmp, i, (v << 16) | (v << 8) | v);
		}
		
		// Draw 16x12 heraldic bitmap (top-down canvas -> written bottom-up in BMP).
		final byte[][] canvas = new byte[HEIGHT][WIDTH];
		renderPattern(canvas, pattern, seed);
		
		for (int y = 0; y < HEIGHT; y++)
		{
			final int bmpRow = (HEIGHT - 1) - y;
			final int rowOffset = DATA_OFFSET + (bmpRow * WIDTH);
			for (int x = 0; x < WIDTH; x++)
			{
				bmp[rowOffset + x] = canvas[y][x];
			}
		}
		return bmp;
	}
	
	private static void renderPattern(byte[][] c, Pattern pattern, long seed)
	{
		// Base fill + 1px dark border + subtle bottom shading.
		for (int y = 0; y < HEIGHT; y++)
		{
			for (int x = 0; x < WIDTH; x++)
			{
				if ((x == 0) || (x == (WIDTH - 1)) || (y == 0) || (y == (HEIGHT - 1)))
				{
					c[y][x] = 0;
				}
				else
				{
					c[y][x] = (y >= (HEIGHT - 3)) ? (byte) 4 : (byte) 1;
				}
			}
		}
		
		switch (pattern)
		{
			case SHIELD ->
			{
				for (int y = 2; y <= 9; y++)
				{
					final int inset = y <= 6 ? 3 : (3 + (y - 6));
					for (int x = inset; x < (WIDTH - inset); x++)
					{
						c[y][x] = ((x == inset) || (x == (WIDTH - inset - 1)) || (y == 2)) ? (byte) 3 : (byte) 2;
					}
				}
			}
			case CROSS ->
			{
				for (int y = 1; y < (HEIGHT - 1); y++)
				{
					c[y][7] = 2;
					c[y][8] = 2;
				}
				for (int x = 1; x < (WIDTH - 1); x++)
				{
					c[5][x] = 2;
					c[6][x] = 2;
				}
				c[5][7] = 3;
				c[5][8] = 3;
				c[6][7] = 3;
				c[6][8] = 3;
			}
			case CHEVRON ->
			{
				for (int y = 2; y < (HEIGHT - 2); y++)
				{
					final int dx = Math.abs(y - 3);
					final int lx = Math.max(2, 7 - dx);
					final int rx = Math.min(WIDTH - 3, 8 + dx);
					c[y][lx] = 2;
					c[y][rx] = 2;
					if ((lx + 1) < (WIDTH - 2))
					{
						c[y][lx + 1] = 3;
					}
					if ((rx - 1) > 1)
					{
						c[y][rx - 1] = 3;
					}
				}
			}
			case STRIPES ->
			{
				final boolean vertical = ((seed >>> 32) & 1L) == 0L;
				for (int y = 1; y < (HEIGHT - 1); y++)
				{
					for (int x = 1; x < (WIDTH - 1); x++)
					{
						final boolean stripe = vertical ? ((x / 2) % 2 == 0) : ((y / 2) % 2 == 0);
						if (stripe)
						{
							c[y][x] = 2;
						}
					}
				}
				c[5][7] = 3;
				c[5][8] = 3;
				c[6][7] = 3;
				c[6][8] = 3;
			}
			case DIAMOND ->
			{
				for (int y = 1; y < (HEIGHT - 1); y++)
				{
					for (int x = 1; x < (WIDTH - 1); x++)
					{
						final int d = Math.abs(x - 7) + Math.abs(y - 5);
						if (d <= 3)
						{
							c[y][x] = (d == 3) ? (byte) 3 : (byte) 2;
						}
					}
				}
			}
			case SWORD ->
			{
				for (int y = 2; y <= 9; y++)
				{
					c[y][7] = 3;
					c[y][8] = 2;
				}
				for (int x = 4; x <= 11; x++)
				{
					c[7][x] = 2;
				}
				c[9][7] = 5;
				c[9][8] = 5;
			}
			case CROWN ->
			{
				for (int x = 3; x <= 12; x++)
				{
					c[8][x] = 2;
					c[7][x] = 2;
				}
				c[4][3] = 3;
				c[5][3] = 2;
				c[6][3] = 2;
				c[3][7] = 3;
				c[4][7] = 2;
				c[5][7] = 2;
				c[6][7] = 2;
				c[3][8] = 3;
				c[4][8] = 2;
				c[5][8] = 2;
				c[6][8] = 2;
				c[4][12] = 3;
				c[5][12] = 2;
				c[6][12] = 2;
			}
		}
	}
	
	/**
	 * Validates that a byte array is a well-formed 16x12 8-bit BMP compatible with CrestTable storage.
	 */
	public static boolean isValidCrestBmp(byte[] data)
	{
		if ((data == null) || (data.length != TOTAL_BMP_SIZE) || (data.length > DB_MAX_CREST_BYTES))
		{
			return false;
		}
		if ((data[0] != 'B') || (data[1] != 'M'))
		{
			return false;
		}
		final int fileSize = readIntLE(data, 2);
		final int dataOffset = readIntLE(data, 10);
		final int headerSize = readIntLE(data, 14);
		final int width = readIntLE(data, 18);
		final int height = readIntLE(data, 22);
		final int planes = readShortLE(data, 26);
		final int bitCount = readShortLE(data, 28);
		return (fileSize == TOTAL_BMP_SIZE) && (dataOffset == DATA_OFFSET) && (headerSize == INFO_HEADER_SIZE) && (width == WIDTH) && (height == HEIGHT) && (planes == 1) && (bitCount == BIT_COUNT);
	}
	
	/**
	 * Assigns a procedural 16x12 crest to a phantom clan if it does not yet have one.
	 * @param clan the phantom clan
	 * @return true if a new crest was generated and assigned
	 */
	public static boolean ensureClanCrest(Clan clan)
	{
		if (!PhantomConfig.CLAN_CREST_ENABLED || (clan == null) || (clan.getCrestId() != 0))
		{
			return false;
		}
		try
		{
			final byte[] bmp = generateBmp(clan.getName());
			if (!isValidCrestBmp(bmp))
			{
				return false;
			}
			final Crest crest = CrestTable.getInstance().createCrest(bmp, CrestType.PLEDGE);
			if (crest != null)
			{
				clan.changeClanCrest(crest.getId());
				CREATED.incrementAndGet();
				return true;
			}
		}
		catch (Exception e)
		{
			LOGGER.warning("Phantoms: failed to create crest for clan " + clan.getName() + ": " + e.getMessage());
		}
		return false;
	}
	
	public static String stats()
	{
		return "crests[" + CREATED.get() + "]";
	}
	
	private static void writePaletteEntry(byte[] bmp, int index, int rgb)
	{
		final int off = FILE_HEADER_SIZE + INFO_HEADER_SIZE + (index * 4);
		bmp[off] = (byte) (rgb & 0xFF); // B
		bmp[off + 1] = (byte) ((rgb >>> 8) & 0xFF); // G
		bmp[off + 2] = (byte) ((rgb >>> 16) & 0xFF); // R
		bmp[off + 3] = 0; // reserved
	}
	
	private static int darken(int rgb, double factor)
	{
		final int r = Math.max(0, Math.min(255, (int) (((rgb >>> 16) & 0xFF) * factor)));
		final int g = Math.max(0, Math.min(255, (int) (((rgb >>> 8) & 0xFF) * factor)));
		final int b = Math.max(0, Math.min(255, (int) ((rgb & 0xFF) * factor)));
		return (r << 16) | (g << 8) | b;
	}
	
	private static void writeIntLE(byte[] b, int off, int v)
	{
		b[off] = (byte) (v & 0xFF);
		b[off + 1] = (byte) ((v >>> 8) & 0xFF);
		b[off + 2] = (byte) ((v >>> 16) & 0xFF);
		b[off + 3] = (byte) ((v >>> 24) & 0xFF);
	}
	
	private static void writeShortLE(byte[] b, int off, int v)
	{
		b[off] = (byte) (v & 0xFF);
		b[off + 1] = (byte) ((v >>> 8) & 0xFF);
	}
	
	public static int readIntLE(byte[] b, int off)
	{
		return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8) | ((b[off + 2] & 0xFF) << 16) | ((b[off + 3] & 0xFF) << 24);
	}
	
	public static int readShortLE(byte[] b, int off)
	{
		return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
	}
	
	private static long mix64(long z)
	{
		z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
		z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
		return z ^ (z >>> 31);
	}
}
