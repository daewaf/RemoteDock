using System.Net;
using System.Net.NetworkInformation;
using System.Reflection;
using System.Text.Json;
using Microsoft.Web.WebView2.WinForms;

internal static class InstalledProfiles
{
    internal static int Run()
    {
        var input=Environment.GetEnvironmentVariable("REMOTEDOCK_FIXTURE_INPUT") ?? @"C:\RemoteDockInput";
        const string output=@"C:\RemoteDockResults\installed-profiles.txt";
        var appDirectory=Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),"Programs","RemoteDock");
        if(Environment.UserName!="RemoteDockTest" || !Directory.Exists(input) ||
            !File.Exists(Path.Combine(appDirectory,"RemoteDock.Desktop.exe"))) return 2;
        var library=Assembly.Load("RemoteDock.Desktop");
        if(!string.Equals(Path.GetDirectoryName(library.Location),AppContext.BaseDirectory.TrimEnd('\\'),StringComparison.OrdinalIgnoreCase)) return 3;
        var config=Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),"RemoteDock","desktop.json");
        var formType=library.GetType("RemoteDock.Desktop.ConsoleForm",true)!;
        var flags=BindingFlags.NonPublic|BindingFlags.Instance;
        ApplicationConfiguration.Initialize();
        using var form=(Form)Activator.CreateInstance(formType,config,false)!;
        var surface=(WebView2)formType.GetField("surface",flags)!.GetValue(form)!;
        int exit=1;
        void Log(string msg)=>File.AppendAllText(output,msg+Environment.NewLine);
        File.WriteAllText(output,"已加载 "+library.Location+Environment.NewLine);
        form.Shown+=async (_,_)=>{
            try {
                using var limit=new CancellationTokenSource(TimeSpan.FromMinutes(4));
                while(surface.CoreWebView2==null || await surface.ExecuteScriptAsync("typeof wgCall")!="\"function\"")
                    await Task.Delay(250,limit.Token);
                Log("已加载工作台页面");
                string source=File.ReadAllText(Path.Combine(input,"tunnel-ui.mjs"));
                var exercise=source[source.IndexOf("async function exercise(",StringComparison.Ordinal)..];
                bool saved=File.Exists(Path.Combine(Path.GetDirectoryName(config)!,"tunnels.dpapi"));
                bool selected=File.Exists(config) && File.ReadAllText(config).Contains("10.203.18.2");
                string[] modes=selected ? ["reopen"] : saved ? ["reopen","apply"] : ["seed","second","apply","reopen"];
                foreach(string mode in modes) {
                    string command="window.rdResult=null;("+exercise+")({mode:'"+mode+
                        "',platform:'windows'},'').then(x=>window.rdResult={ok:true,x},e=>window.rdResult={error:String(e)});void 0";
                    await surface.ExecuteScriptAsync(command);
                    string json;
                    while((json=await surface.ExecuteScriptAsync("window.rdResult"))=="null") {
                        if(mode=="apply") {
                            string? note=JsonSerializer.Deserialize<string>(await surface.ExecuteScriptAsync("document.querySelector('#wg-library [role=status]')?.textContent||''"));
                            if(!string.IsNullOrEmpty(note) && !note.StartsWith("已")) throw new IOException(note);
                        }
                        await Task.Delay(200,limit.Token);
                    }
                    Log(mode+" "+json);
                    using var result=JsonDocument.Parse(json);
                    if(!result.RootElement.TryGetProperty("ok",out _)) throw new IOException("配置操作未成功。");
                }
                if(await surface.ExecuteScriptAsync("Boolean(data.settings.active)")!="true")
                    await surface.ExecuteScriptAsync("native('session')");
                var log=(TextBox)formType.GetField("log",flags)!.GetValue(form)!;
                while(!IPGlobalProperties.GetIPGlobalProperties().GetActiveTcpListeners()
                    .Any(e=>e.Port==53317 && e.Address.Equals(IPAddress.Parse("10.203.18.2")))) {
                    var error=log.Lines.LastOrDefault(s=>s.Contains("连接结束") || s.Contains("等待恢复文件接收"));
                    if(error!=null)throw new IOException(error);
                    await Task.Delay(300,limit.Token);
                }
                Log("PASS 10.203.18.2:53317");
                exit=0;
            } catch(Exception e){Log(e.GetBaseException().Message);}
            finally {Application.ExitThread();}
        };
        Application.Run(form);
        return exit;
    }
}
