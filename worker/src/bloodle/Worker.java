package bloodle;

import java.io.*;
import java.lang.management.ManagementFactory;
import java.net.*;
import java.nio.channels.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;

/** The warm JVM: listens on a private Unix socket, or on a port of this machine where there is none, and runs compilers and tests for the Blood engine. */
public final class Worker {
    private static final Map<String, BiFunction<Map<String, List<String>>, Consumer<String>, String>> KOTLIN = new ConcurrentHashMap<>();
    private static Path driverJar;

    /** After this long without a build, memory goes back to the system. */
    private static final long QUIET = 8000;

    /** After this long, JVMs kept ready for tests go too. */
    private static final long REST = 600_000;

    /** The compiler leaves a gigabyte of garbage and needs 40 MB of it. Its compiled code stays, so the next build is as fast. */
    private static void tidy() {
        var vm = ManagementFactory.getPlatformMXBean(com.sun.management.HotSpotDiagnosticMXBean.class);
        try {
            vm.setVMOption("MinHeapFreeRatio", "10");
            vm.setVMOption("MaxHeapFreeRatio", "20");
            System.gc();
            // During a build, a heap that shrinks only has to grow again.
            vm.setVMOption("MaxHeapFreeRatio", "100");
            vm.setVMOption("MinHeapFreeRatio", "40");
        } catch (IllegalArgumentException e) {
            System.err.println("heap: " + e.getMessage());
        }
    }

    public static void main(String[] args) throws Exception {
        Runtime.getRuntime().addShutdownHook(new Thread(Loader::linkAll));
        Path socket = Path.of(args[0]);
        driverJar = Path.of(args[1]);
        Tests.home(socket.getParent().getParent());
        Prime.home(socket.getParent().getParent());
        long idleMillis = Long.parseLong(args[2]) * 1000;
        Host.home(socket.getParent().getParent());
        Host.ownFolder(socket.getParent());
        Files.deleteIfExists(socket);
        boolean port = socket.toString().endsWith(".port");
        AtomicLong lastUse = LAST_USE;
        AtomicInteger busy = BUSY;
        lastUse.set(System.currentTimeMillis());
        ServerSocketChannel server;
        String greeting = secret(), key = secret();
        if (port) {
            server = ServerSocketChannel.open(StandardProtocolFamily.INET);
            server.bind(new InetSocketAddress(InetAddress.getByAddress(new byte[] {127, 0, 0, 1}), 0));
            DOOR = ((InetSocketAddress) server.getLocalAddress()).getPort() + " " + greeting + " " + key;
            Host.writeSecret(socket, DOOR);
        } else {
            server = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
            server.bind(UnixDomainSocketAddress.of(socket));
            Files.setPosixFilePermissions(socket, PosixFilePermissions.fromString("rw-------"));
        }
        Thread reaper = new Thread(() -> {
            long tidied = lastUse.get();
            boolean resting = false;
            while (true) {
                try { Thread.sleep(Math.min(idleMillis, 1000)); } catch (InterruptedException e) { return; }
                long used = lastUse.get();
                if (busy.get() == 0 && !Prime.running() && used != tidied && System.currentTimeMillis() - used > QUIET) {
                    tidied = used;
                    tidy();
                }
                if (busy.get() == 0 && !resting && System.currentTimeMillis() - used > REST) { resting = true; Tests.rest(); Detekt.rest(); Kc.rest(); }
                if (System.currentTimeMillis() - used < REST) resting = false;
                if (busy.get() == 0) Kept.expire();
                // Those held longer end when their time is up.
                if (busy.get() == 0 && resting) Tests.expire();
                if (busy.get() == 0 && System.currentTimeMillis() - lastUse.get() > idleMillis && !Tests.holding() && !Prime.running()) {
                    try { leave(socket); } catch (IOException ignored) { }
                    System.exit(0);
                }
            }
        });
        reaper.setDaemon(true);
        reaper.start();
        ExecutorService pool = Executors.newCachedThreadPool();
        while (true) {
            SocketChannel client = server.accept();
            busy.incrementAndGet();
            pool.execute(() -> {
                try (client) {
                    if (!port || known(client, greeting, key)) serve(client, socket);
                } catch (IOException e) {
                    System.err.println("client: " + e);
                } finally {
                    lastUse.set(System.currentTimeMillis());
                    if (busy.decrementAndGet() == 0) Tests.refill();
                }
            });
        }
    }

    /** What the port file says, when there is one. */
    private static String DOOR;

