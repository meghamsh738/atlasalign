package org.atlasalign.plugin.analysis;

import java.io.IOException;
import java.io.PushbackReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/** Strict reader for ilastik's object-classification CSV export. */
public final class DetectionClassTable {
    public record Key(int time, long objectId) {
        public Key {
            if (time < 0 || objectId <= 0) throw new IllegalArgumentException("Invalid ilastik time/object identity");
        }
    }

    public record Prediction(Key key, String predictedClass, Map<String, Double> probabilities) {
        public Prediction {
            Objects.requireNonNull(key);
            if (Objects.requireNonNull(predictedClass).isBlank()) throw new IllegalArgumentException("Missing predicted class");
            final var scores = new TreeMap<String, Double>();
            probabilities.forEach((name, score) -> {
                if (name == null || name.isBlank() || score == null || !Double.isFinite(score) || score < 0 || score > 1)
                    throw new IllegalArgumentException("Invalid ilastik class probability");
                if (scores.put(name, score) != null) throw new IllegalArgumentException("Duplicate ilastik class probability");
            });
            if (scores.isEmpty()) throw new IllegalArgumentException("The ilastik class table has no probability columns");
            double sum = scores.values().stream().mapToDouble(Double::doubleValue).sum();
            if (Math.abs(sum - 1) > .03) throw new IllegalArgumentException("Ilastik class probabilities are not normalized");
            if (!scores.containsKey(predictedClass)) throw new IllegalArgumentException("Predicted class has no matching probability column");
            probabilities = Map.copyOf(scores);
        }
    }

    private static final long MAXIMUM_FILE_BYTES = 256L * 1024 * 1024;
    private static final int MAXIMUM_ROWS = 300_000;
    private static final int MAXIMUM_COLUMNS = 4096;
    private static final int MAXIMUM_FIELD_CHARACTERS = 1_000_000;

    private DetectionClassTable() { }

    public static List<Prediction> read(Path path) throws IOException {
        if (!Files.isRegularFile(path)) throw new IOException("Ilastik object class table is missing: " + path);
        if (Files.size(path) > MAXIMUM_FILE_BYTES) throw new IOException("Ilastik object class table exceeds 256 MiB");
        try (var reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            final var csv = new CsvReader(reader);
            final List<String> header = csv.next();
            if (header == null || header.isEmpty()) throw new IOException("Ilastik object class table is empty");
            final int timeColumn = column(header, "time", "timestep", "frame", "timepoint");
            final int idColumn = column(header, "objectid", "labelimageoid", "ilastikobjectid", "objectidentity");
            final int classColumn = column(header, "predictedclass");
            final var scoreColumns = new ArrayList<ScoreColumn>();
            for (int i = 0; i < header.size(); i++) {
                final String name = header.get(i).strip();
                final String normalized = normalize(name);
                if (normalized.startsWith("probabilityof") && name.length() > "Probability of".length()) {
                    final String category = name.substring(name.toLowerCase(Locale.ROOT).indexOf("of") + 2).strip();
                    if (category.isBlank()) throw new IOException("Ilastik class probability column has no class name");
                    scoreColumns.add(new ScoreColumn(i, category));
                }
            }
            if (scoreColumns.isEmpty()) throw new IOException("Ilastik table must include its `Probability of <class>` columns; configure those in ilastik's GUI export settings.");
            if (scoreColumns.stream().map(ScoreColumn::category).distinct().count() != scoreColumns.size())
                throw new IOException("Ilastik class table contains duplicate probability categories");

            final var rows = new TreeMap<Key, Prediction>(Comparator.comparingInt(Key::time).thenComparingLong(Key::objectId));
            List<String> row;
            while ((row = csv.next()) != null) {
                if (row.size() != header.size()) throw new IOException("Ilastik class table row " + csv.rowNumber() + " has the wrong number of columns");
                if (rows.size() >= MAXIMUM_ROWS) throw new IOException("Ilastik class table contains more than 300,000 objects");
                final int time = parseTime(row.get(timeColumn), csv.rowNumber());
                final long objectId = parseObjectId(row.get(idColumn), csv.rowNumber());
                final String predicted = row.get(classColumn).strip();
                final var scores = new LinkedHashMap<String, Double>();
                for (final var score : scoreColumns) scores.put(score.category(), parseProbability(row.get(score.column()), csv.rowNumber()));
                final Key key = new Key(time, objectId);
                final Prediction prediction;
                try { prediction = new Prediction(key, predicted, scores); }
                catch (IllegalArgumentException error) { throw new IOException("Invalid ilastik class table row " + csv.rowNumber() + ": " + error.getMessage(), error); }
                if (rows.put(key, prediction) != null) throw new IOException("Duplicate ilastik class table key (time=" + time + ", object=" + objectId + ")");
            }
            if (rows.isEmpty()) throw new IOException("Ilastik class table contains no object predictions");
            return List.copyOf(rows.values());
        }
    }

