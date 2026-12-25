package bloodle;

import java.io.*;
import java.nio.file.*;
import java.util.*;

/**
 * What each test class covered, for `--affected` with JaCoCo: the tests that do not run again keep their part, so that the
 * coverage data is that of all tests. Each part holds what JaCoCo recorded while that class ran, and is only ever used for a
 * test class that would do the same again.
 *
 * What happens once in a JVM (a static initializer, a Spring context that several classes share) is in the part of whoever came
 * first. When that one runs again and no longer does it, the others may have to: `missing` finds them, and they run as well. So
 * do those that may find what a test that runs left behind (a cache already filled), as they may then take another way.
 */
final class Covered {
    /** What no test class accounts for: between them, on threads of their own. What the JVM did as it closed down. Classes from jars. */
    private static final String LOOSE = "-loose", END = "-end", LIBRARY = "-library";

    record Key(String name, long id) implements Comparable<Key> {
        @Override public int compareTo(Key o) { int c = name.compareTo(o.name); return c != 0 ? c : Long.compare(id, o.id); }
    }
    record Session(String id, long from, long to) {}

    /** JaCoCo's data for a stretch of time: by class, how many probes it has and which were hit. */
    static final class Part {
        final Map<Key, BitSet> hits = new TreeMap<>();
        final Map<Key, Integer> sizes = new HashMap<>();
        final Map<String, Session> sessions = new TreeMap<>();

        void add(Key k, int size, BitSet bits) {
            Integer other = sizes.putIfAbsent(k, size);
            if (other != null && other != size) throw new IllegalStateException("two shapes of " + k.name);
            hits.computeIfAbsent(k, x -> new BitSet()).or(bits);
        }

        void add(Part p) {
            p.hits.forEach((k, b) -> add(k, p.sizes.get(k), b));
            p.sessions.values().forEach(this::add);
        }

        void add(Session s) { sessions.merge(s.id, s, (a, b) -> new Session(a.id, Math.min(a.from, b.from), Math.max(a.to, b.to))); }

        void read(DataInputStream in) throws IOException {
            for (int block; (block = in.read()) >= 0; ) {
                switch (block) {
                    case 0x01 -> { if (in.readChar() != 0xC0C0 || in.readChar() != 0x1007) throw new IOException("another format of coverage data"); }
                    case 0x10 -> add(new Session(in.readUTF(), in.readLong(), in.readLong()));
                    case 0x11 -> {
                        long id = in.readLong();
                        Key k = new Key(in.readUTF(), id);
                        int size = 0;
                        for (int shift = 0, b = 0x80; (b & 0x80) != 0; shift += 7) { b = in.readUnsignedByte(); size |= (b & 0x7F) << shift; }
                        add(k, size, BitSet.valueOf(in.readNBytes((size + 7) / 8)));
                    }
                    default -> throw new IOException("unknown block in coverage data");
                }
            }
        }

        void write(DataOutputStream out) throws IOException {
            out.writeByte(0x01);
            out.writeChar(0xC0C0);
            out.writeChar(0x1007);
            for (Session s : sessions.values()) { out.writeByte(0x10); out.writeUTF(s.id); out.writeLong(s.from); out.writeLong(s.to); }
            for (var e : hits.entrySet()) {
                int size = sizes.get(e.getKey());
                out.writeByte(0x11);
                out.writeLong(e.getKey().id);
                out.writeUTF(e.getKey().name);
                int left = size;
                for (; left > 0x7F; left >>>= 7) out.writeByte(0x80 | (left & 0x7F));
                out.writeByte(left);
                out.write(Arrays.copyOf(e.getValue().toByteArray(), (size + 7) / 8));
            }
        }
    }

    private static Part part(byte[] bytes) throws IOException {
        Part p = new Part();
        p.read(new DataInputStream(new ByteArrayInputStream(bytes)));
        return p;
    }

    private final Affected reach;
    private final Path store;
    /** The classes as they were when `parts` was made, and what each test class covered then. */
    private final Map<String, String> before = new HashMap<>();
    private final Map<String, Part> parts = new TreeMap<>();
    /** Where each test class could meet others then. */
    private final Map<String, Set<String>> met = new TreeMap<>();
    /** This run's, and the folder its JVM writes them to. */
    private final Map<String, Part> now = new TreeMap<>();
    /** Those of this run whose tests all were left out: they have met nobody's Spring context. */
    private final Set<String> idle = new HashSet<>();
    final Path folder;
    /** The line by which that JVM says that it waits for an answer. */
    final String ask = "bloodle-" + UUID.randomUUID() + "?";
    private boolean told, mixed;

