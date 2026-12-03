package com.dimension.codeassistant.psd;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.Map;
import java.util.zip.Deflater;

import org.junit.jupiter.api.Test;

class PsdDecoderTest {

    @Test
    void decodes_zip_compressed_channel_pixels() {
        byte[] pixels = new byte[]{0, 1, 2, 3, 4, (byte) 255};

        PsdDecoder.DecodedLayer decoded = PsdDecoder.decode(layer(zipChannel(2, pixels)));

        assertThat(decoded.channels().get(0).pixels()).containsExactly(pixels);
    }

    @Test
    void accepts_valid_zip_stream_for_zero_sized_channel() {
        RawLayer layer = new RawLayer(0, "empty", 0, 0, 0, 0,
                List.of(new RawLayer.RawChannel(0, zipChannel(2, new byte[0]))), "PIXEL", null, 0,
                true, 255, "norm", false, new byte[0], Map.of(), null);

        PsdDecoder.DecodedLayer decoded = PsdDecoder.decode(layer);

        assertThat(decoded.channels().get(0).pixels()).isEmpty();
    }

    @Test
    void reverses_zip_prediction_per_row_before_returning_pixels() {
        byte[] predicted = new byte[]{10, 10, 10, 40, 10, 10};

        PsdDecoder.DecodedLayer decoded = PsdDecoder.decode(layer(zipChannel(3, predicted)));

        assertThat(decoded.channels().get(0).pixels())
                .containsExactly(10, 20, 30, 40, 50, 60);
    }

    @Test
    void rejects_truncated_zip_channel_instead_of_returning_partial_pixels() {
        RawLayer layer = layer(new byte[]{0, 2, 1, 2, 3});

        assertThatThrownBy(() -> PsdDecoder.decode(layer))
                .isInstanceOf(PsdParseException.class)
                .hasMessageContaining("zip");
    }

    @Test
    void rejects_rle_row_whose_declared_length_exceeds_channel_data() {
        RawLayer layer = layer(new byte[]{0, 1, 0, 5, 0, 4, 2, 10, 20, 30});

        assertThatThrownBy(() -> PsdDecoder.decode(layer))
                .isInstanceOf(PsdParseException.class)
                .hasMessageContaining("rle row 0 is truncated");
    }

    @Test
    void rejects_rle_channel_with_truncated_row_table() {
        RawLayer layer = layer(new byte[]{0, 1, 0});

        assertThatThrownBy(() -> PsdDecoder.decode(layer))
                .isInstanceOf(PsdParseException.class)
                .hasMessageContaining("rle row table");
    }

    @Test
    void rejects_zip_channel_with_missing_checksum_trailer() {
        byte[] zipped = zipChannel(2, new byte[]{0, 1, 2, 3, 4, 5});
        byte[] truncated = java.util.Arrays.copyOf(zipped, zipped.length - 1);

        assertThatThrownBy(() -> PsdDecoder.decode(layer(truncated)))
                .isInstanceOf(PsdParseException.class)
                .hasMessageContaining("zip");
    }

    @Test
    void rejects_layer_whose_channels_exceed_aggregate_decoded_byte_limit() {
        RawLayer layer = new RawLayer(0, "rgba", 0, 0, 3, 2,
                List.of(new RawLayer.RawChannel(-1, new byte[]{0, 0, 1, 1, 1, 1, 1, 1}),
                        new RawLayer.RawChannel(0, new byte[]{0, 0, 1, 1, 1, 1, 1, 1}),
                        new RawLayer.RawChannel(1, new byte[]{0, 0, 1, 1, 1, 1, 1, 1}),
                        new RawLayer.RawChannel(2, new byte[]{0, 0, 1, 1, 1, 1, 1, 1})),
                "PIXEL", null, 0, true, 255, "norm", false, new byte[0], Map.of(), null);

        assertThatThrownBy(() -> PsdDecoder.decode(layer, 23))
                .isInstanceOf(PsdParseException.class)
                .hasMessageContaining("decoded byte limit exceeded: 24 > 23");
    }

    @Test
    void rejects_huge_layer_before_multiplying_dimensions_or_allocating_pixels() {
        RawLayer huge = new RawLayer(0, "huge", 0, 0, Integer.MAX_VALUE, Integer.MAX_VALUE,
                List.of(new RawLayer.RawChannel(0, new byte[]{0, 0})), "PIXEL", null, 0,
                true, 255, "norm", false, new byte[0], Map.of(), null);

        assertThatThrownBy(() -> PsdDecoder.decode(huge))
                .isInstanceOf(PsdParseException.class)
                .hasMessageContaining("layer pixel limit");
    }

    @Test
    void rejects_layer_rectangle_when_dimensions_overflow_integer_range() {
        assertThatThrownBy(() -> new RawLayer(0, "overflow", 0, Integer.MIN_VALUE, 2, Integer.MAX_VALUE,
                List.of(), "PIXEL", null, 0, true, 255, "norm", false, new byte[0], Map.of(), null))
                .isInstanceOf(PsdParseException.class)
                .hasMessageContaining("layer dimensions");
    }

    private byte[] zipChannel(int compression, byte[] source) {
        Deflater deflater = new Deflater();
        deflater.setInput(source);
        deflater.finish();
        ByteArrayOutputStream compressed = new ByteArrayOutputStream();
        byte[] buffer = new byte[64];
        while (!deflater.finished()) {
            int count = deflater.deflate(buffer);
            compressed.write(buffer, 0, count);
        }
        deflater.end();
        byte[] data = new byte[2 + compressed.size()];
        data[0] = (byte) (compression >>> 8);
        data[1] = (byte) compression;
        System.arraycopy(compressed.toByteArray(), 0, data, 2, compressed.size());
        return data;
    }

    private RawLayer layer(byte[] channel) {
        return new RawLayer(0, "zip", 0, 0, 2, 3,
                List.of(new RawLayer.RawChannel(0, channel)), "PIXEL", null, 0,
                true, 255, "norm", false, new byte[0], Map.of(), null);
    }
}
