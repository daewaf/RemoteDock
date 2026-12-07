using System.Diagnostics;
using System.Net;
using System.Net.NetworkInformation;
using System.Security.AccessControl;
using System.Security.Cryptography;
using System.Security.Principal;
using System.Text;
using Microsoft.VisualBasic.FileIO;
using Microsoft.Win32;

namespace RemoteDock.Desktop;

internal sealed record HostProfile(string Tunnel, string Local, string Endpoint)
{
    internal static async Task AllowSession(IPAddress local, IPAddress peer)
    {
        if (!IsUnicast(local.ToString()) || !IsUnicast(peer.ToString()) || local.Equals(peer))
            throw new ArgumentException("需要两个不同的 IPv4 地址。");
        string command = "$ErrorActionPreference='Stop';" +
            $"$local='{local}';$peer='{peer}';" +
            "foreach($spec in @(@('Files','TCP','53317'),@('SunTCP','TCP','47984,47989,48010'),@('SunUDP','UDP','47998-48000,48002,48010'))){" +
            "$id='RemoteDock-'+$spec[0]+'-'+$local+'-'+$peer;" +
            "if(!(Get-NetFirewallRule -Name $id -ErrorAction SilentlyContinue)){" +
            "New-NetFirewallRule -Name $id -DisplayName $id -Group RemoteDock -Direction Inbound -Action Allow " +
            "-Protocol $spec[1] -LocalPort ($spec[2].Split(',')) -LocalAddress $local -RemoteAddress $peer -Profile Any | Out-Null}}";
        var shell = Path.Combine(Environment.SystemDirectory, "WindowsPowerShell", "v1.0", "powershell.exe");
        var info = new ProcessStartInfo(shell) { UseShellExecute=true, Verb="runas", WindowStyle=ProcessWindowStyle.Hidden,
            ArgumentList={"-NoProfile","-NonInteractive","-Command",command} };
        using var process = Process.Start(info) ?? throw new IOException("无法设置 Windows 防火墙。");
        await process.WaitForExitAsync();
        if (process.ExitCode!=0) throw new IOException("请检查系统是否允许设置此对端的防火墙规则。");
    }

    internal static HostProfile Inspect(string text)
    {
        if (text.Length > 65536 || text.Contains('\0')) throw new InvalidDataException("配置大小或格式无效。");
        string section = "", local = "";
        var endpoints = new List<string>();
        bool havePrivate=false, havePeer=false, havePublic=false, haveInterface=false;
        var singletons = new HashSet<string>();
        foreach (string raw in text.Split('\n')) {
            string line = raw.Split('#', 2)[0].Trim();
            if (line.Length == 0) continue;
            if (line is "[Interface]" or "[Peer]") {
                if (line=="[Interface]" && haveInterface || line=="[Peer]" && !haveInterface || section=="[Peer]" && !havePublic)
                    throw new InvalidDataException("请检查本地接口和节点顺序、公钥。");
                haveInterface=true;
                if(line=="[Peer]"){havePeer=true;havePublic=false;}
                singletons.Clear();section = line; continue;
            }
            var pair = line.Split('=', 2, StringSplitOptions.TrimEntries);
            if (pair.Length != 2 || !(section switch {
                "[Interface]" => pair[0] is "Address" or "PrivateKey" or "ListenPort" or "DNS" or "MTU" or "Table",
                "[Peer]" => pair[0] is "PublicKey" or "PresharedKey" or "Endpoint" or "AllowedIPs" or "PersistentKeepalive",
                _ => false
            })) throw new InvalidDataException("WireGuard 配置含不支持的项目。");
            string key=pair[0], value=pair[1];
            if(key is not ("Address" or "AllowedIPs" or "DNS") && !singletons.Add(key))
                throw new InvalidDataException("同一节点含重复字段。");
            if(key is "PrivateKey" or "PublicKey" or "PresharedKey"){
                Span<byte> decoded= new byte[32];
                if(!Convert.TryFromBase64String(value,decoded,out int length) || length!=32)
                    throw new InvalidDataException("密钥必须是 32 字节的 Base64。");
                CryptographicOperations.ZeroMemory(decoded);
                havePrivate |= key=="PrivateKey";havePublic |= key=="PublicKey";
            }
            if(key is "MTU" or "ListenPort" or "PersistentKeepalive" && !ushort.TryParse(value,out _))
                throw new InvalidDataException("端口、MTU 或保活间隔无效。");
            if(key is "Address" or "AllowedIPs") foreach(var subnet in value.Split(',',StringSplitOptions.TrimEntries)){
                var bits=subnet.Split('/');
                if(bits.Length>2 || !IPAddress.TryParse(bits[0],out var ip) ||
                    bits.Length==2 && (!uint.TryParse(bits[1],out uint prefix) || prefix>(ip.AddressFamily==System.Net.Sockets.AddressFamily.InterNetwork?32:128)))
                    throw new InvalidDataException("IP 地址或前缀长度无效。");
            }
            if (key == "Endpoint"){
                if(!Uri.TryCreate("udp://"+value,UriKind.Absolute,out var uri) || uri.Port<=0 || uri.AbsolutePath!="/" || uri.UserInfo.Length>0 || uri.Query.Length>0 || uri.Fragment.Length>0)
                    throw new InvalidDataException("对端格式应为 主机:端口。");
                endpoints.Add(value);
            }
            if (local.Length == 0 && pair[0] == "Address")
                local = pair[1].Split(',').Select(v => v.Trim().Split('/')[0]).FirstOrDefault(IsUnicast) ?? "";
        }
        if (local.Length == 0 || !havePrivate || !havePeer || !havePublic) throw new InvalidDataException("需要本机 IPv4、私钥和节点公钥。");
        byte[] bytes=Encoding.UTF8.GetBytes(text);
        try {return new HostProfile("WireGuardTunnel$RD-"+Convert.ToHexString(SHA256.HashData(bytes))[..14],local,string.Join(", ",endpoints));}
        finally {CryptographicOperations.ZeroMemory(bytes);}
    }

