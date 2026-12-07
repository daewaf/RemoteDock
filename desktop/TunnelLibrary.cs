using System.Diagnostics;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace RemoteDock.Desktop;

internal sealed record TunnelEntry(string id, string name, string conf, string remote);

internal sealed class TunnelLibrary(string path)
{
    internal List<TunnelEntry> Read()
    {
        if(!File.Exists(path)) return [];
        var bytes=ProtectedData.Unprotect(File.ReadAllBytes(path),null,DataProtectionScope.CurrentUser);
        try {return JsonSerializer.Deserialize<List<TunnelEntry>>(bytes) ?? throw new InvalidDataException("隧道目录无效。");}
        finally {CryptographicOperations.ZeroMemory(bytes);}
    }

    internal void Write(List<TunnelEntry> rows)
    {
        var bytes=JsonSerializer.SerializeToUtf8Bytes(rows);
        try {
            Directory.CreateDirectory(Path.GetDirectoryName(path)!);
            File.WriteAllBytes(path+".tmp",ProtectedData.Protect(bytes,null,DataProtectionScope.CurrentUser));
            File.Move(path+".tmp",path,true);
        } finally {CryptographicOperations.ZeroMemory(bytes);}
    }

    internal static async Task<object> Keys(string key)
    {
        async Task<string> Wg(string command,string input)
        {
            var info=new ProcessStartInfo(Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles),"WireGuard","wg.exe")) {
                UseShellExecute=false,CreateNoWindow=true,RedirectStandardOutput=true,RedirectStandardInput=true,RedirectStandardError=true,
                StandardInputEncoding=new UTF8Encoding(false),ArgumentList={command}
            };
            using var p=Process.Start(info) ?? throw new IOException("需要安装 WireGuard。");
            if(input.Length>0) await p.StandardInput.WriteLineAsync(input);
            p.StandardInput.Close();
            var output=await p.StandardOutput.ReadToEndAsync();
            await p.WaitForExitAsync();
            if(p.ExitCode!=0) throw new InvalidDataException("私钥格式无效。");
            return output.Trim();
        }
        if(key.Length==0) key=await Wg("genkey","");
        return new {privateKey=key,publicKey=await Wg("pubkey",key)};
    }
}

internal sealed partial class ConsoleForm
{
    private async Task<object> TunnelRequest(JsonElement q)
    {
        string Get(string field)=>q.TryGetProperty(field,out var v)?v.GetString()??"":"";
        string op=Get("op"), id=Get("id");
        if(op=="keys") return await TunnelLibrary.Keys(Get("privateKey"));
        if(op=="file") {
            using var picker=new OpenFileDialog {Title="导入隧道草稿",Filter="WireGuard 配置 (*.conf)|*.conf"};
            if(picker.ShowDialog(this)!=DialogResult.OK)return new {};
            if(new FileInfo(picker.FileName).Length>65536)throw new InvalidDataException("配置超过 64 KiB。");
            return new {name=Path.GetFileNameWithoutExtension(picker.FileName),conf=await File.ReadAllTextAsync(picker.FileName)};
        }
        var library=new TunnelLibrary(Path.Combine(Path.GetDirectoryName(config)!,"tunnels.dpapi"));
        var rows=library.Read();
        bool Selected(TunnelEntry row)=>HostProfile.Inspect(row.conf).Tunnel==(tunnels.SelectedItem as string) && row.remote==peer.Text;
        var row=rows.Find(r=>r.id==id);
        switch(op){
            case "list":return new {rows=rows.Select(r=>new {r.id,r.name,r.remote,selected=Selected(r)}).ToArray()};
            case "read" when row!=null:return row;
            case "apply" when row!=null:
                if(active!=null || ending || configuring)throw new InvalidOperationException("请先断开当前连接。");
                await ImportHostProfile(row.conf,row.remote);
                return new {};
            case "save": case "delete":
                if(id.Length>0 && row==null)throw new InvalidOperationException("找不到这套配置。");
                if(row!=null && Selected(row))throw new InvalidOperationException("使用中的配置请另存一份。");
                if(op=="save"){
                    var draft=new TunnelEntry(id.Length==0?Guid.NewGuid().ToString("N"):id,Get("name").Trim(),Get("conf"),Get("remote"));
                    var inspected=HostProfile.Inspect(draft.conf);
                    if(draft.name.Length is <1 or >80 || draft.remote!="" && (!HostProfile.IsUnicast(draft.remote) || draft.remote==inspected.Local))
                        throw new InvalidDataException("请检查名称和另一台设备的 IPv4。");
                    if(row==null)rows.Add(draft);else rows[rows.IndexOf(row)]=draft;
                } else if(row!=null)rows.Remove(row);
                library.Write(rows);return new {};
            default:throw new InvalidOperationException("找不到这套配置。");
        }
    }
}
