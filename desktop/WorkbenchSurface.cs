using System.Diagnostics;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Net;
using System.Text.Json;
using System.Text.RegularExpressions;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.WinForms;

namespace RemoteDock.Desktop;

internal sealed partial class ConsoleForm
{
    private enum CaptionAttribute { ImmersiveDarkMode = 20, CaptionColor = 35, TextColor = 36 }

    [DllImport("dwmapi.dll")]
    private static extern int DwmSetWindowAttribute(IntPtr window, CaptionAttribute attribute, in int value, int size);

    protected override void OnHandleCreated(EventArgs e)
    {
        base.OnHandleCreated(e);
        ApplyCaptionColors();
    }

    protected override void OnSystemColorsChanged(EventArgs e)
    {
        base.OnSystemColorsChanged(e);
        if (IsHandleCreated) ApplyCaptionColors();
    }

    private void ApplyCaptionColors()
    {
        if (!OperatingSystem.IsWindowsVersionAtLeast(10, 0, 19041)) return;
        bool highContrast = SystemInformation.HighContrast;
        DwmSetWindowAttribute(Handle, CaptionAttribute.ImmersiveDarkMode, highContrast ? 0 : 1, sizeof(int));
        if (!OperatingSystem.IsWindowsVersionAtLeast(10, 0, 22000)) return;
        int background = highContrast ? -1 : ColorTranslator.ToWin32(Color.FromArgb(27, 23, 33));
        int foreground = highContrast ? -1 : ColorTranslator.ToWin32(Color.FromArgb(244, 237, 249));
        DwmSetWindowAttribute(Handle, CaptionAttribute.CaptionColor, background, sizeof(int));
        DwmSetWindowAttribute(Handle, CaptionAttribute.TextColor, foreground, sizeof(int));
    }

