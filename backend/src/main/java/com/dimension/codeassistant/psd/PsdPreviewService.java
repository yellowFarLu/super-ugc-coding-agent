package com.dimension.codeassistant.psd;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** 将每个非空图层的真实 PNG 保存到独立预览目录。 */
@Service
public class PsdPreviewService {

    private final Path previewRoot;

    public PsdPreviewService(
            @Value("${assistant.psd.preview-dir:${java.io.tmpdir}/ugc-psd-previews}") String previewRoot) {
        this.previewRoot = Path.of(previewRoot);
    }

    public PreviewBatch create(Path psd, PsdResult parsed) throws IOException {
        String documentId = UUID.randomUUID().toString();
        Path documentDir = previewRoot.resolve(documentId);
        Path assetsDir = documentDir.resolve("assets");
        Files.createDirectories(assetsDir);
        Set<Integer> decodedIndices = parsed.layers().stream()
                .filter(PsdLayerResult::decoded)
                .map(PsdLayerResult::index)
                .collect(Collectors.toSet());
        List<PsdSlice> slices = decodedIndices.isEmpty()
                ? List.of()
                : PsdSliceExporter.export(psd, decodedIndices, assetsDir);
        List<PsdResult.Preview> previews = slices.stream()
                .map(slice -> new PsdResult.Preview(
                        slice.index(),
                        "/api/psd/previews/" + documentId + "/" + slice.index(),
                        slice.x(), slice.y(), slice.width(), slice.height(), slice.bytes()))
                .toList();
        return new PreviewBatch(documentId, previews);
    }

    public Path previewPath(String documentId, int index) {
        final UUID id;
        try {
            id = UUID.fromString(documentId);
        } catch (IllegalArgumentException ex) {
            throw new PsdParseException("invalid preview document id", ex);
        }
        Path assetsDir = previewRoot.resolve(id.toString()).resolve("assets");
        if (!Files.isDirectory(assetsDir)) {
            throw new PsdParseException("preview document not found");
        }
        String prefix = "slice_" + index + "_";
        try (Stream<Path> paths = Files.list(assetsDir)) {
            return paths.filter(path -> {
                        String name = path.getFileName().toString();
                        return name.startsWith(prefix) && name.endsWith(".png");
                    })
                    .findFirst()
                    .orElseThrow(() -> new PsdParseException("preview layer not found: " + index));
        } catch (IOException ex) {
            throw new PsdParseException("cannot read preview layer: " + index, ex);
        }
    }

    public record PreviewBatch(String documentId, List<PsdResult.Preview> previews) {
        public PreviewBatch {
            previews = List.copyOf(previews);
        }
    }
}
