package uk.ac.standrews.cs.cs3099.useri.risk.spectra;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Runs the Spectra planner (<code>runner-jar-with-dependencies.jar</code>) on a generated problem and parses the plan
 * it prints, e.g. <code>[(reinforce  c2)  (attack  c1 c4)  (attack_boosted  c2 c3)  ]</code>.
 *
 * <p>Spectra is slow (tens of seconds even for tiny problems), so every call has a hard timeout; on timeout or any
 * failure an empty / <code>null</code> result is returned and the caller is expected to fall back to something else.</p>
 *
 * <p>Configuration (system properties, all optional):</p>
 * <ul>
 *   <li><code>spectra.dir</code> - the Spectra checkout. Default: the nearest <code>spectra</code> directory above the
 *       working directory that contains <code>target/runner-jar-with-dependencies.jar</code>.</li>
 *   <li><code>spectra.java</code> - java executable to run Spectra with (needs Java 17). Default: the current JVM's.</li>
 *   <li><code>spectra.timeout</code> - milliseconds before giving up on a plan. Default 30 minutes.</li>
 * </ul>
 */
public class SpectraPlanner {

    /** One step of a plan: an action name and the country ids it was applied to. */
    public static final class Step {
        public final String action;
        public final List<Integer> countries;

        public Step(String action, List<Integer> countries) {
            this.action = action;
            this.countries = countries;
        }

        @Override
        public String toString() {
            return action + countries;
        }
    }

    private static final Pattern STEP = Pattern.compile("\\(\\s*([A-Za-z_][\\w-]*)((?:\\s+[A-Za-z_]\\w*)*)\\s*\\)");
    private static final Pattern PLAN_LINE = Pattern.compile("^\\s*\\[(.*)\\]\\s*$");

    /** Plans take 90-120 s in practice, and some are much slower; a plan is only abandoned after this long. */
    public static final long DEFAULT_TIMEOUT_MS = 30L * 60L * 1000L;

    private volatile String lastOutput;
    private volatile long lastDurationMs;

    private final File spectraDir;
    private final String javaExe;
    private final long timeoutMs;

    public SpectraPlanner() {
        this(findSpectraDir(), System.getProperty("spectra.java", defaultJava()),
                Long.getLong("spectra.timeout", DEFAULT_TIMEOUT_MS));
    }

    public SpectraPlanner(File spectraDir, String javaExe, long timeoutMs) {
        this.spectraDir = spectraDir;
        this.javaExe = javaExe;
        this.timeoutMs = timeoutMs;
    }

    /** @return true when the Spectra jar was found, i.e. {@link #plan} can work at all. */
    public boolean isAvailable() {
        return spectraDir != null && new File(spectraDir, "target/runner-jar-with-dependencies.jar").isFile();
    }

    /**
     * Plans the given problem.
     *
     * @param problemText contents of the <code>.clj</code> problem
     * @param tag         short unique name used for the temporary problem file
     * @return the steps of the plan (possibly empty if Spectra found no plan) or <code>null</code> on timeout/failure
     */
    public List<Step> plan(String problemText, String tag) {
        if (!isAvailable()) {
            log("[Spectra] spectra directory / runner jar not found, cannot plan");
            return null;
        }
        File problemDir = new File(spectraDir, "my_problems");
        problemDir.mkdirs();
        File problem = new File(problemDir, "generated_" + tag + ".clj");
        try {
            Writer w = new OutputStreamWriter(new FileOutputStream(problem), "UTF-8");
            try {
                w.write(problemText);
            } finally {
                w.close();
            }
        } catch (IOException e) {
            log("[Spectra] cannot write problem file: " + e);
            return null;
        }

        long start = System.currentTimeMillis();
        String output;
        try {
            output = run(problem);
        } finally {
            if (!Boolean.getBoolean("spectra.keep")) {
                problem.delete();
            }
        }
        long took = System.currentTimeMillis() - start;
        lastOutput = output;
        lastDurationMs = took;
        saveForLog(tag, problemText, output == null ? "(no output: timeout or failure)" : output);
        if (output == null) {
            log("[Spectra] no result after " + took + " ms (timeout " + timeoutMs + " ms)");
            return null;
        }
        List<Step> steps = parsePlan(output);
        log("[Spectra] " + (steps.isEmpty() ? "FAILED (no plan)" : "planned") + " in " + took + " ms: " + steps);
        return steps;
    }

    /** Raw text Spectra printed for the most recent {@link #plan} call (null on timeout/failure). */
    public String getLastOutput() {
        return lastOutput;
    }

