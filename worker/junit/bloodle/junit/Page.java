package bloodle.junit;

import java.io.*;
import java.nio.file.*;
import java.util.*;

/** The reports: an XML file for each class, and one HTML page with every class, its tests, traces and output. */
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

    public static void write(Path dir, List<Suite> suites) throws IOException {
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

    public static final class Suite {
        final String name, out, err;
        final List<Row> rows;
        final double seconds;
        Suite(String name, List<Row> rows, String out, String err) { this.name = name; this.rows = rows; this.seconds = rows.stream().mapToDouble(r -> r.seconds).sum(); this.out = out; this.err = err; }
        String name() { return name; }
        public long count(String state) { return rows.stream().filter(r -> r.state.equals(state)).count(); }
        /** Names of the tests that failed, for another try. */
        public List<String> failed() { List<String> ids = new ArrayList<>(); for (Row r : rows) if (r.state.equals("failed")) ids.add(r.id); return ids; }
    }
    /** One test. `state`: passed, failed or skipped. `id`: names it for another try. */
    static final class Row {
        final String name, state, trace, message, error, id;
        final double seconds;
        Row(String name, double seconds, String state, String trace, String message, String error, String id) {
            this.name = name; this.seconds = seconds; this.state = state; this.trace = trace; this.message = message; this.error = error; this.id = id;
        }
    }

    static String escape(String s) {
        StringBuilder b = new StringBuilder();
        for (char c : legal(s).toCharArray()) {
            switch (c) {
                case '&': b.append("&amp;"); break;
                case '<': b.append("&lt;"); break;
                case '>': b.append("&gt;"); break;
                case '"': b.append("&quot;"); break;
                case '\n': case '\r': case '\t': b.append("&#").append((int) c).append(';'); break;
                default: b.append(c);
            }
        }
        return b.toString();
    }

    /** One of several JVMs that share the tests of a task: what it ran, for `merge`. */
    static void part(Path file, List<Suite> suites) throws IOException {
        try (DataOutputStream o = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(file)))) {
            o.writeInt(suites.size());
            for (Suite s : suites) {
                text(o, s.name); text(o, s.out); text(o, s.err);
                o.writeInt(s.rows.size());
                for (Row r : s.rows) { text(o, r.name); o.writeDouble(r.seconds); for (String t : new String[] {r.state, r.trace, r.message, r.error, r.id}) text(o, t); }
            }
        }
    }

    /** What several JVMs ran. A class that more than one had, as when a test is tried again, is one suite with all of it. */
    public static List<Suite> read(List<Path> parts) throws IOException {
        Map<String, Suite> all = new TreeMap<>();
        for (Path file : parts) {
            // A JVM that died left none.
            if (!Files.exists(file) || Files.size(file) == 0) continue;
            try (DataInputStream i = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
                for (int n = i.readInt(); n > 0; n--) {
                    String name = text(i), out = text(i), err = text(i);
                    List<Row> rows = new ArrayList<>();
                    for (int k = i.readInt(); k > 0; k--) rows.add(new Row(text(i), i.readDouble(), text(i), text(i), text(i), text(i), text(i)));
                    all.merge(name, new Suite(name, rows, out, err), (a, b) -> {
                        List<Row> both = new ArrayList<>(a.rows);
                        both.addAll(b.rows);
                        return new Suite(name, both, a.out + b.out, a.err + b.err);
                    });
                }
            }
        }
        return new ArrayList<>(all.values());
    }

    public static void xml(Path dir, List<Suite> suites) throws IOException {
        String host = java.net.InetAddress.getLoopbackAddress().getHostName();
        String now = java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString().replace("Z", "");
        for (Suite s : suites) {
            StringBuilder x = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
            x.append(String.format(Locale.ROOT, "<testsuite name=\"%s\" tests=\"%d\" skipped=\"%d\" failures=\"%d\" errors=\"0\" timestamp=\"%s\" hostname=\"%s\" time=\"%.3f\">\n",
                escape(s.name), s.rows.size(), s.count("skipped"), s.count("failed"), now, host, s.seconds));
            x.append("  <properties/>\n");
            for (Row r : s.rows) {
                x.append(String.format(Locale.ROOT, "  <testcase name=\"%s\" classname=\"%s\" time=\"%.3f\"", escape(r.name), escape(s.name), r.seconds));
                if (r.state.equals("skipped")) x.append(">\n    <skipped/>\n  </testcase>\n");
                else if (r.state.equals("failed")) x.append(">\n    <failure message=\"").append(escape(r.message)).append("\" type=\"").append(escape(r.error))
                    .append("\">").append(escape(r.trace)).append("</failure>\n  </testcase>\n");
                else x.append("/>\n");
            }
            x.append("  <system-out><![CDATA[").append(cdata(s.out)).append("]]></system-out>\n  <system-err><![CDATA[").append(cdata(s.err)).append("]]></system-err>\n");
            Files.write(dir.resolve("TEST-" + s.name + ".xml"), x.append("</testsuite>\n").toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
    }

    /** Characters XML does not allow become `?`, as in Gradle's files. */
    private static String legal(CharSequence s) {
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean pair = Character.isHighSurrogate(c) && i + 1 < s.length() && Character.isLowSurrogate(s.charAt(i + 1));
            if (pair) b.append(c).append(s.charAt(++i));
            else b.append(c == '\n' || c == '\r' || c == '\t' || (c >= 0x20 && !Character.isSurrogate(c) && c < 0xFFFE) ? c : '?');
        }
        return b.toString();
    }

    private static String cdata(CharSequence s) { return legal(s).replace("]]>", "]]]]><![CDATA[>"); }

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
