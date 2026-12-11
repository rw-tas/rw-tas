package rwtas.hooks;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * ClassWriter that computes StackMapTable common superclasses by reading class headers
 * as resource streams instead of invoking {@code Class.forName}, eliminating circular
 * classloading hazards inside {@code -javaagent} {@code ClassFileTransformer}s.
 */
public final class SafeClassWriter extends ClassWriter {

    private final ClassLoader classLoader;
    private final Map<String, ClassMeta> metaCache = new HashMap<String, ClassMeta>();

    public SafeClassWriter(ClassReader classReader, int flags, ClassLoader classLoader) {
        super(classReader, flags);
        this.classLoader = classLoader != null ? classLoader : ClassLoader.getSystemClassLoader();
    }

    @Override
    protected String getCommonSuperClass(String type1, String type2) {
        if ("java/lang/Object".equals(type1) || "java/lang/Object".equals(type2)) {
            return "java/lang/Object";
        }
        if (type1.equals(type2)) {
            return type1;
        }
        ClassMeta m1 = loadMeta(type1);
        ClassMeta m2 = loadMeta(type2);
        if (m1 == null || m2 == null) {
            return "java/lang/Object";
        }
        if (m1.isInterface || m2.isInterface) {
            return "java/lang/Object";
        }

        Set<String> ancestors = new HashSet<String>();
        String cur = type1;
        while (cur != null) {
            ancestors.add(cur);
            if ("java/lang/Object".equals(cur)) {
                break;
            }
            ClassMeta meta = loadMeta(cur);
            cur = meta != null ? meta.superName : null;
        }

        cur = type2;
        while (cur != null) {
            if (ancestors.contains(cur)) {
                return cur;
            }
            if ("java/lang/Object".equals(cur)) {
                break;
            }
            ClassMeta meta = loadMeta(cur);
            cur = meta != null ? meta.superName : null;
        }
        return "java/lang/Object";
    }

    private ClassMeta loadMeta(String internalName) {
        if (metaCache.containsKey(internalName)) {
            return metaCache.get(internalName);
        }
        String resource = internalName + ".class";
        InputStream stream = classLoader.getResourceAsStream(resource);
        if (stream == null && !classLoader.equals(ClassLoader.getSystemClassLoader())) {
            stream = ClassLoader.getSystemClassLoader().getResourceAsStream(resource);
        }
        if (stream == null) {
            metaCache.put(internalName, null);
            return null;
        }
        try (InputStream in = stream) {
            ClassReader cr = new ClassReader(in);
            boolean isIface = (cr.getAccess() & Opcodes.ACC_INTERFACE) != 0;
            ClassMeta meta = new ClassMeta(cr.getSuperName(), isIface);
            metaCache.put(internalName, meta);
            return meta;
        } catch (IOException e) {
            metaCache.put(internalName, null);
            return null;
        }
    }

    private static final class ClassMeta {
        final String superName;
        final boolean isInterface;

        ClassMeta(String superName, boolean isInterface) {
            this.superName = superName;
            this.isInterface = isInterface;
        }
    }
}
