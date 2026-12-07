using System.Net;
using System.Net.Http.Json;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text.Json;
using System.Text.RegularExpressions;
using Microsoft.AspNetCore.Builder;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Http;
using Microsoft.AspNetCore.Http.Features;
using Microsoft.Extensions.Logging;

internal static class FileTransfer
{
    const string Api = "/api/localsend/v2";
    internal record Item(string Id, string FileName, long Size, string? Sha256, string FileType);
    internal record Offer(Dictionary<string, Item>? Files);
    internal record Accepted(string SessionId, Dictionary<string, string> Files);
    sealed record Ticket(Item Item, string Token);
    sealed class Session(Dictionary<string, Ticket> tickets)
    {
        public readonly Dictionary<string, Ticket> Tickets = tickets;
        public readonly HashSet<string> Active = [];
        public readonly CancellationTokenSource Stop = new();
        public DateTime LastUsed = DateTime.UtcNow;
    }

    public static async Task<int> Run(string[] args)
    {
        int port = 53317;
        if (args.Length is < 4 or > 5 || !IPAddress.TryParse(args[1], out var local)
            || !IPAddress.TryParse(args[2], out var peer)
            || local.AddressFamily != AddressFamily.InterNetwork || peer.AddressFamily != AddressFamily.InterNetwork
            || (args.Length == 5 && (!int.TryParse(args[4], out port) || port is < 1 or > 65535)))
        {
            Console.Error.WriteLine("用法：RemoteDock send|receive <本机隧道 IPv4> <对端隧道 IPv4> <发送文件或接收目录> [端口]");
            return 2;
        }
        try
        {
            ValidateNetwork(local, peer);
            using var stop = new CancellationTokenSource();
            ConsoleCancelEventHandler interrupt = (_, e) => { e.Cancel = true; stop.Cancel(); };
            Console.CancelKeyPress += interrupt;
            try
            {
                if (args[0] == "send") await Send(local, peer, port, args[3], stop.Token);
                else await Receive(local, peer, port, args[3], stop.Token);
            }
            finally { Console.CancelKeyPress -= interrupt; }
            return 0;
        }
        catch (Exception ex) when (ex is not OutOfMemoryException)
        {
            Console.Error.WriteLine($"文件传输结束：{ex.Message}");
            return 1;
        }
    }

    internal static bool PrivateLanAddress(IPAddress address)
    {
        var b = address.GetAddressBytes();
        return b.Length == 4 && (b[0] == 10 || b[0] == 172 && b[1] is >= 16 and <= 31 || b[0] == 192 && b[1] == 168);
    }

    internal static IEnumerable<UnicastIPAddressInformation> LanAddresses() =>
        NetworkInterface.GetAllNetworkInterfaces().Where(n => n.OperationalStatus == OperationalStatus.Up &&
            n.NetworkInterfaceType is NetworkInterfaceType.Ethernet or NetworkInterfaceType.Wireless80211 &&
            !n.Description.Contains("WireGuard", StringComparison.OrdinalIgnoreCase))
        .OrderByDescending(n => n.NetworkInterfaceType == NetworkInterfaceType.Wireless80211)
        .SelectMany(n => n.GetIPProperties().UnicastAddresses).Where(a => PrivateLanAddress(a.Address));

    internal static void ValidateNetwork(IPAddress local, IPAddress peer, bool lan = false)
    {
        if (lan) {
            var addresses = LanAddresses().ToArray();
            if (!PrivateLanAddress(peer) || addresses.Any(a => a.Address.Equals(peer)) ||
                !addresses.Any(a => a.Address.Equals(local)))
                throw new ArgumentException("请选择本机无线或有线网卡上的私网 IPv4，并填写另一台设备的局域网地址。");
            return;
        }
        if (IPAddress.IsLoopback(local) && IPAddress.IsLoopback(peer)) return;
        bool tunnel = NetworkInterface.GetAllNetworkInterfaces().Any(n =>
            n.OperationalStatus == OperationalStatus.Up &&
            n.Description.Contains("WireGuard", StringComparison.OrdinalIgnoreCase) &&
            n.GetIPProperties().UnicastAddresses.Any(a => a.Address.Equals(local)));
        if (!tunnel || local.Equals(peer) || peer.Equals(IPAddress.Any) || IPAddress.IsLoopback(peer)
            || peer.GetAddressBytes()[0] >= 224)
            throw new ArgumentException("请指定已启动的本机 WireGuard 地址及已配对的对端单播地址。");
    }

    static object Info(int port, string fingerprint) => new {
        alias = Environment.MachineName, version = "2.0", deviceType = "desktop",
        deviceModel = "RemoteDock", fingerprint, protocol = "http", port, download = false
    };

