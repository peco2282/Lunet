@echo off
rem Makes bin\lunet.exe with nothing but a C compiler. See docs/NATIVE.md
setlocal
cd /d "%~dp0.."
set "compiler=%LUNET_CC%"
for %%c in (clang gcc) do if not defined compiler where /q %%c && set "compiler=%%c"
if not defined compiler where /q zig && set "compiler=zig cc"
if not defined compiler (
    echo No C compiler found; install clang or gcc, or set LUNET_CC to one 1>&2
    exit /b 1
)
if not exist bin\stdlib mkdir bin\stdlib
echo 1/2 bootstrap/lunet.c
%compiler% -std=gnu11 -O1 -ffp-contract=off -fno-math-errno -w bootstrap/lunet.c -o bin/first.exe -lshell32 || exit /b 1
copy /y languages\Lunet.runtime\src\lunet\runtime\lunet.c bin\ >nul
copy /y stdlib\*.ln bin\stdlib\ >nul
echo 2/2 compiler/lunet.ln
bin\first.exe --allow-files --allow-run --machine compiler/machine.c --native bin/lunet.exe compiler/lunet.ln || exit /b 1
del bin\first.exe
echo bin\lunet.exe
