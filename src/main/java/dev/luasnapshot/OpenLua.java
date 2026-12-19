package dev.luasnapshot;

import com.intellij.openapi.actionSystem.*;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.wm.ToolWindowManager;
import org.jetbrains.annotations.NotNull;

public final class OpenLua extends DumbAwareAction {
    @Override public @NotNull ActionUpdateThread getActionUpdateThread() {return ActionUpdateThread.BGT;}
    @Override public void update(@NotNull AnActionEvent e) {
        var f=e.getData(CommonDataKeys.VIRTUAL_FILE);
        e.getPresentation().setEnabledAndVisible(e.getProject()!=null && f!=null && "lua".equalsIgnoreCase(f.getExtension()));
    }
    @Override public void actionPerformed(@NotNull AnActionEvent e) {
        var f=e.getData(CommonDataKeys.VIRTUAL_FILE);
        var tool=ToolWindowManager.getInstance(e.getProject()).getToolWindow(LuaWindow.ID);
        if(tool!=null && f!=null) tool.activate(()->{
            for(var content:tool.getContentManager().getContents())
                if(content.getComponent() instanceof DebugPanel panel) panel.refresh(f.toNioPath());
        });
    }
}