    internal static HttpClient PeerClient(IPAddress local, IPAddress peer, int port)
    {
        var handler = new SocketsHttpHandler {
            UseProxy = false, AllowAutoRedirect = false, ConnectTimeout = TimeSpan.FromSeconds(10),
            ConnectCallback = async (_, token) => {
                var socket = new Socket(AddressFamily.InterNetwork, SocketType.Stream, ProtocolType.Tcp);
                try {
                    socket.Bind(new IPEndPoint(local, 0));
                    await socket.ConnectAsync(new IPEndPoint(peer, port), token);
                    return new NetworkStream(socket, ownsSocket: true);
                } catch { socket.Dispose(); throw; }
            }
        };
        return new HttpClient(handler) {
            BaseAddress = new Uri($"http://{peer}:{port}{Api}/"), Timeout = Timeout.InfiniteTimeSpan
        };
    }

    internal static async Task Send(IPAddress local, IPAddress peer, int port, string path, CancellationToken stop, Action<string>? report = null, bool lan = false)
    {
        ValidateNetwork(local, peer, lan);
        report ??= Console.WriteLine;
        using var client = PeerClient(local,peer,port);
        await using var file = File.OpenRead(path);
        string id = Guid.NewGuid().ToString("N"), name = Path.GetFileName(path);
        var item = new Item(id, name, file.Length, Convert.ToHexString(await SHA256.HashDataAsync(file, stop)).ToLowerInvariant(),
                            "application/octet-stream");
        if (await ResumeTransfer.Send(client, file, item, stop, report)) {
            report($"对端已接收 {name}（{item.Size} 字节）");
            return;
        }
        file.Position = 0;
        var offer = new { info = Info(port, Guid.NewGuid().ToString()), files = new Dictionary<string, Item> { [id] = item } };
        using var metadata = new ByteArrayContent(JsonSerializer.SerializeToUtf8Bytes(offer, new JsonSerializerOptions(JsonSerializerDefaults.Web)));
        metadata.Headers.ContentType = new("application/json");
        using var prepare = await client.PostAsync("prepare-upload", metadata, stop);
        prepare.EnsureSuccessStatusCode();
        var result = await prepare.Content.ReadFromJsonAsync<Accepted>(cancellationToken: stop);
        if (result?.Files is null || !result.Files.TryGetValue(id, out var token) || string.IsNullOrEmpty(result.SessionId))
            throw new IOException("对端未接受该文件。");
        using var body = new StreamContent(file);
        string query = $"sessionId={Uri.EscapeDataString(result.SessionId)}&fileId={id}&token={Uri.EscapeDataString(token)}";
        using var upload = await client.PostAsync("upload?" + query, body, stop);
        upload.EnsureSuccessStatusCode();
        report($"对端已接收 {name}（{item.Size} 字节）");
    }