    private static String secret() {
        byte[] b = new byte[32];
        new SecureRandom().nextBytes(b);
        return HexFormat.of().formatHex(b);
    }

    /** Another worker may have written the port file since. */
    private static void leave(Path socket) throws IOException {
        if (DOOR == null || (Files.exists(socket) && Files.readString(socket).equals(DOOR))) Files.deleteIfExists(socket);
    }

    /** Anyone on this machine may reach the port. This says who we are, and only goes on with someone who has read the file. */
    static boolean known(SocketChannel client, String greeting, String key) throws IOException {
        client.setOption(StandardSocketOptions.TCP_NODELAY, true);
        var hello = java.nio.ByteBuffer.wrap((greeting + "\n").getBytes(StandardCharsets.US_ASCII));
        while (hello.hasRemaining()) client.write(hello);
        var answer = java.nio.ByteBuffer.allocate(key.length() + 1);
        // A stranger that says nothing goes in the end.
        Thread bored = new Thread(() -> { try { Thread.sleep(10_000); client.close(); } catch (InterruptedException | IOException e) { /* answered */ } });
        bored.setDaemon(true);
        bored.start();
        try {
            while (answer.hasRemaining()) if (client.read(answer) < 0) return false;
        } finally {
            bored.interrupt();
        }
        return java.security.MessageDigest.isEqual(answer.array(), (key + "\n").getBytes(StandardCharsets.US_ASCII));
    }

    /** Requests on one connection run in parallel; each reply carries the id of its request. */
    private static void serve(SocketChannel client, Path socket) throws IOException {
        BufferedReader in = new BufferedReader(Channels.newReader(client, StandardCharsets.UTF_8));
        // A channel's writer and reader share one lock, so replies go through a second view of the channel.
        ExecutorService jobs = Executors.newFixedThreadPool(Math.max(2, Runtime.getRuntime().availableProcessors()));
        Object lock = new Object();
        try {
            for (Request req; (req = Request.read(in)) != null; ) {
                Request r = req;
                if (r.get("cmd").equals("stop")) {
                    leave(socket);
                    System.exit(0);
                }
                jobs.execute(() -> {
                    byte[] reply = answer(r).getBytes(StandardCharsets.UTF_8);
                    try {
                        synchronized (lock) {
                            var buf = java.nio.ByteBuffer.wrap(reply);
                            while (buf.hasRemaining()) client.write(buf);
                        }
                    } catch (IOException e) {
                        System.err.println("reply: " + e);
                    }
                });
            }
        } finally {
            jobs.shutdown();
        }
    }

    private static String answer(Request req) {
        StringBuffer log = new StringBuffer();
        Consumer<String> sink = s -> s.lines().forEach(l -> log.append("log\t").append(l).append('\n'));
        String result;
        try {
            result = handle(req, sink);
        } catch (Throwable t) {
            StringWriter trace = new StringWriter();
            t.printStackTrace(new PrintWriter(trace));
            sink.accept(trace.toString());
            result = "error";
        }
        return "id\t" + req.get("id", "0") + "\n" + log + "done\t" + result + "\n";
    }

    private static String handle(Request req, Consumer<String> log) throws Exception {
        return switch (req.get("cmd")) {
            case "ping", "stop" -> "ok";
            case "javac" -> {
                JavaCompiler compiled = new JavaCompiler(req, log);
                yield compiled.run() && Weave.run(req, log) ? snapshot(req, log, compiled) : "failed";
            }
            case "kotlinc" -> kotlinc(req, log);
            case "snapshot" -> {
                // A Java compile Gradle did: its classes say what the next one here needs.
                if (!req.all("state").isEmpty()) new JavaCompiler(req, log).adopt();
                yield snapshot(req, log);
            }
            case "groovy" -> Groovy.run(req, log) ? snapshot(req, log) : "failed";
            case "test" -> Tests.run(req, log);
            case "expect" -> Tests.expect(req);
            case "early" -> Tests.early(req);
            case "ksp" -> Ksp.run(req, log);
            case "kspwarm" -> { aside(() -> Ksp.warm(req)); yield "ok"; }
            case "kapt" -> Kapt.run(req, log).equals("ok") ? snapshot(req, log) : "failed";
            case "kaptdone" -> { Kapt.done(req); yield snapshot(req, log); }
            case "coverage" -> Coverage.run(req, log);
            case "detekt" -> Detekt.run(req, log);
            case "aot" -> Aot.run(req, log);
            case "ktlint" -> Ktlint.run(req, log);
            case "ktlintreport" -> Ktlint.report(req, log);
            case "adopt" -> { if (!Prime.later(req)) warm(req); yield snapshot(req, log); }
            case "gradle" -> { try { yield GradleTasks.run(req, log); } finally { ENDED.add(req.get("run", "")); } }
            case "await" -> await(req);
            case "wake" -> { aside(() -> GradleTasks.wake(req)); yield "ok"; }
            case "archive" -> Archives.later(req);
            case "mainclass" -> mainClass(req, log);
            default -> throw new IllegalArgumentException("unknown command " + req.get("cmd"));
        };
    }

