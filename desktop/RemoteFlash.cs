using System.Diagnostics;
using System.Net;
using System.Security.Cryptography;
using System.Text.Json;

namespace RemoteDock.Desktop;

internal sealed partial class ConsoleForm
{
    private bool flashDialog;

    private static async Task<JsonElement> FlashResponse(HttpResponseMessage response, CancellationToken stop)
    {
        using (response)
        {
            var body = await response.Content.ReadAsStringAsync(stop);
            if (!response.IsSuccessStatusCode)
            {
                string message = $"远端返回 HTTP {(int)response.StatusCode}";
                if (response.StatusCode == HttpStatusCode.NotFound)
                    message += "，请确认手机已安装支持远程烧录的版本";
                try {
                    using var json = JsonDocument.Parse(body);
                    if (json.RootElement.TryGetProperty("error", out var e)) message = e.GetString() ?? message;
                } catch (JsonException) { }
                throw new InvalidOperationException(message);
            }
            using var doc = JsonDocument.Parse(body);
            return doc.RootElement.Clone();
        }
    }

    private async Task PickFirmware()
    {
        try { await FlashFirmware(null); }
        catch (Exception e) { RecordUsb("远程烧录："+e.Message); }
    }

    private async Task<string?> FlashFirmware(string? path)
    {
        if (flashDialog) throw new InvalidOperationException("已有烧录任务");
        if (active == null || ending || lan) throw new InvalidOperationException("远程烧录需要已连接的 WireGuard 会话");
        flashDialog = true;
        try
        {
            var stop = active.Token;
            using var client = FileTransfer.PeerClient(IPAddress.Parse(local.Text), IPAddress.Parse(peer.Text), 53317);
            client.Timeout = TimeSpan.FromSeconds(15);
            var probe = await FlashResponse(await client.GetAsync("flash/probe", stop), stop);
            bool interactive = path == null;
            if (path == null)
            {
                using var picker = new OpenFileDialog { Title = "选择 STM32F405/407 应用固件",
                    Filter = "Keil HEX 或 BIN|*.hex;*.bin", Multiselect = false };
                if (picker.ShowDialog(this) != DialogResult.OK) return null;
                path = picker.FileName;
            }
            var format = Path.GetExtension(path).TrimStart('.').ToLowerInvariant();
            if (format is not ("hex" or "bin") || new FileInfo(path).Length is < 1 or > 4194304)
                throw new IOException("请选择 4 MiB 以内的 HEX 或 BIN 文件");
            var data = await File.ReadAllBytesAsync(path,stop);
            var digest = Convert.ToHexString(SHA256.HashData(data)).ToLowerInvariant();
            var title = "远程烧录";
            if (interactive && MessageBox.Show(this,$"将 {Path.GetFileName(path)} 烧录到 {peer.Text} 上 ST-LINK/V2 连接的 STM32。\n\n主 Flash 起点 0x08000000，校验成功后复位运行。\nSHA-256  {digest}\n\n确认烧录？",
                title,MessageBoxButtons.YesNo,MessageBoxIcon.Question,MessageBoxDefaultButton.Button2) != DialogResult.Yes) return null;
            var id = Guid.NewGuid().ToString();
            using var upload = new HttpRequestMessage(HttpMethod.Post,"flash/start") { Content = new ByteArrayContent(data) };
            upload.Headers.Add("X-Dock-Id",id);
            upload.Headers.Add("X-Dock-Format",format);
            upload.Headers.Add("X-Dock-Probe",probe.GetProperty("probe").GetString());
            upload.Headers.Add("X-Dock-Sha256",digest);
            var elapsed = Stopwatch.StartNew();
            RecordUsb($"远程烧录 {Path.GetFileName(path)}，正在上传");
            try { await FlashResponse(await client.SendAsync(upload, stop),stop); }
            catch (Exception e) when (!stop.IsCancellationRequested && e is HttpRequestException or TaskCanceledException)
            { RecordUsb("上传应答中断，正在查询原任务"); }

            string? previous = null;
            while (elapsed.Elapsed < TimeSpan.FromMinutes(5))
            {
                stop.ThrowIfCancellationRequested();
                JsonElement status;
                try { status=await FlashResponse(await client.GetAsync("flash/status?id="+id,stop),stop); }
                catch (Exception e) when (!stop.IsCancellationRequested && e is HttpRequestException or TaskCanceledException)
                { await Task.Delay(1000,stop); continue; }
                if (status.GetProperty("sha256").GetString() != digest) throw new IOException("任务固件摘要不一致");
                var message = status.GetProperty("message").GetString() ?? "";
                var state = status.GetProperty("state").GetString();
                if (state == "done") {
                    var result = $"远程烧录成功，{message}，总耗时 {elapsed.Elapsed.TotalSeconds:F1} 秒";
                    RecordUsb(result);
                    return result;
                }
                if (state is "failed" or "restore-pending") throw new IOException(message);
                if (message != previous) { RecordUsb("远程烧录："+message); previous = message; }
                await Task.Delay(500,stop);
            }
            throw new TimeoutException("等待烧录结果超时，请在手机扩展坞页查看最终结果");
        }
        catch (OperationCanceledException e) { throw new IOException("连接已中断，可在手机扩展坞页查看烧录结果",e); }
        finally { flashDialog = false; }
    }
}
