# Optional rebuild. Run from x64 Native Tools Developer PowerShell (MSVC).
$ErrorActionPreference = 'Stop'
$bin = Join-Path $PSScriptRoot 'runtime'
$b = Join-Path $PSScriptRoot "build\native-$([guid]::NewGuid().ToString('N'))"
New-Item -ItemType Directory -Force $b | Out-Null
function Get-VerifiedSource {
    param($Name,$Url,$Hash)
    $file = Join-Path $b "$Name.tar.gz"
    Invoke-WebRequest -Uri $Url -OutFile $file
    if ((Get-FileHash $file -Algorithm SHA256).Hash -ne $Hash) { throw "$Name SHA256 mismatch" }
    & tar.exe -xzf $file -C $b
    if ($LASTEXITCODE) { throw "Extraction failed for $Name" }
}
Get-VerifiedSource lua 'https://www.lua.org/ftp/lua-5.1.5.tar.gz' '2640fc56a795f29d28ef15e13c34a47e223960b0240e8cb0a82d9b0738695333'
Get-VerifiedSource socket 'https://codeload.github.com/lunarmodules/luasocket/tar.gz/refs/tags/v3.1.0' 'bf033aeb9e62bcaa8d007df68c119c966418e8c9ef7e4f2d7e96bddeca9cca6e'
Get-VerifiedSource cjson 'https://codeload.github.com/openresty/lua-cjson/tar.gz/refs/tags/2.1.0.14' '14cac5c7a4520b33449a1fc961344556b8b6a2a2c6b739b0e46e3002e6e605bc'
Push-Location $b
try {
$source="$b\lua-5.1.5\src"
function Invoke-SnapshotCompiler {
    & cl.exe /nologo /O2 /MD /D_CRT_SECURE_NO_WARNINGS "/I$source" @args
    if ($LASTEXITCODE) {throw "build failed"}
}
$files=(Get-ChildItem "$source\*.c" -Exclude lua.c,luac.c,print.c).FullName
Invoke-SnapshotCompiler /LD /DLUA_BUILD_AS_DLL $files "/Fe$bin\lua51.dll" /link /IMPLIB:lua51.lib
Invoke-SnapshotCompiler /DLUA_BUILD_AS_DLL "$source\lua.c" lua51.lib "/Fe$bin\lua.exe"
New-Item -ItemType Directory -Force "$bin\lua","$bin\socket" | Out-Null
$socket="$b\luasocket-3.1.0\src"
$files=(Get-ChildItem "$socket\*.c" -Exclude serial.c,unix*.c,usocket.c,mime.c).FullName
Invoke-SnapshotCompiler /LD /DLUA_BUILD_AS_DLL $files lua51.lib ws2_32.lib "/Fe$bin\socket\core.dll" /link /IMPLIB:socket.lib /export:luaopen_socket_core
Copy-Item "$socket\socket.lua" "$bin\lua\socket.lua"
$c="$b\lua-cjson-2.1.0.14"
Invoke-SnapshotCompiler /LD /DLUA_BUILD_AS_DLL /DDISABLE_INVALID_NUMBERS /Dinline=__inline "$c\lua_cjson.c" "$c\strbuf.c" "$c\fpconv.c" lua51.lib "/Fe$bin\cjson.dll" /link /IMPLIB:cjson.lib /export:luaopen_cjson
& "$bin\lua.exe" -e 'print(_VERSION,require("socket")._VERSION,require("cjson")._VERSION)'
if ($LASTEXITCODE) { throw 'Runtime smoke test failed' }
} finally { Pop-Location }
