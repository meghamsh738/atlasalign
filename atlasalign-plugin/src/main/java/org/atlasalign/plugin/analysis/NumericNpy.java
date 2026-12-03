package org.atlasalign.plugin.analysis;

import java.io.*;
import java.nio.*;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;
import org.atlasalign.application.export.SourcePixelReader;

/** Strict numeric C-order NPY exchange. Never evaluates Python or accepts pickled/object data. */
public final class NumericNpy {
    private NumericNpy() { }
    public record Array(String dtype, int[] shape, ByteBuffer values) {
        public Array { shape = shape.clone(); values = values.asReadOnlyBuffer().order(values.order()); }
        @Override public int[] shape() { return shape.clone(); }
        public long size() { long n = 1; for (int d : shape) n = Math.multiplyExact(n, d); return n; }
        public double value(final int i) {
            if (i < 0 || i >= size()) throw new IndexOutOfBoundsException(i);
            final int bytes = Integer.parseInt(dtype.substring(2));
            final int offset = Math.multiplyExact(i, bytes);
            return switch (dtype.substring(1)) {
                case "u1" -> values.get(offset) & 255;
                case "u2" -> values.getShort(offset) & 65535;
                case "u4" -> Integer.toUnsignedLong(values.getInt(offset));
                case "i4" -> values.getInt(offset);
                case "f4" -> values.getFloat(offset);
                case "f8" -> values.getDouble(offset);
                default -> throw new IllegalArgumentException("Unsupported numeric type");
            };
        }
    }
    public static Array read(final Path path, final long maximumBytes) throws IOException {
        try (var file = FileChannel.open(path, StandardOpenOption.READ)) {
            final var prefix = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN);
            prefix.limit(10); readFully(file, prefix);
            final byte[] magic = {(byte) 0x93, 'N', 'U', 'M', 'P', 'Y'};
            for (int i = 0; i < magic.length; i++) if (prefix.get(i) != magic[i]) throw new IOException("Not a numeric NPY file");
            final int version = prefix.get(6);
            if ((version != 1 && version != 2 && version != 3) || prefix.get(7) != 0) throw new IOException("Unsupported NPY version");
            final int start = version == 1 ? 10 : 12;
            if (start == 12) { prefix.limit(12); readFully(file, prefix); }
            final int headerSize = version == 1 ? Short.toUnsignedInt(prefix.getShort(8)) : prefix.getInt(8);
            if (headerSize < 1 || headerSize > 65536) throw new IOException("Invalid NPY header length");
            final var headerBytes = ByteBuffer.allocate(headerSize); file.position(start);
            readFully(file, headerBytes);
            final String header = new String(headerBytes.array(), StandardCharsets.UTF_8);
            final var dtypeMatch = Pattern.compile("['\"]descr['\"]\\s*:\\s*['\"]([<>=|][uif][1248])['\"]").matcher(header);
            final var shapeMatch = Pattern.compile("['\"]shape['\"]\\s*:\\s*\\(([0-9, ]+)\\)").matcher(header);
            if (!dtypeMatch.find() || !shapeMatch.find() || !Pattern.compile("['\"]fortran_order['\"]\\s*:\\s*False").matcher(header).find())
                throw new IOException("Only numeric C-order NPY arrays are supported");
            final String dtype = dtypeMatch.group(1);
            if (!Set.of("u1", "u2", "u4", "i4", "f4", "f8").contains(dtype.substring(1))) throw new IOException("Unsupported NPY dtype: " + dtype);
            if (dtype.charAt(0) == '|' && !dtype.endsWith("1")) throw new IOException("Multi-byte dtype must declare byte order");
            final List<Integer> dimensions = new ArrayList<>();
            try {
                for (String d : shapeMatch.group(1).split(",")) if (!d.isBlank()) dimensions.add(Integer.parseInt(d.trim()));
                if (dimensions.size() < 2 || dimensions.size() > 4 || dimensions.stream().anyMatch(d -> d < 1)) throw new IOException("Invalid NPY dimensions");
                long bytes = Integer.parseInt(dtype.substring(2));
                for (int d : dimensions) bytes = Math.multiplyExact(bytes, d);
                if (bytes > maximumBytes || bytes > Integer.MAX_VALUE || file.size() != start + (long) headerSize + bytes)
                    throw new IOException("NPY size exceeds the supported limit or does not match its header");
                final ByteBuffer data = readPayload(file, (int) bytes);
                data.order(dtype.charAt(0) == '>' ? ByteOrder.BIG_ENDIAN : dtype.charAt(0) == '=' ? ByteOrder.nativeOrder() : ByteOrder.LITTLE_ENDIAN);
                return new Array(dtype, dimensions.stream().mapToInt(Integer::intValue).toArray(), data);
            } catch (NumberFormatException | ArithmeticException e) { throw new IOException("Invalid NPY dimensions", e); }
        }
    }
    private static ByteBuffer readPayload(FileChannel file, int bytes) throws IOException {
        if (!System.getProperty("os.name").startsWith("Windows")) {
            return file.map(FileChannel.MapMode.READ_ONLY, file.position(), bytes);
        }
        // Windows locks mapped files even after the channel closes. Release the file
        // before publishing its directory, while keeping the array readable by callers.
        final ByteBuffer buffer;
        try {
            buffer = ByteBuffer.allocateDirect(bytes);
        } catch (OutOfMemoryError error) {
            throw new IOException("Not enough memory to read this NPY array. Use a smaller field or increase Fiji's memory allocation.", error);
        }
        readFully(file, buffer);
        return buffer.flip();
    }

    public static void header(final OutputStream output, final String dtype, final int... shape) throws IOException {
        if (!Set.of("|u1", "<u2", "<u4", "<f4").contains(dtype)) throw new IllegalArgumentException("Unsupported output dtype");
        if (shape.length < 2 || shape.length > 4 || Arrays.stream(shape).anyMatch(d -> d < 1)) throw new IllegalArgumentException("Invalid NPY dimensions");
        final String dims = Arrays.toString(shape).replace('[', '(').replace(']', ')');
        final String content = "{'descr': '" + dtype + "', 'fortran_order': False, 'shape': " + dims + ", }";
        final int pad = 64 - ((10 + content.length() + 1) % 64);
        final byte[] header = (content + " ".repeat(pad) + "\n").getBytes(StandardCharsets.US_ASCII);
        output.write(new byte[]{(byte) 0x93, 'N', 'U', 'M', 'P', 'Y', 1, 0, (byte) header.length, (byte) (header.length >>> 8)});
        output.write(header);
    }
    /** Writes exact raw channels in declared YXC/ZYXC order without changing the source. */
    public static void writeSource(final Path path, final AnalysisJob job, final SourcePixelReader reader,
            final SourcePixelReader.Bounds bounds, final BooleanSupplier cancelled) throws IOException {
        final var s = job.selection(); final int zCount = s.lastSlice() - s.firstSlice() + 1;
        final int channels = s.channels().size(), depth = job.source().metadata().bitDepth();
        if (depth != 8 && depth != 16 && depth != 32) throw new IOException("Unsupported source pixel type");
        final String dtype = depth == 8 ? "|u1" : depth == 16 ? "<u2" : "<f4";
        try (var output = new BufferedOutputStream(Files.newOutputStream(path), 1024 * 1024)) {
            header(output, dtype, zCount == 1 ? new int[]{bounds.height(), bounds.width(), channels}
                    : new int[]{zCount, bounds.height(), bounds.width(), channels});
            final var row = ByteBuffer.allocate(Math.multiplyExact(Math.multiplyExact(bounds.width(), channels), depth / 8)).order(ByteOrder.LITTLE_ENDIAN);
            for (int z = s.firstSlice(); z <= s.lastSlice(); z++) {
                final List<Object> planes = new ArrayList<>();
                for (final var c : s.channels()) {
                    check(cancelled); final var block = reader.readPlane(c.sourceChannel(), z, s.frame(), bounds);
                    if (block.width() != bounds.width() || block.height() != bounds.height() || block.bitDepth() != depth)
                        throw new IOException("Source plane shape or pixel type changed");
                    // PixelBlock accessors intentionally clone. Obtain one copy per plane, not per pixel.
                    planes.add(block instanceof SourcePixelReader.ByteBlock b ? b.pixels()
                            : block instanceof SourcePixelReader.UnsignedShortBlock b ? b.pixels()
                            : ((SourcePixelReader.FloatBlock) block).pixels());
                }
                for (int y = 0; y < bounds.height(); y++) {
                    check(cancelled); row.clear();
                    for (int x = 0; x < bounds.width(); x++) for (final var plane : planes) {
                        final int i = y * bounds.width() + x;
                        if (plane instanceof byte[] b) row.put(b[i]);
                        else if (plane instanceof short[] b) row.putShort(b[i]);
                        else row.putInt(Float.floatToRawIntBits(((float[]) plane)[i]));
                    }
                    output.write(row.array());
                }
            }
        }
    }
    static void check(final BooleanSupplier cancelled) { if (cancelled.getAsBoolean()) throw new java.util.concurrent.CancellationException("Detection cancelled"); }
    private static void readFully(final FileChannel file, final ByteBuffer buffer) throws IOException {
        while (buffer.hasRemaining()) {
            if (file.read(buffer) < 0) throw new IOException("Truncated NPY file");
        }
    }
}
