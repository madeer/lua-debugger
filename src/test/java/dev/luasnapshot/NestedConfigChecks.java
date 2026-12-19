package dev.luasnapshot;

import java.nio.file.*;
import java.util.*;

public final class NestedConfigChecks {
    public static void main(String[] args) throws Exception {
        Path project=Files.createTempDirectory("lua-nested-config-").toRealPath();
        Path lua=Files.createDirectories(project.resolve("module/src/main/resources/lua"));
        Path config=Files.createDirectory(lua.resolve("config"));
        Files.createDirectories(lua.resolve("quota"));
        try {
            Files.writeString(lua.resolve("quota/check.lua"),"return ARGV[1]");
            Files.writeString(project.resolve("other.lua"),"return KEYS[1]");
            Files.writeString(config.resolve("lua-snapshot.json"),"""
                    {"root":".","scripts":{"quota/check.lua":{"title":"Shared","argv":["quantity"]}},
                     "fields":{"quantity":{"label":"数量","default":"20"}}}
                    """);
            var all=Schema.scan(project);
            var shared=all.stream().filter(s->s.root().resolve(s.script()).equals(lua.resolve("quota/check.lua"))).findFirst().orElseThrow();
            if(all.size()!=2 || !shared.title().equals("Shared") || !shared.root().equals(lua)
                    || !shared.script().equals("quota/check.lua") || !shared.build(Map.of(),true).argv().equals(List.of("20")))
                throw new AssertionError("config/lua-snapshot.json not applied to sibling Lua directories");
            if(!Schema.scan(lua).getFirst().equals(shared)) throw new AssertionError("Opening the Lua root changed config resolution");
            Files.writeString(lua.resolve("lua-snapshot.json"),"""
                    {"scripts":{"quota/check.lua":{"title":"Direct"}}}
                    """);
            if(!Schema.scan(lua).getFirst().title().equals("Direct")) throw new AssertionError("Direct config priority changed");
            Files.delete(lua.resolve("lua-snapshot.json"));
            Files.writeString(config.resolve("lua-snapshot.json"),"{\"root\":\"..\"}");
            try {Schema.scan(lua);throw new AssertionError("Accepted root outside Lua directory");}
            catch(java.io.IOException expected){}
            System.out.println("Nested config discovery, Lua-relative paths, defaults, priority and root boundary OK");
        } finally {
            try(var paths=Files.walk(project)) {
                for(Path path:paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }
}
