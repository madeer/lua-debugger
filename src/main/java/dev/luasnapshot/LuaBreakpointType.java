package dev.luasnapshot;

import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.fileTypes.PlainTextFileType;
import com.intellij.openapi.fileTypes.UnknownFileType;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.xdebugger.XExpression;
import com.intellij.xdebugger.XSourcePosition;
import com.intellij.xdebugger.breakpoints.XBreakpointType;
import com.intellij.xdebugger.breakpoints.XLineBreakpointType;
import com.intellij.xdebugger.breakpoints.XLineBreakpointTypeBase;
import com.intellij.xdebugger.evaluation.EvaluationMode;
import com.intellij.xdebugger.evaluation.XDebuggerEditorsProvider;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * 为 .lua 文件提供行断点支持；若其他 Lua 插件已接管同一行断点，自动避让避免侧边栏弹出重复选择框。
 */
public final class LuaBreakpointType extends XLineBreakpointTypeBase {
    static final String ID = "lua-snapshot-line";
    static final XDebuggerEditorsProvider EDITORS = new LuaEditorsProvider();
    private static final ThreadLocal<Boolean> CHECKING_OTHERS = ThreadLocal.withInitial(() -> Boolean.FALSE);

    public LuaBreakpointType() {
        super(ID, "Lua Line Breakpoints", EDITORS);
    }

    @Override
    public boolean canPutAt(@NotNull VirtualFile file, int line, @NotNull Project project) {
        if (!"lua".equalsIgnoreCase(file.getExtension())) return false;
        if (otherLuaBreakpointHandles(file, line, project)) return false;
        Document doc = FileDocumentManager.getInstance().getDocument(file);
        if (doc == null || line < 0 || line >= doc.getLineCount()) return true;
        String text = doc.getText(new com.intellij.openapi.util.TextRange(
                doc.getLineStartOffset(line), doc.getLineEndOffset(line))).trim();
        return !text.isEmpty() && !text.startsWith("--");
    }

    private boolean otherLuaBreakpointHandles(VirtualFile file, int line, Project project) {
        if (Boolean.TRUE.equals(CHECKING_OTHERS.get())) return false;
        CHECKING_OTHERS.set(Boolean.TRUE);
        try {
            for (XBreakpointType<?, ?> type : XBreakpointType.EXTENSION_POINT_NAME.getExtensionList()) {
                if (type != this && type instanceof XLineBreakpointType<?> lineType
                        && lineType.canPutAt(file, line, project)) {
                    return true;
                }
            }
            return false;
        } finally {
            CHECKING_OTHERS.set(Boolean.FALSE);
        }
    }

    static final class LuaEditorsProvider extends XDebuggerEditorsProvider {
        @Override
        public @NotNull FileType getFileType() {
            FileType ft = FileTypeManager.getInstance().getFileTypeByExtension("lua");
            return ft == UnknownFileType.INSTANCE ? PlainTextFileType.INSTANCE : ft;
        }

        @Override
        public @NotNull Document createDocument(@NotNull Project project, @NotNull XExpression expression,
                                                @Nullable XSourcePosition sourcePosition, @NotNull EvaluationMode mode) {
            return EditorFactory.getInstance().createDocument(expression.getExpression());
        }
    }
}
