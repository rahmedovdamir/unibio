package com.unibio.integration.adapter.out.upstream.pulse.proto;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

public final class SelfApproveAttendanceCodec {

    private SelfApproveAttendanceCodec() {
    }

    public static byte[] encodeToken(String token) {
        byte[] value = token.getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        output.write((1 << 3) | 2);
        writeVarint(output, value.length);
        output.writeBytes(value);
        return output.toByteArray();
    }

    public static SelfApproveResponse decode(byte[] data) {
        Boolean approved = null;
        String reason = null;
        String lessonId = null;
        for (Field field : fields(data)) {
            if (field.number() == 1 && field.wireType() == 0) {
                approved = ((Long) field.value()) != 0;
            } else if (field.number() == 1 && field.wireType() == 2) {
                Boolean wrapped = boolWrapper((byte[]) field.value());
                if (wrapped != null) {
                    approved = wrapped;
                } else {
                    reason = nestedString((byte[]) field.value(), 1);
                }
            } else if (field.number() == 2 && field.wireType() == 2) {
                lessonId = nestedString((byte[]) field.value(), 1);
                if (lessonId != null) {
                    approved = true;
                }
            }
        }
        if (approved == null && reason != null) {
            approved = false;
        }
        return new SelfApproveResponse(approved, reason, lessonId);
    }

    private static Boolean boolWrapper(byte[] data) {
        try {
            for (Field field : fields(data)) {
                if (field.number() != 1) {
                    continue;
                }
                if (field.wireType() == 0) {
                    return ((Long) field.value()) != 0;
                }
                if (field.wireType() == 2) {
                    return boolWrapper((byte[]) field.value());
                }
            }
        } catch (IllegalArgumentException ignored) {
            return null;
        }
        return null;
    }

    private static String nestedString(byte[] data, int targetField) {
        try {
            for (Field field : fields(data)) {
                if (field.number() == targetField && field.wireType() == 2) {
                    String value = new String((byte[]) field.value(), StandardCharsets.UTF_8).trim();
                    return value.isEmpty() ? null : value;
                }
            }
        } catch (IllegalArgumentException ignored) {
            return null;
        }
        return null;
    }

    private static List<Field> fields(byte[] data) {
        List<Field> fields = new ArrayList<>();
        Cursor cursor = new Cursor(data);
        while (cursor.hasRemaining()) {
            long key = readVarint(cursor);
            int number = (int) (key >>> 3);
            int wireType = (int) (key & 7);
            if (number == 0) {
                throw new IllegalArgumentException("Invalid protobuf field number");
            }
            switch (wireType) {
                case 0 -> fields.add(new Field(number, wireType, readVarint(cursor)));
                case 1 -> fields.add(new Field(number, wireType, cursor.readBytes(8)));
                case 2 -> {
                    long length = readVarint(cursor);
                    if (length > Integer.MAX_VALUE) {
                        throw new IllegalArgumentException("Protobuf field is too large");
                    }
                    fields.add(new Field(number, wireType, cursor.readBytes((int) length)));
                }
                case 5 -> fields.add(new Field(number, wireType, cursor.readBytes(4)));
                default -> throw new IllegalArgumentException("Unsupported protobuf wire type");
            }
        }
        return fields;
    }

    private static long readVarint(Cursor cursor) {
        long result = 0;
        for (int shift = 0; shift < 64; shift += 7) {
            int value = Byte.toUnsignedInt(cursor.readByte());
            result |= (long) (value & 0x7f) << shift;
            if ((value & 0x80) == 0) {
                return result;
            }
        }
        throw new IllegalArgumentException("Malformed protobuf varint");
    }

    private static void writeVarint(ByteArrayOutputStream output, int value) {
        int current = value;
        while (current > 0x7f) {
            output.write((current & 0x7f) | 0x80);
            current >>>= 7;
        }
        output.write(current & 0x7f);
    }

    private record Field(int number, int wireType, Object value) {
    }

    private static final class Cursor {
        private final byte[] data;
        private int position;

        private Cursor(byte[] data) {
            this.data = data;
        }

        private boolean hasRemaining() {
            return position < data.length;
        }

        private byte readByte() {
            if (!hasRemaining()) {
                throw new IllegalArgumentException("Truncated protobuf value");
            }
            return data[position++];
        }

        private byte[] readBytes(int length) {
            if (length < 0 || length > data.length - position) {
                throw new IllegalArgumentException("Truncated protobuf field");
            }
            byte[] value = new byte[length];
            System.arraycopy(data, position, value, 0, length);
            position += length;
            return value;
        }
    }

    public record SelfApproveResponse(Boolean approved, String reason, String lessonId) {
    }
}
