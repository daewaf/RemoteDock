using System.Buffers.Binary;
using System.Diagnostics;
using System.IO.Pipes;
using System.Security.Principal;
using System.Text;

namespace RemoteDock.Desktop;

internal static class KeilDownload
{
    private static string PipeName => $"RemoteDock.Download.{WindowsIdentity.GetCurrent().User!.Value}.{Process.GetCurrentProcess().SessionId}";

    // A single request goes to the running workbench, which owns the current peer and job.
    internal static int Invoke(string[] args, string? channel = null)
    {
        try
        {
            if (args.Length != 2) throw new ArgumentException("用法：RemoteDock.Desktop.exe --flash <HEX 或 BIN>");
            using var pipe = new NamedPipeClientStream(".", channel ?? PipeName, PipeDirection.InOut, PipeOptions.Asynchronous | PipeOptions.CurrentUserOnly);
            pipe.Connect(3000);
            using var timeout = new CancellationTokenSource(TimeSpan.FromMinutes(6));
            Write(pipe, Path.GetFullPath(args[1]), timeout.Token).GetAwaiter().GetResult();
            var response = Read(pipe,timeout.Token).GetAwaiter().GetResult();
            Console.WriteLine(response);
            return response.StartsWith("RemoteDock OK ",StringComparison.Ordinal) ? 0 : 1;
        }
        catch (Exception e) { Console.Error.WriteLine("RemoteDock ERROR "+e.Message); return 1; }
    }

    internal static async Task Listen(Func<string,Task<string?>> download, CancellationToken stop, string? channel = null)
    {
        while (!stop.IsCancellationRequested)
        {
            using var pipe = new NamedPipeServerStream(channel ?? PipeName,PipeDirection.InOut,1,
                PipeTransmissionMode.Byte,PipeOptions.Asynchronous | PipeOptions.CurrentUserOnly);
            await pipe.WaitForConnectionAsync(stop);
            try
            {
                using var handshake = CancellationTokenSource.CreateLinkedTokenSource(stop);
                handshake.CancelAfter(TimeSpan.FromSeconds(5));
                var path = await Read(pipe,handshake.Token);
                if (!Path.IsPathFullyQualified(path) || !File.Exists(path)) throw new IOException("找不到当前目标的固件");
                var message = await download(path);
                await Write(pipe,"RemoteDock OK "+message,stop);
            }
            catch (Exception e) when (!stop.IsCancellationRequested)
            {
                try { await Write(pipe,"RemoteDock ERROR "+e.Message,stop); }
                catch (Exception disconnect) when (disconnect is IOException or InvalidOperationException) { }
            }
        }
    }

    private static async Task Write(Stream pipe,string text,CancellationToken stop)
    {
        var payload = Encoding.UTF8.GetBytes(text);
        if (payload.Length > 32768) throw new IOException("下载参数过长");
        var size = new byte[2];
        BinaryPrimitives.WriteUInt16LittleEndian(size,(ushort)payload.Length);
        await pipe.WriteAsync(size,stop);
        await pipe.WriteAsync(payload,stop);
        await pipe.FlushAsync(stop);
    }

    private static async Task<string> Read(Stream pipe,CancellationToken stop)
    {
        var header = new byte[2];
        await pipe.ReadExactlyAsync(header,stop);
        int size = BinaryPrimitives.ReadUInt16LittleEndian(header);
        if (size is 0 or > 32768) throw new IOException("无效的下载参数");
        var bytes = new byte[size];
        await pipe.ReadExactlyAsync(bytes,stop);
        return Encoding.UTF8.GetString(bytes);
    }
}
