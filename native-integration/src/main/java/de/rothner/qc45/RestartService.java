package de.rothner.qc45;

import java.io.*;
import java.nio.charset.Charset;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;

/** Local-only mailbox. The Pi uses the station's existing authenticated SSH connection. */
final class RestartService extends Thread {
    static final Path DIRECTORY = Paths.get("/home/mobie/evcsd/.qc45-restart");
    static final File CCS_HELPER = new File("/usr/local/sbin/qc45-restart-ccs");
    private static final Charset ASCII = Charset.forName("US-ASCII");
    private final Path directory;
    private final RestartGuard guard;
    private volatile boolean running = true;

    RestartService(RestartGuard guard, Path directory) {
        super("QC45-Restart");
        this.guard = guard;
        this.directory = directory;
        setDaemon(true);
    }

    void shutdown() {
        guard.shutdown();
        running = false;
        interrupt();
    }

    private void publish(String file, String text) throws IOException {
        Path tmp = Files.createTempFile(directory, ".tmp", null);
        try {
            Files.write(tmp, (text + "\n").getBytes(ASCII));
            Files.move(tmp, directory.resolve(file), StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(tmp); }
    }

    void poll() throws IOException {
        Path request = directory.resolve("request");
        Path claimed = directory.resolve("claimed");
        if (Files.exists(request, LinkOption.NOFOLLOW_LINKS)) {
            Files.move(request, claimed, StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING);
            try {
                if (!Files.isRegularFile(claimed, LinkOption.NOFOLLOW_LINKS) || Files.size(claimed) > 90) return;
                String line = new String(Files.readAllBytes(claimed), ASCII).trim();
                if (!line.matches("(STATION|CCS) [a-f0-9]{32} [a-f0-9]{32}")) return;
                String[] parts = line.split(" ");
                long age = System.currentTimeMillis() - Files.getLastModifiedTime(claimed).toMillis();
                boolean ok = age >= 0 && age < 3000 && guard.request(
                    RestartGuard.Target.valueOf(parts[0]), parts[1], null);
                publish("result", parts[2] + (ok ? " SENT" : " REJECTED"));
            } finally { Files.deleteIfExists(claimed); }
        }
        String epoch = guard.ready();
        Path ready = directory.resolve("ready");
        if (epoch == null) Files.deleteIfExists(ready);
        else if (!Files.exists(ready) || !epoch.equals(new String(Files.readAllBytes(ready), ASCII).trim()))
            publish("ready", epoch);
    }

    public void run() {
        boolean initialized = false, warned = false;
        while (running) {
            try {
                guard.sample();
                if (!initialized) {
                    if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS))
                        Files.createDirectory(directory, PosixFilePermissions.asFileAttribute(
                            PosixFilePermissions.fromString("rwx------")));
                    if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)
                            || !Files.getPosixFilePermissions(directory).equals(
                                PosixFilePermissions.fromString("rwx------")))
                        throw new IOException("Unsafe restart directory");
                    Files.deleteIfExists(directory.resolve("ready"));
                    Files.deleteIfExists(directory.resolve("request"));
                    initialized = true;
                }
                poll();
                warned = false;
            } catch (Exception ex) {
                if (!warned) System.err.println("[QC45] restart mailbox unavailable: " + ex);
                warned = true;
            }
            try { Thread.sleep(500); } catch (InterruptedException stopped) { break; }
        }
    }

    static final class SystemCommand implements RestartGuard.Command {
        private Process child;

        public void prepare(RestartGuard.Target target) throws Exception {
            if (target == RestartGuard.Target.STATION) return;
            if (!CCS_HELPER.canExecute()) throw new IOException("Missing CCS helper");
            // Establish the SSH session before the final idle check. The CCS
            // side must time out unless it receives the explicit commit line.
            child = new ProcessBuilder("sudo", "-n", CCS_HELPER.getPath()).start();
            InputStream in = child.getInputStream();
            long start = System.nanoTime();
            for (byte b : "READY\n".getBytes(ASCII)) {
                while (in.available() == 0) {
                    if (System.nanoTime() - start > 3500000000L) throw new IOException("CCS timeout");
                    Thread.sleep(20);
                }
                if (in.read() != b) throw new IOException("CCS handshake failed");
            }
        }

        public void execute(RestartGuard.Target target) throws Exception {
            if (target == RestartGuard.Target.STATION)
                child = new ProcessBuilder("sudo", "-n", "/sbin/reboot").start();
            else {
                child.getOutputStream().write("COMMIT\n".getBytes(ASCII));
                child.getOutputStream().flush();
            }
            long start = System.nanoTime();
            for (;;) {
                try {
                    if (child.exitValue() != 0) throw new IOException("Restart unconfirmed");
                    return;
                } catch (IllegalThreadStateException busy) {
                    if (System.nanoTime() - start > 5000000000L) throw new IOException("Restart timeout");
                    Thread.sleep(50);
                }
            }
        }

        public void close() {
            if (child == null) return;
            try { child.getOutputStream().close(); } catch (IOException ignored) {}
            child.destroy();
            child = null;
        }
    }
}
