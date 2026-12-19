package dev.luasnapshot;

import com.intellij.execution.*;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.ide.plugins.PluginManagerCore;
import com.intellij.openapi.extensions.PluginId;
import com.intellij.openapi.project.Project;
import com.intellij.xdebugger.XDebuggerManager;
import com.intellij.xdebugger.breakpoints.XLineBreakpoint;
import com.tang.intellij.lua.debugger.DebuggerType;
import com.tang.intellij.lua.debugger.app.*;
import java.nio.file.*;
import java.util.*;

final class IdeaDebug {
    static Path runtime() {
        return Objects.requireNonNull(PluginManagerCore.getPlugin(PluginId.getId("dev.luasnapshot.debugger")))
                .getPluginPath().resolve("runtime");
    }

    static List<Session.Breakpoint> lines(Project project) {
        var list=new ArrayList<Session.Breakpoint>();
        for(var bp:XDebuggerManager.getInstance(project).getBreakpointManager().getAllBreakpoints()) {
            if(bp instanceof XLineBreakpoint<?> line && line.isEnabled() && line.getSourcePosition()!=null) {
                var file=line.getSourcePosition().getFile();
                if("lua".equalsIgnoreCase(file.getExtension()))
                    list.add(new Session.Breakpoint(file.getPath(),line.getLine()+1));
            }
        }
        return list;
    }
    static void launch(Project project, Path runtime,Session session,String name) {
        var factory=LuaAppConfigurationType.getInstance().getFactory();
        var settings=RunManager.getInstance(project).createConfiguration("Lua Debugger · "+name,factory);
        LuaAppRunConfiguration config=(LuaAppRunConfiguration)settings.getConfiguration();
        config.setProgram(runtime.resolve("lua.exe").toString());
        config.setWorkingDir(session.directory.toString());
        config.setFile(runtime.resolve("launch.lua").toString().replace('\\','/'));
        config.setDebuggerType(DebuggerType.Mob);
        config.setCharset("UTF-8");
        config.setShowConsole(false);
        config.setBeforeRunTasks(List.of());
        ProgramRunnerUtil.executeConfiguration(settings,DefaultDebugExecutor.getDebugExecutorInstance());
    }
}
