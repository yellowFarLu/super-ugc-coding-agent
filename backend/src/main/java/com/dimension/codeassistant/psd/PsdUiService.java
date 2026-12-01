package com.dimension.codeassistant.psd;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.dimension.codeassistant.context.EditorBridge;
import com.dimension.codeassistant.context.EditorBridgeException;
import com.dimension.codeassistant.context.model.CursorContext;
import com.dimension.codeassistant.context.model.InsertResult;
import com.dimension.codeassistant.context.model.Position;
import com.dimension.codeassistant.context.model.UiRegistration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * PSD 转 UI 编排：解析 → 按选区切图导出 PNG → 生成 ac.* JavaScript → 回写编辑器光标处。
 * 编辑器不可达时不中断：仍返回切图与生成代码，仅 inserted=false。
 */
@Service
public class PsdUiService {

    private static final Set<String> SUPPORTED_TYPES = Set.of(
            "BACKGROUND", "BUTTON", "TEXT", "IMAGE", "INPUT", "UNKNOWN");

    private final PsdPipeline psdPipeline;
    private final EditorBridge editorBridge;
    private final Path projectDir;
    private final Path assetsDir;

    public PsdUiService(PsdPipeline psdPipeline, EditorBridge editorBridge,
                        @Value("${assistant.editor.project-dir:/tmp/ugc-live-project}") String projectDir) {
        this.psdPipeline = psdPipeline;
        this.editorBridge = editorBridge;
        this.projectDir = Path.of(projectDir);
        this.assetsDir = this.projectDir.resolve("assets");
    }

    public PsdGenerateResult generate(Path psd, List<Integer> selectedIndices) {
        return generate(psd, selectedIndices, "assets", Map.of());
    }

    public PsdGenerateResult generate(Path psd, List<Integer> selectedIndices, String assetDirectory,
                                      Map<Integer, String> typeOverrides) {
        String directory = validateAssetDirectory(assetDirectory);
        PsdResult result = psdPipeline.parse(psd, PsdParseOptions.DEFAULT);
        Set<Integer> selection = resolveSelection(selectedIndices, result);
        validateSelectionAndTypes(result, selection, typeOverrides);

        List<PsdSlice> slices = List.of();
        if (!selection.isEmpty()) {
            Path outputDir = projectDir.resolve(directory);
            boolean outputCreated = false;
            try {
                Files.createDirectories(outputDir.getParent());
                Files.createDirectory(outputDir);
                outputCreated = true;
                slices = PsdSliceExporter.export(psd, selection, outputDir, directory,
                        typeOverrides == null ? Map.of() : typeOverrides);
            } catch (FileAlreadyExistsException ex) {
                throw new PsdParseException("Asset directory already exists: " + directory, ex);
            } catch (IOException ex) {
                if (outputCreated) {
                    cleanupFailedExport(outputDir, ex);
                }
                throw new PsdParseException("psd slice export failed: " + ex.getMessage(), ex);
            } catch (RuntimeException ex) {
                if (outputCreated) {
                    cleanupFailedExport(outputDir, ex);
                }
                throw ex;
            }
        }

        String uiName = directory.substring(directory.lastIndexOf('/') + 1);
        String generatedCode = PsdUiGenerator.generate(result, slices, uiName);
        boolean registered = false;
        String registrationError = null;
        try {
            List<UiRegistration.Asset> assets = slices.stream()
                    .map(slice -> new UiRegistration.Asset(assetName(slice), slice.path()))
                    .toList();
            registered = editorBridge.registerPsdUi(
                    new UiRegistration(uiName, result.width(), result.height(), directory, assets)).registered();
        } catch (EditorBridgeException ex) {
            registrationError = ex.code() + ": " + ex.getMessage();
        }
        return writeBack(result, slices, generatedCode, registered, registrationError, uiName);
    }

    private PsdGenerateResult writeBack(PsdResult result, List<PsdSlice> slices, String generatedCode,
                                        boolean registered, String registrationError, String uiName) {
        boolean inserted = false;
        String insertError = null;
        int insertLine = -1;
        int insertCharacter = -1;
        try {
            CursorContext cursor = editorBridge.getCursorContext();
            Position position = cursor != null && cursor.position() != null ? cursor.position() : new Position(0, 0);
            InsertResult insertResult = editorBridge.insertAt(position, "\n" + generatedCode);
            inserted = insertResult.applied();
            if (insertResult.newPosition() != null) {
                insertLine = insertResult.newPosition().line();
                insertCharacter = insertResult.newPosition().character();
            }
        } catch (EditorBridgeException ex) {
            insertError = ex.code() + ": " + ex.getMessage();
        }
        return new PsdGenerateResult(result.width(), result.height(), result.layerCount(),
                result.degraded(), result.degradedReason(), slices, generatedCode,
                inserted, insertError, insertLine, insertCharacter, registered, registrationError, uiName);
    }

    private void cleanupFailedExport(Path outputDir, Exception failure) {
        try (DirectoryStream<Path> children = Files.newDirectoryStream(outputDir)) {
            for (Path child : children) {
                Files.deleteIfExists(child);
            }
        } catch (IOException ex) {
            failure.addSuppressed(ex);
        }
        try {
            Files.deleteIfExists(outputDir);
        } catch (IOException ex) {
            failure.addSuppressed(ex);
        }
    }

    private String assetName(PsdSlice slice) {
        return slice.name() == null || slice.name().isBlank() ? "layer_" + slice.index() : slice.name();
    }

    private Set<Integer> resolveSelection(List<Integer> selectedIndices, PsdResult result) {
        if (selectedIndices != null) {
            return new HashSet<>(selectedIndices);
        }
        Set<Integer> all = new HashSet<>();
        for (PsdLayerResult layer : result.layers()) {
            if (layer.visible() && !"GROUP".equals(layer.kind()) && !"BACKGROUND".equals(layer.classification())
                    && layer.bounds() != null && layer.bounds().width() > 0 && layer.bounds().height() > 0) {
                all.add(layer.index());
            }
        }
        return all;
    }

    private void validateSelectionAndTypes(PsdResult result, Set<Integer> selection,
                                           Map<Integer, String> typeOverrides) {
        Set<Integer> knownIndices = new HashSet<>();
        for (PsdLayerResult layer : result.layers()) {
            knownIndices.add(layer.index());
        }
        for (Integer index : selection) {
            if (!knownIndices.contains(index)) {
                throw new PsdParseException("Unknown layer index: " + index);
            }
        }
        if (typeOverrides == null) {
            return;
        }
        for (Map.Entry<Integer, String> override : typeOverrides.entrySet()) {
            if (!knownIndices.contains(override.getKey())) {
                throw new PsdParseException("Unknown layer index: " + override.getKey());
            }
            if (!SUPPORTED_TYPES.contains(override.getValue())) {
                throw new PsdParseException("Unsupported layer type: " + override.getValue());
            }
        }
    }

    private String validateAssetDirectory(String assetDirectory) {
        String value = assetDirectory == null || assetDirectory.isBlank() ? "assets" : assetDirectory.trim();
        try {
            Path path = Path.of(value);
            String[] segments = value.split("/", -1);
            boolean valid = !path.isAbsolute() && !value.contains("\\") && segments.length > 0
                    && "assets".equals(segments[0]);
            for (String segment : segments) {
                valid &= segment.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,63}");
            }
            if (!valid) {
                throw new PsdParseException("Invalid asset directory: " + value);
            }
            return value;
        } catch (InvalidPathException ex) {
            throw new PsdParseException("Invalid asset directory: " + value, ex);
        }
    }

    public Path assetsDir() {
        return assetsDir;
    }
}
