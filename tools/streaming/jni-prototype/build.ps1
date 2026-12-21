# Builds the isolated P1 JNI prototype: ARMv7 .so, host policy tests and a debug-signed probe APK.
# It reads the production libonnxruntime.so as a link/copy input but never writes to app/.
$ErrorActionPreference = 'Stop'
$here = $PSScriptRoot
$repo = (Resolve-Path (Join-Path $here '..\..\..')).Path
$sdk = Join-Path $repo '.toolchain\android-sdk'
$ndkBin = Join-Path $sdk 'ndk\27.2.12479018\toolchains\llvm\prebuilt\windows-x86_64\bin'
$buildTools = Join-Path $sdk 'build-tools\35.0.0'
$androidJar = Join-Path $sdk 'platforms\android-35\android.jar'
$jdk = Join-Path $repo '.toolchain\jdk17'
$javac = Join-Path $jdk 'bin\javac.exe'
$java = Join-Path $jdk 'bin\java.exe'
$jar = Join-Path $jdk 'bin\jar.exe'
$out = Join-Path $repo '.cache\piper-streaming\jni-prototype'
$ortHeaders = Join-Path $repo '.cache\onnxruntime-1.28.2\include'
$ortLib = Join-Path $repo 'app\src\main\jniLibs\armeabi-v7a'
New-Item -ItemType Directory -Force -Path $out | Out-Null
$out = (Resolve-Path $out).Path

Write-Host '[1/6] ARMv7 JNI shared library'
$nativeLog = Join-Path $out 'build-native.log'
& (Join-Path $ndkBin 'clang++.exe') --target=armv7a-linux-androideabi24 -fPIC -shared -O2 -std=c++17 `
    -fexceptions -frtti -I $ortHeaders -I (Join-Path $here 'native') `
    -o (Join-Path $out 'libpiper_streaming_jni.so') (Join-Path $here 'native\piper_streaming_jni.cpp') `
    -L $ortLib -lonnxruntime -llog -landroid -static-libstdc++ `
    '-Wl,-soname,libpiper_streaming_jni.so' '-Wl,--no-undefined' 2>&1 | Tee-Object $nativeLog
if ($LASTEXITCODE -ne 0) { throw 'native compile failed' }

Write-Host '[2/6] Java API and device harness'
$classes = Join-Path $out 'classes'
$dex = Join-Path $out 'dex'
Remove-Item -Recurse -Force $classes, $dex -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force -Path $classes, $dex | Out-Null
$sources = @()
$sources += Get-ChildItem (Join-Path $here 'java') -Recurse -Filter '*.java' | ForEach-Object FullName
$sources += Get-ChildItem (Join-Path $here 'harness') -Recurse -Filter '*.java' | ForEach-Object FullName
& $javac '-J-Duser.language=en' -encoding UTF-8 --release 8 -Xlint:all -classpath $androidJar -d $classes $sources 2>&1 |
    Tee-Object (Join-Path $out 'build-java.log')
if ($LASTEXITCODE -ne 0) { throw 'javac failed' }
& $jar cf (Join-Path $out 'probe-classes.jar') -C $classes .
if ($LASTEXITCODE -ne 0) { throw 'jar failed' }
$env:JAVA_HOME = $jdk
$env:PATH = "$jdk\bin;$env:PATH"
& cmd.exe /c "`"$buildTools\d8.bat`" --release --min-api 24 --lib `"$androidJar`" --output `"$dex`" `"$out\probe-classes.jar`"" 2>&1 |
    Tee-Object (Join-Path $out 'build-dex.log')
if ($LASTEXITCODE -ne 0) { throw 'd8 failed' }

Write-Host '[3/6] Host thermal policy tests'
$hostClasses = Join-Path $out 'host-test-classes'
Remove-Item -Recurse -Force $hostClasses -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force -Path $hostClasses | Out-Null
& $javac '-J-Duser.language=en' -encoding UTF-8 --release 8 -cp $classes -d $hostClasses `
    (Join-Path $here 'tests\ThermalGovernorTest.java') 2>&1 | Tee-Object (Join-Path $out 'build-test.log')
if ($LASTEXITCODE -ne 0) { throw 'host test compile failed' }
& $java -cp "$classes;$hostClasses" ThermalGovernorTest 2>&1 | Tee-Object (Join-Path $out 'thermal-test.log')
if ($LASTEXITCODE -ne 0) { throw 'host policy test failed' }

Write-Host '[4/6] Package resources and native libraries'
$base = Join-Path $out 'base-unaligned.apk'
$stage = Join-Path $out 'apk-stage'
Remove-Item -Recurse -Force $stage -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force -Path (Join-Path $stage 'lib\armeabi-v7a') | Out-Null
& (Join-Path $buildTools 'aapt2.exe') link -o $base -I $androidJar --manifest (Join-Path $here 'AndroidManifest.xml') 2>&1 |
    Tee-Object (Join-Path $out 'build-aapt.log')
if ($LASTEXITCODE -ne 0) { throw 'aapt2 link failed' }
Copy-Item (Join-Path $ortLib 'libonnxruntime.so') (Join-Path $stage 'lib\armeabi-v7a\libonnxruntime.so')
Copy-Item (Join-Path $out 'libpiper_streaming_jni.so') (Join-Path $stage 'lib\armeabi-v7a\libpiper_streaming_jni.so')
$unaligned = Join-Path $out 'probe-unaligned.apk'
Copy-Item $base $unaligned -Force
& $jar uf $unaligned -C $dex classes.dex -C $stage lib
if ($LASTEXITCODE -ne 0) { throw 'apk jar update failed' }

Write-Host '[5/6] Align and sign debug probe APK'
$aligned = Join-Path $out 'probe-aligned.apk'
$final = Join-Path $out 'piper-jni-p1-probe.apk'
& (Join-Path $buildTools 'zipalign.exe') -f -p 4 $unaligned $aligned
if ($LASTEXITCODE -ne 0) { throw 'zipalign failed' }
$keystore = Join-Path $env:USERPROFILE '.android\debug.keystore'
if (-not (Test-Path $keystore)) { throw "missing Android debug keystore: $keystore" }
& cmd.exe /c "`"$buildTools\apksigner.bat`" sign --ks `"$keystore`" --ks-pass pass:android --key-pass pass:android --ks-key-alias androiddebugkey --min-sdk-version 24 --out `"$final`" `"$aligned`"" 2>&1 |
    Tee-Object (Join-Path $out 'build-sign.log')
if ($LASTEXITCODE -ne 0) { throw 'apksigner failed' }

Write-Host '[6/6] Hashes'
Get-FileHash $final, (Join-Path $out 'libpiper_streaming_jni.so'), (Join-Path $ortLib 'libonnxruntime.so') -Algorithm SHA256 |
    Format-Table Hash, Path -AutoSize