    /** Takes the parts of the last run, if there are any. They are written again once this one is through. */
    Covered(Affected reach, Path store) throws IOException {
        this.reach = reach;
        this.store = store;
        folder = Files.createTempDirectory("bloodle");
        if (!Files.exists(store)) return;
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(store)))) {
            for (int n = in.readInt(); n > 0; n--) before.put(in.readUTF(), in.readUTF());
            for (int n = in.readInt(); n > 0; n--) {
                String name = in.readUTF(), places = in.readUTF();
                parts.put(name, part(in.readNBytes(in.readInt())));
                if (!name.startsWith("-")) met.put(name, new TreeSet<>(places.isEmpty() ? List.of() : List.of(places.split(" "))));
            }
        } catch (IOException e) {
            before.clear();
            parts.clear();
            met.clear();
        }
        Files.delete(store);
    }

    /** A class of the project that is as it was. */
    private boolean same(String name) { String h = reach.hash(name); return h != null && h.equals(before.get(name)); }

    /** Of the test classes that need not run, those whose part is known. None if code has changed that ran on nobody's account. */
    Set<String> kept(Set<String> settled) {
        Set<String> out = new TreeSet<>(settled);
        out.retainAll(parts.keySet());
        for (String n : List.of(LOOSE, END))
            for (Key k : parts.getOrDefault(n, new Part()).hits.keySet()) if (before.containsKey(k.name) && !same(k.name)) return new TreeSet<>();
        out.removeAll(meeting(out, false));
        return out;
    }

    /** Those of `kept` that the others, or one that meets them in turn, may have left something for. */
    private Set<String> meeting(Set<String> kept, boolean ran) {
        Deque<Set<String>> todo = new ArrayDeque<>();
        met.forEach((n, places) -> { if (!kept.contains(n)) { todo.add(places); if (!ran && reach.hash(n) != null) todo.add(Objects.requireNonNullElse(reach.meets(n, false, false), Set.of())); } });
        if (ran) for (String n : now.keySet()) if (!n.startsWith("-")) todo.add(reach.meets(n, true, idle.contains(n)));
        Set<String> left = new TreeSet<>(kept), out = new TreeSet<>();
        while (!todo.isEmpty()) {
            Set<String> places = todo.pop();
            for (var it = left.iterator(); !places.isEmpty() && it.hasNext(); ) {
                String k = it.next();
                if (!Affected.meet(places, met.get(k))) continue;
                it.remove();
                out.add(k);
                todo.add(met.get(k));
            }
        }
        return out;
    }

    /** Reads what the JVM has written so far. */
    private void hear() throws IOException {
        now.clear();
        idle.clear();
        told = mixed = false;
        Path index = folder.resolve("index");
        if (!Files.exists(index)) return;
        List<String> lines = Files.readAllLines(index);
        // Classes ran at the same time: what the data says, it says of all.
        mixed = lines.remove("mixed");
        for (String line : lines) {
            String[] is = line.split("\t", -1);
            String test = is[2].replace('.', '/');
            if (is[1].equals("idle")) idle.add(test);
            now.computeIfAbsent(test.isEmpty() ? LOOSE : test, k -> new Part()).add(part(Files.readAllBytes(folder.resolve(is[0]))));
        }
        told = !mixed;
    }

    /**
     * The test classes among `kept` that have to run after all: they can reach code that was covered, is as it was, and that
     * neither this run nor what the others keep covers now.
     */
    Set<String> missing(Set<String> kept) throws IOException {
        hear();
        if (!told || kept.isEmpty()) return Set.of();
        Set<String> out = meeting(kept, true), rest = new TreeSet<>(kept);
        rest.removeAll(out);
        out.addAll(missing(rest, Set.of(END)));
        return out;
    }

    private Set<String> missing(Set<String> kept, Set<String> later) {
        Part have = new Part();
        now.values().forEach(have::add);
        for (String k : kept) have.add(parts.get(k));
        Set<String> out = new TreeSet<>(), gone = new TreeSet<>();
        for (var e : parts.entrySet()) {
            if (kept.contains(e.getKey()) || later.contains(e.getKey()) || e.getKey().equals(LIBRARY)) continue;
            for (var hit : e.getValue().hits.entrySet()) {
                if (!same(hit.getKey().name)) continue;
                BitSet lost = (BitSet) hit.getValue().clone();
                lost.andNot(have.hits.getOrDefault(hit.getKey(), new BitSet()));
                if (lost.isEmpty()) continue;
                // Whoever did it, nobody knows.
                if (e.getKey().startsWith("-")) return new TreeSet<>(kept);
                gone.add(hit.getKey().name);
            }
        }
        for (String k : kept) {
            Set<String> to = gone.isEmpty() ? Set.of() : reach.reach(k);
            if (to == null || !Collections.disjoint(to, gone)) out.add(k);
        }
        return out;
    }

    /**
     * Writes the data of all tests to `to`, and each one's part for the next run. `end`: what the JVM wrote on exit. False if
     * that takes a run of all tests: something is no longer covered that only happened as the last JVM closed down, or test classes
     * now run at the same time.
     */
    boolean finish(Set<String> kept, Path end, Path to) throws IOException {
        hear();
        Part last = Files.exists(end) ? part(Files.readAllBytes(end)) : new Part();
        if (mixed && !kept.isEmpty()) return false;
        Map<String, Part> next = new TreeMap<>();
        Part all = new Part();
        if (told) {
            now.put(END, last);
            if (!kept.isEmpty() && !missing(kept, Set.of()).isEmpty()) return false;
            for (var e : now.entrySet()) {
                Set<String> mine = e.getKey().startsWith("-") ? null : reach.reach(e.getKey());
                for (var hit : e.getValue().hits.entrySet()) {
                    String c = hit.getKey().name, owner = reach.hash(c) == null ? LIBRARY : mine != null && !mine.contains(c) ? LOOSE : e.getKey();
                    next.computeIfAbsent(owner, k -> new Part()).add(hit.getKey(), e.getValue().sizes.get(hit.getKey()), hit.getValue());
                }
                // Also for one that covered nothing.
                Part own = next.computeIfAbsent(e.getKey(), k -> new Part());
                e.getValue().sessions.values().forEach(own::add);
            }
            for (String k : kept) next.put(k, parts.get(k));
            if (!kept.isEmpty() && parts.containsKey(LIBRARY)) {
                Part library = next.computeIfAbsent(LIBRARY, k -> new Part()), old = parts.get(LIBRARY);
                old.hits.forEach((k, b) -> { if (library.sizes.getOrDefault(k, old.sizes.get(k)).equals(old.sizes.get(k))) library.add(k, old.sizes.get(k), b); });
            }
            next.values().forEach(all::add);
        } else {
            // The JVM died, or its classes ran at the same time.
            for (Part p : now.values()) all.add(p);
            for (String k : kept) all.add(parts.get(k));
            all.add(last);
        }
        Files.createDirectories(to.getParent());
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(to)))) { all.write(out); }
        if (!told) return true;
        Files.createDirectories(store.getParent());
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(store)))) {
            Map<String, String> hashes = reach.hashes();
            out.writeInt(hashes.size());
            for (var e : hashes.entrySet()) { out.writeUTF(e.getKey()); out.writeUTF(e.getValue()); }
            out.writeInt(next.size());
            for (var e : next.entrySet()) {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                e.getValue().write(new DataOutputStream(bytes));
                out.writeUTF(e.getKey());
                out.writeUTF(e.getKey().startsWith("-") ? "" : String.join(" ", kept.contains(e.getKey()) ? met.get(e.getKey()) : reach.meets(e.getKey(), true, idle.contains(e.getKey()))));
                out.writeInt(bytes.size());
                bytes.writeTo(out);
            }
        }
        return true;
    }

    /** Tells the JVM that asked which other classes to run. */
    void answer(int nth, Set<String> tests) throws IOException {
        Path part = folder.resolve("part");
        Files.write(part, tests.stream().map(n -> n.replace('/', '.')).toList());
        Host.replace(part, folder.resolve("answer" + nth));
    }

    /** Whether the test classes could be told apart. If not, all of them run next time. */
    boolean told() { return told; }
}
