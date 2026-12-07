using System.Net;
using System.Net.Http.Json;
using System.Security.Cryptography;
using System.Text.Json;
using Microsoft.AspNetCore.Builder;
using Microsoft.AspNetCore.Http;
using Microsoft.AspNetCore.Http.Features;

internal static class ResumeTransfer
{
    const int Chunk = 1024 * 1024;
    internal record Progress(long Offset, bool Done);
    sealed class Entry(FileTransfer.Item item, string path)
    {
        public readonly FileTransfer.Item Item = item;
        public readonly string Path = path;
        public long Offset;
        public bool Done;
        public DateTime LastUse = DateTime.UtcNow;
    }
    // 监听端口可能因隧道重建而更换。接收任务跟随进程，按目录和对端隔离。
    static readonly Dictionary<(string, string, string), Entry> Entries = new();
    static void Prune()
    {
        foreach (var pair in Entries.Where(p => DateTime.UtcNow - p.Value.LastUse > TimeSpan.FromHours(24)).ToArray()) {
            lock (pair.Value) {
                if (DateTime.UtcNow - pair.Value.LastUse <= TimeSpan.FromHours(24)) continue;
                File.Delete(pair.Value.Path);
                Entries.Remove(pair.Key);
            }
        }
    }
    public static void Map(WebApplication app, string api, string inbox, string peer, Action<string> report)
    {
        app.MapPost(api + "/resume/start", async (HttpContext ctx) => {
            FileTransfer.Item? item;
            try { item = await ctx.Request.ReadFromJsonAsync<FileTransfer.Item>(ctx.RequestAborted); }
            catch (JsonException) { return Results.BadRequest(); }
            if (item is null || !Guid.TryParseExact(item.Id, "N", out _) || !FileTransfer.ValidName(item.FileName)
                || item.Size < 0 || item.Sha256 is not { Length: 64 } hash || !hash.All(Uri.IsHexDigit)) return Results.BadRequest();
            lock (Entries) {
                Prune();
                var key = (inbox, peer, item.Id);
                if (!Entries.TryGetValue(key, out var entry)) {
                    if (Entries.Values.Count(e => !e.Done) >= 128) return Results.StatusCode(429);
                    string path = System.IO.Path.Combine(inbox, $".remotedock-{Guid.NewGuid():N}.part");
                    using (File.Open(path, FileMode.CreateNew)) { }
                    Entries.Add(key, entry = new Entry(item, path));
                }
                lock (entry) {
                    if (entry.Item != item) return Results.Conflict();
                    entry.LastUse = DateTime.UtcNow;
                    if (!entry.Done && entry.Offset > 0) report($"继续接收 {item.FileName}，已保存 {entry.Offset}/{item.Size} 字节");
                    return Results.Json(new Progress(entry.Offset, entry.Done));
                }
            }
        });
        Entry? Find(HttpContext ctx) {
            lock (Entries) {
                Entries.TryGetValue((inbox, peer, ctx.Request.Query["id"].ToString()), out var entry);
                if (entry != null) entry.LastUse = DateTime.UtcNow;
                return entry;
            }
        }
        app.MapPost(api + "/resume/part", async (HttpContext ctx) => {
            var entry = Find(ctx);
            if (entry is null) return Results.NotFound();
            if (!long.TryParse(ctx.Request.Query["offset"], out var offset) || offset < 0 ||
                ctx.Request.ContentLength is not long len || len is <= 0 or > Chunk) return Results.BadRequest();
            var limit = ctx.Features.Get<IHttpMaxRequestBodySizeFeature>();
            if (limit != null && !limit.IsReadOnly) limit.MaxRequestBodySize = Chunk;
            var bytes = new byte[(int)len];
            await ctx.Request.Body.ReadExactlyAsync(bytes, ctx.RequestAborted);
            lock (entry) {
                if (entry.Done || entry.Offset != offset) return Results.Conflict();
                if (len > entry.Item.Size - offset) return Results.BadRequest();
                using var f = File.Open(entry.Path, FileMode.Open, FileAccess.Write, FileShare.Read);
                f.SetLength(offset);
                f.Position = offset;
                f.Write(bytes);
                f.Flush(true);
                entry.Offset += len;
                if(offset==0 || entry.Offset/(4*Chunk)!=offset/(4*Chunk) || entry.Offset==entry.Item.Size)
                    report($"接收 {entry.Item.FileName} {entry.Offset}/{entry.Item.Size} 字节");
                return Results.Json(new Progress(entry.Offset, false));
            }
        });
        app.MapPost(api + "/resume/finish", (HttpContext ctx) => {
            var entry = Find(ctx);
            if (entry is null) return Results.NotFound();
            lock (entry) {
                if (!entry.Done) {
                    if (entry.Offset != entry.Item.Size) return Results.Conflict();
                    string actual;
                    using (var f = File.OpenRead(entry.Path)) actual = Convert.ToHexString(SHA256.HashData(f));
                    if (!actual.Equals(entry.Item.Sha256, StringComparison.OrdinalIgnoreCase)) return Results.UnprocessableEntity();
                    var name = FileTransfer.MoveToInbox(entry.Path, inbox, entry.Item.FileName);
                    entry.Done = true;
                    report($"已保存 {name}（{entry.Offset} 字节，SHA-256 校验通过）");
                }
                return Results.Json(new Progress(entry.Offset, true));
            }
        });
    }

