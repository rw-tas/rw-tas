package rwtas.bridge;

import rwtas.core.HookHealth;
import rwtas.mappings.Rw115Mappings;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Fault-isolated, field-type-checked reflection registry for native RW v1.15 {@code .replay}
 * streaming export and read-only {@code .replay} binary import.
 */
final class ReplayHandles {

    static volatile boolean initialized;

    static Constructor<?> outStreamDataCtor;
    static Constructor<?> inStreamDataCtor;
    static Constructor<?> gameSetupCtor;
    static Method gameSetupReadStreamMethod;
    static Method wpReadStreamMethod;

    static Method outStreamFlushMethod;
    static Method outStreamWriteIntMethod;
    static Method outStreamWriteLongMethod;
    static Method outStreamWriteFloatMethod;
    static Method outStreamWriteBoolMethod;
    static Method outStreamWriteBytesMethod;
    static Method outStreamWriteByteMethod;
    static Method outStreamWriteUtfMethod;
    static Method outStreamStartBlockMethod;
    static Method outStreamEndBlockMethod;

    static Method inStreamSetVersionMethod;
    static Method inStreamGetVersionMethod;
    static Method inStreamReadByteMethod;
    static Method inStreamReadBoolMethod;
    static Method inStreamReadIntMethod;
    static Method inStreamReadFloatMethod;
    static Method inStreamReadLongMethod;
    static Method inStreamReadUtfMethod;
    static Method inStreamReadUnitIdMethod;
    static Method inStreamReadEnumMethod;
    static Method inStreamReadShortMethod;
    static Method inStreamReadSubStreamMethod;
    static Method inStreamStartBlockMethod;
    static Method inStreamStartBlockCompMethod;
    static Method inStreamNextBlockMethod;
    static Method inStreamEndBlockMethod;
    static Method inStreamCheckMarkMethod;

    static Field replayDesyncCountField;
    static Field replayHasGameSetupField;
    static Field missionIsSkirmishField;

    private ReplayHandles() {
    }

    static boolean isReady() {
        return initialized;
    }

