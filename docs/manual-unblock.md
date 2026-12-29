# Lifting SABI-VPN's network block by hand

You normally never need this: **Settings → Reset network** in the Windows app runs the same thing, and downloading SABI-VPN again to press it works even after you have deleted it. This page is for a PC where SABI-VPN cannot be run at all.

Open PowerShell **as administrator** and run the two blocks in order. The first removes SABI-VPN's own filters and says how many it found (none is fine). If one cannot be removed it stops and says so, which usually means this PowerShell is not running as administrator.

```powershell
$wfp = Add-Type -PassThru -Namespace RelayManual -Name Wfp -MemberDefinition @'
[DllImport("fwpuclnt.dll")] public static extern uint FwpmEngineOpen0(IntPtr server, uint authn, IntPtr identity, IntPtr session, out IntPtr engine);
[DllImport("fwpuclnt.dll")] public static extern uint FwpmFilterDeleteByKey0(IntPtr engine, ref Guid key);
[DllImport("fwpuclnt.dll")] public static extern uint FwpmEngineClose0(IntPtr engine);
'@
$engine = [IntPtr]::Zero
if ($wfp::FwpmEngineOpen0([IntPtr]::Zero, [uint32]::MaxValue, [IntPtr]::Zero, [IntPtr]::Zero, [ref]$engine) -ne 0) { throw 'Could not open the Windows filtering engine.' }
$removed = 0
$stuck = 0
foreach ($i in 0..63) {
    [Guid]$key = '6d0a1c5e-3b7f-4e52-b0{0:x2}-0052656c6179' -f $i
    $code = $wfp::FwpmFilterDeleteByKey0($engine, [ref]$key)
    if ($code -eq 0) { $removed++ } elseif ($code -ne 2150760451 -and $code -ne 2150760456) { $stuck++ }
}
[void]$wfp::FwpmEngineClose0($engine)
if ($stuck) { throw "$stuck of SABI-VPN's filters could not be removed. Is this PowerShell running as administrator?" }
Remove-Item -LiteralPath 'HKLM:\SOFTWARE\SABI-VPN\Hold' -Recurse -ErrorAction SilentlyContinue
"Removed $removed of SABI-VPN's filters."
```

The second puts Windows Firewall back.

```powershell
Set-NetFirewallProfile -Profile Domain,Private,Public -DefaultOutboundAction NotConfigured
Remove-NetFirewallRule -Group 'SABI-VPN kill switch' -ErrorAction SilentlyContinue
Remove-Item 'HKLM:\SOFTWARE\SABI-VPN\KillSwitch' -Recurse -ErrorAction SilentlyContinue
```

SABI-VPN saves your previous firewall setting under that registry key and normally puts it back exactly; `NotConfigured` is the Windows default. The "Internet only through SABI-VPN" lock is a value in the same key, so removing the key turns it off as well. If this PC blocked outbound traffic by default before SABI-VPN, set that again in your firewall manager afterwards.