    public static async Task<bool> Send(HttpClient client, FileStream file, FileTransfer.Item item, CancellationToken stop, Action<string> report)
    {
        long offset = 0;
        bool query = true, negotiated = false;
        byte[] buffer = new byte[Chunk];
        while (true) {
            using var deadline = CancellationTokenSource.CreateLinkedTokenSource(stop);
            deadline.CancelAfter(TimeSpan.FromSeconds(query || offset < item.Size ? 20 : 120));
            try {
                bool finish = !query && offset == item.Size;
                using HttpContent content = query ? JsonContent.Create(item) : new ByteArrayContent(Array.Empty<byte>());
                string url = query ? "resume/start" : finish ? $"resume/finish?id={item.Id}" : $"resume/part?id={item.Id}&offset={offset}";
                int count = query || finish ? 0 : (int)Math.Min(Chunk, item.Size - offset);
                if (count > 0) {
                    file.Position = offset;
                    await file.ReadExactlyAsync(buffer.AsMemory(0, count), stop);
                }
                using var part = new ByteArrayContent(buffer, 0, count);
                // NanoHTTPD 要求明确 Content-Length；序列化后的元数据也使用定长正文。
                using var metadata = query ? new ByteArrayContent(await content.ReadAsByteArrayAsync(stop)) : null;
                if (metadata != null) metadata.Headers.ContentType = new("application/json");
                using var response = await client.PostAsync(url, metadata ?? part, deadline.Token);
                if (query && !negotiated && response.StatusCode == HttpStatusCode.NotFound) return false;
                if ((!query && response.StatusCode is HttpStatusCode.Conflict or HttpStatusCode.NotFound)
                    || (int)response.StatusCode is 408 or 429 or 502 or 503 or 504) throw new IOException("接收端暂不可用");
                if (!response.IsSuccessStatusCode) throw new InvalidDataException($"接收端拒绝续传（HTTP {(int)response.StatusCode}）");
                var p = await response.Content.ReadFromJsonAsync<Progress>(cancellationToken: deadline.Token);
                if (p == null || p.Offset < 0 || p.Offset > item.Size || (p.Done && p.Offset != item.Size)
                    || (!query && !finish && p.Offset != offset + count) || (finish && !p.Done))
                    throw new InvalidDataException("接收端返回了无效的续传位置");
                if (query || (!finish && (p.Offset / (16L * Chunk) != offset / (16L * Chunk))))
                    report($"{(query ? "接收端确认续传位置" : "接收端已保存")} {p.Offset}/{item.Size} 字节");
                negotiated = true;
                offset = p.Offset;
                if (p.Done) return true;
                query = false;
            } catch (Exception e) when (!stop.IsCancellationRequested && e is HttpRequestException or IOException or OperationCanceledException
                && e is not EndOfStreamException && e is not InvalidDataException) {
                report($"连接中断，等待核对断点（上次确认 {offset} 字节）");
                query = true;
                await Task.Delay(2000, stop);
            }
        }
    }
}

