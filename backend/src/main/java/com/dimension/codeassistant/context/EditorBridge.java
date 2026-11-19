package com.dimension.codeassistant.context;

import java.util.List;

import com.dimension.codeassistant.context.model.CursorContext;
import com.dimension.codeassistant.context.model.InsertResult;
import com.dimension.codeassistant.context.model.Position;
import com.dimension.codeassistant.context.model.ProjectSymbol;
import com.dimension.codeassistant.context.model.RegisterResult;
import com.dimension.codeassistant.context.model.Selection;
import com.dimension.codeassistant.context.model.VariableSpec;

/**
 * 真实编辑器宿主契约。生产实现必须连接本地 editor-host，禁止内存假实现。
 */
public interface EditorBridge {

    CursorContext getCursorContext();

    Selection getSelection();

    List<ProjectSymbol> listProjectSymbols();

    InsertResult insertAt(Position position, String code);

    InsertResult replaceRange(Position start, Position end, String code);

    RegisterResult registerVariable(VariableSpec spec);

    boolean unregisterVariable(String name);

    String getDocument();
}
