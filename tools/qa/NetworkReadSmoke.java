package org.l2jmobius.commons.network;

import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.TimeUnit;

import org.l2jmobius.commons.network.buffer.ReadBuffer;
import org.l2jmobius.commons.network.packet.SimpleReadablePacket;

public class NetworkReadSmoke
{
	public static void main(String[] args)
	{
		checkStrings();
		checkBytesAndScalars();
		checkConnectionBudget();
		System.out.println("NetworkReadSmoke OK");
	}

	private static void checkStrings()
	{
		final char high = Character.MIN_HIGH_SURROGATE;
		final char low = Character.MIN_LOW_SURROGATE;
		final String expected = new String(new char[]
		{
			'A',
			high,
			low
		});
		final ByteBuffer encoded = buffer(12).putChar('A').putChar(high).putChar(low).putChar((char) 0).putInt(5);
		final ReadBuffer reader = ReadBuffer.of(encoded.flip());
		check(expected.equals(reader.readString(3)) && (reader.readInt() == 5), "terminated string and following field");
		check(ReadBuffer.of(buffer(2).putShort((short) 0).flip()).readString(0).isEmpty(), "empty terminated string");
		check(ReadBuffer.of(buffer(2).putShort((short) 0).flip()).readSizedString(0).isEmpty(), "empty sized string");
		check(expected.equals(ReadBuffer.of(buffer(8).putShort((short) 3).putChar('A').putChar(high).putChar(low).flip()).readSizedString(3)), "sized string and supplementary character");

		final ByteBuffer unterminated = buffer(3).putChar('A').put((byte) 0).flip();
		reject(() -> ReadBuffer.of(unterminated).readString(3), "terminator requires two complete bytes");
		check(unterminated.position() == 0, "length rejection does not advance the cursor");
		reject(() -> ReadBuffer.of(buffer(4).putChar('A').putChar((char) 0).flip()).readString(0), "terminated field limit");
		reject(() -> ReadBuffer.of(buffer(4).putShort((short) 2).putChar('A').flip()).readSizedString(6), "sized field must fit backing buffer");
		reject(() -> ReadBuffer.of(buffer(4).putShort((short) 1).putChar('A').flip()).readSizedString(0), "sized field limit");
		reject(() -> ReadBuffer.of(buffer(4).putChar(high).putChar((char) 0).flip()).readString(1), "unpaired high surrogate");
		reject(() -> ReadBuffer.of(buffer(4).putShort((short) 1).putChar(low).flip()).readSizedString(1), "unpaired low surrogate");
		check("A".equals(new SimpleReadablePacket(buffer(4).putChar('A').putChar((char) 0).array()).readString()), "internal packet string");
		reject(() -> new SimpleReadablePacket(buffer(2).putChar('A').array()).readString(), "internal packet rejects truncated string");
	}

	private static void checkBytesAndScalars()
	{
		final ReadBuffer reader = ReadBuffer.of(buffer(5).putInt(42).put((byte) 7).flip());
		check(reader.readInt() == 42, "integer byte order");
		reject(reader::readInt, "truncated integer");
		reject(() -> reader.readBytes(-1), "negative byte count");
		reject(() -> reader.readBytes(2), "byte count past limit");
		check(reader.readBytes(1)[0] == 7, "valid exact-length bytes");
		reject(reader::readByte, "truncated byte");
	}

	private static void checkConnectionBudget()
	{
		final long start = Long.MAX_VALUE - TimeUnit.MILLISECONDS.toNanos(100);
		final PacketReadLimit frames = new PacketReadLimit();
		for (int i = 0; i < 256; i++)
		{
			check(frames.tryAcquire(16, start), "normal frame within budget");
		}
		check(!frames.tryAcquire(16, start), "frame budget");
		check(frames.tryAcquire(16, start + TimeUnit.SECONDS.toNanos(1)), "window resets on monotonic clock");

		final PacketReadLimit bytes = new PacketReadLimit();
		for (int i = 0; i < 8; i++)
		{
			check(bytes.tryAcquire(32 * 1024, start), "normal large frame within byte budget");
		}
		check(!bytes.tryAcquire(16, start), "aggregate bytes budget");
		check(new PacketReadLimit().tryAcquire(16, start), "isolated connections have separate budgets");
	}

	private static ByteBuffer buffer(int size)
	{
		return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
	}

	private static void reject(Runnable read, String description)
	{
		try
		{
			read.run();
		}
		catch (BufferUnderflowException expected)
		{
			return;
		}
		throw new AssertionError(description);
	}

	private static void check(boolean condition, String description)
	{
		if (!condition)
		{
			throw new AssertionError(description);
		}
	}
}
