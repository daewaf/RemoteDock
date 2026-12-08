using System.Diagnostics;
using System.Net;
using System.Net.NetworkInformation;
using System.Text.Json;
using Microsoft.Win32;

namespace RemoteDock.Desktop;

static class Program
{
    [STAThread]
    static void Main(string[] args)
    {
        if (args.FirstOrDefault() == "--flash")
        {
            Environment.ExitCode = KeilDownload.Invoke(args);
            return;
        }
        bool login = args.Contains("--resume", StringComparer.OrdinalIgnoreCase);
        string config = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
            "RemoteDock", "desktop.json");
        if (login && !ConsoleForm.ShouldResume(config)) return;
        using var mutex = new Mutex(true, @"Local\RemoteDock.Desktop", out bool first);
        using var open = new EventWaitHandle(false, EventResetMode.AutoReset, @"Local\RemoteDock.OpenWorkbench");
        if (!first) { if (!login) open.Set(); return; }
        ApplicationConfiguration.Initialize();
        using var form=new ConsoleForm(config,login);
        _=form.Handle;
        var listener=ThreadPool.RegisterWaitForSingleObject(open,(_,_)=>{
            if(!form.IsDisposed) form.BeginInvoke(form.OpenWorkbench);
        },null,Timeout.Infinite,false);
        try { Application.Run(form); } finally { listener.Unregister(null); }
    }
}

internal sealed partial class ConsoleForm : Form
{
    private readonly TextBox local = new(), peer = new(), inbox = new(), log = new();
    private readonly Label sunshine = new(), wireguard = new();
    private readonly ComboBox tunnels = new() { DropDownStyle = ComboBoxStyle.DropDownList };
    private readonly Button session = new() { Text = "连接设备", AutoSize = true };
    private readonly CheckBox autoUsb = new() { Text = "自动接入扩展坞", AutoSize = true, Checked = true };
    private readonly NotifyIcon tray;
    private readonly System.Windows.Forms.Timer timer = new() { Interval = 5000 };
    private readonly string config;
    private readonly CheckBox restore = new() { Text = "登录 Windows 后恢复本次连接", AutoSize = true, Checked = true };
    private CancellationTokenSource? active;
    private Task? receiveTask, usbTask, sendTask, peerTask;
    private bool refreshing, exiting, ending;
    private string? firewallPair;
    private bool lan;
    private string tunnelLocal = "", tunnelPeer = "", lanLocal = "", lanPeer = "";

    private void SelectMode(bool direct)
    {
        if (lan == direct) return;
        if (lan) { lanLocal = local.Text; lanPeer = peer.Text; }
        else { tunnelLocal = local.Text; tunnelPeer = peer.Text; }
        lan = direct;
        local.Text = lan ? (lanLocal.Length > 0 ? lanLocal : FileTransfer.LanAddresses().FirstOrDefault()?.Address.ToString() ?? "") : tunnelLocal;
        peer.Text = lan ? lanPeer : tunnelPeer;
    }
    private sealed record Settings(string Local, string Peer, string Inbox, bool AutoUsb, string? Tunnel,
        bool Resume = false, bool RestoreAtLogin = true, HostProfile? Profile = null, string? FirewallPair = null, bool Lan = false, string LanLocal = "", string LanPeer = "");

