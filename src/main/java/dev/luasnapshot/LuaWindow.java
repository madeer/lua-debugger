package dev.luasnapshot;

import com.intellij.openapi.project.*;
import com.intellij.openapi.wm.*;
import com.intellij.ui.content.ContentFactory;
import org.jetbrains.annotations.NotNull;

public final class LuaWindow implements ToolWindowFactory, DumbAware {
    static final String ID="Lua Debugger";

    @Override public void createToolWindowContent(@NotNull Project project,@NotNull ToolWindow tool) {
        DebugPanel panel=new DebugPanel(project);
        var content=ContentFactory.getInstance().createContent(panel,"",false);
        content.setDisposer(panel);
        tool.getContentManager().addContent(content);
        panel.refresh(null);
    }
}