    /** Every exported class row must identify an object extracted from this exact prediction. */
    public static void requireMatchingObjectIdentities(List<Prediction> predictions,
            List<DetectionService.Instance> instances) throws IOException {
        final Set<Key> identities = new HashSet<>();
        for (final var instance : instances) identities.add(new Key(instance.time(), instance.id()));
        final var orphans = predictions.stream().map(Prediction::key).filter(key -> !identities.contains(key))
                .distinct().sorted(Comparator.comparingInt(Key::time).thenComparingLong(Key::objectId)).toList();
        if (orphans.isEmpty()) return;
        final String examples = orphans.stream().limit(5)
                .map(key -> "(time=" + key.time() + ", objectId=" + key.objectId() + ")")
                .collect(Collectors.joining(", "));
        final String remaining = orphans.size() > 5 ? " and " + (orphans.size() - 5) + " more" : "";
        throw new IOException("Object class table rejected: " + orphans.size()
                + " row(s) have no matching extracted object identity by (time, objectId): " + examples + remaining + ". "
                + "Raw pixel probabilities and detected identities remain available for manual review. "
                + "Configure ilastik's GUI object-table CSV export for this exact prediction input, then rerun to use category filtering.");
    }

    private record ScoreColumn(int column, String category) { }

    private static int column(List<String> header, String... aliases) throws IOException {
        final var accepted = java.util.Set.of(aliases);
        int result = -1;
        for (int i = 0; i < header.size(); i++) if (accepted.contains(normalize(header.get(i)))) {
            if (result >= 0) throw new IOException("Ilastik class table has more than one compatible column for " + String.join("/", aliases));
            result = i;
        }
        if (result < 0) throw new IOException("Ilastik class table is missing a required " + String.join("/", aliases) + " column");
        return result;
    }

    private static String normalize(String value) {
        final StringBuilder normalized = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            final char c = Character.toLowerCase(value.charAt(i));
            if (Character.isLetterOrDigit(c)) normalized.append(c);
        }
        return normalized.toString();
    }

    private static int parseTime(String value, long row) throws IOException {
        final long time = parseInteger(value, "time", row);
        if (time < 0 || time > Integer.MAX_VALUE) throw new IOException("Invalid ilastik time value in row " + row);
        return (int) time;
    }

    private static long parseObjectId(String value, long row) throws IOException {
        final long id = parseInteger(value, "object identity", row);
        if (id <= 0) throw new IOException("Object identities must be positive in ilastik table row " + row);
        return id;
    }

    private static long parseInteger(String value, String label, long row) throws IOException {
        try {
            final String trimmed = value.strip();
            if (trimmed.isEmpty()) throw new NumberFormatException("empty");
            return Long.parseLong(trimmed);
        } catch (NumberFormatException error) { throw new IOException("Invalid " + label + " in ilastik table row " + row, error); }
    }

    private static double parseProbability(String value, long row) throws IOException {
        try {
            final double probability = Double.parseDouble(value.strip());
            if (!Double.isFinite(probability) || probability < 0 || probability > 1)
                throw new NumberFormatException("out of range");
            return probability;
        } catch (NumberFormatException error) { throw new IOException("Invalid class probability in ilastik table row " + row, error); }
    }

    /** Handles quoted commas, quote escapes, CRLF, and quoted newlines without loading the whole table. */
    private static final class CsvReader {
        private final PushbackReader reader;
        private long rowNumber;

        CsvReader(Reader reader) { this.reader = new PushbackReader(reader, 1); }
        long rowNumber() { return rowNumber; }

        List<String> next() throws IOException {
            final List<String> fields = new ArrayList<>();
            final StringBuilder field = new StringBuilder();
            boolean quoted = false, closedQuote = false, consumed = false;
            int character;
            while ((character = reader.read()) >= 0) {
                consumed = true;
                final char c = (char) character;
                if (quoted) {
                    if (c == '"') {
                        final int next = reader.read();
                        if (next == '"') append(field, '"');
                        else { quoted = false; closedQuote = true; if (next >= 0) reader.unread(next); }
                    } else append(field, c);
                    continue;
                }
                if (closedQuote && c != ',' && c != '\n' && c != '\r' && !Character.isWhitespace(c))
                    throw new IOException("Unexpected text after a quoted field in ilastik class table row " + (rowNumber + 1));
                if (c == '"' && field.isEmpty() && !closedQuote) { quoted = true; continue; }
                if (c == ',') { fields.add(field.toString()); field.setLength(0); closedQuote = false; checkColumns(fields.size()); continue; }
                if (c == '\n') { fields.add(field.toString()); rowNumber++; checkColumns(fields.size()); return fields; }
                if (c == '\r') {
                    final int next = reader.read(); if (next >= 0 && next != '\n') reader.unread(next);
                    fields.add(field.toString()); rowNumber++; checkColumns(fields.size()); return fields;
                }
                if (!closedQuote || !Character.isWhitespace(c)) append(field, c);
            }
            if (quoted) throw new IOException("Unclosed quoted field in ilastik class table row " + (rowNumber + 1));
            if (!consumed && fields.isEmpty() && field.isEmpty()) return null;
            fields.add(field.toString()); rowNumber++; checkColumns(fields.size()); return fields;
        }

        private void append(StringBuilder field, char c) throws IOException {
            if (field.length() >= MAXIMUM_FIELD_CHARACTERS) throw new IOException("Ilastik class table field exceeds 1,000,000 characters");
            field.append(c);
        }

        private static void checkColumns(int count) throws IOException {
            if (count > MAXIMUM_COLUMNS) throw new IOException("Ilastik class table has more than 4,096 columns");
        }
    }
}