    /** Wall-clock milliseconds the most recent {@link #plan} call took. */
    public long getLastDurationMs() {
        return lastDurationMs;
    }

    /** Keeps every problem and Spectra's raw answer under <code>spectra_logs/</code> in the working directory. */
    private void saveForLog(String tag, String problemText, String output) {
        File dir = new File("spectra_logs");
        dir.mkdirs();
        String base = new java.text.SimpleDateFormat("yyyyMMdd_HHmmss_SSS").format(new java.util.Date()) + "_" + tag;
        writeFile(new File(dir, base + ".clj"), problemText);
        writeFile(new File(dir, base + ".out"), output);
    }

    private static void writeFile(File file, String text) {
        try {
            Writer w = new OutputStreamWriter(new FileOutputStream(file), "UTF-8");
            try {
                w.write(text);
            } finally {
                w.close();
            }
        } catch (IOException ignored) {
        }
    }

    private String run(File problem) {
        ProcessBuilder pb = new ProcessBuilder(javaExe, "-jar", "target/runner-jar-with-dependencies.jar",
                "my_problems/" + problem.getName());
        pb.directory(spectraDir);   // SNARK is loaded relative to the working directory
        pb.redirectErrorStream(true);
        final Process process;
        try {
            process = pb.start();
        } catch (IOException e) {
            log("[Spectra] cannot start " + javaExe + ": " + e);
            return null;
        }

        final StringBuffer out = new StringBuffer();
        Thread reader = new Thread(new Runnable() {
            public void run() {
                try {
                    BufferedReader r = new BufferedReader(new InputStreamReader(process.getInputStream(), "UTF-8"));
                    String line;
                    while ((line = r.readLine()) != null) {
                        out.append(line).append('\n');
                    }
                } catch (IOException ignored) {
                }
            }
        });
        reader.setDaemon(true);
        reader.start();

        long deadline = System.currentTimeMillis() + timeoutMs;
        while (true) {
            try {
                process.exitValue();
                break;  // finished
            } catch (IllegalThreadStateException stillRunning) {
                if (System.currentTimeMillis() > deadline) {
                    process.destroy();
                    return null;
                }
                try {
                    Thread.sleep(100);
                } catch (InterruptedException e) {
                    process.destroy();
                    Thread.currentThread().interrupt();
                    return null;
                }
            }
        }
        try {
            reader.join(2000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return out.toString();
    }

    /** Parses the plan line (the first line shaped like <code>[ (...) (...) ]</code>) out of Spectra's output. */
    static List<Step> parsePlan(String output) {
        List<Step> steps = new ArrayList<Step>();
        for (String line : output.split("\\r?\\n")) {
            Matcher pl = PLAN_LINE.matcher(line);
            if (!pl.matches()) {
                continue;
            }
            Matcher m = STEP.matcher(pl.group(1));
            while (m.find()) {
                List<Integer> ids = new ArrayList<Integer>();
                for (String arg : m.group(2).trim().split("\\s+")) {
                    if (arg.length() > 1 && arg.charAt(0) == 'c' && Character.isDigit(arg.charAt(1))) {
                        ids.add(Integer.parseInt(arg.substring(1)));
                    }
                }
                steps.add(new Step(m.group(1), ids));
            }
            return steps;
        }
        return steps;
    }

    /** Console plus a file, because a launched server's redirected console streams can be empty. */
    public static void log(String message) {
        System.out.println(message);
        try {
            Writer w = new OutputStreamWriter(new FileOutputStream("spectra_ai.log", true), "UTF-8");
            try {
                w.write(new java.util.Date().toString() + "  " + message + "\n");
            } finally {
                w.close();
            }
        } catch (IOException ignored) {
        }
    }

    private static String defaultJava() {
        String exe = System.getProperty("os.name", "").toLowerCase().contains("win") ? "java.exe" : "java";
        return new File(new File(System.getProperty("java.home"), "bin"), exe).getPath();
    }

    private static File findSpectraDir() {
        String configured = System.getProperty("spectra.dir");
        if (configured != null) {
            return new File(configured);
        }
        File dir = new File(System.getProperty("user.dir")).getAbsoluteFile();
        while (dir != null) {
            File candidate = new File(dir, "spectra");
            if (new File(candidate, "target/runner-jar-with-dependencies.jar").isFile()) {
                return candidate;
            }
            dir = dir.getParentFile();
        }
        return null;
    }
}
