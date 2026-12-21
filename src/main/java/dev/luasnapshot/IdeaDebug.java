package dev.luasnapshot;

import com.intellij.execution.ExecutionException;
import com.intellij.ide.plugins.PluginManagerCore;
import com.intellij.openapi.extensions.PluginId;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.IconLoader;
import com.intellij.xdebugger.*;
import com.intellij.xdebugger.breakpoints.SuspendPolicy;
import com.intellij.xdebugger.breakpoints.XLineBreakpoint;
import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import org.jetbrains.annotations.NotNull;

final class IdeaDebug {
    static Path runtime() {
        return Objects.requireNonNull(PluginManagerCore.getPlugin(PluginId.getId("dev.luasnapshot.debugger")))
                .getPluginPath().resolve("runtime");
    }

    static List<Session.Breakpoint> lines(Project project) {
        var list = new ArrayList<Session.Breakpoint>();
        for (var bp : XDebuggerManager.getInstance(project).getBreakpointManager().getAllBreakpoints()) {
            if (bp instanceof XLineBreakpoint<?> line && line.isEnabled() && line.getSourcePosition() != null) {
                var file = line.getSourcePosition().getFile();
                if ("lua".equalsIgnoreCase(file.getExtension())) {
                    XExpression cond = line.getConditionExpression();
                    XExpression log = line.getLogExpressionObject();
                    list.add(new Session.Breakpoint(
                            file.getPath(),
                            line.getLine() + 1,
                            cond == null ? null : cond.getExpression(),
                            line.getSuspendPolicy() != SuspendPolicy.NONE,
                            log == null ? null : log.getExpression(),
                            line.isLogMessage(),
                            line.isTemporary()
                    ));
                }
            }
        }
        return list;
    }

    static void launch(Project project, Path runtime, Session session, String name) {
        try {
            var icon = IconLoader.getIcon("/icons/lua.svg", IdeaDebug.class);
            XDebuggerManager.getInstance(project).startSessionAndShowTab(
                    "Lua Debugger · " + name,
                    icon,
                    null,
                    false,
                    new XDebugProcessStarter() {
                        @Override
                        public @NotNull XDebugProcess start(@NotNull XDebugSession debugSession) throws ExecutionException {
                            try {
                                return new LuaDebugProcess(debugSession, runtime, session);
                            } catch (IOException e) {
                                throw new ExecutionException(I18n.t("debug.err.start", e.getMessage()), e);
                            }
                        }
                    });
        } catch (ExecutionException e) {
            throw new IllegalStateException(I18n.t("debug.err.session", e.getMessage()), e);
        }
    }
}
