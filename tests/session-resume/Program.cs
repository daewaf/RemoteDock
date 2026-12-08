using System.Net;
using System.Net.Sockets;
using System.Reflection;
using System.Text.Json;

internal static class Program
{
    [STAThread]
    static int Main(string[] args)
    {
        if(args is ["--keil-download-test"]) return KeilDownloadTest.Run();
        if(args is ["--installed-profiles"]) return InstalledProfiles.Run();
        if(args is ["--fresh-workbench",var directoryName]){
            var folder=Path.Combine(Path.GetTempPath(),"RemoteDock-FirstRun",Path.GetFileName(directoryName));
            Directory.CreateDirectory(folder);
            ApplicationConfiguration.Initialize();
            var type=Assembly.Load("RemoteDock.Desktop").GetType("RemoteDock.Desktop.ConsoleForm",true)!;
            using var fresh=(Form)Activator.CreateInstance(type,Path.Combine(folder,"desktop.json"),false)!;
            Application.Run(fresh);
            return 0;
        }
        var directory = Directory.CreateTempSubdirectory("RemoteDock-Resume-");
        var config = Path.Combine(directory.FullName, "desktop.json");
        var formType = Assembly.Load("RemoteDock.Desktop").GetType("RemoteDock.Desktop.ConsoleForm", true)!;
        var flags = BindingFlags.NonPublic | BindingFlags.Instance;
        bool ShouldResume() => (bool)formType.GetMethod("ShouldResume", BindingFlags.NonPublic | BindingFlags.Static)!
            .Invoke(null, [config])!;
        try {
            if (ShouldResume()) throw new Exception("首次安装触发了会话恢复");
            File.WriteAllText(config, """{"Local":"127.0.0.6","Peer":"127.0.0.1","Inbox":".","AutoUsb":false}""");
            if (ShouldResume()) throw new Exception("旧配置触发了会话恢复");
            File.WriteAllText(config, JsonSerializer.Serialize(new {
                Local = "127.0.0.6", Peer = "127.0.0.1", Inbox = directory.FullName, AutoUsb = false,
                Resume = true, RestoreAtLogin = true
            }));
            if (!ShouldResume()) throw new Exception("未识别上次活动会话");
            ApplicationConfiguration.Initialize();
            using var form = (Form)Activator.CreateInstance(formType, config, true)!;
            using var occupied = new TcpListener(IPAddress.Parse("127.0.0.6"), 53317);
            occupied.Server.ExclusiveAddressUse = true;
            occupied.Start();
            int result = 1;
            form.Shown += async (_, _) => {
                try {
                    var log = (TextBox)formType.GetField("log", flags)!.GetValue(form)!;
                    using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(25));
                    while (!log.Text.Contains("等待恢复文件接收")) await Task.Delay(100, deadline.Token);
                    occupied.Stop();
                    using var client = new HttpClient(new HttpClientHandler { UseProxy = false });
                    const string url = "http://127.0.0.6:53317/api/localsend/v2/info";
                    while (true) {
                        try { using var reply = await client.GetAsync(url, deadline.Token);
                            reply.EnsureSuccessStatusCode();
                            if (!(await reply.Content.ReadAsStringAsync()).Contains("RemoteDock")) throw new Exception("接收端身份错误");
                            break;
                        } catch (HttpRequestException) { await Task.Delay(250, deadline.Token); }
                    }
                    if (!ShouldResume()) throw new Exception("恢复成功后未保存连接意图");
                    if (!(bool)formType.GetMethod("ForgetSession", flags)!.Invoke(form, null)!) throw new Exception("未能保存断开状态");
                    await ((Task)formType.GetMethod("EndSession", flags)!.Invoke(form, null)!).WaitAsync(deadline.Token);
                    if (ShouldResume()) throw new Exception("主动断开后仍将自动恢复");
                    using var socket = new TcpClient();
                    try {
                        await socket.ConnectAsync(IPAddress.Parse("127.0.0.6"), 53317, deadline.Token);
                        throw new Exception("断开后接收端仍在监听");
                    } catch (SocketException e) when (e.SocketErrorCode == SocketError.ConnectionRefused) { }
                    Console.WriteLine("通过：旧配置、登录恢复、监听失败后重试、实际 HTTP 响应、主动断开。");
                    result = 0;
                } catch (Exception e) { Console.Error.WriteLine(e); }
                finally { Application.ExitThread(); }
            };
            Application.Run(form);
            return result;
        } finally {
            // WebView2 may briefly hold its profile after the owning form is disposed.
            for (var attempt=0;;attempt++) {
                try { directory.Delete(true); break; }
                catch (IOException) when (attempt<40) { Thread.Sleep(250); }
            }
        }
    }
}