    private readonly WebView2 surface = new() { Dock=DockStyle.Fill, DefaultBackgroundColor=Color.FromArgb(23,20,30) };
    private DropSeal? seal;
    private bool ready, viewingSettings;
    private string fileStatus="", usbStatus="", previousJson="";
    private object[] devices=[];
    private readonly Queue<string> fileHistory = new();
    private int? percent;
    private bool? peerReachable;
    private int? streamHeight, streamFps, bitrateKbps;
    private sealed record UsbBranch(string id,string state,int? slot = null);
    private UsbBranch[] usbBranches=[];
    private string usbFlow = "unknown";
    private async Task WatchPeer(IPAddress address, IPAddress remote, CancellationToken stop)
    {
        using var client=FileTransfer.PeerClient(address,remote,53317);
        while (!stop.IsCancellationRequested) {
            try {
                using var deadline=CancellationTokenSource.CreateLinkedTokenSource(stop);
                deadline.CancelAfter(TimeSpan.FromSeconds(2));
                using var reply=await client.GetAsync("info",deadline.Token);
                reply.EnsureSuccessStatusCode();
                using var doc=JsonDocument.Parse(await reply.Content.ReadAsStringAsync(deadline.Token));
                stop.ThrowIfCancellationRequested();
                var root=doc.RootElement;
                peerReachable=root.TryGetProperty("version",out var version) && version.GetString()?.StartsWith("2.")==true;
                if(peerReachable==true && root.TryGetProperty("usbActivity",out var activity)){
                    usbFlow=activity.GetProperty("state").GetString()??"unknown";
                    usbBranches=activity.GetProperty("branches").Deserialize<UsbBranch[]>()??[];
                } else { usbFlow="unknown";usbBranches=[]; }
                if(root.TryGetProperty("stream",out var stream)){
                    streamHeight=stream.GetProperty("height").GetInt32();streamFps=stream.GetProperty("fps").GetInt32();
                    bitrateKbps=stream.GetProperty("bitrateKbps").GetInt32();
                }
            } catch(Exception e) when(e is HttpRequestException or OperationCanceledException or JsonException or KeyNotFoundException or InvalidOperationException or FormatException) {
                if(stop.IsCancellationRequested) return;
                peerReachable=false;usbFlow="unknown";usbBranches=[];
            }
            PushState();
            await Task.Delay(peerReachable==true?500:1500,stop);
        }
    }
    private void InstallSurface(TableLayoutPanel settings)
    {
        InstallTrafficMonitor();
        ClientSize=new Size(1030,660);
        var back=MakeButton("返回同步台",()=>{settings.Visible=false;surface.Visible=true;surface.BringToFront();});
        settings.Controls.Add(back,0,settings.RowCount++);settings.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        settings.Visible=false;Controls.Add(surface);surface.BringToFront();
        Shown += async (_,_)=>{
            seal=new DropSeal(paths=>_ = SendPaths(paths),()=>_ = PickAndSend());
            seal.Show();
            try {
                var env=await CoreWebView2Environment.CreateAsync(null,Path.Combine(Path.GetDirectoryName(config)!,"WebView2"));
                await surface.EnsureCoreWebView2Async(env);
                var core=surface.CoreWebView2;
                core.Settings.AreDevToolsEnabled=false;
                core.Settings.AreDefaultContextMenusEnabled=false;
                core.NewWindowRequested+=(_,e)=>e.Handled=true;
                const string origin="https://workbench.remotedock.invalid/";
                core.NavigationStarting+=(_,e)=>{if(e.Uri!=origin+"index.html")e.Cancel=true;};
                core.AddWebResourceRequestedFilter("*",CoreWebView2WebResourceContext.All);
                core.WebResourceRequested+=(_,e)=>{
                    var uri=e.Request.Uri;
                    var name=uri.StartsWith(origin,StringComparison.Ordinal)?uri[origin.Length..]:"";
                    string? mime=name switch {"index.html"=>"text/html; charset=utf-8","style.css"=>"text/css; charset=utf-8",
                        "design.js" or "settings.js" or "tunnels.js" or "runtime.js"=>"application/javascript; charset=utf-8","app-icon.png"=>"image/png",_=>null};
                    var stream=mime==null?null:Assembly.GetExecutingAssembly().GetManifestResourceStream("Workbench."+name);
                    e.Response=env.CreateWebResourceResponse(stream,stream==null?404:200,stream==null?"Not Found":"OK",
                        "Content-Type: "+(mime??"text/plain")+"\r\nCache-Control: no-store");
                };
                core.WebMessageReceived+=async (_,e)=>{
                    var action = e.TryGetWebMessageAsString();
                    try { switch(action){
                        case string request when request.StartsWith("wg:",StringComparison.Ordinal):
                            using(var doc=JsonDocument.Parse(request[3..])){
                                var seq=doc.RootElement.GetProperty("seq").GetInt32();
                                try {var value=await TunnelRequest(doc.RootElement);core.PostWebMessageAsJson(JsonSerializer.Serialize(new {kind="wg",seq,value}));}
                                catch(Exception ex){core.PostWebMessageAsJson(JsonSerializer.Serialize(new {kind="wg",seq,error=ex.Message}));}
                            }
                            break;
                        case "ready":ready=true;PushState();break;
                        case "page0": case "page1": case "page2": case "page3":
                            viewingSettings = action == "page3"; PushState(); break;
                        case "session": await ToggleSession(); break;
                        case "folder": ChooseFolder(); PushState(); break;
                        case "driver": ShowDriver(); break;
                        case "profile": await ImportHostProfile(null); break;
                        case string pasted when pasted.StartsWith("profile-text:",StringComparison.Ordinal):
                            await ImportHostProfile(pasted["profile-text:".Length..]); break;
                        case "sun-apps": case "sun-pin":
                            Process.Start(new ProcessStartInfo("https://localhost:47990/"+(action=="sun-pin"?"pin":"apps")){UseShellExecute=true}); break;
                        case "sunshine": StartService("SunshineService"); break;
                        case "start-tunnel": StartService(tunnels.SelectedItem as string); break;
                        case string field when field.StartsWith("field:", StringComparison.Ordinal):
                            ApplySetting(field); break;
                        case "send":await PickAndSend();break;
                        case "flash":await PickFirmware();break;
                        case "devinfo":Process.Start(new ProcessStartInfo("devmgmt.msc"){UseShellExecute=true});break;
                        case "inbox":Directory.CreateDirectory(inbox.Text);
                            Process.Start(new ProcessStartInfo("explorer.exe"){ArgumentList={inbox.Text}});break;
                    } } catch(Exception ex) { Record(ex.Message); }
                };
                core.Navigate(origin+"index.html");
            } catch(Exception e){settings.Visible=true;surface.Visible=false;back.Visible=false;Record("无法打开同步台界面："+e.Message);}
        };
        FormClosed+=(_,_)=>seal?.Dispose();
    }
    private bool configuring;
    private HostProfile? importedProfile;
    private async Task ImportHostProfile(string? text,string? remote=null)
    {
        if(active!=null || ending || configuring)return;
        configuring=true; PushState();
        try {
            if(text==null) {
                using var picker=new OpenFileDialog { Title="选择这台电脑的 WireGuard 配置", Filter="WireGuard 配置 (*.conf)|*.conf" };
                if(picker.ShowDialog(this)!=DialogResult.OK)return;
                if(new FileInfo(picker.FileName).Length>65536)throw new InvalidDataException("配置超过 64 KiB。");
                text=await File.ReadAllTextAsync(picker.FileName);
            }
            var selected=await HostProfile.Import(text,importedProfile?.Tunnel);
            if(!tunnels.Items.Contains(selected.Tunnel))tunnels.Items.Add(selected.Tunnel);
            SelectMode(false);tunnels.SelectedItem=selected.Tunnel;local.Text=selected.Local;importedProfile=selected;
            if(remote!=null)peer.Text=remote;
            SaveSettings(false);await RefreshServices();
        } finally {configuring=false;PushState();}
    }

