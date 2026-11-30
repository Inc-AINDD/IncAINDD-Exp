package research.exactind;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.apache.commons.csv.*;

/** Input policy is an experiment convention, not a null semantics defined by the paper. */
public final class Input implements AutoCloseable {
    private final CSVParser parser;
    private final Iterator<CSVRecord> rows;
    public final List<String> header;
    private long record = 1;
    public Input(Path path, boolean backslashEscape) throws IOException {
        PushbackReader reader = new PushbackReader(Files.newBufferedReader(path, StandardCharsets.UTF_8), 1);
        int first = reader.read(); if (first != -1 && first != 0xfeff) reader.unread(first);
        CSVFormat format = CSVFormat.RFC4180.withIgnoreEmptyLines(false);
        if (backslashEscape) format = format.withEscape('\\');
        parser = new CSVParser(reader, format); rows = parser.iterator();
        if (!rows.hasNext()) { parser.close(); throw new IOException("Missing header: " + path); }
        header = list(rows.next());
        if (new HashSet<>(header).size() != header.size() || header.contains("")) {
            parser.close(); throw new IOException("Header names must be nonempty and unique: " + path);
        }
    }
    private static List<String> list(CSVRecord r) { List<String> v = new ArrayList<>(); r.forEach(v::add); return v; }
    public List<String> next() throws IOException {
        if (!rows.hasNext()) return null;
        List<String> r = list(rows.next()); record++;
        if (r.size() != header.size()) throw new IOException("CSV record " + record + ": expected " + header.size() + " columns, got " + r.size());
        return r;
    }
    @Override public void close() throws IOException { parser.close(); }
}
