package rwtas.core;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Lightweight, dependency-free logger writing to stdout and an optional workspace log file.
 * Never writes anything inside the Steam game directory unless explicitly directed by the user.
 */
public final class TasLogger {

    private static final Object LOCK = new Object();
    private static BufferedWriter fileWriter;

    private TasLogger() {
    }

    public static void initFile(String logFilePath) {
        if (logFilePath == null || logFilePath.trim().isEmpty()) {
            return;
        }
        synchronized (LOCK) {
            closeQuietly();
            try {
                File f = new File(logFilePath).getAbsoluteFile();
                if (isInsideReadOnlyGameInstallDir(f)) {
                    System.err.println("[RW-TAS] REFUSED to open log file inside Rusted Warfare install directory: "
                            + f.getAbsolutePath() + " (logging to stdout/stderr only).");
                    return;
                }
                File parent = f.getParentFile();
                if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.isDirectory()) {
                    System.err.println("[RW-TAS] Failed to create log parent directory: " + parent.getAbsolutePath());
                }
                fileWriter = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(f, false), StandardCharsets.UTF_8));
                info("RW-TAS log file opened: " + f.getAbsolutePath());
            } catch (IOException e) {
                System.err.println("[RW-TAS] Failed to open log file " + logFilePath + ": " + e.getMessage());
            }
        }
    }

    /** Hard boundary guard: never allow TasLogger or config writers into a Steam / game-lib.jar install directory. */
    public static boolean isInsideReadOnlyGameInstallDir(File target) {
        if (target == null) {
            return false;
        }
        String norm;
        try {
            norm = target.getCanonicalPath().replace('\\', '/').toLowerCase(java.util.Locale.ROOT);
        } catch (IOException e) {
            norm = target.getAbsolutePath().replace('\\', '/').toLowerCase(java.util.Locale.ROOT);
        }
        if (norm.contains("/steamapps/common/rusted warfare/") || norm.endsWith("/steamapps/common/rusted warfare")) {
            return true;
        }
        // Also guard against relative paths resolving under cwd when cwd is the game directory (contains game-lib.jar).
        File cwd = new File(System.getProperty("user.dir", "."));
        if (new File(cwd, "game-lib.jar").isFile()) {
            String cwdNorm;
            try {
                cwdNorm = cwd.getCanonicalPath().replace('\\', '/').toLowerCase(java.util.Locale.ROOT);
            } catch (IOException e) {
                cwdNorm = cwd.getAbsolutePath().replace('\\', '/').toLowerCase(java.util.Locale.ROOT);
            }
            if (!cwdNorm.endsWith("/")) {
                cwdNorm = cwdNorm + "/";
            }
            if (norm.startsWith(cwdNorm)) {
                return true;
            }
        }
        return false;
    }

    public static void info(String message) {
        log("INFO", message, null);
    }

    public static void warn(String message) {
        log("WARN", message, null);
    }

    public static void error(String message, Throwable t) {
        log("ERROR", message, t);
    }

    private static void log(String level, String message, Throwable t) {
        String ts = new SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT).format(new Date());
        String line = "[RW-TAS " + ts + " " + level + "] " + message;
        synchronized (LOCK) {
            if ("ERROR".equals(level)) {
                System.err.println(line);
                if (t != null) {
                    t.printStackTrace(System.err);
                }
            } else {
                System.out.println(line);
            }
            if (fileWriter != null) {
                try {
                    fileWriter.write(line);
                    fileWriter.newLine();
                    if (t != null) {
                        StringWriter sw = new StringWriter();
                        t.printStackTrace(new PrintWriter(sw));
                        fileWriter.write(sw.toString());
                    }
                    fileWriter.flush();
                } catch (IOException ignored) {
                }
            }
        }
    }

    private static void closeQuietly() {
        if (fileWriter != null) {
            try {
                fileWriter.close();
            } catch (IOException ignored) {
            }
            fileWriter = null;
        }
    }
}
