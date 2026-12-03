package com.dimension.codeassistant.context.model;

import java.util.List;

/** PSD 生成 UI 及其真实切图在编辑器工程中的注册信息。 */
public record UiRegistration(
        String name,
        int width,
        int height,
        String assetDirectory,
        List<Asset> assets) {

    public UiRegistration {
        assets = List.copyOf(assets == null ? List.of() : assets);
    }

    public record Asset(String name, String path) {
    }
}
