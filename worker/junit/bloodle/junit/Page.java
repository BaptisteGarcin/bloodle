package bloodle.junit;

import java.io.*;
import java.nio.file.*;
import java.util.*;

/** The HTML report: one page, with every class, its tests, traces and output. */
public final class Page {
    private static final String HEAD =
          "<!DOCTYPE html>\n"
          + "<html lang=\"en\"><head><meta charset=\"utf-8\"><title>Test results</title><style>\n"
          + "body{font:15px/1.5 system-ui,sans-serif;max-width:60rem;margin:2rem auto;padding:0 1rem;color:#1d2126;background:#fff}\n"
          + "h1{font-size:1.4rem;margin:0}summary{cursor:pointer;padding:.35rem 0;border-top:1px solid #dde1e6}summary span{float:right;color:#5c6670}\n"
          + "table{border-collapse:collapse;width:100%}td{padding:.15rem .5rem .15rem 0;vertical-align:top}td:last-child{text-align:right;color:#5c6670}\n"
          + "pre{background:#f4f6f8;padding:.7rem;overflow:auto;font-size:13px}.failed{color:#b3261e}.passed{color:#1b7a3d}.skipped{color:#7a5b00}\n"
          + "@media(prefers-color-scheme:dark){body{background:#16191d;color:#e3e7eb}pre{background:#20252b}summary{border-color:#343b43}.failed{color:#ff8a80}.passed{color:#7bd99a}.skipped{color:#e5c06b}}\n"
          + "</style></head><body>\n";

    static void write(Path dir, List<Suite> suites) throws IOException {
        Files.createDirectories(dir);
        int tests = 0, failed = 0, skipped = 0;
        double seconds = 0;
        for (Suite s : suites) {
            seconds += s.seconds;
            for (Row r : s.rows) { tests++; if (r.state.equals("failed")) failed++; if (r.state.equals("skipped")) skipped++; }
        }
        StringBuilder x = new StringBuilder(HEAD);
        x.append("<h1>Test results</h1>\n<p>").append(tests).append(" tests, <span class=\"").append(failed > 0 ? "failed" : "passed").append("\">").append(failed).append(" failed</span>, ")
            .append(skipped).append(" skipped, ").append(time(seconds)).append("</p>\n");
        List<Suite> order = new ArrayList<>(suites);
        order.sort(Comparator.comparing((Suite s) -> !broken(s)).thenComparing(Suite::name));
        for (Suite s : order) {
            x.append("<details").append(broken(s) ? " open" : "").append("><summary class=\"").append(broken(s) ? "failed" : "").append("\">").append(escape(s.name()))
                .append("<span>").append(s.rows.size()).append(" tests, ").append(time(s.seconds)).append("</span></summary>\n<table>");
            for (Row r : s.rows)
                x.append("<tr><td>").append(escape(r.name)).append("<td class=\"").append(r.state).append("\">").append(r.state).append("<td>").append(time(r.seconds)).append("</tr>\n");
            x.append("</table>\n");
            for (Row r : s.rows) if (!r.trace.isEmpty()) block(x, r.name, r.trace);
            if (!s.out.isEmpty()) block(x, "Standard output", s.out);
            if (!s.err.isEmpty()) block(x, "Standard error", s.err);
            x.append("</details>\n");
        }
        Files.write(dir.resolve("index.html"), x.append("</body></html>\n").toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static boolean broken(Suite s) { return s.rows.stream().anyMatch(r -> r.state.equals("failed")); }

    private static String time(double seconds) { return String.format(Locale.ROOT, "%.3f s", seconds); }

    private static void block(StringBuilder x, String title, String text) {
        x.append("<p>").append(escape(title)).append("</p><pre>").append(escape(text).replace("&#10;", "\n")).append("</pre>\n");
    }

    /** For the HTML report. */
    static final class Suite {
        final String name, out, err;
        final List<Row> rows;
        final double seconds;
        Suite(String name, List<Row> rows, double seconds, String out, String err) { this.name = name; this.rows = rows; this.seconds = seconds; this.out = out; this.err = err; }
        String name() { return name; }
    }
    static final class Row {
        final String name, state, trace;
        final double seconds;
        Row(String name, double seconds, String state, String trace) { this.name = name; this.seconds = seconds; this.state = state; this.trace = trace; }
    }

    static String escape(String s) {
        StringBuilder b = new StringBuilder();
        for (char c : s.toCharArray()) {
            switch (c) {
                case '&': b.append("&amp;"); break;
                case '<': b.append("&lt;"); break;
                case '>': b.append("&gt;"); break;
                case '"': b.append("&quot;"); break;
                case '\n': b.append("&#10;"); break;
                default: if (c >= 0x20 || c == '\t') b.append(c);
            }
        }
        return b.toString();
    }

    /** One of several JVMs that share the tests of a task: what it ran, for `merge`. */
    static void part(Path file, List<Suite> suites) throws IOException {
        try (DataOutputStream o = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(file)))) {
            o.writeInt(suites.size());
            for (Suite s : suites) {
                text(o, s.name); o.writeDouble(s.seconds); text(o, s.out); text(o, s.err);
                o.writeInt(s.rows.size());
                for (Row r : s.rows) { text(o, r.name); o.writeDouble(r.seconds); text(o, r.state); text(o, r.trace); }
            }
        }
    }

    public static void merge(Path dir, List<Path> parts) throws IOException {
        List<Suite> all = new ArrayList<>();
        for (Path file : parts) {
            // A JVM that died left none.
            if (!Files.exists(file) || Files.size(file) == 0) continue;
            try (DataInputStream i = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
                for (int n = i.readInt(); n > 0; n--) {
                    String name = text(i);
                    double seconds = i.readDouble();
                    String out = text(i), err = text(i);
                    List<Row> rows = new ArrayList<>();
                    for (int k = i.readInt(); k > 0; k--) rows.add(new Row(text(i), i.readDouble(), text(i), text(i)));
                    all.add(new Suite(name, rows, seconds, out, err));
                }
            }
        }
        write(dir, all);
    }

    private static void text(DataOutputStream o, String s) throws IOException {
        byte[] b = s.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        o.writeInt(b.length);
        o.write(b);
    }

    private static String text(DataInputStream i) throws IOException {
        byte[] b = new byte[i.readInt()];
        i.readFully(b);
        return new String(b, java.nio.charset.StandardCharsets.UTF_8);
    }
}
