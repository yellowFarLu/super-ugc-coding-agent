package com.dimension.codeassistant.psd;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** 解析 TySh 中的文本变换和 EngineData 文本/字体属性。 */
final class PsdTextParser {

    private static final byte[] ENGINE_DATA = "EngineData".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] RAW_DATA = "tdta".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] TEXT = "/Text".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] FONT_SET = "/FontSet".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] NAME = "/Name".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] FONT_SIZE = "/FontSize".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] DOCUMENT_RESOURCES = "/DocumentResources".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] SUPERSCRIPT_SIZE = "/SuperscriptSize".getBytes(StandardCharsets.US_ASCII);

    private PsdTextParser() {
    }

    static TextInfo parse(byte[] data) {
        if (data == null || data.length < 50) {
            return TextInfo.warning("TySh block is truncated");
        }
        ByteBuffer buffer = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN);
        int version = Short.toUnsignedInt(buffer.getShort());
        if (version != 1) {
            return TextInfo.warning("unsupported TySh version: " + version);
        }
        List<Double> transform = new ArrayList<>(6);
        for (int i = 0; i < 6; i++) {
            transform.add(buffer.getDouble());
        }
        int engineKey = indexOf(data, ENGINE_DATA, buffer.position());
        if (engineKey < 0 || engineKey + 18 > data.length
                || !matches(data, engineKey + ENGINE_DATA.length, RAW_DATA)) {
            return new TextInfo(null, List.of(), null, transform, List.of("EngineData is missing"));
        }
        int lengthOffset = engineKey + ENGINE_DATA.length + RAW_DATA.length;
        int engineLength = ByteBuffer.wrap(data, lengthOffset, 4).order(ByteOrder.BIG_ENDIAN).getInt();
        int engineStart = lengthOffset + 4;
        if (engineLength < 0 || engineStart + engineLength > data.length) {
            return new TextInfo(null, List.of(), null, transform, List.of("EngineData is truncated"));
        }
        byte[] engine = Arrays.copyOfRange(data, engineStart, engineStart + engineLength);
        String text = readStringProperty(engine, TEXT, 0);
        if (text != null && text.endsWith("\r")) {
            text = text.substring(0, text.length() - 1);
        }
        List<String> fonts = readFonts(engine);
        Double fontSize = readNumberProperty(engine, FONT_SIZE, 0);
        return new TextInfo(text, fonts, fontSize, transform, List.of());
    }

    private static List<String> readFonts(byte[] engine) {
        int fontSet = indexOf(engine, FONT_SET, 0);
        if (fontSet < 0) {
            return List.of();
        }
        int end = engine.length;
        int documentResources = indexOf(engine, DOCUMENT_RESOURCES, fontSet + FONT_SET.length);
        int superscriptSize = indexOf(engine, SUPERSCRIPT_SIZE, fontSet + FONT_SET.length);
        if (documentResources >= 0) {
            end = Math.min(end, documentResources);
        }
        if (superscriptSize >= 0) {
            end = Math.min(end, superscriptSize);
        }
        List<String> fonts = new ArrayList<>();
        int cursor = fontSet + FONT_SET.length;
        while (cursor < end) {
            int name = indexOf(engine, NAME, cursor);
            if (name < 0 || name >= end) {
                break;
            }
            String font = readStringProperty(engine, NAME, name);
            if (font != null && !font.isBlank()) {
                fonts.add(font);
            }
            cursor = name + NAME.length;
        }
        return List.copyOf(fonts);
    }

    private static String readStringProperty(byte[] data, byte[] token, int from) {
        int property = indexOf(data, token, from);
        if (property < 0) {
            return null;
        }
        int cursor = skipWhitespace(data, property + token.length);
        if (cursor >= data.length || data[cursor] != '(') {
            return null;
        }
        cursor++;
        ByteArrayOutputStream value = new ByteArrayOutputStream();
        int depth = 1;
        while (cursor < data.length && depth > 0) {
            int current = Byte.toUnsignedInt(data[cursor++]);
            if (current == '\\' && cursor < data.length) {
                int escaped = Byte.toUnsignedInt(data[cursor++]);
                if (escaped >= '0' && escaped <= '7') {
                    int octal = escaped - '0';
                    int digits = 1;
                    while (digits < 3 && cursor < data.length) {
                        int next = Byte.toUnsignedInt(data[cursor]);
                        if (next < '0' || next > '7') {
                            break;
                        }
                        octal = octal * 8 + next - '0';
                        cursor++;
                        digits++;
                    }
                    value.write(octal);
                } else if (escaped == 'n') {
                    value.write('\n');
                } else if (escaped == 'r') {
                    value.write('\r');
                } else if (escaped == 't') {
                    value.write('\t');
                } else if (escaped != '\n' && escaped != '\r') {
                    value.write(escaped);
                }
            } else if (current == '(') {
                depth++;
                value.write(current);
            } else if (current == ')') {
                depth--;
                if (depth > 0) {
                    value.write(current);
                }
            } else {
                value.write(current);
            }
        }
        byte[] bytes = value.toByteArray();
        if (bytes.length >= 2 && Byte.toUnsignedInt(bytes[0]) == 0xFE && Byte.toUnsignedInt(bytes[1]) == 0xFF) {
            return new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16BE);
        }
        if (bytes.length >= 2 && Byte.toUnsignedInt(bytes[0]) == 0xFF && Byte.toUnsignedInt(bytes[1]) == 0xFE) {
            return new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16LE);
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static Double readNumberProperty(byte[] data, byte[] token, int from) {
        int property = indexOf(data, token, from);
        if (property < 0) {
            return null;
        }
        int cursor = skipWhitespace(data, property + token.length);
        int end = cursor;
        while (end < data.length) {
            int value = Byte.toUnsignedInt(data[end]);
            if ((value >= '0' && value <= '9') || value == '-' || value == '+' || value == '.') {
                end++;
            } else {
                break;
            }
        }
        if (end == cursor) {
            return null;
        }
        try {
            return Double.parseDouble(new String(data, cursor, end - cursor, StandardCharsets.US_ASCII));
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static int skipWhitespace(byte[] data, int cursor) {
        while (cursor < data.length && Character.isWhitespace(Byte.toUnsignedInt(data[cursor]))) {
            cursor++;
        }
        return cursor;
    }

    private static int indexOf(byte[] data, byte[] pattern, int from) {
        int start = Math.max(0, from);
        for (int i = start; i + pattern.length <= data.length; i++) {
            if (matches(data, i, pattern)) {
                return i;
            }
        }
        return -1;
    }

    private static boolean matches(byte[] data, int offset, byte[] pattern) {
        if (offset < 0 || offset + pattern.length > data.length) {
            return false;
        }
        for (int i = 0; i < pattern.length; i++) {
            if (data[offset + i] != pattern[i]) {
                return false;
            }
        }
        return true;
    }

    record TextInfo(
            String text,
            List<String> fontNames,
            Double fontSize,
            List<Double> transform,
            List<String> warnings) {

        TextInfo {
            fontNames = List.copyOf(fontNames);
            transform = List.copyOf(transform);
            warnings = List.copyOf(warnings);
        }

        static TextInfo warning(String message) {
            return new TextInfo(null, List.of(), null, List.of(), List.of(message));
        }
    }
}
