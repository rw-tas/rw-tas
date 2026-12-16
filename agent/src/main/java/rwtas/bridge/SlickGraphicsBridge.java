package rwtas.bridge;

import rwtas.core.TasLogger;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

/**
 * Reflection bridge for Slick2D Graphics/Color drawing so the agent compiles cleanly
 * without requiring Steam's slick.jar on the Gradle compile classpath.
 */
public final class SlickGraphicsBridge {

    private static final Object INIT_LOCK = new Object();
    private static volatile boolean initialized = false;
    private static volatile boolean failed = false;

    private static Constructor<?> colorRgbaCtor;
    private static Method pushTransformMethod;
    private static Method popTransformMethod;
    private static Method resetTransformMethod;
    private static Method clearClipMethod;
    private static Method setColorMethod;
    private static Method fillRectMethod;
    private static Method drawRectMethod;
    private static Method drawLineMethod;
    private static Method drawOvalMethod;
    private static Method fillOvalMethod;
    private static Method setLineWidthMethod;
    private static Method resetLineWidthMethod;
    private static Method drawStringMethod;

    private SlickGraphicsBridge() {
    }

    public static boolean ensureInitialized(Object graphics) {
        if (initialized) {
            return true;
        }
        if (failed || graphics == null) {
            return false;
        }
        synchronized (INIT_LOCK) {
            if (initialized) {
                return true;
            }
            if (failed) {
                return false;
            }
            try {
                ClassLoader cl = graphics.getClass().getClassLoader();
                Class<?> gfxClass = Class.forName("org.newdawn.slick.Graphics", false, cl);
                Class<?> colorClass = Class.forName("org.newdawn.slick.Color", false, cl);

                colorRgbaCtor = colorClass.getConstructor(float.class, float.class, float.class, float.class);
                pushTransformMethod = gfxClass.getMethod("pushTransform");
                popTransformMethod = gfxClass.getMethod("popTransform");
                resetTransformMethod = gfxClass.getMethod("resetTransform");
                clearClipMethod = gfxClass.getMethod("clearClip");
                setColorMethod = gfxClass.getMethod("setColor", colorClass);
                fillRectMethod = gfxClass.getMethod("fillRect", float.class, float.class, float.class, float.class);
                drawRectMethod = gfxClass.getMethod("drawRect", float.class, float.class, float.class, float.class);
                drawLineMethod = gfxClass.getMethod("drawLine", float.class, float.class, float.class, float.class);
                drawOvalMethod = gfxClass.getMethod("drawOval", float.class, float.class, float.class, float.class);
                fillOvalMethod = gfxClass.getMethod("fillOval", float.class, float.class, float.class, float.class);
                setLineWidthMethod = gfxClass.getMethod("setLineWidth", float.class);
                resetLineWidthMethod = gfxClass.getMethod("resetLineWidth");
                drawStringMethod = gfxClass.getMethod("drawString", String.class, float.class, float.class);

                initialized = true;
                return true;
            } catch (Throwable t) {
                failed = true;
                TasLogger.error("Failed to bind Slick2D Graphics bridge", t);
                return false;
            }
        }
    }

    public static Object newColor(float r, float g, float b, float a) {
        try {
            return colorRgbaCtor.newInstance(r, g, b, a);
        } catch (Throwable t) {
            return null;
        }
    }

    public static void pushAndReset(Object graphics) {
        try {
            pushTransformMethod.invoke(graphics);
            resetTransformMethod.invoke(graphics);
            clearClipMethod.invoke(graphics);
        } catch (Throwable ignored) {
        }
    }

    public static void pop(Object graphics) {
        try {
            popTransformMethod.invoke(graphics);
        } catch (Throwable ignored) {
        }
    }

    public static void setColor(Object graphics, Object color) {
        if (color == null) {
            return;
        }
        try {
            setColorMethod.invoke(graphics, color);
        } catch (Throwable ignored) {
        }
    }

    public static void fillRect(Object graphics, float x, float y, float w, float h) {
        try {
            fillRectMethod.invoke(graphics, x, y, w, h);
        } catch (Throwable ignored) {
        }
    }

    public static void drawRect(Object graphics, float x, float y, float w, float h) {
        try {
            drawRectMethod.invoke(graphics, x, y, w, h);
        } catch (Throwable ignored) {
        }
    }

    public static void drawLine(Object graphics, float x1, float y1, float x2, float y2) {
        try {
            drawLineMethod.invoke(graphics, x1, y1, x2, y2);
        } catch (Throwable ignored) {
        }
    }

    public static void drawOval(Object graphics, float x, float y, float w, float h) {
        try {
            drawOvalMethod.invoke(graphics, x, y, w, h);
        } catch (Throwable ignored) {
        }
    }

    public static void fillOval(Object graphics, float x, float y, float w, float h) {
        try {
            fillOvalMethod.invoke(graphics, x, y, w, h);
        } catch (Throwable ignored) {
        }
    }

    public static void setLineWidth(Object graphics, float width) {
        try {
            setLineWidthMethod.invoke(graphics, width);
        } catch (Throwable ignored) {
        }
    }

    public static void resetLineWidth(Object graphics) {
        try {
            resetLineWidthMethod.invoke(graphics);
        } catch (Throwable ignored) {
        }
    }

    public static void drawString(Object graphics, String text, float x, float y) {
        try {
            drawStringMethod.invoke(graphics, text, x, y);
        } catch (Throwable ignored) {
        }
    }
}