    /** Gradle runs that ended, and that someone may still be waiting for. */
    private static final Set<String> ENDED = ConcurrentHashMap.newKeySet();

    /** Waits for one of these files, or for a Gradle run to end. */
    private static String await(Request req) throws InterruptedException {
        for (String run = req.get("run"); !ENDED.contains(run); Thread.sleep(2))
            for (File f : req.files("file")) if (f.exists()) return "ok";
        return "over";
    }

    private static final AtomicLong LAST_USE = new AtomicLong();
    private static final AtomicInteger BUSY = new AtomicInteger();

    static boolean building() { return BUSY.get() > 0; }

    static void used() { LAST_USE.set(System.currentTimeMillis()); }

    /** Runs something nobody waits for. It counts as work: memory is only given back once it is over. */
    static void aside(Runnable work) {
        BUSY.incrementAndGet();
        Thread t = new Thread(() -> {
            try { work.run(); } finally { LAST_USE.set(System.currentTimeMillis()); if (BUSY.decrementAndGet() == 0) Tests.refill(); }
        }, "aside");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }

    /** Kotlin compilers that have compiled something, and so are fast. */
    private static final Set<String> WARM = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** After a build Gradle did, compiles one module for nothing where no caches can be kept, so that the first edit meets a warm compiler. */
    private static void warm(Request req) {
        if (!WARM.add(String.join("\n", req.all("compiler")))) return;
        aside(() -> {
            Path dir = null;
            try {
                dir = Files.createTempDirectory("bloodle-warm");
                List<String> options = new ArrayList<>(req.all("option"));
                String out = dir.resolve("out").toString();
                options.set(options.indexOf("-d") + 1, out);
                Files.createDirectories(Path.of(out));
                if (!Kc.warm(req, out)) kotlin(req, l -> { }, "kotlinc", Map.of("option", options, "out", List.of(out), "cache", List.of(dir.resolve("own/cache").toString()), "full", List.of("true")));
            } catch (Exception | LinkageError e) {
                // Only a head start.
            } finally {
                try { if (dir != null) JavaCompiler.deleteTree(dir); } catch (IOException e) { /* a temporary folder */ }
            }
        });
    }

    private static String kotlinc(Request req, Consumer<String> log) throws IOException {
        Prime.claim(req);
        String why = Kc.compile(req, log);
        if (why == null) return Weave.run(req, log) ? kcSnapshot(req) : "failed";
        if (!kotlin(req, log, "kotlinc").equals("ok") || !Weave.run(req, log)) return "failed";
        if (!why.isEmpty()) log.accept("w: kc left this to the official compiler: " + why);
        return snapshot(req, log);
    }

    /** Writes a lightweight ClassInfo ABI marker when kc compiles, avoiding loading kotlin-compiler-embeddable.jar. */
    private static String kcSnapshot(Request req) throws IOException {
        if (req.all("to").isEmpty()) return "ok";
        List<File> dirs = req.files("input");
        Path to = Path.of(req.get("to"));
        Files.createDirectories(to.getParent());
        Files.writeString(to, "KC\n" + dirs.get(0).getPath() + "\n" + abi(dirs));
        return "ok";
    }

    /** Replaces any kcSnapshot marker with a real Kotlin classpath snapshot before the official compiler reads it. */
    private static void materializeSnapshots(Request req, Consumer<String> log) throws IOException {
        for (String s : req.all("snapshot")) {
            Path p = Path.of(s);
            if (!Files.isRegularFile(p) || Files.size(p) > 4096) continue;
            byte[] bytes = Files.readAllBytes(p);
            if (bytes.length < 3 || bytes[0] != 'K' || bytes[1] != 'C' || bytes[2] != '\n') continue;
            String text = new String(bytes, StandardCharsets.UTF_8);
            String[] lines = text.split("\n", 3);
            if (lines.length < 2) continue;
            kotlin(req, log, "snapshot", Map.of("input", List.of(lines[1]), "to", List.of(s)));
        }
    }

