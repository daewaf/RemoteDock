using System.Net;
using System.Reflection;
using System.Security.Cryptography;
using Microsoft.AspNetCore.Builder;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Http;
using Microsoft.Extensions.Logging;

// Entirely local: a unique IPC channel and a loopback firmware receiver.
internal static class KeilDownloadTest
{
    public static int Run()
    {
        var folder = Directory.CreateTempSubdirectory("RemoteDock-Keil-");
        var firmware = Path.Combine(folder.FullName,"Test Target.hex");
        const string local = "127.0.0.213", peer = "127.0.0.214";
        var builder = WebApplication.CreateBuilder();
        builder.Logging.ClearProviders();
        builder.WebHost.UseUrls($"http://{peer}:53317");
        var app = builder.Build();
        var outcomes = new Dictionary<string,string>();
        string state = "done", hash = "";
        const string api = "/api/localsend/v2/flash";
        app.MapGet(api+"/probe", () => Results.Json(new { probe="test-only" }));
        app.MapPost(api+"/start", async (HttpRequest req) => {
            var id = req.Headers["X-Dock-Id"].ToString();
            var received = Convert.ToHexString(await SHA256.HashDataAsync(req.Body)).ToLowerInvariant();
            if (req.HttpContext.Connection.RemoteIpAddress?.ToString()!=local || received!=hash ||
                req.Headers["X-Dock-Sha256"]!=hash || req.Headers["X-Dock-Probe"]!="test-only" ||
                req.Headers["X-Dock-Format"]!="hex" || !outcomes.TryAdd(id,state))
                return Results.BadRequest();
            return Results.Json(new {state="running"}, statusCode:202);
        });
        app.MapGet(api+"/status", (string id) => Results.Json(new {state=outcomes[id],message=outcomes[id],sha256=hash}));
        using var stop = new CancellationTokenSource(TimeSpan.FromSeconds(35));
        try
        {
            app.StartAsync(stop.Token).GetAwaiter().GetResult();
            File.WriteAllText(firmware,"RemoteDock mock input, unsuitable for a real MCU");
            hash = Convert.ToHexString(SHA256.HashData(File.ReadAllBytes(firmware))).ToLowerInvariant();
            var cfg=Path.Combine(folder.FullName,"desktop.json");
            File.WriteAllText(cfg,System.Text.Json.JsonSerializer.Serialize(new {Local=local,Peer=peer,Inbox=folder.FullName,AutoUsb=false}));
            var assembly=Assembly.Load("RemoteDock.Desktop");
            var formType=assembly.GetType("RemoteDock.Desktop.ConsoleForm",true)!;
            var bridge=assembly.GetType("RemoteDock.Desktop.KeilDownload",true)!;
            var instance=BindingFlags.NonPublic|BindingFlags.Instance;
            var stat=BindingFlags.NonPublic|BindingFlags.Static;
            using var form=(Form)Activator.CreateInstance(formType,cfg,false)!;
            using var session=new CancellationTokenSource();
            formType.GetField("active",instance)!.SetValue(form,session);
            var method=formType.GetMethod("FlashFirmware",instance)!;
            var send=(Func<string,Task<string?>>)method.CreateDelegate(typeof(Func<string,Task<string?>>),form);
            var channel="RemoteDock-Test-"+Guid.NewGuid().ToString("N");
            var listener=(Task)bridge.GetMethod("Listen",stat)!.Invoke(null,[send,stop.Token,channel])!;
            foreach(var expected in new[] {"done","failed","restore-pending"})
            {
                state=expected;
                var client=Task.Run(()=>(int)bridge.GetMethod("Invoke",stat)!.Invoke(null,[new[]{"--flash",firmware},channel])!);
                while(!client.IsCompleted){stop.Token.ThrowIfCancellationRequested();Application.DoEvents();Thread.Sleep(5);}
                if(client.Result!=(expected=="done"?0:1)) throw new IOException("Keil exit code mismatch: "+state);
            }
            if(outcomes.Count!=3) throw new IOException("Unexpected upload count");
            stop.Cancel();
            while(!listener.IsCompleted){Application.DoEvents();Thread.Sleep(5);}
            Console.WriteLine("PASS: isolated Keil command, 3 uploads, SHA-256, success/failure/reattach-pending exits");
            return 0;
        }
        finally
        {
            stop.Cancel();
            app.StopAsync().GetAwaiter().GetResult();
            app.DisposeAsync().AsTask().GetAwaiter().GetResult();
            folder.Delete(true);
        }
    }
}
