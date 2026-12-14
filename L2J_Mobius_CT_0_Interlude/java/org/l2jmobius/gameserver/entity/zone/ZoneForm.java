/*
 * This file is part of the L2J Mobius project.
 * 
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 * 
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU
 * General Public License for more details.
 * 
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <http://www.gnu.org/licenses/>.
 */
package org.l2jmobius.gameserver.entity.zone;

import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.managers.IdManager;
import org.l2jmobius.gameserver.managers.ZoneManager;

/**
 * Abstract base class for any zone form
 * @author durgus
 */
public abstract class ZoneForm
{
	protected static final int STEP = 10;
	
	public abstract boolean isInsideZone(int x, int y, int z);
	
	public abstract boolean intersectsRectangle(int x1, int x2, int y1, int y2);

	/** Test the part of a movement segment within the zone's vertical bounds. */
	public final boolean intersectsSegment(int fromX, int fromY, int fromZ, int toX, int toY, int toZ)
	{
		final int minZ = getLowZ();
		final int maxZ = getHighZ();
		if ((minZ > maxZ) || (Math.max(fromZ, toZ) < minZ) || (Math.min(fromZ, toZ) > maxZ))
		{
			return false;
		}

		if (fromZ == toZ)
		{
			return intersectsSegment2D(fromX, fromY, toX, toY);
		}

		final double dz = (double) toZ - fromZ;
		final double atMinZ = ((double) minZ - fromZ) / dz;
		final double atMaxZ = ((double) maxZ - fromZ) / dz;
		final double start = Math.max(0, Math.min(atMinZ, atMaxZ));
		final double end = Math.min(1, Math.max(atMinZ, atMaxZ));
		final double dx = (double) toX - fromX;
		final double dy = (double) toY - fromY;
		return intersectsSegment2D(fromX + (start * dx), fromY + (start * dy), fromX + (end * dx), fromY + (end * dy));
	}

	protected abstract boolean intersectsSegment2D(double fromX, double fromY, double toX, double toY);
	
	public abstract double getDistanceToZone(int x, int y);
	
	public abstract int getLowZ(); // Support for the ability to extract the z coordinates of zones.
	
	public abstract int getHighZ(); // New fishing patch makes use of that to get the Z for the hook.
	
	// landing coordinates.
	
	protected boolean lineSegmentsIntersect(int ax1, int ay1, int ax2, int ay2, int bx1, int by1, int bx2, int by2)
	{
		return java.awt.geom.Line2D.linesIntersect(ax1, ay1, ax2, ay2, bx1, by1, bx2, by2);
	}
	
	public abstract void visualizeZone(int z);
	
	protected void dropDebugItem(int itemId, int num, int x, int y, int z)
	{
		final Item item = new Item(IdManager.getInstance().getNextId(), itemId);
		item.setCount(num);
		item.spawnMe(x, y, z + 5);
		ZoneManager.getInstance().getDebugItems().add(item);
	}
	
	public abstract Location getRandomPoint();
	
	public abstract Location getCenterPoint();
}
