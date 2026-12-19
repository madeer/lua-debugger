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
import java.io.*;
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
        var emmy=Objects.requireNonNull(PluginManagerCore.getPlugin(PluginId.getId("com.tang")),"EmmyLua 插件未启用");
        Path module=emmy.getPluginPath().resolve("debugger/mobdebug/mobdebug.lua");
        if(!Files.isRegularFile(module)) throw new IllegalStateException("找不到 EmmyLua MobDebug 模块："+module);
        try {
            // EmmyLua 1.4.26 在 Windows 上会把原生路径直接拼入 Lua 字符串。
            // 通过会话文件传递实际路径，避免 Lua 解析反斜杠后丢失目录分隔符。
            Files.writeString(session.directory.resolve("mobdebug-path"),module.toString().replace('\\','/')+"\n");
        } catch(IOException e) { throw new UncheckedIOException("无法准备 EmmyLua 调试模块路径",e); }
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