    /** Each Kotlin version gets its own class loader, so projects on different versions can share a worker. */
    @SuppressWarnings("unchecked")
    private static String kotlin(Request req, Consumer<String> log, String cmd) {
        if (cmd.equals("kotlinc")) WARM.add(String.join("\n", req.all("compiler")));
        return kotlin(req, log, cmd, Map.of());
    }

    static String kotlin(Request req, Consumer<String> log, String cmd, Map<String, List<String>> instead) {
        List<String> impl = req.all("compiler");
        var driver = KOTLIN.computeIfAbsent(String.join("\n", impl), k -> {
            try {
                List<URL> urls = new ArrayList<>();
                urls.add(driverJar.toUri().toURL());
                for (String p : impl) urls.add(Path.of(p).toUri().toURL());
                ClassLoader loader = new Loader(urls.toArray(URL[]::new), ClassLoader.getPlatformClassLoader());
                return (BiFunction<Map<String, List<String>>, Consumer<String>, String>)
                    loader.loadClass("bloodle.kotlin.Driver").getConstructor().newInstance();
            } catch (Exception e) {
                throw new IllegalStateException("cannot load the Kotlin compiler", e);
            }
        });
        Map<String, List<String>> fields = new HashMap<>();
        fields.put("cmd", List.of(cmd));
        for (String key : List.of("source", "changed", "removed", "option", "out", "cache", "root", "snapshot", "full", "input", "to"))
            fields.put(key, req.all(key));
        fields.putAll(instead);
        if (cmd.equals("kotlinc")) {
            try {
                materializeSnapshots(req, log);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return driver.apply(fields, log);
    }

    /** Finds the class Spring Boot starts, by its plugin's rule: the annotated one, else the only one. */
    private static String mainClass(Request req, Consumer<String> log) throws IOException {
        Set<String> all = new TreeSet<>(), annotated = new TreeSet<>();
        for (File dir : req.files("dir")) {
            if (!dir.isDirectory()) continue;
            try (var walk = Files.walk(dir.toPath())) {
                for (Path p : (Iterable<Path>) walk.filter(f -> f.toString().endsWith(".class"))::iterator) {
                    ClassInfo c = ClassInfo.read(Files.readAllBytes(p));
                    if (c.main) (c.springApp ? annotated : all).add(c.name.replace('/', '.'));
                }
            }
        }
        Set<String> found = annotated.isEmpty() ? all : annotated;
        if (found.size() != 1) {
            log.accept(found.isEmpty() ? "Main class name has not been configured and it could not be resolved from classpath"
                : "Unable to find a single main class from the following candidates " + found);
            return "failed";
        }
        Path to = Path.of(req.get("to"));
        Files.createDirectories(to.getParent());
        Files.writeString(to, found.iterator().next());
        return "ok";
    }

    /** Writes the ABI file of `input` to `to`; downstream modules recompile only when it changes. */
    private static String snapshot(Request req, Consumer<String> log) throws IOException { return snapshot(req, log, null); }

    private static String snapshot(Request req, Consumer<String> log, JavaCompiler compiled) throws IOException {
        if (req.all("to").isEmpty()) return "ok";
        if (!req.all("compiler").isEmpty()) return kotlin(req, log, "snapshot");
        Path to = Path.of(req.get("to"));
        Files.createDirectories(to.getParent());
        String known = compiled == null ? null : compiled.abi();
        Files.writeString(to, known != null ? known : abi(req.files("input")));
        return "ok";
    }

    private static String abi(List<File> dirs) throws IOException {
        List<String> parts = new ArrayList<>();
        for (File dir : dirs) {
            if (!dir.isDirectory()) continue;
            try (var walk = Files.walk(dir.toPath())) {
                for (Path p : (Iterable<Path>) walk::iterator) {
                    if (!p.toString().endsWith(".class")) continue;
                    ClassInfo c = ClassInfo.read(Files.readAllBytes(p));
                    parts.add(c.name + " " + c.abi);
                }
            }
        }
        return abiHash(parts);
    }

    /** The ABI hash that goes into a snapshot file: every class as `name abi`, in order. */
    static String abiHash(List<String> parts) {
        Collections.sort(parts);
        return Hash.of(String.join("\n", parts));
    }
}
