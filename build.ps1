param(
  [string]$Idea = $env:IDEA_HOME,
  [string]$Emmy = "$env:APPDATA\JetBrains\IntelliJIdea2025.3\plugins\IntelliJ-EmmyLua",
  [string]$SampleProject = '',
  [switch]$CheckDebug,
  [switch]$CheckProfiles
)
$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot
if (!$Idea) { throw 'Supply -Idea or set IDEA_HOME to the IntelliJ installation directory.' }
$jdk = "$Idea\jbr\bin"
$emmyJar = (Get-ChildItem "$Emmy\lib\EmmyLua-*.jar" | Where-Object Name -NotMatch 'searchableOptions' | Select-Object -First 1).FullName
if (!$emmyJar) { throw 'EmmyLua plugin required' }
$cp = "$Idea\lib\*;$Idea\lib\modules\*;$emmyJar"
$stage = "build\stage-$([guid]::NewGuid().ToString('N'))"
$plugin = "$stage\zip\lua-snapshot-debugger"
$classes = "$stage\classes"
New-Item -ItemType Directory -Force $classes,"$plugin\lib","$stage\tests",dist | Out-Null
function Invoke-SnapshotJavac {
  param($Source,$Output,$ClassPath)
  $files = (Get-ChildItem $Source -Recurse -Filter *.java).FullName
  & "$jdk\javac.exe" "-J-Duser.language=en" -proc:none -encoding UTF-8 --release 21 -classpath $ClassPath -d $Output $files
  if ($LASTEXITCODE) { throw 'Compilation failed' }
}
Invoke-SnapshotJavac src\main\java $classes $cp
Copy-Item src\main\resources\* $classes -Recurse
Copy-Item runtime "$plugin\runtime" -Recurse
Copy-Item licenses "$plugin\licenses" -Recurse
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
function Compress-SnapshotFolder($Source,$Target) {
  $root = (Resolve-Path $Source).Path.TrimEnd('\','/')
  $out = if ([IO.Path]::IsPathRooted($Target)) { $Target } else { [IO.Path]::GetFullPath((Join-Path $PSScriptRoot $Target)) }
  if (Test-Path -LiteralPath $out) { Remove-Item -LiteralPath $out -Force }
  $zip = [IO.Compression.ZipFile]::Open($out, [IO.Compression.ZipArchiveMode]::Create)
  try {
    foreach ($file in Get-ChildItem -LiteralPath $root -Recurse -File) {
      $entry = $file.FullName.Substring($root.Length + 1).Replace('\', '/')
      [void][IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $file.FullName, $entry)
    }
  } finally {
    $zip.Dispose()
  }
}
Compress-SnapshotFolder $classes "$plugin\lib\lua-snapshot-debugger.jar"
Invoke-SnapshotJavac src\test\java "$stage\tests" "$classes;$cp"
$legacyGson = Join-Path $Emmy 'lib\gson-2.8.6.jar'
if (Test-Path -LiteralPath $legacyGson) {
  & "$jdk\java.exe" -ea "-Dfile.encoding=UTF-8" -cp "$legacyGson;$stage\tests;$classes;$cp" dev.luasnapshot.ProfilesChecks
  if ($LASTEXITCODE) { throw 'Redis profile compatibility test failed with Gson 2.8.6' }
}
& "$jdk\java.exe" -ea "-Dfile.encoding=UTF-8" -cp "$stage\tests;$classes;$cp" dev.luasnapshot.MobDebugPathChecks (Resolve-Path "$plugin\runtime").Path $Emmy
if ($LASTEXITCODE) { throw 'MobDebug module path compatibility test failed' }
& "$jdk\java.exe" -ea "-Dsnapshot.test=true" "-Dfile.encoding=UTF-8" -cp "$stage\tests;$classes;$cp" dev.luasnapshot.Checks (Resolve-Path "$plugin\runtime").Path $SampleProject
if ($LASTEXITCODE) { throw 'Tests failed' }
if ($CheckDebug -or $CheckProfiles) {
  # 单独组装测试实例，避免将测试启动器或 IDE 配置放入安装包。
  $box = [IO.Path]::GetFullPath("$PSScriptRoot\$stage\sandbox")
  $testPlugin = "$box\plugins\lua-snapshot-debugger"
  New-Item -ItemType Directory "$box\config","$box\project","$testPlugin\lib" -Force | Out-Null
  Copy-Item $Emmy "$box\plugins\IntelliJ-EmmyLua" -Recurse
  Copy-Item "$plugin\runtime" $testPlugin -Recurse
  Copy-Item examples\* "$box\project"
  Copy-Item $classes "$box\classes" -Recurse
  Copy-Item "$stage\tests\dev\luasnapshot\DebugChecks*.class" "$box\classes\dev\luasnapshot"
  Copy-Item "$stage\tests\dev\luasnapshot\ProfileUiChecks*.class" "$box\classes\dev\luasnapshot"
  $descriptor = [xml](Get-Content "$box\classes\META-INF\plugin.xml" -Raw -Encoding UTF8)
  $starter = $descriptor.CreateElement('appStarter')
  $starter.SetAttribute('id','luaSnapshotCheck')
  $starter.SetAttribute('implementation',$(if($CheckProfiles){'dev.luasnapshot.ProfileUiChecks'}else{'dev.luasnapshot.DebugChecks'}))
  $null = $descriptor.'idea-plugin'.extensions.AppendChild($starter)
  $descriptor.Save("$box\classes\META-INF\plugin.xml")
  Compress-SnapshotFolder "$box\classes" "$testPlugin\lib\lua-snapshot-debugger.jar"
  $launch = (Get-Content "$Idea\product-info.json" -Raw -Encoding UTF8 | ConvertFrom-Json).launch[0]
  $boot = ($launch.bootClassPathJarNames | ForEach-Object { "$Idea\lib\$_" }) -join ';'
  $vm = $launch.additionalJvmArguments | ForEach-Object { $_.Replace('%IDE_HOME%',$Idea) }
  & "$jdk\java.exe" @vm "--add-opens=java.base/sun.nio.fs=ALL-UNNAMED" "-Didea.home.path=$Idea" "-Djava.awt.headless=true" "-Dsplash=false" `
    "-Didea.config.path=$box\config" "-Didea.system.path=$box\system" "-Didea.log.path=$box\log" "-Didea.plugins.path=$box\plugins" `
    -cp $boot com.intellij.idea.Main luaSnapshotCheck "$box\project"
  if ($LASTEXITCODE) { throw "Debug tests failed. See $box\log\idea.log" }
}
Compress-SnapshotFolder "$stage\zip" "$stage\plugin.zip"
$version = ([xml](Get-Content src/main/resources/META-INF/plugin.xml -Raw -Encoding UTF8)).'idea-plugin'.version
Copy-Item "$stage\plugin.zip" "dist\lua-snapshot-debugger-$version.zip" -Force
Write-Output "Built $PSScriptRoot\dist\lua-snapshot-debugger-$version.zip"