    internal static async Task Receive(IPAddress local, IPAddress peer, int port, string directory, CancellationToken stop, Action<string>? report = null, Func<byte[]?>? desktopPreview = null, bool lan = false)
    {
        ValidateNetwork(local, peer, lan);
        report ??= Console.WriteLine;
        string inbox = Directory.CreateDirectory(directory).FullName;
        var gate = new object();
        var sessions = new Dictionary<string, Session>();
        var info = Info(port, Guid.NewGuid().ToString());
        var builder = WebApplication.CreateSlimBuilder();
        builder.Logging.ClearProviders(); // URL 包含一次性上传令牌
        builder.WebHost.ConfigureKestrel(o => {
            o.Listen(local, port);
            o.Limits.MaxRequestBodySize = 256 * 1024;
        });
        await using var app = builder.Build();
        app.Use(async (ctx, next) => {
            if (!peer.Equals(ctx.Connection.RemoteIpAddress) || ctx.Request.Headers.ContainsKey("Origin")) {
                ctx.Response.StatusCode = 403;
                return;
            }
            await next(ctx);
        });
        app.MapGet(Api + "/info", () => Results.Json(info));
        if (desktopPreview != null) {
            app.MapGet(Api + "/desktop-preview", (HttpContext ctx) => {
                ctx.Response.Headers.CacheControl = "no-store";
                if (ctx.Request.Headers["X-RemoteDock-Preview"] != "1") return Results.StatusCode(403);
                var frame = desktopPreview();
                return frame == null ? Results.StatusCode(503) : Results.Bytes(frame, "image/jpeg");
            });
        }
        ResumeTransfer.Map(app, Api, inbox, peer.ToString(), report);
        app.MapPost(Api + "/register", () => Results.Json(info));
        app.MapPost(Api + "/prepare-upload", async (HttpContext ctx) => {
            Offer? offer;
            try { offer = await ctx.Request.ReadFromJsonAsync<Offer>(ctx.RequestAborted); }
            catch (JsonException) { return Results.BadRequest(); }
            if (offer?.Files is not { Count: > 0 and <= 256 } files) return Results.BadRequest();
            var tickets = new Dictionary<string, Ticket>();
            foreach (var (id, item) in files) {
                if (item is null || id.Length is 0 or > 128 || id != item.Id || item.Size < 0 ||
                    !ValidName(item.FileName) || (item.Sha256 != null && !Regex.IsMatch(item.Sha256, @"\A[\da-fA-F]{64}\z")))
                    return Results.BadRequest();
                tickets.Add(id, new Ticket(item, Guid.NewGuid().ToString("N")));
            }
            string sessionId = Guid.NewGuid().ToString("N");
            lock (gate) {
                foreach (var expired in sessions.Where(s => s.Value.Active.Count == 0 &&
                    DateTime.UtcNow - s.Value.LastUsed > TimeSpan.FromMinutes(10)).ToArray()) {
                    sessions.Remove(expired.Key);
                    expired.Value.Stop.Dispose();
                }
                if (sessions.Count >= 32) return Results.StatusCode(429);
                sessions.Add(sessionId, new Session(tickets));
            }
            return Results.Json(new Accepted(sessionId, tickets.ToDictionary(x => x.Key, x => x.Value.Token)));
        });
        app.MapPost(Api + "/cancel", (HttpContext ctx) => {
            lock (gate) {
                if (sessions.Remove(ctx.Request.Query["sessionId"].ToString(), out var session)) {
                    session.Stop.Cancel();
                    if (session.Active.Count == 0) session.Stop.Dispose();
                }
            }
            return Results.Ok();
        });
        app.MapPost(Api + "/upload", async (HttpContext ctx) => {
            string sid = ctx.Request.Query["sessionId"].ToString(), fid = ctx.Request.Query["fileId"].ToString();
            Session? session;
            Ticket? ticket;
            lock (gate) {
                if (!sessions.TryGetValue(sid, out session) || !session.Tickets.TryGetValue(fid, out ticket)
                    || ticket.Token != ctx.Request.Query["token"].ToString()) return Results.StatusCode(403);
                if (!session.Active.Add(fid)) return Results.Conflict();
            }
            string staging = Path.Combine(inbox, $".remotedock-{Guid.NewGuid():N}.part");
            try {
                using var cancel = CancellationTokenSource.CreateLinkedTokenSource(ctx.RequestAborted, session.Stop.Token, stop);
                var item = ticket.Item;
                if (ctx.Request.ContentLength is long length && length != item.Size) return Results.BadRequest();
                var limit = ctx.Features.Get<IHttpMaxRequestBodySizeFeature>();
                if (limit != null && !limit.IsReadOnly) limit.MaxRequestBodySize = item.Size;
                using var hash = IncrementalHash.CreateHash(HashAlgorithmName.SHA256);
                long total = 0;
                await using (var file = new FileStream(staging, FileMode.CreateNew, FileAccess.Write, FileShare.None, 65536, true)) {
                    byte[] buffer = new byte[65536];
                    int read;
                    while ((read = await ctx.Request.Body.ReadAsync(buffer, cancel.Token)) != 0) {
                        if (item.Size - total < read) return Results.BadRequest();
                        await file.WriteAsync(buffer.AsMemory(0, read), cancel.Token);
                        hash.AppendData(buffer, 0, read);
                        total += read;
                    }
                }
                if (total != item.Size) return Results.BadRequest();
                if (item.Sha256 != null && !item.Sha256.Equals(Convert.ToHexString(hash.GetHashAndReset()), StringComparison.OrdinalIgnoreCase))
                    return Results.UnprocessableEntity();
                lock (gate) {
                    cancel.Token.ThrowIfCancellationRequested();
                    string saved = MoveToInbox(staging, inbox, item.FileName);
                    session.Tickets.Remove(fid);
                    report($"已保存 {saved}（{total} 字节）");
                }
                return Results.Ok();
            } finally {
                try { File.Delete(staging); }
                finally { lock (gate) {
                    session.Active.Remove(fid);
                    session.LastUsed = DateTime.UtcNow;
                    if (session.Active.Count == 0 && (session.Tickets.Count == 0 || session.Stop.IsCancellationRequested)) {
                        sessions.Remove(sid);
                        session.Stop.Dispose();
                    }
                } }
            }
        });
        await app.StartAsync(stop);
        report($"接收端已就绪，接受来自 {peer} 的文件，目录为 {inbox}");
        try { await Task.Delay(Timeout.Infinite, stop); } catch (OperationCanceledException) when (stop.IsCancellationRequested) { }
        await app.StopAsync();
    }

    internal static bool ValidName(string? name) =>
        !string.IsNullOrWhiteSpace(name) && name.Length <= 240 && name == Path.GetFileName(name)
        && name.IndexOfAny(Path.GetInvalidFileNameChars()) < 0 && !name.EndsWith('.') && !name.EndsWith(' ')
        && !Regex.IsMatch(name, @"^(CON|PRN|AUX|NUL|CONIN\$|CONOUT\$|(?:COM|LPT)[0-9¹²³]) *(?:\.|$)", RegexOptions.IgnoreCase);

    internal static string MoveToInbox(string staging, string inbox, string name)
    {
        var target = Path.Combine(inbox, name);
        for (int n = 1; ; n++) {
            try { File.Move(staging, target); return Path.GetFileName(target); }
            catch (IOException) when (File.Exists(target) || Directory.Exists(target)) {
                target = Path.Combine(inbox, $"{Path.GetFileNameWithoutExtension(name)} ({n}){Path.GetExtension(name)}");
            }
        }
    }
}