    internal static async Task<HostProfile> Import(string text, string? previous=null)
    {
        var result=Inspect(text);
        string name=result.Tunnel.Split('$')[1];
        byte[] bytes=Encoding.UTF8.GetBytes(text);
        string wg = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles), "WireGuard");
        string target = Path.Combine(wg, "Data", "Configurations", name + ".conf");
        using var service = Registry.LocalMachine.OpenSubKey(@"SYSTEM\CurrentControlSet\Services\" + result.Tunnel);
        try {
            if (service == null) {
                await EnsureManager(wg);
                var staging = new DirectoryInfo(Path.Combine(Path.GetTempPath(), "rd-profile-" + Guid.NewGuid().ToString("N")));
                var acl = new DirectorySecurity();
                acl.SetAccessRuleProtection(true, false);
                foreach (var sid in new[]{WindowsIdentity.GetCurrent().User!, new SecurityIdentifier(WellKnownSidType.BuiltinAdministratorsSid,null),
                             new SecurityIdentifier(WellKnownSidType.LocalSystemSid,null)})
                    acl.AddAccessRule(new FileSystemAccessRule(sid, FileSystemRights.FullControl,
                        InheritanceFlags.ObjectInherit | InheritanceFlags.ContainerInherit, PropagationFlags.None, AccessControlType.Allow));
                staging.Create(acl);
                string source = Path.Combine(staging.FullName, name + ".conf");
                try {
                    File.WriteAllBytes(source, bytes);
                    FileSystem.CopyFile(source, target, UIOption.AllDialogs, UICancelOption.ThrowException);
                } finally { File.Delete(source); staging.Delete(); }
            }
            // The official manager encrypts and removes the plaintext after import.
            // Ordinary users cannot enumerate its directory; let the vendor CLI check the protected path.
            // Only the validated, hash-derived name is included in the elevated command.
            string previousManaged=previous!=result.Tunnel && previous!=null &&
                System.Text.RegularExpressions.Regex.IsMatch(previous,@"\AWireGuardTunnel\$RD-[A-F0-9]{14}\z") ? previous : "";
            var command="$ErrorActionPreference='Stop';$dir=Join-Path $env:ProgramFiles 'WireGuard'; $p=Join-Path $dir 'Data\\Configurations\\"+name+".conf.dpapi';"+
                "$oldName='"+previousManaged+"';$newName='"+result.Tunnel+"';$old=$null;"+
                "for($i=0;$i -lt 100 -and !(Test-Path -LiteralPath $p);$i++){Start-Sleep -Milliseconds 150};"+
                "if(!(Test-Path -LiteralPath $p)){exit 2};try{"+
                "if($oldName){$old=Get-Service -Name $oldName -ErrorAction SilentlyContinue};"+
                "if($old){$mode=$old.StartType;$wasRunning=$old.Status -eq 'Running';Set-Service $oldName -StartupType Manual;Stop-Service $oldName};"+
                "if(Get-Service -Name $newName -ErrorAction SilentlyContinue){Start-Service $newName;Set-Service $newName -StartupType Automatic}"+
                "else{& (Join-Path $dir 'wireguard.exe') /installtunnelservice $p;if($LASTEXITCODE){throw 'install'}};exit 0"+
                "}catch{if($old){Set-Service $oldName -StartupType $mode;if($wasRunning){Start-Service $oldName}};exit 1}";
            var info = new ProcessStartInfo(Path.Combine(Environment.SystemDirectory,"WindowsPowerShell","v1.0","powershell.exe")) {
                UseShellExecute=true, Verb="runas", WindowStyle=ProcessWindowStyle.Hidden, ArgumentList={"-NoProfile","-NonInteractive","-Command",command} };
            using var process = Process.Start(info) ?? throw new IOException("未能启动 WireGuard。");
            await process.WaitForExitAsync();
            if (process.ExitCode != 0) throw new IOException("隧道启动失败，请确认 WireGuard 管理服务正在运行并检查配置。");
            // The tunnel service can report running before Windows assigns the adapter's IP.
            var address=IPAddress.Parse(result.Local);
            var ready=Stopwatch.StartNew();
            while(!NetworkInterface.GetAllNetworkInterfaces().Any(adapter =>
                adapter.Name.Equals(name,StringComparison.OrdinalIgnoreCase) && adapter.OperationalStatus==OperationalStatus.Up &&
                adapter.GetIPProperties().UnicastAddresses.Any(ip => ip.Address.Equals(address) &&
                    ip.DuplicateAddressDetectionState==DuplicateAddressDetectionState.Preferred))) {
                if(ready.Elapsed>=TimeSpan.FromSeconds(30))
                    throw new IOException($"隧道已启动，但网卡尚未取得 {address}。请检查本机地址和地址冲突。");
                await Task.Delay(250);
            }
            return result;
        } finally { CryptographicOperations.ZeroMemory(bytes); }
    }

    private static async Task EnsureManager(string directory)
    {
        const string name = "WireGuardManager";
        using var registered = Registry.LocalMachine.OpenSubKey(@"SYSTEM\CurrentControlSet\Services\" + name);
        var start = new ProcessStartInfo { UseShellExecute=true, Verb="runas", WindowStyle=ProcessWindowStyle.Hidden };
        if (registered == null) {
            start.FileName=Path.Combine(directory,"wireguard.exe");
            start.ArgumentList.Add("/installmanagerservice");
        } else if (await ConsoleForm.QueryService(name) == "已停止") {
            start.FileName=Path.Combine(Environment.SystemDirectory,"sc.exe");
            start.ArgumentList.Add("start");
            start.ArgumentList.Add(name);
        }
        // The vendor launcher can stay alive in its UI after the service is ready.
        using var launcher=start.FileName.Length==0 ? null :
            Process.Start(start) ?? throw new IOException("无法启动 WireGuard 管理服务。");
        var wait=Stopwatch.StartNew();
        do {
            if (await ConsoleForm.QueryService(name)=="运行中") return;
            if (launcher is { HasExited:true } && launcher.ExitCode!=0) break;
            await Task.Delay(300);
        } while(wait.Elapsed<TimeSpan.FromSeconds(20));
        throw new IOException("WireGuard 管理服务未能启动。");
    }

    internal static bool IsUnicast(string s) => IPAddress.TryParse(s, out var ip) &&
        ip.AddressFamily == System.Net.Sockets.AddressFamily.InterNetwork && ip.ToString() == s &&
        !IPAddress.IsLoopback(ip) && ip.GetAddressBytes()[0] is > 0 and < 224;
}
