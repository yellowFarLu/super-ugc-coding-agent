package com.dimension.codeassistant.template;

/**
 * 模板声明的工程变量：名称与初始值都来自已解析的参数。
 */
public record VariableDeclaration(String nameParam, String type, String initialValueParam) {
}
