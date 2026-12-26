package rwtas.mappings;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Architectural hygiene guards enforcing:
 * <ol>
 *   <li>All ProGuard-obfuscated RW class/field/method symbols remain strictly isolated inside
 *       {@code rwtas/mappings/}.</li>
 *   <li>No personal local user directory paths leak into repository source or test files.</li>
 * </ol>
 */
class MappingIsolationTest {

    private static final Pattern OBFUSCATED_PACKAGE_PATTERN = Pattern.compile(
            "com[./]corrodinggames|android[./]graphics[./]PointF");

    private static final Pattern HARDCODED_REFLECTION_PATTERN = Pattern.compile(
            "\\b(getDeclaredField|getField|getDeclaredMethod|getMethod|Class\\.forName)\\s*\\(\\s*\"([^\"]+)\"");

    private static final Pattern PERSONAL_PATH_PATTERN = Pattern.compile(
            "(?i)(?:[A-Z]:\\\\+Users\\\\+[A-Za-z0-9_.-]+|/Users/[A-Za-z0-9_.-]+|/home/[A-Za-z0-9_.-]+)");

    private static final Set<String> ALLOWED_SLICK_METHODS = new HashSet<>(Arrays.asList(
            "getInput",
            "isKeyDown",
            "pushTransform",
            "popTransform",
            "resetTransform",
            "clearClip",
            "getFont",
            "setFont",
            "resetFont",
            "getWidth",
            "getHeight",
            "getLineHeight",
            "setColor",
            "fillRect",
            "drawRect",
            "drawLine",
            "drawOval",
            "fillOval",
            "setLineWidth",
            "resetLineWidth",
            "drawString"
    ));

    @Test
    void noProGuardObfuscatedRwReferencesOutsideMappingsPackage() throws IOException {
        Path mainJavaRoot = resolveSourceRoot("src", "main", "java");
        List<String> violations = new ArrayList<>();

        try (Stream<Path> walk = Files.walk(mainJavaRoot)) {
            List<Path> files = new ArrayList<>();
            walk.filter(p -> p.toString().endsWith(".java")).forEach(files::add);
            assertTrue(!files.isEmpty(), "Expected Java source files under " + mainJavaRoot);

            for (Path file : files) {
                Path rel = mainJavaRoot.relativize(file);
                String normRel = rel.toString().replace('\\', '/');
                if (normRel.startsWith("rwtas/mappings/")) {
                    continue;
                }

                List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
                for (int i = 0; i < lines.size(); i++) {
                    String line = lines.get(i);
                    if (OBFUSCATED_PACKAGE_PATTERN.matcher(line).find()) {
                        violations.add(normRel + ":" + (i + 1) + " references RW/PointF package directly: " + line.trim());
                    }

                    Matcher refl = HARDCODED_REFLECTION_PATTERN.matcher(line);
                    while (refl.find()) {
                        String api = refl.group(1);
                        String literal = refl.group(2);
                        if (!isAllowedUnobfuscatedReflectionTarget(api, literal)) {
                            violations.add(normRel + ":" + (i + 1)
                                    + " hardcodes reflection target " + api + "(\"" + literal + "\") outside rwtas/mappings/");
                        }
                    }
                }
            }
        }

        assertTrue(violations.isEmpty(),
                "ProGuard mapping-isolation violations found:\n" + String.join("\n", violations));
    }

    @Test
    void noPersonalUserPathsInJavaSourcesOrTests() throws IOException {
        List<Path> roots = Arrays.asList(
                resolveSourceRoot("src", "main", "java"),
                resolveSourceRoot("src", "test", "java")
        );
        List<String> violations = new ArrayList<>();

        for (Path root : roots) {
            try (Stream<Path> walk = Files.walk(root)) {
                List<Path> files = new ArrayList<>();
                walk.filter(p -> p.toString().endsWith(".java")).forEach(files::add);
                for (Path file : files) {
                    List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
                    for (int i = 0; i < lines.size(); i++) {
                        String line = lines.get(i);
                        if (PERSONAL_PATH_PATTERN.matcher(line).find()) {
                            violations.add(root.relativize(file) + ":" + (i + 1) + " contains personal user path: " + line.trim());
                        }
                    }
                }
            }
        }

        assertTrue(violations.isEmpty(),
                "Personal user path leak(s) found:\n" + String.join("\n", violations));
    }

    @Test
    void neverBindsMultiplayerCommandQueueOrNetworkPacketSendSurface() throws Exception {
        Set<String> allowedNetMethods = new HashSet<>(Arrays.asList(
                "METHOD_NET_STEP_RATE",
                "METHOD_NET_SET_STEP_RATE"
        ));
        for (Field f : Rw115Mappings.class.getDeclaredFields()) {
            if (!Modifier.isStatic(f.getModifiers()) || f.getType() != String.class) {
                continue;
            }
            String name = f.getName();
            String val = (String) f.get(null);
            if (name.startsWith("FIELD_CMD_PENDING") || name.startsWith("FIELD_CMD_CTRL_")) {
                assertNotEquals("d", val, "Rw115Mappings must NEVER bind CommandController.d (MP outgoing queue)");
                assertNotEquals("c", val, "Rw115Mappings must NEVER bind CommandController.c (MP incoming queue)");
                assertEquals("b", val, "Only singleplayer CommandController.b pending queue may be bound");
            }
            if (name.startsWith("METHOD_CMD_")) {
                assertNotEquals("e", val, "Rw115Mappings must NEVER bind CommandController.e (MP command dispatch)");
            }
            if (name.startsWith("METHOD_NET_")) {
                assertTrue(
                        allowedNetMethods.contains(name),
                        "Unexpected NetworkEngine method mapping '" + name + "' -> '" + val
                                + "' (RW-TAS must NEVER bind network packet/command send methods)");
            }
        }

        // Verify bridge handle registries never reference forbidden MP queue or packet-send symbols
        Path bridgeDir = resolveSourceRoot("src", "main", "java").resolve("rwtas").resolve("bridge");
        try (Stream<Path> walk = Files.list(bridgeDir)) {
            List<Path> handleFiles = new ArrayList<>();
            walk.filter(p -> {
                Path fn = p.getFileName();
                return fn != null && fn.toString().endsWith("Handles.java");
            }).forEach(handleFiles::add);
            assertTrue(handleFiles.size() >= 7,
                    "Expected RwHandles coordinator + 6 subsystem *Handles registries, got " + handleFiles.size());
            for (Path file : handleFiles) {
                String text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
                assertTrue(!text.contains("METHOD_NET_SEND"),
                        file.getFileName() + " must never reference a network send method");
                assertTrue(!text.contains("FIELD_CMD_PENDING_MP"),
                        file.getFileName() + " must never reference multiplayer pending command queue");
            }
        }
    }

    private static boolean isAllowedUnobfuscatedReflectionTarget(String api, String literal) {
        if ("Class.forName".equals(api)) {
            return literal.startsWith("org.newdawn.slick.")
                    || literal.startsWith("java.")
                    || literal.startsWith("javax.");
        }
        return ALLOWED_SLICK_METHODS.contains(literal);
    }

    private static Path resolveSourceRoot(String... parts) {
        Path direct = Paths.get("", parts);
        if (Files.isDirectory(direct)) {
            return direct.toAbsolutePath().normalize();
        }
        Path underAgent = Paths.get("agent", parts);
        if (Files.isDirectory(underAgent)) {
            return underAgent.toAbsolutePath().normalize();
        }
        throw new IllegalStateException("Could not locate source root: " + Arrays.toString(parts));
    }
}
