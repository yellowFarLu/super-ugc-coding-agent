package com.dimension.codeassistant.context;

import java.util.List;

import com.dimension.codeassistant.context.model.CursorContext;
import com.dimension.codeassistant.context.model.InsertResult;
import com.dimension.codeassistant.context.model.Position;
import com.dimension.codeassistant.context.model.ProjectSymbol;
import com.dimension.codeassistant.context.model.RegisterResult;
import com.dimension.codeassistant.context.model.Selection;
import com.dimension.codeassistant.context.model.UiRegistration;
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

    RegisterResult registerPsdUi(UiRegistration registration);

    boolean unregisterVariable(String name);

    String getDocument();

    /** 当前工作范围（剧情/函数/UI界面），无则空串。 */
    default String getScope() {
        return "";
    }

    /** 设置当前工作范围。 */
    default void setScope(String scope) {
        /* no-op default */
    }
}
