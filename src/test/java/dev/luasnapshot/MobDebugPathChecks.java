package dev.luasnapshot;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** 复现 EmmyLua 将 Windows 原生路径直接拼入 Lua 字符串后，调试模块仍应正常加载。 */
public final class MobDebugPathChecks {
    public static void main(String[] args) throws Exception {
        Path runtime=Path.of(args[0]).toAbsolutePath();
        Path module=Path.of(args[1]).resolve("debugger/mobdebug/mobdebug.lua");
        Path root=Files.createTempDirectory("mobdebug-path-");
        try {
            Path copy=Files.createDirectories(root.resolve("new tools' directory/debugger/mobdebug")).resolve("mobdebug.lua");
            Files.copy(module,copy);
            // 与新旧 EmmyLua 的 -e 参数一致：新版返回反斜杠，旧版返回正斜杠。
            for(boolean nativePath:List.of(true,false)) {
                String emmy=Path.of(args[1]).toAbsolutePath().toString();
                if(!nativePath) emmy=emmy.replace('\\','/');
                emmy+="/debugger/mobdebug";
                for(boolean nativeFile:List.of(true,false)) {
                    String path=copy.toString();
                    if(!nativeFile) path=path.replace('\\','/');
                    Files.writeString(root.resolve("mobdebug-path"),path+"\n");
                    String code="package.path = package.path .. ';"+emmy+"/?.lua;' "
                            +"local mob=require('mobdebug') assert(mob._NAME=='mobdebug') "
                            +"assert(debug.getinfo(mob.connect,'S').source:gsub('\\\\','/'):match('/runtime/lua/mobdebug%.lua$')) "
                            +"print('MobDebug path OK')";
                    ProcessBuilder pb=new ProcessBuilder(runtime.resolve("lua.exe").toString(),"-e",code)
                            .directory(root.toFile()).redirectErrorStream(true);
                    pb.environment().keySet().removeIf(k->k.toUpperCase(Locale.ROOT).startsWith("LUA_"));
                    Process process=pb.start();
                    try {
                        if(!process.waitFor(10,TimeUnit.SECONDS)) throw new AssertionError("MobDebug load timeout");
                        String output=new String(process.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
                        if(process.exitValue()!=0 || !output.contains("MobDebug path OK")) throw new AssertionError(output);
                    } finally { process.destroyForcibly(); }
                }
            }
            System.out.println("MobDebug loads with native/normalized EmmyLua paths and spaces/quotes in module path OK");
        } finally {
            try(var paths=Files.walk(root)) {
                for(Path path:paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }
}