    static void bind(ClassLoader cl, HookHealth health) throws Exception {
        initialized = false;
        Class<?> outCls = CoreHandles.outStreamClass;
        Class<?> inCls = CoreHandles.inStreamClass;
        Class<?> wpCls = RwHandles.loadClass(Rw115Mappings.CLASS_WAYPOINT, cl);

        outStreamDataCtor = RwHandles.ctor(outCls, DataOutputStream.class);
        inStreamDataCtor = RwHandles.ctor(inCls, DataInputStream.class);
        gameSetupCtor = RwHandles.ctor(CoreHandles.gameSetupClass);
        gameSetupReadStreamMethod = RwHandles.method(
                CoreHandles.gameSetupClass, Rw115Mappings.METHOD_SETUP_READ_STREAM, void.class, inCls);
        wpReadStreamMethod = RwHandles.method(wpCls, Rw115Mappings.METHOD_WP_READ_STREAM, void.class, inCls);

        outStreamFlushMethod = RwHandles.method(outCls, Rw115Mappings.METHOD_OUT_STREAM_FLUSH, void.class);
        outStreamWriteIntMethod = RwHandles.method(
                outCls, Rw115Mappings.METHOD_OUT_STREAM_WRITE_INT, void.class, int.class);
        outStreamWriteLongMethod = RwHandles.method(
                outCls, Rw115Mappings.METHOD_OUT_STREAM_WRITE_LONG, void.class, long.class);
        outStreamWriteFloatMethod = RwHandles.method(
                outCls, Rw115Mappings.METHOD_OUT_STREAM_WRITE_FLOAT, void.class, float.class);
        outStreamWriteBoolMethod = RwHandles.method(
                outCls, Rw115Mappings.METHOD_OUT_STREAM_WRITE_BOOL, void.class, boolean.class);
        outStreamWriteBytesMethod = RwHandles.method(
                outCls, Rw115Mappings.METHOD_OUT_STREAM_WRITE_BYTES, void.class, byte[].class);
        outStreamWriteByteMethod = RwHandles.method(
                outCls, Rw115Mappings.METHOD_OUT_STREAM_WRITE_BYTE, void.class, int.class);
        outStreamWriteUtfMethod = RwHandles.method(
                outCls, Rw115Mappings.METHOD_OUT_STREAM_WRITE_UTF, void.class, String.class);
        outStreamStartBlockMethod = RwHandles.method(
                outCls, Rw115Mappings.METHOD_OUT_STREAM_START_BLOCK, void.class, String.class);
        outStreamEndBlockMethod = RwHandles.method(
                outCls, Rw115Mappings.METHOD_OUT_STREAM_END_BLOCK, void.class, String.class);

        inStreamSetVersionMethod = RwHandles.method(
                inCls, Rw115Mappings.METHOD_IN_STREAM_SET_VERSION, void.class, int.class);
        inStreamGetVersionMethod = RwHandles.method(inCls, Rw115Mappings.METHOD_IN_STREAM_GET_VERSION, int.class);
        inStreamReadByteMethod = RwHandles.method(inCls, Rw115Mappings.METHOD_IN_STREAM_READ_BYTE, byte.class);
        inStreamReadBoolMethod = RwHandles.method(inCls, Rw115Mappings.METHOD_IN_STREAM_READ_BOOL, boolean.class);
        inStreamReadIntMethod = RwHandles.method(inCls, Rw115Mappings.METHOD_IN_STREAM_READ_INT, int.class);
        inStreamReadFloatMethod = RwHandles.method(inCls, Rw115Mappings.METHOD_IN_STREAM_READ_FLOAT, float.class);
        inStreamReadLongMethod = RwHandles.method(inCls, Rw115Mappings.METHOD_IN_STREAM_READ_LONG, long.class);
        inStreamReadUtfMethod = RwHandles.method(inCls, Rw115Mappings.METHOD_IN_STREAM_READ_UTF, String.class);
        inStreamReadUnitIdMethod = RwHandles.method(inCls, Rw115Mappings.METHOD_IN_STREAM_READ_UNIT_ID, long.class);
        inStreamReadEnumMethod = RwHandles.method(
                inCls, Rw115Mappings.METHOD_IN_STREAM_READ_ENUM, Enum.class, Class.class);
        inStreamReadShortMethod = RwHandles.method(inCls, Rw115Mappings.METHOD_IN_STREAM_READ_SHORT, short.class);
        inStreamReadSubStreamMethod = RwHandles.method(
                inCls, Rw115Mappings.METHOD_IN_STREAM_READ_SUBSTREAM, Object.class);
        inStreamStartBlockMethod = RwHandles.method(
                inCls, Rw115Mappings.METHOD_IN_STREAM_START_BLOCK, void.class, String.class);
        inStreamStartBlockCompMethod = RwHandles.method(
                inCls, Rw115Mappings.METHOD_IN_STREAM_START_BLOCK_COMP, void.class, String.class, boolean.class);
        inStreamNextBlockMethod = RwHandles.method(inCls, Rw115Mappings.METHOD_IN_STREAM_NEXT_BLOCK, String.class);
        inStreamEndBlockMethod = RwHandles.method(
                inCls, Rw115Mappings.METHOD_IN_STREAM_END_BLOCK, void.class, String.class);
        inStreamCheckMarkMethod = RwHandles.method(
                inCls, Rw115Mappings.METHOD_IN_STREAM_CHECK_MARK, void.class, String.class);

        replayDesyncCountField = RwHandles.field(
                CoreHandles.replayEngineClass, Rw115Mappings.FIELD_REPLAY_DESYNC_COUNT, int.class);
        replayHasGameSetupField = RwHandles.field(
                CoreHandles.replayEngineClass, Rw115Mappings.FIELD_REPLAY_HAS_GAME_SETUP, boolean.class);
        missionIsSkirmishField = RwHandles.field(
                CoreHandles.missionClass, Rw115Mappings.FIELD_MISSION_IS_SKIRMISH, boolean.class);

        initialized = true;
    }
}
