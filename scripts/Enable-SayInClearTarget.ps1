# Run in a visible, standalone PowerShell 7 console hosted by conhost.exe.
# Applies to this session only. No profile or terminal settings are changed.
#Requires -Version 7.0
param([switch]$Launch)

if ($Launch) {
    $identity = [Security.Principal.WindowsIdentity]::GetCurrent()
    $principal = [Security.Principal.WindowsPrincipal]::new($identity)
    $conhost = Join-Path $env:SystemRoot 'System32/conhost.exe'
    $pwsh = Join-Path $PSHOME 'pwsh.exe'
    $command = '"{0}" -NoLogo -NoProfile -NoExit -File "{1}"' -f $pwsh, $PSCommandPath
    if (!$principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
        Start-Process $conhost -ArgumentList $command -WindowStyle Normal
        return
    }
    if (-not ('SayInClearLauncher' -as [type])) {
        Add-Type @'
using System;
using System.ComponentModel;
using System.Runtime.InteropServices;
using System.Text;
public static class SayInClearLauncher {
    [StructLayout(LayoutKind.Sequential)]
    struct Startup {
        public int Size;
        public IntPtr Reserved, Desktop, Title;
        public int X, Y, Width, Height, Columns, Rows, Fill, Flags;
        public short Show, Length;
        public IntPtr Reserved2, Input, Output, Error;
    }
    [StructLayout(LayoutKind.Sequential)]
    struct ProcessInfo { public IntPtr Process, Thread; public uint Pid, Tid; }
    [DllImport("advapi32.dll", SetLastError = true)]
    static extern bool CreateRestrictedToken(IntPtr token, uint flags, uint sidCount, IntPtr sids,
        uint privilegeCount, IntPtr privileges, uint restrictedCount, IntPtr restricted, out IntPtr result);
    [DllImport("advapi32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
    static extern bool CreateProcessAsUser(IntPtr token, string app, StringBuilder command, IntPtr processAttrs,
        IntPtr threadAttrs, bool inheritHandles, uint flags, IntPtr environment, string directory,
        ref Startup startup, out ProcessInfo info);
    [DllImport("kernel32.dll")]
    static extern bool CloseHandle(IntPtr handle);
    public static void Start(IntPtr token, string executable, string arguments, string directory) {
        const uint LuaToken = 4;
        const uint CreateNewConsole = 0x10;
        if (!CreateRestrictedToken(token, LuaToken, 0, IntPtr.Zero, 0, IntPtr.Zero, 0, IntPtr.Zero, out var reduced))
            throw new Win32Exception();
        try {
            var startup = new Startup { Size = Marshal.SizeOf<Startup>() };
            var command = new StringBuilder("\"" + executable + "\" " + arguments);
            if (!CreateProcessAsUser(reduced, executable, command, IntPtr.Zero, IntPtr.Zero, false,
                CreateNewConsole, IntPtr.Zero, directory, ref startup, out var info))
                throw new Win32Exception();
            CloseHandle(info.Thread);
            CloseHandle(info.Process);
        } finally { CloseHandle(reduced); }
    }
}
'@
    }
    [SayInClearLauncher]::Start($identity.AccessToken.DangerousGetHandle(), $conhost, $command, $PWD.ProviderPath)
    return
}

if ($Host.Name -ne 'ConsoleHost' -or [Console]::IsInputRedirected -or [Console]::IsOutputRedirected) {
    throw 'Run this script in a standalone PowerShell console.'
}
if (Get-EventSubscriber -SourceIdentifier SayIn.ClearTarget -ErrorAction SilentlyContinue) { return }
Import-Module PSReadLine -MinimumVersion 2.4.5 -ErrorAction Stop
if ([Security.Principal.WindowsPrincipal]::new([Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole(
    [Security.Principal.WindowsBuiltInRole]::Administrator)) {
    throw 'Open PowerShell as a standard user to enable the SayIn integration.'
}
if (-not ('SayInClearConsole' -as [type])) {
    Add-Type @'
using System;
using System.Runtime.InteropServices;
public static class SayInClearConsole {
    [DllImport("kernel32.dll")] public static extern IntPtr GetConsoleWindow();
    [DllImport("kernel32.dll")] public static extern uint GetConsoleProcessList([Out] uint[] ids, uint count);
    [DllImport("kernel32.dll")] public static extern ulong GetTickCount64();
    [DllImport("user32.dll")] public static extern IntPtr GetForegroundWindow();
    [DllImport("user32.dll")] public static extern bool IsWindowVisible(IntPtr window);
    public static bool OwnsForeground(IntPtr window) {
        return window != IntPtr.Zero && window == GetForegroundWindow() && IsWindowVisible(window)
            && GetConsoleProcessList(new uint[1], 1) == 1;
    }
}
'@
}
$console = [SayInClearConsole]::GetConsoleWindow()
if (-not [SayInClearConsole]::OwnsForeground($console)) {
    throw 'Only a focused standalone Windows Console with one PowerShell process is supported. Launch it with conhost.exe pwsh -NoProfile.'
}
$path = [IO.Path]::Combine($env:LOCALAPPDATA, 'SayIn', 'ClearTarget')
[void][IO.Directory]::CreateDirectory($path)
$global:SayInClearEditor = @{
    Directory = $path; Window = $console; Thread = 0; Ticket = $null
    Original = (Get-Command PSConsoleHostReadLine -CommandType Function -ErrorAction Stop).ScriptBlock
    Timer = [Timers.Timer]::new(300)
    Key = [Security.Cryptography.RandomNumberGenerator]::GetBytes(32)
}
$null = Register-ObjectEvent $global:SayInClearEditor.Timer Elapsed -SourceIdentifier SayIn.ClearTarget -Action {
    $editor = $global:SayInClearEditor
    if ($editor.Thread -ne [Threading.Thread]::CurrentThread.ManagedThreadId) { return }
    $now = [SayInClearConsole]::GetTickCount64()
    if ($editor.Ticket -and $editor.Ticket.Until -le $now) { $editor.Ticket = $null }
    if (-not [SayInClearConsole]::OwnsForeground($editor.Window)) {
        $editor.Ticket = $null
        return
    }
    $requestFile = [IO.Path]::Combine($editor.Directory, 'request.json')
    if (-not [IO.File]::Exists($requestFile)) { return }
    try {
        $lock = [IO.File]::Open([IO.Path]::Combine($editor.Directory, 'lock'), 'OpenOrCreate', 'Write', 'None')
    } catch [IO.IOException] { return }
    try {
        if (-not [IO.File]::Exists($requestFile) -or [IO.FileInfo]::new($requestFile).Length -gt 4096) { return }
        $request = ConvertFrom-Json -InputObject ([IO.File]::ReadAllText($requestFile)) -AsHashtable -ErrorAction Stop
        if ($request.window -ne $editor.Window.ToInt64() -or $request.id -cnotmatch '^[0-9a-f-]{36}$') { return }
        $lease = [IO.Path]::Combine($editor.Directory, $request.id + '.lease')
        if (-not [IO.File]::Exists($lease)) { return }
        $reply = @{ id = $request.id; status = 'expired' }
        [IO.File]::Delete($requestFile)
        if ($request.until -gt [SayInClearConsole]::GetTickCount64() -and [SayInClearConsole]::OwnsForeground($editor.Window)) {
            $reply.status = 'changed'
            $buffer = ''; $cursor = 0
            [Microsoft.PowerShell.PSConsoleReadLine]::GetBufferState([ref]$buffer, [ref]$cursor)
            $bytes = [Text.Encoding]::Unicode.GetBytes($buffer)
            try { $digest = [Convert]::ToBase64String([Security.Cryptography.HMACSHA256]::HashData($editor.Key, $bytes)) }
            finally { [Array]::Clear($bytes) }
            if ($null -eq $request.token) {
                $editor.Ticket = $null
                if ($buffer.Length -eq 0) { $reply.status = 'already_empty' }
                else {
                    $reply.token = [guid]::NewGuid().ToString()
                    $editor.Ticket = @{ Token = $reply.token; Digest = $digest; Until = $now + 17000 }
                    $reply.status = 'ready'
                }
            } else {
                $ticket = $editor.Ticket
                $editor.Ticket = $null
                if ($ticket -and $ticket.Token -ceq $request.token -and $ticket.Digest -ceq $digest -and
                    $ticket.Until -gt [SayInClearConsole]::GetTickCount64() -and
                    $request.until -gt [SayInClearConsole]::GetTickCount64() -and
                    [IO.File]::Exists($lease) -and [SayInClearConsole]::OwnsForeground($editor.Window) -and
                    -not [Console]::KeyAvailable) {
                    [Microsoft.PowerShell.PSConsoleReadLine]::Replace(0, $buffer.Length, '')
                    [Microsoft.PowerShell.PSConsoleReadLine]::GetBufferState([ref]$buffer, [ref]$cursor)
                    $reply.status = if ($buffer.Length -eq 0) { 'cleared' } else { 'unknown' }
                }
            }
        }
        [IO.File]::WriteAllText([IO.Path]::Combine($editor.Directory, 'response.json'), (ConvertTo-Json $reply -Compress))
    } finally {
        $lock.Dispose()
    }
}
function global:PSConsoleHostReadLine {
    $editor = $global:SayInClearEditor
    $editor.Ticket = $null
    $editor.Thread = [Threading.Thread]::CurrentThread.ManagedThreadId
    try { & $editor.Original }
    finally { $editor.Thread = 0; $editor.Ticket = $null }
}
$global:SayInClearEditor.Timer.Start()
Write-Host 'SayIn clear enabled for this PowerShell session.'
