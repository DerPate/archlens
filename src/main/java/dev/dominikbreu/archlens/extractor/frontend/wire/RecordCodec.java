package dev.dominikbreu.archlens.extractor.frontend.wire;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Turns records into bytes and back. It supports what the frontend contract is made of: records, enums,
 * strings, {@code int}, {@code boolean} and lists of these. Records, enums and strings may be null.
 */
public final class RecordCodec {

    private RecordCodec() {}

    /**
     * Encodes a record.
     *
     * @param value the record
     * @return its bytes
     */
    public static byte[] encode(Record value) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try {
            write(value.getClass(), value, new DataOutputStream(bytes));
        } catch (IOException impossible) {
            throw new IllegalStateException(impossible);
        }
        return bytes.toByteArray();
    }

    /**
     * Decodes a record.
     *
     * @param type record type
     * @param bytes result of {@link #encode}
     * @param <T> record type
     * @return the record
     * @throws ProtocolException if the bytes do not describe exactly one such record
     */
    public static <T extends Record> T decode(Class<T> type, byte[] bytes) throws ProtocolException {
        ByteBuffer input = ByteBuffer.wrap(bytes);
        Object value;
        try {
            value = read(type, input);
        } catch (BufferUnderflowException _) {
            throw new ProtocolException("A " + type.getSimpleName() + " ends early");
        }
        if (value == null || input.hasRemaining()) {
            throw new ProtocolException("The bytes are not one " + type.getSimpleName());
        }
        return type.cast(value);
    }

    private static void write(Type type, Object value, DataOutputStream output) throws IOException {
        if (type == int.class) {
            output.writeInt((Integer) value);
        } else if (type == boolean.class) {
            output.writeBoolean((Boolean) value);
        } else if (type instanceof ParameterizedType list && list.getRawType() == List.class) {
            List<?> elements = (List<?>) value;
            output.writeInt(elements.size());
            for (Object element : elements) write(list.getActualTypeArguments()[0], element, output);
        } else {
            output.writeBoolean(value != null);
            if (value != null) writePresent(type, value, output);
        }
    }

    private static void writePresent(Type type, Object value, DataOutputStream output) throws IOException {
        switch (value) {
            case String text -> {
                byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
                output.writeInt(bytes.length);
                output.write(bytes);
            }
            case Enum<?> constant -> output.writeInt(constant.ordinal());
            case Record item -> {
                for (RecordComponent component : item.getClass().getRecordComponents()) {
                    write(component.getGenericType(), get(component, item), output);
                }
            }
            default -> throw new IllegalArgumentException("Unsupported type: " + type);
        }
    }

    private static Object read(Type type, ByteBuffer input) throws ProtocolException {
        if (type == int.class) return input.getInt();
        if (type == boolean.class) return flag(input);
        if (type instanceof ParameterizedType list && list.getRawType() == List.class) {
            // Every element takes at least one byte, so a false count cannot reserve much memory.
            int size = size(input);
            List<Object> elements = new ArrayList<>(size);
            for (int i = 0; i < size; i++) elements.add(read(list.getActualTypeArguments()[0], input));
            return elements;
        }
        if (!(type instanceof Class<?> target)) throw new IllegalArgumentException("Unsupported type: " + type);
        if (!flag(input)) return null;
        if (target == String.class) {
            byte[] bytes = new byte[size(input)];
            input.get(bytes);
            return new String(bytes, StandardCharsets.UTF_8);
        }
        if (target.isEnum()) {
            int ordinal = input.getInt();
            Object[] constants = target.getEnumConstants();
            if (ordinal < 0 || ordinal >= constants.length) {
                throw new ProtocolException("Unknown " + target.getSimpleName() + " " + ordinal);
            }
            return constants[ordinal];
        }
        return readRecord(target, input);
    }

    private static Object readRecord(Class<?> type, ByteBuffer input) throws ProtocolException {
        RecordComponent[] components = type.getRecordComponents();
        if (components == null) throw new IllegalArgumentException("Unsupported type: " + type);
        Class<?>[] types = new Class<?>[components.length];
        Object[] values = new Object[components.length];
        for (int i = 0; i < components.length; i++) {
            types[i] = components[i].getType();
            values[i] = read(components[i].getGenericType(), input);
        }
        try {
            return type.getDeclaredConstructor(types).newInstance(values);
        } catch (ReflectiveOperationException failure) {
            // For example a null in a list that must not contain one.
            throw new ProtocolException("Invalid " + type.getSimpleName() + ": " + failure.getCause());
        }
    }

    private static boolean flag(ByteBuffer input) throws ProtocolException {
        byte value = input.get();
        if (value != 0 && value != 1) throw new ProtocolException("Invalid flag " + value);
        return value == 1;
    }

    private static int size(ByteBuffer input) throws ProtocolException {
        int size = input.getInt();
        if (size < 0 || size > input.remaining()) throw new ProtocolException("Invalid size " + size);
        return size;
    }

    private static Object get(RecordComponent component, Record item) {
        try {
            return component.getAccessor().invoke(item);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException(failure);
        }
    }
}