    internal static bool ShouldResume(string path)
    {
        try { return JsonSerializer.Deserialize<Settings>(File.ReadAllText(path))?.Resume == true; }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException or JsonException) { return false; }
    }

    public ConsoleForm(string config, bool login)
    {
        this.config = config;
        Icon = new Icon(typeof(ConsoleForm), "RemoteDock.ico");
        Text = "远程工作台"; MinimumSize = new(650, 570); Size = new(750, 640);
        StartPosition = FormStartPosition.CenterScreen;
        var grid = new TableLayoutPanel { Dock = DockStyle.Fill, Padding = new(18), ColumnCount = 3, RowCount = 0 };
        grid.ColumnStyles.Add(new(SizeType.AutoSize));
        grid.ColumnStyles.Add(new(SizeType.Percent, 100));
        grid.ColumnStyles.Add(new(SizeType.AutoSize));
        Controls.Add(grid);
        var services = Registry.LocalMachine.OpenSubKey(@"SYSTEM\CurrentControlSet\Services");
        using (services) tunnels.Items.AddRange(services?.GetSubKeyNames()
            .Where(s => s.StartsWith("WireGuardTunnel$", StringComparison.OrdinalIgnoreCase)).Cast<object>().ToArray() ?? []);
        if (tunnels.Items.Count > 0) tunnels.SelectedIndex = 0;
        Row(grid, "Sunshine", sunshine, MakeButton("启动主机", () => StartService("SunshineService")));
        Row(grid, "WireGuard 隧道", tunnels, MakeButton("启动隧道", () => StartService(tunnels.SelectedItem as string)));
        Row(grid, "隧道状态", wireguard);
        Row(grid, "电脑隧道 IP", local);
        Row(grid, "手机／平板隧道 IP", peer);
        inbox.ReadOnly = true;
        Row(grid, "接收目录", inbox, MakeButton("选择目录", ChooseFolder));
        session.Click += async (_, _) => await ToggleSession();
        var usbActions = new FlowLayoutPanel { AutoSize = true };
        usbActions.Controls.Add(autoUsb);
        usbActions.Controls.Add(MakeButton("查看随附驱动", ShowDriver));
        Row(grid, "扩展坞", usbActions, session);
        Row(grid, "会话恢复", restore);
        var actions = new FlowLayoutPanel { AutoSize = true, Dock = DockStyle.Fill };
        actions.Controls.Add(MakeButton("发送文件", async () => await PickAndSend()));
        actions.Controls.Add(MakeButton("打开接收目录", () => {
            if (Directory.Exists(inbox.Text)) Process.Start(new ProcessStartInfo("explorer.exe") {
                UseShellExecute = false, ArgumentList = { inbox.Text }
            });
        }));
        Row(grid, "文件", actions);
        log.Multiline = true; log.ReadOnly = true; log.ScrollBars = ScrollBars.Vertical;
        int row = grid.RowCount++;
        grid.RowStyles.Add(new(SizeType.Percent, 100));
        grid.Controls.Add(log, 0, row); grid.SetColumnSpan(log, 3); log.Dock = DockStyle.Fill;
        LoadSettings();
        InstallSurface(grid);
        var menu = new ContextMenuStrip();
        menu.Items.Add("打开控制台", null, (_, _) => OpenWorkbench());
        menu.Items.Add("退出", null, async (_, _) => {
            if (MessageBox.Show("退出会中止文件传输并释放本次接入的 USB 设备。", Text, MessageBoxButtons.OKCancel) != DialogResult.OK) return;
            if (!ForgetSession()) return;
            exiting = true; await EndSession(); Close();
        });
        tray = new() { Icon = Icon, Text = Text, ContextMenuStrip = menu, Visible = true };
        tray.DoubleClick += (_, _) => OpenWorkbench();
        FormClosing += (_, e) => {
            if (!exiting && e.CloseReason == CloseReason.UserClosing) { e.Cancel = true; Hide(); }
        };
        FormClosed += (_, _) => { timer.Dispose(); tray.Dispose(); menu.Dispose(); active?.Cancel(); };
        var keilStop = new CancellationTokenSource();
        Shown += async (_,_) => {
            try { await KeilDownload.Listen(FlashFirmware, keilStop.Token); }
            catch (OperationCanceledException) when (keilStop.IsCancellationRequested) { }
            catch (Exception e) { if (!IsDisposed) RecordUsb("Keil 下载接口："+e.Message); }
            finally { keilStop.Dispose(); }
        };
        FormClosed += (_,_) => { try { keilStop.Cancel(); } catch (ObjectDisposedException) { } };
        timer.Tick += async (_, _) => await RefreshServices();
        Shown += (_, _) => {
            timer.Start();
            if (login) Hide();
            _ = RefreshServices();
            ConnectOnOpen();
        };
    }

    void ShowDriver()
    {
        var file = Path.Combine(AppContext.BaseDirectory, "USBip-0.9.8.1-x64.exe");
        if (!File.Exists(file)) { RecordUsb("请使用包含 USB 驱动的 MSI 安装包。"); return; }
        Process.Start(new ProcessStartInfo("explorer.exe") {
            UseShellExecute = false, Arguments = $"/select,\"{file}\""
        });
    }

    async Task ToggleSession()
    {
        if (active != null && (sendTask is { IsCompleted: false } ||
            MessageBox.Show(this, "断开将中止文件接收并释放本次接入的 USB 设备。请先结束烧录等操作。要继续吗？", Text, MessageBoxButtons.YesNo) != DialogResult.Yes)) {
            if (sendTask is { IsCompleted: false }) RecordFile("请等待当前发送完成，或退出工作台以取消传输。");
            return;
        }
        if (active == null) await BeginSession(false); else if (ForgetSession()) await EndSession();
    }

    void ChooseFolder()
    {
        if (active != null) return;
        using var dialog = new FolderBrowserDialog { InitialDirectory = inbox.Text };
        if (dialog.ShowDialog(this) == DialogResult.OK) inbox.Text = dialog.SelectedPath;
    }

    internal void OpenWorkbench()
    {
        Show(); WindowState = FormWindowState.Normal; Activate();
        ConnectOnOpen();
    }

    private void ConnectOnOpen()
    {
        if (!File.Exists(config) || !IPAddress.TryParse(local.Text.Trim(), out var host) ||
            !IPAddress.TryParse(peer.Text.Trim(), out var tablet) || host.Equals(tablet)) return;
        _ = BeginSession(true);
    }

    private async Task StartServiceIfStopped(string name, CancellationToken stop)
    {
        try {
            if (await QueryService(name) == "已停止" && !stop.IsCancellationRequested) StartService(name);
        } catch (Exception e) { if (!stop.IsCancellationRequested) Record($"无法启动 {name}：{e.Message}"); }
    }

    static void Row(TableLayoutPanel grid, string title, Control field, Control? action = null)
    {
        int r = grid.RowCount++;
        grid.RowStyles.Add(new(SizeType.AutoSize));
        grid.Controls.Add(new Label { Text = title, Anchor = AnchorStyles.Left, AutoSize = true }, 0, r);
        grid.Controls.Add(field, 1, r); field.Dock = DockStyle.Fill; field.Margin = new(6);
        if (action != null) grid.Controls.Add(action, 2, r);
    }

    static Button MakeButton(string text, Action run)
    {
        var button = new Button { Text = text, AutoSize = true };
        button.Click += (_, _) => { try { run(); } catch (Exception e) { MessageBox.Show(e.Message); } };
        return button;
    }

    void LoadSettings()
    {
        inbox.Text = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), "Downloads", "RemoteDock");
        local.Text = NetworkInterface.GetAllNetworkInterfaces().Where(n => n.OperationalStatus == OperationalStatus.Up &&
            n.Description.Contains("WireGuard", StringComparison.OrdinalIgnoreCase)).SelectMany(n => n.GetIPProperties().UnicastAddresses)
            .FirstOrDefault(a => a.Address.AddressFamily == System.Net.Sockets.AddressFamily.InterNetwork)?.Address.ToString() ?? "";
        try {
            if (!File.Exists(config)) return;
            var s = JsonSerializer.Deserialize<Settings>(File.ReadAllText(config));
            if (s == null) return;
            local.Text = s.Local; peer.Text = s.Peer; inbox.Text = s.Inbox; autoUsb.Checked = s.AutoUsb;
            lanLocal = s.LanLocal; lanPeer = s.LanPeer; SelectMode(s.Lan);
            restore.Checked = s.RestoreAtLogin; importedProfile=s.Profile; firewallPair=s.FirewallPair;
            if (s.Tunnel != null && tunnels.Items.Contains(s.Tunnel)) tunnels.SelectedItem = s.Tunnel;
        } catch (Exception e) { Record($"读取上次配置失败：{e.Message}"); }
    }

    void StartService(string? name)
    {
        if (name == null) { Record("请选择已安装的隧道服务。"); return; }
        var start = new ProcessStartInfo(Path.Combine(Environment.SystemDirectory, "sc.exe")) {
            Verb = "runas", UseShellExecute = true, WindowStyle = ProcessWindowStyle.Hidden,
            ArgumentList = { "start", name }
        };
        using var process = Process.Start(start);
    }

    async Task RefreshServices()
    {
        if (refreshing) return;
        refreshing = true;
        try {
            sunshine.Text = await QueryService("SunshineService");
            wireguard.Text = tunnels.SelectedItem is string name ? await QueryService(name) : "未发现已安装隧道";
        } catch (Exception e) { Record(e.Message); }
        finally { refreshing = false; PushState(); }
    }

    internal static async Task<string> QueryService(string name)
    {
        using var p = Process.Start(new ProcessStartInfo(Path.Combine(Environment.SystemDirectory, "sc.exe")) {
            UseShellExecute = false, CreateNoWindow = true, RedirectStandardOutput = true, ArgumentList = { "query", name }
        })!;
        var output = await p.StandardOutput.ReadToEndAsync(); await p.WaitForExitAsync();
        if (p.ExitCode != 0) return "未找到或无法查询";
        if (output.Contains("RUNNING")) return "运行中";
        if (output.Contains("STOPPED")) return "已停止";
        return "正在切换状态";
    }

    void SaveSettings(bool resume)
    {
        Directory.CreateDirectory(Path.GetDirectoryName(config)!);
        File.WriteAllText(config + ".tmp", JsonSerializer.Serialize(new Settings(lan ? tunnelLocal : local.Text.Trim(), lan ? tunnelPeer : peer.Text.Trim(), inbox.Text,
            autoUsb.Checked, tunnels.SelectedItem as string, resume, restore.Checked, importedProfile, firewallPair, lan, lan ? local.Text.Trim() : lanLocal, lan ? peer.Text.Trim() : lanPeer)));
        File.Move(config + ".tmp", config, true);
    }

    bool ForgetSession()
    {
        try { SaveSettings(false); return true; }
        catch (Exception e) { Record($"无法保存断开状态：{e.Message}"); return false; }
    }

    async Task BeginSession(bool login)
    {
        if (active != null || ending || configuring || exiting || IsDisposed) return;
        if (!IPAddress.TryParse(local.Text.Trim(), out var address) || !IPAddress.TryParse(peer.Text.Trim(), out var remote)) {
            Record("请填写电脑和移动端各自的 IPv4 地址。"); return;
        }
        CancellationTokenSource? owner = null;
        try {
            if (!login) {
                FileTransfer.ValidateNetwork(address, remote, lan);
                var pair=$"{address}/{remote}";
                if (firewallPair!=pair && !IPAddress.IsLoopback(address)) {
                    configuring=true;PushState();
                    try { await HostProfile.AllowSession(address,remote); firewallPair=pair; }
                    finally { configuring=false;PushState(); }
                }
            }
            SaveSettings(restore.Checked);
            active = owner = new(); SetEditing(false);
            var stop = active.Token;
            if (login) {
                if (!lan && tunnels.SelectedItem is string tunnel) _ = StartServiceIfStopped(tunnel, stop);
                _ = StartServiceIfStopped("SunshineService", stop);
            }
            peerTask = WatchPeer(address, remote, stop);
            receiveTask = WatchReceiver(address, remote, inbox.Text, stop);
            if (autoUsb.Checked) usbTask = WatchUsb(address, remote, stop);
            await receiveTask;
        } catch (OperationCanceledException) { }
        catch (Exception e) { Record($"连接结束：{e.Message}"); }
        finally { if (owner != null && active == owner && !ending) await EndSession(); }
    }

    async Task WatchReceiver(IPAddress address, IPAddress remote, string directory, CancellationToken stop)
    {
        string? last = null;
        while (!stop.IsCancellationRequested) {
            try { await FileTransfer.Receive(address, remote, 53317, directory, stop, RecordFile, new DesktopPreview().Capture, lan); }
            catch (Exception e) when (!stop.IsCancellationRequested) {
                if (last != e.Message) RecordFile($"等待恢复文件接收：{e.Message}");
                last = e.Message;
            }
            await Task.Delay(3000, stop);
        }
    }

    async Task WatchUsb(IPAddress address, IPAddress remote, CancellationToken stop)
    {
        string exe = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles), "USBip", "usbip.exe");
        if (!File.Exists(exe)) { RecordUsb("未找到 usbip-win2，文件收发仍可用。"); return; }
        var usb = new UsbIpClient(exe, remote, 3240, RecordUsb, output=>{if(!IsDisposed) BeginInvoke(()=>UpdateDevices(output,remote));});
        string? last = null;
        try {
        while (!stop.IsCancellationRequested) {
            try { FileTransfer.ValidateNetwork(address, remote, lan); await usb.ImportNewDevices(stop); last = null; }
            catch (Exception e) when (!stop.IsCancellationRequested) {
                if (e.Message != last) RecordUsb(e.Message); last = e.Message;
            }
            await Task.Delay(2000, stop);
        }
        } finally {
            using var release = new CancellationTokenSource(TimeSpan.FromSeconds(20));
            try { await usb.ReleaseSessionDevices(release.Token); }
            catch (Exception e) { RecordUsb($"释放本次接入的设备失败：{e.Message}"); }
        }
    }

    async Task PickAndSend()
    {
        if (active == null || ending) { RecordFile("请先连接设备。"); return; }
        if (sendTask is { IsCompleted: false }) { RecordFile("正在发送上一批文件。"); return; }
        using var dialog = new OpenFileDialog { Multiselect = true, Title = "选择要发送的文件" };
        if (dialog.ShowDialog(this) != DialogResult.OK || active == null) return;
        await SendPaths(dialog.FileNames);
    }

    async Task SendPaths(string[] paths)
    {
        if(active==null || ending || sendTask is { IsCompleted:false } || paths.Length==0 || paths.Any(p=>!File.Exists(p))){
            var reason=active==null || ending?"请先连接设备":sendTask is { IsCompleted:false }?"上一批文件仍在发送":"请拖入文件";
            RecordFile(reason);tray.ShowBalloonTip(2500,Text,reason,ToolTipIcon.Info);return;
        }
        var token = active.Token;
        async Task SendAll() {
            foreach (var file in paths) {
                RecordFile("正在发送 "+Path.GetFileName(file));
                await FileTransfer.Send(IPAddress.Parse(local.Text.Trim()), IPAddress.Parse(peer.Text.Trim()), 53317, file, token, RecordFile, lan);
            }
        }
        try { sendTask = SendAll(); await sendTask; }
        catch (Exception e) { RecordFile($"发送结束：{e.Message}"); }
    }

    async Task EndSession()
    {
        if (active == null || ending) return;
        ending = true;
        active.Cancel();
        try { await Task.WhenAll(new[] { receiveTask, usbTask, sendTask, peerTask }.OfType<Task>()); }
        catch (OperationCanceledException) { }
        catch (Exception e) { Record(e.Message); }
        finally {
            active.Dispose(); active = null; receiveTask = usbTask = sendTask = peerTask = null;
            ending = false; SetEditing(true);
        }
    }

    void SetEditing(bool editable)
    {
        local.Enabled = peer.Enabled = autoUsb.Enabled = restore.Enabled = tunnels.Enabled = editable;
        usbFlow = "unknown"; usbBranches=[];
        ResetTrafficMonitor();
        if(editable) { devices=[];streamHeight=streamFps=bitrateKbps=null; }
        PushState();
        session.Text = editable ? "连接设备" : "断开连接";
    }

    private enum EventSource { Session, FileTransfer, UsbDock }

    void RecordFile(string message) => Record(message, EventSource.FileTransfer);
    void RecordUsb(string message) => Record(message, EventSource.UsbDock);

    void Record(string message, EventSource source = EventSource.Session)
    {
        if (IsDisposed || Disposing) return;
        if (InvokeRequired) { BeginInvoke(() => Record(message, source)); return; }
        if (log.TextLength > 40000) log.Clear();
        log.AppendText($"{DateTime.Now:HH:mm:ss}  {message}{Environment.NewLine}");
        TrackMessage(source, message);
    }
}