    private void ApplySetting(string message)
    {
        if (active != null || ending || configuring) return;
        var parts = message.Split(':', 3);
        if (parts.Length != 3) return;
        string value = parts[2];
        switch (parts[1]) {
            case "mode" when value is "lan" or "tunnel": SelectMode(value == "lan"); break;
            case "local" when value.Length <= 15: local.Text = value; break;
            case "peer" when value.Length <= 15: peer.Text = value; break;
            case "autoUsb" when bool.TryParse(value, out var usb): autoUsb.Checked = usb; break;
            case "restore" when bool.TryParse(value, out var login): restore.Checked = login; break;
            case "tunnel" when tunnels.Items.Contains(value):
                tunnels.SelectedItem = value; _ = RefreshServices(); break;
        }
        PushState();
    }

    private void TrackMessage(EventSource source, string message)
    {
        if (source == EventSource.UsbDock) usbStatus = message;
        if (source == EventSource.FileTransfer) {
            if (fileHistory.Count == 30) fileHistory.Dequeue();
            fileHistory.Enqueue(message);
            fileStatus=message;
            var m=Regex.Match(message,@"(\d+)\s*/\s*(\d+)\s*字节");
            percent=m.Success && double.TryParse(m.Groups[2].Value,out double size) && size>0?
                (int)Math.Clamp(double.Parse(m.Groups[1].Value)*100/size,0,100):null;
            if(seal!=null){seal.Percent=percent;seal.Invalidate();}
        }
        PushState();
    }
    private void PushState()
    {
        if(!ready||IsDisposed||surface.IsDisposed)return;
        var json=JsonSerializer.Serialize(new{initialSetup=string.IsNullOrWhiteSpace(peer.Text),name=Environment.MachineName,local=local.Text,peer=peer.Text,
            status=lan ? (active==null ? "待连接" : "局域网直连") : wireguard.Text=="运行中"?"隧道运行中":active==null?"待连接":"会话已启动",
            settings = new { mode=lan ? "lan" : "tunnel", active = active != null, busy = ending || configuring, files = active != null && !ending,
                endpoint=importedProfile?.Tunnel == (tunnels.SelectedItem as string) ? importedProfile?.Endpoint : null,
                sunshine = sunshine.Text, wireguard = wireguard.Text, autoUsb = autoUsb.Checked,
                restore = restore.Checked, tunnels = tunnels.Items.Cast<string>().ToArray(),
                tunnel = tunnels.SelectedItem as string, log = viewingSettings ? log.Text : null },
            service="Sunshine "+sunshine.Text,file=fileStatus,fileHistory=fileHistory.Reverse(),usb=usbStatus,usbFlow,usbBranches,devices,inbox=inbox.Text,percent,res=streamHeight is int height?height+"p":null,fps=streamFps,rate=bitrateKbps/1000.0});
        if(json==previousJson)return;previousJson=json;surface.CoreWebView2.PostWebMessageAsJson(json);
    }
    [System.Runtime.InteropServices.DllImport("cfgmgr32.dll", CharSet=System.Runtime.InteropServices.CharSet.Unicode, ExactSpelling=true)]
    private static extern uint CM_Locate_DevNodeW(out uint devInst, string deviceId, uint flags);

    private static (string? Port, string? Name) LocalPort(string hardware)
    {
        using var usb=Microsoft.Win32.Registry.LocalMachine.OpenSubKey(@"SYSTEM\CurrentControlSet\Enum\USB\VID_"+hardware[..4]+"&PID_"+hardware[5..]);
        if(usb==null)return default;
        var ports=new List<(string?,string?)>();
        foreach(var id in usb.GetSubKeyNames()){
            if(CM_Locate_DevNodeW(out _,@"USB\VID_"+hardware[..4]+"&PID_"+hardware[5..]+@"\"+id,0)!=0)continue;
            using var device=usb.OpenSubKey(id);
            using var parameters=usb.OpenSubKey(id+@"\Device Parameters");
            if(parameters?.GetValue("PortName") is string port)ports.Add((port,device?.GetValue("FriendlyName") as string));
        }
        return ports.Count==1?ports[0]:default;
    }
    private void UpdateDevices(string output,IPAddress peerAddress)
    {
        var found=new List<object>();
        string description="", speed="";
        foreach(var raw in output.Split('\n')){
            var line=raw.Trim();
            if(line.StartsWith("Port ",StringComparison.OrdinalIgnoreCase)){
                description="";speed=Regex.Match(line,@"\(([^()]+)\)").Groups[1].Value;
            } else if(line.StartsWith("-> usbip://"+peerAddress+":3240/",StringComparison.OrdinalIgnoreCase)){
                var bus=line[(line.LastIndexOf('/')+1)..];
                var id=Regex.Match(description,@"\(([0-9a-f]{4}:[0-9a-f]{4})\)",RegexOptions.IgnoreCase).Groups[1].Value.ToUpperInvariant();
                var mapped=id.Length==9?LocalPort(id):default;
                found.Add(new {name=mapped.Name??(description.Length>0?description:"USB 设备"),id,bus,speed,port=mapped.Port??bus});
            } else if(line.Length>0) description=line;
        }
        devices=found.ToArray();PushState();
    }
}
