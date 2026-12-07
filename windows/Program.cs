using System.Diagnostics;
using System.Net;
using System.Text.RegularExpressions;

if (args.FirstOrDefault() is "send" or "receive")
    return await FileTransfer.Run(args);

// 接入前先读取驱动的实际占用状态，进程重启后也能识别已有设备。
if (args.Length < 2 || args[0] != "dock" || !IPAddress.TryParse(args[1], out var peer))
{
    Console.Error.WriteLine("用法：RemoteDock dock <平板 WireGuard IP> [--port <端口>] [--usbip <路径>] [--once]");
    return 2;
}

int port = 3240;
bool once = false;
var usbip = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles), "USBip", "usbip.exe");
for (int i = 2; i < args.Length; i++)
{
    switch (args[i])
    {
        case "--port" when ++i < args.Length && int.TryParse(args[i], out port) && port is >= 1 and <= 65535:
            break;
        case "--usbip" when ++i < args.Length:
            usbip = Path.GetFullPath(args[i]);
            break;
        case "--once":
            once = true;
            break;
        default:
            Console.Error.WriteLine("选项或参数无效。");
            return 2;
    }
}
if (!File.Exists(usbip))
{
    Console.Error.WriteLine($"尚未找到 usbip-win2 客户端：{usbip}");
    return 2;
}

using var cancel = new CancellationTokenSource();
Console.CancelKeyPress += (_, e) => { e.Cancel = true; cancel.Cancel(); };
var driver = new UsbIpClient(usbip, peer, port);
string? previousError = null;
try
{
    do
    {
        try
        {
            await driver.ImportNewDevices(cancel.Token);
            previousError = null;
        }
        catch (Exception ex) when (ex is IOException or TimeoutException)
        {
            if (previousError != ex.Message) Console.Error.WriteLine(ex.Message);
            previousError = ex.Message;
            if (once) return 1;
        }
        if (!once) await Task.Delay(2000, cancel.Token);
    } while (!once);
}
catch (OperationCanceledException) when (cancel.IsCancellationRequested) { }
return 0;

internal sealed class UsbIpClient(string executable, IPAddress peer, int port, Action<string>? report = null, Action<string>? inventory = null)
{
    private static readonly Regex Export = new(@"^\s*(?<bus>[\w.-]+(?::[\w.-]+)*)\s*:\s+.+\([\da-f]{4}:[\da-f]{4}\)", RegexOptions.IgnoreCase);
    private static readonly Regex Import = new(@"^\s*-> usbip://(?<host>.+):(?<port>[0-9]+)/(?<bus>[^\s/]+)\s*$");

    private readonly Dictionary<int, string> owned = new();
    private static readonly Regex PortHeader = new(@"^Port\s+(\d+):", RegexOptions.IgnoreCase);

    // 仅释放本会话成功接入且仍映射到同一设备的端口。
    public async Task ReleaseSessionDevices(CancellationToken stop)
    {
        if (owned.Count == 0) return;
        var ports = await Run(stop, "port");
        int current = -1;
        foreach (var line in ports.Split('\n'))
        {
            var header = PortHeader.Match(line);
            if (header.Success) { current = int.Parse(header.Groups[1].Value); continue; }
            var entry = Import.Match(line);
            if (!entry.Success || !owned.TryGetValue(current, out var bus) || bus != entry.Groups["bus"].Value ||
                !MatchesPeer(entry)) continue;
            await Run(stop, "detach", "-p", current.ToString());
            owned.Remove(current);
        }
    }

    private bool MatchesPeer(Match match) =>
        int.TryParse(match.Groups["port"].Value, out var endpointPort) && endpointPort == port &&
        IPAddress.TryParse(match.Groups["host"].Value.Trim('[', ']'), out var host) && peer.Equals(host);

    public async Task ImportNewDevices(CancellationToken cancellation)
    {
        var exports = await Run(cancellation, "-t", port.ToString(), "list", "-r", peer.ToString());
        var imports = await Run(cancellation, "port");
        inventory?.Invoke(imports);
        var connected = new HashSet<string>(StringComparer.Ordinal);
        foreach (var line in imports.Split('\n'))
        {
            var match = Import.Match(line);
            if (match.Success && MatchesPeer(match))
                connected.Add(match.Groups["bus"].Value);
        }

        var failures = new List<string>();
        foreach (var line in exports.Split('\n'))
        {
            var match = Export.Match(line);
            if (!match.Success) continue;
            var bus = match.Groups["bus"].Value;
            if (!connected.Add(bus)) continue;
            try
            {
                var output = await Run(cancellation, "-t", port.ToString(), "attach", "-r", peer.ToString(), "-b", bus);
                var attached = Regex.Match(output, @"successfully attached to port (\d+)", RegexOptions.IgnoreCase);
                if (attached.Success) owned[int.Parse(attached.Groups[1].Value)] = bus;
                (report ?? Console.WriteLine)($"已接入 {peer} 上的 USB 设备 {bus}");
            }
            catch (Exception ex) when (ex is IOException or TimeoutException)
            {
                failures.Add($"{bus}：{ex.Message}");
            }
        }
        if (failures.Count > 0) throw new IOException(string.Join(Environment.NewLine, failures));
        // 已接入的设备可能从可导出列表中暂时消失，不能据此主动拔除。
        // 远端 USB/IP 会话结束时由驱动释放设备，下次扫描再以驱动状态为准。
    }

    private async Task<string> Run(CancellationToken cancellation, params string[] arguments)
    {
        var start = new ProcessStartInfo(executable) {
            UseShellExecute = false, CreateNoWindow = true,
            RedirectStandardOutput = true, RedirectStandardError = true
        };
        foreach (var argument in arguments) start.ArgumentList.Add(argument);
        using var process = Process.Start(start) ?? throw new IOException("无法启动 usbip.exe");
        var stdout = process.StandardOutput.ReadToEndAsync();
        var stderr = process.StandardError.ReadToEndAsync();
        using var limit = CancellationTokenSource.CreateLinkedTokenSource(cancellation);
        limit.CancelAfter(TimeSpan.FromSeconds(10));
        try { await process.WaitForExitAsync(limit.Token); }
        catch (OperationCanceledException)
        {
            if (!process.HasExited) process.Kill(entireProcessTree: true);
            await process.WaitForExitAsync();
            await Task.WhenAll(stdout, stderr);
            cancellation.ThrowIfCancellationRequested();
            throw new TimeoutException($"USB/IP 操作超时：{string.Join(' ', arguments)}");
        }
        var output = await stdout;
        var error = await stderr;
        if (process.ExitCode != 0)
            throw new IOException($"USB/IP 操作失败：{string.Join(' ', arguments)} {error.Trim()} {output.Trim()}");
        return output;
    }
}


